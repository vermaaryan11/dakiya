package com.aryan.dakiya.event;

import com.aryan.dakiya.common.ConflictException;
import com.aryan.dakiya.config.DakiyaProperties;
import com.aryan.dakiya.security.ApiKeyService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Accepts an event from a sender, exactly once per Idempotency-Key, and creates one PENDING
 * delivery for every subscribed endpoint.
 *
 * <p>Rule R1: the event and ALL its deliveries are saved in ONE transaction before the API
 * replies 202. Either everything is saved or nothing is. This is the TRANSACTIONAL OUTBOX
 * pattern: the deliveries table is the outbox, and the publisher empties it into Kafka later.
 *
 * <p>Idempotency is enforced by the DATABASE (a unique constraint plus
 * INSERT ... ON CONFLICT DO NOTHING), not by "check first, then insert" in Java: two
 * identical requests arriving at the same moment could both pass a Java check.
 */
@Service
public class EventService {

    private final JdbcClient jdbc;
    private final JsonMapper jsonMapper;
    private final int maxAttempts;

    public EventService(JdbcClient jdbc, JsonMapper jsonMapper, DakiyaProperties properties) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
        this.maxAttempts = properties.retry().attemptsPerCycle();
    }

    /**
     * @param eventId    the event's ID (the existing one for a duplicate)
     * @param duplicate  true if this Idempotency-Key was already used with the same request
     * @param deliveries how many deliveries this event has
     */
    public record AcceptResult(UUID eventId, boolean duplicate, int deliveries) {
    }

    private record Existing(UUID id, String requestHash) {
    }

    @Transactional
    public AcceptResult accept(UUID applicationId, String idempotencyKey, String type, JsonNode data) {
        String requestHash = requestHash(type, data);
        UUID eventId = UUID.randomUUID();
        String body = buildBody(eventId, type, data);

        Optional<UUID> inserted = jdbc.sql("""
                INSERT INTO events (id, application_id, idempotency_key, request_hash, event_type, body)
                VALUES (:id, :applicationId, :key, :hash, :type, :body)
                ON CONFLICT (application_id, idempotency_key) DO NOTHING
                RETURNING id
                """)
                .param("id", eventId)
                .param("applicationId", applicationId)
                .param("key", idempotencyKey)
                .param("hash", requestHash)
                .param("type", type)
                .param("body", body)
                .query(UUID.class)
                .optional();
        if (inserted.isPresent()) {
            int deliveries = createDeliveries(applicationId, eventId, type);
            return new AcceptResult(eventId, false, deliveries);
        }

        Existing existing = jdbc.sql("""
                SELECT id, request_hash FROM events
                WHERE application_id = :applicationId AND idempotency_key = :key
                """)
                .param("applicationId", applicationId)
                .param("key", idempotencyKey)
                .query(Existing.class)
                .single();
        if (!existing.requestHash().equals(requestHash)) {
            throw new ConflictException("This Idempotency-Key was already used with a different request");
        }
        int deliveries = jdbc.sql("SELECT count(*) FROM deliveries WHERE event_id = :eventId AND application_id = :applicationId")
                .param("eventId", existing.id())
                .param("applicationId", applicationId)
                .query(Integer.class)
                .single();
        return new AcceptResult(existing.id(), true, deliveries);
    }

    /** One PENDING delivery per endpoint of THIS sender that subscribes to the type. */
    private int createDeliveries(UUID applicationId, UUID eventId, String type) {
        return jdbc.sql("""
                INSERT INTO deliveries (id, application_id, event_id, endpoint_id, max_attempts)
                SELECT gen_random_uuid(), :applicationId, :eventId, e.id, :maxAttempts
                FROM endpoints e
                JOIN endpoint_subscriptions s ON s.endpoint_id = e.id
                WHERE e.application_id = :applicationId AND s.event_type = :type
                """)
                .param("applicationId", applicationId)
                .param("eventId", eventId)
                .param("maxAttempts", maxAttempts)
                .param("type", type)
                .update();
    }

    /** SHA-256 of the type and data, to tell a true repeat from a different request. */
    String requestHash(String type, JsonNode data) {
        return ApiKeyService.sha256(type + "\n" + jsonMapper.writeValueAsString(data));
    }

    /**
     * Builds the message text ONCE. It is stored as TEXT and every retry sends exactly these
     * characters. The timestamp is informational, so the Java clock is fine here; due times
     * and leases always use the database clock (rule R9).
     */
    private String buildBody(UUID eventId, String type, JsonNode data) {
        ObjectNode node = jsonMapper.createObjectNode();
        node.put("id", eventId.toString());
        node.put("type", type);
        node.put("timestamp", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
        node.set("data", data);
        return jsonMapper.writeValueAsString(node);
    }
}

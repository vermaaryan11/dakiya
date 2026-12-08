package com.aryan.dakiya.event;

import com.aryan.dakiya.common.ConflictException;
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
 * Accepts an event from a sender, exactly once per Idempotency-Key.
 *
 * <p>Idempotency is enforced by the DATABASE (a unique constraint plus
 * INSERT ... ON CONFLICT DO NOTHING), not by "check first, then insert" in Java: two
 * identical requests arriving at the same moment could both pass a Java check.
 */
@Service
public class EventService {

    private final JdbcClient jdbc;
    private final JsonMapper jsonMapper;

    public EventService(JdbcClient jdbc, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.jsonMapper = jsonMapper;
    }

    /**
     * @param eventId   the event's ID (the existing one for a duplicate)
     * @param duplicate true if this Idempotency-Key was already used with the same request
     * @param body      the exact message text to send; null for a duplicate
     */
    public record AcceptResult(UUID eventId, boolean duplicate, String body) {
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
            return new AcceptResult(eventId, false, body);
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
        return new AcceptResult(existing.id(), true, null);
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

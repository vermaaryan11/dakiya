package com.aryan.dakiya.delivery;

import com.aryan.dakiya.common.BadRequestException;
import com.aryan.dakiya.common.NotFoundException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only questions a sender can ask about its deliveries.
 *
 * <p>Every query is filtered by the sender's application ID (rule R10).
 *
 * <p>Lists use CURSOR pagination on (created_at, id) instead of page numbers: page numbers
 * skip or repeat rows when new deliveries arrive while someone is paging, and OFFSET gets
 * slower the deeper you go. The cursor says "continue after this exact row".
 */
@Service
public class DeliveryQueryService {

    private static final String COLUMNS = """
            id, event_id, endpoint_id, status, attempt_count, max_attempts, next_attempt_at,
            last_error, created_at, updated_at, delivered_at
            """;

    private final JdbcClient jdbc;

    public DeliveryQueryService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record DeliveryView(UUID id, UUID eventId, UUID endpointId, String status, int attemptCount,
            int maxAttempts, OffsetDateTime nextAttemptAt, String lastError, OffsetDateTime createdAt,
            OffsetDateTime updatedAt, OffsetDateTime deliveredAt) {
    }

    public record Page(List<DeliveryView> items, String nextCursor) {
    }

    public record AttemptView(int attemptNo, OffsetDateTime startedAt, Integer durationMs, Integer httpStatus,
            String error) {
    }

    /** One delivery with every attempt, oldest first. */
    public record DeliveryDetail(UUID id, UUID eventId, UUID endpointId, String status, int attemptCount,
            int maxAttempts, OffsetDateTime nextAttemptAt, String lastError, OffsetDateTime createdAt,
            OffsetDateTime updatedAt, OffsetDateTime deliveredAt, List<AttemptView> attempts) {
    }

    @Transactional(readOnly = true)
    public Page list(UUID applicationId, String status, int limit, String cursor) {
        if (limit < 1 || limit > 100) {
            throw new BadRequestException("limit must be between 1 and 100");
        }
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM deliveries WHERE application_id = :app");
        var params = new LinkedHashMap<String, Object>();
        params.put("app", applicationId);
        if (status != null) {
            sql.append(" AND status = :status");
            params.put("status", parseStatus(status).name());
        }
        if (cursor != null) {
            Cursor c = Cursor.decode(cursor);
            sql.append(" AND (created_at, id) < (:cursorAt, :cursorId)");
            params.put("cursorAt", c.createdAt());
            params.put("cursorId", c.id());
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");
        params.put("limit", limit + 1);

        List<DeliveryView> rows = jdbc.sql(sql.toString()).params(params).query(DeliveryView.class).list();
        if (rows.size() <= limit) {
            return new Page(rows, null);
        }
        List<DeliveryView> page = rows.subList(0, limit);
        DeliveryView last = page.getLast();
        return new Page(page, new Cursor(last.createdAt(), last.id()).encode());
    }

    /** Count of deliveries in each status, including zeros. */
    @Transactional(readOnly = true)
    public Map<String, Long> summary(UUID applicationId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (DeliveryStatus s : DeliveryStatus.values()) {
            counts.put(s.name(), 0L);
        }
        jdbc.sql("SELECT status, count(*) AS n FROM deliveries WHERE application_id = :app GROUP BY status")
                .param("app", applicationId)
                .query((rs, i) -> counts.put(rs.getString("status"), rs.getLong("n")))
                .list();
        return counts;
    }

    @Transactional(readOnly = true)
    public DeliveryDetail get(UUID applicationId, UUID deliveryId) {
        DeliveryView d = jdbc.sql("SELECT " + COLUMNS + " FROM deliveries WHERE id = :id AND application_id = :app")
                .param("id", deliveryId)
                .param("app", applicationId)
                .query(DeliveryView.class)
                .optional()
                .orElseThrow(() -> new NotFoundException("Delivery not found"));
        List<AttemptView> attempts = jdbc.sql("""
                SELECT a.attempt_no, a.started_at, a.duration_ms, a.http_status, a.error
                FROM delivery_attempts a JOIN deliveries d ON d.id = a.delivery_id
                WHERE a.delivery_id = :id AND d.application_id = :app
                ORDER BY a.attempt_no
                """)
                .param("id", deliveryId)
                .param("app", applicationId)
                .query(AttemptView.class)
                .list();
        return new DeliveryDetail(d.id(), d.eventId(), d.endpointId(), d.status(), d.attemptCount(), d.maxAttempts(),
                d.nextAttemptAt(), d.lastError(), d.createdAt(), d.updatedAt(), d.deliveredAt(), attempts);
    }

    private static DeliveryStatus parseStatus(String status) {
        try {
            return DeliveryStatus.valueOf(status);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("status must be one of PENDING, QUEUED, SENDING, DELIVERED, DEAD");
        }
    }

    /** "Continue after this row": base64url of "created_at|id". */
    record Cursor(OffsetDateTime createdAt, UUID id) {

        String encode() {
            String text = createdAt + "|" + id;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String cursor) {
            try {
                String text = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                String[] parts = text.split("\\|", 2);
                return new Cursor(OffsetDateTime.parse(parts[0]), UUID.fromString(parts[1]));
            } catch (RuntimeException e) {
                throw new BadRequestException("cursor is not valid");
            }
        }
    }
}

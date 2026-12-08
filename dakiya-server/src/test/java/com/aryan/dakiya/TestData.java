package com.aryan.dakiya;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Inserts rows directly, for tests of the delivery engine that do not need the HTTP API. */
public final class TestData {

    /** The secret used by the Standard Webhooks test vectors. */
    public static final String TEST_SECRET = "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw";

    private final JdbcClient jdbc;

    public TestData(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UUID app() {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO applications (id, name, api_key_hash) VALUES (?, 'test', ?)")
                .params(id, (id.toString() + id).replace("-", "").substring(0, 64)).update();
        return id;
    }

    public UUID endpoint(UUID appId, String url, String secretEncrypted) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO endpoints (id, application_id, url, secret_encrypted) VALUES (?, ?, ?, ?)")
                .params(id, appId, url, secretEncrypted).update();
        jdbc.sql("INSERT INTO endpoint_subscriptions (endpoint_id, event_type) VALUES (?, 'payment.success')")
                .params(id).update();
        return id;
    }

    public UUID event(UUID appId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO events (id, application_id, idempotency_key, request_hash, event_type, body)
                VALUES (?, ?, ?, 'hash', 'payment.success', ?)
                """)
                .params(id, appId, id.toString(), "{\"id\":\"" + id + "\",\"type\":\"payment.success\",\"data\":{}}")
                .update();
        return id;
    }

    /** A delivery in any state. {@code dueInSeconds} may be negative (already due). */
    public UUID delivery(UUID appId, UUID endpointId, String status, int attemptCount, int maxAttempts,
            double dueInSeconds) {
        UUID eventId = event(appId);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO deliveries (id, application_id, event_id, endpoint_id, status, attempt_count,
                                        max_attempts, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, now() + ? * interval '1 second')
                """)
                .params(id, appId, eventId, endpointId, status, attemptCount, maxAttempts, dueInSeconds)
                .update();
        return id;
    }

    public UUID pendingDelivery(UUID appId, UUID endpointId) {
        return delivery(appId, endpointId, "PENDING", 0, 6, -1);
    }

    /** Puts a row in QUEUED or SENDING with a lease ending {@code leaseInSeconds} from now. */
    public void lease(UUID deliveryId, String status, double leaseInSeconds) {
        jdbc.sql("UPDATE deliveries SET status = ?, lease_until = now() + ? * interval '1 second' WHERE id = ?")
                .params(status, leaseInSeconds, deliveryId).update();
    }
}

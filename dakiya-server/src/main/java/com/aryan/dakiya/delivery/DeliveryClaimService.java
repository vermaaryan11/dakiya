package com.aryan.dakiya.delivery;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The worker's claim: QUEUED -> SENDING, in one short transaction.
 *
 * <p>Rule R4: the UPDATE only matches a QUEUED row. If no row changed, someone else already
 * has it (or this Kafka message is an old repeat), and the worker quietly skips it. That is
 * why the same Kafka message arriving twice still sends only ONE HTTP request.
 *
 * <p>Rule R5: attempt_count goes up HERE, at claim time, and never goes down. The new value
 * is this attempt's number; the result may only be saved under that number (fencing, R6).
 */
@Service
public class DeliveryClaimService {

    private final JdbcClient jdbc;

    public DeliveryClaimService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What the worker needs to know about its claim. claimedAt is the database clock. */
    public record Claim(UUID deliveryId, UUID eventId, UUID endpointId, int attemptNo, int maxAttempts,
            OffsetDateTime claimedAt) {
    }

    @Transactional
    public Optional<Claim> claim(UUID deliveryId, Duration sendingLease) {
        return jdbc.sql("""
                UPDATE deliveries
                SET status = 'SENDING', attempt_count = attempt_count + 1,
                    lease_until = now() + :seconds * interval '1 second',
                    updated_at = now()
                WHERE id = :id AND status = 'QUEUED'
                RETURNING id AS delivery_id, event_id, endpoint_id, attempt_count AS attempt_no,
                          max_attempts, now() AS claimed_at
                """)
                .param("id", deliveryId)
                .param("seconds", sendingLease.toMillis() / 1000.0)
                .query(Claim.class)
                .optional();
    }
}

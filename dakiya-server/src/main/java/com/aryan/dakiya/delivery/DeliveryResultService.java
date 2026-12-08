package com.aryan.dakiya.delivery;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saves the result of one attempt, in one transaction.
 *
 * <p>FENCING (rule R6): every update says WHERE status = 'SENDING' AND attempt_count = the
 * number from our claim. Picture a worker that froze for a minute: meanwhile its lease ran
 * out, the sweeper gave the delivery back, and a new attempt (number 2) started. When the old
 * worker wakes up with the result of attempt 1, its update matches nothing, so it cannot
 * overwrite attempt 2's work. The late result is logged and ignored.
 */
@Service
public class DeliveryResultService {

    private static final Logger log = LoggerFactory.getLogger(DeliveryResultService.class);

    private final JdbcClient jdbc;
    private final RetryPolicy retryPolicy;

    public DeliveryResultService(JdbcClient jdbc, RetryPolicy retryPolicy) {
        this.jdbc = jdbc;
        this.retryPolicy = retryPolicy;
    }

    /**
     * Saves one attempt's result. The attempt row is ALWAYS recorded when the update wins.
     *
     * @param maxAttempts the delivery's limit at claim time, to decide between retry and DEAD
     * @return false if the result was late (fenced off) and therefore ignored
     */
    @Transactional
    public boolean save(UUID deliveryId, int attemptNo, int maxAttempts, OffsetDateTime startedAt, SendResult result) {
        int changed = result.success()
                ? markDelivered(deliveryId, attemptNo)
                : markFailed(deliveryId, attemptNo, maxAttempts, result.error());
        if (changed == 0) {
            log.info("Late result ignored for delivery {} attempt {}", deliveryId, attemptNo);
            return false;
        }
        recordAttempt(deliveryId, attemptNo, startedAt, result);
        return true;
    }

    private int markDelivered(UUID deliveryId, int attemptNo) {
        return jdbc.sql("""
                UPDATE deliveries
                SET status = 'DELIVERED', delivered_at = now(), lease_until = NULL,
                    last_error = NULL, updated_at = now()
                WHERE id = :id AND status = 'SENDING' AND attempt_count = :attemptNo
                """)
                .param("id", deliveryId)
                .param("attemptNo", attemptNo)
                .update();
    }

    /** Attempts left: PENDING again after a growing, jittered delay. None left: DEAD. */
    private int markFailed(UUID deliveryId, int attemptNo, int maxAttempts, String error) {
        Optional<Duration> delay = retryPolicy.nextDelay(attemptNo, maxAttempts);
        if (delay.isPresent()) {
            return jdbc.sql("""
                    UPDATE deliveries
                    SET status = 'PENDING',
                        next_attempt_at = now() + :seconds * interval '1 second',
                        lease_until = NULL, last_error = :error, updated_at = now()
                    WHERE id = :id AND status = 'SENDING' AND attempt_count = :attemptNo
                    """)
                    .param("id", deliveryId)
                    .param("attemptNo", attemptNo)
                    .param("seconds", delay.get().toMillis() / 1000.0)
                    .param("error", error)
                    .update();
        }
        return jdbc.sql("""
                UPDATE deliveries
                SET status = 'DEAD', lease_until = NULL, last_error = :error, updated_at = now()
                WHERE id = :id AND status = 'SENDING' AND attempt_count = :attemptNo
                """)
                .param("id", deliveryId)
                .param("attemptNo", attemptNo)
                .param("error", error)
                .update();
    }

    private void recordAttempt(UUID deliveryId, int attemptNo, OffsetDateTime startedAt, SendResult result) {
        jdbc.sql("""
                INSERT INTO delivery_attempts (delivery_id, attempt_no, started_at, duration_ms, http_status, error)
                VALUES (:id, :attemptNo, :startedAt, :durationMs, :httpStatus, :error)
                """)
                .param("id", deliveryId)
                .param("attemptNo", attemptNo)
                .param("startedAt", startedAt)
                .param("durationMs", (int) Math.min(Integer.MAX_VALUE, result.durationMs()))
                .param("httpStatus", result.httpStatus())
                .param("error", result.error())
                .update();
    }
}

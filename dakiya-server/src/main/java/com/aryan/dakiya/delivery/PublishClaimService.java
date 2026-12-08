package com.aryan.dakiya.delivery;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The publisher's database work: claim due deliveries, or give them back.
 *
 * <p>A separate bean from DeliveryPublisher on purpose: Spring's @Transactional works through
 * a proxy, so a call from one method to another inside the SAME class would skip it.
 */
@Service
public class PublishClaimService {

    private final JdbcClient jdbc;

    public PublishClaimService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Rule R3: claims up to {@code batchSize} due PENDING rows, marks them QUEUED with a lease,
     * and COMMITS when this method returns. Only then may the IDs go to Kafka.
     *
     * <p>FOR UPDATE SKIP LOCKED: rows another publisher has locked are skipped instead of
     * waited for, so two publishers never claim the same row and never block each other.
     */
    @Transactional
    public List<UUID> claimDue(int batchSize, Duration queuedLease) {
        return jdbc.sql("""
                WITH due AS (
                  SELECT id FROM deliveries
                  WHERE status = 'PENDING' AND next_attempt_at <= now()
                  ORDER BY next_attempt_at
                  LIMIT :batchSize
                  FOR UPDATE SKIP LOCKED
                )
                UPDATE deliveries d
                SET status = 'QUEUED',
                    lease_until = now() + :seconds * interval '1 second',
                    updated_at = now()
                FROM due WHERE d.id = due.id
                RETURNING d.id
                """)
                .param("batchSize", batchSize)
                .param("seconds", queuedLease.toMillis() / 1000.0)
                .query(UUID.class)
                .list();
    }

    /**
     * Gives rows back when Kafka did not confirm them: PENDING again, due after {@code delay}.
     * Only rows still QUEUED are touched, so we never undo work a worker already started.
     */
    @Transactional
    public int returnToPending(Collection<UUID> ids, Duration delay) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                UPDATE deliveries
                SET status = 'PENDING',
                    next_attempt_at = now() + :seconds * interval '1 second',
                    lease_until = NULL,
                    updated_at = now()
                WHERE id IN (:ids) AND status = 'QUEUED'
                """)
                .param("seconds", delay.toMillis() / 1000.0)
                .param("ids", ids)
                .update();
    }
}

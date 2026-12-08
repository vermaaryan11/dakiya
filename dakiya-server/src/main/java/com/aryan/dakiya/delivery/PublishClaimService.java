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
     * Rule R3: claims due PENDING rows, marks them QUEUED with a lease, and COMMITS when this
     * method returns. Only then may the IDs go to Kafka.
     *
     * <p>FOR UPDATE SKIP LOCKED: rows another publisher has locked are skipped instead of
     * waited for, so two publishers never claim the same row and never block each other.
     *
     * <p>FAIR SHARING: one endpoint may have at most {@code window} deliveries QUEUED or SENDING
     * at once. Without this, one slow receiver could fill every worker slot and starve all the
     * others. By Little's Law, a window of 50 with a receiver taking 0.2 s caps that endpoint at
     * about 50 / 0.2 = 250 messages per second.
     */
    @Transactional
    public List<UUID> claimDue(int batchSize, int window, Duration queuedLease) {
        return jdbc.sql("""
                WITH in_flight AS (
                  SELECT endpoint_id, count(*) AS n FROM deliveries
                  WHERE status IN ('QUEUED','SENDING') GROUP BY endpoint_id
                ), due AS (
                  SELECT id, endpoint_id, next_attempt_at,
                         row_number() OVER (PARTITION BY endpoint_id
                                            ORDER BY next_attempt_at, id) AS rn
                  FROM deliveries
                  WHERE status = 'PENDING' AND next_attempt_at <= now()
                ), pick AS (
                  SELECT due.id FROM due
                  LEFT JOIN in_flight f ON f.endpoint_id = due.endpoint_id
                  WHERE due.rn <= :window - COALESCE(f.n, 0)
                  ORDER BY due.next_attempt_at LIMIT :batchSize
                ), locked AS (
                  SELECT d.id FROM deliveries d JOIN pick p ON p.id = d.id
                  WHERE d.status = 'PENDING'
                  FOR UPDATE OF d SKIP LOCKED
                )
                UPDATE deliveries d
                SET status = 'QUEUED',
                    lease_until = now() + :seconds * interval '1 second',
                    updated_at = now()
                FROM locked WHERE d.id = locked.id
                RETURNING d.id
                """)
                .param("batchSize", batchSize)
                .param("window", window)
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

package com.aryan.dakiya.delivery;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Frees work whose lease ran out because something crashed (rule R8).
 *
 * <ul>
 *   <li>QUEUED and expired: the ID never reached a worker (publisher or Kafka trouble).
 *       Back to PENDING. No attempt happened, so none is counted.</li>
 *   <li>SENDING and expired: a worker claimed it and then vanished. We do not know if the
 *       receiver got it, so we try again (at-least-once). The lost attempt is recorded as
 *       LEASE_EXPIRED. If that was the last attempt, the delivery becomes DEAD.</li>
 * </ul>
 * At most 500 rows per run, locked with SKIP LOCKED so two sweepers never fight.
 */
@Service
public class LeaseSweepService {

    private final JdbcClient jdbc;

    public LeaseSweepService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns how many deliveries were freed. */
    @Transactional
    public int sweepOnce() {
        return jdbc.sql("""
                WITH expired AS (
                  SELECT id, status AS old_status FROM deliveries
                  WHERE status IN ('QUEUED','SENDING') AND lease_until < now()
                  ORDER BY lease_until LIMIT 500
                  FOR UPDATE SKIP LOCKED
                ), moved AS (
                  UPDATE deliveries d
                  SET status = CASE WHEN x.old_status = 'SENDING'
                                     AND d.attempt_count >= d.max_attempts
                                    THEN 'DEAD' ELSE 'PENDING' END,
                      next_attempt_at = now(),
                      lease_until = NULL,
                      last_error = CASE WHEN x.old_status = 'SENDING'
                                        THEN 'LEASE_EXPIRED' ELSE d.last_error END,
                      updated_at = now()
                  FROM expired x WHERE d.id = x.id
                  RETURNING d.id, d.attempt_count, x.old_status
                ), recorded AS (
                  INSERT INTO delivery_attempts (delivery_id, attempt_no, started_at, error)
                  SELECT id, attempt_count, now(), 'LEASE_EXPIRED'
                  FROM moved WHERE old_status = 'SENDING'
                  ON CONFLICT (delivery_id, attempt_no) DO NOTHING
                )
                SELECT count(*) FROM moved
                """)
                .query(Integer.class)
                .single();
    }
}

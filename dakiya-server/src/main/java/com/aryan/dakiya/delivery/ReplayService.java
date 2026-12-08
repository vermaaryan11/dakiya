package com.aryan.dakiya.delivery;

import com.aryan.dakiya.common.ConflictException;
import com.aryan.dakiya.common.NotFoundException;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A person asks to try a DEAD delivery again.
 *
 * <p>We do NOT reset attempt_count to zero: fencing depends on it never going down (rule R5).
 * Instead max_attempts grows by one full cycle, so the delivery gets 6 more attempts
 * (numbered 7, 8, ...) and the retry delays start again from the first.
 *
 * <p>The UPDATE only matches a DEAD row, so two replays at the same moment cannot both win:
 * the second finds the row already PENDING and gets 409.
 */
@Service
public class ReplayService {

    private final JdbcClient jdbc;
    private final RetryPolicy retryPolicy;

    public ReplayService(JdbcClient jdbc, RetryPolicy retryPolicy) {
        this.jdbc = jdbc;
        this.retryPolicy = retryPolicy;
    }

    @Transactional
    public void replay(UUID applicationId, UUID deliveryId) {
        int changed = jdbc.sql("""
                UPDATE deliveries
                SET status = 'PENDING', next_attempt_at = now(),
                    max_attempts = attempt_count + :perCycle, updated_at = now()
                WHERE id = :id AND application_id = :app AND status = 'DEAD'
                """)
                .param("perCycle", retryPolicy.attemptsPerCycle())
                .param("id", deliveryId)
                .param("app", applicationId)
                .update();
        if (changed == 1) {
            return;
        }
        boolean exists = jdbc.sql("SELECT count(*) FROM deliveries WHERE id = :id AND application_id = :app")
                .param("id", deliveryId)
                .param("app", applicationId)
                .query(Long.class)
                .single() > 0;
        if (!exists) {
            throw new NotFoundException("Delivery not found");
        }
        throw new ConflictException("Only DEAD deliveries can be replayed");
    }
}

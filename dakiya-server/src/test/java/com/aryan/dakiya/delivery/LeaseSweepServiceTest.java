package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.aryan.dakiya.ApiOnlyTestBase;
import com.aryan.dakiya.TestData;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The sweeper gives back work whose lease ran out (something crashed). */
class LeaseSweepServiceTest extends ApiOnlyTestBase {

    @Autowired
    LeaseSweepService sweeper;

    TestData data;
    UUID app;
    UUID endpoint;

    @BeforeEach
    void setUp() {
        data = new TestData(jdbc);
        app = data.app();
        endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
    }

    int attemptCount(UUID id) {
        return jdbc.sql("SELECT attempt_count FROM deliveries WHERE id = ?").param(id).query(Integer.class).single();
    }

    long attemptRows(UUID id) {
        return jdbc.sql("SELECT count(*) FROM delivery_attempts WHERE delivery_id = ?").param(id).query(Long.class).single();
    }

    @Test
    void sendingWithAnExpiredLeaseReturnsToPendingAndTheLostAttemptIsRecorded() {
        UUID id = data.delivery(app, endpoint, "PENDING", 2, 6, 0);
        data.lease(id, "SENDING", -1);

        sweeper.sweepOnce();

        assertThat(deliveryStatus(id)).isEqualTo("PENDING");
        assertThat(attemptCount(id)).isEqualTo(2);
        String error = jdbc.sql("SELECT error FROM delivery_attempts WHERE delivery_id = ? AND attempt_no = 2")
                .param(id).query(String.class).single();
        assertThat(error).isEqualTo("LEASE_EXPIRED");
        String lastError = jdbc.sql("SELECT last_error FROM deliveries WHERE id = ?").param(id).query(String.class).single();
        assertThat(lastError).isEqualTo("LEASE_EXPIRED");
    }

    @Test
    void sendingWithAnExpiredLeaseAndNoAttemptsLeftBecomesDead() {
        UUID id = data.delivery(app, endpoint, "PENDING", 6, 6, 0);
        data.lease(id, "SENDING", -1);

        sweeper.sweepOnce();

        assertThat(deliveryStatus(id)).isEqualTo("DEAD");
        assertThat(attemptRows(id)).isEqualTo(1);
    }

    @Test
    void queuedWithAnExpiredLeaseReturnsToPendingWithoutCountingAnAttempt() {
        UUID id = data.delivery(app, endpoint, "PENDING", 1, 6, 0);
        data.lease(id, "QUEUED", -1);

        sweeper.sweepOnce();

        assertThat(deliveryStatus(id)).isEqualTo("PENDING");
        assertThat(attemptCount(id)).isEqualTo(1);
        assertThat(attemptRows(id)).isZero();
    }

    @Test
    void aLeaseThatHasNotExpiredIsLeftAlone() {
        UUID id = data.delivery(app, endpoint, "PENDING", 1, 6, 0);
        data.lease(id, "SENDING", 30);

        sweeper.sweepOnce();

        assertThat(deliveryStatus(id)).isEqualTo("SENDING");
    }

    @Test
    void sweepingTwiceDoesNotDoubleCountAnAttempt() {
        UUID id = data.delivery(app, endpoint, "PENDING", 3, 6, 0);
        data.lease(id, "SENDING", -1);
        sweeper.sweepOnce();
        sweeper.sweepOnce();
        assertThat(attemptRows(id)).isEqualTo(1);
    }
}

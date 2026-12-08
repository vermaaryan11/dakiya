package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.aryan.dakiya.ApiOnlyTestBase;
import com.aryan.dakiya.TestData;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** A slow old worker must never overwrite newer work (rule R6). */
class FencingTest extends ApiOnlyTestBase {

    @Autowired
    DeliveryClaimService claims;

    @Autowired
    DeliveryResultService results;

    @Autowired
    LeaseSweepService sweeper;

    @Test
    void aLateResultFromAnOldAttemptChangesNothing() {
        TestData data = new TestData(jdbc);
        UUID app = data.app();
        UUID endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
        UUID id = data.pendingDelivery(app, endpoint);

        // Attempt 1 is claimed, then the worker freezes and its lease runs out.
        data.lease(id, "QUEUED", 60);
        DeliveryClaimService.Claim first = claims.claim(id, Duration.ofSeconds(30)).orElseThrow();
        jdbc.sql("UPDATE deliveries SET lease_until = now() - interval '1 second' WHERE id = ?").param(id).update();
        sweeper.sweepOnce();

        // Attempt 2 starts.
        data.lease(id, "QUEUED", 60);
        DeliveryClaimService.Claim second = claims.claim(id, Duration.ofSeconds(30)).orElseThrow();
        assertThat(second.attemptNo()).isEqualTo(first.attemptNo() + 1);

        // The frozen worker wakes up and reports success for attempt 1: ignored.
        boolean saved = results.save(id, first.attemptNo(), 6, OffsetDateTime.now(), new SendResult(200, null, 5));

        assertThat(saved).isFalse();
        assertThat(deliveryStatus(id)).isEqualTo("SENDING");
        String firstAttemptError = jdbc.sql("SELECT error FROM delivery_attempts WHERE delivery_id = ? AND attempt_no = 1")
                .param(id).query(String.class).single();
        assertThat(firstAttemptError).isEqualTo("LEASE_EXPIRED");

        // Attempt 2's own result is accepted.
        assertThat(results.save(id, second.attemptNo(), 6, second.claimedAt(), new SendResult(200, null, 5))).isTrue();
        assertThat(deliveryStatus(id)).isEqualTo("DELIVERED");
    }

    @Test
    void aClaimOnlyWorksOnAQueuedRow() {
        TestData data = new TestData(jdbc);
        UUID app = data.app();
        UUID endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
        UUID id = data.pendingDelivery(app, endpoint);

        assertThat(claims.claim(id, Duration.ofSeconds(30))).isEmpty(); // still PENDING
        data.lease(id, "QUEUED", 60);
        assertThat(claims.claim(id, Duration.ofSeconds(30))).isPresent();
        assertThat(claims.claim(id, Duration.ofSeconds(30))).isEmpty(); // already SENDING
    }
}

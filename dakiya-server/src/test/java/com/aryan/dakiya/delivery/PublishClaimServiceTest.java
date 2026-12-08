package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.aryan.dakiya.ApiOnlyTestBase;
import com.aryan.dakiya.TestData;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PublishClaimServiceTest extends ApiOnlyTestBase {

    @Autowired
    PublishClaimService claims;

    TestData data;
    UUID app;

    @BeforeEach
    void setUp() {
        data = new TestData(jdbc);
        app = data.app();
        // Earlier tests may have left due rows; park them so only this test's rows are due.
        jdbc.sql("UPDATE deliveries SET status = 'DEAD' WHERE status IN ('PENDING','QUEUED','SENDING')").update();
    }

    @RepeatedTest(20)
    void twoPublishersClaimingAtOnceNeverClaimTheSameRow() throws Exception {
        List<UUID> created = new ArrayList<>();
        for (int e = 0; e < 4; e++) {
            UUID endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
            for (int i = 0; i < 10; i++) {
                created.add(data.pendingDelivery(app, endpoint));
            }
        }
        CountDownLatch together = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<List<UUID>> a = pool.submit(() -> {
                together.await();
                return claims.claimDue(25, 50, Duration.ofSeconds(60));
            });
            Future<List<UUID>> b = pool.submit(() -> {
                together.await();
                return claims.claimDue(25, 50, Duration.ofSeconds(60));
            });
            together.countDown();
            Set<UUID> first = new HashSet<>(a.get());
            Set<UUID> second = new HashSet<>(b.get());

            assertThat(first).doesNotContainAnyElementsOf(second);
            Set<UUID> all = new HashSet<>(first);
            all.addAll(second);
            assertThat(all).hasSize(40).containsExactlyInAnyOrderElementsOf(created);
            for (UUID id : all) {
                assertThat(deliveryStatus(id)).isEqualTo("QUEUED");
            }
        }
    }

    @Test
    void aRowDueInTheFutureIsNotClaimed() {
        UUID endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
        UUID future = data.delivery(app, endpoint, "PENDING", 0, 6, 3600);
        UUID due = data.pendingDelivery(app, endpoint);

        List<UUID> claimed = claims.claimDue(100, 50, Duration.ofSeconds(60));

        assertThat(claimed).contains(due).doesNotContain(future);
        assertThat(deliveryStatus(future)).isEqualTo("PENDING");
    }

    @Test
    void claimingSetsALeaseFromTheDatabaseClock() {
        UUID endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
        UUID id = data.pendingDelivery(app, endpoint);
        claims.claimDue(10, 50, Duration.ofSeconds(60));

        double leaseSeconds = jdbc.sql("SELECT extract(epoch FROM lease_until - now()) FROM deliveries WHERE id = ?")
                .param(id).query(Double.class).single();
        assertThat(leaseSeconds).isBetween(55.0, 60.0);
    }

    @Test
    void returnToPendingOnlyTouchesQueuedRows() {
        UUID endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
        UUID queued = data.pendingDelivery(app, endpoint);
        UUID sending = data.pendingDelivery(app, endpoint);
        data.lease(queued, "QUEUED", 60);
        data.lease(sending, "SENDING", 30);

        int changed = claims.returnToPending(List.of(queued, sending), Duration.ofSeconds(5));

        assertThat(changed).isEqualTo(1);
        assertThat(deliveryStatus(queued)).isEqualTo("PENDING");
        assertThat(deliveryStatus(sending)).isEqualTo("SENDING");
    }

    @Test
    void oneEndpointGetsAtMostTheWindowWhileAnotherStillGetsItsShare() {
        UUID busy = data.endpoint(app, "http://receiver-sim:9090/busy", "x");
        UUID quiet = data.endpoint(app, "http://receiver-sim:9090/quiet", "x");
        jdbc.sql("""
                INSERT INTO events (id, application_id, idempotency_key, request_hash, event_type, body)
                SELECT gen_random_uuid(), ?, 'bulk-' || g, 'h', 'payment.success', '{}' FROM generate_series(1, 500) g
                """).param(app).update();
        jdbc.sql("""
                INSERT INTO deliveries (id, application_id, event_id, endpoint_id, max_attempts, next_attempt_at)
                SELECT gen_random_uuid(), ?, id, ?, 6, now() - interval '1 minute'
                FROM events WHERE application_id = ? AND idempotency_key LIKE 'bulk-%'
                """).params(app, busy, app).update();
        for (int i = 0; i < 10; i++) {
            data.pendingDelivery(app, quiet);
        }

        claims.claimDue(200, 50, Duration.ofSeconds(60));
        claims.claimDue(200, 50, Duration.ofSeconds(60)); // the busy endpoint's window is already full

        assertThat(queuedFor(busy)).isEqualTo(50);
        assertThat(queuedFor(quiet)).isEqualTo(10);
    }

    long queuedFor(UUID endpoint) {
        return jdbc.sql("SELECT count(*) FROM deliveries WHERE endpoint_id = ? AND status = 'QUEUED'")
                .param(endpoint).query(Long.class).single();
    }
}

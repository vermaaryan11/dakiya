package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.aryan.dakiya.ApiOnlyTestBase;
import com.aryan.dakiya.TestData;
import com.aryan.dakiya.common.ConflictException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;

class ReplayConcurrencyTest extends ApiOnlyTestBase {

    @Autowired
    ReplayService replays;

    @RepeatedTest(10)
    void replayingTwiceAtTheSameMomentOnlySucceedsOnce() throws Exception {
        TestData data = new TestData(jdbc);
        UUID app = data.app();
        UUID endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
        UUID id = data.delivery(app, endpoint, "DEAD", 6, 6, 0);

        CountDownLatch together = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    together.await();
                    try {
                        replays.replay(app, id);
                        return true;
                    } catch (ConflictException e) {
                        return false;
                    }
                }));
            }
            together.countDown();
            int wins = 0;
            for (Future<Boolean> r : results) {
                wins += r.get() ? 1 : 0;
            }
            assertThat(wins).isEqualTo(1);
        }
        int maxAttempts = jdbc.sql("SELECT max_attempts FROM deliveries WHERE id = ?").param(id).query(Integer.class).single();
        assertThat(maxAttempts).isEqualTo(12);
        assertThat(deliveryStatus(id)).isEqualTo("PENDING");
    }
}

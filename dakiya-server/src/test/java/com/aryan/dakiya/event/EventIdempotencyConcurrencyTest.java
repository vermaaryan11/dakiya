package com.aryan.dakiya.event;

import static org.assertj.core.api.Assertions.assertThat;

import com.aryan.dakiya.IntegrationTestBase;
import com.aryan.dakiya.application.ApplicationService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The database, not Java, decides which of many identical requests wins. */
class EventIdempotencyConcurrencyTest extends IntegrationTestBase {

    @Autowired
    EventService events;

    @Autowired
    ApplicationService applications;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Test
    void fiftyIdenticalRequestsAtTheSameMomentCreateExactlyOneEvent() throws Exception {
        UUID appId = applications.create("Concurrent").id();
        JsonNode data = json.readTree("{\"orderId\":101}");
        CountDownLatch startTogether = new CountDownLatch(1);
        List<Future<EventService.AcceptResult>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(50)) {
            for (int i = 0; i < 50; i++) {
                futures.add(pool.submit(() -> {
                    startTogether.await();
                    return events.accept(appId, "order-101-paid", "payment.success", data);
                }));
            }
            startTogether.countDown();

            List<EventService.AcceptResult> results = new ArrayList<>();
            for (Future<EventService.AcceptResult> f : futures) {
                results.add(f.get());
            }
            long rows = jdbc.sql("SELECT count(*) FROM events WHERE application_id = ?")
                    .param(appId).query(Long.class).single();

            assertThat(rows).isEqualTo(1);
            assertThat(results).extracting(EventService.AcceptResult::eventId).containsOnly(results.getFirst().eventId());
            assertThat(results).filteredOn(r -> !r.duplicate()).hasSize(1);
        }
    }
}

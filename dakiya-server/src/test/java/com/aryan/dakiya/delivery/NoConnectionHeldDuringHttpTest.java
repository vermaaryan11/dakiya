package com.aryan.dakiya.delivery;

import static org.awaitility.Awaitility.await;

import com.aryan.dakiya.FullSystemTestBase;
import com.aryan.dakiya.TestReceiver;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Rule R7: no database transaction stays open during an HTTP call.
 *
 * <p>With only 2 database connections and a receiver that takes 4 seconds, 20 deliveries must
 * still all succeed within seconds. If a connection were held during each HTTP call, two
 * calls would hold both connections for 4 seconds, every other claim would give up after the
 * 3-second connection timeout, and those deliveries would sit QUEUED until their 60-second
 * lease ran out: the test would fail.
 */
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=2")
class NoConnectionHeldDuringHttpTest extends FullSystemTestBase {

    @Test
    void twentyDeliveriesSucceedWithTwoConnectionsAndASlowReceiver() throws Exception {
        try (TestReceiver receiver = TestReceiver.start()) {
            receiver.delayMs(4000);
            TestApp app = createApp("PoolTest");
            createEndpoint(app, receiver.url("/hook"), List.of("payment.success"));
            for (int i = 0; i < 20; i++) {
                sendEvent(app, "pool-" + i, "payment.success", "{\"n\":" + i + "}");
            }

            await().atMost(Duration.ofSeconds(25)).until(() -> jdbc.sql(
                    "SELECT count(*) FROM deliveries WHERE application_id = ? AND status = 'DELIVERED'")
                    .param(app.id()).query(Long.class).single() == 20);
        }
    }
}

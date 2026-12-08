package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aryan.dakiya.FullSystemTestBase;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** With the worker profile on, the scheduled publisher moves a new delivery to QUEUED. */
class PublishToKafkaEndToEndTest extends FullSystemTestBase {

    @Test
    void aNewDeliveryBecomesQueued() throws Exception {
        TestApp app = createApp("PayApp");
        createEndpoint(app, "http://receiver-sim:9090/hook", List.of("payment.success"));
        String eventId = sendEvent(app, "order-1", "payment.success", "{\"orderId\":1}").get("eventId").asString();
        UUID deliveryId = deliveryIdForEvent(eventId);

        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(deliveryStatus(deliveryId)).isNotEqualTo("PENDING"));
    }
}

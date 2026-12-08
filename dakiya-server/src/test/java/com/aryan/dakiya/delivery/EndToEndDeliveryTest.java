package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.aryan.dakiya.FullSystemTestBase;
import com.aryan.dakiya.TestReceiver;
import com.aryan.dakiya.security.SignatureService;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** API -> PostgreSQL -> publisher -> Kafka -> worker -> receiver, all real. */
class EndToEndDeliveryTest extends FullSystemTestBase {

    TestReceiver receiver;
    TestApp app;
    TestEndpoint endpoint;

    @BeforeEach
    void setUp() throws Exception {
        receiver = TestReceiver.start();
        app = createApp("PayApp");
        endpoint = createEndpoint(app, receiver.url("/hook"), List.of("payment.success"));
    }

    @AfterEach
    void tearDown() {
        receiver.close();
    }

    @Test
    void anEventIsDeliveredAndTheAttemptIsVisibleInTheApi() throws Exception {
        String eventId = sendEvent(app, "order-101-paid", "payment.success", "{\"orderId\":101}").get("eventId").asString();
        UUID deliveryId = deliveryIdForEvent(eventId);

        await().atMost(Duration.ofSeconds(30)).until(() -> deliveryStatus(deliveryId).equals("DELIVERED"));

        assertThat(receiver.countFor(eventId)).isEqualTo(1);

        // The receiver can verify the signature with the secret it got at registration.
        TestReceiver.Received got = receiver.received().getFirst();
        long timestamp = Long.parseLong(got.header("webhook-timestamp"));
        assertThat(Math.abs(timestamp - System.currentTimeMillis() / 1000)).isLessThan(300);
        assertThat(got.header("webhook-signature"))
                .isEqualTo(new SignatureService().sign(endpoint.secret(), eventId, timestamp, got.body()));
        mvc.perform(get("/v1/deliveries/" + deliveryId).header("Authorization", app.bearer()))
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.attemptCount").value(1))
                .andExpect(jsonPath("$.attempts.length()").value(1))
                .andExpect(jsonPath("$.attempts[0].attemptNo").value(1))
                .andExpect(jsonPath("$.attempts[0].httpStatus").value(200));
    }
}

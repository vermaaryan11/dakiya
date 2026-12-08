package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aryan.dakiya.FullSystemTestBase;
import com.aryan.dakiya.TestReceiver;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Retries with the test profile's short delays (200 ms, still 6 attempts per cycle). */
class RetryAndReplayTest extends FullSystemTestBase {

    TestReceiver receiver;
    TestApp app;

    @BeforeEach
    void setUp() throws Exception {
        receiver = TestReceiver.start();
        app = createApp("PayApp");
        createEndpoint(app, receiver.url("/hook"), List.of("payment.success"));
    }

    @AfterEach
    void tearDown() {
        receiver.close();
    }

    UUID send(String key) throws Exception {
        return deliveryIdForEvent(sendEvent(app, key, "payment.success", "{\"k\":\"" + key + "\"}").get("eventId").asString());
    }

    List<String> attemptErrors(UUID id) {
        return jdbc.sql("SELECT coalesce(error, 'OK') FROM delivery_attempts WHERE delivery_id = ? ORDER BY attempt_no")
                .param(id).query(String.class).list();
    }

    @Test
    void failsTwiceThenSucceeds() throws Exception {
        receiver.failNext(2, 503);
        UUID id = send("twice");

        await().atMost(Duration.ofSeconds(30)).until(() -> deliveryStatus(id).equals("DELIVERED"));
        assertThat(attemptErrors(id)).containsExactly("HTTP_503", "HTTP_503", "OK");

        // Every retry carries the same webhook-id, so the receiver can ignore repeats.
        assertThat(receiver.received()).hasSize(3)
                .extracting(r -> r.header("webhook-id")).containsOnly(receiver.received().getFirst().header("webhook-id"));
    }

    @Test
    void alwaysFailingBecomesDeadAfterExactlySixAttempts() throws Exception {
        receiver.status(503);
        UUID id = send("always");

        await().atMost(Duration.ofSeconds(30)).until(() -> deliveryStatus(id).equals("DEAD"));
        assertThat(attemptErrors(id)).hasSize(6).containsOnly("HTTP_503");
        assertThat(receiver.received()).hasSize(6);
        String lastError = jdbc.sql("SELECT last_error FROM deliveries WHERE id = ?").param(id).query(String.class).single();
        assertThat(lastError).isEqualTo("HTTP_503");
    }

    @Test
    void replayOfADeadDeliveryWorksAndAttemptNumbersContinueFromSeven() throws Exception {
        receiver.status(503);
        UUID id = send("replay");
        await().atMost(Duration.ofSeconds(30)).until(() -> deliveryStatus(id).equals("DEAD"));

        receiver.status(200);
        mvc.perform(post("/v1/deliveries/" + id + "/replay").header("Authorization", app.bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));

        await().atMost(Duration.ofSeconds(30)).until(() -> deliveryStatus(id).equals("DELIVERED"));
        var row = jdbc.sql("SELECT attempt_count, max_attempts FROM deliveries WHERE id = ?").param(id).query().singleRow();
        assertThat(row.get("attempt_count")).isEqualTo(7);
        assertThat(row.get("max_attempts")).isEqualTo(12);
        Integer seventhStatus = jdbc.sql("SELECT http_status FROM delivery_attempts WHERE delivery_id = ? AND attempt_no = 7")
                .param(id).query(Integer.class).single();
        assertThat(seventhStatus).isEqualTo(200);
    }

    @Test
    void replayOfADeliveredDeliveryGives409AndOfAnotherSendersGives404() throws Exception {
        UUID id = send("ok");
        await().atMost(Duration.ofSeconds(30)).until(() -> deliveryStatus(id).equals("DELIVERED"));

        mvc.perform(post("/v1/deliveries/" + id + "/replay").header("Authorization", app.bearer()))
                .andExpect(status().isConflict());
        TestApp other = createApp("Other");
        mvc.perform(post("/v1/deliveries/" + id + "/replay").header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());
    }
}

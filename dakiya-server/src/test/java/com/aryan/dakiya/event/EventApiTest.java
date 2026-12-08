package com.aryan.dakiya.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aryan.dakiya.ApiTestSupport;
import com.aryan.dakiya.TestReceiver;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.ResultActions;

class EventApiTest extends ApiTestSupport {

    static final String PAID = "{\"type\":\"payment.success\",\"data\":{\"orderId\":101,\"amount\":500}}";

    static TestReceiver receiver = TestReceiver.start();

    @Autowired
    JdbcClient jdbc;

    TestApp app;

    @AfterAll
    static void stopReceiver() {
        receiver.close();
    }

    @BeforeEach
    void setUp() throws Exception {
        receiver.reset();
        app = createApp("PayApp");
        createEndpoint(app, receiver.url("/hook"), List.of("payment.success"));
    }

    ResultActions postEvent(String key, String body) throws Exception {
        var request = post("/v1/events").header("Authorization", app.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mvc.perform(request);
    }

    String eventId(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).get("eventId").asString();
    }

    long eventRows() {
        return jdbc.sql("SELECT count(*) FROM events WHERE application_id = ?").param(app.id()).query(Long.class).single();
    }

    @Test
    void validEventGives202AndIsDelivered() throws Exception {
        ResultActions result = postEvent("order-101-paid", PAID)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.duplicate").value(false));
        String id = eventId(result);

        assertThat(receiver.countFor(id)).isEqualTo(1);
        String sent = receiver.received().getFirst().body();
        assertThat(sent).contains("\"id\":\"" + id + "\"", "\"type\":\"payment.success\"", "\"orderId\":101", "\"timestamp\"");
        String stored = jdbc.sql("SELECT body FROM events WHERE id = ?::uuid").param(id).query(String.class).single();
        assertThat(sent).isEqualTo(stored);
    }

    @Test
    void missingIdempotencyKeyGives400() throws Exception {
        postEvent(null, PAID).andExpect(status().isBadRequest());
        postEvent("x".repeat(201), PAID).andExpect(status().isBadRequest());
        assertThat(eventRows()).isZero();
    }

    @Test
    void invalidBodiesGive400() throws Exception {
        postEvent("k1", "{\"type\":\"Payment Success\",\"data\":{}}").andExpect(status().isBadRequest());
        postEvent("k2", "{\"type\":\"payment.success\",\"data\":[1,2]}").andExpect(status().isBadRequest());
        postEvent("k3", "{\"type\":\"payment.success\"}").andExpect(status().isBadRequest());
        postEvent("k4", "not json").andExpect(status().isBadRequest());
    }

    @Test
    void sameKeyAndSameBodyTwiceGivesOneEventAndOneDelivery() throws Exception {
        String first = eventId(postEvent("order-101-paid", PAID).andExpect(status().isAccepted()));
        String second = eventId(postEvent("order-101-paid", PAID)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.duplicate").value(true)));

        assertThat(second).isEqualTo(first);
        assertThat(eventRows()).isEqualTo(1);
        assertThat(receiver.received()).hasSize(1);
    }

    @Test
    void sameKeyWithDifferentBodyGives409() throws Exception {
        postEvent("order-101-paid", PAID).andExpect(status().isAccepted());
        postEvent("order-101-paid", "{\"type\":\"payment.success\",\"data\":{\"orderId\":102}}")
                .andExpect(status().isConflict());
        assertThat(eventRows()).isEqualTo(1);
    }

    @Test
    void sameKeyFromAnotherSenderIsIndependent() throws Exception {
        postEvent("order-101-paid", PAID).andExpect(status().isAccepted());
        TestApp other = createApp("Other");
        mvc.perform(post("/v1/events").header("Authorization", other.bearer()).header("Idempotency-Key", "order-101-paid")
                        .contentType(MediaType.APPLICATION_JSON).content(PAID))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.duplicate").value(false));
    }

    @Test
    void receiverErrorGives502() throws Exception {
        receiver.status(503);
        postEvent("order-101-paid", PAID).andExpect(status().isBadGateway());
    }

    @Test
    void eventWithNoSubscribedEndpointIsSavedAndSentNowhere() throws Exception {
        postEvent("refund-1", "{\"type\":\"refund.created\",\"data\":{}}").andExpect(status().isAccepted());
        assertThat(eventRows()).isEqualTo(1);
        assertThat(receiver.received()).isEmpty();
    }

    @Test
    void bodyLargerThan256KbGives413() throws Exception {
        String big = "{\"type\":\"payment.success\",\"data\":{\"pad\":\"" + "x".repeat(300 * 1024) + "\"}}";
        postEvent("big", big).andExpect(status().isContentTooLarge());
        assertThat(eventRows()).isZero();
    }
}

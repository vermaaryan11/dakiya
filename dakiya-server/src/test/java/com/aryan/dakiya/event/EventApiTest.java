package com.aryan.dakiya.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aryan.dakiya.ApiOnlyTestBase;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** POST /v1/events with the outbox: the event and its deliveries are saved together. */
class EventApiTest extends ApiOnlyTestBase {

    static final String PAID = "{\"type\":\"payment.success\",\"data\":{\"orderId\":101,\"amount\":500}}";

    TestApp app;
    TestEndpoint endpoint;

    @BeforeEach
    void setUp() throws Exception {
        app = createApp("PayApp");
        endpoint = createEndpoint(app, "http://receiver-sim:9090/hook", List.of("payment.success"));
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

    long count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE application_id = ?").param(app.id()).query(Long.class).single();
    }

    @Test
    void acceptingAnEventCreatesTheEventAndItsDeliveries() throws Exception {
        String id = eventId(postEvent("order-101-paid", PAID)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.deliveries").value(1)));

        var row = jdbc.sql("SELECT endpoint_id, status, attempt_count, max_attempts FROM deliveries WHERE event_id = ?::uuid")
                .param(id).query().singleRow();
        assertThat(row.get("endpoint_id")).isEqualTo(endpoint.id());
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(row.get("attempt_count")).isEqualTo(0);
        assertThat(row.get("max_attempts")).isEqualTo(6);

        String body = jdbc.sql("SELECT body FROM events WHERE id = ?::uuid").param(id).query(String.class).single();
        assertThat(body).contains("\"id\":\"" + id + "\"", "\"type\":\"payment.success\"", "\"orderId\":101", "\"timestamp\"");
    }

    @Test
    void onlySubscribedEndpointsOfThisSenderGetADelivery() throws Exception {
        createEndpoint(app, "http://receiver-sim:9090/second", List.of("payment.success", "refund.created"));
        createEndpoint(app, "http://receiver-sim:9090/refunds", List.of("refund.created"));
        TestApp other = createApp("Other");
        createEndpoint(other, "http://receiver-sim:9090/other", List.of("payment.success"));

        postEvent("order-101-paid", PAID).andExpect(jsonPath("$.deliveries").value(2));
        assertThat(count("deliveries")).isEqualTo(2);
    }

    @Test
    void noSubscribedEndpointSavesTheEventWithZeroDeliveries() throws Exception {
        postEvent("refund-1", "{\"type\":\"refund.created\",\"data\":{}}")
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.deliveries").value(0));
        assertThat(count("events")).isEqualTo(1);
        assertThat(count("deliveries")).isZero();
    }

    @Test
    void ifInsertingADeliveryFailsTheEventIsNotSavedEither() throws Exception {
        // A trigger makes the delivery insert fail for this endpoint only.
        jdbc.sql("""
                CREATE OR REPLACE FUNCTION fail_delivery() RETURNS trigger AS $$
                BEGIN RAISE EXCEPTION 'simulated failure'; END; $$ LANGUAGE plpgsql
                """).update();
        jdbc.sql("CREATE TRIGGER fail_delivery_trigger BEFORE INSERT ON deliveries FOR EACH ROW "
                + "WHEN (NEW.endpoint_id = '" + endpoint.id() + "') EXECUTE FUNCTION fail_delivery()").update();
        try {
            postEvent("order-101-paid", PAID).andExpect(status().isInternalServerError());
            assertThat(count("events")).isZero();
            assertThat(count("deliveries")).isZero();
        } finally {
            jdbc.sql("DROP TRIGGER fail_delivery_trigger ON deliveries").update();
        }
    }

    @Test
    void missingOrTooLongIdempotencyKeyGives400() throws Exception {
        postEvent(null, PAID).andExpect(status().isBadRequest());
        postEvent("x".repeat(201), PAID).andExpect(status().isBadRequest());
        assertThat(count("events")).isZero();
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
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.deliveries").value(1)));

        assertThat(second).isEqualTo(first);
        assertThat(count("events")).isEqualTo(1);
        assertThat(count("deliveries")).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentBodyGives409() throws Exception {
        postEvent("order-101-paid", PAID).andExpect(status().isAccepted());
        postEvent("order-101-paid", "{\"type\":\"payment.success\",\"data\":{\"orderId\":102}}")
                .andExpect(status().isConflict());
        assertThat(count("events")).isEqualTo(1);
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
    void bodyLargerThan256KbGives413() throws Exception {
        String big = "{\"type\":\"payment.success\",\"data\":{\"pad\":\"" + "x".repeat(300 * 1024) + "\"}}";
        postEvent("big", big).andExpect(status().isContentTooLarge());
        assertThat(count("events")).isZero();
    }
}

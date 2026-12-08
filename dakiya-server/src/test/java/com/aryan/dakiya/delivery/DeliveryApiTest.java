package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aryan.dakiya.ApiOnlyTestBase;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class DeliveryApiTest extends ApiOnlyTestBase {

    TestApp app;
    List<UUID> deliveries = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        app = createApp("PayApp");
        TestEndpoint endpoint = createEndpoint(app, "http://receiver-sim:9090/hook", List.of("payment.success"));
        for (int i = 0; i < 5; i++) {
            String eventId = sendEvent(app, "k" + i, "payment.success", "{\"n\":" + i + "}").get("eventId").asString();
            deliveries.add(deliveryIdForEvent(eventId));
        }
        jdbc.sql("UPDATE deliveries SET status = 'DEAD', last_error = 'HTTP_503' WHERE id = ?").param(deliveries.get(1)).update();
    }

    JsonNode getJson(String url, TestApp who) throws Exception {
        return json.readTree(mvc.perform(get(url).header("Authorization", who.bearer()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void listIsNewestFirstAndPagesWithACursor() throws Exception {
        JsonNode page1 = getJson("/v1/deliveries?limit=2", app);
        JsonNode page2 = getJson("/v1/deliveries?limit=2&cursor=" + page1.get("nextCursor").asString(), app);
        JsonNode page3 = getJson("/v1/deliveries?limit=2&cursor=" + page2.get("nextCursor").asString(), app);

        Set<String> seen = new HashSet<>();
        List<String> order = new ArrayList<>();
        for (JsonNode page : List.of(page1, page2, page3)) {
            page.get("items").forEach(item -> {
                seen.add(item.get("id").asString());
                order.add(item.get("id").asString());
            });
        }
        assertThat(seen).hasSize(5);
        assertThat(order.getFirst()).isEqualTo(deliveries.getLast().toString());
        assertThat(page3.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void statusFilterAndSummary() throws Exception {
        mvc.perform(get("/v1/deliveries?status=DEAD").header("Authorization", app.bearer()))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].lastError").value("HTTP_503"))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
        mvc.perform(get("/v1/deliveries/summary").header("Authorization", app.bearer()))
                .andExpect(jsonPath("$.PENDING").value(4))
                .andExpect(jsonPath("$.DEAD").value(1))
                .andExpect(jsonPath("$.DELIVERED").value(0));
    }

    @Test
    void getOneDelivery() throws Exception {
        mvc.perform(get("/v1/deliveries/" + deliveries.getFirst()).header("Authorization", app.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.attemptCount").value(0))
                .andExpect(jsonPath("$.maxAttempts").value(6));
    }

    @Test
    void anotherSenderCannotListOrReadThem() throws Exception {
        TestApp other = createApp("Other");
        mvc.perform(get("/v1/deliveries").header("Authorization", other.bearer()))
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get("/v1/deliveries/summary").header("Authorization", other.bearer()))
                .andExpect(jsonPath("$.PENDING").value(0));
        mvc.perform(get("/v1/deliveries/" + deliveries.getFirst()).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());
    }

    @Test
    void badParametersGive400() throws Exception {
        for (String url : List.of("/v1/deliveries?limit=0", "/v1/deliveries?limit=101",
                "/v1/deliveries?status=LOST", "/v1/deliveries?cursor=garbage", "/v1/deliveries/not-a-uuid")) {
            mvc.perform(get(url).header("Authorization", app.bearer())).andExpect(status().isBadRequest());
        }
    }

    @Test
    void noKeyGives401() throws Exception {
        mvc.perform(get("/v1/deliveries")).andExpect(status().isUnauthorized());
    }
}

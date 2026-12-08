package com.aryan.dakiya;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Helpers for tests that call the HTTP API: create senders and endpoints, read JSON. */
@AutoConfigureMockMvc
public abstract class ApiTestSupport extends IntegrationTestBase {

    protected static final String ADMIN_TOKEN = "test-admin-token-0123456789abcdef0123456789abcdef";

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected JsonMapper json;

    public record TestApp(UUID id, String apiKey) {
        public String bearer() {
            return "Bearer " + apiKey;
        }
    }

    public record TestEndpoint(UUID id, String secret) {
    }

    protected TestApp createApp(String name) throws Exception {
        String body = mvc.perform(post("/admin/applications")
                        .header("X-Admin-Token", ADMIN_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(body);
        return new TestApp(UUID.fromString(node.get("id").asString()), node.get("apiKey").asString());
    }

    protected TestEndpoint createEndpoint(TestApp app, String url, List<String> eventTypes) throws Exception {
        String body = mvc.perform(post("/v1/endpoints")
                        .header("Authorization", app.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new EndpointBody(url, eventTypes))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(body);
        return new TestEndpoint(UUID.fromString(node.get("id").asString()), node.get("secret").asString());
    }

    public record EndpointBody(String url, List<String> eventTypes) {
    }
}

package com.aryan.dakiya;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base class for tests that need a real PostgreSQL and a real Kafka.
 *
 * <p>Why real ones (Testcontainers) instead of fakes: our safety depends on PostgreSQL
 * features such as FOR UPDATE SKIP LOCKED and ON CONFLICT, and on how Kafka really behaves.
 * A fake would happily pass tests that the real thing fails.
 *
 * <p>The containers start ONCE (static block) and are shared by every test class, because
 * starting Kafka takes several seconds. Testcontainers removes them when the JVM exits.
 *
 * <p>Pick a profile set by extending {@link FullSystemTestBase} (API + worker) or
 * {@link ApiOnlyTestBase} (API only, no background jobs).
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class IntegrationTestBase {

    protected static final String ADMIN_TOKEN = "test-admin-token-0123456789abcdef0123456789abcdef";

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.12-alpine");
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    static {
        POSTGRES.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected JsonMapper json;

    @Autowired
    protected JdbcClient jdbc;

    public record TestApp(UUID id, String apiKey) {
        public String bearer() {
            return "Bearer " + apiKey;
        }
    }

    public record TestEndpoint(UUID id, String secret) {
    }

    public record EndpointBody(String url, List<String> eventTypes) {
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

    /** Posts an event and returns the reply's JSON. */
    protected JsonNode sendEvent(TestApp app, String idempotencyKey, String type, String dataJson) throws Exception {
        String body = mvc.perform(post("/v1/events")
                        .header("Authorization", app.bearer())
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"" + type + "\",\"data\":" + dataJson + "}"))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    protected String deliveryStatus(UUID deliveryId) {
        return jdbc.sql("SELECT status FROM deliveries WHERE id = ?").param(deliveryId).query(String.class).single();
    }

    protected UUID deliveryIdForEvent(String eventId) {
        return jdbc.sql("SELECT id FROM deliveries WHERE event_id = ?::uuid").param(eventId).query(UUID.class).single();
    }
}

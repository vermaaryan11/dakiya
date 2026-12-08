package com.aryan.dakiya.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aryan.dakiya.ApiTestSupport;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;

class EndpointApiTest extends ApiTestSupport {

    @Autowired
    JdbcClient jdbc;

    @Test
    void noKeyGives401() throws Exception {
        mvc.perform(get("/v1/endpoints"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void wrongKeyGives401() throws Exception {
        mvc.perform(get("/v1/endpoints").header("Authorization", "Bearer dak_wrong"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wrongAdminTokenGives401() throws Exception {
        mvc.perform(post("/admin/applications").header("X-Admin-Token", "nope")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"X\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void apiKeyCannotCallAdmin() throws Exception {
        TestApp app = createApp("PayApp");
        mvc.perform(post("/admin/applications").header("Authorization", app.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"X\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unknownPathIsDenied() throws Exception {
        TestApp app = createApp("PayApp");
        mvc.perform(get("/something").header("Authorization", app.bearer()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void correctKeyCanCreateListAndReadEndpoints() throws Exception {
        TestApp app = createApp("PayApp");
        TestEndpoint endpoint = createEndpoint(app, "http://receiver-sim:9090/hook", List.of("payment.success"));
        assertThat(endpoint.secret()).startsWith("whsec_");

        mvc.perform(get("/v1/endpoints").header("Authorization", app.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].url").value("http://receiver-sim:9090/hook"))
                .andExpect(jsonPath("$[0].secret").doesNotExist());

        mvc.perform(get("/v1/endpoints/" + endpoint.id()).header("Authorization", app.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventTypes[0]").value("payment.success"))
                .andExpect(jsonPath("$.secret").doesNotExist());
    }

    @Test
    void appCannotReadAnotherAppsEndpoint() throws Exception {
        TestApp payApp = createApp("PayApp");
        TestApp other = createApp("Other");
        TestEndpoint endpoint = createEndpoint(payApp, "https://example.com/hook", List.of("payment.success"));

        mvc.perform(get("/v1/endpoints/" + endpoint.id()).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/v1/endpoints").header("Authorization", other.bearer()))
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void badUrlsGive400() throws Exception {
        TestApp app = createApp("PayApp");
        for (String url : List.of("ftp://example.com/x", "not a url", "http://user:pass@example.com/x", "", "https:///nohost")) {
            mvc.perform(post("/v1/endpoints").header("Authorization", app.bearer())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(new EndpointBody(url, List.of("payment.success")))))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void badEventTypesGive400() throws Exception {
        TestApp app = createApp("PayApp");
        for (List<String> types : List.of(List.<String>of(), List.of("Payment.Success"), List.of("a..b"))) {
            mvc.perform(post("/v1/endpoints").header("Authorization", app.bearer())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(new EndpointBody("https://example.com/h", types))))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void databaseHoldsNeitherTheApiKeyNorTheSecret() throws Exception {
        TestApp app = createApp("PayApp");
        TestEndpoint endpoint = createEndpoint(app, "https://example.com/hook", List.of("payment.success"));

        String storedHash = jdbc.sql("SELECT api_key_hash FROM applications WHERE id = ?")
                .param(app.id()).query(String.class).single();
        String storedSecret = jdbc.sql("SELECT secret_encrypted FROM endpoints WHERE id = ?")
                .param(endpoint.id()).query(String.class).single();

        assertThat(storedHash).isNotEqualTo(app.apiKey()).doesNotContain(app.apiKey().substring(4));
        assertThat(storedSecret).doesNotContain(endpoint.secret()).doesNotContain(endpoint.secret().substring(6));
    }
}

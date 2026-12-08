package com.aryan.dakiya.receiversim;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = "receiver.lose-reply-hang-ms=50")
@AutoConfigureMockMvc
class ReceiverControllerTest {

    @Autowired
    MockMvc mvc;

    @BeforeEach
    void reset() throws Exception {
        mvc.perform(post("/reset")).andExpect(status().isNoContent());
    }

    private ResultActions hook(String id) throws Exception {
        return mvc.perform(post("/hook").header("webhook-id", id)
                .contentType(MediaType.APPLICATION_JSON).content("{\"x\":1}"));
    }

    private void control(String json) throws Exception {
        mvc.perform(put("/control").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk());
    }

    @Test
    void healthyRecordsAndCountsRepeats() throws Exception {
        hook("a").andExpect(status().isOk());
        hook("a").andExpect(status().isOk());
        hook("b").andExpect(status().isOk());
        mvc.perform(get("/stats"))
                .andExpect(jsonPath("$.totalHits").value(3))
                .andExpect(jsonPath("$.uniqueIds").value(2))
                .andExpect(jsonPath("$.repeats").value(1));
        mvc.perform(get("/received-ids")).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void downRepliesWith503AndRecordsNothing() throws Exception {
        control("{\"mode\":\"DOWN\"}");
        hook("a").andExpect(status().isServiceUnavailable());
        mvc.perform(get("/stats")).andExpect(jsonPath("$.uniqueIds").value(0));
    }

    @Test
    void loseReplyRecordsFirstTimeThenRepliesAtOnce() throws Exception {
        control("{\"mode\":\"LOSE_REPLY\"}");
        hook("a").andExpect(status().isOk()); // hangs for the (shortened) time first
        hook("a").andExpect(status().isOk());
        mvc.perform(get("/stats"))
                .andExpect(jsonPath("$.totalHits").value(2))
                .andExpect(jsonPath("$.uniqueIds").value(1));
    }

    @Test
    void missingWebhookIdIsRejected() throws Exception {
        mvc.perform(post("/hook").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void controlKeepsUnchangedFieldsAndResetRestoresHealthy() throws Exception {
        control("{\"mode\":\"HEALTHY\",\"delayMs\":5}");
        control("{\"mode\":\"DOWN\"}");
        mvc.perform(get("/control"))
                .andExpect(jsonPath("$.mode").value("DOWN"))
                .andExpect(jsonPath("$.delayMs").value(5));
        mvc.perform(post("/reset"));
        mvc.perform(get("/control")).andExpect(jsonPath("$.mode").value("HEALTHY"));
    }

    @Test
    void hitsShowsHowOftenEachIdArrived() throws Exception {
        hook("a");
        hook("a");
        hook("b");
        mvc.perform(get("/hits"))
                .andExpect(jsonPath("$.a").value(2))
                .andExpect(jsonPath("$.b").value(1));
    }

    private ResultActions signedHook(String id, long timestamp, String body, String secret) throws Exception {
        return mvc.perform(post("/hook").header("webhook-id", id)
                .header("webhook-timestamp", String.valueOf(timestamp))
                .header("webhook-signature", SignatureVerifier.expectedSignature(secret, id, timestamp, body))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void withASecretOnlyCorrectlySignedFreshMessagesAreAccepted() throws Exception {
        String secret = SignatureVerifierTest.SECRET;
        control("{\"secret\":\"" + secret + "\"}");
        long now = System.currentTimeMillis() / 1000;

        signedHook("good", now, "{\"x\":1}", secret).andExpect(status().isOk());
        signedHook("wrong-key", now, "{\"x\":1}", "whsec_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
                .andExpect(status().isUnauthorized());
        signedHook("too-old", now - 301, "{\"x\":1}", secret).andExpect(status().isUnauthorized());
        signedHook("future", now + 301, "{\"x\":1}", secret).andExpect(status().isUnauthorized());
        hook("unsigned").andExpect(status().isUnauthorized());

        mvc.perform(get("/stats"))
                .andExpect(jsonPath("$.uniqueIds").value(1))
                .andExpect(jsonPath("$.rejected").value(4));
    }

    @Test
    void controlNeverShowsTheSecretAndEmptySecretTurnsChecksOff() throws Exception {
        control("{\"secret\":\"" + SignatureVerifierTest.SECRET + "\"}");
        mvc.perform(get("/control"))
                .andExpect(jsonPath("$.verifySignatures").value(true))
                .andExpect(jsonPath("$.secret").doesNotExist());
        control("{\"secret\":\"\"}");
        mvc.perform(get("/control")).andExpect(jsonPath("$.verifySignatures").value(false));
        hook("a").andExpect(status().isOk());
    }
}

package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.aryan.dakiya.TestProperties;
import com.aryan.dakiya.TestReceiver;
import com.aryan.dakiya.config.DakiyaProperties;
import com.aryan.dakiya.config.HttpClientConfig;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real HTTP calls against a local test receiver. No Spring, no Docker. */
class WebhookSenderTest {

    static TestReceiver receiver;
    static CloseableHttpClient client;
    static ScheduledExecutorService timer;
    static WebhookSender sender;

    @BeforeAll
    static void setUp() {
        receiver = TestReceiver.start();
        // Short limits so the timeout tests are quick: response 1 s, hard deadline 2 s.
        DakiyaProperties props = TestProperties.withHttp(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(2));
        HttpClientConfig config = new HttpClientConfig();
        PoolingHttpClientConnectionManager cm = config.webhookConnectionManager(props);
        client = config.webhookHttpClient(cm, props);
        timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        sender = new WebhookSender(client, timer, props);
    }

    @AfterAll
    static void tearDown() throws Exception {
        client.close();
        timer.shutdownNow();
        receiver.close();
    }

    @BeforeEach
    void reset() {
        receiver.reset();
    }

    private SendResult send(String path) {
        return sender.send(receiver.url(path), "{\"id\":\"e1\"}", Map.of("webhook-id", "e1"));
    }

    @Test
    void any2xxIsSuccessAndHeadersAndBodyArrive() {
        receiver.status(204);
        SendResult result = send("/hook");
        assertThat(result.success()).isTrue();
        assertThat(result.httpStatus()).isEqualTo(204);
        TestReceiver.Received got = receiver.received().getFirst();
        assertThat(got.header("webhook-id")).isEqualTo("e1");
        assertThat(got.header("content-type")).startsWith("application/json");
        assertThat(got.body()).isEqualTo("{\"id\":\"e1\"}");
    }

    @Test
    void errorStatusIsAFailureAndIsNotRetriedAutomatically() {
        receiver.status(503);
        SendResult result = send("/hook");
        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("HTTP_503");
        assertThat(receiver.received()).hasSize(1);
    }

    @Test
    void redirectsAreNotFollowed() {
        receiver.redirectTo(receiver.url("/elsewhere"));
        SendResult result = send("/hook");
        assertThat(result.error()).isEqualTo("HTTP_302");
        assertThat(receiver.received()).extracting(TestReceiver.Received::path).containsExactly("/hook");
    }

    @Test
    void refusedConnectionIsConnectionFailed() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        SendResult result = sender.send("http://localhost:" + closedPort + "/hook", "{}", Map.of());
        assertThat(result.error()).isEqualTo("CONNECTION_FAILED");
    }

    @Test
    void slowReplyIsATimeout() {
        receiver.delayMs(3000);
        SendResult result = send("/hook");
        assertThat(result.error()).isEqualTo("TIMEOUT");
        assertThat(result.durationMs()).isLessThan(2900);
    }

    @Test
    void hardDeadlineStopsAServerThatDripsBytes() {
        // One byte every 300 ms never trips the 1 s socket timeout; only the 2 s deadline stops it.
        receiver.behaviour(TestReceiver.Behaviour.SLOW_DRIP);
        SendResult result = send("/hook");
        assertThat(result.error()).isEqualTo("TIMEOUT");
        assertThat(result.durationMs()).isBetween(1900L, 5000L);
    }

    @Test
    void hugeReplyIsNotReadInFullButStillCountsAsSuccess() {
        receiver.behaviour(TestReceiver.Behaviour.HUGE_REPLY);
        assertThat(send("/hook").success()).isTrue();
        receiver.behaviour(TestReceiver.Behaviour.NORMAL);
        assertThat(send("/hook").success()).isTrue();
    }
}

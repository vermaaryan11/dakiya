package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.aryan.dakiya.TestProperties;
import com.aryan.dakiya.TestReceiver;
import com.aryan.dakiya.config.DakiyaProperties;
import com.aryan.dakiya.config.HttpClientConfig;
import com.aryan.dakiya.security.HostResolver;
import com.aryan.dakiya.security.SafeDnsResolver;
import com.aryan.dakiya.security.UrlGuard;
import java.net.ServerSocket;
import java.time.Duration;
import java.net.InetAddress;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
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
        UrlGuard guard = new UrlGuard(true, Set.of("localhost"), HostResolver.SYSTEM);
        PoolingHttpClientConnectionManager cm =
                HttpClientConfig.buildConnectionManager(props, new SafeDnsResolver(guard, HostResolver.SYSTEM));
        client = new HttpClientConfig().webhookHttpClient(cm, props);
        timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        sender = new WebhookSender(client, timer, props, guard);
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
    void aRedirectToLocalhostIsNotFollowed() {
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

    @Test
    void unsafeIpAddressesTypedIntoTheUrlAreBlocked() {
        assertThat(sender.send("http://127.0.0.1:" + receiver.port() + "/hook", "{}", Map.of()).error())
                .isEqualTo("URL_BLOCKED");
        assertThat(sender.send("http://169.254.169.254/latest/meta-data", "{}", Map.of()).error())
                .isEqualTo("URL_BLOCKED");
        assertThat(receiver.received()).isEmpty();
    }

    /**
     * DNS REBINDING: the host resolves to a public address when it is registered, and to
     * 127.0.0.1 when we connect. The connect-time resolver must refuse it.
     */
    @Test
    void dnsThatIsSafeAtRegistrationButUnsafeWhenSendingIsBlocked() throws Exception {
        AtomicInteger lookups = new AtomicInteger();
        HostResolver rebinding = host -> {
            if (!host.equals("rebind.test")) {
                return InetAddress.getAllByName(host);
            }
            return new InetAddress[] {InetAddress.getByName(lookups.getAndIncrement() == 0 ? "93.184.216.34" : "127.0.0.1")};
        };
        UrlGuard guard = new UrlGuard(true, Set.of(), rebinding);
        String url = "http://rebind.test:" + receiver.port() + "/hook";
        guard.checkForRegistration(url); // first lookup: public address, accepted

        DakiyaProperties props = TestProperties.withHttp(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(2));
        try (CloseableHttpClient rebindClient = new HttpClientConfig().webhookHttpClient(
                HttpClientConfig.buildConnectionManager(props, new SafeDnsResolver(guard, rebinding)), props)) {
            SendResult result = new WebhookSender(rebindClient, timer, props, guard).send(url, "{}", Map.of());
            assertThat(result.error()).isEqualTo("URL_BLOCKED");
        }
        assertThat(receiver.received()).isEmpty();
    }
}

package com.aryan.dakiya.delivery;

import com.aryan.dakiya.config.DakiyaProperties;
import com.aryan.dakiya.security.UrlGuard;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Sends ONE webhook over HTTP and reports what happened. It never retries by itself.
 *
 * <p>Before sending, the URL's scheme and any IP address typed directly into it are checked
 * again; host names are checked by SafeDnsResolver when connecting.
 *
 * <p>Any 2xx is success. Everything else (other status, timeout, refused connection) is a
 * failure with a short error name. We read at most 1 KB of the reply: a receiver must not
 * be able to make us download a huge body. If the reply is longer, the connection is closed
 * instead of being returned to the pool.
 */
@Component
public class WebhookSender {

    private static final Logger log = LoggerFactory.getLogger(WebhookSender.class);
    static final int MAX_REPLY_BYTES = 1024;

    private final CloseableHttpClient httpClient;
    private final ScheduledExecutorService deadlineTimer;
    private final Duration hardDeadline;
    private final UrlGuard urlGuard;

    public WebhookSender(CloseableHttpClient webhookHttpClient, ScheduledExecutorService webhookDeadlineTimer,
            DakiyaProperties properties, UrlGuard urlGuard) {
        this.httpClient = webhookHttpClient;
        this.deadlineTimer = webhookDeadlineTimer;
        this.hardDeadline = properties.http().hardDeadline();
        this.urlGuard = urlGuard;
    }

    /**
     * POSTs {@code body} as JSON to {@code url}.
     *
     * @param headers extra headers, for example webhook-id and the signature
     */
    public SendResult send(String url, String body, Map<String, String> headers) {
        long start = System.nanoTime();
        if (!urlGuard.isSafeToSend(url)) {
            log.warn("Blocked a delivery to an unsafe URL");
            return SendResult.ofError("URL_BLOCKED", 0);
        }
        HttpPost post;
        try {
            post = new HttpPost(url);
        } catch (IllegalArgumentException e) {
            return SendResult.ofError("INVALID_URL", 0);
        }
        headers.forEach(post::setHeader);
        post.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));

        AtomicBoolean deadlineHit = new AtomicBoolean(false);
        ScheduledFuture<?> deadline = deadlineTimer.schedule(() -> {
            deadlineHit.set(true);
            post.cancel();
        }, hardDeadline.toMillis(), TimeUnit.MILLISECONDS);

        try (ClassicHttpResponse response = httpClient.executeOpen(null, post, null)) {
            int status = response.getCode();
            readAtMostLimit(response.getEntity());
            return SendResult.ofStatus(status, millisSince(start));
        } catch (Exception e) {
            String error = deadlineHit.get() ? "TIMEOUT" : classify(e);
            if (error.equals("URL_BLOCKED")) {
                log.warn("Blocked a delivery to an unsafe address");
            }
            return SendResult.ofError(error, millisSince(start));
        } finally {
            deadline.cancel(false);
        }
    }

    /** Reads and throws away up to 1 KB. If more remains, the caller's close() drops the connection. */
    private static void readAtMostLimit(HttpEntity entity) throws IOException {
        if (entity == null) {
            return;
        }
        InputStream in = entity.getContent();
        if (in == null) {
            return;
        }
        byte[] buffer = new byte[256];
        int total = 0;
        int n;
        while (total <= MAX_REPLY_BYTES && (n = in.read(buffer)) != -1) {
            total += n;
        }
        // If we stopped early the stream is not finished; closing the response then closes the
        // connection rather than reusing it. If we reached the end, the connection is reusable.
    }

    static String classify(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof UrlBlockedException) {
                return "URL_BLOCKED";
            }
            if (t instanceof ConnectTimeoutException || t instanceof SocketTimeoutException) {
                return "TIMEOUT";
            }
            if (t instanceof UnknownHostException || t instanceof ConnectException
                    || t instanceof NoRouteToHostException) {
                return "CONNECTION_FAILED";
            }
        }
        return "CONNECTION_FAILED";
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}

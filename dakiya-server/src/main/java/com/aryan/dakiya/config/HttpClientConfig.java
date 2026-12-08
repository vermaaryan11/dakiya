package com.aryan.dakiya.config;

import com.aryan.dakiya.security.HostResolver;
import com.aryan.dakiya.security.SafeDnsResolver;
import com.aryan.dakiya.security.UrlGuard;
import java.util.Set;
import java.util.concurrent.Executors;
import org.apache.hc.client5.http.DnsResolver;
import java.util.concurrent.ScheduledExecutorService;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * One shared Apache HttpClient for calling receivers.
 *
 * <p>Why each setting:
 * <ul>
 *   <li>connect 2 s, response 5 s: a dead or slow receiver must not hold us for long</li>
 *   <li>a hard deadline (in WebhookSender): a response timeout alone does not stop a server
 *       that sends one byte every 4 seconds forever</li>
 *   <li>pool 300 total, 200 per address: the default per address is 5, which would quietly
 *       cap every load test</li>
 *   <li>2 s to get a pooled connection: never wait forever for a free slot</li>
 *   <li>automatic retries OFF: WE decide when to retry, and record every attempt</li>
 *   <li>redirects OFF: a redirect could point at a private address (SSRF)</li>
 *   <li>DNS through SafeDnsResolver: unsafe addresses are refused at connect time</li>
 *   <li>cookies OFF: receivers must not be able to make us carry state</li>
 * </ul>
 */
@Configuration
public class HttpClientConfig {

    static final int MAX_TOTAL_CONNECTIONS = 300;
    static final int MAX_CONNECTIONS_PER_ADDRESS = 200;

    @Bean
    UrlGuard urlGuard(DakiyaProperties properties) {
        DakiyaProperties.UrlGuardSettings settings = properties.urlGuard();
        return new UrlGuard(settings.allowHttp(), Set.copyOf(settings.allowedHosts()), HostResolver.SYSTEM);
    }

    /** Every connection's addresses come from SafeDnsResolver, which refuses unsafe ones. */
    @Bean(destroyMethod = "close")
    public PoolingHttpClientConnectionManager webhookConnectionManager(DakiyaProperties properties, UrlGuard urlGuard) {
        return buildConnectionManager(properties, new SafeDnsResolver(urlGuard, HostResolver.SYSTEM));
    }

    /** Also used by tests, with a fake DNS resolver. */
    public static PoolingHttpClientConnectionManager buildConnectionManager(DakiyaProperties properties,
            DnsResolver dnsResolver) {
        DakiyaProperties.Http http = properties.http();
        return PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(dnsResolver)
                .setMaxConnTotal(MAX_TOTAL_CONNECTIONS)
                .setMaxConnPerRoute(Math.max(MAX_CONNECTIONS_PER_ADDRESS, properties.publisher().perEndpointWindow()))
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.of(http.connectTimeout()))
                        .setSocketTimeout(Timeout.of(http.responseTimeout()))
                        .build())
                .build();
    }

    @Bean(destroyMethod = "close")
    public CloseableHttpClient webhookHttpClient(PoolingHttpClientConnectionManager connectionManager,
            DakiyaProperties properties) {
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofSeconds(2))
                .setResponseTimeout(Timeout.of(properties.http().responseTimeout()))
                .setRedirectsEnabled(false)
                .build();
        return HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(requestConfig)
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .disableCookieManagement()
                .disableAuthCaching()
                .build();
    }

    /** Fires the hard deadline: cancels a request that has run too long in total. */
    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService webhookDeadlineTimer() {
        return Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("webhook-deadline").factory());
    }
}

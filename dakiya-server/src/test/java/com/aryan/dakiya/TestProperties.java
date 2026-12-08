package com.aryan.dakiya;

import com.aryan.dakiya.config.DakiyaProperties;
import java.time.Duration;
import java.util.List;

/** Builds settings for plain unit tests that do not start Spring. */
public final class TestProperties {

    private TestProperties() {
    }

    public static DakiyaProperties withHttp(Duration connect, Duration response, Duration hardDeadline) {
        return new DakiyaProperties(
                new DakiyaProperties.Publisher(Duration.ofMillis(100), 200, 50),
                new DakiyaProperties.Lease(Duration.ofSeconds(60), Duration.ofSeconds(30)),
                new DakiyaProperties.Sweeper(Duration.ofSeconds(5)),
                new DakiyaProperties.Worker(300),
                new DakiyaProperties.Http(connect, response, hardDeadline),
                new DakiyaProperties.Retry(List.of(Duration.ofMinutes(1), Duration.ofMinutes(5)), 0.2),
                new DakiyaProperties.Security("test-admin-token", "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="),
                new DakiyaProperties.UrlGuardSettings(true, List.of("localhost")));
    }
}

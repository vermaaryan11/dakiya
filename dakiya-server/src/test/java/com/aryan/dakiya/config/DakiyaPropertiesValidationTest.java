package com.aryan.dakiya.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

/** The application must refuse to start with bad settings. No database needed. */
class DakiyaPropertiesValidationTest {

    @Configuration
    @EnableConfigurationProperties(DakiyaProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withUserConfiguration(Config.class)
            .withPropertyValues(
                    "dakiya.publisher.poll-interval=100ms",
                    "dakiya.publisher.batch-size=200",
                    "dakiya.publisher.per-endpoint-window=50",
                    "dakiya.lease.queued=60s",
                    "dakiya.lease.sending=30s",
                    "dakiya.sweeper.interval=5s",
                    "dakiya.worker.max-in-flight=300",
                    "dakiya.http.connect-timeout=2s",
                    "dakiya.http.response-timeout=5s",
                    "dakiya.http.hard-deadline=10s",
                    "dakiya.retry.delays=1m,5m",
                    "dakiya.retry.jitter=0.2",
                    "dakiya.security.admin-token=test-token",
                    "dakiya.security.master-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=");

    @Test
    void goodSettingsStart() {
        runner.run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void zeroBatchSizeIsRefused() {
        runner.withPropertyValues("dakiya.publisher.batch-size=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void jitterAboveOneIsRefused() {
        runner.withPropertyValues("dakiya.retry.jitter=1.5")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void blankAdminTokenIsRefused() {
        runner.withPropertyValues("dakiya.security.admin-token=")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void missingSectionIsRefused() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(Config.class)
                .run(context -> assertThat(context).hasFailed());
    }
}

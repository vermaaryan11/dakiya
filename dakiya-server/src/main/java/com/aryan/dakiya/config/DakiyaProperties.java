package com.aryan.dakiya.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Every Dakiya setting, read from the "dakiya" section of application.yml.
 *
 * <p>Why a typed, validated class instead of scattered {@code @Value} strings: a typo or a
 * negative timeout makes the application refuse to start, instead of failing quietly later
 * in the middle of a delivery.
 */
@Validated
@ConfigurationProperties("dakiya")
public record DakiyaProperties(
        @NotNull @Valid Publisher publisher,
        @NotNull @Valid Lease lease,
        @NotNull @Valid Sweeper sweeper,
        @NotNull @Valid Worker worker,
        @NotNull @Valid Http http,
        @NotNull @Valid Retry retry,
        @NotNull @Valid Security security,
        @Valid UrlGuardSettings urlGuard) {

    public DakiyaProperties {
        if (urlGuard == null) {
            urlGuard = new UrlGuardSettings(false, List.of());
        }
    }

    /** How the publisher moves due deliveries from PostgreSQL to Kafka. */
    public record Publisher(
            @NotNull Duration pollInterval,
            @Min(1) @Max(5000) int batchSize,
            @Min(1) @Max(10000) int perEndpointWindow) {
    }

    /** How long a claim lasts before the sweeper may take the work back. */
    public record Lease(@NotNull Duration queued, @NotNull Duration sending) {
    }

    /** How often the sweeper looks for expired leases. */
    public record Sweeper(@NotNull Duration interval) {
    }

    /** Limits for the worker process. */
    public record Worker(@Min(1) @Max(10000) int maxInFlight) {
    }

    /** Time limits for one HTTP call to a receiver. */
    public record Http(
            @NotNull Duration connectTimeout,
            @NotNull Duration responseTimeout,
            @NotNull Duration hardDeadline) {
    }

    /** Waiting times between attempts, and how much randomness (jitter) to add. */
    public record Retry(
            @NotEmpty List<@NotNull Duration> delays,
            @DecimalMin("0.0") @DecimalMax("1.0") double jitter) {

        /** One first try plus one try after each delay. */
        public int attemptsPerCycle() {
            return delays.size() + 1;
        }
    }

    /**
     * Secrets, read from environment variables (never written in application.yml).
     * adminToken protects /admin; masterKey (32 bytes, base64) encrypts endpoint secrets.
     */
    public record Security(@NotBlank String adminToken, @NotBlank String masterKey) {

        @Override
        public String toString() {
            return "Security[hidden]";
        }
    }

    /**
     * SSRF protection. allowHttp and allowedHosts are for DEVELOPMENT only (receiver-sim,
     * localhost). In production: allowHttp false and allowedHosts EMPTY.
     */
    public record UrlGuardSettings(boolean allowHttp, List<String> allowedHosts) {

        public UrlGuardSettings {
            allowedHosts = allowedHosts == null ? List.of() : List.copyOf(allowedHosts);
        }
    }
}

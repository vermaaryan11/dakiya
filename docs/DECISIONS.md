# Decisions

One entry per important choice. Format: Problem, Choice, Other options, Why, What it costs us.

## Decision 1: Versions pinned from official sources (2026-12-08)
Problem: The plan says never to guess versions from memory and never to use "latest".
Choice: Spring Boot 4.2.0 (start.spring.io default on 2026-12-08), which manages Kafka client 4.4.0,
Flyway 12.11.0, Jackson 3.1.8, Testcontainers 2.0.5, HttpClient5 5.6.5, Awaitility 4.3.0, PostgreSQL
driver 42.7.14. Maven 3.9.16 via the wrapper. Docker images: `postgres:17.12-alpine`,
`apache/kafka:4.4.0`, `eclipse-temurin:21.0.13_9-jdk-alpine` / `-jre-alpine`, `grafana/k6:1.8.3`.
GitHub Actions: `actions/checkout@v7.0.1`, `actions/setup-java@v6.3.0`.
Other options: Let Spring Boot's BOM pick everything (we do, for Java libraries) or pin each library by hand.
Why: The Boot BOM versions are tested together. Docker tags are pinned to exact versions.
What it costs us: Upgrades are manual.

Verified Boot 4 differences (plan B7.3): the web starter is `spring-boot-starter-webmvc`;
Kafka and Flyway have their own starters; `flyway-database-postgresql` is needed; Jackson 3 uses
`tools.jackson` packages; Testcontainers 2 artifacts are `testcontainers-postgresql`,
`testcontainers-kafka`, `testcontainers-junit-jupiter` (classes `org.testcontainers.postgresql.PostgreSQLContainer`,
`org.testcontainers.kafka.KafkaContainer`); MockMvc test support moved to
`spring-boot-starter-webmvc-test` (`org.springframework.boot.webmvc.test.autoconfigure`).

## Decision 2: JDK 22 on the laptop compiles for Java 21 (2026-12-08)
Problem: The plan asks for Java 21; this laptop has JDK 22 installed.
Choice: Keep JDK 22 locally; Maven compiles with `--release 21`. Docker images and CI use Java 21.
Other options: Install a second JDK.
Why: `--release 21` guarantees only Java 21 APIs are used, and the runtime images are Java 21.
What it costs us: Local runs use a newer JVM than production.

## Decision 3: Small memory limits in Compose (2026-12-08)
Problem: Docker Desktop on this laptop has about 2 GB of memory.
Choice: PostgreSQL 256 MB, Kafka 640 MB (heap 384 MB), each Java app 512 MB (`-XX:MaxRAMPercentage=60`),
receiver-sim 320 MB. Measured total at rest: about 0.9 GB.
Other options: Raise Docker's memory (recommended if possible: `C:\Users\Asus\.wslconfig`).
Why: Five services must fit beside the k6 container and Testcontainers.
What it costs us: Load tests may be limited by memory; RESULTS.md says so.

## Decision 4: Docker build stage uses a BuildKit cache for Maven (2026-12-08)
Problem: Building inside Docker downloads every library again for each image.
Choice: Multi-stage Dockerfiles (JDK build stage with `./mvnw`, JRE runtime stage, non-root user) with
`RUN --mount=type=cache,target=/root/.m2`.
Why: Rebuilds take seconds after the first one, and the laptop's disk is nearly full.
What it costs us: Needs BuildKit (default in current Docker).

## Decision 5: How a "hard deadline" is enforced (2026-12-08)
Problem: A response timeout only limits the gap BETWEEN bytes; a server that sends one byte every
4 seconds would hold us forever.
Choice: `WebhookSender` schedules `HttpPost.cancel()` after `http.hard-deadline` (10 s) on a small timer
thread; a cancelled call is reported as `TIMEOUT`.
Other options: Run every call in a Future and `get(timeout)`; that needs an extra thread per call.
Why: One timer thread, and cancel() closes the connection immediately.
What it costs us: Nothing noticeable. Tested in `WebhookSenderTest.hardDeadlineStopsAServerThatDripsBytes`.

## Decision 6: What counts as "the same request" for idempotency (2026-12-08)
Problem: Same Idempotency-Key with a different body must give 409; the same body must give the old event.
Choice: `request_hash = SHA-256(type + "\n" + data as compact JSON, keys in the order received)`.
Other options: Sort keys first (canonical JSON).
Why: Simple and predictable. A sender that re-sends the same request sends the same bytes.
What it costs us: The same data with keys in a different order counts as different (409).

## Decision 7: The event's "timestamp" field uses the Java clock (2026-12-08)
Problem: Rule R9 says use the database clock.
Choice: R9 is applied to everything that DECIDES something (due times, leases, attempt start times,
signature timestamps). The body's "timestamp" is informational, built once when the event is accepted.
Why: Avoids an extra query per event.
What it costs us: If the API machine's clock is wrong, that field is wrong; delivery is unaffected.

## Decision 8: Errors omit "type" when it is about:blank (2026-12-08)
Problem: The plan lists ProblemDetail fields type, title, status, detail.
Choice: Use Spring's ProblemDetail as is; it leaves out `type` when it is `about:blank`.
Why: RFC 9457 says a missing type means `about:blank`.

## Decision 9: Transactional outbox (2026-12-08)
Problem: "Save to PostgreSQL, then send to Kafka" can lose messages: a crash between the two leaves a
saved event that is never sent. "Send to Kafka, then save" can send an event that was never saved.
Choice: The `deliveries` table IS the outbox. The event and its deliveries are written in one
transaction (R1). A separate publisher moves due rows to Kafka later.
Other options: Kafka transactions plus database transactions (two-phase commit); change data capture (Debezium).
Why: One database transaction is the simplest thing that is truly atomic. PostgreSQL stays the truth (R2).
What it costs us: Extra latency between "accepted" and "sent" (the publisher polls every 100 ms), and
the database does more work.

## Decision 10: Kafka message key = delivery ID (2026-12-08)
Problem: Kafka spreads messages over partitions by key.
Choice: Key = value = delivery ID, 6 partitions, 1 replica (single broker).
Other options: Key = endpoint ID (keeps one endpoint's messages in order).
Why: We do not promise ordering, so a random-like key spreads work evenly over partitions and workers.
What it costs us: No ordering, not even per endpoint. Receivers must not depend on order.

## Decision 11: Two kinds of integration-test context, only one alive at a time (2026-12-08)
Problem: Spring caches test contexts and keeps them running. A cached full-system context keeps its
publisher, worker and sweeper running in the background and would change rows that other tests are checking.
Choice: `FullSystemTestBase` (profiles api, worker, test) for end-to-end tests; `ApiOnlyTestBase`
(api, test; no background jobs) for step-by-step database tests, where the test calls the publisher,
worker or sweeper by hand. `spring.test.context.cache.maxSize=1` in `src/test/resources/spring.properties`
closes one context before the other starts.
Other options: A switch to turn the scheduler off (a new setting not in the plan).
Why: Uses only Spring's own features; tests stay deterministic.
What it costs us: Switching contexts costs a few seconds each time.

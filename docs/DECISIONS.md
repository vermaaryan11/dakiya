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

## Decision 12: Leases instead of "the worker promises to finish" (2026-12-08)
Problem: A worker can die at any moment (killed, out of memory, machine lost). The row it was
working on must not stay stuck forever.
Choice: Every claim sets `lease_until = now() + N seconds` (QUEUED: 60 s, SENDING: 30 s by default).
The sweeper runs every 5 s and moves rows whose lease has passed back to PENDING (or to DEAD
if a SENDING row has no attempts left). A lost SENDING attempt is recorded as `LEASE_EXPIRED`.
Other options: Heartbeats from the worker; a coordinator that tracks live workers.
Why: Only the database clock is needed (R9). No worker has to be alive to fix a problem it caused.
What it costs us: After a crash, the message waits until the lease runs out (up to 30 s).
And if the worker had already sent the message before dying, the receiver gets it twice
(at-least-once). The receiver can ignore the repeat because `webhook-id` stays the same.

## Decision 13: Fencing with attempt_count (2026-12-08)
Problem: A slow worker can finish AFTER its lease ran out and the row was given to another
worker. Without protection, its old result would overwrite the new one.
Choice: The claim increases `attempt_count` (R5) and the worker remembers the number it got.
A result is saved only `WHERE status = 'SENDING' AND attempt_count = :claimedNumber` (R6).
Zero rows changed = "late result ignored", nothing else is written.
Other options: A separate random token per claim.
Why: `attempt_count` already exists and only ever goes up, so it works as a fencing token for free.
What it costs us: Replay must NEVER reset `attempt_count`; it raises `max_attempts` instead (Decision 15).

## Decision 14: Fair sharing with a per-endpoint window; Little's Law (2026-12-08)
Problem: One slow receiver with 10,000 due messages could take every worker slot, so healthy
receivers would wait behind it.
Choice: The publisher only claims a row if its endpoint has fewer than `per-endpoint-window`
(50) deliveries QUEUED or SENDING. The HTTP pool allows at least `window` connections per address.
Numbers (Little's Law: in-flight = rate x time): with a window of 50 and a receiver that takes
0.2 s, one endpoint gets at most about 50 / 0.2 = 250 messages per second. A receiver that takes
2 s gets at most 25 per second, and can never hold more than 50 of the 300 worker slots (`max-in-flight`).
Other options: A queue per endpoint; weighted round-robin in the worker.
Why: One SQL statement in a place we already have, no new moving parts.
What it costs us: The claim query is heavier (a window function over due rows).

## Decision 15: Retries, DEAD and replay (2026-12-08)
Problem: Receivers fail for a while (deploys, outages). Retrying at once makes it worse.
Choice: Delays 1 m, 5 m, 30 m, 2 h, 8 h, each changed randomly by up to +/-20 % (jitter), so
6 attempts per cycle; then DEAD. Every non-2xx answer, timeout or connection failure is
retried. Replay is allowed only for DEAD rows: `status = PENDING`, `next_attempt_at = now()`,
`max_attempts = attempt_count + 6`. `RetryPolicy` is plain Java with the random source passed in.
Other options: Reset `attempt_count` to 0 on replay; retry 4xx differently from 5xx.
Why: Keeping `attempt_count` growing keeps fencing safe (R5). Jitter stops thousands of
messages that failed together from all retrying in the same second.
What it costs us: Attempt numbers after a replay start from 7, which looks odd at first.
The replay `UPDATE ... WHERE status = 'DEAD'` makes two replays at the same moment safe: only one changes a row.

## Decision 16: Signature details (2026-12-08)
Problem: FoodApp must be able to check that a message truly came from Dakiya and was not changed.
Choice: Standard Webhooks: `webhook-id` = the EVENT ID (the same on every retry and replay, and the
same for every endpoint), `webhook-timestamp` = the database time of this claim in Unix seconds
(R9), `webhook-signature` = `v1,` + base64(HMAC-SHA256(key, id.timestamp.body)). The body is the
exact stored text, so the signed bytes are the sent bytes. Checked against the official test vector.
Other options: Use the delivery ID as `webhook-id`.
Why: The receiver deduplicates by `webhook-id`; one event is one business fact, whichever endpoint it reaches.
What it costs us: Secrets are decrypted on every attempt (cheap: AES-GCM in memory).

## Decision 17: URL safety (SSRF) is checked twice (2026-12-08)
Problem: A sender could register `http://169.254.169.254/` or `localhost` and use Dakiya to reach
private services. A host that is safe today can point somewhere private tomorrow (DNS rebinding).
Choice: `UrlGuard` checks at registration (400), and a custom Apache HttpClient `DnsResolver`
(`SafeDnsResolver`) checks again at connect time, so the connection uses exactly the addresses
that were checked. IP addresses typed into the URL are checked before connecting. Redirects are
never followed. A blocked attempt fails with `URL_BLOCKED` and is retried like other failures.
`dakiya.url-guard.allowed-hosts` and `allow-http` exist only for development (receiver-sim,
localhost); `application.yml` keeps them off and empty, and only Compose and tests turn them on.
Other options: An outgoing proxy with its own rules.
Why: Checking only at registration is not enough; checking only at send time gives senders no early error.
What it costs us: DNS is resolved on every new connection (pooled connections are reused).

## Decision 18: receiver-sim gets GET /hits (2026-12-08)
Problem: Failure test 5 (lost replies) must show which IDs arrived more than once. `/stats` only
gives totals and `/received-ids` only gives the list of IDs.
Choice: Add `GET /hits` returning `{ id: count }` for every accepted ID. This is a small addition
to the test receiver that the plan did not list.
Why: The failure test can then say exactly which IDs were repeated and how often.
What it costs us: Nothing in Dakiya itself; receiver-sim keeps one more map view.

## Decision 19: Phase 4 to 7 code was written before it was tested; tags go on tested commits (2026-12-08)
Problem: To move fast, the code for Phases 4 to 7 was committed phase by phase and only then
compiled and tested together. One compile error (a regex escape in the cursor decoder) was found.
Choice: Fixes are separate `fix:` commits. The tags `phase-4` to `phase-7` are placed on the commits
after the fixes and docs, so every tag points at code that compiles and passes the whole suite.
Why: A tag must mean "this works", even if the commit history in between does not.
What it costs us: The commits for Phases 4 to 6 on their own do not all compile.

## Decision 20: Two publishers at once may each claim fewer rows per run (2026-12-08)
Problem: The fair-window claim (plan step 5.6) picks its rows with `LIMIT` first and locks them
with `FOR UPDATE SKIP LOCKED` afterwards. When two publishers run at the same moment, the second
one picks the same top rows, finds them locked, skips them, and may get zero rows in that run.
My first test wrongly expected both publishers together to claim every due row in ONE run.
Choice: Keep the plan's SQL. The test now makes both publishers race, run after run, until nothing
is due, and then checks the real promise: no row was claimed by both, and every row was claimed
exactly once and is QUEUED.
Other options: Lock inside the window query (not possible: `FOR UPDATE` is not allowed with window
functions); retry the claim at once when it returns fewer rows than asked.
Why: The publisher runs every 100 ms, so rows skipped in one run are claimed in the next.
What it costs us: With several worker processes, a run can occasionally do less work than it could.

## Decision 21: A local live dashboard as a demo tool (2026-12-10)
Problem: Aryan wanted to SEE the real system working, and record it, not only read test output.
Running Dakiya online needs a server with 2 to 3 GB of memory (a credit card or money).
Choice: `tests/demo/dashboard.py`, a small Python server (standard library only) on
127.0.0.1:8090. It creates its own demo sender, polls Dakiya's delivery summary and receiver-sim's
stats every second, and has buttons for sending events, receiver modes, killing/starting the
worker, stopping/starting Kafka and PostgreSQL, and replaying DEAD deliveries. "Missing" is
computed like the failure tests (accepted IDs minus received IDs).
Other options: a page inside dakiya-server (adds a UI and the admin token to the product, plus
CORS to reach receiver-sim); a public browser simulation (not the real system); deploying to a
cloud server (costs money, needs rate limits and HTTPS first).
Why: No change to the tested product code, no new library, the API key stays in the Python
process and never reaches the browser. It listens on 127.0.0.1 only, answers only Host
127.0.0.1/localhost, and every POST needs the header `X-Dashboard: 1`, so another website cannot
press its buttons.
What it costs us: It is a demo tool with no automated tests. It was checked by hand on 2026-12-10:
worker killed with 50 SENDING -> 300 accepted, 300 received, 50 repeats, missing 0; PostgreSQL
stopped -> 20 requests refused with 503, the page kept working; after restart 320 accepted,
320 delivered, missing 0.

## Bugs found by failure testing

Failure test 4 stops PostgreSQL for 30 s while events keep arriving. API.md promises 503
("storage unavailable, retry later") in that case, because 503 tells the sender to send again,
and 500 means "our bug". On 2026-12-08, round 2 showed replies of 500 during the outage, and a
reported 202. Nothing was lost in any run (missing = 0). There were three separate causes.

### Bug 1: 500 instead of 503, path 1: the API-key check runs before Spring MVC
- **Where:** `ApiKeyAuthenticationFilter`, the security filter that looks up the API key in
  PostgreSQL on every `/v1/*` request.
- **Cause:** with PostgreSQL down, Hikari (the connection pool) waited 3 s for a connection and
  then threw `DataAccessResourceFailureException`. `ApiExceptionHandler` turns that exception into
  503, but it only sees exceptions from controllers. A filter runs BEFORE the controller layer, so
  the exception went straight to the servlet container, which answers 500.
- **Fix:** the filter catches the error itself, asks `StorageFailures.isUnavailable` whether it
  means "database unavailable", and if so writes a 503 ProblemDetail (no internal details) and stops.
  Any other error is thrown on, so real bugs are not hidden.
- **Covered by:** `ApiKeyAuthenticationFilterTest` (pool timeout, resource failure, shutdown: all
  503 and the request goes no further; an unrelated error is NOT turned into 503), and failure
  test 4, which records every status seen during the outage.

### Bug 2: 500 instead of 503, path 2: PostgreSQL ending connections while shutting down
- **Where:** anywhere a query is running at the moment PostgreSQL stops: the filter above and any
  controller (through `ApiExceptionHandler`).
- **Cause:** found after Bug 1 was fixed, because the next three rounds still showed a few 500s per
  outage. When PostgreSQL shuts down it ends open connections with SQL state 57P01 ("terminating
  connection due to administrator command"). Hibernate reports that as a generic
  `JpaSystemException`, not as a resource failure, so neither the filter's first fix nor
  `ApiExceptionHandler` recognised it.
- **Fix:** one shared rule, `StorageFailures.isUnavailable`, used by both the filter and
  `ApiExceptionHandler`. "Unavailable" means: a resource-failure exception, or any cause in the chain
  that is an `SQLException` whose SQL state starts with 08 (connection problem) or 57 (operator
  intervention, such as a shutdown). Other database errors, for example bad SQL (state 42), stay 500.
- **Covered by:** `StorageFailuresTest` (which errors count as unavailable and which do not),
  `ApiExceptionHandlerTest` (inside a controller: resource failure and shutdown give 503, bad SQL
  gives 500), the shutdown case in `ApiKeyAuthenticationFilterTest`, and failure test 4: in all three
  final rounds every reply during the outage was 503.

### Bug 3 (in the test script, not in Dakiya): requests judged by when they were SENT
- **What happened:** test 4 reported a 202 "while PostgreSQL was stopped", although every accepted
  event was delivered.
- **Cause:** a request sent a moment before `docker compose start postgres` waited up to 3 s for a
  database connection, got one after PostgreSQL was back, saved the event and correctly replied 202.
  The script put that request in the outage window because it was SENT then.
- **Why it mattered:** the plan's condition is "while it was stopped the API never replied 202",
  which is about what the API SAYS during the outage. Judged by send time, the test failed on correct
  behaviour. That is dangerous in two ways: a false alarm could push someone to "fix" correct code,
  and the test passed in round 1 only by luck (no request happened to straddle the restart), so a
  pass did not mean what it seemed to mean.
- **Fix:** `run.py` records when each reply ARRIVED and checks only replies received while the
  service was stopped. A real wrong 202 during the outage is still caught. All three rounds were run
  again after all three fixes (RESULTS.md).

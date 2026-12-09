# Testing

Dakiya has three kinds of test, from fast and narrow to slow and broad:

| Kind | What it checks | Needs | How often |
|------|----------------|-------|-----------|
| 1. JUnit tests | one mechanism at a time, against real PostgreSQL and Kafka | Docker (Testcontainers) | every build, `./mvnw verify`, and CI on every push |
| 2. Failure tests | the whole running system while something is broken on purpose | the Compose stack, fast profile | by hand, before a release |
| 3. Load tests | how long the sender waits, and how long delivery takes, under steady traffic | the Compose stack, normal profile | by hand, when comparing versions |

Rules for every test (from the build plan, Part B3):
- Never delete, skip or weaken a test to make it pass. Find the cause.
- Database and Kafka tests use real PostgreSQL and Kafka (Testcontainers), not mocks or an
  in-memory database.
- No fixed sleeps in JUnit tests: wait for a condition with Awaitility.
- RESULTS.md holds only numbers measured on this computer, copied from saved output.

On this laptop Docker has only about 2 GB of memory: stop the Compose stack
(`docker compose stop`) before running the JUnit tests.

---

## 1. JUnit tests

**What:** each important mechanism on its own: claiming rows, fencing, the sweeper, retries,
replay, signatures, URL safety, idempotency, error codes. Most tests start the real Spring
application against a real PostgreSQL 17.12 and Kafka 4.4.0 in throwaway Docker containers
(Testcontainers), and check the database rows directly.

**Why:** a mechanism like "a late result must not overwrite a newer one" is easy to break and
hard to see in a demo. A test that sets up exactly that situation catches it on every build.
Real PostgreSQL matters because the design depends on its features (`FOR UPDATE SKIP LOCKED`,
`ON CONFLICT`, `now()`); an in-memory database would not behave the same.

**How to run:**
```
docker compose stop        # free Docker memory first (this laptop)
./mvnw verify              # all modules; Git Bash. In PowerShell: .\mvnw.cmd verify
./mvnw -pl dakiya-server test -Dtest=FencingTest      # one class
```

Two kinds of Spring test context (Decision 11):
- `FullSystemTestBase`: profiles api + worker. Publisher, worker and sweeper run by themselves.
  Used for end-to-end tests.
- `ApiOnlyTestBase`: profile api only. The test calls the publisher, worker or sweeper by hand,
  step by step, so it can check each database state exactly.

`TestReceiver` is a small HTTP server inside the tests that can be slow, fail N times, redirect,
drip bytes or send a huge reply, and records every request with its headers.

| Test class | What it proves | Rule |
|------------|----------------|------|
| `DakiyaApplicationTest`, `DakiyaPropertiesValidationTest` | the app starts; bad settings stop it at startup | |
| `ApiKeyServiceTest`, `SecretCipherTest` | keys are random and hashed; secrets encrypt and decrypt; tampering fails | R11 |
| `ApiKeyAuthenticationFilterTest` | database unavailable during the API-key check gives 503, not 500; other errors are not hidden | |
| `ApiExceptionHandlerTest`, `StorageFailuresTest` | database unavailable or shutting down gives 503; bad SQL stays 500 | |
| `EndpointApiTest` | login, 401 and 404 rules, unsafe URLs give 400, the database holds neither key nor secret | R10 |
| `EventApiTest` | event and deliveries in one transaction; a failing delivery insert rolls back the event; idempotency; 409; 413 | R1 |
| `EventIdempotencyConcurrencyTest` | 50 identical requests at the same moment create exactly one event | |
| `PublishClaimServiceTest` | two publishers never claim the same row (20 repeats); future rows are not claimed; the window of 50 per endpoint; leases use the database clock | R3, R9 |
| `DeliveryPublisherTest` | the Kafka message arrives after the database shows QUEUED; a Kafka failure returns rows to PENDING | R3 |
| `PublishToKafkaEndToEndTest` | a new delivery becomes QUEUED through the scheduler | |
| `DeliveryApiTest` | list newest first with a cursor, status filter, summary; another sender cannot see them | R10 |
| `DeliveryWorkerTest` | DELIVERED with one attempt row; the same Kafka message twice sends ONE request; bad IDs skipped; permits returned | R4 |
| `FencingTest` | a claim needs QUEUED; a late result from an old attempt changes nothing | R5, R6 |
| `LeaseSweepServiceTest` | expired SENDING goes back to PENDING (attempt recorded as LEASE_EXPIRED) or to DEAD; expired QUEUED goes back to PENDING without counting an attempt; sweeping twice does not double count | R8 |
| `NoConnectionHeldDuringHttpTest` | a database pool of 2 and a receiver taking 4 s (longer than the 3 s pool timeout): 20 deliveries still succeed | R7 |
| `EndToEndDeliveryTest` | API to outbox to Kafka to worker to receiver; signature verified; attempt visible in the API | |
| `RetryPolicyTest` | each delay within 20 %; 6 attempts per cycle; the 6th failure gives up; after a replay the delays restart | |
| `RetryAndReplayTest` | fails twice then succeeds (3 attempt rows, same webhook-id); always failing becomes DEAD after exactly 6; replay continues from attempt 7; 409 and 404 | R5 |
| `ReplayConcurrencyTest` | two replays at the same moment: only one succeeds | |
| `WebhookSenderTest` | 2xx is success; errors are not retried by the HTTP client; timeouts; a dripping server is stopped by the hard deadline; a huge reply is not read; redirects not followed; unsafe IPs and DNS rebinding blocked | R7 |
| `SignatureServiceTest` | matches the official Standard Webhooks test vector; one changed character or timestamp changes it | |
| `UrlGuardTest` | refuses localhost, 127.0.0.1, 10/8, 172.16/12, 192.168/16, 169.254.169.254, 0.0.0.0, 100.64/10, [::1], [fc00::1], [::ffff:127.0.0.1], ftp, user:pass; allows a public address (fake resolver, no internet) | |
| receiver-sim `ReceiverControllerTest`, `SignatureVerifierTest` | modes, stats, /hits; signatures checked in constant time; old or future timestamps and wrong keys refused | |

---

## 2. Failure tests (`tests/failure/run.py`)

**What:** five scripted outages against the real running system (Docker Compose, fast profile).
For each one the script:
1. checks that the stack runs with the fast profile and is healthy;
2. resets receiver-sim and creates a NEW sender and endpoint;
3. sends events and remembers the event ID of every 202 reply (the "accepted" set);
4. breaks something with `docker compose`;
5. repairs it in a `finally` block, so nothing stays broken even if the script fails;
6. waits until nothing is PENDING, QUEUED or SENDING (at most 10 minutes);
7. computes `missing = accepted IDs - IDs the receiver recorded`;
8. prints PASS or FAIL and saves a JSON report in `tests/failure/output/` (not in Git).

A test passes only if missing = 0, DEAD = 0, and its own condition holds.

**Why:** the JUnit tests prove each mechanism alone. Only the real system, with real processes
being killed, shows that the mechanisms work together, which is Dakiya's promise: once it says
202, the message is delivered or ends DEAD with a reason, never silently lost.

| # | What breaks | Why this test | Its own condition |
|---|-------------|---------------|-------------------|
| 1 | receiver DOWN while 1,000 events are sent; HEALTHY after 20 s | retries must bring every message through an outage | all 1,000 unique IDs arrive |
| 2 | `docker compose kill app-worker` while deliveries are SENDING (receiver takes 1 s) | leases and the sweeper must recover work from a dead worker | at least one delivery was SENDING at the kill |
| 3 | Kafka stopped for 60 s while 20 events/s arrive for 90 s | the outbox must keep accepting while the broker is down | every reply received during the outage was 202 |
| 4 | PostgreSQL stopped for 30 s while 20 events/s arrive for 60 s | we must never say 202 for something we could not save | no reply received during the outage was 202 (the report also lists every status seen) |
| 5 | receiver in LOSE_REPLY mode: it keeps the message but never answers in time (50 events) | shows why repeats happen and why `webhook-id` matters | 50 unique IDs, every one received at least twice |

Outages are judged by when each REPLY arrived, not when the request was sent (DECISIONS.md,
"Bugs found by failure testing", Bug 3).

**How to run:**
```
docker compose -f compose.yml -f compose.fast.yml up -d --build
python tests/failure/run.py --all          # all five, about 5 minutes
python tests/failure/run.py --test 2       # one test
```
The script reads the admin token from `.env` and never prints it. It uses only the Python
standard library. Results: RESULTS.md, "Phase 8 failure tests".

---

## 3. Load tests (`tests/load/`)

**What:** `events.js` (k6) sends a CONSTANT number of `POST /v1/events` per second for 60 s
(constant arrival rate), so a slow server shows up as slow replies and dropped iterations, not
as fewer requests. k6 runs in Docker on the Compose network and calls `app-api:8080` directly.
`run_load.py` creates a new sender for each run, runs k6 three times, and reports the middle run
(median p95). With `--e2e` (Dakiya only) it also waits until the backlog is empty and reads the
end-to-end time (`created_at` to `delivered_at`, database clock) from PostgreSQL.

**Why:** to measure, not guess, the trade-off of the design: the sender should wait much less
than with direct delivery (v0-direct), while delivery itself takes longer. And to find where this
laptop's limits are.

**How to run:**
```
docker compose up -d --build                                        # normal profile, NOT fast
python tests/load/run_load.py --rate 100 --delay-ms 200 --runs 3 --label dakiya --e2e
```
To compare with v0-direct, build tag `v0-direct` in a `git worktree` and start it as a separate
Compose project (`-p dakiya-v0`), with the Dakiya stack stopped; then run `run_load.py` without
`--e2e` and with `--network dakiya-v0_default`. Never run both stacks at once.
Output: `tests/load/output/` (not in Git). Results and their limits: RESULTS.md.

---

## What none of these tests prove
- Behaviour on several machines, with replicated Kafka or PostgreSQL, or across a real network.
- Network partitions, clock jumps, or a disk being lost for good.
- Very long outages (hours), or several failures at the same time.
- Throughput on proper hardware: the load numbers come from one laptop with about 2 GB for Docker.

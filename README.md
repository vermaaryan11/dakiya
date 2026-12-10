# Dakiya

Dakiya ("postman" in Hindi) is a webhook delivery service: a sender hands it an event once, and
Dakiya keeps trying until every subscribed receiver has it, or marks it DEAD with a reason and a
replay button.

## The problem
- A payment app (the sender) must tell a food app (the receiver) "payment succeeded".
- Calling the receiver directly makes the sender as slow as the receiver, and loses the message when the receiver is down.
- Retrying is harder than it looks: crashes happen between "sent" and "saved", and retries create duplicates.
- Dakiya replies `202` after saving the event, then delivers it at-least-once, always with the same ID, so the receiver can ignore repeats.

## Architecture
```mermaid
flowchart LR
    S[Sender<br/>PayApp] -- "POST /v1/events<br/>202 after saving" --> API
    subgraph Dakiya
      API[API<br/>profile api] -- "ONE transaction:<br/>event + deliveries" --> PG[(PostgreSQL<br/>the truth)]
      PUB[Publisher] -- "claim due rows<br/>SKIP LOCKED, COMMIT" --> PG
      PUB -- "delivery ID only" --> K[[Kafka<br/>dakiya.deliveries]]
      K --> W[Worker<br/>virtual threads]
      W -- "claim, then save result<br/>(fenced)" --> PG
      SW[Sweeper] -- "free expired leases" --> PG
    end
    W -- "signed POST<br/>webhook-id / -timestamp / -signature" --> R[Receiver<br/>FoodApp]
```
The API and the worker side (publisher, worker, sweeper) are the same Spring Boot jar started
with different profiles. PostgreSQL holds every state; Kafka only carries delivery IDs.
Details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Results
Measured on one laptop (i5-13500H, 16 GB, Docker with about 2 GB), k6 at a constant rate for 60 s,
middle of three runs. "API p95" is how long the **sender** waited for `POST /v1/events`.
`v0-direct` is the first version, which called the receiver inside the request.

| Setting | v0-direct API p95 | Dakiya API p95 | Dakiya end-to-end p50 / p95 | Delivered / DEAD |
|---|---|---|---|---|
| 50 req/s, 200 ms receiver | 211.1 ms | 15.8 ms | 283.6 / 335.4 ms | 3000 / 0 |
| 100 req/s, 200 ms receiver | 208.0 ms | 25.3 ms | 319.0 / 4,045.2 ms | 6000 / 0 |
| 200 req/s, 200 ms receiver | 207.5 ms (1,003 requests dropped) | 59.8 ms | 28,293.2 / 40,309.2 ms | 12001 / 0 |
| 100 req/s, 2 s receiver | 2,125.3 ms (29 dropped) | 21.2 ms | 98,858.8 / 186,323.8 ms | 6005 / 0 |

| Failure test (fast profile, 3 rounds each) | Accepted | Missing | DEAD |
|---|---|---|---|
| receiver down, worker killed, Kafka stopped, PostgreSQL stopped, replies lost | 11,333 | 0 | 0 |

What this shows: the sender's wait no longer depends on the receiver, and no accepted event was
lost in these tests. What it does **not** show: faster delivery (end-to-end is slower than a direct
call), that this laptop sustains 200 req/s (the backlog grew), or anything about a cluster.
Two runs stalled and are reported too. Read
[Limitations of these results](docs/RESULTS.md#limitations-of-these-results) before quoting a number;
all numbers, commands and the spread across runs are in [docs/RESULTS.md](docs/RESULTS.md).

## Run it
Needs Docker Desktop (running), Git and curl. The commands are Bash: on Windows use Git Bash, not
PowerShell. From the project folder:
```bash
cp .env.example .env
# Replace the three "change-me" values with random ones, for example:
sed -i "s|^POSTGRES_PASSWORD=.*|POSTGRES_PASSWORD=$(openssl rand -hex 16)|; \
        s|^DAKIYA_ADMIN_TOKEN=.*|DAKIYA_ADMIN_TOKEN=$(openssl rand -hex 32)|; \
        s|^DAKIYA_MASTER_KEY=.*|DAKIYA_MASTER_KEY=$(openssl rand -base64 32)|" .env
docker compose up -d --build --wait   # PostgreSQL, Kafka, API, worker, receiver-sim; first build takes minutes
curl http://127.0.0.1:8080/actuator/health   # {"groups":["liveness","readiness"],"status":"UP"}
```
On Windows, use `127.0.0.1`, not `localhost` (see [docs/RUNBOOK.md](docs/RUNBOOK.md)).
Never commit `.env`; it is in `.gitignore`.

## Try it
```bash
ADMIN=$(grep DAKIYA_ADMIN_TOKEN .env | cut -d= -f2)

# 1. Register a sender. The reply holds "apiKey"; it is shown only once.
curl -s -X POST 127.0.0.1:8080/admin/applications -H "X-Admin-Token: $ADMIN" \
  -H "Content-Type: application/json" -d '{"name":"PayApp"}'
KEY=dak_...        # paste the whole apiKey value from the reply above

# 2. Register a receiver (receiver-sim plays FoodApp); the reply holds its signing secret
curl -s -X POST 127.0.0.1:8080/v1/endpoints -H "Authorization: Bearer $KEY" \
  -H "Content-Type: application/json" \
  -d '{"url":"http://receiver-sim:9090/hook","eventTypes":["payment.success"]}'

# 3. Send an event
curl -s -X POST 127.0.0.1:8080/v1/events -H "Authorization: Bearer $KEY" \
  -H "Content-Type: application/json" -H "Idempotency-Key: order-17-paid" \
  -d '{"type":"payment.success","data":{"orderId":17,"amount":499}}'

# 4. See it delivered (within a second or two)
curl -s 127.0.0.1:8080/v1/deliveries/summary -H "Authorization: Bearer $KEY"   # "DELIVERED":1
curl -s 127.0.0.1:9090/stats                                                   # "uniqueIds":1

# 5. Break the receiver and send another event: it is retried, then becomes DEAD
curl -s -X PUT 127.0.0.1:9090/control -H "Content-Type: application/json" -d '{"mode":"DOWN"}'
curl -s -X POST 127.0.0.1:8080/v1/events -H "Authorization: Bearer $KEY" \
  -H "Content-Type: application/json" -H "Idempotency-Key: order-18-paid" \
  -d '{"type":"payment.success","data":{"orderId":18,"amount":99}}'
curl -s "127.0.0.1:8080/v1/deliveries?status=DEAD" -H "Authorization: Bearer $KEY"   # copy "id"

# 6. Repair the receiver, then replay the DEAD delivery
curl -s -X PUT 127.0.0.1:9090/control -H "Content-Type: application/json" -d '{"mode":"HEALTHY"}'
curl -s -X POST 127.0.0.1:8080/v1/deliveries/<id>/replay -H "Authorization: Bearer $KEY"
curl -s 127.0.0.1:8080/v1/deliveries/summary -H "Authorization: Bearer $KEY"   # "DELIVERED":2
```
With the normal profile retries wait 1 m, 5 m, 30 m, 2 h, 8 h, so step 5 takes about 11 hours.
For a demo, first restart with short waits (2 s, 5 s, 10 s, 20 s, 40 s; DEAD after about 90 s):
`docker compose -f compose.yml -f compose.fast.yml up -d --build --wait`.
Full API: [docs/API.md](docs/API.md), including how a receiver verifies the signature.
Stop with `docker compose stop` (keeps the data).

### Watch it live
`python tests/demo/dashboard.py`, then open http://127.0.0.1:8090. One page shows the deliveries
moving PENDING -> QUEUED -> SENDING -> DELIVERED / DEAD every second, and "accepted vs received vs
missing". Its buttons send events, break the receiver, kill and start the worker, stop and start
Kafka or PostgreSQL, and replay DEAD deliveries. It needs Python 3 and the stack running (the fast
profile makes recovery take seconds). See [DECISIONS.md, Decision 21](docs/DECISIONS.md#decision-21-a-local-live-dashboard-as-a-demo-tool-2026-12-10).

## What breaks -> what happens
"Lease" = a time limit on a claim. If the claimer has not finished by then, the sweeper
(`LeaseSweepService`) takes the row back.

| What breaks | What happens | Shown by |
|---|---|---|
| API crashes **before** its commit | The one transaction rolls back: no event, no deliveries, and no 202 was sent, so nothing was promised. The sender retries with the same `Idempotency-Key`. | `EventApiTest` (a failed delivery insert leaves no event) |
| API crashes **after** its commit, before anything reaches Kafka | Nothing is lost: the API never talks to Kafka. The deliveries are PENDING in PostgreSQL and the publisher picks them up on its next run. | `EndToEndDeliveryTest` |
| Publisher crashes after marking rows QUEUED, before sending to Kafka | The rows stay QUEUED until their lease ends (60 s); the sweeper makes them PENDING again without counting an attempt. | `LeaseSweepServiceTest` |
| Worker crashes while sending | The row stays SENDING with a 30 s lease; the sweeper records `LEASE_EXPIRED` and makes it PENDING; it is sent again with the same `webhook-id`. | failure test 2 (50 in flight at the kill, all arrived) |
| Crash after sending, before saving the result | Same path as above: the receiver may get it twice, same `webhook-id`. | failure test 4, round 3 (one delivery arrived twice) |
| Kafka down | The API keeps replying 202 (it only writes to PostgreSQL). IDs Kafka does not confirm go back to PENDING and are published after Kafka returns. | failure test 3 (every reply during the outage was 202); `DeliveryPublisherTest` |
| PostgreSQL down | The API replies 503, so nothing new is promised. Results a worker could not save are recovered by the lease and sent again. | failure test 4 (every reply during the outage was 503); `ApiExceptionHandlerTest`, `ApiKeyAuthenticationFilterTest` |
| Receiver down | Attempts fail and are retried with growing, jittered delays; after 6 failures DEAD, replayable. | failure test 1; `RetryAndReplayTest` |
| Reply lost (receiver got it, we timed out) | Retried; the receiver sees the same `webhook-id` again and can ignore it. | failure test 5 (every ID arrived at least twice) |
| A slow worker's result arrives after its lease ended | Fencing on `attempt_count`: the late result is ignored. | `FencingTest` |
| One receiver very slow | It can hold at most 50 deliveries in flight; other receivers keep flowing. | `PublishClaimServiceTest` |

## System design principles
Each row names the class that does it; open that class to see the code.

| Principle | In one sentence | Where |
|---|---|---|
| Single source of truth | Every delivery state lives in PostgreSQL; Kafka only carries a delivery ID, so losing Kafka's data loses no state. | `PublishClaimService`, `DeliveryClaimService` |
| Asynchronous processing | The API saves and replies 202; the HTTP call to the receiver happens later in a worker. | `EventService`, `DeliveryWorker` |
| Transactional outbox | The event and its delivery rows are inserted in one `@Transactional` method, so "accepted" and "will be sent" cannot disagree. | `EventService` |
| At-least-once + idempotency | Deliveries may repeat but always carry the event ID as `webhook-id`; senders get the same event back for a repeated `Idempotency-Key` (`ON CONFLICT DO NOTHING`). | `DeliveryWorker`, `EventService` |
| Leases | Every claim sets `lease_until = now() + ...` from the database clock; nobody has to promise to finish. | `PublishClaimService`, `DeliveryClaimService`, `LeaseSweepService` |
| Fencing | A result is saved only `WHERE status = 'SENDING' AND attempt_count = <claimed number>`, so a late result changes nothing. | `DeliveryResultService` |
| SKIP LOCKED | The publisher claims due rows with `FOR UPDATE OF d SKIP LOCKED`, so two publishers never wait for or claim the same row. | `PublishClaimService` |
| Backoff with jitter | Retry delays grow (1 m to 8 h) and each moves randomly by up to 20 %, so failed messages do not all return at once. | `RetryPolicy` |
| Dead-letter and replay | After the last attempt a delivery is DEAD with its last error; replay gives it a new cycle by raising `max_attempts`, never lowering `attempt_count`. | `DeliveryResultService`, `ReplayService` |
| Bulkheads and backpressure | Each endpoint gets at most 50 in flight (bulkhead); a 300-permit semaphore makes the Kafka listener wait when the worker is full (backpressure). | `PublishClaimService`, `DeliveryWorker` |
| No network calls inside transactions | Claim and save-result are two short transactions; the HTTP call runs between them without a database connection. | `DeliveryWorker`, `NoConnectionHeldDuringHttpTest` |
| Graceful degradation | Kafka down: the API still accepts; PostgreSQL down: a clear 503 instead of a 500 or a false 202. | `DeliveryPublisher`, `StorageFailures` |
| Defence in depth | URLs are checked at registration and again at connect time, redirects are off, bodies are capped at 256 KB, and every request is HMAC-signed. | `UrlGuard`, `SafeDnsResolver`, `HttpClientConfig`, `RequestSizeLimitFilter`, `SignatureService` |
| Tenant isolation | Every query made for a sender is filtered by that sender's `application_id`. | `DeliveryQueryService`, `ReplayService`, `EndpointService` |
| Stateless scaling | The API keeps no session state, and workers share the Kafka group `dakiya-workers` over 6 partitions, so more copies can be started. Only one worker copy was ever tested. | `SecurityConfig`, `DeliveryListener` |

## Key design decisions
- [Transactional outbox](docs/DECISIONS.md#decision-9-transactional-outbox-2026-12-08): the event and its deliveries are saved in one transaction; a publisher moves them to Kafka.
- [Leases](docs/DECISIONS.md#decision-12-leases-instead-of-the-worker-promises-to-finish-2026-12-08) and the sweeper instead of trusting workers to finish.
- [Fencing with attempt_count](docs/DECISIONS.md#decision-13-fencing-with-attempt_count-2026-12-08): late results cannot overwrite newer ones.
- [Fair per-endpoint window and Little's Law](docs/DECISIONS.md#decision-14-fair-sharing-with-a-per-endpoint-window-littles-law-2026-12-08).
- [Retries with jitter; replay never lowers attempt_count](docs/DECISIONS.md#decision-15-retries-dead-and-replay-2026-12-08).
- [Standard Webhooks signatures](docs/DECISIONS.md#decision-16-signature-details-2026-12-08) and [SSRF checks at registration and at connect time](docs/DECISIONS.md#decision-17-url-safety-ssrf-is-checked-twice-2026-12-08).
- [Bugs found by failure testing](docs/DECISIONS.md#bugs-found-by-failure-testing): two code paths that answered 500 instead of 503 while PostgreSQL was down.

## Limitations and what I would change at 100x traffic
What it does not do today:
- At-least-once, not exactly-once: receivers must deduplicate by `webhook-id`.
- No ordering guarantee, not even per endpoint.
- End-to-end delivery is slower than a direct call (publisher polling, Kafka hop); what gets faster is the sender's wait.
- Measured only on one laptop with about 2 GB for Docker. On it, delivery fell behind at 200 req/s.
- No secret rotation API, no endpoint deletion or pausing, no UI.

At 100 times the traffic, in the order I expect things to break:

| Limit today | Why it matters at 100x | What I would change |
|---|---|---|
| One PostgreSQL, one Kafka broker (replication factor 1) | Either one failing stops the system, and a lost disk loses data. | PostgreSQL with a streaming replica and failover; 3 Kafka brokers with replication factor 3. |
| PostgreSQL write load | Every event is several writes (event, deliveries, QUEUED, SENDING, result, attempt row). The database is the first thing to saturate. | Batch the status updates, partition `deliveries` by time, and measure before adding anything else. |
| No per-sender rate limit | One sender can fill the database and the queue for everyone. | A token bucket per application at the API, returning 429. |
| Tables are never cleaned up | `events`, `deliveries` and `delivery_attempts` grow forever, and indexes slow down. | A retention job, or time-partitioned tables dropped after N days. |
| No ordering | Some receivers need "created" before "updated". | An optional per-endpoint ordered mode (one in flight per key), at a cost in speed. |
| No metrics dashboard | Today I find problems by reading logs and SQL. | Metrics for backlog size, DEAD count, delivery latency and per-endpoint failure rate, with alerts. |

## Tests
Needs JDK 21 or newer (for `./mvnw`), Docker running (Testcontainers starts PostgreSQL and Kafka),
and Python 3 (for the failure tests).
```bash
docker compose stop                                   # Docker has little memory on this laptop
./mvnw verify                                         # JUnit tests, Testcontainers for PostgreSQL and Kafka
docker compose -f compose.yml -f compose.fast.yml up -d --build --wait
python tests/failure/run.py --all                     # five failure tests against the real stack
```
CI runs `./mvnw verify` on every push ([.github/workflows/ci.yml](.github/workflows/ci.yml)).
More: [docs/TESTING.md](docs/TESTING.md), [docs/RESULTS.md](docs/RESULTS.md),
[docs/RUNBOOK.md](docs/RUNBOOK.md), [docs/DATABASE.md](docs/DATABASE.md).

Built with Java 21, Spring Boot 4.2, PostgreSQL 17, Kafka 4.4 (KRaft), Apache HttpClient 5,
Testcontainers 2, k6.

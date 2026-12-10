# Dakiya

**A webhook delivery service that does not lose messages.**

Dakiya ("postman" in Hindi) sits between two apps. A sender hands it an event once; Dakiya saves
it, replies at once, and keeps trying until every subscribed receiver has it, or marks it DEAD
with the reason and a replay button.

![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17-336791)
![Kafka](https://img.shields.io/badge/Kafka-4.4%20KRaft-231F20)
![Tests](https://img.shields.io/badge/tests-162%20JUnit%20%2B%20Testcontainers-blue)
![Failure tests](https://img.shields.io/badge/failure%20tests-0%20of%2011%2C333%20lost-brightgreen)

---

## The problem
- A payment app (the sender) must tell a food app (the receiver): "order 17 was paid".
- Calling the receiver directly makes the sender as slow as the receiver, and **loses the message** when the receiver is down.
- Retrying is harder than it looks: machines crash between "sent" and "saved", and retries create duplicates.
- Dakiya replies `202` only **after** saving the event, then delivers it at-least-once, always with the same ID, so the receiver can ignore repeats.

## Architecture
```mermaid
flowchart LR
    S[Sender<br/>PayApp] -- "POST /v1/events<br/>202 after saving" --> API
    subgraph Dakiya
      API[API] -- "ONE transaction:<br/>event + deliveries" --> PG[(PostgreSQL<br/>the truth)]
      PUB[Publisher] -- "claim due rows<br/>SKIP LOCKED, COMMIT" --> PG
      PUB -- "delivery ID only" --> K[[Kafka]]
      K --> W[Worker<br/>virtual threads]
      W -- "claim, then save result<br/>(fenced)" --> PG
      SW[Sweeper] -- "free expired leases" --> PG
    end
    W -- "signed POST<br/>webhook-id / -timestamp / -signature" --> R[Receiver<br/>FoodApp]
```
- **PostgreSQL is the single source of truth.** Every delivery state lives there; Kafka only carries delivery IDs.
- The API and the worker side (publisher, worker, sweeper) are the same Spring Boot application started with different profiles.
- Each delivery moves `PENDING -> QUEUED -> SENDING -> DELIVERED / DEAD`, and every move is a conditional `UPDATE`, so two processes can never both win.

## Results
Measured on one laptop (Intel i5-13500H, 16 GB RAM, Docker with about 2 GB), k6 at a constant rate
for 60 s, middle of three runs. **"API p95" is how long the sender waited** for `POST /v1/events`.
`v0-direct` is my first version, which called the receiver inside the sender's request.

| Setting | v0-direct API p95 | Dakiya API p95 | Dakiya end-to-end p50 / p95 | Delivered / DEAD |
|---|---|---|---|---|
| 50 req/s, 200 ms receiver | 211.1 ms | 15.8 ms | 283.6 / 335.4 ms | 3000 / 0 |
| 100 req/s, 200 ms receiver | 208.0 ms | 25.3 ms | 319.0 / 4,045.2 ms | 6000 / 0 |
| 200 req/s, 200 ms receiver | 207.5 ms (1,003 requests dropped) | 59.8 ms | 28,293.2 / 40,309.2 ms | 12001 / 0 |
| 100 req/s, 2 s receiver | 2,125.3 ms (29 dropped) | 21.2 ms | 98,858.8 / 186,323.8 ms | 6005 / 0 |

| Failure tests (5 scenarios x 3 rounds) | Accepted (202) | Missing | DEAD |
|---|---|---|---|
| receiver down, worker killed, Kafka stopped, PostgreSQL stopped, replies lost | 11,333 | 0 | 0 |

**What this shows:** the sender's wait no longer depends on the receiver, and no accepted event was
lost in these tests.

**What it does not show:**
- **Faster delivery.** End-to-end is slower than a direct call (p50 283.6 ms vs 207.9 ms at 50 req/s): each message waits for the publisher and passes through Kafka. That is the trade-off.
- **200 req/s sustained on this laptop.** Dakiya accepted the requests, but delivery fell behind (backlog cleared 40.4 s after the run ended).
- **Typical numbers for every run.** Two of the 12 Dakiya runs stalled (for example API p95 of 29,992.4 ms with 30.3 % errors); both are reported, not hidden. The logs point to the whole Docker VM running short of memory, but that was not proven.
- **Anything about a cluster.** One machine, one Kafka broker, one database, three runs of 60 s per setting.

**A prediction that matched:** with at most 50 deliveries in flight per receiver and a 2 s receiver,
Little's Law gives 50 / 2 s = 25 deliveries per second, which predicts 180.2 s of backlog after
6,005 events. Measured: 194.9 s.

## What breaks -> what happens
"Lease" = a time limit on a claim. If the claimer has not finished by then, a sweeper takes the work back.

| What breaks | What happens | Shown by |
|---|---|---|
| API crashes **before** its commit | The one transaction rolls back: no event, no deliveries, and no 202 was sent, so nothing was promised. The sender retries with the same `Idempotency-Key`. | JUnit test |
| API crashes **after** its commit | Nothing is lost: the API never talks to Kafka. The deliveries wait as PENDING in PostgreSQL for the publisher. | JUnit test |
| Publisher crashes after marking rows QUEUED, before sending to Kafka | The rows stay QUEUED until their lease ends; the sweeper makes them PENDING again without counting an attempt. | JUnit test |
| Worker crashes while sending | The row stays SENDING until its lease ends; the sweeper records `LEASE_EXPIRED` and it is sent again with the same `webhook-id`. | Failure test: 50 in flight at the kill, all arrived |
| Crash after sending, before saving the result | Same path: the receiver may get it twice, with the same `webhook-id`. | Failure test: seen once in a database outage round |
| Kafka down | The API keeps replying 202 (it only writes to PostgreSQL). IDs Kafka does not confirm go back to PENDING. | Failure test: every reply during the outage was 202 |
| PostgreSQL down | The API replies 503, so nothing new is promised. Unsaved results are recovered by the lease. | Failure test: every reply during the outage was 503 |
| Receiver down | Retried with growing, jittered delays; after 6 failures DEAD, and replayable. | Failure test + JUnit test |
| Reply lost (receiver got it, Dakiya timed out) | Retried; the receiver sees the same `webhook-id` again and can ignore it. | Failure test: every ID arrived at least twice |
| A slow worker's result arrives after its lease ended | Fencing on `attempt_count`: the late result is ignored. | JUnit test |
| One receiver very slow | It holds at most 50 deliveries in flight; other receivers keep flowing. | JUnit test |

Failure testing also found two real bugs: while PostgreSQL was down, two code paths answered `500`
instead of `503`. Both were fixed and are now covered by tests.

## System design principles
| Principle | How Dakiya uses it |
|---|---|
| Single source of truth | Every delivery state lives in PostgreSQL; Kafka only carries an ID, so losing Kafka's data loses no state. |
| Asynchronous processing | The API saves and replies 202; the HTTP call to the receiver happens later in a worker. |
| Transactional outbox | The event and its delivery rows are inserted in one transaction, so "accepted" and "will be sent" cannot disagree. |
| At-least-once + idempotency | Deliveries may repeat but always carry the same `webhook-id`; a repeated `Idempotency-Key` from a sender returns the same event (`INSERT ... ON CONFLICT DO NOTHING`). |
| Leases | Every claim sets an expiry from the database clock; nobody has to promise to finish. |
| Fencing | A result is saved only `WHERE status = 'SENDING' AND attempt_count = <claimed number>`, so a late result changes nothing. |
| SKIP LOCKED | The publisher claims rows with `FOR UPDATE SKIP LOCKED`, so two publishers never wait for or claim the same row. |
| Backoff with jitter | Retry delays grow (1 m, 5 m, 30 m, 2 h, 8 h) and each moves randomly by up to 20 %. |
| Dead-letter and replay | After the last attempt a delivery is DEAD with its last error; replay gives it a new cycle without ever lowering `attempt_count`. |
| Bulkheads and backpressure | At most 50 in flight per receiver; a 300-permit semaphore makes the Kafka listener wait when the worker is full. |
| No network calls inside transactions | Claim and save-result are two short transactions; the HTTP call runs between them without a database connection. |
| Graceful degradation | Kafka down: the API still accepts. PostgreSQL down: a clear 503, never a false 202. |
| Defence in depth | SSRF checks at registration and again at connect time (DNS rebinding), no redirects, 256 KB body limit, HMAC-SHA256 signatures (Standard Webhooks). |
| Tenant isolation | Every query made for a sender is filtered by that sender's application ID. |
| Stateless scaling | No session state; workers share one Kafka consumer group over 6 partitions. Only one worker copy was tested. |

## The API in action
```bash
# Send an event (the sender's API key was issued by an admin)
curl -X POST 127.0.0.1:8080/v1/events -H "Authorization: Bearer $KEY" \
  -H "Content-Type: application/json" -H "Idempotency-Key: order-17-paid" \
  -d '{"type":"payment.success","data":{"orderId":17,"amount":499}}'
# 202 {"eventId":"96d3db04-...","duplicate":false,"deliveries":1}

curl 127.0.0.1:8080/v1/deliveries/summary -H "Authorization: Bearer $KEY"
# {"PENDING":0,"QUEUED":0,"SENDING":0,"DELIVERED":1,"DEAD":0}

# A DEAD delivery (receiver was down for all 6 attempts) can be replayed
curl -X POST 127.0.0.1:8080/v1/deliveries/<id>/replay -H "Authorization: Bearer $KEY"
# 202 {"id":"ad2333e9-...","status":"PENDING"}
```
Every request to a receiver carries `webhook-id`, `webhook-timestamp` and `webhook-signature`
headers, so the receiver can check that it came from Dakiya and drop repeats.

## How it was tested
- **162 automated tests** (JUnit 5), using Testcontainers to run real PostgreSQL and Kafka, in CI.
  They cover races (two publishers, two replays at once), fencing, leases, retries, idempotency,
  signatures, SSRF and the "no database connection during HTTP" rule.
- **5 failure tests** against the full Docker Compose system, each run 3 times: stop the receiver,
  kill the worker mid-send, stop Kafka for 60 s, stop PostgreSQL for 30 s, lose every reply. A test
  passes only if every event that got a 202 reached the receiver and none ended DEAD.
- **Load tests** with k6, comparing Dakiya against the first direct-call version.

## Limitations and what I would change at 100x traffic
Today:
- At-least-once, not exactly-once: receivers must deduplicate by `webhook-id`.
- No ordering guarantee, not even per receiver.
- Measured only on one laptop; there, delivery fell behind at 200 req/s.
- No secret rotation API, no endpoint pausing, no UI.

At 100 times the traffic, in the order I expect things to break:

| Limit today | Why it matters at 100x | What I would change |
|---|---|---|
| One PostgreSQL, one Kafka broker | Either one failing stops the system; a lost disk loses data. | A PostgreSQL replica with failover; 3 Kafka brokers with replication factor 3. |
| PostgreSQL write load | Each event is several writes (event, deliveries, status changes, attempt rows). | Batch status updates, partition the deliveries table by time, measure first. |
| No per-sender rate limit | One sender can fill the system for everyone. | A token bucket per sender, returning 429. |
| Tables are never cleaned up | History grows forever and indexes slow down. | A retention job or time-partitioned tables. |
| No ordering | Some receivers need "created" before "updated". | An optional ordered mode per receiver, at a cost in speed. |
| No metrics dashboard | Problems are found by reading logs and SQL. | Metrics and alerts for backlog, DEAD count, latency and failure rate. |

## Built with
Java 21 (virtual threads), Spring Boot 4.2, PostgreSQL 17, Apache Kafka 4.4 (KRaft), Flyway,
Apache HttpClient 5, Testcontainers 2, Docker Compose, k6, Python (failure-test harness).

## Source code
This repository is the project overview. The source code (Java services, tests, Docker Compose
setup, failure and load test scripts) is not published here; it is available on request.

---
Built by **Aryan Verma**.

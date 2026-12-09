# Interview guide

Every number here comes from [RESULTS.md](RESULTS.md). If a number is not there, do not say it.

## 30-second explanation
Dakiya is a webhook delivery service. A sender like a payment app gives it an event; Dakiya
saves it in PostgreSQL together with one delivery task per receiver, in one transaction, and
replies 202. A publisher moves due tasks to Kafka, workers send signed HTTP requests, and
failures are retried with backoff until the message is delivered or marked DEAD with a replay
button. In my failure tests (receiver down, worker killed, Kafka stopped, PostgreSQL stopped,
replies lost, three rounds each) 0 of 11,333 accepted events were lost.

## 2-minute explanation
1. **Problem.** Calling the receiver inside the sender's request makes the sender as slow as
   the receiver and loses the message when the receiver is down. My first version (tag
   `v0-direct`) did exactly that, and I measured it: the sender waited about as long as the receiver.
2. **Accept.** `POST /v1/events` inserts the event and its deliveries in ONE transaction, the
   transactional outbox, and replies 202. Idempotency keys make retries by the sender safe.
3. **Publish.** A publisher claims due rows with `FOR UPDATE SKIP LOCKED`, marks them QUEUED
   with a lease, commits, and only then sends the delivery IDs to Kafka.
4. **Deliver.** A worker claims a row (`QUEUED -> SENDING`, `attempt_count + 1`), sends the
   HTTP request on a virtual thread without holding a database connection, and saves the result
   only if `attempt_count` still matches: that is fencing.
5. **Recover.** Every claim has a lease. A sweeper frees rows whose lease ran out, so a crashed
   worker's work is retried. Retries use growing delays with jitter; after six attempts the
   delivery is DEAD and can be replayed.
6. **Secure.** Standard Webhooks HMAC signatures, SSRF checks at registration and at connect
   time, encrypted endpoint secrets, hashed API keys.
7. **Proof.** JUnit tests with Testcontainers (real PostgreSQL and Kafka) in CI, five failure tests
   on the real stack run three times, and a load comparison against v0: at 50 req/s the sender's
   p95 went from 211.1 ms to 15.8 ms. Delivery itself got slower (end-to-end p50 283.6 ms vs 207.9 ms):
   that is the trade-off.

## 5-minute explanation (add to the 2-minute one)
- **The state machine** PENDING -> QUEUED -> SENDING -> DELIVERED / DEAD, and who may move
  each transition (docs/DATABASE.md). Every transition is a conditional UPDATE, so two actors can
  never both succeed.
- **Why commit before Kafka:** if we sent first, a worker could read the ID before our commit and
  find the row still PENDING.
- **Crash walk-through:** pick any point (README "What breaks -> what happens") and show which
  lease or transaction brings the message back.
- **Fairness:** at most 50 in-flight deliveries per endpoint. Little's Law: 50 / 0.2 s = 250 per
  second for a 200 ms receiver, 50 / 2 s = 25 per second for a 2 s receiver. With a 2 s receiver
  and 6,005 events, that predicts 180.2 s of backlog after sending stops; I measured 194.9 s.
- **Trade-off:** end-to-end latency is higher than a direct call (polling + Kafka hop); the
  sender's wait is much lower and no longer depends on the receiver.
- **Bugs the failure tests found:** while PostgreSQL was down, two code paths answered 500 instead
  of 503 (the API-key filter runs before Spring MVC; PostgreSQL's shutdown error arrives as a
  different exception). Fixed with one shared check, `StorageFailures`.
- **Duplicates:** at-least-once. The lost-reply failure test shows every message arriving twice
  with the same `webhook-id`; the receiver deduplicates.

## Likely questions

| # | Question | Short answer | Open |
|---|----------|--------------|------|
| 1 | What does the transactional outbox prevent? | The "dual write" problem: saving to PostgreSQL and sending to Kafka are two systems with no shared transaction, so a crash between them loses the message or sends one that was never saved. The outbox makes "saved" and "will be sent" one row in one transaction; a publisher moves it later. | `EventService`, `DeliveryPublisher` |
| 2 | Why Kafka? Isn't PostgreSQL enough? | Honestly, at this size PostgreSQL alone would be enough: workers could claim rows directly. Kafka spreads work across workers and absorbs bursts, and I wanted to learn how it fails. PostgreSQL stays the truth either way, so Kafka could be removed. | `DeliveryPublisher`, `KafkaConfig` |
| 3 | Why not Amazon SQS? | SQS would work as the queue (it has visibility timeouts, which are leases). I chose Kafka because everything had to run locally in Docker, offline and at no cost, and I wanted to learn Kafka. The design does not depend on Kafka: it only carries delivery IDs. | `DeliveryListener` |
| 4 | What does `FOR UPDATE SKIP LOCKED` do? | Locks the rows I claim; rows another transaction holds are skipped instead of waited for, so publishers never block each other or claim the same row. | `PublishClaimService`, `PublishClaimServiceTest` |
| 5 | What is fencing? | Results are saved only `WHERE status = 'SENDING' AND attempt_count = :claimed`. A slow old attempt cannot overwrite a newer one because the number has moved on. | `DeliveryResultService`, `FencingTest` |
| 6 | Why does attempt_count never go down? | It is the fencing token. Replay raises `max_attempts` instead of resetting the count. | `ReplayService` |
| 7 | The worker dies mid-send. What happens? | The row stays SENDING with a 30 s lease; the sweeper records LEASE_EXPIRED and sets PENDING; it is sent again, maybe a second time, with the same `webhook-id`. | `LeaseSweepService` |
| 8 | Why 503 and not 202 when PostgreSQL is down? | 202 is a promise to deliver, and the promise lives in PostgreSQL. If we cannot save, we must not promise; 503 tells the sender "try again later", so the sender keeps the message. (Kafka down is different: we can still save, so we still say 202.) | `StorageFailures`, `ApiExceptionHandler`, `ApiKeyAuthenticationFilter` |
| 9 | The sender waits less but delivery is slower. Explain. | The sender now waits only for one database transaction (p95 15.8 ms at 50 req/s vs 211.1 ms for v0). The message then takes a longer path: wait for the publisher's next run, Kafka, worker, HTTP. End-to-end p50 was 283.6 ms vs 207.9 ms for a direct call. I traded delivery speed for sender speed and reliability. | `docs/RESULTS.md` |
| 10 | What is Little's Law and where did you use it? | Items in progress = arrival rate x time per item. With at most 50 in flight per endpoint and a 2 s receiver, the most we can deliver is 50 / 2 = 25 per second. That predicted 180.2 s of backlog in the 2 s test; I measured 194.9 s. | `PublishClaimService`, RESULTS.md "Limitations" |
| 11 | How do you stop one slow receiver hurting others? | A per-endpoint window of 50 in the claim query (a bulkhead), so it cannot take all 300 worker slots. | `PublishClaimService` |
| 12 | Why no transaction during the HTTP call? | A call can take 10 s; holding a database connection per call would exhaust the pool of 20. A test runs with a pool of 2 to prove no connection is held. | `NoConnectionHeldDuringHttpTest` |
| 13 | What is backpressure here? | A semaphore of 300 permits; when all are taken, the Kafka listener waits, so messages wait safely in Kafka instead of in memory. | `DeliveryWorker` |
| 14 | Why jitter? | Without it, thousands of messages that failed together retry at the same second and knock the receiver over again. Each delay moves by up to 20 %. | `RetryPolicy` |
| 15 | Exactly-once? | No. At-least-once with a stable `webhook-id`. Exactly-once over HTTP needs the receiver's cooperation (it must deduplicate). | `DeliveryWorker` |
| 16 | How does idempotency work for the sender? | `UNIQUE (application_id, idempotency_key)` plus `INSERT ... ON CONFLICT DO NOTHING`; same key + same body returns the same event, same key + different body = 409. | `EventService`, `EventIdempotencyConcurrencyTest` |
| 17 | Why use the database clock? | Many processes, one clock. Leases and due times compared across processes must agree. | `PublishClaimService` |
| 18 | How does a receiver trust a message? | HMAC-SHA256 over `id.timestamp.body` with a shared secret, constant-time compare, refuse timestamps older than 5 minutes. | `SignatureService`, `SignatureVerifier` |
| 19 | What is SSRF and how do you stop it? | Tricking our server into calling private addresses (169.254.169.254). Checked at registration and again inside the HTTP client's DNS lookup, so DNS rebinding fails; redirects are off. | `UrlGuard`, `SafeDnsResolver` |
| 20 | Hashing vs encryption vs HMAC? | API keys are hashed (we never need them back); endpoint secrets are encrypted with AES-GCM (we need them to sign); HMAC is a keyed fingerprint for signatures. | `ApiKeyService`, `SecretCipher` |
| 21 | How did you prove nothing was lost? | Each failure test records the event ID of every 202 reply, and receiver-sim records every ID it received. Missing = accepted minus received must be 0, and DEAD must be 0. 15 of 15 runs passed: 11,333 accepted, 0 missing, 0 DEAD. | `tests/failure/run.py` |
| 22 | What do your tests NOT prove? | One laptop, one broker, one database, one worker copy. Not: longer outages, several failures at once, a lost disk, network partitions, real cluster throughput. On this laptop delivery fell behind at 200 req/s, and two load runs stalled. | RESULTS.md "Limitations" |
| 23 | What breaks first at 100x traffic? | PostgreSQL writes: every event is several writes (event, deliveries, status changes, attempt rows). Then the single broker and single database as points of failure, then table growth with no retention. I would measure first, then batch updates and partition tables. | README "Limitations" |
| 24 | Did you use AI? | Yes. Claude Code wrote much of the code; I chose the design and trade-offs, ran the failure tests and experiments, and can explain the delivery engine. | everything |

## Resume bullets
Numbers only from [RESULTS.md](RESULTS.md) and the test run recorded in [PROGRESS.md](PROGRESS.md).

With numbers:
- Built a webhook delivery platform (Spring Boot, PostgreSQL, Kafka); lost 0 of 11,333 accepted events across 5 failure scenarios (worker, broker, database, receiver, lost replies), 3 rounds each.
- Cut the sender's wait (API p95, not delivery time) from 211.1 ms to 15.8 ms at 50 req/s by replacing a synchronous call with a transactional outbox and Kafka workers.
- Secured deliveries with HMAC-SHA256 signatures, SSRF protection and idempotency keys; 162 JUnit/Testcontainers tests run in CI.

Without numbers:
- Built a webhook delivery platform with Spring Boot, PostgreSQL and Kafka that survives worker, broker and database outages without losing accepted events.
- Moved delivery off the request path with a transactional outbox, leases and fencing tokens, so the sender no longer waits for the receiver.
- Secured deliveries with HMAC-SHA256 signatures, SSRF protection and idempotency keys; tested with JUnit and Testcontainers in CI.

Be ready to say: the 15.8 ms is how long the sender waits, not how fast messages arrive; end-to-end
delivery was slower than a direct call (p50 283.6 ms vs 207.9 ms), and all of it was measured on one laptop.

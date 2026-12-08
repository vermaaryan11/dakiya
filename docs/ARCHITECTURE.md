# Architecture

## 1. Overview diagram

```
     PayApp
       |  1. POST /v1/events
       v
   +--------+  2. save   +-------------+  3. find due   +-----------+
   |  API   |----------->| PostgreSQL  |--------------->| Publisher |
   +--------+            +-------------+                +-----------+
                            ^       ^                         |
              7. save result|       | frees stuck work        | 4. delivery ID
                            |   +---------+               +--------+
                            |   | Sweeper |               | Kafka  |
                            |   +---------+               +--------+
                       +--------+       5. take the ID        |
                       | Worker |<----------------------------+
                       +--------+
                            |  6. POST the message
                            v
                         FoodApp (receiver-sim in tests)
```

## 2. Each part's job

| Part | Process | Job |
|------|---------|-----|
| PostgreSQL | `postgres` container | The single source of truth: applications, endpoints, events, deliveries, attempts |
| Kafka | `kafka` container, KRaft mode (no ZooKeeper) | A conveyor belt that carries only delivery IDs from the publisher to the workers |
| API | `app-api` (profile `api`) | Accepts senders' requests, saves events and deliveries, answers questions about them |
| Publisher | `app-worker` (profile `worker`) | Finds due deliveries in PostgreSQL, marks them QUEUED, then puts their IDs on Kafka |
| Worker | `app-worker` | Takes an ID from Kafka, claims the delivery, POSTs the message, saves the result |
| Sweeper | `app-worker` | Gives back work whose lease (time limit) ran out because something crashed |
| receiver-sim | `receiver-sim` container | Plays FoodApp. Can be made slow, down, or "forgetful" for tests |

The API and the worker are the SAME jar (`dakiya-server`) started with different Spring
profiles. Each runs on port 8080 inside its own container; only the API is published
(127.0.0.1:8080).

### Why Kafka needs two addresses
Containers reach Kafka by its Compose name: `kafka:19092` (the INTERNAL listener).
Programs on the laptop (tests, tools) use `localhost:9092` (the EXTERNAL listener).
Kafka tells each client which address to use next, so each listener must advertise an
address that its own clients can actually reach.

## 3. The life of a delivery

```
   PENDING ---> QUEUED ---> SENDING ---> DELIVERED
      ^            |            |------> DEAD      (no attempts left)
      +------------+------------+
        attempt failed, or lease ran out because something crashed
   DEAD ---> PENDING   when a person asks for a replay
```

| Status | Meaning | Lease? |
|--------|---------|--------|
| PENDING | Waiting until `next_attempt_at` | no |
| QUEUED | The publisher put its ID on Kafka | yes, 60 s |
| SENDING | A worker claimed it and is calling the receiver | yes, 30 s (longer than the 10 s hard deadline) |
| DELIVERED | The receiver answered 2xx. Final | no |
| DEAD | 6 attempts in this cycle failed. Waits for a person (replay) | no |

## 4. Step-by-step flow

1. **API** (`POST /v1/events`): in ONE transaction, insert the event
   (`ON CONFLICT DO NOTHING` for idempotency) and one PENDING delivery per subscribed endpoint.
   Commit, reply 202 (R1). No Kafka, no HTTP here.
2. **Publisher** (every 100 ms after the previous run ends): in a short transaction, claim up to
   200 due rows with `FOR UPDATE SKIP LOCKED`, at most 50 in flight per endpoint (fair window),
   set QUEUED with a 60 s lease. COMMIT. THEN send each ID to Kafka and wait for confirmations (R3).
   IDs Kafka did not confirm go back to PENDING, due in 5 s.
3. **Kafka** topic `dakiya.deliveries` (6 partitions) carries only the delivery ID (R2).
4. **Worker** (3 listener threads, group `dakiya-workers`):
   a. take a permit from a `Semaphore(300)`; if none is free, wait (backpressure: Kafka is read
      only as fast as we can send);
   b. claim: `UPDATE ... SET status='SENDING', attempt_count = attempt_count + 1, lease 30 s
      WHERE id = ? AND status = 'QUEUED' RETURNING ...` (R4, R5). No row = skip quietly;
   c. hand the HTTP call to a virtual thread and return, so the Kafka offset is committed;
   d. on the virtual thread: load URL, secret and body (short read), sign, POST with a hard
      10 s deadline and NO open transaction (R7), then save the result with the fence
      `WHERE status='SENDING' AND attempt_count = :claimed` (R6). The permit is always returned.
5. **Result**: 2xx -> DELIVERED. Anything else -> PENDING with the next delay (1 m, 5 m, 30 m,
   2 h, 8 h, +/-20 % jitter), or DEAD after the 6th attempt. Every attempt gets a row in
   `delivery_attempts`.
6. **Sweeper** (every 5 s): rows whose lease has passed go back to PENDING (a lost SENDING attempt is
   recorded as `LEASE_EXPIRED`; with no attempts left it becomes DEAD) (R8).
7. **Replay** (`POST /v1/deliveries/{id}/replay`): DEAD -> PENDING with 6 more attempts.

## 5. What happens when each part crashes

| Crash or failure | What is left behind | Who fixes it | Result |
|------------------|--------------------|--------------|--------|
| API dies before COMMIT | nothing (transaction rolled back) | the sender retries (no 202 was given) | the same Idempotency-Key makes the retry safe |
| API dies after COMMIT, before replying | event + PENDING deliveries | the publisher | delivered; the sender's retry gets `duplicate: true` |
| Publisher dies after claiming, before COMMIT | nothing changed | the next publisher run | normal |
| Publisher dies after COMMIT, before Kafka | QUEUED rows with a lease, no Kafka message | the sweeper, after 60 s | back to PENDING, published again |
| Kafka is down | QUEUED rows whose send failed | the publisher returns them to PENDING (or the sweeper) | published when Kafka is back |
| Worker dies after Kafka commit, before claim | QUEUED row | the sweeper | published again |
| Worker dies while sending | SENDING row, maybe the receiver already got it | the sweeper, after 30 s, records `LEASE_EXPIRED` | sent again: maybe twice (same `webhook-id`) |
| Worker is slow; its lease expires; another worker sends | two attempts, old result arrives late | fencing (R6) | the late result is ignored |
| Receiver down for hours | failing attempts | retry delays, then DEAD | a person replays after the fix |
| PostgreSQL down | API gives 503; nothing is accepted | PostgreSQL restarts | nothing accepted is lost |

Promise: once the API replies 202, every delivery ends as DELIVERED or DEAD (with a reason and a
replay button). It may arrive more than once, always with the same `webhook-id` (at-least-once).

## 6. Security

| Threat | Protection |
|--------|-----------|
| Stolen database dump | API keys stored only as SHA-256; endpoint secrets encrypted with AES-256-GCM (key in `DAKIYA_MASTER_KEY`) |
| One sender reading another's data | every query filters by the sender's application ID (R10); others' rows give 404 |
| A fake message sent to FoodApp | HMAC-SHA256 signature (Standard Webhooks); receiver checks it in constant time |
| A captured message sent again later | the timestamp is signed; receivers refuse more than 5 minutes old |
| SSRF (registering `localhost`, `169.254.169.254`, private IPs) | `UrlGuard` at registration AND `SafeDnsResolver` at every connection (DNS rebinding); no redirects |
| A receiver that never stops sending bytes | hard 10 s deadline; at most 1 KB of the reply is read |
| Huge requests | 256 KB limit on `POST /v1/events` |
| Admin token guessed by timing | constant-time comparison |
| Secrets in logs | never logged (R11); `toString()` of settings hides them |

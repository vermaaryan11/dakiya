# Phase 4: Deliveries, publisher and Kafka (the transactional outbox)

## What we built, in five simple sentences
1. `POST /v1/events` now saves the event AND one PENDING delivery per subscribed endpoint in ONE transaction, then replies 202 at once.
2. Nobody calls the receiver inside the request any more, so a slow FoodApp no longer slows PayApp.
3. The `deliveries` table is our OUTBOX: a tray of letters waiting to be posted.
4. A publisher empties the tray every 100 ms: it marks due rows QUEUED, COMMITS, and only then puts their IDs on Kafka.
5. Kafka carries only the delivery ID; PostgreSQL stays the truth.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Transactional outbox | Save "work to do" in the same transaction as the data, send it later | `EventService.accept`, `deliveries` table |
| Kafka topic / partition | A named conveyor belt, split into 6 lanes | `KafkaConfig` |
| Message key | Decides the lane; we use the delivery ID so work spreads evenly | `DeliveryPublisher` |
| acks=all, idempotence | Kafka confirms only when the message is safely stored, and never stores it twice | `application.yml` |
| FOR UPDATE SKIP LOCKED | "Lock these rows; if someone else already locked one, skip it instead of waiting" | `PublishClaimService` |
| Lease | A time limit on a claim (`lease_until`) | `PublishClaimService` |
| Cursor pagination | "Give me the next page after THIS row" instead of "page 7" | `DeliveryQueryService` |

## Follow one request
1. PayApp: `POST /v1/events`. `EventService.accept` (one transaction): insert the event
   (`ON CONFLICT DO NOTHING`), then
   `INSERT INTO deliveries ... SELECT ... FROM endpoints JOIN endpoint_subscriptions` for this
   sender's subscribed endpoints. Commit. Reply `202 {"eventId", "duplicate": false, "deliveries": 1}`.
2. Publisher (every 100 ms): `PublishClaimService.claimDue` in its own short transaction:
   pick due PENDING rows, lock them with SKIP LOCKED, set QUEUED with a 60 s lease. COMMIT.
3. `DeliveryPublisher` sends each ID to topic `dakiya.deliveries` and waits for every confirmation.
4. Any ID Kafka did not confirm: back to PENDING, due in 5 s (`WHERE status = 'QUEUED'`).
5. The worker (Phase 5) reads the ID from Kafka.

## A crash after each step
```
step:   1 save event+deliveries   2 claim (QUEUED)   COMMIT   3 send to Kafka   4 confirm
crash:        |                         |               |            |              |
              v                         v               v            v              v
        rolled back:            rolled back:       QUEUED, no    maybe sent,    sent; worker
        PayApp got no 202,      still PENDING,     Kafka msg:    maybe not:     takes it
        retries with the        next run takes     sweeper sets  sweeper sets
        same Idempotency-Key    it                 PENDING after PENDING after
                                                   the lease     the lease
```
Every box ends with the message still in PostgreSQL in a state someone will pick up again.
The worst case is "sent twice", never "lost".

## The most important code
```sql
WITH due AS (
  SELECT id FROM deliveries
  WHERE status = 'PENDING' AND next_attempt_at <= now()
  ORDER BY next_attempt_at
  LIMIT :batchSize
  FOR UPDATE SKIP LOCKED
)
UPDATE deliveries d
SET status = 'QUEUED', lease_until = now() + :seconds * interval '1 second', updated_at = now()
FROM due WHERE d.id = due.id
RETURNING d.id
```
- The claim is in a SEPARATE bean (`PublishClaimService`) from the scheduled method: Spring's
  `@Transactional` works through a proxy and is skipped when a class calls its own method.
- Commit BEFORE sending (R3): if we sent first, a fast worker could read the ID before our
  commit, still see PENDING, and skip it.
- `now()` is the database clock (R9): all machines agree on it.

## What can go wrong
| Problem | What happens |
|---------|--------------|
| Kafka is down | `max.block.ms` / `delivery.timeout.ms` give up within 10 s; rows go back to PENDING; the API keeps saying 202 |
| PostgreSQL is down | The API replies 503; nothing is accepted, so nothing is lost |
| Two publishers at once | SKIP LOCKED: they never get the same row (Decision 20) |
| The publisher crashes after COMMIT | Rows stay QUEUED until the 60 s lease ends; the sweeper frees them |

## Try it yourself
1. Set receiver-sim `delayMs` to 2000 and time `POST /v1/events`: it replies in tens of ms
   (29 ms measured on 2026-12-08, against about 2 s in v0-direct).
2. `docker compose stop kafka`, send events: still 202. `docker compose start kafka`: they arrive.
3. `SELECT status, count(*) FROM deliveries GROUP BY status;` while sending.

## Interview questions
1. Why can't we save to PostgreSQL and then send to Kafka in the API? — A crash between the two loses the message (saved, never sent); the reverse order can send a message that was never saved. Two systems cannot share one transaction cheaply.
2. Why mark QUEUED before sending to Kafka? — So the row is "taken" and another publisher does not send it too, and so a worker that reads the ID finds the row ready (QUEUED), not PENDING.
3. What does SKIP LOCKED do? — Like shop counters: if a customer is already being served at one counter, the next clerk calls the NEXT customer instead of standing and waiting for the first one.
4. Why is the Kafka key the delivery ID? — We do not promise ordering, so a random-like key spreads work evenly over the 6 partitions.
5. Why cursor pagination and not page numbers? — New rows arriving would shift pages; "after (created_at, id)" stays correct and uses the index.

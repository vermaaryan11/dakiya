# Phase 5: Worker and sweeper (lose nothing when the worker dies)

## What we built, in five simple sentences
1. A worker reads a delivery ID from Kafka and CLAIMS the row: QUEUED -> SENDING, `attempt_count + 1`, a 30 s lease.
2. It sends the HTTP request on a virtual thread with NO database transaction open, then saves the result.
3. The result is saved only if the row is still SENDING with the SAME attempt number (fencing), so a late, old result changes nothing.
4. A sweeper frees rows whose lease ran out, because their worker died.
5. One slow receiver can hold at most 50 deliveries in flight (the window), so it cannot block everyone else.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Claim | "This one is mine now": an UPDATE that only works if the row is in the expected state | `DeliveryClaimService` |
| Lease | A borrowed task with a time limit | `lease_until` |
| Sweeper | The person who takes back tasks whose time ran out | `LeaseSweepService` |
| Fencing token | A number that only goes up; an old holder's number no longer matches | `attempt_count`, `DeliveryResultService` |
| Backpressure | Reading less from Kafka when we are busy | `Semaphore` in `DeliveryWorker` |
| Virtual thread | A very cheap Java thread; thousands can wait on HTTP calls | `DeliveryWorker` |
| Little's Law | in-flight = rate x time, so rate = in-flight / time | Decision 14 |
| At-least-once | Every message arrives, maybe more than once | the whole design |

## Follow one delivery
1. `DeliveryListener` gets an ID from Kafka (group `dakiya-workers`, 3 threads, offset committed per record).
2. `DeliveryWorker.onMessage`: take a permit from `Semaphore(300)` (wait if none).
3. `DeliveryClaimService.claim`: `UPDATE ... SET status='SENDING', attempt_count = attempt_count + 1,
   lease_until = now() + 30 s WHERE id = ? AND status = 'QUEUED' RETURNING ...`.
   No row: someone else has it, or it is an old message: give the permit back, return.
4. Start a virtual thread and return; Kafka's offset is committed. PostgreSQL holds the claim.
5. Virtual thread: `DeliveryTargetLoader.load` (short read), sign, `WebhookSender.send`
   (hard 10 s deadline), `DeliveryResultService.save` with the fence. `finally`: give the permit back.

## Crash at this point -> who fixes it
| Crash at this point | Row is left as | Who fixes it | What the receiver sees |
|---------------------|----------------|--------------|------------------------|
| After Kafka gave us the ID, before the claim | QUEUED (lease 60 s) | sweeper -> PENDING -> publisher again | one delivery |
| After the claim, before the HTTP call | SENDING (lease 30 s) | sweeper -> PENDING, attempt recorded as LEASE_EXPIRED | one delivery (later) |
| During the HTTP call, request not yet received | SENDING | sweeper, as above | one delivery |
| After the receiver got it, before we saved the result | SENDING | sweeper, as above; sent again | the SAME `webhook-id` twice |
| After saving the result | DELIVERED / PENDING / DEAD | nobody needs to | as recorded |
| Worker very slow: lease expired, another worker sent again, then the slow one finishes | SENDING with a HIGHER attempt_count | fencing: the slow result's `attempt_count` no longer matches; ignored | twice, same `webhook-id` |
| Kafka message delivered twice (rebalance) | the second claim finds no QUEUED row | the claim's `WHERE status='QUEUED'` | one delivery |
| The sweeper crashes | leases stay expired a bit longer | the next sweeper run | delayed, not lost |

## The most important code
```sql
-- result, only if we still own it (fencing, R6)
UPDATE deliveries SET status='DELIVERED', delivered_at=now(), lease_until=NULL, updated_at=now()
WHERE id = :id AND status = 'SENDING' AND attempt_count = :attemptNo
```
- Zero rows changed = we lost the lease and someone else owns it now. Log "late result ignored".
  Do not write an attempt row.
- The sweeper records a lost SENDING attempt as `LEASE_EXPIRED` with `ON CONFLICT DO NOTHING`,
  so running it twice never counts an attempt twice.

Why no transaction during the HTTP call (R7): a call can take 10 s. With 300 calls in flight and
a pool of 20 database connections, holding a connection per call would stop the whole system.
`NoConnectionHeldDuringHttpTest` proves it: pool of 2, slow receiver, 20 deliveries succeed.

## What can go wrong
| Problem | What happens |
|---------|--------------|
| Worker killed (`docker compose kill app-worker`) | rows stay SENDING; after 30 s the sweeper makes them PENDING; they are sent again |
| One receiver very slow | it holds at most 50 slots (window); the others keep flowing |
| Too much work | the semaphore blocks the Kafka listener; messages wait safely in Kafka |
| Stop requested (deploy) | listener stops reading; running calls get up to 10 s to finish |

## Try it yourself (the Phase 5 demo)
1. receiver-sim HEALTHY with `delayMs` 1000. Send 100 events.
2. While they are sending: `docker compose kill app-worker`.
3. `GET /v1/deliveries/summary`: some are stuck in SENDING.
4. `docker compose start app-worker`. Wait for the leases (15 s in the fast profile).
5. `curl 127.0.0.1:9090/stats`: 100 unique IDs; some repeats. That is at-least-once.

## Interview questions
1. The worker is killed while sending. Tell the story of that message. — Its row is SENDING with a lease. Nothing happens until the lease ends; the sweeper records LEASE_EXPIRED and sets PENDING; the publisher queues it again; a worker claims it with attempt 2 and sends it. If the first send had reached FoodApp, FoodApp sees the same `webhook-id` twice and ignores the second.
2. The worker sent the message but died before saving the result. What does FoodApp see? — The same message twice, with the same `webhook-id`. At-least-once, not exactly-once.
3. What is fencing, and what goes wrong without it? — Results are saved only with the attempt number we claimed. Without it, a slow old attempt could overwrite a newer result, e.g. mark DEAD a delivery that just succeeded.
4. Why is it safe to commit the Kafka offset before the HTTP call? — The claim is already in PostgreSQL with a lease; if we die, the sweeper (not Kafka) brings it back.
5. One receiver takes 0.2 s. How fast can it receive with a window of 50? — Little's Law: 50 / 0.2 = 250 per second at most.

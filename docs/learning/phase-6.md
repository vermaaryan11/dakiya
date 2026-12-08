# Phase 6: Retries, the DEAD list and replay

## What we built, in five simple sentences
1. A failed attempt is tried again later, waiting longer each time: 1 m, 5 m, 30 m, 2 h, 8 h.
2. Each wait is changed randomly by up to 20 % (jitter), so failures that happened together do not all retry together.
3. After 6 failed attempts the delivery is DEAD: Dakiya stops and waits for a person.
4. A person can replay a DEAD delivery after fixing the receiver; it gets 6 new attempts.
5. Replay never resets `attempt_count`; it raises `max_attempts` instead, so fencing stays safe.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Exponential backoff | Wait longer after each failure | `RetryPolicy`, `dakiya.retry.delays` |
| Jitter | A random change to each wait | `RetryPolicy` |
| Thundering herd | Thousands of retries hitting a receiver in the same second | why jitter exists |
| DEAD letter | A message we stopped trying; kept with its reason | `status = 'DEAD'` |
| Replay | Try a DEAD message again on purpose | `ReplayService` |
| Cycle | One round of 6 attempts | `attemptsPerCycle()` |

## Follow one failing delivery
1. Attempt 1 gets 503. `DeliveryResultService.save` (fenced): attempts left, so
   `status = 'PENDING', next_attempt_at = now() + 1 m (+/-20 %), last_error = 'HTTP_503'`,
   and an attempt row.
2. Attempts 2 to 5 follow after 5 m, 30 m, 2 h, 8 h (the fast profile uses 2, 5, 10, 20, 40 s).
3. Attempt 6 fails: `status = 'DEAD'`.
4. FoodApp is fixed. A person calls `POST /v1/deliveries/{id}/replay`:
   `UPDATE ... SET status='PENDING', next_attempt_at=now(), max_attempts = attempt_count + 6
   WHERE id = ? AND application_id = ? AND status = 'DEAD'`. One row: 202. None: 404 or 409.
5. Attempt 7 succeeds: DELIVERED.

## The most important code
```java
// RetryPolicy.nextDelay: which delay comes next?
if (attemptCount >= maxAttempts) {
    return Optional.empty();                                          // give up: DEAD
}
int attemptInCycle = attemptCount - (maxAttempts - attemptsPerCycle());
int index = Math.clamp(attemptInCycle - 1, 0, delays.size() - 1);
double factor = 1 + jitter * (2 * random.nextDouble() - 1);           // 0.8 .. 1.2
return Optional.of(Duration.ofMillis(Math.round(delays.get(index).toMillis() * factor)));
```
- After a replay, `maxAttempts` = 12 and `attemptCount` = 7 gives `attemptInCycle` = 1, so the
  delays start again from 1 m.
- The random source is passed in, so tests can make it predictable.

## Why a crash at ANY point does not lose a message (the big question)
1. Before 202: the event and deliveries are in ONE transaction. Either both are saved or
   neither is (and PayApp, with no 202, retries with the same Idempotency-Key).
2. After 202, the delivery row is in PostgreSQL, the truth, in exactly one of five states.
3. PENDING: the publisher will find it, because it only looks at the database.
4. QUEUED or SENDING: it has a lease. Whatever crashed, the lease runs out and the sweeper
   makes it PENDING again (or DEAD if no attempts are left).
5. Results are saved only by the owner of the current attempt (fencing), so nothing can
   wrongly mark it DELIVERED or DEAD.
6. DELIVERED and DEAD are final, and DEAD keeps the reason and a replay button.
So every accepted delivery always ends DELIVERED or DEAD. The price: it may arrive twice.

## What can go wrong
| Problem | What happens |
|---------|--------------|
| Receiver down for 10 minutes | a few failed attempts, then DELIVERED once it is back |
| Receiver down for a day | DEAD after about 11 hours; replay later |
| Two people replay at the same moment | `WHERE status = 'DEAD'`: one gets 202, the other 409 |
| Replay of a DELIVERED delivery | 409 |
| Replay of another sender's delivery | 404 (R10) |

## Try it yourself (the Phase 6 demo, fast profile)
1. receiver-sim DOWN; send one event.
2. Watch `GET /v1/deliveries/{id}`: attempts 1..6, `lastError` HTTP_503, then DEAD (about 80 s).
3. receiver-sim HEALTHY; replay; it becomes DELIVERED with attempt 7.

## Interview questions
1. Why wait longer after each failure? — A receiver that is down usually needs time to recover; quick retries only add load and waste attempts.
2. What is jitter, and what goes wrong without it? — A random change to each wait. Without it, 10,000 messages that failed together retry at exactly the same second, again and again, and knock the receiver over as it comes back.
3. Why not reset attempt_count on replay? — It is the fencing token. If it went down, an old attempt number could match again and a late result from the past could overwrite the present.
4. Why every non-2xx, even 4xx? — A 404 or 401 is often a receiver deploy mistake that gets fixed; giving up at once would need a replay for every message.
5. What should an operator do with DEAD deliveries? — Read the attempts, fix the cause, then replay (RUNBOOK.md).

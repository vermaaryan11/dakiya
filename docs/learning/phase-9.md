# Phase 9: Final documentation and resume

## What we built, in five simple sentences
1. A README that lets a stranger understand Dakiya, start it and send one event.
2. Two tables in the README: "what breaks -> what happens" and "system design principles", each
   row pointing at the class or test that proves it.
3. An honest results table, copied only from RESULTS.md, with a line on what it does NOT show.
4. An interview guide: a 30-second, a 2-minute and a 5-minute explanation, and 24 questions with
   short answers and the class to open.
5. A final check: a fresh clone that follows only the README, a secret search, and a clean-up.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Dual write | Writing to two systems (database and Kafka) with no shared transaction; a crash between them makes them disagree | the reason for `EventService` + `DeliveryPublisher` |
| Bulkhead | A wall that stops one leak from sinking the whole ship: one slow receiver cannot use every worker slot | per-endpoint window in `PublishClaimService` |
| Graceful degradation | When one part fails, the rest keeps working or fails clearly | Kafka down -> still 202; PostgreSQL down -> 503 (`StorageFailures`) |
| Defence in depth | Several independent checks, so one mistake is not enough to break in | `UrlGuard` + `SafeDnsResolver` + no redirects + signatures |
| Stateless | The process keeps nothing between requests, so you can start more copies | `SecurityConfig` (no sessions), Kafka group in `DeliveryListener` |
| Single point of failure | One part whose failure stops everything | one PostgreSQL, one Kafka broker |
| Retention | Deleting old data on a schedule so tables do not grow forever | not built yet (README limitations) |

## Follow one request
This is the whole system in one walk, the one you give in the 2-minute explanation.
1. `ApiKeyAuthenticationFilter.doFilterInternal` hashes the API key and finds the sender
   (`ApplicationRepository.findByApiKeyHash`). Database down here -> 503.
2. `EventController.create` reads the `Idempotency-Key` and calls `EventService.accept`.
3. `EventService.accept` (one `@Transactional` method) inserts the event with
   `ON CONFLICT DO NOTHING`, then one delivery row per subscribed endpoint. Commit. Reply 202.
4. `DeliveryPublisher.publishOnce` calls `PublishClaimService.claimDue`: due PENDING rows ->
   QUEUED with a lease, `FOR UPDATE SKIP LOCKED`, commit. Then it sends each ID to Kafka.
   Not confirmed -> `returnToPending`.
5. `DeliveryListener.onDeliveryId` -> `DeliveryWorker.onMessage`: take a semaphore permit,
   `DeliveryClaimService.claim` (QUEUED -> SENDING, `attempt_count + 1`).
6. `DeliveryWorker.attempt`: load the URL and secret (`DeliveryTargetLoader`), sign with
   `SignatureService.sign`, send with `WebhookSender.send`. No database connection is held here.
7. `DeliveryResultService.save`: DELIVERED, or PENDING after a jittered delay (`RetryPolicy`), or
   DEAD. Every UPDATE is fenced on `attempt_count`.
8. If anything died in steps 4 to 7, `LeaseSweepService` frees the row when its lease ends.

## The most important code
`StorageFailures.isUnavailable`: the fix the failure tests forced on us (DECISIONS.md, Bugs 1 and 2).
```java
public static boolean isUnavailable(Throwable error) {
    for (Throwable t = error; t != null; t = t.getCause()) {
        if (t instanceof DataAccessResourceFailureException || t instanceof CannotCreateTransactionException) {
            return true;
        }
        if (t instanceof SQLException sql && sql.getSQLState() != null
                && (sql.getSQLState().startsWith("08") || sql.getSQLState().startsWith("57"))) {
            return true;
        }
    }
    return false;
}
```
- Line 2: an exception can wrap another ("cause"), which can wrap another. We walk the whole chain,
  because the useful one is often deep inside.
- Lines 3 to 5: Spring's own words for "cannot reach the database" or "cannot even start a
  transaction". Either one means unavailable.
- Lines 6 and 7: a raw `SQLException` from the PostgreSQL driver carries a 5-letter SQL state.
  Class `08` = connection problem; class `57` = operator intervention, e.g. `57P01`, "the server is
  shutting down". Hibernate hides that inside a generic `JpaSystemException`, so checking the type
  alone was not enough: that was Bug 2.
- Line 11: anything else (a bad SQL query, a bug) is NOT "unavailable": it stays a 500, because
  retrying will not fix a bug. `ApiExceptionHandlerTest` checks both sides.

## What can go wrong
| Problem | What Dakiya does |
|---------|------------------|
| A number in the README differs from RESULTS.md | The README table is copied from RESULTS.md, which is copied from saved output files; nothing is typed from memory |
| The README misses a step a stranger needs | Fresh-clone check: clone into an empty folder, follow only the README, fix what was missing |
| A secret ends up in Git | `.env` is in `.gitignore`; search the working tree and the history before pushing |
| Claims that sound bigger than the evidence | No "production-ready"; every result has "what it does not show" |
| An interviewer asks about a class you never opened | Each interview answer names the class to open; read them before the interview |

## Try it yourself
1. Open the README on its own and follow "Run it" and "Try it" with no other help. Write down every
   place you had to guess.
2. Pick one row of "What breaks -> what happens", open the test it names, and find the line that
   checks the promise (for example `missing = sender.accepted - received_ids` and
   `passed = not missing and ...` in `result()` in `tests/failure/run.py`).
3. Give the 2-minute explanation out loud with a timer, without notes. Then answer question 9 in
   INTERVIEW.md ("the sender waits less but delivery is slower") using only RESULTS.md numbers.

## Interview questions
1. **What does Dakiya do, in one sentence?** It accepts an event once, saves it, replies 202, and
   keeps trying to deliver it to every subscribed receiver until it is DELIVERED or DEAD with a replay button.
2. **Why 503 instead of 202 when PostgreSQL is down?** 202 is a promise and the promise lives in
   PostgreSQL; if we cannot save it we must not promise, so the sender keeps the message and retries.
3. **What would break first at 100x traffic?** PostgreSQL writes: each event is several writes.
   Then the single broker and single database as points of failure.
4. **What do your results not show?** Faster delivery (end-to-end is slower than a direct call),
   200 req/s sustained on this laptop, anything about a cluster.
5. **Did you use AI?** Yes. Claude Code wrote much of the code; I chose the design and trade-offs,
   ran the failure tests and experiments, and can explain the delivery engine.

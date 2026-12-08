# Phase 3: Events with direct delivery (the simple BAD version)

## What we built, in five simple sentences
1. `POST /v1/events` accepts a message with an `Idempotency-Key` header.
2. The database makes sure one key creates only one event, even if 50 copies arrive at once.
3. The exact message text is built once and stored, so every send uses the same characters.
4. Then the API calls every subscribed receiver directly, one after another, while PayApp waits.
5. If a receiver is down, PayApp gets 502 and the message is simply lost: that is why this version is bad.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Idempotency | Doing the same request twice has the same effect as doing it once | `EventService.accept` |
| Idempotency-Key | A name the sender gives a request, so we can spot repeats | `EventController` header |
| ON CONFLICT DO NOTHING | PostgreSQL: "if this unique value already exists, skip the insert" | `EventService.accept` |
| Race condition | Two things happen at the same moment and the result depends on luck | the 50-thread test |
| Connection pool | A set of open connections reused instead of opened each time | `HttpClientConfig` |
| Timeout | The longest we wait before giving up | `HttpClientConfig`, `WebhookSender` |
| p95 | 95 out of 100 requests were at least this fast | `docs/RESULTS.md` |
| 502 Bad Gateway | "I tried to pass your request on and the next server failed" | `ApiExceptionHandler` |

## Follow one request
1. `RequestSizeLimitFilter` refuses bodies over 256 KB (413).
2. `ApiKeyAuthenticationFilter` logs PayApp in.
3. `EventController.create` checks the key length and that `data` is an object.
4. `EventService.accept` (one transaction) computes `request_hash`, builds the body, and runs
   `INSERT ... ON CONFLICT DO NOTHING RETURNING id`.
   - a row came back: new event
   - no row: read the existing one; same hash = duplicate (202), different hash = 409
5. The transaction ends. `DirectDeliveryService.deliver` finds subscribed endpoints and calls
   `WebhookSender.send` for each, one after another. PayApp is still waiting.
6. All succeeded: 202. Any failed: 502, and nothing will ever retry it.

## The most important code
```sql
INSERT INTO events (id, application_id, idempotency_key, request_hash, event_type, body)
VALUES (:id, :applicationId, :key, :hash, :type, :body)
ON CONFLICT (application_id, idempotency_key) DO NOTHING
RETURNING id
```
- The unique rule `(application_id, idempotency_key)` lives in the database.
- If two requests insert the same key at the same moment, PostgreSQL makes the second WAIT
  until the first commits, then skips it. Only one row can ever exist.
- `RETURNING id` tells us if WE inserted it (a row) or someone else did (no row).
- A Java "check, then insert" fails: both requests check, both see nothing, both insert.

## What can go wrong (and why this version is bad)
| Problem | What this version does |
|---------|------------------------|
| FoodApp is down | PayApp gets 502; the message is LOST. Nobody retries |
| FoodApp is slow (2 s) | PayApp waits 2 s for every event; server threads pile up |
| FoodApp drips one byte every few seconds | The 10 s hard deadline cancels the call |
| PayApp sends the same event twice | One event, one delivery (idempotency) |
| Same key, different content | 409 Conflict |

## Try it yourself
1. Send an event with curl and look at `curl localhost:9090/stats`.
2. `curl -X PUT localhost:9090/control -H "Content-Type: application/json" -d '{"mode":"DOWN"}'`, send 10 events, see 502s, set HEALTHY again: `/stats` still shows nothing for them. Lost.
3. Set `delayMs` to 2000 and time a request with `curl -w "%{time_total}"`.

## Interview questions
1. FoodApp is slow; why does PayApp suffer? — PayApp's request waits for our call to FoodApp, so FoodApp's delay becomes PayApp's delay, and our threads are held the whole time.
2. What is idempotency and why must the database enforce it? — Repeating a request has no extra effect. Only the database sees all concurrent requests at once; Java checks race.
3. What does p95 = 250 ms mean? — 95 % of requests finished in 250 ms or less; 5 % were slower.
4. Why store the body as TEXT and not JSONB? — JSONB may reorder keys and spaces; retries (and later signatures) need the exact same bytes.
5. Why turn off automatic retries and redirects in the HTTP client? — We want to control and record every attempt, and a redirect could lead to a private address.

# Phase 8: Prove it

## What we built, in five simple sentences
1. A Python script that breaks the running system on purpose in five ways (receiver down, worker killed, Kafka stopped, PostgreSQL stopped, replies lost) and repairs it afterwards.
2. For each break it compares the IDs Dakiya promised to deliver (every 202 reply) with the IDs the receiver actually got: nothing may be missing and nothing may be DEAD.
3. All five passed three rounds in a row: 11,333 events accepted, 0 missing, 0 DEAD.
4. A load test compared the old direct version (v0-direct) with Dakiya: the sender now waits about 16 ms instead of about 211 ms at 50 req/s, but delivery itself takes longer.
5. The failure tests found three real bugs (two in Dakiya, one in the test script), which we fixed and covered with new tests.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Failure injection | Breaking things on purpose to see what happens | `tests/failure/run.py` |
| Accepted | An event that got 202: Dakiya promised to deliver it | `Sender.accepted` in run.py |
| Missing | accepted IDs minus received IDs; must be empty | `result()` in run.py |
| Constant arrival rate | Requests start on schedule, whatever the server's speed | `tests/load/events.js` |
| p50 / p95 / p99 | Half / 95 % / 99 % of requests were at least this fast | RESULTS.md |
| Dropped iteration | k6 could not start a request on time (all its virtual users were busy waiting) | RESULTS.md |
| End-to-end time | From "accepted" to "the receiver answered 2xx" | `run_load.py --e2e` |
| Backlog | Deliveries accepted but not yet DELIVERED | `/v1/deliveries/summary` |
| Little's Law | work in progress = rate x time per item | RESULTS.md, Limitations 4 |
| Swap | The computer using disk as slow extra memory when RAM is full | suspected cause of the stalled load runs (RESULTS.md, Limitations 3) |

## Follow one request
Failure test 2 (worker killed), step by step:
1. `prepare()` runs `docker compose up -d --wait` and checks the worker has the `fast` profile.
2. It resets receiver-sim (`POST /reset`) and `Sender(...)` creates a new application and endpoint
   through the real API.
3. `receiver_control("HEALTHY", 1000)`: every delivery now takes 1 s, so many are SENDING at once.
4. `send_burst(300)` sends 300 events with 32 threads; each 202 reply's `eventId` goes into `accepted`.
5. `wait_until(...)` polls `/v1/deliveries/summary` until some are SENDING (50: one endpoint's window).
6. `compose("kill", "app-worker")`: the worker dies without any chance to clean up.
7. After 5 s, the `finally` block runs `compose("start", "app-worker")`.
8. `settle()` waits until nothing is PENDING, QUEUED or SENDING. Meanwhile the sweeper finds the
   50 expired SENDING leases (`LeaseSweepService.sweepOnce`), records `LEASE_EXPIRED`, sets them
   PENDING, and the publisher and worker send them again.
9. `result()` reads `/received-ids` from receiver-sim, computes `missing`, prints PASS and saves JSON.
   Result: 300 accepted, 300 received, 0 missing, 50 repeats (the 50 that were in flight).

## The most important code
From `tests/failure/run.py`:
```python
received_ids = set(http("GET", RECEIVER + "/received-ids")[1] or [])   # 1
summary = sender.summary() or {}                                         # 2
missing = sender.accepted - received_ids                                 # 3
passed = not missing and summary.get("DEAD", 0) == 0 and condition_ok    # 4

def replies_during(sender, window):                                      # 5
    return [s for (_, replied, s) in sender.replies                      # 6
            if window["from"] <= replied < window["to"]]                 # 7
```
1. Every `webhook-id` the receiver accepted. Dakiya sends the event ID as `webhook-id`, so these
   are event IDs.
2. Dakiya's own count of this sender's deliveries per status.
3. Set subtraction: promised but never received. This is the number that must be 0.
4. Pass only if nothing is missing, nothing is DEAD, and the test's own condition holds.
5. For tests 3 and 4: which replies arrived while a service was stopped?
6. Each reply is stored as (sent at, replied at, status).
7. Use the REPLY time. Using the send time was a bug: a request sent just before PostgreSQL came
   back could rightly get 202 after the restart, and was wrongly counted as "202 during the outage".

## What can go wrong
| Problem | What Dakiya does |
|---------|------------------|
| Receiver down for 20 s | attempts fail, retried after 2, 5, 10 s (fast profile); all delivered when it is back |
| Worker killed while sending | leases expire after 15 s (fast profile); the sweeper frees them; sent again, some twice |
| Kafka stopped for 60 s | the API keeps replying 202 (the outbox is PostgreSQL); IDs Kafka did not confirm go back to PENDING |
| PostgreSQL stopped for 30 s | the API replies 503 ("retry later") and promises nothing; delivery continues afterwards |
| The receiver's reply is lost | timeout, retry; the receiver sees the same `webhook-id` twice and can ignore the repeat |
| Traffic faster than delivery (200 req/s here) | the API still accepts quickly; the backlog grows and is delivered later |
| The laptop runs short of memory (suspected, not proven) | everything stalls for seconds; some requests time out (seen in two load runs) |

## Try it yourself
1. Start the fast stack and run one failure test:
   `docker compose -f compose.yml -f compose.fast.yml up -d --build` then
   `python tests/failure/run.py --test 5`. Open the JSON in `tests/failure/output/` and find `repeats`.
2. During test 2, run `curl 127.0.0.1:8080/v1/deliveries/summary -H "Authorization: Bearer <key>"`
   right after the kill, using the sender's key. Watch SENDING stay stuck until the leases expire.
3. Check the Little's Law arithmetic yourself: with a 2 s receiver and a window of 50, how many
   deliveries per second can one endpoint get? How long should 6,000 events take? Compare with
   RESULTS.md (measured: 194.9 s of backlog after a 60 s run).

## Interview questions
1. How do you know that nothing was lost? — We kept the ID of every event that got 202, waited until nothing was in progress, and compared with the IDs the receiver recorded: missing = 0 and DEAD = 0, three rounds for each of five failures.
2. Why use p95 instead of the average? — An average hides the slow requests that users notice. p95 says "1 request in 20 is slower than this".
3. These tests ran on a laptop. What do they NOT prove? — Behaviour on several machines, with replicated Kafka and PostgreSQL, under network partitions or lost disks, or real throughput limits.
4. Why is end-to-end time longer than a direct call? — The message is saved, waits for the publisher's next run, goes through Kafka and a worker, and one endpoint is limited by the window. That is the price of never making the sender wait and never losing a message.
5. What bugs did failure testing find? — With PostgreSQL down, some requests got 500 instead of 503, in two code paths (a security filter before Spring MVC, and PostgreSQL ending connections while shutting down). And the test itself judged requests by send time instead of reply time.

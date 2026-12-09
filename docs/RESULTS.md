# Results

Only numbers measured on this computer, with the date and the command used.
Each load setting was run 3 times; tables show the **middle run** (the run with
the median API p95), so one lucky or unlucky run does not decide the number.
Every number here was copied from saved output: `tests/load/output/*.json` (k6
summaries and run_load.py results) and `tests/failure/output/*.json`. Those
folders are not in Git; they stay on the computer that ran the tests.

Contents:
1. [The computer](#the-computer)
2. [Phase 3 baseline: v0-direct](#phase-3-baseline-v0-direct-send-while-the-sender-waits)
3. [Phase 8 load comparison: v0-direct vs Dakiya](#phase-8-load-comparison-v0-direct-vs-dakiya-2026-12-08)
4. [Limitations of these results](#limitations-of-these-results)
5. [Phase 8 failure tests](#phase-8-failure-tests-2026-12-08)

## The computer

| | |
|---|---|
| CPU | 13th Gen Intel Core i5-13500H |
| RAM | 16 GB |
| OS | Windows 11 Home 10.0.26200 |
| Docker | Docker Desktop, about 2 GB of memory for all containers |
| Load tool | k6 `grafana/k6:1.8.3`, run in Docker on the Compose network, constant arrival rate, 60 s per run |

## Phase 3 baseline: v0-direct (send while the sender waits)

- Date: 2026-12-08
- Code: tag `v0-direct` (commit `a59acbc`)
- Command: `python tests/load/run_load.py --rate N --delay-ms D --runs 3 --label v0-direct`
- What is measured: the time the **sender** waits for `POST /v1/events`. In v0
  the API calls the receiver inside the request, so this time includes the
  receiver's own delay.

| Rate (req/s) | Receiver delay | Requests | p50 (ms) | p95 (ms) | p99 (ms) | Error rate | Dropped iterations |
|---|---|---|---|---|---|---|---|
| 50 | 200 ms | 3001 | 208.1 | 212.5 | 215.0 | 0 | 0 |
| 100 | 200 ms | 6001 | 205.7 | 210.0 | 214.7 | 0 | 0 |
| 200 | 200 ms | 12001 | 204.1 | 208.4 | 216.0 | 0 | 0 |
| 100 | 2000 ms | 5988 | 2027.9 | 2073.8 | 2091.2 | 0 | 12 |

What it shows: the sender's wait is the receiver's delay plus a few
milliseconds. When the receiver slows from 200 ms to 2 s, every sender request
slows to about 2 s too, and k6 starts dropping iterations because it runs out
of virtual users waiting on slow replies. The other two runs at 100 req/s with
a 2 s delay had p95 of 2041.2 ms and 2419.7 ms (54 dropped iterations), so the
slow case is also less stable.

What it does not show: anything about losing messages. The Phase 3 demo showed
that problem, which load numbers cannot: with the receiver DOWN, v0 loses the
message (it is never tried again).

## Phase 8 load comparison: v0-direct vs Dakiya (2026-12-08)

Computer: see [The computer](#the-computer). Nothing else heavy was running; k6 ran in Docker
on the same laptop as the system under test.

Versions (Git commit):
- v0-direct: tag `v0-direct` (commit `a59acbc`), built in a separate `git worktree` and started
  as a separate Compose project (`-p dakiya-v0`). The Dakiya stack was stopped meanwhile.
- Dakiya: commit `a1924d5`, normal profile (NOT the fast profile): `docker compose up -d --build`.
  The v0 stack was stopped meanwhile. The two were never running at the same time.

Commands (receiver delay D = 200 ms at rates 50, 100, 200; D = 2000 ms at rate 100):
```
# v0-direct
docker compose -p dakiya-v0 --env-file <main>/.env -f <worktree>/compose.yml up -d --build --wait
python tests/load/run_load.py --rate N --delay-ms D --runs 3 --label p8-v0-direct --network dakiya-v0_default
# Dakiya
docker compose up -d --build --wait
python tests/load/run_load.py --rate N --delay-ms D --runs 3 --label p8-dakiya --e2e
```
Each run: a new sender, 60 s of k6 at a constant arrival rate. With `--e2e` the runner then waits
until that sender has nothing PENDING, QUEUED or SENDING, and reads from PostgreSQL the time from
`deliveries.created_at` to `delivered_at` (database clock).

Words used in the tables:
- **API p50/p95**: how long the SENDER waited for the reply to `POST /v1/events`.
- **End-to-end p50/p95** (Dakiya only): from "accepted" to "the receiver answered 2xx".
  For v0-direct the API time already includes the delivery, because v0 delivers inside the request.
- **Dropped iterations**: requests k6 could not start on time because all its virtual users were
  still waiting for replies.
- **Backlog clear time**: seconds from the end of the 60 s run until nothing was left to deliver.

### Middle runs

| Setting | v0-direct API p50 / p95 | v0 dropped | Dakiya API p50 / p95 | Dakiya errors | Dakiya end-to-end p50 / p95 | Backlog clear | Delivered / DEAD |
|---|---|---|---|---|---|---|---|
| 50 req/s, 200 ms receiver | 207.9 / 211.1 ms | 0 | 6.8 / 15.8 ms | 0 | 283.6 / 335.4 ms | 0.0 s | 3000 / 0 |
| 100 req/s, 200 ms receiver | 206.1 / 208.0 ms | 0 | 9.8 / 25.3 ms | 0 | 319.0 / 4,045.2 ms | 1.2 s | 6000 / 0 |
| 200 req/s, 200 ms receiver | 204.0 / 207.5 ms | 1,003 | 8.8 / 59.8 ms | 0 | 28,293.2 / 40,309.2 ms | 40.4 s | 12001 / 0 |
| 100 req/s, 2 s receiver | 2,058.7 / 2,125.3 ms | 29 | 9.0 / 21.2 ms | 0 | 98,858.8 / 186,323.8 ms | 194.9 s | 6005 / 0 |

Error rate was 0 in every v0-direct run.

### All runs (so the spread is visible)

| Setting | Version | Run | Requests | API p95 (ms) | Error rate | Dropped | End-to-end p50 / p95 (ms) | Backlog clear (s) |
|---|---|---|---|---|---|---|---|---|
| 50 req/s, 200 ms | v0 | 1 / 2 / 3 | 3001 / 3001 / 3001 | 230.1 / 209.7 / 211.1 | 0 / 0 / 0 | 0 / 0 / 0 | | |
| | Dakiya | 1 | 3001 | 21.4 | 0 | 0 | 296.8 / 375.2 | 0.1 |
| | Dakiya | 2 | 3000 | 13.0 | 0 | 0 | 280.6 / 329.4 | 0.0 |
| | Dakiya | 3 | 3000 | 15.8 | 0 | 0 | 283.6 / 335.4 | 0.0 |
| 100 req/s, 200 ms | v0 | 1 / 2 / 3 | 6001 / 6000 / 6001 | 208.4 / 208.0 / 207.9 | 0 / 0 / 0 | 0 / 0 / 0 | | |
| | Dakiya | 1 | 5637 | **6,078.9** | **1.2 %** | **366** | 325.3 / 3,254.0 | 0.1 |
| | Dakiya | 2 | 6000 | 20.4 | 0 | 0 | 5,408.6 / 13,864.1 | 0.1 |
| | Dakiya | 3 | 6000 | 25.3 | 0 | 0 | 319.0 / 4,045.2 | 1.2 |
| 200 req/s, 200 ms | v0 | 1 / 2 / 3 | 10905 / 12001 / 12001 | 207.5 / 216.9 / 205.9 | 0 / 0 / 0 | 1,003 / 0 / 0 | | |
| | Dakiya | 1 | 12001 | 34.5 | 0 | 0 | 11,448.0 / 21,663.5 | 21.5 |
| | Dakiya | 2 | 6751 | **29,992.4** | **30.3 %** | **4,523** | 57,815.2 / 61,831.8 | 49.3 |
| | Dakiya | 3 | 12001 | 59.8 | 0 | 0 | 28,293.2 / 40,309.2 | 40.4 |
| 100 req/s, 2 s | v0 | 1 / 2 / 3 | 5966 / 5971 / 5964 | 2,100.7 / 2,125.3 / 2,189.9 | 0 / 0 / 0 | 34 / 29 / 37 | | |
| | Dakiya | 1 | 6005 | 21.2 | 0 | 0 | 98,858.8 / 186,323.8 | 194.9 |
| | Dakiya | 2 | 6001 | 23.4 | 0 | 0 | 98,873.2 / 185,771.8 | 193.2 |
| | Dakiya | 3 | 6001 | 17.0 | 0 | 0 | 96,491.8 / 188,721.6 | 198.3 |

DEAD was 0 in every Dakiya run.

What it shows:
- **The sender waits much less.** v0-direct makes the sender wait for the receiver, so its API time
  is the receiver's delay plus a few ms (about 208 ms with a 200 ms receiver, about 2.1 s with a 2 s
  receiver). Dakiya replies after saving to PostgreSQL, so in the middle runs the sender's p95 was
  15.8 to 59.8 ms, and it did NOT grow when the receiver slowed from 200 ms to 2 s (21.2 ms).
- **No accepted event ended DEAD**, in any run.
- **Delivery itself is slower than a direct call**: at 50 req/s the end-to-end p50 was 283.6 ms
  against v0's 207.9 ms, because each message waits for the publisher's next run and goes through
  Kafka before the 200 ms HTTP call.

What it does NOT show:
- That Dakiya delivers faster. It does not; see the end-to-end column.
- That Dakiya sustains 200 req/s on this laptop. It accepted them, but delivery fell behind
  (next section).
- Anything about a real deployment: one laptop, one Kafka broker, one PostgreSQL, k6 on the same machine.

## Limitations of these results

1. **Lower API p95 means the sender waits less. Delivery is not faster.** Dakiya's end-to-end
   time is longer than a direct call (at 50 req/s: p50 283.6 ms vs 207.9 ms for v0-direct). That
   is the trade-off: the sender is no longer tied to the receiver's speed or health, and in return
   each message takes a longer path (save, publisher poll, Kafka, worker, HTTP).

2. **At 200 req/s the backlog grew, so we do NOT claim Dakiya sustains 200 req/s on this laptop.**
   In the middle run the end-to-end p50 was 28,293.2 ms and the backlog needed 40.4 s after the
   run ended. Delivery rate in that run: 12,001 deliveries / (60 s + 40.4 s) = about 119.5 per
   second, below the 200 per second that arrived. The per-endpoint window was not the limit
   (50 / 0.2 s = 250 per second); this laptop was.

3. **Some runs stalled.** Dakiya run 1 at 100 req/s had an API p95 of 6,078.9 ms, a 1.2 % error
   rate and 366 dropped iterations. Run 2 at 200 req/s had an API p95 of 29,992.4 ms and 30.3 %
   errors (k6 gives up after 30 s). In the container logs at those moments, the API waited more than
   3 s for a PostgreSQL connection, and Kafka logged a heartbeat that "timed out before it could be
   sent". Both point to the whole Docker VM stalling, which fits the known memory limit of this
   laptop (about 2 GB for all containers, see PROGRESS.md). The cause was not proven with saved
   data, so these runs are reported as limits of this laptop, not as typical numbers. Note: in the
   30 % run, k6 stopped waiting, but the API still saved many of those requests: 5,356 deliveries
   were made, more than the 202 replies k6 saw (6,751 requests x (1 - 0.303) = about 4,704). All of them were delivered;
   none was DEAD.

4. **Little's Law sets the speed for one slow receiver.** Little's Law: work in progress = rate x
   time per item, so rate = work in progress / time per item. Dakiya allows at most 50 deliveries
   in flight per endpoint (the window), and each takes 2 s with the 2 s receiver:
   ```
   maximum rate      = 50 / 2 s                 = 25 deliveries per second
   events sent       = 6,005 in 60 s              (about 100 per second)
   time to deliver   = 6,005 / 25               = 240.2 s, counted from the start
   predicted backlog = 240.2 s - 60 s            = 180.2 s after sending stops
   measured          = 194.9 s (middle run; 193.2 and 198.3 in the others)
   real rate         = 6,005 / (60 + 194.9) s   = about 23.6 per second
   ```
   The real rate is a little under 25 because each delivery takes slightly more than 2 s (network,
   signing, saving the result, waiting for the next publisher run). This limit is on purpose: it
   stops one slow receiver from taking all 300 worker slots.

5. **One machine, one broker, one database.** Everything ran on one laptop: one Kafka broker
   (replication factor 1), one PostgreSQL, k6 and the system under test sharing the same CPU and
   memory. The numbers say nothing about a cluster, about network latency between machines, or
   about what happens when a broker or disk is lost for good.

6. **Small sample.** Three runs of 60 s per setting. The all-runs table shows that runs of the same
   setting can differ a lot (for example end-to-end p95 at 100 req/s: 3,254.0, 13,864.1 and 4,045.2 ms).

## Phase 8 failure tests (2026-12-08)

Computer: see [The computer](#the-computer).

- Date: 2026-12-08
- Code: commit `a1924d5` (after the fixes in DECISIONS.md "Bugs found by failure testing")
- Stack: `docker compose -f compose.yml -f compose.fast.yml up -d --build` (fast profile: retries after 2, 5, 10, 20, 40 s; leases 15 s)
- Command: `python tests/failure/run.py --all`, three times in a row
- A test passes only if missing = 0, DEAD = 0 and its own condition holds.
- Source: the 15 files `tests/failure/output/test{1..5}-20261208-131334.json` to `...-132603.json`.

| Test | Round | Accepted (202) | Received | Missing | Repeats | DEAD | Time (s) | Own condition |
|------|-------|---------------|----------|---------|---------|------|----------|---------------|
| 1 Receiver DOWN for 20 s | 1 | 1000 | 1000 | 0 | 0 | 0 | 44.2 | all 1,000 arrived: yes |
| | 2 | 1000 | 1000 | 0 | 0 | 0 | 44.6 | yes |
| | 3 | 1000 | 1000 | 0 | 0 | 0 | 44.5 | yes |
| 2 Worker killed while SENDING | 1 | 300 | 300 | 0 | 50 | 0 | 53.4 | 50 SENDING at the kill: yes |
| | 2 | 300 | 300 | 0 | 50 | 0 | 52.9 | yes |
| | 3 | 300 | 300 | 0 | 50 | 0 | 52.7 | yes |
| 3 Kafka stopped for 60 s | 1 | 1799 | 1799 | 0 | 0 | 0 | 93.3 | 1200 replies during the outage, all 202 |
| | 2 | 1799 | 1799 | 0 | 0 | 0 | 90.9 | 1199 replies, all 202 |
| | 3 | 1799 | 1799 | 0 | 0 | 0 | 90.9 | 1200 replies, all 202 |
| 4 PostgreSQL stopped for 30 s | 1 | 598 | 598 | 0 | 0 | 0 | 61.0 | 546 replies during the outage, all 503 |
| | 2 | 659 | 659 | 0 | 0 | 0 | 61.0 | 469 replies, all 503 |
| | 3 | 629 | 629 | 0 | 1 | 0 | 61.0 | 541 replies, all 503 |
| 5 Replies lost (LOSE_REPLY) | 1 | 50 | 50 | 0 | 50 | 0 | 8.3 | every ID at least twice, 50 unique: yes |
| | 2 | 50 | 50 | 0 | 50 | 0 | 8.4 | yes |
| | 3 | 50 | 50 | 0 | 50 | 0 | 8.3 | yes |

Result: 15 of 15 passed. 11,333 events accepted in total
(3 x 1,000 + 3 x 300 + 3 x 1,799 + 598 + 659 + 629 + 3 x 50), 0 missing, 0 DEAD.

Notes:
- Repeats are expected (at-least-once). Test 2: the 50 deliveries in flight at the kill (one
  endpoint's window) were sent again after their leases ran out. Test 5: every first reply was lost
  on purpose. Test 4, round 3: one delivery reached the receiver twice. A SQL query run by hand
  (its output was not saved to a file) showed attempt 1 as `LEASE_EXPIRED` and attempt 2 as 200:
  it was sent, the result could not be saved while PostgreSQL was down, the lease ran out, and the
  sweeper sent it again. To check again:
  `SELECT d.id, a.attempt_no, a.http_status, a.error FROM deliveries d JOIN delivery_attempts a ON a.delivery_id = d.id WHERE d.application_id = (SELECT id FROM applications WHERE name = 'ft-postgres-stops' ORDER BY created_at DESC LIMIT 1) AND d.attempt_count > 1;`
- Test 4 accepts only some of the ~1,200 requests: requests during the outage correctly get 503
  and are not promised.
- Before the fixes, an earlier round 2 failed test 4: some replies during the outage were 500 (not
  503), and the script judged requests by when they were sent. Nothing was lost in that run either
  (630 accepted, 630 received). Details: DECISIONS.md, "Bugs found by failure testing".

What it shows: for each of five failures (receiver down, worker killed, Kafka stopped, PostgreSQL
stopped, replies lost), every event that got 202 reached the receiver, and none ended DEAD, three
times in a row. While Kafka was down the API kept accepting; while PostgreSQL was down it never said
202 (only 503).

What it does not show: failures that last longer than these outages, several failures at once,
data loss inside PostgreSQL or Kafka themselves (a lost disk), network partitions between machines,
or behaviour with more than one worker process. The fast profile was used, so retry delays were
seconds, not minutes.

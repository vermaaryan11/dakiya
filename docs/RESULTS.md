# Results

Only numbers measured on this computer, with the date and the command used.
Each setting was run 3 times; the table shows the **middle run** (the run with
the median p95), so one lucky or unlucky run does not decide the number.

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

The Phase 3 demo showed the other problem, which load numbers do not show:
with the receiver DOWN, v0 loses the message (it is never tried again).

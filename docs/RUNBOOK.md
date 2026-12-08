# Runbook

Commands are shown for Git Bash. In PowerShell use `.\mvnw.cmd` instead of `./mvnw`.
Before anything: Docker Desktop must be running, and `JAVA_HOME` must point to a JDK 21+
(on this laptop `C:\Program Files\Java\jdk-22`).

## First time
```
cp .env.example .env          # then put strong random values in .env
```

## Start
```
docker compose up -d --build     # start everything (PostgreSQL, Kafka, API, worker, receiver-sim)
docker compose ps                # see what is running and whether it is healthy
```
Fast profile (short retry delays and leases, used by the failure tests):
```
docker compose -f compose.yml -f compose.fast.yml up -d --build
```

## Check it is alive
```
curl http://localhost:8080/actuator/health     # API  -> {"status":"UP"}
curl http://localhost:9090/actuator/health     # receiver-sim
```

## Stop
```
docker compose stop              # stop, keeping data
docker compose start             # start again
```
`docker compose down -v` also DELETES the database and Kafka data. Only do it on purpose.

## Test
```
./mvnw verify                    # run all tests (needs Docker; uses Testcontainers)
```
This laptop gives Docker only about 2 GB of memory. Stop the Compose stack
(`docker compose stop`) before running the tests, or both will be slow.

## Read logs
```
docker compose logs -f app-api
docker compose logs -f app-worker
docker compose logs --tail 100 kafka
```

## Connect to the database
```
docker compose exec postgres psql -U dakiya -d dakiya
```
Useful queries:
```
SELECT status, count(*) FROM deliveries GROUP BY status;
SELECT * FROM deliveries WHERE status = 'DEAD' ORDER BY updated_at DESC LIMIT 20;
```

## What to do with DEAD deliveries
A DEAD delivery failed 6 times over about 11 hours (1 m, 5 m, 30 m, 2 h, 8 h between attempts).
Dakiya stops trying and waits for a person. Nothing is deleted.

1. Find them:
   ```
   curl -s "localhost:8080/v1/deliveries?status=DEAD&limit=100" -H "Authorization: Bearer $KEY"
   curl -s localhost:8080/v1/deliveries/summary -H "Authorization: Bearer $KEY"
   ```
2. See why: `GET /v1/deliveries/{id}` lists every attempt.
   | `error` | Usually means | Fix it at |
   |---------|---------------|-----------|
   | `HTTP_5xx` | receiver crashing or overloaded | the receiver |
   | `HTTP_401` / `HTTP_403` | receiver rejects the signature (wrong secret?) | the receiver's secret |
   | `HTTP_404` | wrong URL path | register a corrected endpoint |
   | `TIMEOUT` | receiver slower than 5 s per reply (or 10 s in total) | make the receiver reply first, work later |
   | `CONNECTION_FAILED` | receiver not running, wrong host or port, DNS | the receiver or its DNS |
   | `URL_BLOCKED` | the host now resolves to a private address | DNS (possible attack); do NOT replay until understood |
   | `LEASE_EXPIRED` | a Dakiya worker died during the attempt | check `docker compose logs app-worker` |
3. Fix the cause FIRST. Replaying into a broken receiver only makes 6 more failures.
4. Replay each one:
   ```
   curl -s -X POST localhost:8080/v1/deliveries/<id>/replay -H "Authorization: Bearer $KEY"
   ```
   Reply 202 = it gets a new cycle of 6 attempts, the first one now. 409 = it is no longer
   DEAD (someone replayed it already). Attempt numbers continue (7, 8, ...); that is intended.
5. Watch `GET /v1/deliveries/summary` until DEAD stops and DELIVERED grows.

To replay many at once, loop over the list (Git Bash):
```
curl -s "localhost:8080/v1/deliveries?status=DEAD&limit=100" -H "Authorization: Bearer $KEY"   | python -c "import json,sys; [print(d['id']) for d in json.load(sys.stdin)['items']]"   | while read id; do curl -s -X POST localhost:8080/v1/deliveries/$id/replay -H "Authorization: Bearer $KEY"; echo; done
```

## Things that look wrong but are fine
- A receiver gets the same `webhook-id` twice: at-least-once delivery after a crash or a lost
  reply. Receivers must ignore repeats.
- Rows stuck in SENDING right after `app-worker` was killed: the sweeper frees them when the
  30 s lease runs out.
- Attempt numbers above 6: the delivery was replayed.

## Failure tests and load tests
```
docker compose -f compose.yml -f compose.fast.yml up -d --build   # fast profile first
python tests/failure/run.py --all                                  # all five failure tests
python tests/load/run_load.py --rate 100 --delay-ms 200 --runs 3 --label dakiya
```

## Common problems
| Problem | First check |
|---------|-------------|
| `failed to connect to the docker API` | Start Docker Desktop |
| Port already in use | Another PostgreSQL or app uses 5432/8080/9090/9092; change the LEFT port in compose.yml |
| App cannot reach Kafka | Inside Docker use `kafka:19092`; on the laptop use `localhost:9092` |
| App restarts with "Schema validation" | Entity does not match the Flyway table; add a NEW migration |
| Containers killed (exit 137) | Out of memory: stop other programs; raise Docker's memory |
| `mvnw: not found` / `\r` errors in Docker | Windows line endings; `.gitattributes` keeps `mvnw` LF |

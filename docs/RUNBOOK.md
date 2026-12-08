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

## Common problems
| Problem | First check |
|---------|-------------|
| `failed to connect to the docker API` | Start Docker Desktop |
| Port already in use | Another PostgreSQL or app uses 5432/8080/9090/9092; change the LEFT port in compose.yml |
| App cannot reach Kafka | Inside Docker use `kafka:19092`; on the laptop use `localhost:9092` |
| App restarts with "Schema validation" | Entity does not match the Flyway table; add a NEW migration |
| Containers killed (exit 137) | Out of memory: stop other programs; raise Docker's memory |
| `mvnw: not found` / `\r` errors in Docker | Windows line endings; `.gitattributes` keeps `mvnw` LF |

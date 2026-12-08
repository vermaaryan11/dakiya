# Phase 1: Project skeleton and Docker

## What we built, in five simple sentences
1. A Maven project with two parts: `dakiya-server` (the real product) and `receiver-sim` (a fake FoodApp).
2. One jar that runs as the API (profile `api`) or as the worker (profile `worker`).
3. A settings class, `DakiyaProperties`, that refuses to start if a setting is missing or silly.
4. A `compose.yml` that starts PostgreSQL, Kafka, the API, the worker and receiver-sim with one command.
5. A test base class that starts a REAL PostgreSQL and a REAL Kafka in Docker for the tests.

## New words
| Word | Simple meaning | Where in our code |
|------|----------------|-------------------|
| Docker image | A packed, read-only recipe of a program and everything it needs | `dakiya-server/Dockerfile` builds one |
| Container | A running copy of an image, like a process in its own box | `docker compose ps` lists them |
| Docker Compose | A file that starts several containers together and connects them | `compose.yml` |
| Spring profile | A named switch that turns groups of beans on or off | `api`, `worker` |
| Health check | A small command Docker runs to ask "are you OK?" | `healthcheck:` in `compose.yml` |
| KRaft | Kafka running without ZooKeeper; Kafka manages its own metadata | `kafka` service |
| Testcontainers | A library that starts real Docker containers for tests | `IntegrationTestBase` |
| Maven wrapper | A script (`mvnw`) that downloads the right Maven version by itself | `mvnw`, `mvnw.cmd` |

## Follow one request
`GET http://localhost:8080/actuator/health`
1. Docker forwards 127.0.0.1:8080 on the laptop to port 8080 in the `app-api` container.
2. Spring Security's `SecurityConfig` checks the path: `/actuator/health` is allowed for everyone.
3. Spring Actuator asks each health indicator (database, disk space...) and answers `{"status":"UP"}`.
4. Any other URL is denied (401/403) until Phase 2 adds API keys.

## The most important code
```java
@Validated
@ConfigurationProperties("dakiya")
public record DakiyaProperties(@NotNull @Valid Publisher publisher, ...) {
    public record Publisher(@NotNull Duration pollInterval,
                            @Min(1) @Max(5000) int batchSize, ...) {}
}
```
- `@ConfigurationProperties("dakiya")`: fill this record from the `dakiya:` section of `application.yml`.
- `record`: a small immutable class; settings cannot change after start.
- `Duration`: Spring turns "100ms" or "5s" into a real time value.
- `@Validated` + `@Min(1)`: if `batch-size` is 0, the app stops at start-up with a clear message.

## What can go wrong
| Problem | What Dakiya does |
|---------|------------------|
| A setting is missing or wrong | Refuses to start (tested in `DakiyaPropertiesValidationTest`) |
| Kafka starts slower than the app | Compose waits for Kafka's health check before starting the apps |
| An app crashes | `restart: unless-stopped` starts it again |
| The laptop runs out of memory | Each Java container is limited to 512 MB |

## Try it yourself
1. `docker compose up -d --build`, then `docker compose ps`. Wait until every service says `healthy`.
2. `docker compose stop kafka`, then `docker compose ps`. Then `docker compose start kafka`.
3. In `application.yml` set `batch-size: 0`, run the tests, and read the error. Put it back.

## Interview questions
1. Image vs container? — The image is the recipe (read-only); a container is a running instance of it. One image, many containers.
2. Why does Kafka need `kafka:19092` and `localhost:9092`? — Kafka tells clients which address to use; containers know the name `kafka`, the laptop only knows `localhost`.
3. What does Testcontainers give us that a fake database does not? — The real PostgreSQL and Kafka, with their real locking, SQL and failure behaviour.
4. Why one jar with two profiles? — One build and one test suite, but the API and worker can still restart and scale separately.
5. Why bind ports to 127.0.0.1? — So only this laptop can connect, not other computers on the Wi-Fi.

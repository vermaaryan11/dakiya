# Progress
Current phase: 3
Last updated: 2026-12-08

## Done
- [x] Phase 0: tools checked, Git, CLAUDE.md, docs skeleton
- [x] Phase 1: Maven skeleton, Dockerfiles, compose.yml (5 healthy services), settings class, Testcontainers base, CI. 6 tests pass.
- [x] Phase 2: applications, hashed API keys, AES-GCM endpoint secrets, Spring Security filters, endpoint API. 26 tests pass; curl demo done.

## In progress
- Phase 3: events with direct delivery (the deliberately bad version)

## Versions already checked (7 December 2026)
- Spring Boot 4.2.0 (manages Kafka 4.4.0, Flyway 12.11.0, Jackson 3.1.8,
  Testcontainers 2.0.5, HttpClient5 5.6.5, Awaitility 4.3.0, PostgreSQL driver 42.7.14)
- Testcontainers 2 artifacts: testcontainers-postgresql, testcontainers-kafka,
  testcontainers-junit-jupiter
- Docker images: postgres:17.12-alpine, apache/kafka:4.4.0,
  eclipse-temurin:21.0.13_9-jre-alpine / 21.0.13_9-jdk-alpine, grafana/k6:1.8.3

## Known problems
- Docker Desktop has only about 2 GB of memory. Run the test suite with the Compose stack stopped,
  or raise it with C:\Users\Asus\.wslconfig ([wsl2] memory=6GB) then `wsl --shutdown`.
- Free disk space on C: was about 3.9 GB. Avoid extra Docker images.
- The system JAVA_HOME points to a missing folder; it must be C:\Program Files\Java\jdk-22.
- Docker Desktop must be started by hand before building.

## Quiz results
| Phase | Question | Score 0-3 | Revise? |
|-------|----------|-----------|---------|

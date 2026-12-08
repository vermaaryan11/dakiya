# Progress
Current phase: 1
Last updated: 2026-12-07

## Done
- [x] Phase 0: tools checked, Git, CLAUDE.md, docs skeleton

## In progress
- Phase 0. Done: 0.1 OS detected (Windows 11), 0.2 tools checked,
  0.3 `git init -b main`, 0.4 .gitignore and .gitattributes, 0.5 CLAUDE.md,
  0.6 docs/ skeleton (PROGRESS, ARCHITECTURE, API, DATABASE, DECISIONS,
  TESTING, RESULTS, RUNBOOK).
- Next: write docs/learning/phase-0.md, confirm `git check-ignore .env`,
  commit "chore: project memory and documentation skeleton" (step 0.7),
  tag phase-0, then start Phase 1.
- The build plan lives in instructions.txt (the plan calls it DAKIYA_BUILD_PLAN.txt).
- Aryan asked to build quickly: skip per-phase waits and quizzes, ignore plan dates.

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

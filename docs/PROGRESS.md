# Progress
Current phase: 9 done (core complete); Phase 10 optional
Last updated: 2026-12-10

## Done
- [x] Phase 0: tools checked, Git, CLAUDE.md, docs skeleton
- [x] Phase 1: Maven skeleton, Dockerfiles, compose.yml (5 healthy services), settings class, Testcontainers base, CI. 6 tests pass.
- [x] Phase 2: applications, hashed API keys, AES-GCM endpoint secrets, Spring Security filters, endpoint API. 26 tests pass; curl demo done.
- [x] Phase 3: idempotent event API with direct delivery (tag v0-direct), receiver-sim, k6 load test. 48 tests pass. Baseline in RESULTS.md.
- [x] Phase 4: transactional outbox, publisher (SKIP LOCKED, commit before Kafka), Kafka topic, delivery query API.
      Demo: POST /v1/events replied in 29 ms with a 2000 ms receiver.
- [x] Phase 5: worker (claim, virtual threads, semaphore), fencing, sweeper, fair window, graceful stop.
      Demo: worker killed with 50 SENDING; all 100 IDs arrived, 0 missing, 50 repeats.
- [x] Phase 6: retries with jitter, DEAD after 6 attempts, replay, fast profile.
      Demo: DEAD after 6 attempts in 73 s (fast profile); replay -> attempt 7 DELIVERED; second replay 409.
- [x] Phase 7: Standard Webhooks signatures, UrlGuard + SafeDnsResolver (SSRF, DNS rebinding), receiver-sim verification.
      Demo: tampered body and 10-minute-old timestamp both 401; 169.254.169.254, 127.0.0.1, 10.0.0.5, [::1] all 400.
      152 tests pass (138 dakiya-server + 14 receiver-sim).
- Phases 4 to 7 were written first and tested together; see DECISIONS.md 19 and 20.
- [x] Phase 8: failure tests 15 of 15 passed (0 of 11,333 accepted events missing, 0 DEAD); load comparison
      v0-direct vs Dakiya in RESULTS.md; two 500-instead-of-503 bugs fixed (DECISIONS.md).
      162 tests pass (148 dakiya-server + 14 receiver-sim), 2026-12-10.
-## In progress
- Not pushed to GitHub yet (waiting for Aryan's OK). CI on GitHub not seen green yet.
- Quizzes: Phase 8 quiz and the final mock interview.

d. Nothing removed in clean-up. 162 tests pass.

## In progress
- Phase 9: README (results, what breaks, design principles, limitations at 100x), INTERVIEW.md
  (24 questions) and learning/phase-9.md written. Secret search done (none found); CI runner and JDK pinned. Still to do:
  fresh-clone check, clean-up re-run, resume bullets, tags phase-9 and v1.0. No push without asking.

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
- On Windows, scripts must call 127.0.0.1, not localhost: "localhost" tries ::1 first and waits about 2 s per call
  (Compose binds only 127.0.0.1).

## Quiz results
| Phase | Question | Score 0-3 | Revise? |
|-------|----------|-----------|---------|

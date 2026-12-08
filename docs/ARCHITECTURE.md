# Architecture

## 1. Overview diagram

```
     PayApp
       |  1. POST /v1/events
       v
   +--------+  2. save   +-------------+  3. find due   +-----------+
   |  API   |----------->| PostgreSQL  |--------------->| Publisher |
   +--------+            +-------------+                +-----------+
                            ^       ^                         |
              7. save result|       | frees stuck work        | 4. delivery ID
                            |   +---------+               +--------+
                            |   | Sweeper |               | Kafka  |
                            |   +---------+               +--------+
                       +--------+       5. take the ID        |
                       | Worker |<----------------------------+
                       +--------+
                            |  6. POST the message
                            v
                         FoodApp (receiver-sim in tests)
```

## 2. Each part's job

| Part | Process | Job |
|------|---------|-----|
| PostgreSQL | `postgres` container | The single source of truth: applications, endpoints, events, deliveries, attempts |
| Kafka | `kafka` container, KRaft mode (no ZooKeeper) | A conveyor belt that carries only delivery IDs from the publisher to the workers |
| API | `app-api` (profile `api`) | Accepts senders' requests, saves events and deliveries, answers questions about them |
| Publisher | `app-worker` (profile `worker`) | Finds due deliveries in PostgreSQL, marks them QUEUED, then puts their IDs on Kafka |
| Worker | `app-worker` | Takes an ID from Kafka, claims the delivery, POSTs the message, saves the result |
| Sweeper | `app-worker` | Gives back work whose lease (time limit) ran out because something crashed |
| receiver-sim | `receiver-sim` container | Plays FoodApp. Can be made slow, down, or "forgetful" for tests |

The API and the worker are the SAME jar (`dakiya-server`) started with different Spring
profiles. Each runs on port 8080 inside its own container; only the API is published
(127.0.0.1:8080).

### Why Kafka needs two addresses
Containers reach Kafka by its Compose name: `kafka:19092` (the INTERNAL listener).
Programs on the laptop (tests, tools) use `localhost:9092` (the EXTERNAL listener).
Kafka tells each client which address to use next, so each listener must advertise an
address that its own clients can actually reach.

## 3. The life of a delivery
(Phase 4 onward)

```
   PENDING ---> QUEUED ---> SENDING ---> DELIVERED
      ^            |            |------> DEAD      (no attempts left)
      +------------+------------+
        attempt failed, or lease ran out because something crashed
   DEAD ---> PENDING   when a person asks for a replay
```

## 4. Step-by-step flow
(Phase 4 onward)

## 5. What happens when each part crashes
(Phase 5 onward)

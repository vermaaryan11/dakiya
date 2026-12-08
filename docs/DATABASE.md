# Database

PostgreSQL. Flyway owns the tables (`dakiya-server/src/main/resources/db/migration`).
Hibernate only VALIDATES that entities match (`ddl-auto: validate`).
Never edit an old migration; add a new one.

Data access: Spring Data JPA for `applications`, `endpoints` and `endpoint_subscriptions`
(simple CRUD). Plain SQL with `JdbcClient` for `events`, `deliveries` and
`delivery_attempts`, because they need PostgreSQL features such as `ON CONFLICT`,
`FOR UPDATE SKIP LOCKED` and `RETURNING`.

## applications (V1)
Purpose: senders such as PayApp.

| Column | Meaning |
|--------|---------|
| id | UUID chosen by Dakiya |
| name | Display name, up to 100 characters |
| api_key_hash | SHA-256 of the API key, 64 hex characters. The key itself is never stored |
| created_at | Database time of creation |

Rules and indexes:
- `UNIQUE (api_key_hash)`: every request looks the sender up by this hash, so it needs an
  index, and two senders must never share a key.

## endpoints (V1)
Purpose: receiver URLs (such as FoodApp's) belonging to one sender.

| Column | Meaning |
|--------|---------|
| id | UUID |
| application_id | The owning sender. Every query filters by it (rule R10) |
| url | Where to POST, up to 2048 characters |
| secret_encrypted | AES-256-GCM of the signing secret: base64(nonce + ciphertext + tag) |
| created_at | Database time of creation |

## endpoint_subscriptions (V1)
Purpose: which event types each endpoint wants (one row per endpoint and type).

- `PRIMARY KEY (endpoint_id, event_type)`: no duplicate subscriptions.
- `ON DELETE CASCADE`: deleting an endpoint removes its subscriptions.

## events (V2)
Purpose: messages accepted from a sender. Written once, never changed.

| Column | Meaning |
|--------|---------|
| id | UUID chosen by Dakiya. Sent to receivers as `webhook-id` (the same on every retry) |
| application_id | The sender (R10) |
| idempotency_key | The sender's `Idempotency-Key` header, up to 200 characters |
| request_hash | SHA-256 of type + data, to tell "same request again" from "same key, different request" |
| event_type | For example `payment.success` |
| body | The exact JSON text sent to receivers: `{"id","type","timestamp","data"}` |
| created_at | Database time of acceptance |

Rules and indexes:
- `UNIQUE (application_id, idempotency_key)`: the database itself refuses a second event with
  the same key from the same sender, even when 50 requests arrive at the same moment.
  `INSERT ... ON CONFLICT DO NOTHING RETURNING id` tells the API which case it is.
- `body` is `TEXT`, not `JSONB`: JSONB may reorder keys and change spacing, and every retry must
  send (and sign) exactly the same bytes.

## deliveries (V3)
Purpose: one event going to one endpoint. This table is the OUTBOX (Decision 9) and the state
machine of the whole system. PostgreSQL is the truth (R2); Kafka only carries `id`.

| Column | Meaning |
|--------|---------|
| id | UUID; also the Kafka key and value |
| application_id | The sender (R10), copied so listing needs no join |
| event_id, endpoint_id | What to send, and where |
| status | PENDING, QUEUED, SENDING, DELIVERED or DEAD (CHECK constraint) |
| attempt_count | Increased by the worker's claim. NEVER goes down (R5); it is also the fencing token (R6) |
| max_attempts | 6 per cycle. A replay raises it to `attempt_count + 6` |
| next_attempt_at | When it is due again (database clock, R9) |
| lease_until | Time limit of the current claim (QUEUED or SENDING); NULL otherwise (R8) |
| last_error | Short reason of the last failure, such as `HTTP_503`, `TIMEOUT`, `URL_BLOCKED`, `LEASE_EXPIRED` |
| created_at, updated_at, delivered_at | Database times |

Rules and indexes:
- `UNIQUE (event_id, endpoint_id)`: one delivery per event and endpoint.
- `ix_deliveries_due (next_attempt_at) WHERE status = 'PENDING'`: the publisher's search.
  Partial, so it only holds the rows that can be due.
- `ix_deliveries_leased (lease_until) WHERE status IN ('QUEUED','SENDING')`: the sweeper's search.
- `ix_deliveries_in_flight (endpoint_id) WHERE status IN ('QUEUED','SENDING')`: counting
  in-flight work per endpoint for the fair window (Decision 14).
- `ix_deliveries_list (application_id, created_at DESC, id DESC)`: `GET /v1/deliveries`, newest
  first, with the cursor `(created_at, id)`.

Who changes `status`:

| From -> To | Who | Condition in the UPDATE |
|-----------|-----|--------------------------|
| PENDING -> QUEUED | publisher | `FOR UPDATE SKIP LOCKED`, due, endpoint under its window |
| QUEUED -> PENDING | publisher (Kafka failed) | `WHERE status = 'QUEUED'` |
| QUEUED -> SENDING | worker claim | `WHERE id = ? AND status = 'QUEUED'` (R4) |
| SENDING -> DELIVERED / PENDING / DEAD | worker result | `WHERE status = 'SENDING' AND attempt_count = :claimed` (R6) |
| QUEUED or SENDING -> PENDING / DEAD | sweeper | `lease_until < now()` |
| DEAD -> PENDING | replay | `WHERE status = 'DEAD'` |

## delivery_attempts (V4)
Purpose: history. One row per HTTP attempt, or per attempt lost in a crash.

| Column | Meaning |
|--------|---------|
| id | Number generated by the database |
| delivery_id | The delivery |
| attempt_no | The `attempt_count` the worker claimed |
| started_at | Database time of the claim |
| duration_ms | How long the HTTP call took (NULL if lost) |
| http_status | The receiver's status code (NULL if there was no answer) |
| error | NULL on success; otherwise `HTTP_503`, `TIMEOUT`, `CONNECTION_FAILED`, `URL_BLOCKED`, `LEASE_EXPIRED`, ... |

Rules:
- `UNIQUE (delivery_id, attempt_no)`: the worker writes the attempt only when its fenced update
  changed a row, and the sweeper uses `ON CONFLICT DO NOTHING`, so an attempt is never counted twice.

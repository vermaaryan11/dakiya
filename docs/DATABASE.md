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

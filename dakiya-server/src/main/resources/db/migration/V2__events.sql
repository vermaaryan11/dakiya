-- Accepted events. body is TEXT, not JSONB, because JSONB can reorder keys.
-- Every retry must send exactly the same characters (and later, the same signed bytes).
CREATE TABLE events (
  id               UUID PRIMARY KEY,
  application_id   UUID NOT NULL REFERENCES applications(id),
  idempotency_key  VARCHAR(200) NOT NULL,
  request_hash     VARCHAR(64)  NOT NULL,
  event_type       VARCHAR(100) NOT NULL,
  body             TEXT NOT NULL,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uq_events_idempotency UNIQUE (application_id, idempotency_key)
);

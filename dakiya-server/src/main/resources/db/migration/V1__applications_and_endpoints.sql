-- Senders (such as PayApp), their receiver URLs, and which event types each URL wants.
CREATE TABLE applications (
  id            UUID PRIMARY KEY,
  name          VARCHAR(100) NOT NULL,
  api_key_hash  VARCHAR(64)  NOT NULL UNIQUE,
  created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE endpoints (
  id                UUID PRIMARY KEY,
  application_id    UUID NOT NULL REFERENCES applications(id),
  url               VARCHAR(2048) NOT NULL,
  secret_encrypted  TEXT NOT NULL,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE endpoint_subscriptions (
  endpoint_id  UUID NOT NULL REFERENCES endpoints(id) ON DELETE CASCADE,
  event_type   VARCHAR(100) NOT NULL,
  PRIMARY KEY (endpoint_id, event_type)
);

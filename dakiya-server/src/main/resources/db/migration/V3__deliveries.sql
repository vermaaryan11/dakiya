-- One delivery = one event going to one endpoint. This table is our OUTBOX: it is written
-- in the same transaction as the event, and the publisher moves due rows to Kafka.
CREATE TABLE deliveries (
  id               UUID PRIMARY KEY,
  application_id   UUID NOT NULL REFERENCES applications(id),
  event_id         UUID NOT NULL REFERENCES events(id),
  endpoint_id      UUID NOT NULL REFERENCES endpoints(id),
  status           VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (status IN
                   ('PENDING','QUEUED','SENDING','DELIVERED','DEAD')),
  attempt_count    INT NOT NULL DEFAULT 0,
  max_attempts     INT NOT NULL,
  next_attempt_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  lease_until      TIMESTAMPTZ,
  last_error       VARCHAR(500),
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  delivered_at     TIMESTAMPTZ,
  CONSTRAINT uq_deliveries_event_endpoint UNIQUE (event_id, endpoint_id)
);

-- The publisher looks for due PENDING rows.
CREATE INDEX ix_deliveries_due ON deliveries (next_attempt_at)
  WHERE status = 'PENDING';
-- The sweeper looks for expired leases.
CREATE INDEX ix_deliveries_leased ON deliveries (lease_until)
  WHERE status IN ('QUEUED','SENDING');
-- Fair sharing counts work in progress per endpoint.
CREATE INDEX ix_deliveries_in_flight ON deliveries (endpoint_id)
  WHERE status IN ('QUEUED','SENDING');
-- GET /v1/deliveries: newest first for one sender, with cursor pagination.
CREATE INDEX ix_deliveries_list
  ON deliveries (application_id, created_at DESC, id DESC);

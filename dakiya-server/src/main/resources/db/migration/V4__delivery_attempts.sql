-- One row per HTTP attempt (or per attempt lost to a crash: error = 'LEASE_EXPIRED').
CREATE TABLE delivery_attempts (
  id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  delivery_id  UUID NOT NULL REFERENCES deliveries(id),
  attempt_no   INT NOT NULL,
  started_at   TIMESTAMPTZ NOT NULL,
  duration_ms  INT,
  http_status  INT,
  error        VARCHAR(500),
  CONSTRAINT uq_attempts UNIQUE (delivery_id, attempt_no)
);

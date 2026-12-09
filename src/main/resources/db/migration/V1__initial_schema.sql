CREATE TABLE short_link (
  code VARCHAR(32) PRIMARY KEY,
  destination VARCHAR(2048) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL,
  expires_at TIMESTAMP WITH TIME ZONE,
  clicks BIGINT NOT NULL DEFAULT 0,
  last_accessed_at TIMESTAMP WITH TIME ZONE,
  disabled BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE TABLE workflow_run (
  id VARCHAR(36) PRIMARY KEY,
  snapshot TEXT NOT NULL,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE TABLE workflow_event (
  run_id VARCHAR(36) NOT NULL REFERENCES workflow_run(id),
  sequence_no BIGINT NOT NULL,
  happened_at VARCHAR(40) NOT NULL,
  actor VARCHAR(100) NOT NULL,
  event_type VARCHAR(80) NOT NULL,
  details TEXT NOT NULL,
  previous_hash VARCHAR(64) NOT NULL,
  event_hash VARCHAR(64) NOT NULL,
  PRIMARY KEY (run_id, sequence_no)
);

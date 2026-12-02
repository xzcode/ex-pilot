CREATE TABLE run_idempotency_v10 (
    operation TEXT NOT NULL CHECK (operation IN ('start','retry','resume','follow-up')),
    target_id TEXT NOT NULL,
    request_key TEXT NOT NULL,
    fingerprint TEXT NOT NULL,
    run_id TEXT NOT NULL REFERENCES runs(id),
    created_at TEXT NOT NULL,
    PRIMARY KEY (operation, target_id, request_key)
);
INSERT INTO run_idempotency_v10 SELECT operation,target_id,request_key,fingerprint,run_id,created_at FROM run_idempotency;
DROP TABLE run_idempotency;
ALTER TABLE run_idempotency_v10 RENAME TO run_idempotency;

CREATE TABLE run_followups (
    child_run_id TEXT PRIMARY KEY REFERENCES runs(id),
    source_run_id TEXT NOT NULL REFERENCES runs(id),
    context_sha256 TEXT NOT NULL CHECK (length(context_sha256)=64),
    user_prompt TEXT NOT NULL,
    created_at TEXT NOT NULL,
    CHECK (child_run_id <> source_run_id)
);
CREATE INDEX run_followups_source ON run_followups(source_run_id);

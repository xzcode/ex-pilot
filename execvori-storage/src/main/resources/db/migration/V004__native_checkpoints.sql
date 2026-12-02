ALTER TABLE runs ADD COLUMN checkpoint_pause_requested_at TEXT;

CREATE TABLE runtime_checkpoints (
    run_id TEXT PRIMARY KEY REFERENCES runs(id),
    revision INTEGER NOT NULL CHECK (revision > 0),
    runtime_id TEXT NOT NULL,
    format TEXT NOT NULL,
    content TEXT NOT NULL,
    summary TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE TABLE runtime_operations (
    run_id TEXT NOT NULL REFERENCES runs(id),
    operation_id TEXT NOT NULL,
    kind TEXT NOT NULL,
    description TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('STARTED','COMPLETED')),
    started_at TEXT NOT NULL,
    completed_at TEXT,
    PRIMARY KEY (run_id, operation_id),
    CHECK ((status='STARTED' AND completed_at IS NULL) OR (status='COMPLETED' AND completed_at IS NOT NULL))
);

CREATE UNIQUE INDEX runtime_operations_one_started ON runtime_operations(run_id) WHERE status='STARTED';

CREATE TABLE run_continuations (
    child_run_id TEXT PRIMARY KEY REFERENCES runs(id),
    source_run_id TEXT NOT NULL UNIQUE REFERENCES runs(id),
    source_revision INTEGER NOT NULL CHECK (source_revision > 0),
    source_sha256 TEXT NOT NULL,
    created_at TEXT NOT NULL,
    CHECK (child_run_id <> source_run_id)
);

CREATE TABLE run_idempotency (
    operation TEXT NOT NULL CHECK (operation IN ('start','retry','resume')),
    target_id TEXT NOT NULL,
    request_key TEXT NOT NULL,
    fingerprint TEXT NOT NULL,
    run_id TEXT NOT NULL REFERENCES runs(id),
    created_at TEXT NOT NULL,
    PRIMARY KEY (operation, target_id, request_key)
);

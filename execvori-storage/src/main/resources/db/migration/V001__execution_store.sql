CREATE TABLE projects (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    workspace TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE TABLE sessions (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES projects(id),
    runtime_id TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE TABLE runs (
    id TEXT PRIMARY KEY,
    session_id TEXT NOT NULL REFERENCES sessions(id),
    prompt TEXT NOT NULL,
    scenario TEXT NOT NULL,
    previous_run_id TEXT REFERENCES runs(id),
    state TEXT NOT NULL CHECK (state IN ('QUEUED','RUNNING','WAITING_APPROVAL','PAUSED','RECOVERING','SUCCEEDED','FAILED','CANCELED')),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE events (
    event_id TEXT PRIMARY KEY,
    run_id TEXT NOT NULL REFERENCES runs(id),
    sequence INTEGER NOT NULL CHECK (sequence > 0),
    timestamp TEXT NOT NULL,
    source TEXT NOT NULL,
    schema_version INTEGER NOT NULL CHECK (schema_version > 0),
    type TEXT NOT NULL,
    payload TEXT NOT NULL,
    expected_state TEXT NOT NULL,
    next_state TEXT NOT NULL,
    UNIQUE (run_id, sequence)
);

CREATE TABLE approvals (
    id TEXT PRIMARY KEY,
    run_id TEXT NOT NULL REFERENCES runs(id),
    description TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('PENDING','APPROVED','DENIED','EXPIRED')),
    created_at TEXT NOT NULL,
    resolved_at TEXT,
    CHECK ((status = 'PENDING' AND resolved_at IS NULL) OR (status <> 'PENDING' AND resolved_at IS NOT NULL))
);

CREATE INDEX sessions_project ON sessions(project_id);
CREATE INDEX runs_session_state ON runs(session_id, state);
CREATE INDEX approvals_run ON approvals(run_id);
CREATE UNIQUE INDEX approvals_one_pending ON approvals(run_id) WHERE status = 'PENDING';

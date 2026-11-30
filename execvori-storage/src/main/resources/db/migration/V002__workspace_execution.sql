ALTER TABLE runs ADD COLUMN cancellation_requested_at TEXT;

CREATE TABLE workspace_authorizations (
    project_id TEXT PRIMARY KEY REFERENCES projects(id),
    workspace TEXT NOT NULL,
    authorized INTEGER NOT NULL CHECK (authorized IN (0,1)),
    updated_at TEXT NOT NULL
);

CREATE TABLE workspace_execution_guards (
    project_id TEXT PRIMARY KEY REFERENCES projects(id),
    run_id TEXT NOT NULL UNIQUE REFERENCES runs(id),
    workspace TEXT NOT NULL,
    acquired_at TEXT NOT NULL
);

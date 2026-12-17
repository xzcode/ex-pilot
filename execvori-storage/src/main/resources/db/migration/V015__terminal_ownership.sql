CREATE TABLE terminal_leases (
    id TEXT PRIMARY KEY NOT NULL,
    project_id TEXT NOT NULL REFERENCES projects(id),
    workspace TEXT NOT NULL,
    grant_revision TEXT NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('RESERVED','ACTIVE','RECOVERY_REQUIRED','RELEASED')),
    process_id INTEGER CHECK (process_id > 0),
    process_started_at TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    disposition TEXT CHECK (disposition IN ('NOT_STARTED','OBSERVED_STOPPED','OPERATOR_RECONCILED')),
    CHECK ((process_id IS NULL) = (process_started_at IS NULL)),
    CHECK (state <> 'ACTIVE' OR process_id IS NOT NULL),
    CHECK (state <> 'RESERVED' OR process_id IS NULL),
    CHECK ((state = 'RELEASED') = (disposition IS NOT NULL))
);

CREATE UNIQUE INDEX terminal_current_project ON terminal_leases(project_id) WHERE state <> 'RELEASED';

CREATE INDEX terminal_project_history ON terminal_leases(project_id, created_at);

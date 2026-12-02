CREATE TABLE engineering_executions (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES projects(id),
    session_id TEXT NOT NULL UNIQUE REFERENCES sessions(id),
    run_id TEXT NOT NULL UNIQUE REFERENCES runs(id),
    profile_id TEXT NOT NULL,
    name TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('PIPELINE','GIT_COMMIT','GIT_PUSH','CI','DEPLOY')),
    source_execution_id TEXT REFERENCES engineering_executions(id),
    source_review_id TEXT REFERENCES engineering_reviews(id),
    workspace TEXT NOT NULL,
    configuration_sha256 TEXT NOT NULL,
    source_head TEXT NOT NULL,
    source_sha256 TEXT NOT NULL,
    plan TEXT NOT NULL,
    plan_sha256 TEXT NOT NULL,
    request_key TEXT,
    fingerprint TEXT NOT NULL,
    created_at TEXT NOT NULL,
    CHECK ((kind='PIPELINE' AND source_execution_id IS NULL AND source_review_id IS NULL)
        OR (kind<>'PIPELINE' AND source_execution_id IS NOT NULL AND source_review_id IS NOT NULL)),
    UNIQUE (project_id,request_key)
);

CREATE TABLE engineering_evidence (
    execution_id TEXT PRIMARY KEY REFERENCES engineering_executions(id),
    sha256 TEXT NOT NULL,
    source_sha256 TEXT NOT NULL,
    content TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE TABLE engineering_reviews (
    id TEXT PRIMARY KEY,
    execution_id TEXT NOT NULL REFERENCES engineering_executions(id),
    revision INTEGER NOT NULL CHECK (revision > 0),
    decision TEXT NOT NULL CHECK (decision IN ('ACCEPTED','REJECTED')),
    evidence_sha256 TEXT NOT NULL,
    source_sha256 TEXT NOT NULL,
    notes TEXT NOT NULL,
    created_at TEXT NOT NULL,
    UNIQUE (execution_id,revision)
);

CREATE TABLE engineering_milestones (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES projects(id),
    name TEXT NOT NULL,
    description TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK (revision >= 0),
    accepted_execution_id TEXT REFERENCES engineering_executions(id),
    accepted_review_id TEXT REFERENCES engineering_reviews(id),
    request_key TEXT,
    fingerprint TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    CHECK ((accepted_execution_id IS NULL AND accepted_review_id IS NULL)
        OR (accepted_execution_id IS NOT NULL AND accepted_review_id IS NOT NULL)),
    UNIQUE (project_id,request_key)
);

CREATE TABLE engineering_milestone_history (
    id TEXT PRIMARY KEY,
    milestone_id TEXT NOT NULL REFERENCES engineering_milestones(id),
    revision INTEGER NOT NULL CHECK (revision > 0),
    execution_id TEXT NOT NULL REFERENCES engineering_executions(id),
    review_id TEXT NOT NULL REFERENCES engineering_reviews(id),
    evidence_sha256 TEXT NOT NULL,
    notes TEXT NOT NULL,
    created_at TEXT NOT NULL,
    UNIQUE (milestone_id,revision)
);

CREATE TABLE engineering_reconciliations (
    id TEXT PRIMARY KEY,
    execution_id TEXT NOT NULL UNIQUE REFERENCES engineering_executions(id),
    run_id TEXT NOT NULL UNIQUE REFERENCES runs(id),
    notes TEXT NOT NULL,
    created_at TEXT NOT NULL
);

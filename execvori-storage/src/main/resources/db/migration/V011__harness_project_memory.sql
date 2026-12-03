CREATE TABLE run_idempotency_v11 (
    operation TEXT NOT NULL CHECK (operation IN ('start','retry','resume','follow-up','context-start')),
    target_id TEXT NOT NULL,
    request_key TEXT NOT NULL,
    fingerprint TEXT NOT NULL,
    run_id TEXT NOT NULL REFERENCES runs(id),
    created_at TEXT NOT NULL,
    PRIMARY KEY (operation, target_id, request_key)
);
INSERT INTO run_idempotency_v11 SELECT operation,target_id,request_key,fingerprint,run_id,created_at FROM run_idempotency;
DROP TABLE run_idempotency;
ALTER TABLE run_idempotency_v11 RENAME TO run_idempotency;

CREATE TABLE project_memory_state (
    project_id TEXT PRIMARY KEY REFERENCES projects(id),
    revision INTEGER NOT NULL CHECK (revision > 0),
    updated_at TEXT NOT NULL
);
CREATE TABLE project_memories (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES projects(id),
    revision INTEGER NOT NULL CHECK (revision > 0),
    title TEXT NOT NULL,
    content TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX project_memories_project ON project_memories(project_id);
CREATE TABLE run_harness_context (
    run_id TEXT PRIMARY KEY REFERENCES runs(id),
    project_id TEXT NOT NULL REFERENCES projects(id),
    memory_revision INTEGER NOT NULL CHECK (memory_revision >= 0),
    user_prompt TEXT NOT NULL,
    context_sha256 TEXT NOT NULL CHECK (length(context_sha256)=64),
    created_at TEXT NOT NULL
);
CREATE TABLE run_harness_memories (
    run_id TEXT NOT NULL REFERENCES run_harness_context(run_id),
    memory_id TEXT NOT NULL,
    ordinal INTEGER NOT NULL CHECK (ordinal >= 0),
    revision INTEGER NOT NULL CHECK (revision > 0),
    title TEXT NOT NULL,
    content TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    PRIMARY KEY (run_id, memory_id),
    UNIQUE (run_id, ordinal)
);

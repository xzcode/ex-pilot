CREATE TABLE workflows (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES projects(id),
    name TEXT NOT NULL,
    max_concurrency INTEGER NOT NULL CHECK (max_concurrency BETWEEN 1 AND 256),
    cancellation_requested_at TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE INDEX workflows_project ON workflows(project_id);

CREATE TABLE workflow_nodes (
    workflow_id TEXT NOT NULL REFERENCES workflows(id),
    node_key TEXT NOT NULL,
    position INTEGER NOT NULL,
    session_id TEXT NOT NULL REFERENCES sessions(id),
    project_id TEXT NOT NULL REFERENCES projects(id),
    run_id TEXT NOT NULL UNIQUE REFERENCES runs(id),
    workspace TEXT NOT NULL,
    branch TEXT NOT NULL,
    base_commit TEXT NOT NULL,
    runtime_id TEXT NOT NULL,
    PRIMARY KEY (workflow_id,node_key),
    UNIQUE (workflow_id,session_id),
    UNIQUE (workflow_id,project_id),
    UNIQUE (workflow_id,position)
);

CREATE INDEX workflow_nodes_session ON workflow_nodes(session_id);
CREATE INDEX workflow_nodes_project ON workflow_nodes(project_id);

CREATE TABLE workflow_dependencies (
    workflow_id TEXT NOT NULL,
    node_key TEXT NOT NULL,
    dependency_key TEXT NOT NULL,
    position INTEGER NOT NULL,
    PRIMARY KEY (workflow_id,node_key,dependency_key),
    FOREIGN KEY (workflow_id,node_key) REFERENCES workflow_nodes(workflow_id,node_key),
    FOREIGN KEY (workflow_id,dependency_key) REFERENCES workflow_nodes(workflow_id,node_key),
    CHECK (node_key <> dependency_key)
);

CREATE TABLE workflow_idempotency (
    project_id TEXT NOT NULL REFERENCES projects(id),
    request_key TEXT NOT NULL,
    fingerprint TEXT NOT NULL,
    workflow_id TEXT NOT NULL REFERENCES workflows(id),
    PRIMARY KEY (project_id,request_key)
);

CREATE TABLE workflow_evidence (
    workflow_id TEXT NOT NULL REFERENCES workflows(id),
    content TEXT NOT NULL,
    sha256 TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (workflow_id,sha256)
);

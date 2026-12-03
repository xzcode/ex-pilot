CREATE TABLE workflow_attempts (
    workflow_id TEXT NOT NULL,
    node_key TEXT NOT NULL,
    ordinal INTEGER NOT NULL CHECK(ordinal >= 1),
    run_id TEXT NOT NULL UNIQUE REFERENCES runs(id),
    session_id TEXT NOT NULL REFERENCES sessions(id),
    project_id TEXT NOT NULL REFERENCES projects(id),
    runtime_id TEXT NOT NULL,
    workspace TEXT NOT NULL,
    branch TEXT NOT NULL,
    base_commit TEXT NOT NULL,
    source_run_id TEXT REFERENCES runs(id),
    reason TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY(workflow_id,node_key,ordinal),
    FOREIGN KEY(workflow_id,node_key) REFERENCES workflow_nodes(workflow_id,node_key)
);
INSERT INTO workflow_attempts(workflow_id,node_key,ordinal,run_id,session_id,project_id,runtime_id,workspace,branch,base_commit,reason,created_at)
SELECT n.workflow_id,n.node_key,1,n.run_id,n.session_id,n.project_id,n.runtime_id,n.workspace,n.branch,n.base_commit,'Initial assignment',r.created_at
FROM workflow_nodes n JOIN runs r ON r.id=n.run_id;
CREATE INDEX workflow_attempt_sessions ON workflow_attempts(session_id);
CREATE INDEX workflow_attempt_projects ON workflow_attempts(project_id);
CREATE TABLE workflow_replacements (
    workflow_id TEXT NOT NULL REFERENCES workflows(id),
    request_key TEXT NOT NULL,
    fingerprint TEXT NOT NULL,
    run_id TEXT NOT NULL REFERENCES runs(id),
    PRIMARY KEY(workflow_id,request_key)
);
CREATE TABLE workflow_plan_sources (
    workflow_id TEXT PRIMARY KEY REFERENCES workflows(id),
    source_run_id TEXT NOT NULL REFERENCES runs(id),
    source_sha256 TEXT NOT NULL,
    plan_sha256 TEXT NOT NULL,
    reviewed_at TEXT NOT NULL
);
CREATE TABLE workflow_integrations (
    id TEXT PRIMARY KEY,
    workflow_id TEXT NOT NULL REFERENCES workflows(id),
    target_project_id TEXT NOT NULL REFERENCES projects(id),
    target_workspace TEXT NOT NULL,
    plan_sha256 TEXT NOT NULL,
    plan_json TEXT NOT NULL,
    state TEXT NOT NULL CHECK(state IN ('PREVIEWED','CONFLICTED','APPLYING','APPLIED','RECOVERY_REQUIRED','RETIRED')),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    problem TEXT
);
CREATE INDEX workflow_integrations_workflow ON workflow_integrations(workflow_id,created_at);
CREATE UNIQUE INDEX workflow_integrations_reserved_target ON workflow_integrations(target_workspace)
    WHERE state IN ('APPLYING','RECOVERY_REQUIRED');

CREATE TABLE managed_worktrees (
    id TEXT PRIMARY KEY,
    parent_project_id TEXT NOT NULL REFERENCES projects(id),
    project_id TEXT NOT NULL UNIQUE REFERENCES projects(id),
    session_id TEXT NOT NULL UNIQUE REFERENCES sessions(id),
    workspace TEXT NOT NULL,
    branch TEXT NOT NULL,
    base_commit TEXT NOT NULL,
    common_directory TEXT NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('CREATING','READY','REMOVING','REMOVED','RECOVERY_REQUIRED')),
    problem TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE UNIQUE INDEX managed_worktree_workspace ON managed_worktrees(workspace) WHERE state<>'REMOVED';
CREATE INDEX managed_worktree_parent ON managed_worktrees(parent_project_id);

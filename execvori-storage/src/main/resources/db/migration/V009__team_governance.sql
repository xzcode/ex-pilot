CREATE TABLE teams (
 id TEXT PRIMARY KEY, name TEXT NOT NULL, revision INTEGER NOT NULL CHECK(revision>0),
 status TEXT NOT NULL CHECK(status IN ('ACTIVE','SUSPENDED')),
 max_active_runs INTEGER NOT NULL CHECK(max_active_runs>=0),
 remote_operator_allowed INTEGER NOT NULL CHECK(remote_operator_allowed IN (0,1)),
 max_session_seconds INTEGER NOT NULL CHECK(max_session_seconds BETWEEN 60 AND 604800),
 created_at TEXT NOT NULL, updated_at TEXT NOT NULL
);
CREATE TABLE team_runtimes (
 team_id TEXT NOT NULL REFERENCES teams(id), runtime_id TEXT NOT NULL, ordinal INTEGER NOT NULL,
 PRIMARY KEY(team_id,runtime_id), UNIQUE(team_id,ordinal)
);
CREATE TABLE team_projects (
 project_id TEXT PRIMARY KEY REFERENCES projects(id), team_id TEXT NOT NULL REFERENCES teams(id), created_at TEXT NOT NULL
);
CREATE INDEX team_projects_team ON team_projects(team_id,project_id);
CREATE TABLE team_workers (
 worker_id TEXT PRIMARY KEY REFERENCES remote_workers(id), team_id TEXT NOT NULL REFERENCES teams(id), created_at TEXT NOT NULL
);
CREATE INDEX team_workers_team ON team_workers(team_id,worker_id);
CREATE TABLE team_members (
 id TEXT PRIMARY KEY, team_id TEXT NOT NULL REFERENCES teams(id), name TEXT NOT NULL,
 role TEXT NOT NULL CHECK(role IN ('VIEWER','OPERATOR')), created_at TEXT NOT NULL, revoked_at TEXT
);
CREATE TABLE team_member_projects (
 member_id TEXT NOT NULL REFERENCES team_members(id), project_id TEXT NOT NULL REFERENCES projects(id), ordinal INTEGER NOT NULL,
 PRIMARY KEY(member_id,project_id), UNIQUE(member_id,ordinal)
);
CREATE TABLE team_invitations (
 invitation_id TEXT PRIMARY KEY REFERENCES access_invitations(id), member_id TEXT NOT NULL REFERENCES team_members(id)
);
CREATE INDEX team_invitations_member ON team_invitations(member_id,invitation_id);
CREATE TABLE team_run_usage (
 run_id TEXT PRIMARY KEY REFERENCES runs(id), team_id TEXT NOT NULL REFERENCES teams(id),
 project_id TEXT NOT NULL REFERENCES projects(id), runtime_id TEXT NOT NULL,
 policy_revision INTEGER NOT NULL CHECK(policy_revision>0), created_at TEXT NOT NULL
);
CREATE INDEX team_run_usage_cohort ON team_run_usage(team_id,created_at,run_id);
CREATE TABLE team_usage_events (
 event_id TEXT PRIMARY KEY REFERENCES events(event_id), run_id TEXT NOT NULL REFERENCES team_run_usage(run_id),
 prompt_tokens INTEGER NOT NULL CHECK(prompt_tokens>=0), completion_tokens INTEGER NOT NULL CHECK(completion_tokens>=0),
 total_tokens INTEGER NOT NULL CHECK(total_tokens>=0), created_at TEXT NOT NULL
);
CREATE INDEX team_usage_events_run ON team_usage_events(run_id,event_id);
CREATE TABLE team_audit (
 sequence INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE, team_id TEXT NOT NULL REFERENCES teams(id),
 action TEXT NOT NULL, resource_id TEXT, revision INTEGER NOT NULL,
 revoked_invitations INTEGER NOT NULL CHECK(revoked_invitations>=0), revoked_devices INTEGER NOT NULL CHECK(revoked_devices>=0),
 created_at TEXT NOT NULL
);
CREATE INDEX team_audit_team ON team_audit(team_id,sequence);

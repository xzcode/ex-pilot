CREATE TABLE remote_workers (
 id TEXT PRIMARY KEY, name TEXT NOT NULL, credential_hash TEXT NOT NULL UNIQUE,
 created_at TEXT NOT NULL, last_seen_at TEXT, revoked_at TEXT, boot_id TEXT,
 workspaces TEXT NOT NULL DEFAULT '[]'
);
CREATE TABLE remote_enrollments (
 id TEXT PRIMARY KEY, name TEXT NOT NULL, token_hash TEXT NOT NULL UNIQUE,
 expires_at TEXT NOT NULL, created_at TEXT NOT NULL, worker_id TEXT REFERENCES remote_workers(id)
);
CREATE TABLE remote_bindings (
 project_id TEXT PRIMARY KEY REFERENCES projects(id), worker_id TEXT NOT NULL REFERENCES remote_workers(id),
 workspace_id TEXT NOT NULL, runtime_id TEXT NOT NULL, workspace_identity TEXT NOT NULL, revision INTEGER NOT NULL,
 created_at TEXT NOT NULL, UNIQUE(worker_id,workspace_id)
);
CREATE TABLE remote_leases (
 id TEXT PRIMARY KEY, run_id TEXT NOT NULL UNIQUE REFERENCES runs(id), project_id TEXT NOT NULL REFERENCES projects(id),
 worker_id TEXT NOT NULL REFERENCES remote_workers(id), boot_id TEXT NOT NULL,
 workspace_id TEXT NOT NULL, runtime_id TEXT NOT NULL, binding_revision INTEGER NOT NULL,
 generation INTEGER NOT NULL UNIQUE, prompt TEXT NOT NULL, state TEXT NOT NULL,
 created_at TEXT NOT NULL, expires_at TEXT NOT NULL, cancellation_requested_at TEXT,
 last_sequence INTEGER NOT NULL DEFAULT 0, processed_sequence INTEGER NOT NULL DEFAULT 0,
 retained_bytes INTEGER NOT NULL DEFAULT 0, problem TEXT
);
CREATE UNIQUE INDEX remote_worker_single_owner ON remote_leases(worker_id)
 WHERE state IN ('OFFERED','ACTIVE','CANCELING','UNCERTAIN') OR (state='FINISHED' AND processed_sequence<last_sequence);
CREATE TABLE remote_frames (
 lease_id TEXT NOT NULL REFERENCES remote_leases(id), sequence INTEGER NOT NULL,
 content TEXT NOT NULL, sha256 TEXT NOT NULL, received_at TEXT NOT NULL,
 PRIMARY KEY(lease_id,sequence)
);
CREATE TABLE remote_decisions (
 lease_id TEXT NOT NULL, frame_sequence INTEGER NOT NULL, request_id TEXT NOT NULL,
 approved INTEGER NOT NULL CHECK(approved IN(0,1)),
 PRIMARY KEY(lease_id,frame_sequence),
 FOREIGN KEY(lease_id,frame_sequence) REFERENCES remote_frames(lease_id,sequence)
);

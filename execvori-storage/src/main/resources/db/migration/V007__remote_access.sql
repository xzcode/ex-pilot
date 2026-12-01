CREATE TABLE access_invitations (
 id TEXT PRIMARY KEY, name TEXT NOT NULL,
 role TEXT NOT NULL CHECK(role IN ('VIEWER','OPERATOR')),
 token_hash TEXT NOT NULL UNIQUE CHECK(length(token_hash)=64),
 created_at TEXT NOT NULL, expires_at TEXT NOT NULL,
 session_seconds INTEGER NOT NULL CHECK(session_seconds BETWEEN 60 AND 604800),
 consumed_at TEXT, revoked_at TEXT, device_id TEXT REFERENCES access_devices(id),
 CHECK(expires_at>created_at), CHECK((consumed_at IS NULL)=(device_id IS NULL))
);
CREATE TABLE access_invitation_projects (
 invitation_id TEXT NOT NULL REFERENCES access_invitations(id),
 project_id TEXT NOT NULL REFERENCES projects(id), ordinal INTEGER NOT NULL CHECK(ordinal>=0),
 PRIMARY KEY(invitation_id,project_id), UNIQUE(invitation_id,ordinal)
);
CREATE TABLE access_devices (
 id TEXT PRIMARY KEY, invitation_id TEXT NOT NULL UNIQUE REFERENCES access_invitations(id),
 name TEXT NOT NULL, role TEXT NOT NULL CHECK(role IN ('VIEWER','OPERATOR')),
 credential_hash TEXT NOT NULL UNIQUE CHECK(length(credential_hash)=64),
 created_at TEXT NOT NULL, expires_at TEXT NOT NULL, revoked_at TEXT, last_seen_at TEXT NOT NULL,
 CHECK(expires_at>created_at)
);
CREATE TABLE access_device_projects (
 device_id TEXT NOT NULL REFERENCES access_devices(id),
 project_id TEXT NOT NULL REFERENCES projects(id), ordinal INTEGER NOT NULL CHECK(ordinal>=0),
 PRIMARY KEY(device_id,project_id), UNIQUE(device_id,ordinal)
);
CREATE TABLE access_audit (
 sequence INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE,
 device_id TEXT REFERENCES access_devices(id), action TEXT NOT NULL,
 resource_id TEXT, outcome TEXT NOT NULL CHECK(outcome IN ('REQUESTED','SUCCEEDED','UNCONFIRMED','DENIED')),
 created_at TEXT NOT NULL, completed_at TEXT,
 CHECK((outcome='REQUESTED')=(completed_at IS NULL)),
 CHECK(action IN ('INVITATION_CREATED','INVITATION_REVOKED','PAIRED','DEVICE_REVOKED','LOGOUT',
                 'APPROVAL_ALLOW','APPROVAL_DENY','RUN_CANCEL','ACCESS_DENIED'))
);
CREATE INDEX access_audit_device ON access_audit(device_id,sequence);

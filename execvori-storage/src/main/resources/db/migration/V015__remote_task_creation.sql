ALTER TABLE access_invitations ADD COLUMN allow_task_creation INTEGER NOT NULL DEFAULT 0
 CHECK(allow_task_creation IN (0,1) AND (allow_task_creation=0 OR role='OPERATOR'));
ALTER TABLE access_devices ADD COLUMN allow_task_creation INTEGER NOT NULL DEFAULT 0
 CHECK(allow_task_creation IN (0,1) AND (allow_task_creation=0 OR role='OPERATOR'));

CREATE TABLE access_audit_v15 (
 sequence INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE,
 device_id TEXT REFERENCES access_devices(id), action TEXT NOT NULL,
 resource_id TEXT, outcome TEXT NOT NULL CHECK(outcome IN ('REQUESTED','SUCCEEDED','UNCONFIRMED','DENIED')),
 created_at TEXT NOT NULL, completed_at TEXT,
 CHECK((outcome='REQUESTED')=(completed_at IS NULL)),
 CHECK(action IN ('INVITATION_CREATED','INVITATION_REVOKED','PAIRED','DEVICE_REVOKED','LOGOUT',
                 'APPROVAL_ALLOW','APPROVAL_DENY','RUN_CANCEL','RUN_START','RUN_FOLLOW_UP','ACCESS_DENIED'))
);
INSERT INTO access_audit_v15(sequence,id,device_id,action,resource_id,outcome,created_at,completed_at)
 SELECT sequence,id,device_id,action,resource_id,outcome,created_at,completed_at FROM access_audit;
INSERT INTO sqlite_sequence(name,seq)
 SELECT 'access_audit_v15',seq FROM sqlite_sequence WHERE name='access_audit'
 AND NOT EXISTS(SELECT 1 FROM sqlite_sequence WHERE name='access_audit_v15');
UPDATE sqlite_sequence SET seq=MAX(seq,COALESCE((SELECT seq FROM sqlite_sequence WHERE name='access_audit'),0))
 WHERE name='access_audit_v15';
DROP TABLE access_audit;
ALTER TABLE access_audit_v15 RENAME TO access_audit;
CREATE INDEX access_audit_device ON access_audit(device_id,sequence);

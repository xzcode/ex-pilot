CREATE UNIQUE INDEX runs_id_session_attachment_scope ON runs(id, session_id);

CREATE TABLE run_image_attachments (
    run_id TEXT NOT NULL,
    session_id TEXT NOT NULL,
    attachment_id TEXT NOT NULL,
    position INTEGER NOT NULL CHECK (position >= 0 AND position < 4),
    sha256 TEXT NOT NULL CHECK (length(sha256) = 64),
    PRIMARY KEY (run_id, position),
    UNIQUE (run_id, attachment_id),
    FOREIGN KEY (run_id, session_id) REFERENCES runs(id, session_id),
    FOREIGN KEY (session_id, attachment_id) REFERENCES session_attachments(session_id, id)
);

CREATE INDEX run_image_attachments_staged ON run_image_attachments(session_id, attachment_id);

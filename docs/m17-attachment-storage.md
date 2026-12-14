# Session attachment staging — M17 candidate

This slice adds durable, explicitly supplied original-byte attachments to the local SQLite
database, schema 13. It is independent of the text-import UI. Existing migration checksums
are unchanged; the existing database upgrade/backup machinery applies before migration.

The local management API (not the remote-human or Worker listener) exposes:

| Method | Route | Result |
| --- | --- | --- |
| POST | /api/v1/sessions/{sessionId}/attachments/{id}?name=...&mediaType=... | Stage nonempty bytes as application/octet-stream, with X-Content-SHA256 (lowercase hex). The client chooses the UUID; repeating the same identity, metadata and content returns the existing receipt. |
| GET | /api/v1/sessions/{sessionId}/attachments?limit=100&offset=0 | Metadata only |
| GET | /api/v1/sessions/{sessionId}/attachments/{id}/content | Verified original bytes, attachment disposition, octet-stream, no inline active content |
| DELETE | /api/v1/sessions/{sessionId}/attachments/{id} | Remove an unbound staged record |

All records are scoped to an existing session. Filename is display metadata, not a filesystem
path; the declared MIME type is not trusted or used for inline rendering. The server checks
the supplied digest and verifies stored bytes when downloaded. No content extraction, media
signature validation or malware scanning is provided in this slice. Content is stored under
the same local database permissions, backups and retention boundaries as other application
data; deletion is a logical database deletion, not guaranteed erasure from backups or SQLite pages.

Default configurable storage budgets: execvori.attachments.max-file-bytes (10 MiB),
max-session-bytes (100 MiB), max-total-bytes (1 GiB), max-session-count (1000).
The raw endpoint retains a 32 MiB hard per-request safety ceiling; the existing 64 KiB JSON
limit is unchanged. These are server resource guards, not provider limits.

**No runtime input transport, task binding or composer upload UI is added yet.** Staged bytes
are not sent to a provider and do not alter an execution prompt, retry, checkpoint, workspace
or remote lease. A subsequent slice must implement atomic run binding, immutable reviewed
content identity, references across retries/checkpoints, and runtime/model capability checks
before offering actual multimodal attachments. No provider acceptance is implied by storage tests.

中文：新增会话级原始附件暂存、分页列表、下载和删除 API，SQLite schema 13，校验 SHA-256。
当前仅本地存储，不写项目目录，不向模型发送；后续任务绑定、多模态传输与上传界面须单独完成。

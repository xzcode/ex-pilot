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

**No runtime input transport or task binding is added yet.** Staged bytes
are not sent to a provider and do not alter an execution prompt, retry, checkpoint, workspace
or remote lease. A subsequent slice must implement atomic run binding, immutable reviewed
content identity, references across retries/checkpoints, and runtime/model capability checks
before offering actual multimodal model inputs. No provider acceptance is implied by storage tests.

中文：新增会话级原始附件暂存、分页列表、下载和删除 API，SQLite schema 13，校验 SHA-256。
当前仅本地存储，不写项目目录，不向模型发送；后续任务绑定及多模态传输须单独完成。


## Session attachments interface (candidate)

The Attachments button beside the composer opens a session-scoped staging manager. Choose
multiple files, drop files into the dialog or paste clipboard images. Selection and image
preview do not upload anything. Explicit Upload selected files uses the original byte digest
and client-generated UUID, sequentially. A failed/unconfirmed upload leaves the remaining
selection available, refreshes the stored list and does not automatically retry. Stored files
have download and logical deletion controls. Preview accepts supported raster signatures up
to 2 MiB and does not render SVG, HTML or documents inline; stored previews check the digest.
The 32 MiB client safety ceiling reflects the server hard ceiling, while configurable server
quotas remain authoritative. Staging does not bind any files to a task or change the composer
draft, and the dialog explicitly describes this limitation. Browser acceptance uses the actual
local server and checks staged bytes, isolation, reload, deletion, and absence of task creation.

中文：新增会话附件管理界面，支持选择多个文件、拖放、剪贴板图片、明确确认上传、位图预览、
原文件下载及删除。当前附件仅本地暂存，尚不发送给模型；输入框文字及发送行为不变。

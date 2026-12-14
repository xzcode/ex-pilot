# Reviewed Codex image input (M17 candidate)

The local POST /api/v1/runs endpoint accepts an optional attachments array of ordered
objects containing exactly id (staged attachment UUID) and sha256 (reviewed lowercase digest).
Image bytes are resolved only inside the existing session. A normal local runtime must
advertise IMAGE_INPUT. Unsupported runtime, fixture scenario, duplicate, wrong digest,
missing/cross-session file or invalid media is rejected rather than omitted.

Schema 14 adds ordered immutable run-image references with composite session foreign keys.
Run insertion, attachment binding and idempotency receipt commit in one transaction. Once bound,
a staged record cannot be deleted while task history references it. Independent retries copy
the exact ordered references. Local GET /api/v1/runs/{id}/attachments exposes metadata only.
Cross-session reviewed text follow-ups do not automatically transfer images.
Remote Worker, checkpoint continuation and workflow image submission are not supported.

The Codex app-server v2 adapter transmits text plus image items with inline base64 data URLs
(https://github.com/openai/codex/blob/main/codex-rs/app-server-protocol/src/protocol/v2/turn.rs).
The configured Codex profile forwards the same structured input through its existing policy
and approval wrapper. No temporary workspace files, network image URLs or extra execution
permissions. PNG/JPEG must decode with matching format, bounded dimensions (4096 per side,
8 million pixels), and match the stored SHA-256. At most four images, 512 KiB combined,
are allowed under the existing 1 MiB RPC frame constraint. No resizing, auto-resend or dropping.
Provider/model availability is not certified by the capability or deterministic fixture.

This is the service and protocol slice: the staging manager still describes files as staged;
explicit composer selection, submission recovery and run-history rendering are subsequent UI
work. Actual image submission is available through the local API only until UI integration.
Native/Claude/OpenCode/remote adapters do not advertise IMAGE_INPUT.

中文：新增任务图片引用、原子绑定、重试保留及 Codex app-server 结构化图片传输。仅支持本地
Codex 普通任务；当前 API 支持 PNG/JPEG，最多四张、合计 512 KiB（现有 1 MiB RPC 帧约束）。
其他运行时明确拒绝，不会静默丢弃图片。界面发送与真实账户验收仍待完成。

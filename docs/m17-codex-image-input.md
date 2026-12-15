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
Remote Worker and workflow image submission are not supported. Native checkpoints now retain the exact reviewed image binding; Codex continues to support retries rather than native checkpoint continuation.

The Codex app-server v2 adapter transmits text plus image items with inline base64 data URLs
(https://github.com/openai/codex/blob/main/codex-rs/app-server-protocol/src/protocol/v2/turn.rs).
The configured Codex profile forwards the same structured input through its existing policy
and approval wrapper. No temporary workspace files, network image URLs or extra execution
permissions. PNG/JPEG must decode with matching format, bounded dimensions (4096 per side,
8 million pixels), and match the stored SHA-256. At most four images, 1 MiB combined,
are allowed under the 2 MiB RPC frame constraint. Native model configurations retain their own exact
context/request budget, which can be smaller. No automatic resizing, resend or dropping.
The attachment manager can explicitly prepare a separate JPEG copy in the browser (up to 128 KiB,
1600 pixels on the longer side, white background for transparency); it is previewed before upload
and selected independently of the immutable original. This opt-in conversion can lose detail, metadata,
and animation, and does not mutate or replace stored originals.
Provider/model availability is not certified by the capability or deterministic fixture.

The composer exposes eligible staged images through the attachment manager's explicit
"Use in next task" action. It preserves reviewed references in the current session draft,
shows bounded, checksum-verified thumbnails, and includes only the selected ID/digest
pairs in the existing idempotent run submission. Pending submission recovery retains
those pairs, not image bytes. Confirmed sends remove the corresponding draft selections.
Historical user messages load the immutable run attachment metadata and original-byte
downloads separately. Switching sessions retains draft selections in their original tabs;
ordinary follow-ups do not transfer images. Unsupported runtimes cannot send selected images.
The self-developed Native Harness also advertises IMAGE_INPUT. Its OpenAI-compatible
Chat Completions request encodes the original task as a text content part followed by
image_url parts, retaining the same original images on each subsequent model/tool turn.
The existing context/request budgets measure the full encoded body before admission and
before each model intent, including base64 overhead. Image-bearing native checkpoints
keep the existing v3 shape: the ordered attachment IDs, SHA-256 digests, and media types
are bound into the checkpoint identity, while the bytes remain in the immutable run
attachments. Continuation must resolve the same images and use the existing journal.
A mismatched, missing, or reordered image set cannot resume an image-bearing checkpoint.
The audited Claude Code 2.1.332 and OpenCode 2.4.3 local adapters also accept
the same reviewed image inputs. Claude uses streaming user message content blocks
with a base64 image source; OpenCode uses ACP v1 image blocks with data and mimeType.
OpenCode must explicitly advertise agentCapabilities.promptCapabilities.image=true
during initialization before session creation. Existing fail-closed Claude hooks,
OpenCode guard acknowledgement, account boundary, approved file tools, process
cleanup and frame bounds remain in force. Neither adapter writes an image into
the project or silently falls back to a text-only prompt. Other provider versions
and actual model image support remain subject to the existing preflight and
provider response. Remote Worker still does not advertise IMAGE_INPUT.

Protocol references:
- https://platform.claude.com/docs/en/api/messages
- https://code.claude.com/docs/en/agent-sdk/streaming-vs-single-mode
- https://agentclientprotocol.com/protocol/v1/initialization
- https://github.com/agentclientprotocol/agent-client-protocol/blob/main/schema/v1/schema.json
Provider support for the selected model is not assumed merely from adapter capability.

中文：新增任务图片引用、原子绑定、重试保留及 Codex app-server 结构化图片传输。支持本地
Codex、Native Harness、Claude Code 与 OpenCode 普通任务；当前 API 支持 PNG/JPEG，最多四张、合计 1 MiB（2 MiB RPC 帧约束）。
Native Harness 在每轮请求保留原始图片，恢复时校验相同的附件绑定，完整请求仍受配置的上下文预算约束。Claude Code 保留强制工具钩子，OpenCode 仅在 ACP 明确声明图片能力且工作区 guard 生效时提交图片；未支持的运行时明确拒绝，不会静默丢弃图片。已接入输入框选图、缩略图、会话草稿及历史任务附件；真实账户验收仍待完成。

中文补充：可在浏览器中明确制作不超过 128 KiB、长边 1600 像素的 JPEG 副本，预览后另行保存与发送；原件不变。Native 模型仍受配置的请求与上下文预算约束。

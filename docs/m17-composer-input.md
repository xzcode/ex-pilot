# Reviewed composer text import (M17 candidate)

Open **Import text file** beside the conversation Agent/model controls. Select a supported
UTF-8 text or source file, inspect the exact labeled text, and explicitly choose
**Insert into draft**. Cancel discards the temporary preview without changing the draft.
Nothing is sent until the ordinary task Send action. Each import appends text to the current
session draft; it can be edited or removed in the composer, and uses the existing tab draft
and pending task submission behavior.

This first input slice does not upload the original file, create workspace paths, introduce
binary attachment storage, or change the runtime, remote Worker, retry or checkpoint contracts.
Imported text is part of the normal prompt and is retained/transmitted on the same terms as
that prompt. The UI warns about secrets. Unsupported file names, invalid UTF-8 and binary
control bytes are refused; the combined task still uses the existing 16,384 UTF-16 code-unit
and 64 KiB JSON request limits, including labeling overhead. No silent truncation is performed.

Actual image and PDF/Office document attachments require separate input records, reviewed
content identity and lifecycle, per-runtime/model capability gating and end-to-end provider
transport evidence. Do not advertise multimodal attachment support on the basis of this slice.

Browser acceptance includes invalid encoding, oversize, preview, cancel, explicit insertion,
session isolation and submission to the deterministic stub. This is not real-provider acceptance.

中文：本阶段仅支持本地 UTF-8 文本文件预览并插入任务草稿。选择文件不会发送内容，也不会
上传原文件；确认插入后仍需正常发送任务。图片、PDF、Office 原始附件及真正的多模态运行时
传输尚未实现。现有输入、会话和执行授权边界保持不变。

The subsequent document extraction slice extends this reviewed import interface for PDF, DOCX and XLSX. See [Document input](m17-document-input.md).

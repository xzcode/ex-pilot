# Reviewed document input — M17 candidate

Use **Import text or document** in the conversation composer, select a UTF-8 text
file or a PDF/DOCX/XLSX document. Text import remains browser-only. For documents,
choose **Extract text locally** explicitly. Edit the returned excerpt and select
**Insert into draft**. The ordinary Send action is still required to transmit the
reviewed text to the configured Agent. The source SHA-256 is shown and included
in the reviewed excerpt label. A staged document in the session attachment manager
can be selected for the same review without uploading a second copy.

The raw local POST /api/v1/documents/extract?name=... endpoint accepts bytes with
X-Content-SHA256; POST /api/v1/sessions/{sessionId}/attachments/{id}/extract
uses the same verified session-scoped staged bytes. Both return the name, format,
digest, text and a truncation flag. Neither endpoint creates a task or sends
anything to a model. Direct import does not intentionally persist the original
document. Existing staged originals and their backups are unchanged.

The bundled parsers are Apache PDFBox 3.0.8 and Apache POI 6.0.1. Extraction
runs in a separate JVM with a 256 MiB heap, 30-second deadline, one concurrent
worker, a 10 MiB original-byte limit, bounded output (131,072 UTF-16 code units)
and bounded expanded OOXML archive sizes (64 MiB aggregate, 16 MiB per entry,
4096 entries). The PDF text-layer path reads up to 200 pages; XLSX reads up
to 64 visible sheets, 10,000 visible rows and 100,000 visible cells. Hidden
sheets/rows/columns are omitted with an explicit partial-extraction flag.
Spreadsheet formulas are shown with stored/cache information, never evaluated.
Word extraction covers body paragraphs and tables. No macros, embedded files,
external resource fetches, layout rendering or OCR are part of this feature.
Encrypted, malformed, empty, unsupported and over-budget inputs fail closed.
This child-process memory/time isolation is not an OS security sandbox.

The editable excerpt must fit the existing task input limits (16,384 UTF-16
units and 64 KiB JSON, including the prompt and selected image references).
A longer extracted excerpt can be shortened manually or by selecting the relevant passage and
choosing Keep selected text only. Restore extracted text returns the local preview to its original
extracted content. The dialog displays the combined draft character and JSON-byte counts. There is no silent
truncation when inserting it. The reviewed text is ordinary task input, not a
raw document attachment, and is retained/sent as ordinary prompt text. It does
not preserve the original document layout or imply full-document understanding.
Legacy DOC/XLS, PPT/PPTX, password-protected Office files and scanned PDF OCR
are not supported in this slice. Database schema remains 14.

中文：PDF（文本层）、DOCX（正文和表格）、XLSX（可见单元格、公式和缓存值）在本地
独立解析进程提取；选取、审阅并编辑摘录后插入任务草稿，再明确发送。不执行公式或
宏，不发送原始文档；扫描件 OCR、旧 Office 格式、PPT 和完整版式解析尚未实现。

# Workspace UI — M17 first slice

This guide describes the first M17 interface implementation. Final-source integrated browser and
native acceptance is still pending; see [M17 verification](verification/m17.md). The existing
execution and configuration services remain the source of task state and authority.
Current development builds identify as **0.17.0-SNAPSHOT / 0.17.0**, milestone **M17**, with
schema 12 and native protocol 0.7.0/checkpoint v3 unchanged.

## Projects, sessions and conversation

Create or select a project from the left sidebar. Its workspace is the local directory used for
execution. The search field filters the currently loaded project page; use the page controls for
other projects. Select or create a session with an available Agent/model, then describe the task
in the conversation input. The suggestions fill a draft for review; they do not send a task.

Send with the button or **Cmd+Enter / Ctrl+Enter**. Enter alone remains available for a new line,
and composition input is not submitted by that shortcut. Non-stub execution still requires the
project's existing workspace authorization and an available workspace. Model selection for a new
session does not change the immutable configuration of an earlier session.

Opened sessions appear as tabs above the workspace. Switching between them retains draft input,
selected task, viewed output and reading position in the current page. A restored task resumes
its event stream from the saved sequence. Closing a tab removes its local draft/view snapshot and
does not stop its tasks; use the task cancellation control when cancellation is intended.
Reloading the document clears these tab snapshots. Server-side tasks/history and the existing
durable pending-submission recovery keep their separate behavior.

The task list in the sidebar reopens earlier execution. The conversation shows the user input,
streamed response and tool activity. Expand a tool to inspect the reported details/output; copy
messages or code with their controls, and enable code wrapping when needed. The status distinguishes
queued, running, awaiting review, paused, completed, failed, canceled and recovering work.
When reading earlier content, **Jump to latest** returns to the current output.

## Execution details and approvals

Show the execution inspector to inspect the selected task:

| View | Content |
| --- | --- |
| Overview | Task identity, observed usage, Harness context/plan evidence and checkpoint/recovery controls |
| Activity log | Ordered execution events, earlier history and return to live updates |
| Output files | Recorded task artifacts and their text/content metadata |

Approval requests appear with the conversation and remain tied to the selected task and its
exact operation; approving or denying still uses the existing audited service.
Paused work may require separate stopped-process and workspace review before recovery. Switching
tabs does not retain a checked review box as authorization for a later action.

An activity log is a read view of task events, not an interactive shell. Output files are the
artifacts reported by a task, not a general workspace file explorer. The separate Files & changes
view provides read-only browsing and Git review (see below). Manual text editing is covered below; attachment upload and an interactive PTY terminal remain subsequent work.

## Project tools and settings

| Entry | Use |
| --- | --- |
| Workspace | Review execution access, retained workspace ownership and managed Git worktrees |
| Files & changes | Navigate authorized directories, preview text and compare committed/index/working revisions |
| Repository instructions, Skills and MCP | Inspect the already configured context sources after authorizing the workspace |
| Workflows | Configure and inspect existing local dependency graphs |
| Delivery | Run the existing approved engineering build/test/review and configured integration actions |
| Memory and plans | Select project notes and review the context frozen into a task |
| Agent collaboration | Review model-generated decomposition, selected-Agent allocation, takeover history and local Git integration |

The settings button groups appearance, provider/model/template configuration, Workers, remote
access and teams. The provider settings retain private application encryption and write-only API
keys. Opening settings, choosing a theme or changing panes grants no execution permissions.
See the [Agent workbench](agent-workbench.md), [Harness](harness-enhancement.md) and
[collaboration](agent-collaboration.md) guides for those service contracts.

## Layout and appearance

The sidebar and execution inspector can be shown or hidden. Drag their separators to change the
width. A focused separator supports arrow keys, Shift+arrow for a larger change, Home/End for
its minimum/maximum, and Enter or a double-click to reset. **Reset layout** restores both default
widths. Pane width is a session preference; it contains no project text or credentials.

Appearance keeps **black, gray, white and soft white**, plus the system preference, and English,
Chinese or the system language. Compact screens use the responsive layout and a sidebar overlay.
The macOS window retains native window controls and a draggable system title bar while hiding
the title text. Its exact interaction and the revised Dock icon still need installation review.

## 中文操作要点

从左侧创建／选择项目，再选择 Agent 或模型创建会话。项目搜索只筛选当前页；其他项目使用
分页控件。输入框通过按钮或 **Cmd+Enter／Ctrl+Enter** 发送，示例建议只填入草稿，不会自动执行。

会话标签在当前页面内保留草稿、选中任务与阅读位置。关闭标签不会取消执行，但会丢弃该标签
的本地草稿／视图；刷新页面同样不保留这些快照。服务器上的任务、历史和原请求恢复独立保存。

右侧“执行”详情分为概览、执行日志、输出文件。审批仍针对具体任务操作，暂停恢复仍须核对
停止进程与工作区；切换标签后需要重新勾选审阅确认。“执行日志”不是终端，“输出文件”不是
完整工作区文件树；附件、完整文件／Diff 编辑器与可交互终端尚未实现。

工作区、工作流、工程交付、记忆、上下文和 Agent 协作分别通过项目工具入口打开。设置集中提供
外观、供应商／模型、Worker、远程访问和团队管理。两侧分隔线可拖动或用键盘调宽，主题与语言
保留系统选项及四种既有主题。macOS 新图标和隐藏标题文字后的实际窗口操作仍待安装验收。


## Usability follow-up (M17 second slice, pending integrated acceptance)

The navigation sidebar contains projects, sessions and task history only. Open the contextual
**Project tools** menu in the top bar (Ctrl/Cmd+Shift+P) for workflows, collaboration, workspace
access, context and delivery. Runtime diagnostics are in Agent workbench settings. Creation forms
are modal, with a folder-name suggestion and a selected runtime default. The desktop folder and
executable pickers return a user-selected local path through two exact-origin native commands;
they do not grant filesystem or execution access. Browser access retains manual path entry.

**Add Agent** provides detected CLI presets and an atomic provider/model setup for OpenAI,
DeepSeek and custom compatible endpoints. A configured CLI with no model can add a default model
using its retained provider configuration. Missing CLI executables can be selected via the desktop
file picker. Detection checks PATH and conventional installation folders, but does not launch a
provider or establish authentication. Suggested model identifiers are not an account-specific
model inventory. Advanced options remain available for manually configured endpoints and
parameters. Existing immutable execution profiles are unchanged.

Automated acceptance and actual native chooser interaction on user machines must be recorded
separately. No actual provider login is implied by saving a configuration.

中文：左侧只保留项目、会话与任务历史，其他项目工具集中到顶部菜单。新建项目／会话使用
独立弹窗，桌面可选择文件夹和 Agent 程序。快速添加 Agent 支持已安装的 CLI、API 预设及
自定义兼容接口；已配置但缺少模型的 CLI 可直接补齐默认模型。探测不代表登录成功，模型
预设也不代表当前账号一定可用。现有执行授权和会话配置保持原有安全边界。


## Direct Agent and model selection (M17 follow-up)

The conversation input and an empty project now offer separate Agent-kind and model selectors.
Select an available model to open its immutable session directly, carrying forward any unsent
draft without executing it. A completed, eligible real task can switch models via the existing
reviewed-context handoff: the target is preselected, but the user must inspect the context and
explicitly send the follow-up. A private provider thread is not silently reopened or transferred.
An active or paused task cannot be rebound. Other historical sessions remain intact; switching
without an eligible source context creates a separate session, not an implicit conversation import.

Use Add Agent from the selector to enter guided setup. For an installed CLI, use the detected
path or explicitly enter the absolute executable path (for example /opt/homebrew/bin/codex);
an existing official Codex CLI login is reused rather than collected as an API key. After
explicit addition, the workbench runs a local readiness probe and reports its version and result.
The independent disabled host runtime is not the configured Agent. No provider account or
app-server protocol success is implied by a saved configuration or local login probe.

Stub is a simulation fixture, not an AI model. The normal model list omits it. Developers can
explicitly show the simulation runtime in session creation or runtime diagnostics; previously
created simulation sessions remain usable. When a real task cannot start because its workspace
is not authorized, a guard remains active, or a submission is pending, the composer explains
the reason. The authorization shortcut still requires the existing explicit folder review.

中文：输入框底部直接选择 Agent 和模型，未发送草稿随新会话保留。已完成的真实任务通过原有
上下文审阅机制选择新模型，明确确认后才发送；不自动传输历史，不修改原任务配置。添加 Agent
支持已检测程序或手动绝对路径，并在用户明确添加后检查本机就绪状态。Stub 默认隐藏，开发者
可在新建会话或运行时诊断中显式显示。工作区授权仍须明确确认。真实账号、实际 CLI 协议、
用户机器验收及本次改造的集成 CI 结果须分别记录。


## Workspace files and Git review (M17 candidate)

Open **Project tools → Files & changes**. In Files, navigate the workspace by directory, use
breadcrumbs or the parent entry, filter the currently loaded list and select a text file.
Copy its relative path or contents, toggle line wrapping and refresh after an Agent modifies it.
The Git changes tab shows Git porcelain status for visible paths, including staged, unstaged,
untracked and deleted paths. Rename detection is disabled (a rename appears as a deletion and
addition). Select a change or compare a browsed file to inspect HEAD → working tree,
HEAD → index, or index → working tree. Inline comparison preserves line endings and marks
additions/removals; large comparisons fall back to exact side-by-side text snapshots.
File mode and absence are distinct from an empty file. This is text review, not an applyable patch.

The review and diff controls never start a model/task or stage, commit, restore or execute a shell operation. Explicit file edits and management operations are described below.
The local management API rechecks the existing explicit workspace grant and root identity
before returning a read. The separate remote-human listener does not expose these routes.
Text reads reuse the secure native file boundary: POSIX link counts, secure directory access,
workspace-relative paths and no protected metadata/credential names, symlinks or hard links.
It is not a secret scanner for otherwise ordinary files. Platforms or file systems without
these guarantees (including the existing Windows native-file limitation) fail closed.
Text previews and Git blobs are limited to 256 KiB of valid UTF-8 per revision; directory
scans show at most 2048 entries, and Git inventory returns at most 500 visible paths from a
bounded 4096-change inspection. Limits are explicit, not silent full-repository claims.
Git review currently requires a direct local checkout root with its own ordinary .git
directory; linked worktrees, alternate object stores, configured executable filters, partial
clones and unsupported or unmerged/binary file revisions are refused. Git status follows normal
Git index/ignore semantics. File snapshots are bounded observations, not a transaction across
all files; refresh after external changes. Repository and selected index identity are checked
around revision reads; file contents are checked before and after. No provider login or
native file write policy is changed. CI acceptance for this candidate is tracked separately.

中文：通过「项目工具 → 文件与变更」浏览已授权目录、筛选当前列表、预览并复制文本，
以及查看 Git 已暂存、未暂存、未跟踪和删除文件。支持 HEAD、暂存区、工作区三种比较基准，
行内增删标记、并排原文、换行切换及刷新。每版本 256 KiB UTF-8 文本上限；
不支持安全目录访问的文件系统（包括当前 Windows 限制）、链接工作树的 Git 对比、
二进制、未合并索引及不安全 Git 配置均不会伪装为可读结果。当前仅本地只读审阅，
不自动发送内容给模型，不进行写入、暂存、提交或回滚。文件编辑、附件及终端后续实现。


## Manual text editing (M17 follow-up candidate, pending acceptance)

In Files & changes, open an ordinary existing UTF-8 text file and choose Edit text file.
The modal shows the original revision, editable text, byte count and unsaved state. A save
must explicitly supply the current revision, including the observed file/parent identity,
mode, content and modification metadata. The server checks current workspace authorization
and excludes unfinished Agent tasks, retained guards, active workflows and overlapping
workspace ownership under the existing dispatch gate. It then checks the exact snapshot
again before same-directory replacement. No Git index operation or model request occurs.
A stale/missing file is a conflict, not permission to create or force-overwrite it.

The dedicated raw UTF-8 request permits up to 256 KiB without expanding the existing 64 KiB
JSON request limit. Empty text is valid and preserves the file. The editor preserves uniform
CRLF or LF and final-newline state; mixed/unsupported newline formats remain view-only.
Protected instruction/metadata paths, links, binary files, special permission bits and files
with detectable extended attributes or explicit ACLs are not replacement candidates. The
save verifies ordinary owner/group/mode compatibility, but atomic replacement is not a
general metadata-preserving editor (platform-specific metadata and concurrent external
processes are not fully controlled by the application). No guarantee of cross-process
atomic compare-and-swap is made.

Failed or unconfirmed saves retain the draft, disable another save until the file is reloaded,
and offer Copy draft. No automatic retry or force overwrite is available. Cancel/reload
requires explicit discard confirmation for dirty text. Authorization revocation removes the
file view and its in-memory editor state; no file contents are persisted in browser storage.
The existing secure-directory platform limitation remains, including Windows. File creation,
deletion, renaming, stage/unstage/revert, attachment upload and an interactive PTY terminal
are not implemented by this slice.

中文：新增普通文本文件的手动编辑与保存，保存前校验读取时的文件版本，并通过现有执行
门锁拒绝正在执行或尚未协调的工作区。支持 256 KiB UTF-8 文本和统一 LF／CRLF 换行；
旧版本、已删除文件、受保护路径等拒绝写入。失败保留草稿，需复制或重新读取后继续。
不改变 Git 暂存区，不自动重试；仍有平台安全文件访问及外部进程竞态边界。


## File management (M17 candidate, pending acceptance)

The Files view now provides **New file**, **Save as new file**, **Delete file** and **Delete empty folder**.
Creation is a descriptor-relative CREATE_NEW operation in the currently inspected directory: it
cannot overwrite an existing path, even a link or directory. A copy uses the reviewed source's
current matching text revision, preserves the original, and creates a new owner-only text file
in the same directory. It is a text copy, not a metadata-preserving rename.

Deletion requires explicit entry of the exact workspace-relative path, a current revision, the
existing workspace grant and idle-workspace exclusion. It permanently removes a reviewed ordinary
text file (the same protected path restrictions as the editor) or a genuinely empty directory.
Directory removal is non-recursive, checks even hidden entries and never removes the workspace root.
No trash, recursive removal, binary file deletion, arbitrary path moves or automatic retry is offered. The native directory operations below add folder creation and limited in-place rename.
A failed or interrupted copy can leave a destination that requires inspection; the source is never
deleted by a copy. A changed external process may still race the last check and operation; this
is not cross-process transactional filesystem management. No Git index or model calls are involved.

中文：支持新建空文件、将已审阅的文本另存为新文件、永久删除已审阅的普通文本文件和删除空
文件夹。新建不覆盖同名目标，另存保留原文件；删除必须输入准确的相对路径并校验版本，
不会递归删除，隐藏文件也会阻止空目录删除。回收站、递归删除、二进制删除暂未支持。下面新增原生目录创建与受限重命名，实际平台兼容性与 CI 验收单独记录。

## Native directory creation and exclusive rename (candidate)

On supported Linux x86-64 (glibc) and macOS LP64 (Intel/Apple Silicon) installations,
Files also provides New folder, Rename file, and Rename empty folder. The existing JNA
dependency calls descriptor-relative mkdirat, and Linux renameat2(RENAME_NOREPLACE) or
Darwin renameatx_np(RENAME_EXCL). The native directory is opened without following links
in any component, with device/inode and file type verified against the existing secure
directory stream's observed identity. The supported ABI is checked explicitly; there is
no fallback to pathname mkdir or an overwrite-capable rename. Symbol presence only
advertises a candidate capability; the operation may still be refused by the filesystem.
Existing destination names are not overwritten. File and empty-directory source revision
and path checks are repeated before rename and checked afterwards. Cross-process races
are not eliminated; an uncertain result must be refreshed, never blindly retried.

This slice does not move entries between folders, rename nonempty directories, or
implement case-only renames as a special case. The Windows safe-directory implementation
remains pending. Use the operating system's file manager for unsupported operations.
This introduces no new third-party package version (JNA is already pinned in the parent
build). Native tests exercise the declared supported ABI on CI rather than treating
unavailable symbols on those targets as a passing skip.

References: Linux rename(2), https://www.man7.org/linux/man-pages/man2/renameat.2.html ;
glibc x86 stat layout, https://codebrowser.dev/glibc/glibc/sysdeps/unix/sysv/linux/x86/bits/struct_stat.h.html ;
Darwin XNU sys/fcntl.h and sys/stat.h, https://github.com/apple/darwin-xnu/tree/main/bsd/sys .

中文：增加新建文件夹、普通文本文件重命名、空文件夹重命名。Linux x64 与两种 macOS
架构使用原生目录句柄和不覆盖式重命名；不支持的平台或文件系统明确拒绝。原生实现尚需
通过 CI 验收；非空目录重命名、跨目录移动、Windows 安全文件操作仍待实现。


## Reviewed Git index operations (candidate)

The per-file diff now offers Stage file and Unstage file, with a confirmation dialog bound to
the displayed HEAD/index/working-text review revision. Stage writes the exact reviewed ordinary
text blob (or records a reviewed deletion); unstage restores the selected HEAD entry, or removes
the new index entry if the path was absent in HEAD. Neither changes working-tree contents.
The server uses Git's index lock and the existing idle workspace/authorization gate and verifies
the selected entry and other index entries before and after the operation. External processes
may still race a check; an unconfirmed result requires fresh inspection, never automatic retry.

No recursive add, force-add ignored files, commit, reset, working-tree checkout or shell invocation
is offered. Filter-aware hashing is not used. Executable filters, custom/active hooks, partial
clones, special index flags, sparse/split-index configuration, unsupported revisions and ambiguous
CRLF or encoding conversions fail closed. Existing repository/secure file-access limits still
apply. Operations update only the selected Git index entry; they are not an atomic transaction
over HEAD, the object store, the working tree and external Git clients. File-content revert,
hunk staging, linked worktree index operations and Windows secure file access remain separate work.

中文：在单文件 Git Diff 界面支持暂存与取消暂存，执行前确认已审阅的 HEAD、暂存区和工作区
版本；暂存已审阅文本或删除状态，取消暂存仅恢复对应索引条目，不覆盖工作区。仅支持普通
文本文件，不递归暂存，不强制加入忽略文件，不自动提交或回滚。存在过滤器、Hook、特殊索引
或不明确的文本转换策略时拒绝操作。尚待集成 CI 验收。

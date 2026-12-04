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
artifacts reported by a task, not a general workspace file explorer. Attachment upload, a full
file tree/diff editor and PTY terminal are subsequent work and are not exposed as working controls.

## Project tools and settings

| Entry | Use |
| --- | --- |
| Workspace | Review execution access, retained workspace ownership and managed Git worktrees |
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

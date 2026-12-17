# M17 interactive terminal: local integration candidate

The native PTY foundation now has an opt-in local operator service and an xterm.js console in the integration candidate below. It is not yet a released end-user terminal.
The server transport launches an explicitly selected absolute executable in a canonical
workspace, with an explicit environment, and supports byte-oriented input/output,
window resizing, root exit-code observation and bounded root/stream cleanup. Output is
memory-only: 1 MiB rolling history, cursor pages up to 64 KiB, and explicit eviction
indication; input calls accept at most 16 KiB. It does not persist terminal text in task
history or expose output to a model. A real PTY preserves control sequences and arbitrary
bytes across reads; the renderer must use a streaming terminal decoder.

## Durable workspace ownership (schema 15)

The ownership slice adds a dedicated terminal reservation, separate from Agent runs.
The local control service records RESERVED under its dispatch gate only after verifying
the current workspace authorization and idle workspace. Agent admission/claim, file
editing, overlapping paths (including available canonical aliases), managed worktree
operations, team adoption and Worker binding reject a held reservation. Existing
queued work also prevents reservation. Team-governed workspaces and directly bound
Worker projects cannot acquire a manual terminal.

The ACTIVE receipt records the exact process PID and start timestamp after launch.
On store reopen or authorization revocation, RESERVED/ACTIVE becomes RECOVERY_REQUIRED;
there is no automatic launch or release. Closure must match the exact lease and state.
An unattempted RESERVED intent may be retired, an ACTIVE lease requires observed
cleanup, and a RECOVERY_REQUIRED lease requires explicit operator reconciliation.
Released receipts are retained, without command, environment or terminal bytes.
The schema upgrade follows the existing checksummed migration and protected backup path.

The owner/service layer establishes process identity, revalidates current grant and directory identity on each operation, stops on revocation and observes known descendants. Store disposition values record the caller's verified conclusion; persistence alone does not infer OS cleanup.

The Linux x64 Java 21 focused storage reactor passed all 32 tests (no failures,
errors or skips), including seven new TerminalOwnershipTest cases and the existing
migration, backup/recovery, team governance and workspace execution lifecycle cases.
These are storage/control tests, not end-user terminal acceptance.

## Required integration boundary

Before exposing an API or UI, acquire a durable workspace reservation under the same
admission/dispatch gate used by Agent runs and manual edits, verify the current grant,
restrict to the local operator, and exclude overlapping workspaces and retained guards.
Do not start a shell from queued state after a controller restart. Recheck authority for
input/resize; revocation must request stop. Track the exact process identity and known
children, and retain the reservation when cleanup or ownership is uncertain. Root exit
alone is not proof that descendants have stopped. No generic Agent run, retry, remote
Worker, model tool or remote human route may acquire terminal authority. Interactive
shells have the local operator's OS permissions, not an OS sandbox; make this visible.
Use bounded I/O workers, a real terminal renderer, and explicit start/stop/reconcile
controls before declaring the feature usable. Do not substitute event logs or a simulated
command interpreter for the PTY.

## Dependency and verification

JetBrains pty4j 0.14.0 provides native POSIX PTYs and Windows ConPTY/WinPTY support;
see https://github.com/JetBrains/pty4j and the exact published artifact at
https://central.sonatype.com/artifact/org.jetbrains.pty4j/pty4j/0.14.0 . Its upstream
license is Eclipse Public License 1.0 (EPL-1.0), separate from project-owned Apache-2.0
source. Kotlin stdlib 2.4.20 is explicitly selected only in the server to avoid Boot's
older Kotlin BOM version; JNA platform uses the existing JNA 5.19.1 version. No domain,
control or SPI dependency is changed. The upstream native archive includes Windows and
Unix binaries but no embedded license/notice file was observed in the pty4j JAR.
Before redistribution, review the exact native dependencies and their source/notice
obligations, retain the upstream license and applicable source-availability notices,
and verify the packaged native extraction on each supported platform. This draft must
not be treated as a completed distribution review or a published preview.

On the Tokyo Linux x64 development host with Java 21, the focused Maven reactor command
`./mvnw -B -ntp -pl execvori-server -am -Dtest=WorkspacePtyTest -Dsurefire.failIfNoSpecifiedTests=false test`
completed successfully. Four tests passed and the Windows-only case was skipped. Tests
cover cursor eviction/byte integrity, input/size validation, real shell TTY I/O and
resize with observed exit status, and stopping a waiting PTY root. macOS and Windows
native behavior, packaged PTY/ownership integration, UI interaction and real
user-machine acceptance remain unverified. These earlier results establish the transport foundation; the following integration slice is still a candidate.

## Local interactive console (integration candidate)

Enable the local operator feature explicitly with the server setting
execvori.terminal.enabled=true. The default remains disabled while native
distribution and platform acceptance are outstanding. In an authorized idle
project open Project tools > Terminal, review the unrestricted-shell warning,
and explicitly confirm startup. The candidate starts a fixed /bin/sh -i on
Linux/macOS, or fixed System32/cmd.exe /D /Q on Windows, with a small environment allowlist instead of inheriting API keys or JVM injection variables. Windows uses a local fixed-drive directory identity based on a native metadata handle, volume serial, 128-bit file ID and creation time. Reparse/unverifiable paths fail closed. The Windows live-service candidate requires the new Windows-specific CI and packaged acceptance; it is not yet certified on Windows.

Local API routes under /api/v1/projects/{projectId}/terminals use the existing
loopback/same-origin browser guard. A client-generated UUID is the durable start
intent. Duplicate start requests return the same receipt without relaunching.
Input and resize are bounded FIFO acceptance, not command-execution receipts.
Output uses base64 cursor pages, xterm.js streaming bytes and explicit eviction
warnings; there is no persistent terminal transcript or model/tool access.
Closing the console view detaches the renderer only: the existing shell is
found from retained project state when the view reopens. No automatic command
resend, restart or creation of another shell is performed.

Authorization and directory identity are rechecked before accepting input,
before processing the bounded input/resize queue, and during live monitoring.
Revocation triggers stop and invalidates further reads/input; a previously
authorized stopped shell can show its retained final output until reconciliation.
A durable lease is established before any launch and activated only with the
verified root PID/start instant. A monitored stop attempts to stop only known
owned descendants and the exact root and close the transport; no global PID kill.
Shells can detach children between observations, so every potentially launched
shell retains RECOVERY_REQUIRED even after locally observed cleanup. Explicit
operator confirmation of all shell/background processes and workspace effects
is necessary to release the workspace. Unknown identity or unresolved local
cleanup remains visible; no restart automatically releases the reservation.

The renderer uses pinned MIT dependencies @xterm/xterm 6.0.0 and
@xterm/addon-fit 0.11.0. The existing Vite license output records both.
The local browser filter provides a separate random stylesheet nonce to the
trusted renderer, which assigns it only to xterm-generated style elements via
documentOverride and a synchronous, immediately restored createElement fallback for\nthe pinned xterm viewport. Script CSP remains self-only, and unsafe-inline is not added.
Reload after a server restart to obtain the current document policy. Terminal
links are not activated by the renderer; no remote human or Worker route,
automatic terminal command execution by Agents, or OS sandbox is introduced.

Local Linux Java 21 API/transport/ownership and process-ancestry tests:
26 passed, one Windows transport case skipped. The API test executes actual
PTY bytes, resize, shell exit, blocked Agent admission, explicit review and
revocation cleanup. The final focused browser test passed with the packaged service and xterm DOM renderer, not a simulated command interpreter. Fifteen related image/workspace/product-info browser regressions passed before the final keyboard batching and viewport nonce fixes.

中文：已接入本地交互终端，默认关闭，需操作员明确启用。真实 Shell 与 Agent 工作区占用互斥；
输入、输出、窗口调整均使用原生 PTY。关闭或退出后先保留恢复记录，审阅后台进程和工作区
变化后才解除占用。已补充 Windows 目录身份和 cmd.exe PTY 候选适配；Windows 原生验收与原生依赖发行审阅仍待完成。

See [PTY source and native inventory](third-party/pty4j-0.14.0/SOURCE-AND-NATIVE-REVIEW.md). The desktop package staging step now verifies the exact PTY artifact and includes these supplementary notices. The native attribution gate remains open.

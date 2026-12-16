# M17 interactive terminal: native transport candidate

This is the private native PTY foundation, not an available end-user terminal yet.
The server transport launches an explicitly selected absolute executable in a canonical
workspace, with an explicit environment, and supports byte-oriented input/output,
window resizing, root exit-code observation and bounded root/stream cleanup. Output is
memory-only: 1 MiB rolling history, cursor pages up to 64 KiB, and explicit eviction
indication; input calls accept at most 16 KiB. It does not persist terminal text in task
history or expose output to a model. A real PTY preserves control sequences and arbitrary
bytes across reads; the renderer must use a streaming terminal decoder.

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
native behavior, packaged integration, durable ownership, UI interaction and real
user-machine acceptance remain unverified. No application endpoint or UI is enabled.

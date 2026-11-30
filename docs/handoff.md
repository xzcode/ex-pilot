# M3 implementation and acceptance handoff

Current version: `0.3.0-SNAPSHOT`. **M1 is complete; M2's real Codex gate remains pending.**
The M3 implementation now includes executable Claude Code/OpenCode adapters, managed worktrees,
Web views and native desktop packaging. The final Linux, Windows and macOS installed-package
gates passed at `3944c7c`, including Linux's actual WebView workflow. M3 remains an acceptance
candidate until the live-provider gates in [verification/m3.md](verification/m3.md) pass.
Do not turn a CLI handshake, simulated protocol or package build into a completed live gate.

## Implemented baseline

Nine Java 21 modules cover domain, runtime SPI, offline stub, optional Codex adapter, external
Claude Code/OpenCode adapters, control, SQLite storage, HTTP server and CLI. Vue 3 / TypeScript
views are embedded in the server JAR. Tauri 2 desktop packages include that server and a target
platform Java 21 runtime. The Web and desktop views share the same local API and EX Brand V1.0
asset, English/Chinese locale handling, themes, approval controls and durable SSE history.

All external execution is disabled by default. Executable paths, provider options and model choices
are host-operator settings, never arbitrary parameters accepted from task text or browser payloads.
A project path is metadata until its canonical directory is explicitly authorized. External writers
have an exclusive durable workspace guard across sessions. Authentication remains with each CLI;
no provider home or credential is copied into the application or desktop package.

Codex retains its app-server workspace-write boundary. The new adapters use a deliberately narrower
file-tool subset, with complete scoped file-change review, streaming, tool events and owned-process
cleanup. They do not expose arbitrary shell/network/delegation tools. Each task starts a fresh provider
session; retries are linked attempts, not provider checkpoint resume. Exact protocol versions,
mandatory-policy handling and configuration restrictions are in [external-runtimes.md](external-runtimes.md).

Current provider scope is explicit: Claude Code 2.1.332 requires a POSIX direct Git checkout,
rejects linked worktrees and refuses optional settings/instruction sources that this profile
would otherwise omit. OpenCode 2.4.3 supports Linux/macOS only in explicitly selected one-shot
state after verifying no discoverable stored identity would lose its organization policy.
Both file-tool adapters report unavailable on Windows. These limits do not change the separate
three-platform desktop packaging goal or the managed-worktree support of other runtime modes.

## Managed worktrees

[Managed worktree operations](managed-worktrees.md) create a new branch, checkout, child project
and initial session after an explicit source-project grant. The child receives no implicit grant.
SQLite records the creation/removal intent before Git mutates the checkout; incomplete operations
become `RECOVERY_REQUIRED` on restart and are never automatically replayed.

Removal checks canonical identity, Git metadata ownership, clean tracked/untracked/ignored files,
index flags, dependent worktrees and all queued/active/paused attempts or retained guards. It uses
no force deletion, preserves branches and retains execution history. Active checkout hooks and
filters are refused rather than executed or silently bypassed. User Git trust/auth configuration is
preserved. A Git operation's PID is not persisted in this milestone: explicit reconciliation requires
the operator to verify its prior Git process and children stopped, plus exact path confirmation.
Reconciliation checks filesystem/Git ownership and never restores an execution grant.

## Execution cancellation and recovery

A cancellation request is committed before cleanup. Only confirmed owned-process termination
permits a final canceled result. Cleanup uncertainty pauses the attempt and preserves its workspace
guard. Shutdown and crash recovery also pause interrupted external work and retain that guard;
terminal states and committed event IDs remain unchanged.

The existing CLI remains the process-stop reconciliation interface for interrupted provider runs:

```bash
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects guard PROJECT_ID
# Only after verifying the original provider and all child tools stopped:
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects reconcile PROJECT_ID --run RUN_ID --confirm-stopped
```

A known live original provider PID is rejected; process birth time prevents treating later PID reuse
as the original process. Reconciliation never kills an arbitrary PID, alters the paused history or
claims that an unobserved orphan stopped. Revocation requests cancellation without dropping an
uncertain guard.

## Build and verification

```bash
cd apps/web
npm ci --ignore-scripts --no-audit --no-fund
npm run build
cd ../..
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
cd apps/web
npx playwright install chromium
npm test
```

Use `mvnw.cmd` and the available Python 3 launcher on Windows. These gates use temporary
repositories/databases and no model calls. Protocol fixtures remain labeled simulation. Browser
acceptance exercises managed-worktree creation, separate grants, history and refusal of dirty
cleanup in addition to approvals, cancellation and reconnect. Native package build and lifetime
checks are documented in [desktop.md](desktop.md); native UI verification also exercises the
actual WebView's browser capability, POST workflow and terminal SSE.

The explicitly opted-in `scripts/m3-provider-smoke.py` checks actual provider edits with an
unchanged independent verifier, then cancellation and injected process failure. `--coding-only`
is diagnostic and does not satisfy its complete gate. Provider-account/model availability is a
separate prerequisite. Store raw evidence only under ignored `target/`; publish sanitized outcomes.

The shared Java/Node/Web acceptance baseline passed on all three operating systems: 127 Java
tests, 5 Node checks and 18 packaged groups per platform, plus 2 Linux browser flows. The later
Windows packaging fixes did not change those inputs. Linux/Windows repeated those same gates
on the final code; its repeated macOS build was still queued at documentation time and is not
claimed passed. Final native packaging did pass on all three platforms. The independent Windows
artifact audit matched all 911 resources and verified the corrected PE certificate table and
launcher-manifest provenance. Exact source checkpoints, workflow links and coverage boundaries
are recorded in the verification documents.

The current live OpenCode gate is also blocked by automatic approval review of transmission to
`models.opencode.ai`. Do not retry through another model, wrapper or network route to evade it.
The exact generated input and requested destination authorization are in
[verification/m3-live-scope.md](verification/m3-live-scope.md). Scope inspection proved the three
task files matched the public synthetic seed, but is not a completed model task or cleanup proof.
The Claude gate separately requires a supported host with its own authorized login.

## Earlier M2 environment blocker

The originally inspected managed Codex installation had a read-only home and could not persist
its required installation identifier. Mandatory policy and authentication were not changed to
bypass that boundary. Its full observations remain in [verification/m2.md](verification/m2.md).
On a suitable supported host with its own authorized account, the separate gate is:

```bash
python3 scripts/m2-codex-smoke.py --codex /absolute/path/to/codex --run-real-provider
```

Completing M3 implementation does not complete M2 retrospectively. After the remaining acceptance
gates, the next planned foundation is **M4: native model API and typed tool loop**. Multi-agent
scheduling remains M7, secure remote workers M8 and remote/mobile supervision M9.

# M2 implementation and live-acceptance handoff

Date: 2026-11-30. Current candidate: `0.3.0-SNAPSHOT`. M1 is complete; **M2's real-provider
acceptance remains pending**. Do not advance its status solely from fixture or CI results.

## Implemented baseline

Eight Java 21 modules cover domain, runtime SPI, offline stub, optional Codex adapter,
control, SQLite storage, HTTP server and CLI. M1's durable projects/sessions/runs, transactional
events, SSE replay, approvals, linked retries and loopback access boundary remain available.

The Codex adapter is disabled by default. When enabled, it probes the operator's installed
executable and supported login status, launches an app-server per attempt with direct argv,
and creates an ephemeral thread. Installation/login availability does not prove model or quota
access. The adapter preserves existing authentication and mandatory policies.

A project path is metadata until its canonical directory is explicitly authorized. External runs
have one workspace owner across all sessions, persisted atomically with the running state.
A bounded protocol reader maps text, tool progress/output and provider diff artifacts into
committed events. Artifact retrieval is scoped by run and event ID, with UTF-8 byte counts,
SHA-256, truncation and provenance metadata.

The supported approval subset is a fully described file change within the authorized directory.
Missing, excessive or out-of-scope proposals are declined. Command escalation, network and
unsupported requests are declined. Inherited optional MCP, apps, plugins, skills, hooks, web and
delegation capabilities are constrained and checked before a turn. See
[runtime-contract.md](runtime-contract.md) and [ADR 0006](adr/0006-optional-codex-app-server.md)
for the exact protocol and limitations.

## Cancellation and recovery

Active external cancellation first persists `cancellationRequestedAt` and an event. The attempt
remains active until observed owned processes stop. Only then may the adapter publish a final
result. Cleanup uncertainty raises `RuntimeCleanupException`, pauses the attempt and retains
its workspace guard. Orderly shutdown also conservatively pauses active external work and
retains its guard. Restart pauses interrupted execution and retains that guard; queued
writers cannot bypass it through a second session or an overlapping project authorization.

`projects guard PROJECT_ID` exposes the outstanding guard. Reconciliation requires a matching
paused attempt, no active worker and explicit confirmation that the provider **and child tool
processes** have stopped. A known still-live provider PID is rejected; process birth time avoids
confusing later PID reuse with the original process. The system does not kill an arbitrary PID
or automatically claim that all orphaned tools have stopped.

```bash
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects guard PROJECT_ID
# Run only after checking that the prior provider and its tools have stopped:
java -jar execvori-cli/target/execvori-cli-0.3.0-SNAPSHOT.jar projects reconcile PROJECT_ID --run RUN_ID --confirm-stopped
```

Reconciliation clears the guard while preserving the paused history. A subsequent retry is a
new linked attempt. Revoking a workspace grant requests cancellation of its active execution;
it does not silently clear an uncertain guard.

## Verification and current blocker

The reproducible gates are:

```bash
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
```

Use `mvnw.cmd` and an available Python 3 launcher on Windows. Scripts use disposable
databases, repositories and local ports. M2 smoke launches a protocol fixture and reports
`realProviderCalled: false`; it does not call a model. GitHub Actions runs these gates on
Ubuntu, Windows and macOS. Actual outcomes are in [verification/m2.md](verification/m2.md).

The inspected real executable is `codex-cli 0.172.0-alpha.2`, with a successful supported
`codex login status` probe. The managed Codex home is mounted read-only and lacks the
writable installation identifier required by app-server startup. Supported separate state/log
paths do not remove that requirement. Authentication files were not copied or modified, and
mandatory policies were not relaxed. No real coding result is claimed.

## Next action: finish the real gate

On a host with a supported Codex installation, its own existing authorized login and a normal
writable Codex home, build the repository and run:

```bash
python3 scripts/m2-codex-smoke.py --codex /absolute/path/to/codex --run-real-provider
```

This command explicitly permits real provider use and may consume the operator's quota.
It creates a disposable Git repository containing a broken interval utility, verifies that the seed
fails an independent verifier outside the workspace, asks Codex to repair it, and checks the
actual permitted diff plus independent test output. It then exercises cancellation and an
injected owned-process failure. It never substitutes a fixture or issues blanket approvals.
Evidence goes under ignored `target/m2-codex-smoke/`; review it before sharing.

If the live gate exposes a protocol/version or host-policy incompatibility, fix the adapter within
that boundary and retain the failing evidence. Complete M2 only after all three live scenarios
pass. Desktop/Web UI and other external adapters remain M3; a native model/tool harness
remains M4. No GUI, remote worker or commercial service is delivered by this candidate.

## Parallel M3 Web console slice

The initial Vue control console is being developed against the unchanged durable API while the M2
real-provider gate remains blocked. It includes safe same-origin browser mutations, paginated
projects/sessions/runs, SSE replay, approvals, artifact views, cancellation and explicit retries.
See [web-console.md](web-console.md) and [verification/m3-web.md](verification/m3-web.md).
Do not mark M2 or M3 complete until their remaining gates pass. The GUI does not yet reconcile
interrupted workspace guards; use the existing explicit CLI process-stop verification workflow.
Claude Code, OpenCode, Git worktree management, Tauri packaging and other locales remain open.

## M3 follow-up: discovery and read-only worktree inventory

The runtime status API and browser now surface Claude Code and OpenCode PATH discovery without
running a provider or enabling sessions. Authorized Git worktree roots support a bounded
read-only inventory through the project API and browser. Other checkout paths are metadata, not
execution grants. See the console guide. Real provider protocol integration and sandbox gates,
managed worktree lifecycle and desktop packaging remain open; the M2 real gate remains open.

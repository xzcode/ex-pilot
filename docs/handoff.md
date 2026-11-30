# M1 completion and M2 handoff

Date: 2026-11-30. M1 is complete at `0.2.0-SNAPSHOT`; the next implementation milestone is M2.

## Implemented baseline

- Java 21, Maven Wrapper 3.9.11 and centrally managed dependency/plugin versions.
- Seven working modules: domain, runtime SPI, stub, control, SQLite storage, server and CLI.
- Persistent projects, sessions, managed runs, approval records and ordered per-run events.
- SQLite migrations, transactional state/event changes, WAL and single-process database ownership.
- Background dispatch with configurable concurrency, default `4`, and one active attempt per session. Additional runs in that session remain queued rather than being rejected at creation.
- JSON event pages, SSE delivery and reconnect from a retained event sequence.
- Approval decisions, cancellation, stable terminal results and explicit linked retries.
- Crash recovery that pauses interrupted runs, expires pending approvals and preserves committed history. Queued work may start after restart.
- HTTP APIs and CLI commands for persistent resources. The CLI uses the JDK HTTP client and never opens SQLite directly.
- Existing standalone in-memory demo, UTF-8 CLI output, loopback access restrictions, request bounds, Apache-2.0 licensing and English/Chinese documentation.

The only runtime remains the deterministic `stub`. The `normal`, `approval` and `wait` scenarios exercise control-plane behavior; they do not call a model, execute commands or modify project files. The approval scenario is a control-plane fixture and does not advertise provider `APPROVALS` support.

The server defaults to `127.0.0.1:7820`, with a database at `~/.execvori/execvori.db`. Prompts and workspace paths are stored in plaintext. See [development.md](development.md) for commands/configuration and [runtime-contract.md](runtime-contract.md) for lifecycle boundaries.

## Verification

The Maven tests and both packaged smoke scripts passed locally. The baseline smoke checks CLI output/encoding, real HTTP responses, demo events and rejected invalid/browser-origin requests. The M1 smoke verifies persisted resources and CLI reads, SSE replay/reconnect, approval, cancellation, an actual forced JVM termination followed by restart against the same database, retained event IDs, recovery/approval expiry and linked retries.

Exact commands, current test counts, evidence and any hosted-runner results belong in [verification/m1.md](verification/m1.md). Do not infer a hosted CI result from a checked-in workflow. Historical M0 verification, including its packaging and encoding work, remains unchanged in [verification/m0.md](verification/m0.md).

## Start M2 here

Build the first real Codex integration as a local vertical slice:

1. Inspect the installed/supported Codex interface and its current official protocol documentation. Select and pin a supported integration path; record version negotiation, authentication requirements and capability differences.
2. Implement a separate Codex runtime adapter behind the existing SPI. Map session lifecycle, text/tool events, failures, cancellation and terminal output without replacing provider errors with success. Expose only capabilities demonstrated by the adapter.
3. Introduce the local execution boundary required by that integration: authorized workspace, owned process lifecycle, bounded output/resources and explicit cleanup. A registered project path alone is not an execution grant.
4. Route real adapter events through the durable store before publishing them. Decide how provider event identities and replay checkpoints relate to Execvori run IDs and canonical sequences; do not blindly reuse the stub-specific event translation.
5. Map any supported provider approvals into actual scoped decisions. The M1 demonstration gate is useful regression coverage but is not a substitute for provider tool authorization.
6. Verify a real coding task in an authorized disposable repository, showing the actual diff and build/test output. Exercise cancellation and provider/process failure, and ensure recovery reports uncertainty instead of replaying external effects automatically.

M2 acceptance requires evidence of real provider execution and local integration. Fixtures can keep tests deterministic but cannot satisfy that gate by themselves. Graphical clients remain M3, and the independently implemented native model/tool harness remains M4.

## Boundaries to preserve

- Domain, runtime SPI and control remain free of Spring/vendor/JDBC dependencies. SQLite and JSON persistence belong to the storage adapter; HTTP serialization belongs to the server.
- Canonical state changes and their events commit atomically. A published cursor must refer to retained events. An event page's `lastSequence` is the log tail, not necessarily the last row returned by that page.
- The Java SPI rejects concurrent execution on one runtime session; the control service queues additional work for the same persisted session. Keep these two layers distinct.
- `PAUSED` is not terminal. An SSE stream for a paused run may remain open; completed runs close their stream after all retained events are delivered.
- M1 recovery does not resume provider execution. `POST /api/v1/runs/{id}/retry` creates a new attempt and `previousRunId` link while retaining the original record.
- Preserve local access controls until authentication and authorization are implemented. A worktree is not an OS sandbox, and the current database is not encrypted secret storage.
- Provider-originated data requires provenance, schema and lifecycle validation. The current producer is a controlled fixture; do not assume an external process behaves identically.
- No UI/theme/localization implementation is claimed. Preserve the English-default/Chinese-optional documentation and planned EX series client preferences.

## Commands

```bash
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
java -jar execvori-cli/target/execvori-cli-0.2.0-SNAPSHOT.jar doctor
java -jar execvori-server/target/execvori-server-0.2.0-SNAPSHOT.jar
```

Use `mvnw.cmd` on Windows and an available Python 3 launcher. Run from the repository root with a full JDK 21 installation. The smoke scripts use isolated temporary databases rather than the default user database.

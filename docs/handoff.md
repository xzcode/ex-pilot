# M0 completion and M1 handoff

Date: 2026-11-30. M0 is complete; the next implementation milestone is M1.

## Implemented baseline

- Java 21, Maven Wrapper 3.9.11 and centrally managed dependencies/plugins.
- Six working modules: `execvori-domain`, `execvori-runtime-spi`, `execvori-runtime-stub`,
  `execvori-control`, `execvori-server`, `execvori-cli`.
- Immutable project/session/run values, guarded state transitions, runtime capabilities,
  typed versioned events, cancellation and lifecycle contracts.
- A deterministic in-memory stub with per-session concurrency protection, observer backpressure,
  cancellation and cleanup. It does not invoke a model or execute tools.
- A shared demonstration service exposed through a packaged CLI and a local WebFlux HTTP server.
- Loopback-only startup, no separate management listener, browser-origin write rejection,
  bounded JSON requests and structured client errors.
- Apache-2.0 source license, dependency policy, four ADRs, threat model, English/Chinese
  READMEs and developer instructions.

The server defaults to `127.0.0.1:7820`. See [development.md](development.md) for its four
routes and CLI commands. The runtime's Java interface is documented in
[runtime-contract.md](runtime-contract.md).

## Verification

A clean Maven build passed **36 tests with zero failures, errors or skipped tests**. The
packaged applications passed five smoke groups, including CLI Unicode input and exit codes,
real HTTP responses, event ordering, and rejected invalid/browser-origin requests. A second
clean package operation produced identical CLI and server SHA-256 values in the same environment.

The hosted Windows smoke exposed a native-console encoding difference. CLI stdout/stderr
now explicitly use UTF-8; a child-JVM regression forces a Windows-1252 console to verify the fix.

Exact commands, coverage boundaries and hashes are in [verification/m0.md](verification/m0.md).
The GitHub Actions workflow runs the build and packaged smoke on Ubuntu, Windows and macOS;
hosted runner outcomes must be read from the actual workflow run.

## Start M1 here

Build one local durable vertical slice while preserving the existing Java runtime boundary:

1. Add SQLite storage and versioned migrations for projects, sessions, attempts, approvals
   and the per-run event log. Define transaction and ownership boundaries before adding routes.
2. Persist events before publication; implement sequence-based replay and stable IDs so a
   reconnect cannot silently duplicate or lose visible events.
3. Add application services and HTTP/CLI operations to create and inspect projects, sessions
   and runs. Introduce background execution with bounded concurrency and explicit shutdown.
4. Add streaming events, approval transitions, cancellation and explicit retry attempts.
   Extend the test runtime only with declared fixture scenarios needed to verify those flows.
5. Validate process restart and replay against a real temporary database. Reconcile
   interrupted attempts instead of reporting them as successful or blindly replaying effects.

M1 acceptance is the roadmap's create/run/stream/approve/cancel/restart/replay workflow.
Real Codex integration remains M2, graphical clients M3, and native model/tool execution M4.
Do not represent the stub as an integration with a provider.

## Boundaries to preserve

- Domain and runtime SPI have no Spring or vendor dependencies.
- The HTTP demo currently returns all events in a JSON response, not SSE.
- Current IDs and event sequences are ephemeral; there is no run lookup, persisted memory,
  approval endpoint, HTTP cancellation or restart recovery yet.
- Keep local access restrictions until authentication and authorization actually exist.
  Git worktrees alone are not a sandbox, and the M0 project path is metadata, not an execution grant.
- A terminal run cannot be reopened. Retry/recovery semantics need their own attempt record.
- Validate external event provenance, terminal ordering and schema compatibility before
  adding a real adapter; M0's event producer is a trusted fixture.
- No UI localization/theme implementation is claimed. Preserve English-default/Chinese-optional
  documentation and the planned EX series client preferences.

## Commands

```bash
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
java -jar execvori-cli/target/execvori-cli-0.1.0-SNAPSHOT.jar doctor
java -jar execvori-server/target/execvori-server-0.1.0-SNAPSHOT.jar
```

Use `mvnw.cmd` on Windows. Run from the repository root with a full JDK 21 installation.

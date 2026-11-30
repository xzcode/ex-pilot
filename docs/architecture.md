# Execvori EX architecture

This document describes the M1 implementation and distinguishes it from the remaining [roadmap](roadmap.md). The [runtime contract](runtime-contract.md) documents the original adapter boundary; [ADR 0005](adr/0005-durable-local-runs.md) records the durable control-plane extension.

## M1 module boundaries

M1 remains a local modular monolith with one owning process for each database. The CLI's persistent commands call the local HTTP API; its standalone demo continues to call the original in-memory facade.

```mermaid
flowchart TD
    CLI["HTTP CLI"] --> Server["WebFlux API and SSE"]
    Server --> Control["Execution control service"]
    Control --> Runtime["Runtime SPI and stub"]
    Control --> Store["Execution store interface"]
    SQLite["SQLite adapter"] -. "implements" .-> Store
    SQLite --> DB["Projects, runs and event log"]
    Server --> SQLite
```

| Module | Responsibility |
| --- | --- |
| `execvori-domain` | Immutable project, session, run and approval values; state transitions |
| `execvori-runtime-spi` | Runtime descriptors/capabilities, lifecycle, cancellation and typed events |
| `execvori-runtime-stub` | Deterministic runtime without model or workspace side effects |
| `execvori-control` | Background orchestration, approval/cancel/retry behavior and storage interface |
| `execvori-storage` | SQLite migrations, transactions, durable queries and database ownership |
| `execvori-server` | HTTP validation, composition, bounded offloading and SSE transport |
| `execvori-cli` | Command parsing, HTTP requests, JSON results and event watching |

The core contracts do not depend on Spring. The storage adapter implements the control-layer store interface; the server composes the two. Blocking JDBC and synchronous control work are kept away from the HTTP event loop.

## Records and transaction boundaries

SQLite stores projects, sessions, managed runs, approvals and a per-run ordered event log. `ManagedRun` contains the immutable run snapshot plus its prompt, fixture scenario and optional `previousRunId`. A retry receives a new run UUID and points to the previous attempt.

State changes and corresponding events are committed together. Sequence numbers increase within each run, and persisted event IDs survive restarts. Event publication occurs by reading committed records; a slow or disconnected SSE client does not prevent the engine from storing new events.

The store initializes with versioned migrations and uses WAL on a local filesystem. A process-level file lock prevents another Execvori server from owning the same database. That ownership rule supports one scheduler and avoids competing startup recovery. It is not a distributed lease or protection against unrelated software directly editing SQLite files.

## Execution and fixture behavior

Runs enter `QUEUED` and are dispatched under the configured concurrency bound, default `4`. A session has at most one active attempt at a time; independent sessions may execute concurrently. There is no arbitrary limit on total projects, sessions or tasks. Persistent API results expose current state; callers poll or subscribe for later transitions.

| Scenario | Behavior |
| --- | --- |
| `normal` | Execute the deterministic stub and reach `SUCCEEDED` |
| `approval` | Record an approval gate and enter `WAITING_APPROVAL`; a decision determines continuation |
| `wait` | Remain active until canceled; used to exercise cancellation and recovery |

These are control-plane fixtures. The approval gate does not mean the stub adapter implements a vendor's approval protocol or advertises provider `APPROVALS`. No scenario invokes an external model, command or workspace tool. A successful fixture run validates orchestration only.

Cancellation handles queued, running, approval-waiting and paused work through validated transitions. A repeated identical approval decision returns the existing decision; changing a resolved decision or deciding an expired approval conflicts. Terminal states are immutable; cancellation or retry does not rewrite an already completed attempt.

## Events, pages and SSE

`GET /api/v1/runs/{id}/events` reads a bounded page after a sequence. The response includes `events`, the run's `terminal` flag and the retained `lastSequence`. Clients must not skip unread rows by treating the log's last sequence as the last row of a truncated page.

`GET /api/v1/runs/{id}/events/stream` emits persisted events as SSE. The SSE `id` is the per-run sequence; `event` is the event type and `data` is the full JSON envelope. Reconnect starts after the greater of the query's `after` value and `Last-Event-ID`. The server polls committed rows in bounded batches and closes once a terminal run's retained events have been delivered. A `PAUSED` run is not terminal.

This gives retained-event replay and a stable reconnect cursor. It does not promise exactly-once delivery across arbitrary client failures: consumers should retain the last processed sequence and deduplicate when appropriate.

## Crash recovery and retry

Startup reconciles stored state before new work is scheduled:

| Stored state | Startup behavior |
| --- | --- |
| `QUEUED` | Eligible for scheduling because execution had not started |
| `RUNNING`, `WAITING_APPROVAL`, `RECOVERING` | Transition to `PAUSED` with a recorded state-change event |
| Pending approval on interrupted work | Resolve as `EXPIRED` and record that resolution |
| `PAUSED` | Retain the pause until an explicit user action |
| `SUCCEEDED`, `FAILED`, `CANCELED` | Preserve terminal result and event history |

The engine does not replay an interrupted execution automatically. `POST /api/v1/runs/{id}/retry` creates a linked new attempt; it is not a provider session resume. The original paused attempt remains independently inspectable and cancelable.

## Technology and access baseline

Java 21, Maven 3.9.11 and Spring Boot 3.5.16 / WebFlux remain the baseline. The root POM and wrapper properties pin actual versions. SQLite is the first storage adapter; distributed databases and middleware are not required for local operation.

Default HTTP access is `127.0.0.1:7820`; non-loopback bind addresses and separate management listeners are rejected. Browser-origin mutations are rejected. The database path defaults to `~/.execvori/execvori.db` and may be overridden with `execvori.database.path`.

M1 records prompts and workspace paths in plaintext. It has no remote authentication, credential storage, encryption or OS sandbox. Local processes with appropriate filesystem or network access can inspect the data/API. See the [threat model](security/threat-model.md).

## Future components

Real Codex/Claude Code/OpenCode adapters, the native model/tool loop, Git workspaces, authenticated remote workers and Vue/Tauri/mobile clients remain later milestones. Each integration must expose actual capabilities and supported provider authentication. Runtime resume, model selection and approvals are not interchangeable across vendors.

Before real tool execution, add scoped grants, authorization, secret handling, isolation and acceptance evidence. Git worktrees separate code changes, not host privileges. Uncertain non-idempotent side effects must be reconciled rather than replayed after interruption.

## Decisions

- [ADR 0001: Modular foundation](adr/0001-modular-foundation.md)
- [ADR 0002: Runtime capabilities](adr/0002-runtime-capabilities.md)
- [ADR 0003: License and dependencies](adr/0003-license-and-dependencies.md)
- [ADR 0004: Local server boundary](adr/0004-local-server-boundary.md)
- [ADR 0005: Durable local runs](adr/0005-durable-local-runs.md)

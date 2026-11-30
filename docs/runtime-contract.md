# Runtime and durable control contracts, M1

Status: implemented Java runtime SPI, deterministic stub and durable local control service. This is an early interface version and may evolve before real third-party adapters are introduced.

## Module and execution boundaries

| Module | Implemented responsibility |
| --- | --- |
| `execvori-domain` | Immutable project/session/run/approval values, managed-run metadata and guarded states |
| `execvori-runtime-spi` | Runtime/session lifecycle, capabilities, cancellation and typed event envelopes |
| `execvori-runtime-stub` | Deterministic fixture without model, tool, process or project-file execution |
| `execvori-control` | Ephemeral `DemoService`, durable `ExecutionService` and `ExecutionStore` interface |
| `execvori-storage` | SQLite implementation, migrations, ownership and payload serialization |
| `execvori-server` | HTTP/SSE transport and service composition |
| `execvori-cli` | Standalone demo and JDK HTTP client for persistent commands |

Domain, runtime SPI, stub and control use only the Java standard library at runtime. The CLI has no JDBC or Jackson dependency and does not open the server's database. The storage implementation owns those dependencies.

There are two deliberate execution paths. `DemoService.run(prompt)` creates and closes a temporary runtime/session, returning an immutable in-memory `DemoResult`; the legacy demo endpoint and standalone CLI command do not persist that result. `ExecutionService` manages stored sessions and queued attempts through an `ExecutionStore`. Its records are queryable after the caller disconnects or the server restarts.

## Discovery and capability checks

`AgentRuntime.descriptor()` returns `RuntimeDescriptor(id, name, version, capabilities)`. The only adapter is `stub`, version `0.1.0`, declaring `STREAMING_TEXT` and `CANCELLATION`. `RESUME`, `APPROVALS` and `TOOL_EVENTS` remain defined extension points and are not advertised by this adapter.

`RuntimeDescriptor.requireCapability(...)` and the default `AgentRuntime.resumeSession(...)` throw `UnsupportedCapabilityException` with the runtime ID and missing capability. A newly opened session is not a resumed session.

The M1 control service's `approval` scenario is a demonstration gate implemented outside the runtime adapter. It does not imply that the adapter implements a provider approval protocol or that an approval grants access to tools or files.

## Runtime session lifecycle

1. `openSession(SessionRequest)` creates runtime-session metadata for a project definition. The project path is metadata, not workspace authorization.
2. `RuntimeSession.execute(RunRequest, Consumer<RuntimeEvent>, CancellationToken)` synchronously executes one attempt. The caller supplies a new run UUID and non-blank prompt.
3. Events reach the observer sequentially on the execution thread. A slow observer provides backpressure. Observer exceptions abort execution and propagate; adapters must not subsequently report successful completion.
4. One runtime session permits one active execution. Direct concurrent calls on that session fail; separate runtime sessions are independent. The active slot is released on success, cancellation or failure.
5. `cancel()` requests cooperative cancellation of the active run. An idle session is unaffected. A caller-owned `CancellationSource` can request cancellation before execution starts.
6. `close()` is idempotent, requests cancellation and prevents further execution. Closing the runtime closes its owned sessions and prevents creation of new sessions.

The stub checks cancellation at event boundaries and before completion. It cannot forcibly stop an observer blocked in external code. A cancellation racing with terminal completion can observe a completed result. Future process adapters must define their own interrupt, process termination and cleanup behavior.

Synchronous runtime execution must not run on an HTTP event-loop thread. M1 dispatches persistent work on owned worker threads, while the HTTP adapter offloads blocking control/store calls. A slow network subscriber does not directly block the runtime observer: SSE reads committed rows independently.

## Persistent attempts and scheduling

`ManagedRun` contains `run`, `prompt`, `scenario` and nullable `previousRunId`. `Run` contains `id`, `sessionId`, `state`, `createdAt` and `updatedAt`. New attempts are inserted as `QUEUED`; starting one does not mean it has completed.

The dispatcher claims queued work under a global concurrency bound, default `4`, and permits one active attempt per persisted session. Creating another run in an already active session is allowed: it remains queued. This is separate from the SPI rule that a direct concurrent `execute` call on one runtime-session object is rejected.

The three supported scenarios are:

| Scenario | Control behavior |
| --- | --- |
| `normal` | Execute the deterministic stub |
| `approval` | Record a gate, wait for a decision, then continue or fail on denial |
| `wait` | Remain active until canceled, for lifecycle/recovery verification |

Persistent prompts and project paths are stored in plaintext SQLite. Fixture output does not echo raw prompts or call a provider. None of these scenarios execute the user's requested AI task.

## Run state

`Run.transitionTo(...)` produces a new snapshot, preserves IDs and creation time, and rejects invalid transitions or backwards update times.

| Current state | Permitted next states |
| --- | --- |
| `QUEUED` | `RUNNING`, `FAILED`, `CANCELED` |
| `RUNNING` | `WAITING_APPROVAL`, `PAUSED`, `RECOVERING`, `SUCCEEDED`, `FAILED`, `CANCELED` |
| `WAITING_APPROVAL` | `RUNNING`, `PAUSED`, `FAILED`, `CANCELED` |
| `PAUSED` | `RUNNING`, `RECOVERING`, `FAILED`, `CANCELED` |
| `RECOVERING` | `RUNNING`, `PAUSED`, `FAILED`, `CANCELED` |
| `SUCCEEDED`, `FAILED`, `CANCELED` | None; terminal snapshots cannot be reopened |

The enum permits more transitions than the current HTTP service exposes. In particular, M1 has no resume-original-attempt endpoint: explicit retry creates a new ID. `PAUSED` is nonterminal.

## Event envelope and payloads

| Field | Meaning |
| --- | --- |
| `eventId` | UUID identifying the emission |
| `runId` | Owning attempt UUID |
| `sequence` | Positive per-run sequence, starting at `1` |
| `timestamp` | UTC instant |
| `source` | Producer identity, currently `stub` or `control` |
| `schemaVersion` | Currently `1` |
| `type` | Event discriminator matching its typed payload |
| `payload` | One of the known records below |

| Type | Payload |
| --- | --- |
| `STATE_CHANGED` | `StateChanged(previous, current)` |
| `TEXT_DELTA` | `TextDelta(text)` |
| `RUN_FINISHED` | `RunFinished(state, summary)` with a terminal state |
| `APPROVAL_REQUESTED` | `ApprovalRequested(approvalId, description)` |
| `APPROVAL_RESOLVED` | `ApprovalResolved(approvalId, status)` with a resolved status |

`RuntimeEvent` rejects a mismatched discriminator/payload pair. The storage codec selects a known record type for each event discriminator rather than accepting arbitrary class names from JSON.

A standalone normal stub execution emits three events: queued-to-running, fixed demonstration text and succeeded completion. Pre-cancellation emits one canceled completion; cancellation after start appends a canceled completion after the events already emitted. The stub keeps its event timestamps nondecreasing even if its supplied clock moves backwards.

For durable execution, the control service records the queue claim before dispatch. Its stub-specific translation therefore skips the stub's duplicate initial state event and persists later events under the store's canonical sequence. Approval/control events share the same per-run log, so a runtime-local sequence is not the durable cursor. This mapping must be reviewed for each real adapter rather than generalized blindly.

`DemoResult(runtimeId, run, events)` validates an immutable snapshot, contiguous sequences, unique IDs and agreement between the final event and terminal run. Durable results instead use `ManagedRun` plus paged event queries; they may be nonterminal.

## Storage and approval transaction boundary

`ExecutionStore` defines creation/lookup/listing of projects, sessions and runs, event append, approval request/decision, cancellation, recovery and event-page reads. Its SQLite implementation commits before returning visible events. State changes and their corresponding events are atomic; expected-state checks reject stale writers. Reusing an event ID with the same run, source, type, payload and expected/next states returns the original stored event, including its original timestamp and sequence. Conflicting reuse is rejected.

Approval requests and resolutions use dedicated store operations so their record and event cannot diverge. A request transitions a running run to `WAITING_APPROVAL` and creates `PENDING` approval state. Approve/deny records a resolved decision and event; the control service then continues or produces a failed terminal result for denial.

Repeating the same decision returns its existing record. Changing a resolved decision or deciding an expired request conflicts. Cancellation or recovery expires pending approvals. User cancellation is persisted before the active runtime's cooperative cancellation token is signaled; late output cannot reopen a terminal attempt.

The database owner uses a process file lock, WAL and versioned migrations. This is a local single-owner service, not a distributed scheduler. Store timestamps cannot move backwards relative to a run's retained update time. Full schema and storage details live in the implementation and [ADR 0005](adr/0005-durable-local-runs.md).

## Event pages and SSE

`EventPage(events, terminal, lastSequence)` is an atomic snapshot. `lastSequence` is the committed log tail, which may exceed the last row in the returned page. After processing a page, advance using its last processed event sequence rather than skipping to an unread tail. Limits are bounded independently of the total retained history.

`GET /api/v1/runs/{id}/events/stream` sends the same retained envelopes as SSE: `id` is sequence, `event` is type and `data` is JSON. Reconnect starts after `max(after, Last-Event-ID)`. A terminal run's stream ends only after its retained tail is delivered. A paused run remains nonterminal, so its stream may remain open.

Stable IDs and cursors allow replay and client deduplication. They do not guarantee exactly-once network processing; clients must retain their own processed cursor. The legacy `/api/v1/demo/run` endpoint still returns a complete ephemeral JSON result rather than creating a durable run or SSE stream.

## Recovery, retry and acceptance

On startup, `RUNNING`, `WAITING_APPROVAL` and `RECOVERING` attempts become `PAUSED`. Pending approvals expire with resolution events, followed by a recorded state change. Previously committed event IDs remain intact. Queued work can be scheduled, and terminal states remain unchanged.

`POST /api/v1/runs/{id}/retry` is allowed for a paused or terminal attempt and creates a new queued ID with `previousRunId`. It does not rewrite or resume the original. A paused original can be canceled independently. Shutdown stops owned execution resources before the store is closed and reconciles remaining interrupted fixture work.

A stub `SUCCEEDED` result proves only that the fixture completed its contract. Real provider execution, tool side effects and coding-result acceptance remain M2 or later gates. Observed tests and packaged crash/restart smoke results are recorded in [verification/m1.md](verification/m1.md); historical M0 evidence is retained in [verification/m0.md](verification/m0.md).

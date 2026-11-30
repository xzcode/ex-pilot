# Runtime contract, M0

Status: implemented Java interfaces and in-memory demonstration adapter. This contract is an early version and can evolve before third-party adapters are introduced.

## Module boundaries

| Module | Implemented responsibility |
| --- | --- |
| `execvori-domain` | Immutable `Project`, `Session`, `Run` and guarded `RunState` transitions |
| `execvori-runtime-spi` | Runtime/session lifecycle, explicit capabilities, cancellation, typed events and input records |
| `execvori-runtime-stub` | Deterministic fixture with no model, tool, process, file or network execution |
| `execvori-control` | Shared `DemoService` facade and immutable `DemoResult` used by the server and CLI |

All four modules use only the Java standard library at runtime. JUnit is test-only. The service constructs a runtime and session for each demonstration and closes both before returning. Its project workspace is metadata derived from the current directory; the stub does not read or modify that directory.

## Discovery and capability checks

`AgentRuntime.descriptor()` returns `RuntimeDescriptor(id, name, version, capabilities)`. The current adapter is `stub`, version `0.1.0`, and advertises `STREAMING_TEXT` and `CANCELLATION`. `RESUME`, `APPROVALS` and `TOOL_EVENTS` are defined extension points but are not implemented or advertised by the stub.

`RuntimeDescriptor.requireCapability(...)` and the default `AgentRuntime.resumeSession(...)` throw `UnsupportedCapabilityException` with the runtime ID and missing capability. Callers must display this distinction. A new session is not a resumed session.

## Session and execution lifecycle

1. `openSession(SessionRequest)` creates session metadata for an existing project definition. It does not authorize the project path or grant tool access.
2. `RuntimeSession.execute(RunRequest, Consumer<RuntimeEvent>, CancellationToken)` synchronously executes one attempt. The caller supplies a new run UUID for each attempt and a nonblank prompt.
3. Events reach the consumer sequentially on the execution thread. A slow consumer supplies backpressure. An exception from the consumer aborts execution and propagates to the caller; no successful result is returned.
4. A session permits one active run at a time. Concurrent execution on the same session fails explicitly; separate sessions are independent. The active execution slot is released on success, cancellation or failure.
5. `cancel()` requests cooperative cancellation of the active run. An idle session is unaffected, and a canceled session may start a later run. A caller-owned `CancellationSource` also supports cancellation before execution begins.
6. `close()` is idempotent, requests cancellation, and prevents further executions. Closing the runtime closes its owned sessions and prevents new sessions.

Cancellation in the fixture is checked at event boundaries and before completion. It does not forcibly interrupt an observer blocked in its own code. A cancellation request racing with terminal completion may observe the completed result. Future process adapters must document their own interruption and termination behavior.

Because execution is synchronous, HTTP adapters must offload it from reactive event-loop threads. M0 does not introduce a background scheduler, thread-per-session service, pending-run registry or persistent queue.

## Run state

`Run` contains `id`, `sessionId`, `state`, `createdAt`, and `updatedAt`. `transitionTo(...)` returns a new snapshot; it preserves IDs and creation time and rejects invalid transitions or backwards update timestamps.

| Current state | Permitted next states |
| --- | --- |
| `QUEUED` | `RUNNING`, `FAILED`, `CANCELED` |
| `RUNNING` | `WAITING_APPROVAL`, `PAUSED`, `RECOVERING`, `SUCCEEDED`, `FAILED`, `CANCELED` |
| `WAITING_APPROVAL` | `RUNNING`, `PAUSED`, `FAILED`, `CANCELED` |
| `PAUSED` | `RUNNING`, `RECOVERING`, `FAILED`, `CANCELED` |
| `RECOVERING` | `RUNNING`, `PAUSED`, `FAILED`, `CANCELED` |
| `SUCCEEDED`, `FAILED`, `CANCELED` | None; create a new attempt instead |

Only the queued, running, succeeded and canceled paths are exercised by the stub itself. Approval and recovery states are domain contracts for later implementations, not shipped workflows.

## Event envelope

Each `RuntimeEvent` includes:

| Field | Meaning |
| --- | --- |
| `eventId` | Unique UUID for this emission |
| `runId` | UUID of the owning attempt |
| `sequence` | Positive per-run sequence, starting at 1 |
| `timestamp` | UTC instant; the stub keeps timestamps nondecreasing even if its clock moves backwards |
| `source` | Runtime ID, currently `stub` |
| `schemaVersion` | Currently `1` |
| `type` | `STATE_CHANGED`, `TEXT_DELTA` or `RUN_FINISHED` |
| `payload` | Matching typed `EventPayload` record |

The Java constructor rejects a mismatched type/payload pair. Payloads are `StateChanged(previous, current)`, `TextDelta(text)` and `RunFinished(state, summary)`. A normal stub execution emits three events: queued-to-running, a text delta identifying the fixture, and a succeeded completion identifying it as an in-memory demonstration. Pre-cancellation emits one canceled completion. Cancellation after start emits a canceled completion after the already published events.

`DemoResult(runtimeId, run, events)` takes an immutable event snapshot, validates contiguous sequence numbers and unique event IDs for its run, and requires the final event to agree with the terminal run state. Raw prompts are not echoed in fixture output.

## Persistence and acceptance boundary

M0 events and results exist in memory only. Event UUIDs and sequence numbers establish the shape of the later durable event log; they do not provide restart replay, exactly-once delivery or an externally queryable run store. No checkpoint, user credential, database or project file is written.

A stub result of `SUCCEEDED` means the demonstration executed according to this contract. It is not evidence that an AI solved the supplied task. M1 must add durable publication, projection recovery and approval flow before those behaviors can be advertised. Real external runtime and local worker integration remains M2.

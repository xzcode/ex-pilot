# Native context, checkpoints and recovery (M5/M6/M15)

The `native-api` harness supports bounded local context compaction and explicit continuation from
a committed checkpoint. HTTP/CLI run submissions also support durable idempotency keys. These
features require no additional provider service or model call. The native file/command profile
still requires the supported Java 21 Linux filesystem capabilities described in
[native-harness.md](native-harness.md). Other runtime adapters do not advertise checkpoint resume.

M6 extends the binding to scoped repository instructions, exact-pinned Skills and configured MCP
programs. M15 adds durable task plans and bounded correction; new images use `execvori-native-v3`.
Earlier v1/v2 images remain historical and cannot be continued by this runtime. They are not silently
migrated. Existing run/event history remains readable. Finish or safely retire earlier pending work
before changing runtime versions. See [Harness enhancement](harness-enhancement.md).

Loaded skill bodies remain in every subsequent model request, including after compaction. Changes
to selected source bytes or configured authority fail local continuation preflight. MCP programs
need fresh startup approval for a continuation; their discovered catalog and executable digest must
match before the next model request or pending tool. A mismatch fails that child, which has already
consumed the source checkpoint. Program startup can have effects of its own; the new approval covers
that startup, while completed tool calls are never replayed. See [extensions.md](extensions.md).

## Continue an interrupted task

The Web console shows checkpoint status for native runs. **Pause at checkpoint** requests a
cooperative pause after the current operation has a complete, durably stored result. A model
request or running command is allowed to reach that boundary within its existing timeout. A
pending approval still needs a decision. Use cancellation when the current operation must stop;
a canceled attempt cannot be continued from a checkpoint.

After a pause or server restart:

1. Inspect the run, its checkpoint, approvals, artifacts and any pending operation.
2. Confirm that the original runtime and its child tools have stopped, then reconcile its retained
   workspace guard. The application rejects a known live original process and never kills an
   arbitrary host PID as part of reconciliation.
3. Review the current workspace and changes made before interruption. A checkpoint preserves
   conversation and execution state; it is not a filesystem snapshot or rollback.
4. If the checkpoint is recoverable, choose **Resume from checkpoint** and confirm that review.

The result is a **new linked attempt**. The original attempt and its events remain unchanged;
the continuation points to the source and its exact checkpoint revision/hash. A source can have
only one continuation. The resumed attempt can itself pause and produce another continuation.
The original workspace grant, runtime availability, saved format, configuration and directory
identity are checked again before submission and execution.

CLI equivalents, with the usual `java -jar ... --server ...` prefix:

```text
runs checkpoint RUN_ID
runs pause RUN_ID
projects guard PROJECT_ID
projects reconcile PROJECT_ID --run RUN_ID --confirm-stopped
runs resume RUN_ID --confirm-workspace-reviewed --idempotency-key MY_RECOVERY_REQUEST
```

`runs retry RUN_ID` deliberately starts the original prompt afresh with new budgets and no restored
tool history. It can repeat earlier work. It remains distinct from checkpoint continuation and
requires the existing workspace reconciliation checks. No interrupted execution is resumed or
retried automatically.

## What a checkpoint contains

Each native image has an explicit format/version and a policy binding. It stores the original
prompt, recent conversation, compacted observations, all accepted tool-call IDs, the pending
validated tool batch/cursor, phase, cumulative model/tool/token/output counters and active elapsed
execution time. Phases distinguish a model-ready boundary, a partly completed tool batch, and an
already completed final response. Restoring a completed image finishes locally without another
model request.

The binding covers the canonical workspace and its directory identity, model destination/name,
API-key **environment variable name**, fixed named-command argv, timeouts, budgets and context
policy. The key value is never stored. Changing these settings requires a fresh attempt; a saved
conversation is not silently sent to a newly selected destination. Every future write/command
still requires its own current approval and resource validation.

Budgets are cumulative across the continuation chain. Pause time and server downtime are excluded
from active elapsed time; execution time through each committed boundary is retained. Compaction
does not reset token usage, tool IDs, turn limits or retained-output limits. Provider usage is still
known only after a complete response, so this is not an exact pre-request spending guarantee.

The SQLite adapter stores the bounded image with a SHA-256 integrity checksum and monotonic
revision. A checksum detects accidental corruption; it is not authentication against someone who
can rewrite the database. Images, prompts and tool results are plaintext local data. The checkpoint
API returns only metadata, a bounded summary and an unresolved operation, never the full image.
Images are capped at 4 MiB; normal request/output budgets usually constrain them more tightly.

## Operation journal and uncertainty

Before every model request and tool invocation, the harness synchronously commits an operation
intent. After the validated result and its events, it atomically marks the operation complete and
saves the next checkpoint. A save is forbidden while another operation remains in flight.
Operation identities cannot be reused within a run or any ancestor of its continuation chain.

| Interruption point | Recovery behavior |
| --- | --- |
| Before an operation intent | The latest committed boundary may continue after reconciliation and review. |
| After complete model response and checkpoint | Continue the already validated pending tool batch; do not request that model turn again. |
| After a completed tool and checkpoint | Retain that result and continue with the next tool or model turn. |
| During a journaled model/tool/startup operation (including tool-call approval), before completion commits | Retain `STARTED` uncertainty and refuse checkpoint continuation. |
| After the final response checkpoint, before terminal event | Finish locally from the complete image, with no new model request. |
| Cancellation requested or terminal run | Checkpoint continuation is refused. |
| Persistence or owned-resource cleanup cannot be confirmed | Pause and retain the workspace guard for inspection. |

This is a conservative **no automatic replay of uncertain operations** policy. SQLite cannot
atomically commit an external file change, process effect or provider request together with its
own rows. A command might finish just before the server dies but before its result commits; the
application cannot infer whether that effect occurred exactly once. Even a read or model request
with an unconfirmed outcome is not silently retried. Guard reconciliation releases ownership
after operator confirmation; it does not convert an uncertain result into a completed operation.

After inspecting an uncertain task, an operator may explicitly start a fresh task or retry with
awareness of existing effects. M5 does not provide manual fabrication of tool results, transactional
filesystem rollback, remote billing acknowledgments or automatic orphan adoption.

## Context compaction

`execvori.native-api.max-context-bytes` defaults to `262144` and must be between `1024` and
`max-request-bytes`. The harness measures the **encoded complete request**, including messages,
tool definitions and protocol fields, before recording a model intent or contacting the endpoint.
This is a byte budget, not an estimate of the provider's tokenizer or advertised context window.

When the request is too large, it compacts older **complete exchanges** locally. The original
system instructions and user prompt remain intact, as does the latest complete exchange. Tool
calls are never separated from their matching results. A bounded observation ledger retains
call IDs/names, argument/result hashes, success/error/exit/truncation metadata and short excerpts;
older summaries may be reduced to counts and a digest chain when necessary. Summaries are
explicitly untrusted conversation data, never new system instructions. The complete historical
events/artifacts remain in SQLite and are not pruned by compaction.

Compaction is lossy: a clipped excerpt or hash cannot reconstruct an entire file or command output.
The model is instructed to inspect current files when details matter. A resumed conversation also
receives a fixed reminder that the workspace may have changed. No semantic summarization request
or extra provider call is introduced. If the original prompt, schemas and retained latest exchange
cannot fit, the run fails explicitly before transmission. It does not silently truncate the task.

## Idempotent HTTP submissions

The following existing/new routes accept an optional `Idempotency-Key` header:

| Request | Logical key scope | Body |
| --- | --- | --- |
| `POST /api/v1/runs` | Start + session ID | `sessionId`, `prompt`, optional `scenario` |
| `POST /api/v1/runs/{id}/retry` | Fresh retry + source run ID | No required body |
| `POST /api/v1/runs/{id}/resume` | Continue + source run ID | `confirmWorkspaceReviewed: true` |

Keys contain 1–128 ASCII letters, digits or `._:-`. The same scope/key and canonical input returns
the same existing attempt, even after it completes or the server restarts. Reusing that key with
different input returns HTTP 409. Key assignment and run creation commit together; concurrent
requests cannot create multiple attempts for that key. Records are retained with the database,
without an automatic expiry that would allow an old request to become a new execution.

Without a key, start and fresh retry preserve their original create-new behavior. Checkpoint
continuation additionally enforces one child per source, even with different or missing keys.
CLI start/retry/resume accept `--idempotency-key KEY`; use the same value when checking an uncertain
submission. The CLI does not automatically retry POSTs.

The Web console creates a key before each logical submission and keeps that exact request in the
current tab's session storage until a definitive response. After a lost/ambiguous response or page
reload, **Check submission** explicitly resends the retained request/key. Other task-creating
actions remain disabled until it is resolved. A definite 4xx rejection clears it; network/5xx or
malformed success responses do not. Browser tab storage is local plaintext and includes the prompt.

## Persistence and observable events

Migration `V004__native_checkpoints.sql` adds checkpoint, operation, continuation, idempotency and pause
state. Existing V3 records/events are preserved. A database upgraded to this schema must not be
opened by an older binary; existing migration validation rejects unsupported future schemas.

The event vocabulary adds `CHECKPOINT_SAVED`, `OPERATION_STARTED`, `RUN_RESUMED` and
`CHECKPOINT_PAUSE_REQUESTED`. These are control-owned events committed with their associated
state; an adapter cannot inject them through its ordinary event callback. Native `MODEL_USAGE`
events after continuation retain cumulative turn/token values rather than restarting at one/zero.
Durable sequence IDs remain local to each attempt, so consumers follow the linked attempts and
deduplicate each stream by run ID and sequence.

See [M5 verification](verification/m5.md) for actual test outcomes and remaining acceptance limits.
The account-dependent M2/M3/M4 gates remain deferred; local fixtures do not satisfy them.

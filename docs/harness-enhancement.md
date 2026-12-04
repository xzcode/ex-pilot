# Harness enhancement: memory, context, plans and correction

M15 extends EX Pilot's local Agent workbench. Current application artifacts are
`0.17.0-SNAPSHOT`, Web/native packages are `0.17.0`, the database schema is 12, and the
release channel remains DEVELOPMENT. [M15 acceptance](verification/m15.md) records its
original delivery; [M16 acceptance](verification/m16.md) records the previous collaboration
delivery. Current UI/package checks and open gates are in [M17 verification](verification/m17.md).
The native runtime protocol is independently versioned 0.7.0.

## Project memory

Open **Harness** for the selected project to create, edit or delete named notes. Notes are
stored in the same local SQLite database as project history and survive application restart.
They can record design decisions, repository conventions or facts the operator wants to reuse.
Each project has its own catalog and revision. Changing a note requires the currently reviewed
revision; a conflict requires reloading and reviewing the latest values. An unknown mutation
outcome also requires a reload before further edits.

The catalog is paginated and has no fixed total-note limit. One note has a title of at most
160 UTF-16 code units and content of at most 8,192. A single task may explicitly select up to
16 notes; the full composed task and note context must fit 131,072 UTF-16 code units and the
selected adapter's actual encoded request limits. These are per-request payload budgets.

The application does not silently extract or save memories from conversations. Select the
notes needed for a task, enter the task and review the complete composed context before starting.
The preview identifies the project, session, immutable runtime, catalog revision, selected note
revisions, exact text, UTF-8 byte length and SHA-256. Editing the task, selection or session
invalidates the browser's review. A later catalog change is checked again during admission.

Notes are reference data, not tool permissions. They cannot authorize a workspace, change a
template's approval policy, override team governance or enable a remote/engineering execution.
The local administrator manages memory. Remote human and Worker listeners expose no memory
administration route. The new reviewed-input entry point supports independent local sessions
using native, Codex, Claude Code or OpenCode adapters and the offline demonstration runtime;
workflow-owned, remote and engineering sessions retain their own admission paths.

### Frozen input and reliable submission

Run creation and its selected-note snapshot commit in one transaction. The run retains the exact
reviewed text even if a note is edited or deleted later. Deleting a current note therefore does
not erase its already-recorded copies in historical runs, backups or provider requests.

Every reviewed submission has an idempotency key. If a response is lost, recovery uses the same
key and exact original request to find the committed run. The existing receipt is checked before
the current catalog or provider availability, so a later note deletion cannot turn a replay
into another run. Reusing the key with changed task/selection/revision/hash is a conflict.
The browser stores the pending request's task, selected IDs, revisions, hash and key for recovery;
it does not persist memory bodies or the composed context in browser storage.

The run details expose its frozen context receipt and original user task. An explicit retry or
checkpoint continuation carries the frozen note snapshot; it does not reread the current catalog.
M14's reviewed follow-up continues to carry the recorded source conversation into a new turn,
without silently adding new notes. The existing source lineage, approvals and workspace guards
remain effective.

## Context management

Before each native model request, the harness computes the size of the exact encoded JSON it
will send, including system text, selected context, schemas and completion settings. The run
panel displays request bytes, context/request ceilings, retained messages, reported usage and
compaction counts. Each budget artifact is a snapshot before that request; its usage counters do
not include the response that follows. The existing usage panel reports final observed totals.
This byte calculation is not a tokenizer estimate or a provider billing limit.

The native harness preserves the original composed task, applicable repository/skill sources,
the current task plan and the latest complete model/tool exchange. Older complete exchanges may
be summarized into bounded observations with hashes. At high context pressure it can compact
early, aiming for headroom below the hard context limit. An irreducible prompt or schema set
that still exceeds the hard limit is refused before the next model request. A soft headroom
target does not itself make an otherwise valid request fail.

Compaction does not reset model turns, tool calls, output limits, reported token totals, correction
allowance or active execution time. Compacted excerpts are untrusted observations. Detailed older
contents remain in durable run history; the model must inspect current files when needed.

## Task plans

The native model can call the internal `update_plan` tool with a revision and a bounded list of
steps. Each step has an ID, a title and one of `PENDING`, `IN_PROGRESS`, `COMPLETED` or `BLOCKED`.
At most one step is in progress at a time. A stale revision or invalid plan is rejected.
The plan supports up to 32 steps per update, with IDs up to 64 and titles up to 256 characters.

The plan is checkpointed and displayed in run details. Updating a plan records progress metadata;
it does not run a command, mutate a workspace or grant approval. Plan completion is explicitly
**model-reported progress**, and is separate from independently verified tests or milestone
acceptance. The plan survives context compaction and an eligible checkpoint continuation.

## Bounded automatic correction

After a complete, usage-validated model response, the harness can return a confirmed tool error
or a pure argument-preflight rejection as structured feedback and let the model propose a new
call. Preflight feedback says the rejected call was not executed. No tool from an invalid batch
runs before the batch is admitted.

The correction allowance is three opportunities for one checkpoint lineage. The counter and
failure fingerprints survive continuation. The panel records attempts, remaining allowance,
the last affected tool and a stop reason. A repeated identical confirmed failure stops instead
of looping. Different corrected calls still use the normal tool, workspace, approval and run
budgets. A model may rerun an operator-approved named test after changing the relevant code;
each new command invocation requires its own approval.

A denied request cannot gain authority through correction or simply ask again with another call
ID. Unknown tool names, malformed JSON, incomplete model streams, unconfirmed operation outcomes,
cancellation and uncertain cleanup retain their existing failure/recovery rules. An HTTP timeout
or lost tool result never means that replaying the operation is safe. No external effect is
automatically retried on the assumption that it failed.

## Checkpoints, upgrades and backup

New native images use `execvori-native-v3`. They retain the plan, correction allowance, refusal
fingerprints and receipts for confirmed unexecuted calls as well as the earlier context and
budget state. The binding includes the exact runtime policy, tools, source identities and
workspace identity. An earlier v1/v2 native checkpoint remains historical evidence and is
explicitly incompatible with this runtime; no silent conversion or automatic replay is performed.
Finish or safely retire older pending work before changing the installed runtime. An unresolved
operation or retained workspace guard still requires the existing explicit reconciliation process.

Schema 11 adds project notes and frozen run-context snapshots, preserving earlier history.
Startup creates the established verified pre-migration backup before upgrading a nonempty older
database. Memory and snapshots are local plaintext project data under the database's existing
file protections; provider credentials continue to use M14's separate encrypted configuration.
An offline database backup includes memory but does not include the workbench key/configuration
files. Follow the [data protection](product-quality.md) and
[workbench backup](agent-workbench.md#configuration-and-backup) procedures together.

## Evidence and platform coverage

The new local API is under `/api/v1/harness`: project memory CRUD/pagination, session context
preview/submission and per-run frozen context receipts. Mutations accept only their documented
fields and retain the existing browser origin/capability boundary.

Native observability uses version-1 JSON artifacts with provenance `native-harness`:

| Artifact | Recorded evidence |
| --- | --- |
| `native-context-budget.json` | Exact request bytes, hard limits, compaction counters, retained messages and reported usage |
| `native-task-plan.json` | Plan revision, steps and explicit model-reported status |
| `native-correction.json` | Correction opportunities used/remaining, last tool and stop reason |

The packaged gate is `python3 scripts/m15-smoke.py`; native packaging runs it again with
`--resources apps/desktop/src-tauri/resources` and the bundled Java runtime. The portable groups
exercise real memory CRUD, exact review, durable admission, deleted-note history and JVM restart.
The supported Linux native profile additionally executes planning, a schema correction, an
approved file read, actual request-byte accounting, repeated-error stopping and refusal protection.
Browser tests use the real local application and inspect desktop/mobile flows and lost-response
recovery. Existing unsupported native Windows/macOS cases stay explicitly `NOT_RUN`; their
portable memory and actual desktop lifecycle gates still execute.

Loopback model fixtures verify control and execution behavior. Live-provider quality, external
provider threads, signatures/notarization, automatic updates and public distribution remain
separate acceptance gates.

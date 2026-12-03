# Local multi-agent workflows (M7)

M16 extends this manual DAG foundation with reviewed model-generated plans, dynamic assignment,
explicit node takeover and local Git integration. See the [collaboration guide](agent-collaboration.md).
The M7-specific limits described below identify the original profile; current replacement and
integration operations use the separate M16 APIs and preserve the same ownership boundaries.

M7 coordinates existing runtime sessions through a durable dependency graph. Each task gets its
own authorized managed Git worktree and immutable run. The scheduler applies both the server-wide
worker limit and the workflow's concurrency limit. Existing tool approvals, event replay, budgets,
provider restrictions and workspace guards continue to apply to every task.

This is local scheduling. Remote worker enrollment belongs to M8. Dependencies establish execution
order; they do not copy source, transfer another agent's conversation, apply patches, merge branches
or authorize tools. Inspect each predecessor's retained artifacts and explicitly integrate branches
in a separate checkout when the task requires their combined code. Test that integration independently.

## Create and follow a task group

1. Register and authorize the source Git project.
2. Use **New worktree** to create a separate branch and checkout for each task, all at the same
   exact base commit. Each worktree has its own project/session and needs its own execution grant.
3. In the parent project's multi-agent panel, name the group, select its concurrency and add tasks.
   Each task has a stable key, worktree/session, prompt and optional prerequisite keys.
4. Choose **Create and run**. Open a task to use the existing run view for approvals, events,
   tool output and artifacts. Return to the group to see its overall progress.
5. Once every task has ended and all owned processes have stopped, capture verification evidence.
   Inspect the file overlaps and actual command/tool records before integrating results.

Every task must use a distinct READY managed worktree under the selected source project. Submission
and dispatch both verify the canonical path, independent grant, repository identity, clean index and
worktree, recorded branch and exact base commit. Untracked and ignored files also make a starting
checkout dirty. Paths cannot overlap as parent/child directories. A task's runtime must be available
and support its checkout; M7 does not change a provider's existing filesystem restrictions.

For example, the existing Claude file profile refuses linked worktrees. It therefore cannot run in
this managed-worktree workflow profile. The portable stub exercises scheduling without executing a
model. The full native file harness remains available only on the already verified secure-directory
filesystem profile. Unsupported platforms/providers remain explicitly unavailable.

## Dependency and ownership rules

All nodes, runs, dependencies and an optional submission key are committed in one SQLite transaction.
An invalid graph leaves no partially created runs. Duplicate keys/sessions, missing dependencies,
self-dependencies and cycles are rejected. A workflow has 1–128 nodes, a concurrency setting of
1–256, and the HTTP request retains the existing 64 KiB encoded-body limit. The effective concurrency
is also bounded by `execvori.execution.max-concurrency` (default 4).

The queue filters dependencies before applying its batch limit. Claiming a run repeats the checks
inside the storage transaction. A node is eligible only when every dependency has succeeded and
the graph has capacity. `RUNNING`, `WAITING_APPROVAL` and `RECOVERING` occupy a graph slot. Global
worker slots remain occupied until the worker actually exits, even if its terminal event is already
visible. A dependent node also waits for its successful predecessor to finish owned cleanup. One paused, failed or canceled node freezes further dispatch in that graph; already running
siblings retain their own lifecycle and can be canceled through the group controls.

An active graph reserves all its node workspaces, including nodes that have already finished while
another node is still queued or running. Starting another ordinary run or graph cannot bypass this
reservation. Workflow sessions remain attached to their recorded tasks. For later independent work,
create a new session after the graph has stopped. All canonical workspace exclusivity rules also
apply to ordinary sessions that refer to the same directory through a different project record.

| Workflow state | Meaning and next action |
| --- | --- |
| `RUNNING` | At least one task is queued/active and the graph can dispatch eligible nodes |
| `PAUSED` | An attempt has an uncertain or explicitly paused outcome; inspect ownership and reconcile stopped processes |
| `FAILED` | A task failed or was individually canceled; descendants remain unstarted; cancel the graph to clear blocked queued tasks |
| `CANCELING` | Cancellation was durably requested; owned cleanup or paused-guard reconciliation is still outstanding |
| `CANCELED` | Graph cancellation completed; original successful/failed node outcomes remain unchanged |
| `REVIEW_REQUIRED` | All tasks succeeded; review actual changes and independent verification before using their combined result |

`REVIEW_REQUIRED` deliberately remains a review state after a report is captured. Runtime success
means that the adapter completed its execution contract, not that the produced code is correct or
that independent tests passed. M7 has no automatic merge, integration certification or implicit
approval of a conflict winner.

## Cancellation, crashes and retries

Whole-graph cancellation first freezes dispatch and cancels all still-queued nodes in one durable
transaction. It then requests cleanup of active attempts. Completed run states are immutable.
Unconfirmed cleanup preserves the workspace guard, so the graph can remain `CANCELING`. After
verifying that the old process and its tools have stopped, reconcile the matching guard, then run
`workflows cancel WORKFLOW_UUID` again or select **Cancel workflow / 取消工作流** in the console.
Reconciliation alone does not finalize the graph; the repeated cancellation resolves its retained
paused nodes without replaying their work.

After process loss, started attempts become `PAUSED`, their guards are retained, and their dependencies
are not released. Completed attempts, event IDs, report versions and submission keys survive restart.
The scheduler never replays a started operation or resets a native budget to continue the graph.

The M7 profile does not implement replacement node attempts. Ordinary run retry/checkpoint-resume
endpoints explicitly refuse graph nodes so they cannot create an untracked attempt outside the
dependency/concurrency rules. Existing checkpoint and operation evidence remains inspectable. To
try again, inspect effects, reconcile retained guards, cancel the old graph, prepare clean worktrees
and submit a new graph. A new graph is a new attempt and can repeat effects; it is not continuation.
Independent M5/M6 run continuation remains supported with its original checks.

## Captured evidence and conflict review

Capture requires every node to be terminal, the parent and every node to remain independently
authorized, matching managed-worktree identities, no active or unfinished local work, and no retained
workspace guard. Capture uses the same dispatch/submission/authorization gate as execution, then
rechecks those identities. Each checkout is observed twice and a changed observation refuses the
entire new report. External programs can still edit files; this is not an atomic filesystem snapshot
or an OS sandbox.

The report records:

- Workflow/node/session/run IDs, dependencies, runtime, execution state, branch, exact base and HEAD.
- Actual changed committed, staged, unstaged and non-ignored untracked paths relative to that base,
  including binary-file hashes, deletions and the old/new sides of a rename.
- SHA-256 digests of observed files, Git status/index metadata and each complete snapshot. Symlinks
  are hashed as link text without reading their targets. Unsafe parent traversal and submodules
  are explicitly refused by this first profile.
- Conservative equal-path and file/directory-overlap pairs across tasks. Identical file content
  can still need review; an overlap is not a claim that Git's merge algorithm would fail. No overlap
  also does not prove semantic compatibility. Matching normalizes Unicode to NFC and conservatively
  folds case when a checkout reports `core.ignorecase=true`.
- Retained artifact IDs, content digests, sizes, provenance and truncation flags; actual committed
  tool events with source, sequence, exit code when reported, output digest and truncation. The full
  original tool output stays available in the node's event stream. Model prose is not counted as
  independent verification.

Ignored generated files are inventoried separately. Their contents and overlap effects are not part
of integration evidence. The capture profile is bounded: 4 MiB per Git command output, 4,096 changed
paths and ignored paths per checkout, 32 MiB per hashed file, 128 MiB hashed file bytes per checkout,
20,000 inspected run events per node, 32,768 changed paths across the graph, 4,096 overlap pairs and a 2 MiB final report. Exceeding a bound
refuses the new capture rather than returning an apparently complete truncated report. Effective
Git filters, incomplete Git operations, partial-clone settings and unsupported index/path states
also refuse capture instead of executing repository programs or changing their semantics.

Reports are checksummed, append-only historical versions. Reading evidence or its history does not
inspect a workspace or start Git/model processes. A later edit cannot retroactively change a saved
report. Capture a new version after edits and compare the timestamp and SHA-256.

## HTTP contract

All routes use the existing loopback-only service. Browser mutations require the same-origin
capability; the CLI uses the same control service. Unknown workflow fields and mistyped JSON values
are rejected instead of silently coercing them.

| Endpoint | Request/result |
| --- | --- |
| `POST /api/v1/workflows` | Create and queue a graph; optional `Idempotency-Key`; body below |
| `GET /api/v1/workflows?projectId=UUID&limit=100&offset=0` | Newest-first graph snapshots for the parent project |
| `GET /api/v1/workflows/{id}` | Workflow and current node states |
| `POST /api/v1/workflows/{id}/cancel` | Freeze and cancel the complete graph |
| `POST /api/v1/workflows/{id}/evidence` | Capture and persist actual Git/run evidence after work has stopped |
| `GET /api/v1/workflows/{id}/evidence` | Latest `{workflowId,content,sha256,createdAt}`, or JSON `null` |
| `GET /api/v1/workflows/{id}/evidence/content` | Exact retained UTF-8 report text, or 404 before capture |
| `GET /api/v1/workflows/{id}/evidence/history?limit=100&offset=0` | Newest-first retained captures |

Example `plan.json` (replace every uppercase UUID placeholder with an existing returned ID):

```json
{
  "projectId": "PARENT_PROJECT_UUID",
  "name": "Feature work and review",
  "maxConcurrency": 2,
  "nodes": [
    {"key": "api", "sessionId": "API_SESSION_UUID", "prompt": "Implement the API change in this checkout.", "dependsOn": []},
    {"key": "ui", "sessionId": "UI_SESSION_UUID", "prompt": "Implement the UI change in this checkout.", "dependsOn": []},
    {"key": "check", "sessionId": "CHECK_SESSION_UUID", "prompt": "Run the assigned checks in this independent checkout.", "dependsOn": ["api", "ui"]}
  ]
}
```

This example expresses ordering. The `check` checkout still contains its own base until the operator
explicitly integrates other results; its checks do not validate a merged API/UI result automatically.
Production runtime tasks use `scenario: "normal"` (the default). `approval` and `wait` are offline
stub scenarios for orchestration checks.

## CLI contract

```bash
java -jar execvori-cli/target/execvori-cli-0.16.0-SNAPSHOT.jar workflows create \
  --file plan.json --idempotency-key feature-team-1
java -jar execvori-cli/target/execvori-cli-0.16.0-SNAPSHOT.jar workflows list --project PARENT_PROJECT_UUID
java -jar execvori-cli/target/execvori-cli-0.16.0-SNAPSHOT.jar workflows show WORKFLOW_UUID
java -jar execvori-cli/target/execvori-cli-0.16.0-SNAPSHOT.jar workflows capture WORKFLOW_UUID
java -jar execvori-cli/target/execvori-cli-0.16.0-SNAPSHOT.jar workflows report WORKFLOW_UUID
java -jar execvori-cli/target/execvori-cli-0.16.0-SNAPSHOT.jar workflows history WORKFLOW_UUID
java -jar execvori-cli/target/execvori-cli-0.16.0-SNAPSHOT.jar workflows cancel WORKFLOW_UUID
```

CLI creation requires an explicit submission key and a valid UTF-8 file of at most 64 KiB. If the
response is lost, repeat the exact body with the same key. The same key/body retrieves the original
graph even after restart; the same key with different content conflicts. Keys are scoped to the
parent project. The Web panel retains uncertain submissions and offers explicit recovery with the
original key; it does not automatically replay provider work.

The CLI waits up to 150 seconds for evidence capture, allowing the server's bounded 120-second
double-observation budget to finish. Other ordinary CLI requests retain their 30-second deadline.

## Verification and compatibility

`python3 scripts/m7-smoke.py` exercises actual Git repositories/worktrees, SQLite transactions,
HTTP/CLI, approval concurrency, dependencies, report history, cancellation and forced JVM loss.
On the supported native profile it also runs real approved file tools and verifier processes in
three independent worktrees using a deterministic numeric-loopback model. On unsupported platforms
that native section verifies explicit unavailability while the portable graph/Git checks still run.
No real provider is called. See [M7 evidence](verification/m7.md) for exact observed results.

Migration V005 adds the graph, nodes, dependencies, submission identities and report history. It
does not rewrite prior run events or checkpoints. Older binaries do not understand the scheduling
constraints; downgrade of a database containing M7 graphs is unsupported. The application/package
versions are `0.16.0-SNAPSHOT` / `0.16.0`, and the native runtime profile remains `0.7.0`.

# Agent collaboration: plans, assignment, takeover and integration

M16 extends the local [multi-agent workflow](multi-agent.md) foundation. The current application
is `0.17.0-SNAPSHOT`, Web/native packages are `0.17.0`, and the database is schema 12. The channel
remains DEVELOPMENT. The native runtime protocol remains 0.7.0 with current checkpoint v3;
historical development-format compatibility is outside this milestone's scope.

## From an objective to a reviewed graph

Open **Collaboration** for the parent project. Select a configured planner session, write the
objective and select the worker sessions eligible to receive tasks. A planner is an ordinary
local Agent run: its configured model, workspace grant, approval policy, team restrictions and
reported usage apply normally. A planning prompt does not create new execution permissions.

The planner returns a JSON object containing a name and task nodes. Each node has a stable
`key`, a complete `prompt` and a `dependsOn` list. The server accepts the completed run's actual
text-delta output, validates the full document and graph, and allocates nodes among the selected
eligible sessions. A model cannot name authoritative sessions, select arbitrary directories or
grant access through its output. A malformed, cyclic or oversized plan requires a corrected
planning run; it is not silently interpreted as executable prose. The graph permits 1–128 nodes;
the exact compact UTF-8 submission must fit 60,000 bytes within the existing HTTP transport budget.
An oversized review is refused before starting any workers, with a request for a shorter plan.

Each worker needs its own independently authorized managed worktree at the same parent repository
and base commit. Candidates must be idle, clean, available and admissible under current team
policy. The allocator uses the operator-selected pool and current runtime load to choose distinct
sessions. The review displays each assignment, its runtime and the reason for that choice. It
does not claim to predict model quality or provider availability beyond the observed readiness.

Review the complete task text, dependencies, assignments and concurrency before starting. The
review binds the planner run, its text SHA-256 and the exact assigned graph. Changing the selected
pool, task name or concurrency requires a new review. Starting commits the workflow, initial node
attempts, source receipt and submission identity together. A lost HTTP response can be recovered
with the original request and key, without creating a second graph.

The graph uses M7's durable scheduler. Dependencies order execution, and both selection and claim
enforce prerequisites and concurrency. A completed dependency does not copy its files or private
conversation into another worktree. A graph whose current attempts all succeed remains subject
to review; model completion alone is not independent verification of the result.

## Reassigning a queued node

Select the node and an unused eligible target session, then give the reason for reassignment.
The request identifies the exact current run being replaced. The server cancels the untouched
queued attempt and installs its replacement atomically. A concurrently started or replaced node
causes a conflict, requiring a fresh review.

The replacement keeps the same node key, task and dependencies. It receives a new run in the new
session/worktree, linked to the previous run. All other nodes retain their identities and history.
This is an explicit operator action; ordinary runtime load changes do not move work already
started in a different workspace.

## Taking over a stopped failure

A FAILED or CANCELED current attempt can be replaced after its runtime has stopped and no guard
or unresolved operation remains. Choose a fresh eligible managed worktree and session and review
the replacement reason. The scheduler keeps dependent work blocked until the replacement actually
succeeds. The old files and failed-run evidence remain available for inspection.

A PAUSED attempt, unknown cleanup or uncertain external effect cannot be replaced automatically.
Use the existing recovery process to establish what happened and safely retire the stopped work
before requesting another attempt. A fresh worktree is not proof that an earlier effect stopped.

Every attempt remains associated with the workflow. Generic run retry or checkpoint resume cannot
bypass the graph by addressing an older run. Historical sessions remain workflow-owned, and an
unfinished graph continues reserving its earlier workspaces. The attempt history is paginated;
manual, separately reviewed replacements do not have an arbitrary lifetime-count ceiling.

## Reviewing a local Git integration

After the current nodes succeed and stop, select a separate, idle and independently authorized
target managed worktree. It must belong to the same parent repository and be clean. An integration
preview binds that target's identity and HEAD, every current node attempt, source HEADs and the
actual source file changes.

Workers commonly leave useful edits uncommitted. The preview includes eligible tracked edits,
deletions and nonignored untracked files by constructing a private Git index and snapshot commit.
It does not modify a worker's real index, worktree files, branch or HEAD. Existing Git policy
checks still apply, including unsupported hooks or checkout filters.

Git computes the actual sequential merge result in dependency order. The review shows source
snapshots, resulting commit identities and actual conflict paths. Conflicts prevent application.
This is stronger evidence of mergeability than comparing changed path names, while still saying
nothing by itself about compilation, tests or the semantic correctness of the combined code.

Apply only after reviewing the preview. The server rechecks the exact source and target inputs.
Any changed file, branch, current attempt or target HEAD invalidates the old review. A durable
APPLYING intent and target reservation precede the filesystem/Git effects. The operation materializes
the reviewed tree and updates the target branch with the reviewed old HEAD as a compare-and-set
condition. It never pushes a branch or silently retries a changed integration.

After application, inspect the target and run the relevant independent checks. A local APPLIED
receipt establishes the observed Git integration outcome, not a test result or permission to
publish. The original worker workspaces remain intact.

## Interrupted integration

If Git execution, cleanup or publication has an uncertain outcome, the integration retains
RECOVERY_REQUIRED and reserves its target workspace. Restart does not replay or reset the action.
The local operator must inspect the actual target, confirm owned processes have stopped and
record the review notes. Reconciliation records the observed target HEAD, branch and status digest,
then retires the attempt as RETIRED. It preserves the actual files and does not certify APPLIED,
reset the target or repeat the original action. A divergent target needs investigation before
that explicit confirmation.

The reservation participates in ordinary execution admission and workflow operations. Creating a
new session or using another project alias must not let execution overlap an unresolved integration.

## Persistence and boundaries

The local database stores plan provenance, append-only node attempts and integration receipts.
Current-version application restart preserves these records and their idempotency identities.
Saved provider configuration and approval policies retain the [workbench](agent-workbench.md)
credential and immutable-binding rules. Collaboration does not add remote-device administration,
remote Worker DAG scheduling or automatic replay of uncertain operations.

[M16 verification](verification/m16.md) records the exact implementation source, executed checks,
platform limitations and package evidence for that delivery. Current UI/package checks are tracked
separately in [M17 verification](verification/m17.md). Loopback model/protocol fixtures exercise orchestration;
fixture-authored Git changes exercise integration. They do not establish real-provider quality or
user-machine acceptance. The existing real-provider account gates remain separately deferred.

# Managed Git worktrees

The local control service can create a linked checkout, register a separate project and bind
an initial session to that project. Each checkout has its own execution authorization and run
history. Creation does **not** grant a provider permission to use the new directory. After
creation, select the child project and explicitly confirm its exact canonical path before
external execution.

An existing authorized source repository and an accessible Git installation are required.
The destination must be a new absolute directory with an existing canonical parent, outside
the source checkout and all other authorized or managed workspaces. A new branch is created
from a resolved commit; existing branch names, unborn HEADs and occupied destinations are
refused. There is no fetch, branch switch, forced checkout or implicit merge.

## HTTP API

All routes use the existing loopback and browser mutation boundary.

| Method and route | Request / result |
| --- | --- |
| `GET /api/v1/projects/{parent}/worktrees` | Existing read-only Git inventory; requires the source grant |
| `GET /api/v1/projects/{parent}/managed-worktrees?limit=100&offset=0` | Paginated durable lifecycle metadata, including removed history; registration alone permits reading this stored metadata |
| `POST /api/v1/projects/{parent}/managed-worktrees` | `{ "name": "Feature", "workspace": "/absolute/new-checkout", "branch": "feature/name", "baseRef": "HEAD", "runtimeId": "stub" }`; `baseRef` and `runtimeId` are optional |
| `POST /api/v1/projects/{parent}/managed-worktrees/{id}/remove` | `{ "confirmedWorkspace": "/absolute/new-checkout" }`; removes only a clean, owned checkout |
| `POST /api/v1/projects/{parent}/managed-worktrees/{id}/reconcile` | `{ "confirmedWorkspace": "/absolute/new-checkout", "confirmedStopped": true }`; explicit recovery after checking that the prior Git operation and child processes have stopped |

A managed-worktree result contains `id`, `parentProjectId`, `projectId`, `sessionId`,
`workspace`, `branch`, `baseCommit`, `commonDirectory`, `state`, nullable `problem`,
`createdAt` and `updatedAt`. `projectId` identifies the new project; `sessionId` identifies its
initial session. Normal project/session/run APIs operate on these IDs. Page size is bounded
per request; there is no lifetime worktree or project count cap.

## Ownership and cleanup

The store commits the creation intent, child project and initial session together before Git
changes the filesystem. Git creates a locked worktree with the durable UUID in the lock reason.
An additional ownership marker inside Git's worktree administration directory preserves proof
of ownership across an interrupted unlock/removal. These are Git metadata, outside the tracked
checkout. The public `locked` inventory flag therefore includes EX Pilot's managed lock.

Before cleanup, EX Pilot verifies the canonical checkout path, recorded repository metadata
directory, branch association, Git pointer/backlink and ownership markers. It refuses moved or
replaced directories, changed ownership locks and unmanaged checkouts. The source and child
projects must have no queued, running, waiting or paused attempts, no active workers and no
retained workspace guard. Managed child worktrees must be removed before their managed source.

Cleanup refuses tracked modifications, untracked files, **ignored files** and Git index
`assume-unchanged` / `skip-worktree` flags. Git performs its own final non-forced cleanliness and
submodule checks. The child execution grant is revoked transactionally before removal starts.
The branch, commits, project, sessions and committed run history remain available afterward.
There is no force-delete or discard-changes option. A refusal before filesystem mutation leaves
the record `READY`, so the operator can resolve the conflict and retry.

Local Git operations use direct argument vectors, bounded output and a bounded deadline.
Repository-redirection environment variables are excluded; inherited authentication and trust
settings such as `safe.directory` remain in effect. Configured checkout smudge/process filters
and active executable hooks are refused before creation: use your own Git client for those
repositories. Their policies are neither executed nor silently bypassed. Default `.sample`
hooks are inactive. Actual managed commands use an empty hooks directory after that check to
prevent newly introduced hook execution, disable the optional fsmonitor accelerator and do
not recurse into submodules. Stored Git configuration is unchanged.

## Interrupted operations

| State | Meaning |
| --- | --- |
| `CREATING` | Durable creation intent exists; Git completion has not been committed |
| `READY` | The managed checkout and associated project/session are ready for explicit authorization |
| `REMOVING` | Cleanup intent exists and the child grant has been revoked |
| `REMOVED` | Checkout removal or verified absence is recorded; history and branch remain |
| `RECOVERY_REQUIRED` | A filesystem mutation failed or the process stopped during creation/removal |

On restart, unfinished creation/removal becomes `RECOVERY_REQUIRED`; it is never replayed
automatically. The affected child cannot receive a grant or start runs. After inspecting local
processes, confirm that the interrupted Git operation and its children have stopped and submit
the exact path plus `confirmedStopped: true`. Git operation PIDs are not persisted in this
milestone, so this is an explicit operator check, not an automatic process-liveness claim.

Reconciliation returns to `READY` only if the directory is still the owned, clean checkout. If
both the directory and its Git worktree registration are absent, it records `REMOVED`. A
preserved ownership marker can restore the managed Git lock after an interrupted unlock.
Reconciliation does not reset files, delete branches, clear execution guards, or restore the
execution grant. Dirty, moved or ambiguous state requires manual inspection in the Git client.

## Verification

`ManagedWorktreeLifecycleTest` uses real Git repositories and SQLite to exercise creation,
separate session association, explicit grants, branch/history retention, dirty/ignored/index
flag refusals, branch/path/filter/hook/ownership conflicts, restart reconciliation, retained
execution guards and concurrent authorization changes. `ManagedWorktreeApiTest` exercises the
actual HTTP listener, request validation, explicit stopped-process confirmation, conflict
responses and pagination. These tests invoke no model and use disposable repositories.

Run the backend gates with JDK 21:

```bash
./mvnw -B -ntp -pl execvori-storage -am test
./mvnw -B -ntp -pl execvori-server -am -Dtest=ManagedWorktreeApiTest -Dsurefire.failIfNoSpecifiedTests=false test
```

Browser acceptance additionally covers creation, selecting the associated project/session,
granting the new checkout, reloading retained history, rejecting dirty cleanup and preserving
branch/history after clean removal. The milestone verification record reports final results.

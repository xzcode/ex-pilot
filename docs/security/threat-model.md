# Local execution threat model: M1

## Supported deployment and stored assets

M1 is a single-user local service with one owning server process for each SQLite database. CLI persistent commands connect over loopback HTTP. Stub scenarios exercise scheduling, approval and cancellation without a model, shell or project-file access.

The persistent assets now include project names, local workspace paths, prompts, sessions, run state, approval decisions and event history. **SQLite contents are plaintext.** The application does not provide a credential store or database encryption. Local OS account and filesystem permissions remain the boundary for stored data.

## Controls and their limits

| Boundary or risk | Implemented control | Remaining limit |
| --- | --- | --- |
| Unauthenticated network API | Loopback-only bind; separate management port rejected | Local software can call it; tunnels/proxies can expose it |
| Browser-origin mutations | Reject unsafe methods with `Origin`; JSON required for creation/decisions | Header checks do not establish identity or prevent malicious local clients |
| Oversized input/workload | Request/prompt/page bounds and configurable active-run concurrency | No hostile multi-user rate limiting or tenancy system |
| Competing schedulers for one DB | File lock enforces one owning Execvori process | It is not a distributed lease or a guard against unrelated SQLite editors |
| Partial state/event updates | Transactional state changes and event appends before publication | Disk, OS and storage failures remain possible; tests are not a hardware-durability proof |
| Lost SSE connection | Durable sequence/ID and cursor-based replay | Clients must manage their processed cursor; network delivery is not exactly once |
| Repeating work after interruption | Pause in-flight runs, expire pending approvals and require explicit retry | No provider checkpoint recovery or side-effect reconciliation exists yet |
| Reusing stale decisions | Approval state validated transactionally; conflicting decisions or expired requests are rejected | Identical decisions are idempotent; fixture approval does not authorize a future shell or provider tool |
| Local data disclosure | No prompt echo from the stub; safe HTTP storage errors | Prompts and paths are persisted and readable by authorized local processes |
| Terminal result mutation | Checked transitions; new ID for retry | Direct external database edits are unsupported |

The actual acceptance evidence is in [M1 verification](../verification/m1.md). These controls are not a security certification or OS sandbox.

## SQLite operating boundary

Store the database on local disk. SQLite WAL requires processes to share local state and does not support network filesystems in this deployment. Its `-wal` file can contain committed transactions; preserve the database and sidecars together after a crash and let SQLite recover them. See [SQLite's WAL documentation](https://www.sqlite.org/wal.html).

The ownership lock and WAL solve different problems: the lock prevents multiple Execvori schedulers from claiming the same tasks; SQLite transactions protect committed records. Neither encrypts contents. Do not copy only a live main database file or delete sidecar files as a repair procedure. No automated backup/retention system is included in M1.

## Local trust and explicit exclusions

Loopback binding is not authentication. Any local process able to reach the listener can create/read runs and decide fixture approvals. M1 does not distinguish separate OS users through an application login or provide team isolation. Do not expose the server through a reverse proxy, tunnel or public container port.

No API key, provider subscription, shell, arbitrary network tool, project-file editing or remote worker is implemented. The registered workspace path is project metadata, not permission to execute within that directory. M1 writes its configured database, not the user's project files.

The `approval` and `wait` scenarios are control-plane fixtures. Their behavior must not be presented as permission enforcement for an integrated runtime. The stub's capability declaration continues to describe only the adapter's actual implementation.

## Requirements before real tools or remote access

Introduce scoped tool/workspace grants, input validation, resource limits, explicit isolation and a concrete approval policy before allowing shell or filesystem effects. Resolve authorized paths carefully, including symlinks and races. A Git worktree separates changes, not host privileges or secrets.

Repository content, model output, tool responses and adapter logs are untrusted input. They must not override authorization. Secret storage and redaction need their own design before accepting provider credentials; plaintext prompt/history tables are unsuitable for that purpose.

External actions with uncertain effects after failure require reconciliation before replay. The M1 explicit-retry mechanism records a new attempt; it does not by itself make deployments, pushes or destructive commands safe to repeat.

Remote or browser clients need authentication, transport protection, origin/CSRF policy and credential revocation. Remote workers also need enrollment, leases and reconnect semantics. Revisit this threat model when those boundaries are introduced and retain clear distinctions between implemented protections and future work.

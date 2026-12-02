# ADR 0007: A separate authenticated Worker channel

Status: accepted for the M8 implementation candidate, 2026-12-01.

## Context

The controller's loopback HTTP API trusts local native callers. Exposing it would grant project,
approval and workspace-management authority to remote callers. M7's scheduler also assumes local
canonical paths, process identities and Git worktrees; inserting network calls cannot preserve
those assumptions automatically.

## Decision

Keep management loopback-only. Add a default-off dedicated TLS listener that accepts only Worker
enrollment, hello, poll, heartbeat and evidence frames. Use short-lived, single-enrollment tokens;
Workers generate and privately persist their independent credential before enrolling. Store only
credential/token hashes on the controller. Pin the reviewed server certificate and retain the
controller origin/pin in Worker state so old credentials cannot move to another destination.

Run the Worker from the same server JAR in a separate outbound-only process with its own SQLite
store and immutable operator configuration. A request selects a configured workspace alias and
profile; it cannot choose a path, executable, model destination or environment. Provider credentials
remain on that host. The first profile supports `stub` and the existing Linux `native-api` tool
boundary. Configured host commands keep their explicit per-call approval and host authority.

Integrate `RemoteRuntime` with the existing controller scheduler. Its local project is an explicitly
authorized scope anchor, with an independently reviewed Worker binding. The same controller Run,
session and concurrency slot remain owned until final cleanup. One unresolved lease occupies one
Worker; the attempt is never reassigned after uncertainty. Local M7 DAGs reject remote sessions.

Commit each ordered frame before ACK. Exact retransmission returns the same acknowledgment;
contradictory content or sequence freezes an unfinished lease. Approval requests use the existing
ApprovalHandler. A Worker may not send control-plane state transitions or local process-ID events.
Final cleanup evidence, current identity/boot/cancellation checks, the controller terminal event
and the processed cursor are validated/committed at the storage boundary.

Worker execution has a private durable intent and a fixed idempotency identity before dispatch.
Restart cancels earlier queued local requests and pauses started requests. A missing journal Run
pointer is recovered from that durable identity without executing anything. A same-user host
registry combines stable OS locks with a retained active-lease record, so an alternate Worker
state directory cannot take over an unresolved overlapping workspace after process loss.

## Consequences

Disconnected Workers use a monotonic lease watchdog to stop new work and request cleanup. Expiry,
revocation and fencing prevent stale evidence from changing the controller, but do not remotely
prove that all host side effects stopped. Recovery therefore explicitly inspects/reconciles the
Worker host and then the controller. It does not replay an attempt or provide remote checkpoint
continuation. Workspaces and source are not automatically synchronized or integrated.

The remote protocol authenticates a trusted operator-enrolled Worker, not a hardware-attested
execution environment. A compromised Worker can falsify its own reported output or cleanup.
Different OS users, unrelated applications and trusted host commands remain outside the same-user
registry's isolation boundary. There is no OS sandbox, provider billing-stop guarantee or WAN
availability claim. Multi-device user supervision is a separate M9 feature.

The [Worker guide](../remote-workers.md), [threat model](../security/threat-model.md) and
[M8 evidence](../verification/m8.md) retain exact configuration, acceptance and limits.

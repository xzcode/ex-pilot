# ADR 0009: source-bound engineering operations with separate human acceptance

Status: accepted for the M10 implementation candidate.

## Context

M7 coordinates independent agent worktrees and retains review evidence. M8 adds separately authorized Worker execution. M9 adds scoped human supervision. Build/test/review stages usually need the same checkout and explicit commands, while Git, CI and deployment can create effects that outlive a local process or connection. Treating a successful agent run as authority to publish or deploy would collapse these distinct decisions.

## Decision

Use an opt-in host catalog of fixed pipeline and integration profiles. A pipeline is a serial BUILD, TEST and REVIEW sequence in one canonical authorized checkout. A separate integration action references an explicitly accepted pipeline and revalidates its source. HTTP submissions choose a profile; they cannot choose executables, argv, targets, headers or secrets.

Atomically persist an immutable engineering execution, its dedicated session and queued run. Retain the configuration digest, source commit/fingerprint, executable identity and source review. Reject generic creation/retry/resume and detached DAG ownership for this runtime.

Add a `DURABLE_OPERATIONS` runtime capability. It receives the existing operation journal without claiming checkpoint recovery. Commit an intent before each configured engineering command or effectful integration operation; commit completion only with observed evidence and confirmed local cleanup. Read-only Git source-identity checks do not each create an operation intent. Unconfirmed effects pause with the workspace guard and are never automatically replayed. Engineering reconciliation separately records observed process and target review and releases only the matching inactive guard. Original uncertainty remains immutable.

Use a separate append-only review history for engineering evidence and a separate milestone acceptance history. Successful automatic work remains `REVIEW_REQUIRED`. Acceptance binds a specific execution, review and evidence digest. These records do not merge M7 worktrees or execute any integration automatically.

Git mutation adapters perform exact-index commit and non-force exact-SHA push to one fixed ref. Unsupported hooks, signing or destination rewrite policies are refused, never silently bypassed. HTTP integrations use a fixed source/evidence-bound POST with dedicated environment credentials, default TLS verification, bounded framing and a single connection/send path. Receipt evidence establishes request acceptance, not remote CI or deployment completion.

M9's existing approve/cancel routes explicitly reject engineering runtime sessions. Read authority does not become new host mutation authority.

## Consequences

The local UI, CLI and server share one durable application service and the existing run events, approvals and guard semantics. The implementation is independent of model accounts. Its real process/Git/HTTP fixtures are portable acceptance evidence for the adapter, while real CI/deployment accounts remain separate gates.

Catalog changes invalidate queued plans rather than silently changing their effects. A Git commit changes source identity and needs a fresh pipeline review before a subsequent publication action. Generated ignored files are not automatically verified artifacts. Commands run with host-user permissions; the workspace grant is an execution boundary, not an operating-system sandbox. External outcome reconciliation remains an explicit human responsibility when the operation cannot prove its result.

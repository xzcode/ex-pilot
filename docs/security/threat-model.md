# M0 threat model

## Supported deployment and assets

M0 is a developer-run local process providing system information and a deterministic in-memory demo. The CLI invokes the same control facade directly. There is no model credential store, shell execution, workspace file access, persistence, remote worker or authenticated user account.

The assets in scope are process availability, integrity of demonstration state/events and the host's network exposure. Future project content and credentials are not handled by this milestone, so M0 protections must not be presented as sufficient for a production agent.

## Trust boundaries and controls

| Boundary or risk | M0 control | Remaining limitation |
| --- | --- | --- |
| Network clients reaching an unauthenticated API | Default loopback bind; startup rejects a non-loopback address | Other local processes can call the API; a proxy or tunnel can expose it |
| A second management listener bypassing the bind policy | Explicit `management.server.port` is rejected | This is a configuration guard, not a host firewall |
| Browser-origin state-changing requests | Reject unsafe methods carrying `Origin`; require JSON for the demo; no CORS allowlist | Origin checks are not identity checks and local clients can omit headers |
| Large HTTP requests consuming memory | Default 64 KiB body buffer and 16,384 UTF-16-code-unit prompt limit | No comprehensive rate limiting or hostile multi-user service protection |
| Invalid execution state | Immutable values, checked transitions and immutable terminal states | No durable transactions, crash reconciliation or cross-process locking |
| Unexpected adapter behavior | Capabilities are explicit; unsupported operations fail | Only the stub is implemented; third-party protocols are unvalidated |
| Resource lifecycle | Cooperative runtime cancellation and session close contract | Cooperative cancellation is not OS process termination or isolation |
| Input disclosure in the demo | Stub uses fixed text and does not send/echo raw prompts to a provider | Callers should still avoid supplying secrets; shells and debuggers may retain input |
| Diagnostic disclosure | HTTP error responses omit stack traces and request bodies; only health is exposed by default | Operator-enabled logging and local process inspection remain outside this guarantee |

These controls are implemented behavior with tests and smoke checks recorded separately in the [verification record](../verification/m0.md). They are not a security certification.

## Explicit exclusions

- Loopback binding is not authentication. It does not protect against malicious or compromised software on the same machine.
- Do not expose M0 through a reverse proxy, port-forward, tunnel or public container port. The application cannot prove that every local peer originated locally.
- No OS sandbox is provided. The stub happens to have no tool execution capability; that does not make future adapters safe by inheritance.
- No credential storage, encryption design, secret scanning, tenant separation or audit retention is implemented.
- A successful demonstration is not evidence that an arbitrary task, model, external runtime or workspace is safe or correct.

## Required work before real tools

Before introducing shell, filesystem, provider or deployment access, specify tool/workspace grants, input validation, resource limits and the approval policy. Resolve paths against authorized roots and handle symlinks and race conditions; path checks do not replace OS isolation. A Git worktree only separates changes and does not isolate host secrets or network access.

Model output, repository content, tool responses and adapter logs are untrusted data. They must not override user/system authorization. Secrets need an explicit storage and redaction design and must not be placed in prompts, event logs or frontend responses.

Operations with uncertain side effects after interruption require reconciliation. Do not automatically replay an uncertain push, deployment, deletion or other non-idempotent action merely because the process restarted. Durable state and acceptance evidence belong to the control plane.

Remote access additionally requires authentication, transport protection, scoped credentials, revocation and user-visible enrollment. Browser clients require a deliberate origin/CSRF and session design before the current rejection policy is relaxed. Remote workers require leases and reconnect semantics rather than trusting a stale process identifier.

Revisit this document with every newly introduced trust boundary. Report observed limitations directly and keep planned controls separate from implemented ones.

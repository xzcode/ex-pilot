# ADR 0006: Optional Codex app-server execution

Status: Accepted for the M2 implementation. Real-provider acceptance is a separate gate recorded in [M2 verification](../verification/m2.md).

## Context

M1 established durable runs, ordered replay, approval records and restart recovery using a deterministic runtime. A useful next adapter must execute an actual coding task while keeping the Java domain/control contracts independent of a vendor SDK. It must expose tool/result evidence, map approval decisions to the correct operation, and own the lifecycle of processes it creates.

A successful process exit or a model's statement that tests passed is insufficient acceptance. We also need evidence that an actual provider changed a disposable repository, an independently executed verifier went from failure to success, and cancellation/failure paths cleaned up the owned execution. Ordinary CI must remain usable without provider credentials or usage charges.

## Decision

Use Codex app-server's structured stdio protocol behind `execvori-runtime-codex`. The adapter is optional and disabled by default. The operator installs/authenticates Codex using its supported workflow and selects the executable plus an optional argv prefix. Execvori never constructs a shell command from the task prompt, copies authentication files, replaces the provider home or supplies a model subscription.

Each attempt creates a fresh app-server process and ephemeral provider thread. The adapter initializes the protocol, reads configuration and skills, verifies the requested workspace/approval/sandbox policy and disabled MCP integration state, and then starts one turn. Process, thread, turn, item and request identities remain correlated. String and numeric JSON request IDs remain distinct. Provider-specific JSON is translated into typed SPI events and callbacks; it does not define durable run state.

Project registration alone grants no execution permission. Control requires explicit authorization of the project's existing canonical workspace; Codex requires an existing Git repository root. Authorization is checked before accepting/dispatching workspace work and is revocable. Execution is serialized across a workspace, while independent workspaces can use the global concurrency bound.

The requested provider boundary is workspace-write with tool networking disabled, no implicit temporary-directory writable roots and `on-request` approval. Optional inherited integrations, web search, skills and MCP servers are disabled for this execution path, with effective-policy checks before a turn. Managed provider restrictions and authentication remain in place. If this policy cannot be honored, the run fails rather than enabling a broader tool surface.

The supported approval subset is deliberately narrow. A file-change request must refer to a cached complete item, all paths and move destinations must resolve within the authorized workspace, the complete diff must fit the review limit, and no broader `grantRoot` may be requested. The user can approve that operation once or deny it. Command approvals always decline because this protocol does not provide an enforceable upper bound on sandbox escalation. Extra permission grants and unsupported client/tool capabilities are rejected. Ordinary operations already allowed by the sandbox can execute without a separate approval prompt.

Persist cancellation requests before signaling the runtime. An executing run can remain nonterminal while interruption/process cleanup is in progress; terminal cancellation requires confirmed cleanup. Acquire a durable workspace guard atomically with the running claim. A confirmed terminal result removes it. Orderly shutdown stops accepting provider events and conservatively pauses active external attempts with their guards retained, even if process cleanup finishes; crash or unconfirmed cleanup also preserves the guard. This intentionally retains the existing durable shutdown semantics. Explicit reconciliation is required after every interrupted external attempt and needs the matching paused run, no active worker, confirmation that the provider and child tools stopped, and rejection of a known live original provider process. Revocation or overlapping new grants cannot bypass uncertainty. No automatic process kill is performed by reconciliation.

Startup/run deadlines and bounded protocol/output handling protect the control plane from a hung or excessive child. Approval callbacks receive and must honor a deadline-aware cancellation token. Process ownership covers the created process and observed descendants. It does not constitute an independent supervisor or a container boundary.

Retain runtime identity, tool status/output and provider-reported diffs in the durable event log. Artifact metadata includes provenance, truncation, byte count and SHA-256 for the returned content. These records describe provider observations. Independent verification is separate and cannot be inferred from a provider `SUCCEEDED` state.

## Acceptance and evidence

| Gate | Required evidence | What it cannot establish |
| --- | --- | --- |
| Unit/integration tests | Lifecycle, protocol identity, validation, grant and persistence behavior | Installed provider or model availability |
| Packaged protocol smoke | Simulated app-server, scoped approvals/command denial, API/CLI artifacts, cancel/process failure and crash guard/reconciliation | Real AI execution or effective OS isolation |
| Real Codex smoke | Installed version, actual runtime/process identity, disposable repository diff, unchanged verifier failing before/passing after, real cancellation and injected process death | General correctness of arbitrary tasks or every supported OS |

The real script explicitly requires `--run-real-provider`. It does not automatically approve model requests; a pending request is retained for review. A missing login, initialization restriction, incompatible policy or inaccessible provider leaves this gate unpassed, even when all simulated checks pass. Do not alter managed restrictions or copy credentials to obtain evidence.

Source and documentation are committed; private/raw execution logs and generated evidence stay in ignored `target/` directories. The milestone verification document records commands, platform/runtime versions, observed outcomes and material blockers. A configured CI workflow is not a passing CI run.

## Alternatives considered

`codex exec` offers a smaller one-shot process interface, but app-server provides explicit structured request/decision correlation and item lifecycle observations for the interactive control plane. We accept a larger version-sensitive protocol surface in return for those boundaries.

Embedding a provider SDK or implementing a native harness now would mix a separate product path into this adapter milestone. Both remain independent future work. A generic unrestricted shell adapter would not satisfy the selected workspace/approval boundary.

## Consequences

Codex's `APPROVALS` capability must be read as the supported file-change subset, not universal provider approval support. Unsupported requests are visible failures/refusals rather than silently downgraded security settings. Installed Codex versions and host capabilities can block execution and must appear in evidence.

Retries create new run IDs and fresh provider threads. Recovery preserves committed history and pauses interrupted work; it does not resume a provider checkpoint, adopt orphaned processes or undo uncertain edits. Workspace and process uncertainty must be resolved before repeating external effects.

The domain, SPI, stub and control remain JDK-only. The Codex adapter owns JSON/process implementation details, storage owns SQLite/serialization, the server composes them, and the CLI remains a JDK HTTP client. Other provider adapters can implement different capabilities without pretending their approval, resume or tool semantics are identical.

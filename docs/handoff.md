# M11 quality and productization handoff

## Current M11 work

Application/package version: `0.11.0-SNAPSHOT` / `0.11.0`; existing runtime profiles retain their
own versions. Branch `milestone/m11-quality-productization` starts from M10 documentation HEAD
`3295389293e8b5096ad85f47a3b0e5a44335696b`. On 2026-12-02 (Asia/Kuala_Lumpur), implementation is
complete and corrected-source acceptance is in progress. No branch is merged or released.

Implemented: build-owned product metadata and a local-only redacted About view; complete native
resource/version/revision checks before Java; bundled offline CLI; read-only schema preflight,
automatic pre-migration snapshots and checksum-selected isolated recovery; shared EN/ZH and
four-theme preferences; three-adapter task-contract evaluation with an independent verifier.

The corrected local clean build passes 342 Java tests and all 83 packaged groups, including
eighteen Linux fixture contracts. Independent review reproduced a hard-link/WAL omission across
two JVMs; the correction and actual separate-process regression now pass. Vue build/typecheck
and three client-state checks pass; local rendered tests remain blocked by the missing Chromium
binary and recorded pinned-download HTTP 403. Sixteen discovered cases are not sixteen passes.

Publish a draft stacked on M10, inspect three-platform core/native jobs and actual
source/tree equality, inspect the five M11
browser screenshots, then record exact run/job/artifact identities and documentation closure.
Do not substitute earlier-source passes for corrected-source verification.

The current operator contract is [product quality and data protection](product-quality.md), the
design is [ADR 0010](adr/0010-product-quality-and-data-protection.md), and actual results are in
[M11 verification](verification/m11.md). The inventory remains unsigned; restore never activates
old queues, credentials, revoked devices or unresolved operations. Live-account gates below
remain deferred. M12 commercial work has not started.

## Historical M10 closure

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; engineering profile `0.10.0`,
remote Worker profile `0.8.0`. Branch `milestone/m10-engineering-automation` starts from M9 final
source `d593cc5f4c7908c5fd27fb618b04f8f4dabd7a80`. M10 is published in
[draft PR #9](https://github.com/xzcode/execvori-ex/pull/9), stacked on M9
[draft PR #8](https://github.com/xzcode/execvori-ex/pull/8); no branch is merged or released.

## Accepted M10 outcome

M10 implementation and all scoped account-independent gates are complete on 2026-12-02. Accepted
implementation is `39a6876f2a491bc913d2d6d1c3cb559946376fb4`, tree
`83c24ff20a7639291f00516ac32f3c31fec848b7`. Actual CI checkout
`26e698557204ce74d5f85588929ac8433aa1d134` has the identical tree. The final local clean gate passes
334 Java tests with zero failures/errors/skips and no Netty leak markers; the freshly packaged
application then passes all 77 Linux groups again. The Vue build and five Node boundary checks pass.

The [final core run](https://github.com/xzcode/execvori-ex/actions/runs/46791221745) and
[final native run](https://github.com/xzcode/execvori-ex/actions/runs/46791221741) both succeed on
attempt 1 at that implementation. Every core platform passes the Vue build, five Node checks and
all ten M10 groups; Java skips remain explicit:

| Platform | Java passed / skipped | Packaged groups | Actual native acceptance |
| --- | --- | --- | --- |
| Linux | 334 / 0 | 77 / 77 | Extracted Debian lifecycle and four native WebView checks |
| Windows | 293 / 41 | 53 / 53 | NSIS installation in a Chinese/spaced path and installed lifecycle |
| macOS | 294 / 40 | 53 / 53 | ARM64 application-bundle lifecycle |

Linux also passes all twelve browser cases: nine rendered flows and three client-state checks.
The English gray desktop and Chinese soft-white mobile engineering success screenshots are
visually inspected. The new flow verifies actual approvals, lost-response recovery without
replay, review, milestone acceptance and one source/evidence-bound CI request. All three native
packages confirm bundled Java, loopback ownership, graceful stop and stable-origin restart.

Earlier failures and their corrections remain in the verification history. The final repairs
cover bounded I/O from pinned virtual callers, natural uncertain-candidate exit, confirmed process
exit after metadata-query failure and explicit localized accessible names. Cleanup deadlines,
unknown-ownership refusal and exact browser assertions are preserved; earlier aggregate logs are
not treated as proof of a unique cause. The local missing-browser/download-403 block is recorded
separately from successful final-source CI browser execution.

The operator contract is in [engineering automation](engineering-automation.md), the architecture
decision in [ADR 0009](adr/0009-engineering-automation.md), and the observed evidence in
[M10 verification](verification/m10.md). Engineering is default-off and configured only on the host.

## Delivered behavior

- An immutable profile/source-bound plan, dedicated session and queued run commit atomically.
- Fixed BUILD, TEST and REVIEW commands run serially with independent local approvals. The runtime
  receives durable operation intents without advertising resume.
- Successful automation leaves `REVIEW_REQUIRED`; append-only human review and milestone acceptance
  bind exact source/evidence/review identities. A newer review makes an old milestone require review.
- Exact-index Git commit, non-force exact-SHA push and fixed source/evidence-bound HTTPS POST actions
  use separate executions and approvals. A receipt is not remote CI or deployment completion.
- Lost response/crash/unknown completion preserves the intent and workspace guard, never auto-replays.
  Reconciliation records stopped-process and target observations; explicit cancellation then retires
  the paused attempt while retaining historical uncertainty.
- Local HTTP, packaged CLI and English/Chinese console share the same service. Retained request keys,
  CAS decision history, source/output evidence and scoped controls support review after response loss.
- Existing M9 approve/cancel routes refuse engineering sessions; M7 graph, M8 Worker and M9 human
  authority remain independent. Generic session/run/retry/resume/DAG paths cannot bypass the plan.

## Accepted-source evidence and documentation closure

[M10 verification](verification/m10.md) records actual execution job IDs, source-tree equality,
candidate/evidence artifact IDs, ZIP digests and retention. Upload-log digests match artifact API
metadata; the Linux evidence ZIP is also downloaded and rehashed for screenshot inspection.
Native archives are not separately downloaded and rehashed. Candidate retention is fourteen
days and core evidence retention seven days.

The documentation-only closure updates the READMEs, roadmap, handoff and verification record.
It changes no executable source, dependency, test, build resource or workflow input. Keep
accepted implementation `39a6876f2a491bc913d2d6d1c3cb559946376fb4` distinct from the later documentation
HEAD. The draft PR remains open and unmerged.

## Preserved prior gates and limits

[M9 verification](verification/m9.md) retains accepted implementation
`3bbf2cfa2559f54f82c3e7286dd717941e93ea4e`, its three-platform core results and actual native package
lifecycles. [M8](verification/m8.md), [M7](verification/m7.md), [M6](verification/m6.md),
[M5](verification/m5.md), [M4](verification/m4.md), [M3](verification/m3.md) and
[M2](verification/m2.md) retain precise historical coverage.

Real-provider/account-dependent gates remain deferred because the user cannot provide the related
accounts. Keep provider credentials and mandatory policies intact. The earlier OpenCode request to
`models.opencode.ai` was rejected by automatic approval review; do not retry it through another
route. No M10 fixture calls that destination. Live CI/deployment accounts and remote completion
remain separate acceptance gates, not inferred from local HTTP receipts.

Engineering commands run with host permissions; workspace ownership is not an OS sandbox.
Ignored generated files are not automatically verified deployment artifacts. Active Git hooks,
signing and unsupported destination rewrites require the operator's client rather than bypassing
policy. Windows/macOS keep the earlier explicit native secure-directory file-profile refusal.
Desktop packages remain unsigned candidates; responsive mobile Web does not establish native
mobile apps, public deployment, offline behavior or WAN availability.

## Scope after M11

Finish M11's scoped acceptance and handoff before another feature milestone. M12 hosted workers,
team access, billing and enterprise policies are optional commercial work and have not started.
Signing, notarization, public distribution and automatic updating retain their own prerequisites.

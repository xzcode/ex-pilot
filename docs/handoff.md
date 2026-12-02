# M10 engineering automation acceptance and M11 handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; engineering profile `0.10.0`,
remote Worker profile `0.8.0`. Branch `milestone/m10-engineering-automation` starts from M9 final
source `d593cc5f4c7908c5fd27fb618b04f8f4dabd7a80`, stacked on
[draft PR #8](https://github.com/xzcode/execvori-ex/pull/8).

## Current outcome

M10 implementation and local non-browser regression are complete; final-source CI acceptance is
in progress. The final full Java clean gate passes 334 tests, including actual Git and
engineering commands called from a pinned single-carrier virtual thread, confirmed exit after
metadata-query failure and natural uncertain-candidate exit without kill authority. All 77 initial-source
packaged groups, the Vue build and five Node boundary
checks pass. The ten M10 groups use real commands, exact-index commit, exact-SHA push,
CI/deployment HTTP peers, M9 authority refusal over actual HTTPS, lost responses and forced JVM
loss. Three browser client-state checks pass; nine rendered flows await the existing CI gate
because the local Chromium executable is missing and the official dependency download returns
403. The first published source passes eleven of twelve Linux browser cases; its M10 submission
readiness error is corrected. Windows completion-failure diagnostics are strengthened, and the
observed macOS Git cleanup failure leads to a reproduced bounded-I/O carrier-scheduling repair.
Linux native packaging encounters Maven Central HTTP 429; actual Windows/macOS package lifecycles
pass at that initial source. These historical results do not substitute for corrected-source gates.

The second source passes all three native package lifecycles, but its core gate identifies a
separate aggregate cleanup refusal and an engineering select's ambiguous accessible name. The
final changes retain the existing cleanup deadlines and unknown-ownership refusal, provide safe
first-cause diagnostics, and give all four selects explicit localized labels. Exact final-source
core and native results are still required; the verification record preserves both earlier runs.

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

## Verification to complete before final handoff

Publish the reviewable changes in a stacked draft PR, verify a fresh full clean gate on the exact
source in Linux/Windows/macOS core CI, all twelve Linux browser cases and actual native package
lifecycles. Inspect the retained English/Chinese M10 screenshots and record actual execution jobs,
source-tree equality and artifact digests. Keep the accepted implementation commit distinct from
any subsequent documentation-only update.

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

## Next feature milestone

**M11 quality and productization**: scoped cross-platform packaging and upgrade behavior,
localization/theme consistency, adapter contract tests and task-level evaluations. Reuse the
accepted M10 boundaries and distinguish protocol fixtures from live task quality. M11 implementation
has not started in this stage; signing, account access and publication need their actual prerequisites.

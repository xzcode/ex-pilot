# M7 local multi-agent scheduling handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; native runtime profile: `0.6.0`.
Implementation source: `efb7deaa6571831af9e34abfa7250e9fc6343dc9`, in
[draft PR #6](https://github.com/xzcode/execvori-ex/pull/6). Branch: `milestone/m7-multi-agent`, based on M6 final source
`160af12b9389c4d29e8fd6de7bd9f3df0e4bb578` and draft
[PR #5](https://github.com/xzcode/execvori-ex/pull/5). Earlier M3/M4/M5/M6 candidates remain unmerged.
This stage does not publish a release or alter the existing account/destination deferral.

## Delivered

- Durable local task graphs with atomic node/run/dependency/idempotency creation, strict DAG validation,
  shared-base READY worktrees and separate explicit canonical execution grants.
- Per-graph and global concurrency, dependency success and actual cleanup gates, approval-slot
  ownership and queue filtering before LIMIT. A slow cleanup cannot hide another ready graph.
- Whole-graph cancellation freezes queued work before active cleanup. Crashes retain uncertain
  attempts and guards; ordinary retry/resume refuses graph nodes instead of detaching them.
- Active graph workspace reservations survive a node finishing and cannot be bypassed by revoking
  its grant and registering another project for the same canonical directory.
- Actual Git change/path hashes, conservative overlap review, run/tool/artifact provenance and
  checksummed append-only captures. Historical reads require no Git process or accessible checkout.
- HTTP/CLI and English/Chinese Web creation, graph/node progress, existing approval/SSE/artifact
  views, cancellation, retained submission identity and evidence/history review.
- Shared verified process ancestry for Git and every runtime owner, with retained uncertainty and
  explicit handling of fast process exit. Evidence capture clients allow its bounded server budget.

The complete contract and configuration are in [multi-agent workflows](multi-agent.md). Migration
V005 adds graph/evidence tables without changing earlier migration checksums or native v2 checkpoints.
All-successful graphs enter REVIEW_REQUIRED. Dependencies transfer neither code nor conversation.
Branches require explicit integration and independent integration testing. Replacement node attempts
and graph continuation are outside this profile; new graphs are explicit new work, not replay.

## Acceptance

**All account-independent gates passed at the implementation source above.**
[Core CI 46609128271](https://github.com/xzcode/execvori-ex/actions/runs/46609128271) passed on attempt 1:
Linux 257 Java cases, 49 packaged groups and 6 browser flows; Windows/macOS each 217 Java cases plus
40 explicit platform skips and 27 packaged groups. All platforms passed Vue build and 5 Node checks.
The Windows report capture completed in 8.88 seconds over HTTP, within the corrected operation deadline.

[Native packages 46609128277](https://github.com/xzcode/execvori-ex/actions/runs/46609128277) also passed
on attempt 1: real Windows NSIS installation and installed-program lifetime; macOS ARM64 `.app`
lifetime; Linux extracted Debian-package lifetime and actual native WebView. The evidence document
records exact job IDs, artifact ZIP hashes, source-tree equality, local gates, earlier failures and
their corrections. See [M7 verification](verification/m7.md). Windows/macOS interactive GUI and
real-provider quality are separate from these passed gates.

Use `./mvnw -B -ntp clean verify`, then all packaged smoke scripts through
`python3 scripts/m7-smoke.py`, and `npm test` under `apps/web`. The workflow CI also performs
Linux/Windows/macOS checks and native package lifecycle gates. The local host requires its available
full JDK 21 rather than the runtime-only default Java compiler environment.

## Preserved prior work and limits

[M6 verification](verification/m6.md) preserves all prior three-platform core and actual native
package evidence at `28e1890b8944c9b59078af456ea2ecea17dddd88`. Its final documentation is the M7
base above. Earlier [M5](verification/m5.md), [M4](verification/m4.md), [M3](verification/m3.md)
and [M2](verification/m2.md) records retain their precise coverage.

Real-provider/account-dependent gates remain deferred because the user cannot provide the related
accounts. Codex's inspected managed home was read-only; do not change credentials or mandatory
policies. The earlier OpenCode transmission to `models.opencode.ai` was rejected by automatic
approval review; do not retry it through another route. Its reviewable scope remains in
[m3-live-scope.md](verification/m3-live-scope.md). No M7 local fixture called that destination.

Existing native/MCP host authority, per-operation approvals, cumulative budgets, source/catalog
pins, v2 recovery checks and no-replay semantics remain intact. Full native file execution retains
its Linux secure-directory profile; Windows/macOS run portable DAG/Git checks and keep their explicit
native refusal. Claude's current file profile rejects linked worktrees and is not silently enabled
for this graph profile. Captures are bounded historical observations, not a filesystem transaction
or an OS sandbox. Packages remain unsigned development candidates.

## Next feature milestone

**M8 secure remote worker**: authenticated enrollment, worker identity, leases, heartbeat, reconnect,
revocation and isolation checks. Keep local execution/graph ownership and durable uncertainty
semantics when adding remote transport. Remote/mobile supervision remains M9.

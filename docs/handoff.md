# M7 local multi-agent scheduling handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; native runtime profile: `0.6.0`.
Branch: `milestone/m7-multi-agent`, based on M6 final source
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

The complete contract and configuration are in [multi-agent workflows](multi-agent.md). Migration
V005 adds graph/evidence tables without changing earlier migration checksums or native v2 checkpoints.
All-successful graphs enter REVIEW_REQUIRED. Dependencies transfer neither code nor conversation.
Branches require explicit integration and independent integration testing. Replacement node attempts
and graph continuation are outside this profile; new graphs are explicit new work, not replay.

## Acceptance

The clean local Maven build passed 238 tests with no failures/errors/skips. A final focused
11-case lifecycle verification, including one added queue-fairness case, passed; current retained
Java reports total 239 distinct passing cases. Vue type checking/production build and 5 Node
guard checks passed. Final-source packaged/browser and cross-platform status is being recorded in
[M7 verification](verification/m7.md); do not infer a platform or provider pass before its evidence.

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

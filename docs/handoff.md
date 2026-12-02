# EX Pilot delivery handoff

## M14 Agent workbench in progress

M14 starts from accepted master `42d68a2562addb57e2329c56492192251888695d` on
`milestone/m14-agent-workbench`. It advances application/package versions to
`0.14.0-SNAPSHOT` / `0.14.0` and the database to schema 10. Provider/model/template
configuration, immutable session bindings, portable reviewed conversation follow-ups, typed
native approval policies, usage estimates and streamed chat are implemented and under verification.
See [M14 acceptance](verification/m14.md) for actual current-source results and the
[workbench guide](agent-workbench.md) for configuration, credential history and backup boundaries.

M14 does not replace the historical M13 draft request or its uploaded package bytes. Its
account-dependent provider gates remain deferred. Current-source core/native acceptance and
merge evidence will be recorded here when those actions complete.

## Historical M3–M13 handoff

## Completed delivery and source identities

M3–M12 and the branding follow-up are merged into `master` through
[PR #12](https://github.com/xzcode/ex-pilot/pull/12) at
`8987ced11c98816da3b976fac4d1c59e47126c53`. All ten milestone PRs #2–#11 are merged, and their
original heads remain ancestors of master. Integration preserves the complete M12 HEAD tree
`8713c06dfed31a4e37b328177e0c6186c44c95b0`. The [integration record](verification/integration.md)
separates this history/tree verification from original acceptance and the final-master CI runs.

M13's scoped development-preview delivery and draft acceptance are complete. Its implementation
is merged through [PR #13](https://github.com/xzcode/ex-pilot/pull/13) at
`6822015c83722303be7708eac919fb492047745d` after all PR core/native/tooling gates passed on their
first attempts. Final-master [core run 46906353718](https://github.com/xzcode/ex-pilot/actions/runs/46906353718)
succeeds on workflow attempt 2 and [native run 46906353714](https://github.com/xzcode/ex-pilot/actions/runs/46906353714)
succeeds on attempt 3, with only unassigned macOS jobs retried and original successful Linux/Windows
executions retained. The offline artifact verifier/assembler and separately invoked draft workflow
preserve the actual source/build identity, complete platform coverage and original package bytes. The work
preserves `0.12.0-SNAPSHOT` / `0.12.0`, schema 9 and the DEVELOPMENT channel. Packages remain
unsigned and macOS packages remain non-notarized. The [preview distribution guide](preview-distribution.md)
and [draft release notes](releases/0.12.0-preview.md) describe the verified development-preview draft;
public-distribution dependency attribution review remains incomplete.

| Delivery identity | Observed value |
| --- | --- |
| Package source / embedded build revision | `6822015c83722303be7708eac919fb492047745d` |
| Publisher revision | `b5889846fe99a7ef25a763e938271950c488cc3c`, merged through [PR #14](https://github.com/xzcode/ex-pilot/pull/14) |
| Actual draft workflow | [46916597811](https://github.com/xzcode/ex-pilot/actions/runs/46916597811), success on attempt 1 |
| Draft Release | [466524689](https://github.com/xzcode/ex-pilot/releases/tag/untagged-2d96b37c7aa76b9edb33), tag name `v0.12.0-preview.1`, target `6822015c83722303be7708eac919fb492047745d` |
| Observed state | `draft: true`, `prerelease: true`, `published_at: null` |
| Assets | All eight uploaded; independently reread API sizes/SHA-256 digests match the publisher's verified receipts, including the three selected native package hashes |

The publisher revision supplies the trusted request/workflow/notes; it is not the source revision
of the reused packages. Subsequent documentation-only commits record these results without
rebuilding the packages or changing their embedded revision. The draft remains unpublished;
no public Release, signing, notarization or real-provider acceptance is established by this delivery.

The merged follow-up fixes seven confirmed review findings across worktree aliases, native durable
uncertainty, external cleanup cancellation, staged-only Git evidence, lost-submission recovery and
native tool schema/catalog limits. Their fresh source CI and native packages are accepted independently
of the older `8987ced` integration builds. All twelve corresponding
review threads were resolved after the corrected PR source passed and was merged. See
[M13 verification](verification/m13.md) for source-specific results, retained interrupted jobs and
the actual draft/asset evidence.

## EX Pilot branding follow-up

The repository and public product are now `xzcode/ex-pilot` and **EX Pilot**. The M12 acceptance
below describes the original accepted implementation, not every later branding commit.
The first rename at `92d1cdeae79af03852b32aa2127f05674134af26` passed native packaging but failed
the core packaged gate on all three platforms because `scripts/smoke.py` still required the old
CLI display name. Later packaged/browser gates in that core run did not execute.

The follow-up corrects that assertion, finishes active product/repository text and publishes
consistently named desktop downloads. Native installation keys, resource inventory identity,
application data, CLI/configuration/protocol names and logo bytes remain compatible. Native
installer identity is not silently migrated. See [branding](branding.md) and the separate
[branding verification record](verification/branding.md) for current-source evidence and remaining
limitations. This follow-up was developed on M12's PR #11 and subsequently integrated with the
milestone stack through PR #12; the merge has its own [source record](verification/integration.md).

The follow-up implementation `edc90410e2ea7378ced081e41f6bdfda13c7e655` now passes
[three-platform core CI](https://github.com/xzcode/ex-pilot/actions/runs/46864415308) and
[three-platform native packaging](https://github.com/xzcode/ex-pilot/actions/runs/46864415282).
Core succeeds on attempt 2 after one same-source Linux dependency-resolution retry; native succeeds
on attempt 1. Linux runs 355 Java tests, 92 packaged groups and all 18 browser cases. Windows/macOS
run 314/315 Java tests with 41/40 explicit skips and 68 packaged groups each. Actual native lifecycles,
Linux WebView, display metadata and standardized download staging all pass. The implementation and
actual PR checkout `23dcafc38134d5eb29f2081383b2c16bc8a442a3` share tree
`83f8ae1748654b52a22a0a411f037e60f745a7ca`.

Master's minimal smoke repair is `b38e6a90d925ed6e989c0d0c75bdd299414d83f6`. Its Linux/Windows gates
pass; its macOS job is cancelled twice after waiting without a Runner or executing any steps, so
that historical standalone master run remains incomplete. M12's executed macOS core/native
acceptance is complete; the integrated master's new results are recorded separately.
The documentation-only closeout leaves the accepted implementation, workflows and packaged guides
unchanged. Full job/artifact identities and the retained failures are in the branding record above.

## Original M12 implementation and acceptance

M12 implements single-deployment team governance and observed usage. Implementation and all scoped
account-independent acceptance gates are complete on 2026-12-02 (Asia/Kuala_Lumpur).
Application artifacts are `0.12.0-SNAPSHOT`;
Web/native packages are `0.12.0`; the additive database schema is 9.

Branch `milestone/m12-team-governance` was developed in
[PR #11](https://github.com/xzcode/ex-pilot/pull/11), originally stacked on the accepted M11
branch `milestone/m11-quality-productization` at `8411d70fc6ba35f8259a34bd5c02ca74ba0cac97`.
It is now merged into `master` through PR #12. M11's accepted implementation, corrections and
artifacts remain in [its original verification record](verification/m11.md).

| Identity | Accepted implementation |
| --- | --- |
| Implementation | `5e45bd57451522d1a28ec7db22d9168f50e172fd` |
| Source tree | `31564f845b05b7c830bdaa04760f7db0e55e184e` |
| PR merge commit | `6c5982fa1d03ed855ea67b0d0e0f0317165cca88` |
| PR merge tree | `31564f845b05b7c830bdaa04760f7db0e55e184e` |
| Database schema | `9` |

The Git commit API confirms the identical source/merge tree. The
[corrected core run](https://github.com/xzcode/ex-pilot/actions/runs/46826134793) and
[corrected native run](https://github.com/xzcode/ex-pilot/actions/runs/46826134795) both pass on
attempt 1. Actual checkout logs, embedded product metadata, screenshots and package evidence bind
acceptance to the implementation above. The later documentation-only `[skip ci]` commit changes
only README files, roadmap, handoff and verification; it is not a newly tested product revision.

| Platform | Java passed / skipped | Packaged groups | Rust passed | Bundled M3 / M11 / M12 |
| --- | --- | ---: | ---: | --- |
| Linux | 355 / 0 | 92 | 9 | 3 / 5 / 4 |
| Windows | 314 / 41 | 68 | 10 | 3 / 5 / 4 |
| macOS | 315 / 40 | 68 | 9 | 3 / 5 / 4 |

All core platforms pass five Node checks, all ten original M9 groups and nine M12 groups using
actual HTTPS and an independent TLS Worker. Platform skips remain explicit. Linux passes all
eighteen browser cases (fifteen rendered and three client-state); seven actual screenshots are
visually inspected. The Debian installed layout, NSIS-installed Windows application and macOS
ARM64 application all pass actual native lifecycles. Only Linux runs the four native WebView
checks. Bundled M12's four groups explicitly omit human HTTPS/separate Worker, covered by core CI.

M11's fixture evaluator passes eighteen contracts on Linux/macOS and six executed contracts on
Windows, where twelve are `NOT_RUN_UNSUPPORTED` and two actual unsupported-adapter session
creation refusals pass. Protocol contracts, independently verified fixture tasks and live-provider
acceptance remain distinct. No live-provider task is executed.

## Delivered behavior

- The local administrator can create teams, register scoped members and assign existing projects
  and Workers. Ownership is permanent in this version; idle-resource checks prevent adoption
  around queued, running, paused or unresolved work. Managed-worktree descendants inherit the
  parent team. Explicit assignments replace no OS or administrator trust boundary.
- Policy and ownership changes use the current team revision. Member creation/revocation and
  worktree inheritance also advance it. A stale write returns conflict, and clients require a
  refresh/review. Unknown mutation outcomes are not automatically retried.
- Runtime policy is enforced at common run insertion, including normal starts, retries,
  continuations, DAG nodes and engineering submissions. Queue selection filters team capacity
  before LIMIT; atomic claim and the initial state transition recheck it. Paused work retaining
  a guard or unresolved lease still consumes capacity. Team changes never clear uncertainty.
- A governed project and its Worker require the same team at bind and offer. Both the controller
  `remote` runtime and the actual binding runtime must be allowed. Offered leases are checked
  again before becoming active, without deleting their identity or extending expiry. Existing
  heartbeat, ordered evidence and cleanup remain accepted after suspension.
- M9 member invitations reuse the one-use token/hash protocol. A member is a local name, fixed
  VIEWER/OPERATOR role and explicit project scope, not an external SSO identity. Original device
  role/scope are always ceilings. Adoption revokes earlier project access; member revocation,
  suspension and restrictive policy updates permanently revoke affected invitations/devices.
  Re-enabling does not revive them. The M9 listener cannot administer teams or mutate engineering.
- Each newly admitted run freezes team/project/runtime/admission-policy revision. Usage selects
  a run creation cohort `[from,to)`, sums unique committed MODEL_USAGE increments and preserves
  unknown/partial coverage. It never sums continuation cumulative counters or backfills personal
  history. JSON exports contain no prompt, workspace path, artifact body, credential or payment.
- The local Web page, HTTP API and `teams` CLI expose the same real governance operations. English
  and Chinese controls use shared four-theme preferences, mobile layout and stable accessible
  select labels. Requests are scoped to the selected team; authentication loss clears pairing
  codes and cached data, and late responses cannot restore cleared state.
- Schema 8 to 9 follows the established read-only preflight and verified private pre-migration
  snapshot. M11 offline inspection/backup/isolated recovery remain non-executable and cannot
  activate old queues or credentials. Native package inventory includes the team operating guide.

Operating contract: [team services](team-services.md). Design: [ADR 0011](adr/0011-team-governance-and-usage.md).
Complete commands, observations and corrections: [M12 verification](verification/m12.md).

## Verification and correction history

The initial local full clean build passes 355 Java tests, five Node boundary checks and three
browser-independent client state tests. Fresh packaged applications pass 83 historical groups
and all nine M12 groups. One earlier local M9 connection closure remains recorded; the same-JAR
isolated execution and the first source's original CI script on all three platforms subsequently
pass all ten groups without script retries. Its first local cause remains unconfirmed.

Initial source `82d7224c51f3608ef4b0e0a6e47f821941a68ec4` passes all three native matrices and the
three core Java/packaged matrices, but Linux browser acceptance reports fifteen passed and three
failed cases. The correction updates the About schema expectation, stabilizes four select labels
and checks an alert message independently of its Close button. Required authority, usage,
revocation, stale-response and state-clearing assertions remain. Corrected Vue type checking and
bundling pass; the corrected-source complete core, browser and native acceptance all pass as
recorded above. The previous failed browser artifacts and unidentified local M9 transport event
remain historical observations, without being silently relabeled as successful first runs.

Final [core artifacts](https://github.com/xzcode/ex-pilot/actions/runs/46826134793) include the
tested Java candidate and three platform evidence ZIPs. Final
[native artifacts](https://github.com/xzcode/ex-pilot/actions/runs/46826134795) contain the actual
Linux, Windows and macOS candidates. Exact artifact IDs, sizes, digest scope and tested JAR hashes
are retained in [M12 verification](verification/m12.md). Complete core ZIPs are locally rehashed;
native ZIP digests come from official metadata, with selected inventory/result entries independently
read by byte range and CRC-verified. No local full native ZIP rehash is claimed.

## Preserved release and service boundaries

The source remains Apache-2.0 and local-first. Teams operate within one trusted local deployment;
there is no public multi-tenant or OS-isolation promise. M8 Worker identity, M9 human identity and
M10 engineering authority remain separate. Unknown operations retain their intents and guards;
no team action replays, reassigns or automatically reconciles them. M7 graph success still does
not establish integrated code acceptance.

Hosted machine provisioning, external user identity, pricing, payments, invoices, settlement and
public deployment remain separate integrations. Usage evidence is not a provider invoice or proof
that provider consumption stopped. Controlled TLS/Worker/Git/HTTP/model fixtures do not establish
live-provider quality, WAN availability or completed external deployment.

The existing account-dependent gates remain deferred, including the earlier rejected
`models.opencode.ai` destination. Preserve its rejection; do not retry through another route or
alter provider credentials/mandatory policies. Packages remain unsigned development candidates,
with manual complete-package replacement and isolated data recovery. The original M12 acceptance
did not itself merge the milestone stack or publish a release. The later authorized integration is
recorded separately and creates no cloud resources, payments or hosted deployment.

M12's scoped implementation/acceptance and M13's verified development-preview delivery are closed.
The accepted source, original package bytes, draft state and deferred provider destinations remain
recorded separately. Public-distribution attribution, signing, notarization, automatic updates and
real-provider acceptance remain open gates. This completed draft scope does not provision paid/public
runtime services or turn fixture passes into live-provider acceptance.

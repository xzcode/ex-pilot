# Development roadmap

## Current Web and standalone mobile client track

The user selected independent Android and iOS apps alongside Web on 2026-12-19. This implementation
adds local workspace search and task filters, a scoped Web/phone task workbench with conversation,
results and activity views, and explicit task creation/follow-up from newly authorized devices.
Kotlin Android and SwiftUI iOS apps provide native connection and lifecycle handling around the
shared HTTPS task client. The execution host and its project/runtime authorization remain in charge.

The new `allowTaskCreation` capability defaults to false; existing VIEWER/OPERATOR devices do not
gain submission authority. Schema 15 preserves existing grants and audit history. Current product
versions remain `0.17.0-SNAPSHOT` / `0.17.0`; earlier schema numbers below describe historical gates.
See [Web/mobile scope](dual-client-experience.md), [native platform delivery](mobile-client.md) and
[exact verification status](verification/dual-client-experience.md) for implementation and acceptance.
APK development delivery, iOS simulator/device compilation, Apple-signed distribution, physical
device testing, live-provider execution and a reachable hosted service retain separate outcomes.

**This Web/mobile implementation's scoped development gates are complete** at source
[`e0e4208d5b2e3d517c9a94a834d58296cc319995`](https://github.com/xzcode/ex-pilot/commit/e0e4208d5b2e3d517c9a94a834d58296cc319995):
all four core jobs, all four desktop-package jobs and both mobile jobs passed on their first
attempt. Linux passed 488 Java tests, 46 browser cases and 119 packaged smoke groups; the two Macs
and Windows passed their documented platform-specific checks with skips reported separately.
All 11 Web screenshots and the native connection-screen evidence were reviewed. Android and iOS
each passed seven policy tests and actual emulator/simulator installation and launch checks.

Mobile **0.1.0-preview.1** artifacts now include the installable debug-signed Android APK, iOS
Simulator app and unsigned device archive. [The final verification record](verification/dual-client-experience.md)
contains downloads and exact source/result identities. This completes the implemented preview
scope; physical-phone authenticated tasks, a reachable deployment and signed distribution remain
separate delivery gates. The historical M17 product scope below is not marked complete by these
results.

## Prior interface refresh

The 2026-12-19 UI follow-up unifies the existing workspace and remote supervision screens, improves
Agent selection, composer/navigation/approval visibility, settings filtering and keyboard/modal focus.
It uses the existing EX Agent API adapter without changing execution authority. Final implementation
source is [`4e08fdbe0bb63bdf41e399fb96de4a5d06313cd1`](https://github.com/xzcode/ex-pilot/commit/4e08fdbe0bb63bdf41e399fb96de4a5d06313cd1).
The rendered review also corrected short-screen composer/About clipping and empty-welcome scroll
restoration. A deterministic SQLite regression covers the internal wait/cancel event-ordering fix.
See the [interface guide](interface-refresh.md) and [exact verification status](verification/interface-refresh.md)
for the current core/browser/native results, artifact identities and explicit platform limitations.
Both exact-source CI workflows passed all four targets on attempt 1; the final Linux reports contain
479 passing Java tests and all 40 passing browser cases. Final-source representative screenshots were inspected.
The four desktop packages are CI artifacts; this change does not publish another EX Pilot release.
The historical M17 first-slice results below retain their own source and scope.


## Current M17 workspace UI redesign — first slice scoped gates passed

The user approved starting M17 on 2026-12-04 after installing the desktop preview, and also
requested correction of the inset macOS Dock icon. The first slice implements a clearer workspace
over the existing execution APIs. It does not mark the whole proposed M17.1–M17.10 scope complete.
The first implementation is merged through [PR #22](https://github.com/xzcode/ex-pilot/pull/22).
The accepted first-slice package source and embedded revision are
[`e3042df5be723540256df40cb693120043c8341d`](https://github.com/xzcode/ex-pilot/commit/e3042df5be723540256df40cb693120043c8341d),
with independent [core/browser](https://github.com/xzcode/ex-pilot/actions/runs/47276601671) and
[native](https://github.com/xzcode/ex-pilot/actions/runs/47276601882) push-to-master runs passing on
attempt 1 with fresh execution on all four targets. All 28 Linux browser cases passed (25 rendered
page flows and three client-state checks), and seven final-source CI screenshots were inspected.
**The first slice's scoped account-independent gates have passed; the full M17 scope is not complete.** Earlier candidate
`0321ad3…` was not accepted after a hidden-DOM browser assertion race; the follow-up changes only
that test's navigation postconditions. [M17 verification](verification/m17.md) retains the failure
and correction. M17 preview preparation and user-Mac acceptance remain separate next steps.
Current development versions are `0.17.0-SNAPSHOT` / `0.17.0`, milestone M17, with schema 12 and
native protocol 0.7.0/checkpoint v3 unchanged. M16 preview.3 was prepared from its separate 0.16
source; this version change does not retarget those packages or their release evidence.

| M17 area | First-slice implementation | Acceptance evidence / remaining work |
| --- | --- | --- |
| M17.1 Design system | Shared workspace spacing, typography, navigation controls, empty states and theme surfaces | Final-source screenshots inspected in all four themes; user-machine appearance remains separate |
| M17.2 Desktop frame | Project sidebar, conversation, optional execution inspector, pointer/keyboard pane resizing; macOS hidden title text with native controls retained | Four-target native gates passed; real Mac Dock, title-bar and Gatekeeper checks remain |
| M17.3 Project/session navigation | Welcome states, paginated project filtering, session tabs, in-page drafts and reading-position restoration | Final-source workspace/navigation tests passed; document reload still clears local tab snapshots |
| M17.4 Chat | Streamed Markdown/tool presentation, explicit run states, message/code copying and code wrapping | Final-source browser checks and chat screenshots passed review; live-provider quality remains separate |
| M17.5 Composer | Existing model/session selection and approval policy displayed with the task input; Cmd/Ctrl+Enter | Attachment API and attachment review are not implemented |
| M17.6 Files and changes | Existing recorded artifacts remain available in the inspector | Workspace file tree, scoped file API and full diff editor are not implemented |
| M17.7 Execution details | Overview, activity and output views reuse approvals, checkpoint recovery, usage and plan evidence | Interactive PTY terminal is not implemented; activity remains event/log viewing |
| M17.8 Collaboration | Existing M16 collaboration and M7 workflow controls have dedicated navigation | Further task/dependency visualization remains subsequent work |
| M17.9 Settings and adaptation | Settings navigation, English/Chinese, system preferences, four themes and responsive layout | Final-source theme/mobile/pane navigation checks passed; user-machine behavior remains separate |
| M17.10 Acceptance | Independent master core/native passed on all four targets; 28 Linux browser cases and seven inspected CI screenshots | First-slice scoped account-independent acceptance passed; user-Mac acceptance and the unimplemented product features remain open |

The macOS icon export removes extra padding around the retained brand mark; its source-level
checks and remaining Dock review are described in [macOS icon framing](macos-icon.md). This does
not add Developer ID signing or notarization. [M17 verification](verification/m17.md) separates
local observations, final-source CI acceptance and pending user-machine checks; the [workspace guide](m17-workspace.md)
describes the implemented navigation.

The verified [v0.17.0-preview.1 draft](https://github.com/xzcode/ex-pilot/releases/tag/untagged-1e3961d4e5dd5edc462c)
was prepared by [workflow 47280175278](https://github.com/xzcode/ex-pilot/actions/runs/47280175278)
on attempt 1 with nine uploaded assets; the four package SHA-256 values match the accepted native
artifacts. It remains a draft prerelease with `published_at: null`; public publication is pending.
Keep the M16 preview.3 source, request and assets separate.
The next product work is prioritized as follows; none is implemented by this UI slice:

1. **Workspace files and diff review:** provide a scoped file API and a file/change view so the
   operator can inspect what an Agent changed before applying or accepting the result.
2. **Attachments with input review:** add actual upload and task-input handling for screenshots
   and documents, with a reviewable selection before submission.
3. **Interactive PTY terminal:** add command input and observable process start/stop, preserving
   workspace authority and process ownership. Its lifecycle work follows the two review/input features.

## Accepted M16 Agent collaboration

M16 implements reviewed model-generated task graphs, dynamic allocation among selected Agents,
queued reassignment, stopped-node takeover with retained attempt history and explicit local Git
integration. Application/package versions are `0.16.0-SNAPSHOT` / `0.16.0`, schema 12; native protocol
0.7.0/checkpoint v3 is unchanged. **M16.1–M16.10 implementation and scoped account-independent
acceptance are complete**, merged through [PR #17](https://github.com/xzcode/ex-pilot/pull/17).
Accepted package source and embedded revision
[`52162094f9443106ed13f7345201e4afbdb4a62a`](https://github.com/xzcode/ex-pilot/commit/52162094f9443106ed13f7345201e4afbdb4a62a)
passes independent master [core](https://github.com/xzcode/ex-pilot/actions/runs/47031510486)
and [native](https://github.com/xzcode/ex-pilot/actions/runs/47031510600) gates on attempt 1 with
fresh executions on all three platforms. All 25 Linux browser-suite cases pass, comprising
22 rendered page flows and three client-state checks; six final-master Collaboration screenshots
were individually inspected. [M16 verification](verification/m16.md) records source identities,
executed gates, artifact checks and retained limitations; the [collaboration guide](agent-collaboration.md)
explains operation. Development-version compatibility, real-provider quality and user-machine
acceptance remain outside this milestone's scoped gates.

## Accepted M15 Harness enhancement

M15 implements project-scoped notes with explicit selection and frozen execution context,
observable native request budgets and compaction, revisioned model-reported plans and finite
confirmed-error feedback. Application/package versions are `0.15.0-SNAPSHOT` / `0.15.0`, schema 11
and native protocol 0.7.0/checkpoint v3. **M15.1–M15.10 implementation and scoped account-independent
acceptance are complete**, merged through [PR #16](https://github.com/xzcode/ex-pilot/pull/16).
Accepted package source and embedded revision
[`ef54843bec34a60892521ee02c01d2bf15ad7e0d`](https://github.com/xzcode/ex-pilot/commit/ef54843bec34a60892521ee02c01d2bf15ad7e0d)
passes independent master [core](https://github.com/xzcode/ex-pilot/actions/runs/47011154195)
and [native](https://github.com/xzcode/ex-pilot/actions/runs/47011154213) gates on attempt 1 with
fresh executions on all three platforms. [M15 verification](verification/m15.md) records exact
sources, execution attempts, platform coverage and inspected artifacts/screenshots; the
[Harness guide](harness-enhancement.md) explains operation and earlier-checkpoint incompatibility.

## Accepted M14 Agent workbench

M14.1–M14.10 implement graphical provider/model settings, installed-runtime discovery, private
encrypted configuration, reviewed conversation follow-ups, reusable Agent templates, audited native
permission policies, compatible model selection, reported usage/cost estimates and streamed
Markdown/tool chat. The accepted M14 versions are `0.14.0-SNAPSHOT` / `0.14.0`, schema 10. Implementation
and the scoped account-independent acceptance gates are complete, integrated through
[PR #15](https://github.com/xzcode/ex-pilot/pull/15). Package source
[`d82fb304ee3759c1a2f083ff041abaae816445bd`](https://github.com/xzcode/ex-pilot/commit/d82fb304ee3759c1a2f083ff041abaae816445bd) passes independent master
[core](https://github.com/xzcode/ex-pilot/actions/runs/46962306937) and
[native](https://github.com/xzcode/ex-pilot/actions/runs/46962307020) gates.
[M14 acceptance](verification/m14.md) records PR and master results separately; the
[workbench guide](agent-workbench.md) documents persistent and immutable configuration behavior.
The DEVELOPMENT channel, unsigned/non-notarized packages, manual updates and deferred real-provider
account gates remain explicit. The accepted M13 draft still identifies its original source and assets.

## Accepted earlier milestones

The EX Pilot naming follow-up repairs the post-M12 branding regression and normalizes public
desktop downloads while retaining installation/data compatibility. Its current-source acceptance
is tracked separately in [branding verification](verification/branding.md); the historical M12
results below are not substituted for the renamed source's gates. M3–M12 and the branding follow-up
are now integrated into `master` through PR #12, with all ten milestone PRs merged. The
[integration record](verification/integration.md) identifies the source-tree comparison and separate
final-master CI. **M13's scoped verifiable preview distribution and draft acceptance are complete.**
The offline artifact verifier/assembler and explicitly invoked workflow preserve the DEVELOPMENT
channel, unsigned/non-notarized packages and existing product versions. Implementation is merged
through PR #13 after complete PR acceptance, and the independent final-master core/native gates
also pass on all three platforms. [Draft preparation 46916597811](https://github.com/xzcode/ex-pilot/actions/runs/46916597811)
passes on attempt 1 and produces the verified
[v0.12.0-preview.1 draft](https://github.com/xzcode/ex-pilot/releases/tag/untagged-2d96b37c7aa76b9edb33)
with all eight assets; it remains unpublished. This slice also closes seven confirmed review findings
in execution ownership, cancellation, submission recovery, Git evidence and native tool request
construction. [M13 verification](verification/m13.md) records the actual source, publisher revision,
run attempts and uploaded asset evidence separately from the integration baseline.

Milestones are acceptance gates, not delivery-date promises. Status: **M1 complete; M2/M3 real-provider gates deferred; M3 implementation/native package gates passed; M4 native harness implementation and local-fixture gates passed, live-model acceptance deferred; M5 context/recovery implementation and account-independent gates passed; M6 implementation and all account-independent gates passed, including three-platform core CI and native packages; M7 local multi-agent implementation and all account-independent gates passed, including final-source three-platform core CI and native packages; M8 secure remote Worker implementation and all account-independent gates passed, including final-source three-platform core CI and actual native package lifecycles. M9 authenticated remote human supervision implementation and all scoped account-independent gates passed, including final-source three-platform core CI and actual native package lifecycles; M10 engineering automation implementation and all scoped account-independent gates passed, including final-source three-platform core CI, all twelve Linux browser cases and actual native package lifecycles; M11 quality/productization implementation and all scoped account-independent acceptance gates passed, including final-source three-platform core CI, all sixteen Linux browser cases and actual native package lifecycles; M12 team governance and commercial-service foundation implementation and all scoped account-independent gates passed, including final-source three-platform core CI, all eighteen Linux browser cases and actual native package lifecycles; M13 scoped development-preview delivery and verified draft acceptance complete; M14 Agent workbench implementation and all scoped account-independent gates passed, including three-platform core/native acceptance and 21 Linux browser cases; M15 Harness enhancement implementation and all scoped account-independent gates passed, including independent three-platform master core/native acceptance and 23 Linux browser cases; M16 Agent collaboration implementation and all scoped account-independent gates passed, including independent three-platform master core/native acceptance and 25 Linux browser-suite cases (22 rendered page flows and three client-state checks)**. On 2026-12-01 the user could not provide the related accounts and explicitly authorized proceeding to M4. This is a development-order decision, not a retroactive live acceptance pass. See [M16 verification](verification/m16.md), [M15 verification](verification/m15.md), [M14 verification](verification/m14.md), [M12 verification](verification/m12.md), [M11 verification](verification/m11.md), [M10 verification](verification/m10.md), [M9 verification](verification/m9.md), [M8 verification](verification/m8.md), [M7 verification](verification/m7.md), [M4 verification](verification/m4.md), the [M2 verification record](verification/m2.md), [M1 verification record](verification/m1.md), [historical M0 record](verification/m0.md) and [handoff](handoff.md).

| Stage | Scope | Acceptance gate |
| --- | --- | --- |
| M0 — complete | Repository baseline, architecture, ADRs, build scaffolding | Six modules, documented runtime contract, clean build, packaged smoke, reproducible JARs and Apache-2.0 |
| M1 — complete | Domain, local persistence, control API, fake runtime, CLI | Create project/session/run; stream typed events; approve, cancel, restart and retain/replay committed history |
| M2 — real gate pending | Optional Codex adapter, local execution, durable evidence and workspace ownership | Execute a real coding task in an authorized test repo, show diff and actual test output, handle cancellation and provider failure |
| M3 — implementation candidate; acceptance gates open | Claude Code / OpenCode adapters, desktop/Web UI | Multiple projects and sessions, runtime capability discovery, Git worktree workflow, approvals, reconnect and consistent UI |
| M4 — implementation/local gates passed; live gate deferred | Native harness foundation | Direct model API, typed tool loop, scoped file and named host-command tools, streaming, budget and cancellation |
| M5 — implementation/account-independent gates passed | Native context and durable recovery | Context compaction, interrupted-run recovery, idempotency policy and regression scenarios |
| M6 — implementation/account-independent gates passed | MCP, Skills and repository instructions | Explicit trust boundaries, dynamic tool discovery, versioned skills and instruction precedence |
| M7 — implementation/account-independent gates passed | Local multi-agent scheduling | Atomic dependency graph, bounded concurrency, separate workspaces, conflict evidence and verification history |
| M8 — implementation/account-independent gates passed | Secure remote worker | Authenticated enrollment, pinned TLS, durable leases/evidence, heartbeat, revocation and retained workspace claims |
| M9 — implementation/account-independent gates passed | Remote/Web/mobile control | Authenticated multi-device run supervision, approvals, logs, artifacts and cancellation |
| M10 — implementation/account-independent gates passed | Engineering automation | Build/test/review pipeline, milestone tracking, scoped Git/CI/deployment integrations |
| M11 — implementation/account-independent gates passed | Quality and productization | Verified cross-platform packages, localization/themes, manual upgrades and isolated recovery, adapter contracts and independently verified fixture tasks |
| M12 — implementation/account-independent gates passed | Team governance and commercial-service foundations | Enforced resource/member policies, fixed observed usage, and an explicit hosted-service/billing integration evaluation |
| M13 — scoped preview delivery and draft acceptance complete | Verifiable preview distribution | Verified exact-source master artifacts, unchanged three-platform packages, truthful development metadata and an observed eight-asset draft prerelease with matching server digests |
| M14 — implementation/scoped account-independent gates passed | Agent workbench | Persisted graphical provider/model/template configuration, audited native policies, reviewed model-switching follow-ups, observed usage and streamed chat; three-platform core/native acceptance and 21 Linux browser cases |
| M15 — implementation/scoped account-independent gates passed | Harness enhancement | Project memory and frozen reviewed context; bounded native compaction, persistent plans and confirmed-error correction; independent three-platform master core/native acceptance and 23 Linux browser cases |
| M16 — implementation/scoped account-independent gates passed | Agent collaboration | Reviewed task decomposition and allocation, queued reassignment, stopped-node takeover, retained history and explicit local Git integration; independent three-platform master core/native acceptance and 25 Linux browser-suite cases |
| M17 — first UI slice scoped account-independent gates passed | Conversation workspace, session tabs, settings, execution inspector and macOS icon framing | Four-target independent master core/native, 28 Linux browser cases and seven inspected CI screenshots; real Mac checks and file/diff, attachment and PTY work remain open |

Security, observability, accessibility and validation are continuous requirements, not deferred until late milestones. Do not claim a stage complete if critical real-world acceptance is missing.

## M0 implementation checklist

- [x] Product direction and repository initialization.
- [x] Proposed architecture and milestone definitions.
- [x] Select Apache-2.0 and record the dependency policy.
- [x] Create the Maven parent and six modules: domain, runtime SPI, stub, control, server and CLI.
- [x] Add the deterministic test runtime and a Linux/Windows/macOS CI workflow.
- [x] Add development setup, four architecture decisions, the threat model and handoff notes.
- [x] Verify a clean build: 36 tests, zero failures/errors/skips; packaged CLI/HTTP smoke passed.
- [x] Repeat clean packaging without rerunning tests; both executable JAR SHA-256 values are unchanged in the same environment.

M0 delivered the runnable engineering foundation. Its original HTTP demo still returns a collected, non-persistent JSON result; the separate M1 execution API provides the durable workflow.

## M1 implementation checklist

- [x] Add SQLite storage, versioned/checksummed migrations, transactional state/events and single-process database ownership.
- [x] Persist and query projects, sessions, run inputs, attempts and approvals through HTTP and CLI.
- [x] Dispatch queued work with bounded concurrency and one executing attempt per session.
- [x] Read ordered events through JSON pages and SSE; reconnect using retained sequence IDs.
- [x] Exercise approval, cancellation and linked explicit retries through deterministic fixture scenarios.
- [x] Pause interrupted work on restart, expire stale approvals and preserve completed history.
- [x] Pass automated tests, five foundation smoke groups and six durable-workflow smoke groups, including a forced JVM termination and restart against the same database; exact counts are in the verification record.
- [x] Extend the Ubuntu/Windows/macOS workflow to run both packaged smoke scripts and retain reports/artifacts.

M1 validated the local control plane using a fixture with no model calls, shell execution or project-file modification.

## M2 implementation and remaining acceptance

- [x] Add a separate optional Codex app-server adapter; retain the default offline stub and disable Codex execution by default.
- [x] Discover installation/login status without storing credentials; report separately that startup/model access are unverified.
- [x] Require an explicit grant for an existing canonical workspace and serialize external writers across sessions.
- [x] Validate protocol correlation, effective sandbox policy and inherited optional capabilities before submitting the task.
- [x] Persist bounded text/tool output, scoped file-change approvals, diff artifacts and checksums through the durable API.
- [x] Record cancellation requests before cleanup; publish terminal results only after observed owned processes stop.
- [x] Preserve durable workspace guards across crashes and unconfirmed cleanup; require explicit stopped-process reconciliation.
- [x] Add deterministic process/protocol tests, migration coverage, HTTP/CLI smoke and an opted-in real coding acceptance script.
- [ ] Pass the real Codex coding task, independent verifier, actual cancellation and injected process-failure gate on a supported host.

The current host has an authenticated Codex installation but a read-only managed Codex home.
App-server requires a writable installation identifier there, so the live gate remains blocked.
Do not change credentials or mandatory policies to bypass this boundary, and do not count
fixture success as completion of M2. Exact observations and results are in the verification record.

## Development policy

Prefer vertical slices to placeholder modules. Each milestone should deliver a coherent feature, not an isolated decorative UI or speculative infrastructure. Keep evidence of integration results and state explicitly what was not tested. English default README and Chinese alternative; application locale follows system by default.

## Product model

Proposed: free local-first client, bring-your-own authorized provider credentials, optional paid cloud execution and team services. Project source is Apache-2.0. Pricing and trademark availability remain undecided; no paid service is currently offered by this repository.

## M3 implementation and acceptance checklist

- [x] Implement Claude Code stdio and OpenCode ACP adapters, disabled by default, with explicit capability/status discovery.
- [x] Bridge supported scoped file-change approvals, streaming/tool events, cancellation and process failure to the durable control API.
- [x] Add managed worktree creation, separate project/session association and independent workspace grants.
- [x] Reject dirty/occupied/unmanaged cleanup, preserve branches/history and reconcile interrupted worktree operations explicitly.
- [x] Provide paginated Web worktree controls, runtime capabilities, themes/locales, approvals and durable reconnect.
- [x] Provide native Tauri packaging with a bundled Java runtime, owned local service and normal-shutdown behavior.
- [ ] Finish independently verified real Claude Code and OpenCode coding, cancellation and process-failure gates.
- [x] Complete final installed-package startup/restart on Linux, Windows and macOS, plus the actual Linux WebView workflow; exact platform/UI coverage is in the verification record.

The [M3 verification record](verification/m3.md) separates JVM/fixture tests, real-browser and native
package checks, actual CLI handshakes and live model tasks. A blocked provider account is not a passed
model task. The current OpenCode live gate additionally requires the explicit external-destination
authorization described in [its reviewable input scope](verification/m3-live-scope.md); an automatic
approval rejection must not be bypassed through another execution route. Signed/notarized
distribution remains a separate gate; M11 below records the implemented packaging, manual upgrade
and data protection scope.

## M4 implementation and acceptance checklist

- [x] Add an independent `native-api` runtime using direct streaming Chat Completions HTTP and typed model/tool messages.
- [x] Require complete normal finish, valid usage and DONE before returning tools; reject malformed/ambiguous/truncated responses without retries or endpoint fallback.
- [x] Add bounded directory/file tools and complete single-use write approvals with snapshot/identity checks and change artifacts.
- [x] Add individually approved operator-configured named commands with exact fixed argv, bounded output/time and observed owned-process cleanup.
- [x] Enforce model-turn/tool/request/response/output/time budgets and persist typed per-turn/cumulative provider usage.
- [x] Integrate runtime discovery, destination disclosure, server configuration, CLI and English/Chinese Web views.
- [x] Pass Java tests, actual loopback-model file/command/approval/cancel/restart checks and a real browser native workflow.
- [ ] Pass a separately scoped real-model coding/verification/cancellation gate when accounts and destination authorization are available.

The [native guide](native-harness.md) states the exact boundaries: POSIX scoped file profile,
trusted foreground commands with host permissions, no OS sandbox, no exact pre-request spending
guarantee and no remote billing-stop acknowledgment. The Java 21 macOS/Windows profiles explicitly refuse unsupported file execution.
The existing desktop packaging goal remains separate. No previously blocked provider destination
was contacted. Context compaction and native checkpoint/idempotency work are delivered in M5; multi-agent
scheduling remains M7.

## M5 implementation and acceptance checklist

- [x] Compact older complete exchanges locally under an encoded request-byte budget; preserve original instructions, recent tool/result pairing, identities and cumulative budgets.
- [x] Persist versioned, checksummed context images and model/tool intents; atomically commit a completed operation and its next checkpoint.
- [x] Support cooperative checkpoint pause and explicit continuation as a new linked attempt after stopped-process reconciliation and current-workspace review.
- [x] Refuse continuation after uncertain in-flight operations, cancellation, changed configuration/scope, malformed images or consumed source checkpoints.
- [x] Deduplicate start/retry/resume requests durably, including concurrent requests, lost responses and restarts.
- [x] Expose checkpoint status, pause, recovery and retained-request checks in Web and CLI with English/Chinese UI.
- [x] Pass 184 Java tests, 34 packaged groups and all 3 browser flows locally; record the actual corrections and limits.
- [x] Complete three-platform core CI and installed native-package regressions at the accepted implementation source; exact coverage and one Linux dependency-download retry are recorded in M5 evidence.

See [context and recovery](context-recovery.md) and [M5 verification](verification/m5.md). Local
compaction is lossy and introduces no summarizing model call. Unknown external effects cannot be
made transactional with SQLite; they require inspection and are never silently replayed. Earlier
account/destination-dependent gates remain deferred. M6 extends this foundation with MCP, Skills and repository instruction precedence below.


## M6 implementation and acceptance checklist

- [x] Add explicitly configured MCP 2025-11-25 stdio tools with bounded pagination, strict protocol/schema validation, allowlists and catalog identities.
- [x] Require independent approval for host-program startup and each exact MCP call; preserve owned cleanup and uncertain-operation refusal.
- [x] Load bounded scoped AGENTS.md sources and exact-version/SHA-256-pinned selected Skills with explicit precedence and no automatic scripts or permission grants.
- [x] Preserve activated Skill bodies through compaction/continuation, bind source/configuration changes, and verify live catalog compatibility before further model/tool work.
- [x] Expose authorized metadata-only HTTP/CLI/Web inspection with English/Chinese UI and no process/model side effects.
- [x] Pass 216 Java tests, 43 packaged groups, 5 Node guard checks and all 4 browser flows locally; focused MCP verification also passes after final validation changes.
- [x] Complete exact-source Linux/Windows/macOS core CI: Linux 216 Java/43 packaged/4 browser, Windows/macOS 176 Java plus 40 explicit skips and 22 packaged groups; all platforms pass 5 Node checks and actual standalone MCP protocol tests.
- [x] Pass actual Windows NSIS installation and macOS ARM64 application lifetime regressions at the same implementation source.
- [x] Pass the single unchanged-source Linux package retry after independently verifying the pinned GStreamer dependency, including actual installed lifetime and native WebView checks.

See [extensions](extensions.md) and [M6 verification](verification/m6.md). The implementation is a
pinned local stdio subset and a bounded local source profile; it does not claim full MCP/Skills
interoperability or change earlier live-provider acceptance. Source guidance and tool metadata
never authorize execution. Native v2 images deliberately refuse M5 v1 continuation. M7 multi-agent
scheduling is delivered below.


## M7 implementation and acceptance checklist

- [x] Persist the complete DAG, nodes, runs and idempotency identity atomically with cycle, identity and workspace validation.
- [x] Enforce prerequisites, per-graph/global concurrency and independent canonical workspaces; keep approval and actual cleanup inside ownership.
- [x] Freeze failed/paused graphs, cancel queued nodes before active cleanup, and preserve uncertain work/guards and completed history on restart.
- [x] Prevent detached node retry/resume and project aliases from bypassing graph scheduling or reserved workspaces.
- [x] Capture real Git file changes and conservative overlaps with checksummed append-only tool/artifact evidence; retain explicit integration review.
- [x] Provide HTTP/CLI and English/Chinese Web graph creation, supervision, node navigation, cancellation, lost-response retrieval and report history.
- [x] Repair exited-PID process ownership and fast-exit races across Git/runtime cleanup; preserve refusal of unknown ownership and match capture client deadlines to the server budget.
- [x] Complete final-source Linux/Windows/macOS core CI: Linux 257 Java/49 packaged/6 browser; Windows/macOS 217 Java plus 40 explicit skips and 27 packaged groups; all platforms pass Vue build and 5 Node checks.
- [x] Pass final-source Windows NSIS installation, macOS ARM64 application lifetime, and Linux extracted Debian-package lifetime plus native WebView acceptance; exact source, artifacts and prior corrections are recorded in M7 evidence.

See [multi-agent workflows](multi-agent.md) and [M7 verification](verification/m7.md). All-successful
graphs remain REVIEW_REQUIRED. Dependencies order execution; code integration and integration tests
remain explicit. Earlier live-provider gates are unchanged. M8 extends the execution boundary below.

## M8 implementation and acceptance checklist

- [x] Add a separate opt-in TLS Worker listener, private server identity, short-lived one-use enrollment and hashed Worker credentials; keep the management API loopback-only.
- [x] Provide an outbound standalone Worker with pinned server identity, explicit canonical workspace aliases and fixed runtime profiles; keep credentials and state outside execution roots.
- [x] Bind local projects explicitly to a Worker workspace/profile and retain existing controller run/session/workspace ownership with one unresolved lease per Worker.
- [x] Persist generation/boot identity, ordered evidence ACKs, approval decisions and final cleanup proofs; deduplicate retained frames without replaying execution.
- [x] Bound complete HTTP responses, heartbeat deadlines and cancellation; preserve uncertainty after disconnect, revoke, expiry or restart, including final-proof publication races.
- [x] Retain Worker-local guards and host workspace claims across process loss, and refuse a second state directory that overlaps unresolved work; require host inspection before controller reconciliation.
- [x] Provide HTTP/CLI and English/Chinese Web enrollment, binding, Worker/lease inspection, existing run navigation, revocation and explicit recovery.
- [x] Complete local Linux gates: 294 Java tests, 57 packaged groups, five Node checks, Vue build and seven browser flows, including real TLS/separate-process native fixture actions and two-sided crash recovery.
- [x] Complete final-source Linux/Windows/macOS core CI at `a70acdbc1cec26154ff43a2e5e8bc7cbd649b319`: Linux 294 Java/0 skips/57 packaged/7 browser; Windows 253 Java/41 explicit skips/33 packaged; macOS 254 Java/40 explicit skips/33 packaged; all platforms pass Vue build and 5 Node checks.
- [x] Pass final-source Linux extracted Debian lifecycle and four native WebView flows, Windows NSIS installation and actual installed lifecycle, and macOS ARM64 application lifecycle including stable-origin restart; source-tree equality, successful jobs and unchanged-source infrastructure retries are recorded in M8 evidence.

See [remote Workers](remote-workers.md) and [M8 verification](verification/m8.md). The profile trusts
the Worker and its host user and does not attest software or create an OS sandbox. Workspaces are
bound explicitly without automatic copying or reassignment. M7 DAGs remain local; remote MCP and
checkpoint continuation are not enabled. Linux exercises actual native file/command work against
the loopback model fixture; Windows/macOS exercise portable TLS/stub behavior and explicitly refuse
unsupported native file execution. The same-host gates do not establish WAN availability or
real-provider quality. Packages remain unsigned development candidates, and earlier live-provider
gates remain deferred. M9 adds authenticated remote/Web/mobile supervision below.

## M9 implementation and acceptance checklist

- [x] Add a separate default-off HTTPS human console with an exact configured origin, private TLS identity and an explicit supervision route allowlist; retain loopback management and independent Worker credentials.
- [x] Pair individually named devices through expiring one-use local invitations; bind immutable VIEWER/OPERATOR roles and explicit project IDs, store only credential hashes and enforce absolute expiry.
- [x] Recheck role, scope and revocation on every operation and event page; scope indirect session/run/approval/artifact IDs and serialize remote actions against device revocation without reversing store/dispatch lock order.
- [x] Use protected host-only cookies, same-origin metadata and session-bound CSRF; bound request bodies, complete encoded JSON/text/SSE output, exchanges and concurrent streams.
- [x] Reuse existing approval/cancellation and durable event/artifact history; retain uncertain cleanup and local whole-graph cancellation for M7 nodes.
- [x] Provide local CLI/Web invitation, device and audit management plus an English/Chinese responsive remote console with explicit read-only roles, reconnect, logout and protected-state clearing.
- [x] Repair stale-response authentication races, serialize logout against same-page re-pairing, and record mutation request/observed outcome without claiming atomic external effects.
- [x] Pass the full local Java gate (317 tests) and all ten new packaged real-HTTPS groups, including actual controlled file approval, process cleanup, durable restart and simultaneous supervision of a separate M8 Worker.
- [x] Complete all 67 local packaged groups, the seven existing browser flows, three client-state checks and the corrected M9 mobile/device flow; record the combined-run/focused-rerun distinction and inspect English/Chinese mobile layouts.
- [x] Complete exact-source core CI at `3bbf2cfa2559f54f82c3e7286dd717941e93ea4e`: Linux 317 Java/0 skips/67 packaged/8 browser flows plus 3 client checks; Windows 276 Java/41 skips/43 packaged; macOS 277 Java/40 skips/43 packaged; all platforms pass Vue and 5 Node checks plus all ten M9 groups.
- [x] Pass actual Linux extracted Debian lifecycle and four WebView checks, Windows NSIS installed lifecycle and macOS ARM64 application lifecycle on the same source/tree; retain original successful jobs, candidate artifact ZIP hashes and one same-source retry of each initially unassigned macOS job.

See [remote human access](remote-access.md), [ADR 0008](adr/0008-authenticated-remote-supervision.md)
and [M9 verification](verification/m9.md). The mobile target is responsive Web; a native mobile app,
hosted relay, offline cache, public deployment and WAN availability are outside this gate. Existing
real-provider and trusted-Worker limits remain unchanged. M10 engineering automation is tracked below.


## M10 implementation and acceptance checklist

- [x] Add an opt-in host catalog with fixed BUILD/TEST/REVIEW argv and separate Git/CI/deployment profiles.
- [x] Atomically create immutable source/configuration-bound execution, dedicated session and run; reject generic start, retry, resume and DAG bypasses.
- [x] Approve each exact action locally, persist intent before effects, and preserve paused uncertainty/guards without automatic replay.
- [x] Retain source/output/receipt evidence; require explicit append-only review and revision-checked milestone acceptance.
- [x] Implement exact-index commit, non-force exact-SHA push and a bounded single-request HTTPS POST adapter with dedicated environment credentials.
- [x] Add local HTTP/CLI and English/Chinese UI, durable submission recovery and explicit process/target reconciliation.
- [x] Refuse engineering approval/cancellation through existing M9 remote operator routes.
- [x] Pass the final local 334-test Java clean gate with zero failures/errors/skips, then all 77 packaged groups again, including ten M10 groups using actual commands, Git, HTTP and HTTPS authority checks, lost response and forced JVM loss; pass the Vue build and five Node checks.
- [x] Complete exact-source core CI at `39a6876f2a491bc913d2d6d1c3cb559946376fb4`: Linux 334 Java/0 skips/77 packaged; Windows 293 Java/41 skips/53 packaged; macOS 294 Java/40 skips/53 packaged; all platforms pass Vue, five Node checks and all ten M10 groups.
- [x] Pass all twelve Linux browser cases (nine rendered flows and three client-state checks) in one complete run and visually inspect the actual English desktop/Chinese mobile engineering success screenshots.
- [x] Pass actual Linux extracted Debian lifecycle and four WebView checks, Windows NSIS installation/installed lifecycle and macOS ARM64 application lifecycle on the same source/tree; record actual jobs and candidate/evidence artifact digests. Both final workflows pass on attempt 1.

See [engineering automation](engineering-automation.md), [ADR 0009](adr/0009-engineering-automation.md)
and [M10 verification](verification/m10.md). A receipt does not establish a remote CI pass or a
completed deployment. Live account/provider gates remain separately deferred. M11 quality and
productization is recorded below.


## M11 implementation and acceptance checklist

- [x] Unify product/package version 0.11.0, build-owned source metadata and a local redacted About/CLI summary; keep runtime protocol versions independent.
- [x] Verify the complete native package resource inventory, checksums, required runtime/service/CLI files, platform/architecture/version and recorded build revision before Java starts.
- [x] Bundle offline CLI data tools with the platform Java runtime; preserve exact Java/Rust/runtime dependency notices.
- [x] Preflight schema/history read-only and create a consistent verified snapshot before an older nonempty schema migrates; preserve migration rollback and prior history.
- [x] Add stopped-database inspection, new-destination backups and checksum-selected isolated recovery copies, with private permissions and no old-queue/device reactivation.
- [x] Enforce verifiable single-link database identity, including native Windows metadata, so aliases cannot select the wrong WAL.
- [x] Share EN/ZH/system-language and four-theme preferences across panels/tabs without sharing authentication; localize dates/accessibility names and provide keyboard/mobile About behavior.
- [x] Add a versioned three-adapter contract/task evaluator using actual Git edits, separate approvals and an independent verifier; distinguish false success, expected negative cases, platform refusal and live-account prerequisites.
- [x] Complete local regressions and final-source three-platform core CI: Linux 342 Java/0 skips/83 packaged groups; Windows 301 Java/41 skips/59 packaged groups; macOS 302 Java/40 skips/59 packaged groups. Pass all sixteen Linux browser cases and visually inspect the four-theme/Chinese-mobile success screenshots.
- [x] Complete final-source actual native package lifecycles on Linux, Windows and macOS, including bundled-Java/CLI data-upgrade gates and four Linux native WebView checks; record actual execution jobs and artifact identities.

Accepted source [8ff15d30](https://github.com/xzcode/ex-pilot/commit/8ff15d30fd1f16384d87c3c3ecc53973d245aa3a)
passes [core CI](https://github.com/xzcode/ex-pilot/actions/runs/46805409032) and
[native package CI](https://github.com/xzcode/ex-pilot/actions/runs/46805408890). The M11 fixture
evaluator passes eighteen contract cases on each of Linux and macOS. Windows passes six executed
contract cases, records twelve as `NOT_RUN_UNSUPPORTED`, and passes two actual session-creation
refusal checks for unsupported adapters. Contract results remain separate from independent task
verification; fixture checks do not establish real-provider quality.

[PR #10](https://github.com/xzcode/ex-pilot/pull/10) originally tracked
`milestone/m11-quality-productization` on `milestone/m10-engineering-automation` and is now merged
into `master` through PR #12. Its documentation-only closeout left the accepted implementation
unchanged; historical CI evidence remains bound to the implementation commit above.

See [product quality and data protection](product-quality.md), [ADR 0010](adr/0010-product-quality-and-data-protection.md)
and [M11 verification](verification/m11.md). Manual package replacement, schema migration, isolated
snapshot recovery and deterministic task-contract checks are the implemented scope. Signed public
distribution, automatic updates, automatic recovery activation and real-provider task quality are
not inferred from those gates. Real-provider/account acceptance remains separately deferred, and
packages remain unsigned development candidates. M12 implementation is recorded below; no hosted
service, billing or public deployment was started by M11.


## M12 implementation and acceptance checklist

- [x] Add explicit single-deployment teams, immutable project/Worker ownership, scoped member identities and revision-checked governance audit.
- [x] Enforce policy in common run admission and atomic claim, preserve managed-worktree inheritance and filter scheduling quotas before pagination.
- [x] Preserve unknown guards/leases under quota changes; require same-team Worker binding/admission while retaining existing cleanup/evidence authority.
- [x] Apply member/team restrictions to M9 invitation creation, pairing, authentication, actions and SSE; permanently revoke affected credentials on restrictive changes.
- [x] Freeze run attribution and report incremental persisted token evidence, unknown/partial coverage and creation-time cohorts without monetary billing claims.
- [x] Provide local HTTP, CLI and English/Chinese four-theme/mobile team controls without exposing management through M8/M9.
- [x] Validate schema-8 upgrade protection, retained prior regressions, targeted governance risks and real packaged HTTPS/Worker flows.
- [x] Complete final-source three-platform core CI: Linux 355 Java/0 skips/92 packaged groups; Windows 314 Java/41 explicit skips/68 packaged groups; macOS 315 Java/40 explicit skips/68 packaged groups. All platforms pass five Node checks, the original ten M9 groups and all nine M12 groups.
- [x] Pass all eighteen Linux browser cases (fifteen rendered and three client-state checks), including actual team/device workflows, late-response isolation and 401 clearing; inspect English desktop, Chinese mobile and four-theme screenshots.
- [x] Pass final-source Debian extracted lifecycle and four Linux native WebView checks, actual Windows NSIS installation/installed lifecycle and macOS ARM64 application lifecycle, with bundled M3/M11/M12 groups 3/5/4 on every platform.

Accepted source [5e45bd57](https://github.com/xzcode/ex-pilot/commit/5e45bd57451522d1a28ec7db22d9168f50e172fd)
passes [core CI](https://github.com/xzcode/ex-pilot/actions/runs/46826134793) and
[native package CI](https://github.com/xzcode/ex-pilot/actions/runs/46826134795), both on attempt 1.
Actual checkout/build revision `6c5982fa1d03ed855ea67b0d0e0f0317165cca88` has the identical source
tree. [PR #11](https://github.com/xzcode/ex-pilot/pull/11) originally tracked M12 on M11 and is
now merged into `master` through PR #12. Its documentation-only closure left implementation and
packaged guides unchanged; the later integration has [its own record](verification/integration.md).

The user authorized M12 development after M11 closure. The implemented scope evaluates optional
commercial services through concrete local governance and usage foundations. Hosted provisioning,
external user identity, hostile-tenant isolation, pricing/payment settlement and public deployment
remain independently specified integrations. Existing provider/account-dependent gates remain deferred.
See [team services](team-services.md), [ADR 0011](adr/0011-team-governance-and-usage.md) and
[M12 verification](verification/m12.md). Do not infer paid-service availability from fixture acceptance.

## M13 implementation and scoped draft acceptance

- [x] Validate official repository/run/job/artifact evidence at one exact source, executed platform
  gates, ZIP sizes/digests and bounded safe inventories before copying only expected original downloads.
- [x] Execute all 39 focused Python tooling tests; retain the distinction between synthetic API/artifact
  fixtures and the separately observed real assembly/upload.
- [x] Correct seven confirmed review findings, pass all three PR workflows on attempt 1, merge PR #13
  and confirm all twelve associated review threads resolved.
- [x] Complete independent master core/native acceptance on all three platforms. Core finishes on
  workflow attempt 2 and native on attempt 3; only unassigned macOS jobs are retried, with successful
  Linux/Windows executions retained and prior cancellations recorded.
- [x] Download and verify the selected official native ZIPs, preserve the three original package
  byte sequences and generate `release-manifest.json` plus `SHA256SUMS`.
- [x] Prepare the actual draft through the explicit request merged in PR #14, then independently
  verify all eight uploaded assets against their reported server sizes/SHA-256 digests and confirm
  `draft: true`, `prerelease: true`, `published_at: null`.

The package source and embedded revision are
[`6822015c83722303be7708eac919fb492047745d`](https://github.com/xzcode/ex-pilot/commit/6822015c83722303be7708eac919fb492047745d),
accepted by [core 46906353718](https://github.com/xzcode/ex-pilot/actions/runs/46906353718) and
[native 46906353714](https://github.com/xzcode/ex-pilot/actions/runs/46906353714).
[Publisher revision `b5889846fe99a7ef25a763e938271950c488cc3c`](https://github.com/xzcode/ex-pilot/commit/b5889846fe99a7ef25a763e938271950c488cc3c),
merged through [PR #14](https://github.com/xzcode/ex-pilot/pull/14), executes
[workflow 46916597811](https://github.com/xzcode/ex-pilot/actions/runs/46916597811) successfully on attempt 1.
The observed [draft Release 466524689](https://github.com/xzcode/ex-pilot/releases/tag/untagged-2d96b37c7aa76b9edb33)
has tag name `v0.12.0-preview.1` and targets the package source. The publisher and later
documentation-only revisions do not replace that embedded package revision.

This completed scope delivers a verified development-preview draft. Public-distribution dependency
attribution, public promotion, signing, notarization, automatic updates and deferred real-provider
acceptance remain separate gates. No paid service, hosted deployment or external account integration
is established by the draft. See [preview distribution](preview-distribution.md) and the
[M13 acceptance record](verification/m13.md).


## M14 implementation and scoped acceptance

- [x] **M14.1 — Provider center:** create, edit, disable and remove local provider configurations; keep API keys write-only and out of browser storage and execution history.
- [x] **M14.2 — Model configuration:** persist provider-bound model identifiers, budgets, timeouts and optional prices with up to eight decimal places.
- [x] **M14.3 — Runtime management:** discover installed Codex, Claude Code and OpenCode executables and offer explicit local readiness checks without starting a model task.
- [x] **M14.4 — Persistent settings:** use private authenticated encryption with an application-generated local key, revision checks, immutable runtime bindings and refusal after uncertain configuration publication.
- [x] **M14.5 — Reviewed follow-up:** create a fresh linked turn from a successfully completed independent local task, carrying the reviewed transcript and source hash with durable submission deduplication.
- [x] **M14.6 — Agent templates:** save reusable instructions, selected model and approval policy without retargeting existing sessions or checkpoints.
- [x] **M14.7 — Permission policies:** retain ASK by default; audit typed native local-read automation and read-only refusals. CLI templates remain ASK-only, and MCP metadata grants no automatic authority.
- [x] **M14.8 — Explicit model selection:** select a compatible model for a new session or follow-up while preserving prior conversation lineage and the original configuration.
- [x] **M14.9 — Observed usage:** display reported token increments, observed model calls and timing, and estimates using saved prices; preserve unknown or partial reporting.
- [x] **M14.10 — Streamed chat:** render actual Markdown, highlighted code and tool progress/results, alongside approvals, raw events and artifact history.
- [x] Preserve database migration history through schema 10, the existing remote approval wire format, workspace ownership, exact checkpoint bindings and retained recovery budgets.
- [x] Pass implementation PR acceptance, including all 21 Linux browser cases (18 rendered flows and three client-state checks), three-platform native-package gates and 39 preview-tooling tests.
- [x] Complete independent master core/native gates at the accepted package source below; record platform skips and unsupported native execution separately from passed checks.

The implementation was integrated through [PR #15](https://github.com/xzcode/ex-pilot/pull/15).
The accepted package source
[`d82fb304ee3759c1a2f083ff041abaae816445bd`](https://github.com/xzcode/ex-pilot/commit/d82fb304ee3759c1a2f083ff041abaae816445bd)
includes the post-merge guide correction and is verified by independent master
[core](https://github.com/xzcode/ex-pilot/actions/runs/46962306937) and
[native](https://github.com/xzcode/ex-pilot/actions/runs/46962307020) runs. Exact test counts,
PR checkout identity, earlier failures/corrections and package evidence are in
[M14 verification](verification/m14.md). Documentation-only closure does not change the accepted
package source, embedded revision or bundled guides.

Portable follow-up carries reviewed text into a fresh turn; it does not restore a provider-private
thread or replay uncertain operations. Native checkpoint recovery remains a separate exact-binding
process with retained budgets. On the tested Windows and macOS hosts, the native secure-directory
execution profile is unsupported; passed configuration/restart checks do not count as native tool
execution. The channel remains DEVELOPMENT, packages are unsigned, macOS is not notarized and
updates remain manual. Live-provider accounts, public distribution, signatures/notarization,
automatic updates, hosted services and billing integrations remain separate gates. This milestone
does not create or publish an M14 Release or alter the historical M13 draft, request or assets.


## M15 implementation and scoped acceptance

- [x] M15.1: persistent project memory with strict field/revision checks, isolated catalogs and pagination.
- [x] M15.2: explicit selection and complete context review with exact UTF-8 size and SHA-256.
- [x] M15.3: atomic run/snapshot/idempotency receipts, preserved across note deletion and restart.
- [x] M15.4: exact native request-budget evidence and gentle whole-exchange compaction with hard limits retained.
- [x] M15.5: revisioned model-reported task plans in checkpoint and run evidence.
- [x] M15.6: structured feedback for confirmed errors and fully unexecuted schema-invalid batches.
- [x] M15.7: finite correction lineage, repeated-failure stop, final refusals and no replay of uncertain effects.
- [x] M15.8: v3 recovery state preserving plans, counters and operation identities; explicit older-format refusal.
- [x] M15.9: English/Chinese memory/context/plan/correction UI, mobile/four-theme behavior and submission recovery.
- [x] M15.10: final-source three-platform core/native acceptance, all 23 Linux browser cases, actual package lifecycles, integration and independent master verification.

Implementation is merged through [PR #16](https://github.com/xzcode/ex-pilot/pull/16), preserving
accepted tree `55a70b7c2f541790a9bd2bc53309e73335ebe61e`. Accepted package source and embedded
revision `ef54843bec34a60892521ee02c01d2bf15ad7e0d` passes independent master
[core/browser](https://github.com/xzcode/ex-pilot/actions/runs/47011154195) and
[native](https://github.com/xzcode/ex-pilot/actions/runs/47011154213) gates on attempt 1, with fresh
executions on every platform. Linux passes 419 Java tests, 110 packaged groups and all 23 browser
cases (20 rendered page flows and three client-state checks). Windows passes 362 Java tests with
57 explicit skips and 76 packaged groups; macOS passes 364 with 55 skips and 76 groups. Actual
DEB, installed NSIS and macOS application lifecycles pass; final-source Harness screenshots are
individually inspected.

The implementation PR additionally passes 39 preview-tooling contracts. Its core workflow succeeds
on attempt 2 with only Linux rerun and the original successful Windows/macOS attempt 1 executions
retained; its native workflow passes on attempt 1. [M15 verification](verification/m15.md) preserves
the original failures, exact source identities, retry history and independently checked artifacts.
Acceptance-only closeout preserves the tested application, bundled guides and actual package revision.

M15 does not imply live-provider quality or public distribution. The historical M13 request and
assets remain unchanged. Model-owned plans are progress reports; separately verified task results
remain distinct. Unsupported native Windows/macOS execution is not counted as passed; portable
memory and actual desktop lifecycle acceptance still run on each platform.


## M16 implementation and scoped acceptance

M16 extends the agreed four directions: automatic task decomposition, dynamic assignment,
branch integration and failure takeover. The checklist below defines this delivery's concrete
scope. Earlier development-format compatibility is not a requirement; current-version recovery
and execution/permission invariants remain requirements.

- [x] M16.1: strict completed-run TextDelta decomposition, bounded JSON/DAG validation and source identity.
- [x] M16.2: deterministic allocation from explicitly selected, authorized, available, admitted sessions at a common base.
- [x] M16.3: immutable graph review and atomic graph/source/attempt/idempotency receipts.
- [x] M16.4: explicit queued reassignment with current-attempt comparison and dependency preservation.
- [x] M16.5: fully stopped failure takeover using a fresh worktree, append-only attempt history and historical ownership.
- [x] M16.6: private-index snapshots of actual committed/uncommitted output and real Git conflict computation.
- [x] M16.7: exact reviewed target application, durable integration intent/reservation and observation-only recovery retirement.
- [x] M16.8: current-version restart, common admission/team/workspace gates and uncertain-request deduplication.
- [x] M16.9: English/Chinese Collaboration UI, pagination, mobile/four-theme behavior and original-request recovery.
- [x] M16.10: final-source three-platform core/native gates, 25 Linux browser-suite cases, six inspected Collaboration screenshots, merge and independent master acceptance.

Implementation is merged through [PR #17](https://github.com/xzcode/ex-pilot/pull/17), preserving
accepted tree `788405f6394f459348edbc22b793d44a556f6abf`. Accepted package source and embedded
revision `52162094f9443106ed13f7345201e4afbdb4a62a` passes independent master
[core](https://github.com/xzcode/ex-pilot/actions/runs/47031510486) and
[native](https://github.com/xzcode/ex-pilot/actions/runs/47031510600) gates on attempt 1.
Linux / Windows / macOS execute 438 / 381 / 383 Java passes, 0 / 57 / 55 explicit skips,
and 119 / 85 / 85 packaged groups; all nine M16 groups execute on every platform.
All 25 Linux browser-suite cases pass, including 22 rendered page flows and three client-state
checks. Six final-master Collaboration screenshots are individually inspected. Actual three-platform
package lifecycles pass, with four real WebView checks additionally executed on Linux.

The implementation PR also passes all 39 preview-tooling contracts. The verification record retains
its earlier failures and corrections separately from the fresh master executions. Documentation-only
closeout preserves the accepted implementation, bundled guides and actual embedded package revision.
Portable collaboration checks on Windows/macOS do not claim unsupported native secure-directory
model/file execution, and fixture success does not establish live-provider quality.

The [collaboration guide](agent-collaboration.md) describes usage. [M16 verification](verification/m16.md)
records the actual implementation and acceptance evidence. Git application is local and does not
push or establish independent test success. User-machine and real-provider acceptance remain
separate; no M16 Release publication is included.

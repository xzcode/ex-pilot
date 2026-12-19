# EX Pilot delivery handoff

## Current Web and standalone mobile client track

The 2026-12-19 follow-up implements the user's choice of independent Android and iOS apps plus
Web. It starts from `f63c84d13f7a08bc5996d8f4c24a347e15a57065`, after the accepted interface work
below. Local Web gains workspace search and loaded-page task filters. The scoped HTTPS console
gains phone navigation, conversation/results/activity views, explicit task creation and reviewed
follow-up with read-only recovery receipts. Android Kotlin and iOS SwiftUI projects provide native
connection management around those shared task views; execution stays on the configured host.

Task creation is a new explicit, immutable `allowTaskCreation` invitation capability, default false
and available only to OPERATOR. Existing devices remain unchanged. The current schema is **15**;
historical schema/version descriptions below apply to their own source. Product versions remain
`0.17.0-SNAPSHOT` / `0.17.0`. This track does not mark the full M17 roadmap complete or publish a
stable release. See [the experience guide](dual-client-experience.md), [mobile guide](mobile-client.md)
and [exact verification status](verification/dual-client-experience.md). Current acceptance must use
this track's source and evidence, not combine older UI/Agent results with the new implementation.

The final accepted implementation and embedded package source is
[`e0e4208d5b2e3d517c9a94a834d58296cc319995`](https://github.com/xzcode/ex-pilot/commit/e0e4208d5b2e3d517c9a94a834d58296cc319995).
Its independent [core/Web](https://github.com/xzcode/ex-pilot/actions/runs/50481161629),
[desktop](https://github.com/xzcode/ex-pilot/actions/runs/50481161617) and
[mobile](https://github.com/xzcode/ex-pilot/actions/runs/50481161671) workflows all completed
successfully on push/master, attempt 1, across ten required jobs. Linux passed all 488 Java tests,
46 browser cases and 119 packaged smoke groups. Each Mac passed 429 Java tests with 59 explicit
skips; Windows passed 425 with 63 skips; each of those platforms passed 85 packaged groups.
All four installed desktop-package gates passed. Eleven final-source Web screenshots were reviewed.

Android and iOS each passed seven policy tests, package checks and actual emulator/simulator launch
and UI checks. Mobile version **0.1.0-preview.1** delivers a debug-signed Android APK, an iOS
Simulator app and an unsigned arm64 device archive. The mobile packages and Linux Web evidence
were downloaded and hashed locally; large desktop archives use verified GitHub metadata with
actual installation outcomes from CI logs. The verification record provides exact download links,
source identities, sizes, hashes and retained failed-candidate history. The later acceptance-docs
commit changes documentation only; the executable package source remains the SHA above.

Remaining distribution and environment gates are physical-phone authenticated task acceptance,
reachable HTTPS hosting, Apple signing/TestFlight/store delivery and user-Mac appearance. macOS
Gatekeeper still rejects the unsigned preview. The native connection apps share the Web task view
inside system WebViews; the native launch checks do not establish a live model or WAN task flow.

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


## EX Agent M29 API integration

The optional EX Agent adapter is implemented and locally verified on 2026-12-18
(Asia/Kuala_Lumpur), from Pilot baseline `66b4f59802093736ca9d0398f71cab37d94358ea`.
This is the EX Agent M29 integration track. Pilot remains `0.17.0-SNAPSHOT` / `0.17.0`;
the M17 product and native acceptance history below retains its own scope.

`execvori-runtime-exagent` connects to the structured, authenticated EX Agent HTTP API v1,
whose durable core events use schema version 2. Operator configuration enables the
`ex-agent-api` runtime and its Agent picker entry; it is disabled by default. The host pins
a numeric-loopback endpoint, token environment name, connection and profile. Existing native
Harness, Codex, Claude Code and OpenCode runtime bindings remain available.

The adapter uses Pilot's normal project authorization, exact-action approval, persisted events,
usage and workspace guards. A new terminal journal receipt commits its final checkpoint,
operation settlement and terminal event together. Cancellation waits for confirmed cleanup;
lost acknowledgements and uncertain outcomes retain the operation and guard without replay.
Normal resumable checkpoint completion still refuses canceled attempts. Explicit uncertain-run
inspection and reconciliation use the control API or CLI after the operator confirms work stopped.

The accepted local checks are:

| Gate | Result |
| --- | --- |
| Full Java 21 `clean verify` | 12 modules, 89 suites, 477 tests; zero failures, errors or skips |
| Web build | `vue-tsc --noEmit` and production build passed |
| Packaged baseline smoke | All 18 groups passed across the existing base, M1 and M2 scripts |
| Actual Pilot → Rust service → Linux Office file backend | All six groups passed, including real browser approval, approved write, denial, confirmed cancellation and preserved guard after service loss |
| Final complete browser suite | All 40 cases passed in one 7.9-minute run |

The Java and real-integration source-input manifest is
`d6651e7d006d27cf4665ae1cca5d4e245b5be31c9069a332e8afdfd0a2c01540`.
The final browser source-input manifest is
`7564ffe3131961c7e8baeb6f10b904208298be6ee6e0d0b5bb0a11dfcad3ba9c`;
only three browser test files changed between these identities. Their trace-supported
synchronization corrections preserve the original safety and idempotency checks, assertion
timeouts and production implementation. The three preceding complete browser failures remain
documented separately; passing subsets were not combined into acceptance.

See [EX Agent integration](ex-agent-integration.md) for configuration and recovery, and
[verification evidence](verification/ex-agent-integration.md) for exact artifact hashes,
commands, regressions and failure history. Model decisions in the real integration are controlled
loopback responses; actual Rust tool execution and file mutation are real. Current enforced Rust
execution is Linux. This adapter does not advertise checkpoint continuation, image input, PTY,
remote workspace mapping or automatic replay. Live-provider, user-Mac and native installer
acceptance remain separate.

The integration was pushed as `a7d276d3689d754ac0cf200cd8cbc605ff0b9618`.
Its CI exposed a reproducible M9 HTTPS early-rejection closure issue after the Linux
dependency-download retry. The follow-up consumes only a small, explicitly framed rejected
request remainder under the original watchdog; it preserves all route, role and CSRF checks.
The real TLS regression fails before the repair and passes after it, the affected gateway
suite passes 8/8, and the freshly packaged M9 gate passes 10/10. Exact source/JAR identities,
the failed CI history and remaining new-commit CI gate are recorded in the
[integration verification follow-up](verification/ex-agent-integration.md#subsequent-ci-and-bounded-https-rejection-follow-up).

## Current M17 workspace UI first slice

The user approved starting the interface redesign and correcting the inset Dock icon on
2026-12-04. The first slice is merged through [PR #22](https://github.com/xzcode/ex-pilot/pull/22).
Its scoped account-independent acceptance gates have passed at package source and embedded revision
[`e3042df5be723540256df40cb693120043c8341d`](https://github.com/xzcode/ex-pilot/commit/e3042df5be723540256df40cb693120043c8341d).
**Do not label M17.1–M17.10 complete or infer an M17 release from scoped CI acceptance.**

The workspace now separates project/session navigation, the conversation and an optional
execution inspector. Session tabs preserve draft text, selected task, transcript cursor,
inspector view and reading position within the current document. Pane widths are preferences;
execution authority and review confirmations are not cached as tab state. Settings groups the
existing appearance, provider/model/template, Worker, remote-access and team controls. Workflows,
engineering delivery, context, memory and collaboration retain their existing service contracts
behind separate navigation entries. Chat states, tool output and copy/wrap controls are updated.

The macOS export fills its canvas using the retained brand image. The native window hides its
title text while retaining the system title bar and controls, without opening a JavaScript IPC
capability for dragging. Source/export checks do not establish real Dock or native interaction
acceptance. See [macOS icon framing](macos-icon.md).

### Source and version separation

| Track | Source / state |
| --- | --- |
| M16 name/signature correction | [PR #21](https://github.com/xzcode/ex-pilot/pull/21), merged as `b20f0387f5d474ff0e63916004afae5b51f6e3f1` |
| Selected M16 master core | [47262040974](https://github.com/xzcode/ex-pilot/actions/runs/47262040974), attempt 1 success; separate from M17 |
| Selected M16 master native | [47262041002](https://github.com/xzcode/ex-pilot/actions/runs/47262041002), attempt 1 success; separate from M17 |
| M16 preview.3 publisher / preparation | `a1c4eeea527680480755d94b6a6c6d0282e1974c`; [47265353850](https://github.com/xzcode/ex-pilot/actions/runs/47265353850), attempt 1 success with nine verified assets |
| Earlier M17 master / implementation PR | `0321ad3418ebdbcd60fd3779350658a9f77aa806`, [PR #22](https://github.com/xzcode/ex-pilot/pull/22); not accepted |
| Earlier M17 master core/browser | [47271795265](https://github.com/xzcode/ex-pilot/actions/runs/47271795265); Linux initially hit Maven HTTP 429, then recorded 27/28 browser passes on attempt 2 |
| Earlier M17 master native | [47271795317](https://github.com/xzcode/ex-pilot/actions/runs/47271795317); attempt 1 succeeded on all four targets; does not replace the missing core acceptance |
| Accepted M17 first-slice package source / embedded revision | `e3042df5be723540256df40cb693120043c8341d`; test-only navigation assertion correction |
| Accepted M17 first-slice tree | `69691f4e394d7a2b2d50d641e1465a38a8211ceb` |
| Independent master core/browser | [47276601671](https://github.com/xzcode/ex-pilot/actions/runs/47276601671); push/master, attempt 1 success, all four targets freshly executed |
| Independent master native | [47276601882](https://github.com/xzcode/ex-pilot/actions/runs/47276601882); push/master, attempt 1 success, all four targets freshly executed |
| Current application/package versions | `0.17.0-SNAPSHOT` / `0.17.0`, milestone M17; schema 12 and native protocol/checkpoint unchanged |

The authorized `v0.16.0-preview.3` request completed using the exact successful M16 master source
and all four platform gates. Its fixed publisher revision created release ID `468683656` as a
draft and verified all nine server asset digests. Its packages do not contain M17 changes.
The 0.17 version advance is now applied to the current development source, not to those assets.
Public promotion has its own observed outcome; draft preparation alone is not publication.
Keep the historical request and release-note source when integrating M17, and use a separately
reviewed exact 0.17 source for any later preview. Ad-hoc Mac sealing still does not supply
Developer ID trust or notarization.

### Verification and next actions

Local `npm run build`, `vue-tsc --noEmit`, focused App client-state diagnostics and isolated
chat-component Chromium checks have passed within their recorded scope. The diagnostic checks
cover replay after a cached terminal status, fresh review confirmations, pending tab navigation,
closed-tab behavior and historical workflow ownership. Three packaged workspace browser flows
passed against the local Java backend after the scroll correction. Full-App fixture checks passed
13 layout scenarios and four settings/session reading-position paths, including restoration at
the bottom. These fixtures do not establish native installation acceptance.

The earlier complete 28-case local browser run recorded 27 passes and one resize-helper race;
the four-case Quality subset passed after that helper correction. Subset passes do not turn the
earlier full run green. Separately, master `0321ad3…` remains unaccepted: its Linux attempt 2
passed 27 of 28 browser cases, but the remote-worker case read a retained hidden `Succeeded`
detail before navigation completed. The next settings click never dispatched before detachment.
The four-line test correction waits for visible task details and the exact run ID, retaining all
existing assertions and leaving production source and the navigation helper unchanged.

That corrected test passed once against the local packaged Java backend. Its focused pass was
not combined with the earlier 27 passes into a full-suite claim. The new source `e3042df5…`
subsequently passed its own complete independent core/browser and four-target native runs on
attempt 1, with fresh executed jobs throughout. [M17 verification](verification/m17.md) retains
the original trace and retry history separately from this accepted source.

| Accepted core platform | Java passed | Explicit Java skips | Packaged smoke groups passed |
| --- | ---: | ---: | ---: |
| Linux x64 | 438 | 0 | 119 |
| Windows x64 | 381 | 57 | 85 |
| macOS ARM64 | 383 | 55 | 85 |
| macOS Intel | 383 | 55 | 85 |

The complete Linux browser suite passed all 28 cases in 2.8 minutes: 25 rendered page flows and
three client-state checks. Seven actual final-source CI screenshots were individually inspected,
covering the four workspace themes, Chinese mobile workspace/conversation and Agent templates.
The partially clipped Projects heading in the desktop screenshots is retained as a non-blocking
framing observation. All four verified native packages embed `e3042df5…`; their successful
lifecycles and package evidence remain distinct from real-provider and user-machine acceptance.
The final ARM64 DMG has been supplied for installation review, not recorded as user-Mac acceptance.

The verified [v0.17.0-preview.1 draft](https://github.com/xzcode/ex-pilot/releases/tag/untagged-1e3961d4e5dd5edc462c)
is Release ID `468765306`, targeting accepted source `e3042df5be723540256df40cb693120043c8341d`.
[Preparation 47280175278](https://github.com/xzcode/ex-pilot/actions/runs/47280175278) passed on
attempt 1 with all three jobs successful at publisher revision
`dbef2a4ec2f6d3db703615a7414d2345e97e8c15`. All nine assets are uploaded, and the four package
SHA-256 values match the final native artifacts. The observed state is `draft: true`,
`prerelease: true`, `published_at: null`; the publisher does not replace the embedded package source.

1. Public promotion of this verified draft remains pending. Preserve its source and package bytes,
   and record any publication outcome separately from the completed draft preparation.
2. Install the selected Mac package and observe Dock framing, title-bar dragging, window buttons
   and Gatekeeper behavior. Runner lifecycle success does not replace these user-machine checks.
3. Keep the first-slice acceptance and independent M16 preview.3 source/request/assets separate;
   continue the unimplemented M17 product work below without claiming the full milestone complete.

### Next product priorities

1. **Workspace file tree and diff review:** make actual Agent file changes inspectable through a
   scoped file service before result review or application.
2. **Attachment upload and input review:** carry selected screenshots/documents into a task with
   a reviewable input boundary before submission.
3. **Interactive PTY terminal:** add command input and observable process lifecycle while retaining
   workspace permission and process ownership. Activity events remain logs; recorded artifacts
   remain task output until the separate file service exists.

Operation is documented in the [workspace guide](m17-workspace.md). Existing execution grants,
immutable model bindings, workflow attempt ownership, pending-request recovery and uncertainty
handling remain required. Current tabs/drafts do not survive a document reload; server execution
history and the existing pending-request recovery store keep their separate contracts.

## M16 Agent collaboration delivery

**M16.1–M16.10 implementation and all scoped account-independent acceptance gates are complete.**

M16 implements reviewed model-generated graphs, dynamic allocation and queued reassignment,
explicit stopped-node takeover, and reviewed local Git integration with durable recovery.
Accepted M16 application/package versions are `0.16.0-SNAPSHOT` / `0.16.0`, schema 12; native protocol
0.7.0/checkpoint v3 is unchanged. Development-version compatibility is outside this milestone.

Implementation is merged through [PR #17](https://github.com/xzcode/ex-pilot/pull/17) on
2026-12-03 at 11:56:45 Asia/Kuala_Lumpur (03:56:45 UTC). The expected-head merge preserves the
exact accepted PR tree. Independent master core and native acceptance both pass on attempt 1
with fresh executions on all three platforms at the merged source.

| Identity | Value |
| --- | --- |
| Accepted M15 closeout baseline | `959ce4eafc9e1227695eac4491e108f0a5b4e857` |
| Final implementation head | `f9fb826e14b31d050e2d8e75e46bcfc3b3cc484a` |
| Implementation / final PR checkout / merged tree | `788405f6394f459348edbc22b793d44a556f6abf` |
| Actual final PR checkout / PR package revision | `8542989b23e61ec3f42f95e11f0fa89a0a396b29` |
| Actual PR #17 merge / accepted package source / embedded revision | `52162094f9443106ed13f7345201e4afbdb4a62a` |
| Verified PR core/browser gate | [47028492553](https://github.com/xzcode/ex-pilot/actions/runs/47028492553), attempt 1, all three fresh executions successful |
| Verified PR native gate | [47028492579](https://github.com/xzcode/ex-pilot/actions/runs/47028492579), attempt 1, all three fresh executions successful |
| Verified PR preview tooling | [47028492640](https://github.com/xzcode/ex-pilot/actions/runs/47028492640), 39 contracts; assembly/draft jobs skipped |
| Independent master core gate | [47031510486](https://github.com/xzcode/ex-pilot/actions/runs/47031510486), attempt 1, all three fresh executions successful |
| Independent master native gate | [47031510600](https://github.com/xzcode/ex-pilot/actions/runs/47031510600), attempt 1, all three fresh executions successful |

| Accepted master platform | Java passed / skipped | Packaged groups | Bundled M16 groups | Actual native package lifecycle |
| --- | --- | ---: | ---: | --- |
| Linux x64 | 438 / 0 | 119 | 9 | Extracted DEB start/stop and stable-origin restart; four actual native WebView checks |
| Windows x64 | 381 / 57 | 85 | 9 | Actual NSIS installation and installed application start/stop and stable-origin restart |
| macOS ARM64 | 383 / 55 | 85 | 9 | Actual application bundle start/stop and stable-origin restart |

All 19 new M16 JUnit cases execute on every platform with zero failures/errors/skips. Whole-suite
Windows/macOS skips remain explicit. Linux browser acceptance passes all 25 cases with no skips:
22 rendered flows and three client-state checks. All six master Collaboration success screenshots
are individually inspected, covering four themes, Chinese 390-pixel mobile layout and retained
failed/current attempt history. Native Rust counts are 9 / 10 / 9 for Linux / Windows / macOS;
packaging's `-DskipTests` Maven invocation is not counted as a second unit-test execution.

All three core evidence ZIPs and all three native ZIPs are independently checked against official
lengths and SHA-256 digests. The final Linux core artifact is `15683384779`, 10,546,292 bytes,
SHA-256 `61ee5d0d78422d41d56dd987bb431203752f3cd5f4016f8ab6548f4b1117ad8c`; its 80 XML suites
confirm 438 tests with zero failures/errors/skips. Windows and macOS XML independently confirm
438 total tests with 57 and 55 explicit skips respectively. Every nine-group M16 receipt binds
`52162094f9443106ed13f7345201e4afbdb4a62a`.

Actual Linux DEB resources (945) and macOS application resources (949) are read and fully matched
to their manifests, including the exact five guides and embedded JAR metadata. Linux DEB server/
CLI hashes match the independently verified core receipt; actual macOS JARs have the same hashes.
Windows's 1,001-entry staged manifest, installer bytes and executed bundled receipt are checked;
its NSIS internals are not independently extracted here, and actual installed behavior is
established by the successful Windows runner lifecycle. Detailed artifact/download digests,
source identities and guide hashes are in [M16 verification](verification/m16.md).

Final PR core results are Linux 438 Java passes / zero skips and 119 packaged groups, Windows
381 / 57 and 85 groups, and macOS 383 / 55 and 85 groups. All 19 new M16 JUnit cases and all
nine M16 packaged/bundled groups execute successfully on each platform. Linux passes 25 browser
cases with zero failures/skips: 22 rendered flows and three client-state checks. Six actual
Collaboration success screenshots are inspected. PR evidence remains bound to `8542989...`;
independent master package results bind `5216209...` instead.

The planner consumes only completed run TextDelta output; its strict graph cannot supply new
workspace or runtime authority. Atomic source/graph/attempt receipts preserve original-request
recovery. Queued reassignment and fully stopped failure takeover preserve dependencies and every
historical run/session/workspace owner. Manual replacements use fresh eligible worktrees, with
paginated history and no arbitrary lifetime-count limit.

Git preview captures actual committed and uncommitted file contents through private indexes;
worker files, staging and branches remain intact. Real conflicts and stale inputs prevent apply.
The independently authorized target is reserved before effects. Uncertain application remains
reserved across restart and requires explicit observation/retirement without automatic replay,
reset or a fabricated APPLIED result. Local integration does not push or establish test success.

Earlier failed and superseded PR runs remain in [M16 verification](verification/m16.md), including
the fixture corrections for accessible names, Windows SQLite cleanup and definite native failure.
The earlier M9 connection-reset cause remains undetermined. The final definite-failure fixture
uses two confirmed schema refusals; production PAUSED/uncertain-intent handling is unchanged.

The [collaboration guide](agent-collaboration.md) is shipped as `COLLABORATION-GUIDE.md`, the fifth
bundled operator guide. The final PR also corrects current schema descriptions and the shipped
team guide's exact configured-runtime identities. Acceptance-only closeout changes only the
English/Chinese READMEs, roadmap, handoff and M16 verification record; it preserves these tested
guide bytes, application/workflow source and the actual embedded package revision.

The channel remains DEVELOPMENT. Native secure-directory model/file execution on the tested
Windows/macOS hosts remains explicitly unsupported; portable collaboration and actual package
lifecycles execute there. Only Linux supplies native WebView interaction evidence. Controlled
model/protocol fixtures, fixture-authored Git changes and seeded stopped-JVM integration recovery
do not establish real-provider quality, user-machine acceptance or a real mid-Git crash. External
account gates remain deferred. No M16 Release is published; the historical M13 request/draft/assets
retain their identity. Development-format compatibility work is outside this milestone; current
persistence, permissions, ownership and uncertainty handling remain requirements.

## Historical M15 delivery

## M15 Harness enhancement delivery

**M15.1–M15.10 implementation and all scoped account-independent acceptance gates are complete**,
merged through [PR #16](https://github.com/xzcode/ex-pilot/pull/16) on 2026-12-03 at 09:23:27
Asia/Kuala_Lumpur (01:23:27 UTC). Independent master core and native gates both pass on
attempt 1 with fresh executions on all three platforms. Application/package versions are
`0.15.0-SNAPSHOT` / `0.15.0`, schema 11; native protocol is 0.7.0 with checkpoint v3.

The workbench now supports persistent project memory, explicitly reviewed and frozen task context,
native request-budget/compaction evidence, durable model-reported plans and bounded correction of
confirmed errors. Memory selection grants no authority; changed or deleted notes do not retarget
historical execution, and uncertain submission recovery uses the original key and frozen context.

| Identity | Value |
| --- | --- |
| Accepted M14 closeout baseline | `b9583662fee5a1784f216a2b6e0608e288f67428` |
| Final implementation head | `7deb0d7e3700e1ecec4543d66af0033a04f6e135` |
| Implementation / PR checkout / merged tree | `55a70b7c2f541790a9bd2bc53309e73335ebe61e` |
| Actual final PR checkout / PR package revision | `89ebf25bc9b86f0853c6d86aff3a85b5e91c777a` |
| Actual PR #16 merge / accepted package source / embedded revision | `ef54843bec34a60892521ee02c01d2bf15ad7e0d` |
| Verified PR core/browser gate | [47006400877](https://github.com/xzcode/ex-pilot/actions/runs/47006400877), success on workflow attempt 2; only Linux reruns |
| Verified PR native gate | [47006400924](https://github.com/xzcode/ex-pilot/actions/runs/47006400924), attempt 1, completed / success on all platforms |
| Verified PR preview tooling | [47006400818](https://github.com/xzcode/ex-pilot/actions/runs/47006400818), 39 contracts on attempt 1; draft operations skipped |
| Independent master core gate | [47011154195](https://github.com/xzcode/ex-pilot/actions/runs/47011154195), attempt 1, completed / success on all platforms |
| Independent master native gate | [47011154213](https://github.com/xzcode/ex-pilot/actions/runs/47011154213), attempt 1, completed / success on all platforms |

| Accepted master package platform | Java passed / skipped | Packaged groups | Bundled M15 groups | Actual native lifecycle |
| --- | --- | ---: | ---: | --- |
| Linux x64 | 419 / 0 | 110 | 9 | Extracted DEB start/stop and stable-origin restart; four native WebView checks |
| Windows x64 | 362 / 57 | 76 | 4 | Actual NSIS installation and installed application start/stop and stable-origin restart |
| macOS ARM64 | 364 / 55 | 76 | 4 | Actual application bundle start/stop and stable-origin restart |

Final master Linux browser acceptance passes 23 cases with zero failures/skips: 20 rendered page flows
and three client-state checks. Rust results are 9 / 10 / 9 for Linux / Windows / macOS. Native
packaging skips Maven unit tests; its bundled smoke and lifecycle checks are additional evidence,
not another execution of the core JUnit suite. M15 adds 26 JUnit cases: all pass on Linux; on each
of Windows/macOS 17 pass and nine native execution cases are explicitly skipped.

Linux PR core attempt 1 passes 419 Java tests but stops in M10 smoke after its first passed group
with `[Errno 104] Connection reset by peer`; the cause remains undetermined. Only failed Linux
job `143912669378` is rerun, succeeding as job `143920703318` on attempt 2. Windows job
`143912669668` and macOS job `143912669791` retain their original successful attempt 1 executions;
later display IDs do not represent another execution. Original failures and the earlier v10/v11
About assertion correction remain recorded in [M15 verification](verification/m15.md).

Final master Linux core evidence artifact `15673983865` (9,654,380 bytes) is independently
downloaded and verified against SHA-256
`cbb4e3fac50542cadb68d849f70396db5980bda227b241af1788e9ae742c7ec2` before extraction. Its 76
JUnit XML reports confirm 419 passed tests with zero failures/errors/skips. The M15 HOST_JDK
receipt binds the accepted `ef54843…` revision and records nine groups and nine model requests
overall, including five corrected-task requests totaling 150 tokens from unique increments,
plan revision 2, one correction and zero duplicate submissions/model requests. Its server and
CLI JAR hashes match the tested native DEB resources.

All three final-master Harness images were individually inspected: the full reviewed-memory
page, readable English desktop details and readable Chinese mobile details at 390 pixels wide.
They show the frozen context, model-reported plan revision 2, clearly labeled request-before-send
budget snapshot and one of three correction opportunities used. Final master artifacts/images
remain separately bound from the final PR `89ebf25…` and intermediate `17e5982…` / `91fbcbd…`
evidence. Detailed identities, hashes, receipts and the bundled-guide comparison are recorded in
[M15 verification](verification/m15.md).

On the tested Windows/macOS hosts, native secure-directory model/file execution remains
`NOT_RUN_UNSUPPORTED_SECURE_DIRECTORY`; portable memory and desktop lifecycle coverage remain
separate. Only Linux supplies native WebView interaction evidence. Plans report model progress;
loopback-model success does not establish independent task quality or live-provider acceptance.

The [Harness guide](harness-enhancement.md) explains usage and upgrade boundaries. Earlier v1/v2
native checkpoints remain historical and are explicitly incompatible with the new runtime. Finish
or safely retire older pending work before upgrading; uncertain effects and retained guards still
require explicit reconciliation. Memory is in the protected local database; workbench credentials
and key remain separate encrypted files and need their own backup.

The channel remains DEVELOPMENT; packages are unsigned, macOS packages are not notarized and
updates remain manual. Live-provider accounts, public distribution, signatures/notarization,
hosting and billing remain separate gates. No M15 Release is created; the historical M13 draft,
request and assets retain their original identity. Acceptance-only documentation changes preserve
the tested application, bundled guides and actual embedded package revision.

## Historical M14 delivery

## M14 Agent workbench delivery

M14.1–M14.10 implementation is complete and merged through [PR #15](https://github.com/xzcode/ex-pilot/pull/15).
Final package acceptance **PASSED all scoped account-independent gates**. The final package source
includes the post-merge correction of current operator guides, including two shipped guides. Fresh
core/browser and native gates passed at that exact source; the PR and ce26 results remain separate.
Application/package versions are `0.14.0-SNAPSHOT` / `0.14.0`, and the database is schema 10.

The local console manages providers, models, installed CLI runtimes and reusable templates;
private encrypted settings survive restart and existing sessions retain their exact configuration.
Successfully completed independent local tasks can create fresh source-linked turns using reviewed
conversation transcripts and explicit model selection. Native permission policies retain per-call
decisions. Chat displays actual streamed text/tools, reported usage, observed timing and qualified
price estimates. The final package gates and evidence review are complete.

| Identity | Value |
| --- | --- |
| Baseline master | `42d68a2562addb57e2329c56492192251888695d` |
| Completed implementation head | `9482ccf12a147a11137f0813b0d3a73c7ca701a9` |
| Implementation tree | `5507d50949f7c274b51d1dee1ec0325bc647959c` |
| Actual implementation PR checkout / PR package revision | `f4df784e8ba653e8058e1e322039ab97020ca310` |
| Actual PR #15 merge | `ce26b87b97639d566e8f648d3f52a3f5a01d203c`, tree `5507d50949f7c274b51d1dee1ec0325bc647959c` |
| Final package source / embedded revision | `d82fb304ee3759c1a2f083ff041abaae816445bd` |
| Final package tree | `23c85bd0dbdfaed5699867592ff3a6006e796549` |
| Verified implementation PR gates | [core/browser](https://github.com/xzcode/ex-pilot/actions/runs/46952327863), [native](https://github.com/xzcode/ex-pilot/actions/runs/46952328014), [39 tooling contracts](https://github.com/xzcode/ex-pilot/actions/runs/46952327850); each succeeded on attempt 1 |
| Final independent core gate | [46962306937](https://github.com/xzcode/ex-pilot/actions/runs/46962306937), attempt 1, completed / success on all three platforms |
| Final independent native gate | [46962307020](https://github.com/xzcode/ex-pilot/actions/runs/46962307020), attempt 1, completed / success on all three platforms |

The implementation, PR checkout and ce26 merge share the implementation tree. The guide correction
changes the final package tree: twelve current guides were corrected, including 65 JAR path/version
references in ten guides (13 in the two shipped product-quality/team-services guides), four installer
filenames in the other two, and current-version/schema explanations. Application code and workflows
are unchanged. This acceptance-only closeout preserves the final tested guide bytes and embedded
package revision. [M14 acceptance](verification/m14.md) contains the exact source-bound
jobs, receipts, artifact digests, verification method and correction history.

| Final package platform | Java passed / skipped | Packaged groups | Actual native lifecycle |
| --- | --- | ---: | --- |
| Linux x64 | 393 / 0 | 101 | Extracted DEB start/stop and stable-origin restart using bundled Java and Web resources; four actual native WebView checks passed |
| Windows x64 | 345 / 48 | 72 | Actual NSIS installation into a path containing spaces and Chinese text, followed by installed application start/stop and stable-origin restart with bundled resources |
| macOS ARM64 | 347 / 46 | 72 | Actual ARM64 `.app` executable start/stop and stable-origin restart using bundled Java and Web resources |

Final Linux browser result: 21 passed, zero failed or skipped: 18 actual rendered page flows and three client-state checks. Final-source screenshot review:
the final-source `m14-agent-template.png`, `m14-conversation-en.png` and `m14-conversation-zh-mobile.png` were individually inspected, covering template configuration, English desktop conversation/usage and Chinese mobile follow-up. Final M14 receipt: eight groups passed at embedded revision `d82fb304ee3759c1a2f083ff041abaae816445bd`, seven loopback model requests, zero duplicate requests, 60 tokens summed from unique increments, 20,595 reviewed context characters, saved revision 13, archived source runtime, `realProviderCalled: false` and `providerThreadResumed: false`; the bundled Linux receipt confirms the same values with `runtimeMode: BUNDLED`.
Browser totals distinguish actual page flows from client-state checks. Windows/macOS native
model/file execution remains `NOT_RUN_UNSUPPORTED_SECURE_DIRECTORY`; their portable settings and
restart coverage is separate. Only Linux has native WebView interaction acceptance. Native Maven
skips unit tests; native M11 omits the task evaluator and native M12 uses its four-group subset.

### Preserved implementation and intermediate merge evidence

The implementation PR passes Linux 393 Java / 0 skips, 101 packaged groups and 21 browser cases
(18 actual page flows / 3 client-state checks); Windows 345 / 48 and 72 packaged groups; macOS
347 / 46 and 72 groups. Its native Rust counts are 9 / 10 / 9, with bundled M3/M11/M12/M14 counts
3/5/4/8 on Linux and 3/5/4/4 on Windows/macOS. Actual DEB, installed NSIS and ARM64 `.app`
lifecycles pass; only Linux runs the four native WebView checks. The three new M14 success
screenshots were individually inspected. These results remain bound to PR checkout f4df784.

The original ce26 master [core run](https://github.com/xzcode/ex-pilot/actions/runs/46957119538)
and [native run](https://github.com/xzcode/ex-pilot/actions/runs/46957119428) are intermediate
candidates. Core Linux 393/0, 101 groups and all 21 browser cases, and Windows 345/48 and 72 groups
passed. Native Linux passed on attempt 2 and Windows on its retained original attempt 1, including
actual package lifecycles. macOS had not established completed master acceptance when the guide
correction was selected. The ce26 Linux evidence ZIP was independently downloaded and rehashed;
its results and the original native receipts are retained in the acceptance record, not reused as
acceptance of `d82fb304ee3759c1a2f083ff041abaae816445bd`.

The ce26 native Linux first attempt stopped on Maven Central HTTP 429 before Rust or native
acceptance. First-attempt macOS core/native jobs were cancelled without a Runner or executed steps;
no cause or pass is inferred. Native attempt 2 retained Windows success while retrying unsuccessful
Linux/macOS entries. Retained Windows display IDs share the original Runner, timestamps, logs and
artifacts; a new display ID is not a second execution. Final-source retry history: both final workflows completed on attempt 1 with fresh actual executions on all three platforms; no failed-job rerun or retained earlier execution was needed.

The [workbench guide](agent-workbench.md) explains configuration, policies, immutable credentials
and backup. Follow-up creates a fresh linked turn; provider-private threads are not restored.
Removing the current key retains archived encrypted revisions; disabling a provider blocks those
runtimes after unresolved work is handled. Configuration/key files must be backed up with the
database while the application is stopped. No OS keychain or user-selected encryption key is used.

M14 does not replace the historical M13 draft request or its uploaded package bytes, and no M14
Release is created. DEVELOPMENT, unsigned/non-notarized packages and manual updates remain
explicit. Account-dependent live-provider gates, public-distribution attribution review, public
hosting, signing/notarization and billing integrations remain separately deferred.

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

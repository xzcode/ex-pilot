# Interface refresh verification

Date: 2026-12-19 (Asia/Shanghai).

## Source and scope

Baseline: `60ebd2d3bdbf614a0126ae3b0eed4b876e15d7de`. Both baseline push workflows
[Build and smoke](https://github.com/xzcode/ex-pilot/actions/runs/50282742433) and
[Native desktop packages](https://github.com/xzcode/ex-pilot/actions/runs/50282742506)
were observed completed/success before this UI work. Those results are not acceptance of this change.

The initial UI implementation is `f30fe5a06f7a7c3288c23d4515a75c3b56d9b4b0`.
It changes presentation and explicit navigation without changing provider permissions, credential
configuration, approval identity or recovery semantics. A follow-up also repairs the internal wait
scenario's text/cancellation ordering, as recorded below. The complete interface scope is described
in [the interface guide](../interface-refresh.md). Versions remain unchanged.

## Local preparation and checks

- Locked frontend dependency installation and `npm run build` (Vue type checking + production Vite
  bundle) passed during implementation. Final-source identity and gates are recorded below when run.
- `git diff --check` passed.
- Existing browser cases now also verify that keyboard/file navigation preserves a draft without
  task submission, following the approval notice does not decide the request, and browsing settings
  tabs with the keyboard does not discard an unsaved provider/key.
- Local fixture/model tests use disposable workspaces; this task does not use live model credentials.

The initial environment had a JRE with no `javac` launcher or `ct.sym`. A matching Debian
21.0.13.1 JDK was restored in scratch from the system's signed package source; the package SHA-256
was `25eb699c7897c0cd4c03460723c0e7d0b5a0faeb762628fce069bc452c1567d0`.
A Java 21 API probe produced classfile 65, then the 12-module `-DskipTests package` build passed.
This is compilation/packaging evidence, not a test pass.

The locked Playwright browser download returned 403. A signed Debian Chromium 156.0.8078.149 package
was obtained with complete shared libraries, but actual browser startup was refused by the execution
environment (`socket() Operation not permitted` in Chromium's process-singleton UNIX socket).
No sandbox/IPC policy was disabled or bypassed, and no local screenshot/browser success is claimed.
The existing GitHub Actions browser job is the actual rendered acceptance environment for this batch.

## First implementation: observed results and corrections

[Build and smoke 50439089306](https://github.com/xzcode/ex-pilot/actions/runs/50439089306)
tested `f30fe5…`. Its Linux job passed all 478 Java tests in 89 suites with zero failures, errors or
skips, the packaged smoke sequence, and all 40 browser cases in one 3.3-minute run. The Linux evidence
artifact was `17290715178`, 4,134,751 bytes. Its downloaded ZIP was verified against the API digest
`0a52a7655810f8ad3552fa13e2ecf47a8637444c2da0ad75c55de86dd3108745` before extracting its 35 screenshots.

The same source's [Native desktop packages 50439089322](https://github.com/xzcode/ex-pilot/actions/runs/50439089322)
completed successfully on Linux x64, Windows x64 and both Mac architectures. These native results do
not make the first implementation accepted: the separate Intel Mac core job failed, and screenshot
review found layout defects.

- Intel Mac job `155630761128` failed in
  `RemoteAccessLifecycleTest.exactApprovalAndCancellationUseExistingControlAndAuditOnlySafeMetadata`.
  The internal `wait` scenario could append its first text event after cancellation sampled its time
  but before cancellation committed. SQLite correctly rejected the older cancellation timestamp.
  `appendText` now uses the same `dispatchGate → store` order as other runtime writes, re-reads state
  and does not append after cancellation. SQLite's strict event ordering, approvals and real-provider
  paths are unchanged. A deterministic coordinated-thread regression reproduced the original
  `StoreConflictException` before the fix. After the fix, that case plus the existing remote-access
  and SQLite-store cases passed 22/22, with zero failures, errors or skips.
- Actual 1280×720 conversation and 390×844 mobile screenshots showed the composer's fixed percentage
  height clipping Agent/model controls or the send row. The composer now reserves a small visible
  conversation area while allowing its controls to fit, with sticky bottom actions. Empty-state
  flex margins avoid centering overflow above the scroll viewport. Existing browser cases now
  require complete Agent/model/send visibility and a long draft clear of the action row.
- About screenshots showed bottom controls clipped on desktop and outside the initial mobile view.
  About now keeps its header/actions visible around an independently scrolling content area.
  Existing tests check full visibility of close/copy/refresh at the original screen sizes, including
  expanded diagnostic content; the viewport has not been enlarged to hide the issue.

Four-theme workspace, chat, remote and management screenshots were inspected. Remote images named
`m9-mobile-approval-*` show the completed task after approval, not the pending-decision layout. Pairing,
boot/failure screens, software keyboards and a user's native desktop were not visually accepted by
these screenshots. Corrected layout screenshots and full exact-source CI remain pending below.

## Follow-up: rendered fixes and welcome-page scrolling

The combined correction was committed as `f83179846dacc3aab0ca6e2edbaa5d3b84c2bdd8`, tree
`a5d18cce89bf994e2631495dfae4ef38dd08c7c6`. Its
[Native desktop packages 50440961333](https://github.com/xzcode/ex-pilot/actions/runs/50440961333)
passed all four targets on attempt 1. Its Linux
[Build and smoke job](https://github.com/xzcode/ex-pilot/actions/runs/50440961361/job/155636855197)
passed 479 Java tests in 90 suites (zero failures/errors/skips) and all packaged smoke checks,
but the browser suite finished 39/40. This is a failed complete browser result, not acceptance.

The verified Linux evidence ZIP was artifact `17291201345`, 4,669,276 bytes, SHA-256
`a68e99550264e6c4f144951a3b4075419d480968b7cd3b91344865a17246190e`.
Actual white/black desktop and Chinese-mobile About screenshots confirmed full header/footer controls.
Desktop conversation and Harness screenshots confirmed complete Agent/model and send controls.
Their new boundary assertions passed. The mobile case passed send/Agent visibility, then failed
the welcome icon's full-visibility assertion with intersection ratio `0.26923078298568726`;
its later long-draft assertions had not yet run.

The retained trace showed the empty `conversation-scroll` at `scrollTop=117` immediately after
selecting a session, before opening settings, and at `77` after Chinese layout/return navigation.
Clearing the selected run replaced empty event arrays and queued `jumpToLatest` after session setup's
scroll restoration. That function did not require a selected run. Hidden-view restoration also used
`atEnd=true` for a saved `runId=undefined`, incorrectly following the bottom of an empty welcome page.

The final correction limits automatic end-follow to a selected run and limits hidden end restoration
to a saved real run; an empty welcome page retains its exact saved offset. Epoch/session/run identity
checks remain in place. The existing mobile case now also preserves an explicit 30px welcome reading
offset across settings navigation, then checks the full icon and the original long-draft/send bounds.
Existing real-conversation cases still verify their independent 140px reading position and end-follow.

## Acceptance status

The latest welcome-scroll correction passes frontend type checking and production build.
Complete browser and four-target core/native checks must run on its exact commit; earlier or partial
passes are not combined into final acceptance. No earlier milestone or real-model acceptance has
been substituted. Native user-Mac interaction remains a separate gate.

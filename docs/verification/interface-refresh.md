# Interface refresh verification

Date: 2026-12-19 (Asia/Shanghai).

## Source and scope

Baseline: `60ebd2d3bdbf614a0126ae3b0eed4b876e15d7de`. Both baseline push workflows
[Build and smoke](https://github.com/xzcode/ex-pilot/actions/runs/50282742433) and
[Native desktop packages](https://github.com/xzcode/ex-pilot/actions/runs/50282742506)
were observed completed/success before this UI work. Those results are not acceptance of this change.

This batch changes existing presentation and explicit navigation, not server execution, storage,
provider permissions, credential configuration, approval identity or recovery semantics. The complete
scope is described in [the interface guide](../interface-refresh.md). Versions remain unchanged.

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

## Acceptance status

Final packaged checks, complete browser suite, inspected four-theme/Chinese-mobile screenshots and
exact-source four-target CI are pending at this implementation checkpoint. No earlier milestone or
model acceptance has been substituted for them. Native user-Mac interaction remains a separate gate.

# M3 Web console candidate verification

Date: 2026-11-30. M2's live-provider gate remains open. This is a parallel M3 Web slice, not a
completed M3 milestone.

Observed on an authorized Ubuntu development host: Node 24.22.3 / npm 11.19.1, locked dependency
installation, Vue TypeScript check and Vite production build succeeded. The output contains
index.html, local JavaScript/CSS and generated bundled dependency attributions.

The existing M2 hosted run 46408429333 completed successfully on Linux, Windows and macOS.
For this new slice, PR [#1](https://github.com/xzcode/execvori-ex/pull/1) was validated by
[CI run 46418032069](https://github.com/xzcode/execvori-ex/actions/runs/46418032069) and merged.
The live-provider test remains separate.

The inspected authorized Linux hosts/devices did not have an installed authenticated Codex
executable on their accessible PATH. No credential or managed configuration was copied or changed.
The original M2 live-acceptance blocker therefore remains unresolved.

Limitations: no new provider integration, native desktop packaging, worktree creation, remote
control, general verification service, browser guard reconciliation or complete locale set.
The browser test uses a stub and proves neither real model access nor provider isolation.
The browser header capability reduces web-origin risks but is not authentication of local programs.

## Hosted acceptance — 2026-11-30

Tested PR head: 1d59736b22e1cfc1ef9a47f3750a83e37ee64333. Merged source commit:
35bcdd0290f2c94070b810f183c254516d38154d.

| Platform | Vue build | Java clean verify | Packaged smoke | Actual Chromium UI |
| --- | --- | --- | --- | --- |
| Ubuntu | Passed | Passed (84 tests) | Passed (18 groups) | Passed (1 workflow) |
| Windows | Passed | Passed | Passed | Not part of this matrix |
| macOS | Passed | Passed | Passed | Not part of this matrix |

Ubuntu logs report zero failures/errors/skips across the 84 Java tests. The Chromium test
created a project/session, started an approval fixture, reloaded the page and selected the
persisted pending approval, approved it, observed one terminal event, started a wait fixture,
canceled it and observed one terminal event, and verified theme persistence and locale switching.
The test uses the actual packaged WebFlux server and disposable SQLite, with no real model call.
Artifact inspection UI is implemented; the browser workflow did not exercise artifact contents.

The initial PR run 46417723273 failed because Spring's auto-configured WebTestClient was
bound to the application context without a transport Host/local address. The fix explicitly
connects to the real loopback listener. The same security checks were retained; the rerun passed.

[Packaged JARs](https://github.com/xzcode/execvori-ex/actions/runs/46418032069/artifacts/15377248332)
include the built Web console. They are CI artifacts, not a signed native desktop release.

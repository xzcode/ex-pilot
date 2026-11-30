# M3 Web console candidate verification

Date: 2026-11-30. M2's live-provider gate remains open. This is a parallel M3 Web slice, not a
completed M3 milestone.

Observed on an authorized Ubuntu development host: Node 24.22.3 / npm 11.19.1, locked dependency
installation, Vue TypeScript check and Vite production build succeeded. The output contains
index.html, local JavaScript/CSS and generated bundled dependency attributions.

The existing M2 hosted run 46408429333 completed successfully on Linux, Windows and macOS.
For this new slice the updated CI workflow additionally builds the frontend before Maven packaging
and runs a Chromium browser acceptance on Linux. Until a completed run is inspected, do not claim
Java regression, browser interaction or packaged UI acceptance for this slice. The live-provider
test is still separate.

The inspected authorized Linux hosts/devices did not have an installed authenticated Codex
executable on their accessible PATH. No credential or managed configuration was copied or changed.
The original M2 live-acceptance blocker therefore remains unresolved.

Limitations: no new provider integration, native desktop packaging, worktree creation, remote
control, general verification service, browser guard reconciliation or complete locale set.
The browser test uses a stub and proves neither real model access nor provider isolation.
The browser header capability reduces web-origin risks but is not authentication of local programs.

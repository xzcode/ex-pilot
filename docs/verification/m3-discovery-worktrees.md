# M3 discovery and worktree inventory candidate — 2026-11-30

Baseline: b9cc0b5. Candidate, not completion of M3 or live-provider acceptance.

## Local verification on Linux
- JDK 21.0.9, Node 24.22.3, Maven wrapper.
- Web: npm run build — passed (TypeScript and production assets).
- ./mvnw -B -ntp clean verify — passed, 88 tests, zero failures/errors/skips across eight modules.
- python3 scripts/smoke.py — passed 5 groups.
- python3 scripts/m1-smoke.py — passed 6 groups.
- python3 scripts/m2-smoke.py — passed 7 protocol simulation groups, not real Codex.
- npm test — Chromium did not launch because libgbm.so.1 is absent on the test host. No browser interaction outcome is claimed for this slice; run CI browser acceptance on a supported runner.

The added tests cover read-only inventory of real linked/locked worktrees and a nested directory rejection, malformed metadata, authorization and revocation in the HTTP API, PATH discovery without executing a binary, and rejection of candidate provider session creation. Browser coverage is extended to inspect an authorized worktree and revoke the grant.

No provider credentials or mandatory policies were modified. No actual Claude Code/OpenCode
execution, worktree mutation, desktop packaging, release, or real-provider acceptance is claimed.

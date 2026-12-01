# M5 context and recovery handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; native runtime profile: `0.5.0`.
**M5 implementation and all account-independent gates passed, including three-platform core CI
and native packages.** This work is in draft [PR #4](https://github.com/xzcode/execvori-ex/pull/4)
on `milestone/m5-context-recovery`,
based on M4 source `08004dc7cd4fcfdc5d7368b05914391d2085c0b7` and unmerged M4
[PR #3](https://github.com/xzcode/execvori-ex/pull/3). M4 is stacked on M3 PR #2.

The user explicitly requested M5 and previously deferred account-dependent gates because provider
accounts were unavailable. That deferral remains in force; it is not consent to a previously rejected
destination and does not complete earlier live-provider acceptance.

## M5 delivered

- Native context compaction measures the encoded full model request, retains original instructions
  and the latest complete exchange, and reduces older whole tool exchanges to bounded untrusted
  observations. It performs no additional model call and preserves call IDs and cumulative budgets.
- Versioned context images bind the canonical workspace identity, endpoint/model, key variable name,
  fixed command configuration and execution limits. No key value is stored. Images are strictly
  validated, bounded and checksummed; public checkpoint views expose metadata only.
- Each model/tool operation commits an intent before invocation; completion and the next checkpoint
  commit atomically. Unknown in-flight outcomes block continuation permanently for that source.
- Cooperative pause stops at a committed boundary. Explicit recovery requires a paused, uncanceled
  source, no unresolved operation, stopped-process reconciliation and review of current workspace
  state. It creates a single linked child, retains completed results/budgets and never reopens a
  completed attempt. Fresh retry remains a separate action that can repeat earlier work.
- Start/retry/resume idempotency keys survive concurrency, completion and server restart. The browser
  retains an uncertain submission in tab session storage, and explicitly repeats the original body
  and key after reload. CLI exposes checkpoint, pause, resume and optional idempotency keys.
- English/Chinese READMEs/UI, EX Brand V1.0 and existing themes remain consistent.

Read [context-recovery.md](context-recovery.md) for the exact workflow, policies and limitations;
[native-harness.md](native-harness.md) covers the unchanged model/tool authority.

## Local acceptance

**184 Java tests, zero failures/errors/skips; 34 packaged groups (5 foundation + 6 M1 + 7 M2
simulation + 8 M4 + 8 M5); all 3 browser flows passed.** Vue type checking/production build passed.
The browser test includes actual approved file writing, checkpoint pause, accepted recovery with a
lost response, reload and request-key reuse, with one continuation and no repeated write/approval.

M5 packaged acceptance uses real file effects, fixed-argv commands, SQLite, HTTP/SSE and owned JVM
termination/restart against a deterministic numeric-loopback model. It verifies partial tool-batch
continuation, retained budgets, compaction with no summarization request, configuration mismatch
refusal and recovery refusal after uncertain model or command work. The test process explicitly
owns/reaps its controlled orphaned command; production process policies are unchanged.

[Verification/m5.md](verification/m5.md) records exact commands, counts and corrections. Full Java
verification was repeated after strict Unicode idempotency correction; only the corrected native
browser test was repeated after its failure-injection plumbing changed. Other passing browser and
packaged flows were not redundantly rerun.

## Accepted CI and packages

Implementation `f0052c4941e8d8e1777e3a96cc8159f06e0ae5f8` passed
[Build and smoke 46588819295](https://github.com/xzcode/execvori-ex/actions/runs/46588819295):
Linux 184 Java tests, 5 Node checks, 34 packaged groups and 3 browser flows; Windows/macOS each
157 applicable Java tests plus 27 explicit native-profile skips, 5 Node checks and 21 packaged
idempotency/refusal groups. All failures/errors were zero. Skipped execution is not a passed gate.

The [native package regression 46588819315](https://github.com/xzcode/execvori-ex/actions/runs/46588819315)
also passed at that same implementation source. Windows and macOS passed their original actual
installer/application lifetime checks. Linux release compilation succeeded but its first Tauri
GStreamer dependency download failed the pinned hash gate. Official metadata/source and directly
downloaded bytes agreed; one Linux-only retry with unchanged source and verification passed Debian
packaging, installed lifetime checks and the actual native WebView workflow. Full jobs, artifacts,
hashes and coverage limits are in [M5 evidence](verification/m5.md).

Final candidates: [Linux Debian](https://github.com/xzcode/execvori-ex/actions/runs/46588819315/artifacts/15458584146),
[Windows NSIS](https://github.com/xzcode/execvori-ex/actions/runs/46588819315/artifacts/15459510170),
[macOS ARM64](https://github.com/xzcode/execvori-ex/actions/runs/46588819315/artifacts/15458987062),
and [executable JARs](https://github.com/xzcode/execvori-ex/actions/runs/46588819295/artifacts/15458223662).
They are unsigned development packages, with actual artifact provenance tied to the accepted source.
The final documentation-only follow-up updates this handoff, the roadmap and the M5 evidence;
executable and workflow inputs remain byte-for-byte unchanged.

## Important recovery boundaries

Only `native-api` advertises RESUME, for its local checkpoint format. Codex/Claude/OpenCode adapters
still create fresh provider sessions. Direct runtime calls without the supplied durable journal use
transient execution and cannot claim persisted recovery.

An active operation and a SQLite commit are not one external transaction. Never treat a STARTED
intent as completed or replayable merely because its workspace guard was reconciled. Shutdown
suppresses runtime events and refuses subsequent journal mutations, preserving uncertainty if an
outcome's evidence was dropped. Pause requests do not interrupt current operations; cancellation
remains separate and cannot turn into a resumable attempt. Operation IDs remain unique through a
continuation chain. Compaction does not reset budgets. Paused/server downtime is excluded from the
cumulative active-time budget, and checkpoint content does not freeze or roll back workspace files.

The native file profile still needs POSIX identities/link-count checks and secure directory streams.
With Java 21, Linux supports the tested profile; macOS/Windows explicitly report it unavailable.
Their desktop packages and generic storage/HTTP capabilities are separate acceptance scopes.
Named commands are individually reviewed trusted foreground host programs, with no OS sandbox.
No remote provider billing-stop acknowledgment or containment of hostile detached processes is claimed.

## Preserved earlier gates

M1 is complete. M2 real Codex coding/cancellation/failure remains deferred: the originally inspected
managed host could not write Codex's required installation identifier. No credential, provider home
or mandatory policy was changed to bypass it. See [M2 verification](verification/m2.md).

M3 provider adapters, managed worktrees and desktop packaging are implemented. M3/M4 accepted native
packages passed installed startup/restart on Linux, Windows and macOS; actual native WebView workflow
coverage is Linux. Their real-provider/model gates remain separate. See [M3 verification](verification/m3.md)
and [M4 verification](verification/m4.md) for accepted source commits and artifact provenance.

The OpenCode live gate additionally remains blocked by automatic approval review of transmission to
`models.opencode.ai`. Do not retry it through another model, wrapper or route. Its exact requested
scope/authorization is in [m3-live-scope.md](verification/m3-live-scope.md). The Claude gate separately
requires its own authorized login on a supported host. No M5 test contacted those destinations.

## Build and local gates

```bash
cd apps/web
npm ci --ignore-scripts --no-audit --no-fund
npm run build
cd ../..
./mvnw -B -ntp clean verify
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
python3 scripts/m4-smoke.py
python3 scripts/m5-smoke.py
cd apps/web
npx playwright install chromium
npm test
```

Use `mvnw.cmd` and an available Python 3 launcher on Windows. Linux executes complete native smoke;
Java 21 macOS/Windows explicitly verify unsupported-profile refusal while still running generic
idempotency, persistence and HTTP transport coverage. Test output stays under ignored `target/` or
`apps/web/test-results/`. Never commit credentials, private project content or raw execution logs.

Migration V004 upgrades existing stores while preserving prior records/events. Older binaries must
not reopen upgraded databases. Local prompts, checkpoints, outputs and pending browser submissions
are plaintext. Signed/notarized distribution, upgrades and broader productization remain M11.

## Next stage

**M6: MCP, Skills and repository instructions.** Implement explicit trust boundaries, scoped dynamic
tool discovery, versioned skill sources and instruction precedence. Preserve M5 checkpoint policy
binding and no-replay semantics when capabilities or instructions change. Multi-agent scheduling
remains M7, secure remote workers M8 and authenticated remote/mobile supervision M9. Do not use M6
as an excuse to silently broaden the existing native/third-party tool authority or previously blocked
network destinations.

# M6 explicit local extensions handoff

Development application/package version: `0.3.0-SNAPSHOT` / `0.3.0`; native runtime profile: `0.6.0`.
**M6 implementation and all account-independent gates passed, including three-platform core CI
and actual native packages.** Work is in draft
[PR #5](https://github.com/xzcode/execvori-ex/pull/5) on `milestone/m6-extensions`, based on
M5 final source `a7a657d9927aa745bf64948368eecad8748f5024` and unmerged
[PR #4](https://github.com/xzcode/execvori-ex/pull/4). The prior stack remains unmerged: M5 on M4
PR #3, M4 on M3 PR #2. M6 does not merge or release those candidates.

The user requested continuing M6 after M5 and previously deferred account-dependent acceptance
because accounts were unavailable. This remains in force. It is not authorization to transmit to
any previously rejected destination or a retroactive provider acceptance pass.

## M6 delivered

- Opt-in MCP 2025-11-25 stdio tools: explicit fixed-argv server configurations, bounded initialization
  and paginated discovery, tool allowlists, strict arguments/results, frozen identities and owned
  process/pipe cleanup. Each program start and each call require separate durable approval.
- Repository instructions are read through a bounded secure source loader, with root-to-deeper
  applicable AGENTS.md precedence. Selected Skills require exact version and SHA-256 pins at
  `.execvori/skills/<name>/SKILL.md`; metadata is available first and `load_skill` explicitly loads
  the full body. Sources never enable tools or execute scripts/references.
- Activated skill bodies survive local compaction and continuation. Native v2 checkpoints bind
  the source snapshot, operator extension configuration and discovered MCP catalog. Old v1
  images remain readable historical data but are explicitly refused for continuation.
- Source/configuration changes fail local resume preflight before child creation or process/model
  activity. Live catalog/executable compatibility is checked after the child receives fresh
  MCP startup approval, before pending tools or provider work. Completed tools are not replayed;
  uncertain in-flight outcomes remain unresolved even after workspace reconciliation.
- Authorized metadata-only HTTP/CLI/Web preview works without model credentials or enabled native
  execution on the supported filesystem profile. It shows sources/scopes/pins, configured MCP
  permissions and precedence without source bodies, argv or environment values. Project changes
  or grant revocation clear the UI. EX Brand V1.0 and English/Chinese views remain consistent.

Read [extensions.md](extensions.md), [context-recovery.md](context-recovery.md) and
[runtime-contract.md](runtime-contract.md) for exact configuration, authority and recovery semantics.

## Local acceptance

**216 Java tests, zero failures/errors/skips; 43 packaged groups; 5 Node checks; all 4 browser
flows passed.** Frontend type checking/production build passed. A focused 13-test MCP verification
and package step passed after the final strict argv-encoding and idle-cancellation assertions.

The packaged M6 gate starts real controlled Python stdio processes with real file effects, uses
SQLite and HTTP/SSE, pauses a partially completed tool batch, restarts its own JVM, continues only
unfinished work and verifies cumulative model usage and retained skill bodies. It also rejects
changed local sources, changed discovered metadata, mid-call tools/list_changed and uncertain
calls after a forced JVM loss. Its model responses are deterministic numeric-loopback fixtures.
No provider account or previously rejected destination was contacted.

The new browser flow uses real AGENTS/Skill files and a program that would create a marker if
launched, proving that preview is metadata-only. Chinese rendering and digest layout were visually
inspected. The full browser regression also preserves approvals, worktree controls, retained
submission keys, checkpoint continuation and SSE replay. Exact corrections and scope are recorded
in [verification/m6.md](verification/m6.md). Raw logs/build output remain ignored.

## Accepted CI and packages

Implementation `28e1890b8944c9b59078af456ea2ecea17dddd88` passed
[Build and smoke 46596120539](https://github.com/xzcode/execvori-ex/actions/runs/46596120539):
Linux 216 Java tests, 43 packaged groups, 5 Node checks and all 4 browser flows; Windows/macOS
each 176 applicable Java tests, 40 explicit native-profile skips, 22 packaged groups and 5 Node
checks. All failures/errors were zero. Their full native source/file harness remains unavailable;
the real standalone stdio MCP protocol tests pass independently on all three platforms. The exact
40 skipped cases and actual job IDs are in [M6 evidence](verification/m6.md).

[Native package run 46596120541](https://github.com/xzcode/execvori-ex/actions/runs/46596120541)
passed at that same source. Windows and macOS passed their original actual installed/application
lifecycle jobs, including a Windows installation under a Chinese/spaces path and a macOS
permission-preserving app archive. Their GUI interaction is not claimed. Linux compiled its
release binary but Debian bundling failed a pinned GStreamer dependency hash check. Official
source/release metadata and freshly downloaded bytes agreed, so only the failed Linux job was
retried once with unchanged code and verification. Actual retry job `142470031994` passed Debian
packaging, installed startup/restart/cleanup and the actual native WebView token, same-origin
mutation, stub-run and terminal SSE checks. Windows/macOS jobs were not rerun.

Available source-linked candidates: [executable JARs](https://github.com/xzcode/execvori-ex/actions/runs/46596120539/artifacts/15461990940),
[Linux Debian](https://github.com/xzcode/execvori-ex/actions/runs/46596120541/artifacts/15462541827),
[Windows NSIS](https://github.com/xzcode/execvori-ex/actions/runs/46596120541/artifacts/15461408691),
and [macOS ARM64](https://github.com/xzcode/execvori-ex/actions/runs/46596120541/artifacts/15462456187).
They remain unsigned development packages. [M6 evidence](verification/m6.md) records ZIP sizes,
hashes, exact coverage, the failed dependency observation and retry provenance. The final
documentation-only follow-up leaves executable sources and workflow inputs byte-for-byte unchanged.

M6's account-independent acceptance is complete. Earlier provider-account/destination gates remain
separate; the next feature milestone is M7.

## Important boundaries

MCP programs and named commands run with trusted host permissions, including possible filesystem,
network or program-owned credential access. Fixed argv appears in approval history; credentials
belong only in explicitly named environment variables, whose values are not retained. No OS sandbox,
remote billing-stop acknowledgment or hostile detached-process containment is claimed. Executable
hashes do not freeze dependencies/scripts/configuration loaded by a trusted program.

The protocol profile has no remote HTTP MCP, OAuth, resources, roots, sampling, elicitation or
asynchronous tasks. Unsupported schemas/results fail explicitly. Tool annotations never suppress
approval. Source scans are bounded and rechecked, not a filesystem transaction; source changes
at a checked boundary stop execution. Skill YAML is deliberately restricted and `allowed-tools`
is refused. Source/prompt/tool/checkpoint data and pending browser requests remain plaintext.

Only `native-api` advertises MCP_TOOLS, SKILLS, REPOSITORY_INSTRUCTIONS and RESUME. Third-party
adapters keep their original restrictions. The full native source/file execution profile still
requires POSIX link counts and SecureDirectoryStream. Java 21 Linux supports the tested profile;
macOS/Windows explicitly report it unavailable. Their desktop and standalone stdio protocol gates
are independent. No M6 scope silently broadens those earlier boundaries.

M5 idempotency, immutable terminal states, one continuation per source, cumulative budgets,
shutdown evidence suppression, retained guards and no replay of STARTED intents remain intact.
A fresh retry is separate and may repeat work. A final COMPLETE image requires no MCP restart.
MCP program startup can itself have effects, so every continuation reviews that startup again.

## Preserved earlier acceptance

M1 is complete. M5 implementation source `f0052c4941e8d8e1777e3a96cc8159f06e0ae5f8` passed
three-platform core CI and actual installed native packages, with final documentation at the M5
base source above. [M5 evidence](verification/m5.md) preserves its exact jobs/artifacts and the
single unchanged-source Linux dependency-download retry.

M2 real Codex coding/cancellation/failure remains deferred because the inspected managed host could
not write Codex's required installation identifier. M3 real Claude/OpenCode and M4 live model gates
remain pending. See [M2](verification/m2.md), [M3](verification/m3.md) and [M4](verification/m4.md).
No provider home, credential or mandatory policy was changed to bypass an acceptance blocker.

The OpenCode live gate additionally remains blocked by automatic approval review of transmission
to `models.opencode.ai`. Do not retry through another model, wrapper or route. Its requested scope
is in [m3-live-scope.md](verification/m3-live-scope.md). Account deferral is not destination consent.

## Reproduce local gates

```bash
cd apps/web
npm ci --ignore-scripts --no-audit --no-fund
npm run build
cd ../..
./mvnw -B -ntp clean verify
npm ci --prefix execvori-runtime-external --ignore-scripts --no-audit --no-fund
node --test execvori-runtime-external/src/test/js/opencode-guard.test.mjs
python3 scripts/smoke.py
python3 scripts/m1-smoke.py
python3 scripts/m2-smoke.py
python3 scripts/m4-smoke.py
python3 scripts/m5-smoke.py
python3 scripts/m6-smoke.py
cd apps/web
npx playwright install chromium
npm test
```

Use `mvnw.cmd` and the available Python launcher on Windows. Evidence remains under ignored
`target/` and `apps/web/test-results/`. Application/package versions stay unchanged. Distribution
is unsigned development packaging; signing, upgrades and broader productization remain M11.

## Next feature milestone

**M7 multi-agent scheduling.** Implement dependency graphs,
bounded concurrency, separate workspaces, conflict handling and durable verification evidence.
Preserve source/capability trust, per-operation approvals, checkpoint identity and no-replay
semantics. Secure remote workers remain M8 and authenticated remote/mobile supervision M9.

# Development roadmap

Milestones are acceptance gates, not delivery-date promises. Status: **M0 complete (2026-11-30)**; M1 is next. See the [verification record](verification/m0.md) and [handoff](handoff.md).

| Stage | Scope | Acceptance gate |
| --- | --- | --- |
| M0 — complete | Repository baseline, architecture, ADRs, build scaffolding | Six modules, documented runtime contract, clean build, packaged smoke, reproducible JARs and Apache-2.0 |
| M1 | Domain, local persistence, control API, fake runtime, CLI | Create project/session/run; stream typed events; approve, cancel, restart and replay without data loss |
| M2 | First real external runtime (Codex), local worker | Execute a real coding task in an authorized test repo, show diff and actual test output, handle cancellation and provider failure |
| M3 | Claude Code / OpenCode adapters, desktop/Web UI | Multiple projects and sessions, runtime capability discovery, Git worktree workflow, approvals, reconnect and consistent UI |
| M4 | Native harness foundation | Direct model API, typed tool loop, scoped file and shell tools, streaming, budget and cancellation |
| M5 | Native context and durable recovery | Context compaction, interrupted-run recovery, idempotency policy and regression scenarios |
| M6 | MCP, Skills and repository instructions | Explicit trust boundaries, dynamic tool discovery, versioned skills and instruction precedence |
| M7 | Multi-agent scheduling | Dependency graph, bounded concurrency, separate workspaces, conflict handling and verification evidence |
| M8 | Secure remote worker | Authenticated enrollment, leases, heartbeat, reconnect, revocation and isolation checks |
| M9 | Remote/Web/mobile control | Authenticated multi-device run supervision, approvals, logs, artifacts and cancellation |
| M10 | Engineering automation | Build/test/review pipeline, milestone tracking, scoped Git/CI/deployment integrations |
| M11 | Quality and productization | Cross-platform packaging, localization, themes, upgrades, adapter contract tests, task-level evaluations |
| M12 | Optional commercial services | Evaluate hosted workers, team access, billing and enterprise policies only after local product viability |

Security, observability, accessibility and validation are continuous requirements, not deferred until late milestones. Do not claim a stage complete if critical real-world acceptance is missing.

## M0 implementation checklist

- [x] Product direction and repository initialization.
- [x] Proposed architecture and milestone definitions.
- [x] Select Apache-2.0 and record the dependency policy.
- [x] Create the Maven parent and six modules: domain, runtime SPI, stub, control, server and CLI.
- [x] Add the deterministic test runtime and a Linux/Windows/macOS CI workflow.
- [x] Add development setup, four architecture decisions, the threat model and handoff notes.
- [x] Verify a clean build: 35 tests, zero failures/errors/skips; packaged CLI/HTTP smoke passed.
- [x] Repeat clean packaging without rerunning tests; both executable JAR SHA-256 values are unchanged in the same environment.

M0 is a runnable engineering foundation. Its HTTP demo returns a collected JSON result; it does not yet provide durable sessions, SSE, an approval API, a real model connection or a graphical client. Those remain explicit later gates.

## Development policy

Prefer vertical slices to placeholder modules. Each milestone should deliver a coherent feature, not an isolated decorative UI or speculative infrastructure. Keep evidence of integration results and state explicitly what was not tested. English default README and Chinese alternative; application locale follows system by default.

## Product model

Proposed: free local-first client, bring-your-own authorized provider credentials, optional paid cloud execution and team services. Project source is Apache-2.0. Pricing and trademark availability remain undecided; no paid service is currently offered by this repository.

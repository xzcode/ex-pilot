# Development roadmap

Milestones are acceptance gates, not delivery-date promises. Status: M0 planning initiated.

| Stage | Scope | Acceptance gate |
| --- | --- | --- |
| M0 | Repository baseline, architecture, ADRs, build scaffolding | Documented interfaces, clean reproducible build, smoke test and explicit licensing decision |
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
- [ ] Select license and record dependency policy.
- [ ] Create Maven parent, domain, runtime SPI and runnable server/CLI skeleton.
- [ ] Add minimal test runtime and CI build workflow.
- [ ] Add development setup, architecture decisions, threat model and handoff notes.
- [ ] Verify clean build and smoke run; record exact commands and results.

## Development policy

Prefer vertical slices to placeholder modules. Each milestone should deliver a coherent feature, not an isolated decorative UI or speculative infrastructure. Keep evidence of integration results and state explicitly what was not tested. English default README and Chinese alternative; application locale follows system by default.

## Product model

Proposed: free local-first client, bring-your-own authorized provider credentials, optional paid cloud execution and team services. Licensing, pricing and trademark availability remain undecided; no paid service is currently offered by this repository.

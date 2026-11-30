# ADR 0005: Durable local runs and explicit recovery

Status: accepted for M1

Date: 2026-11-30

## Context

M0 demonstrated a runtime facade but discarded results after each invocation. Project/session management, reconnecting clients and long-lived control-plane workflows need retained state. A process interruption must not be mistaken for completion or silently repeat work that might later have side effects.

## Decision

Add a storage interface to the control layer and a SQLite implementation in `execvori-storage`. Store projects, sessions, managed runs, approvals and ordered events with versioned migrations. Use WAL on local disk and require one owning server process per database through a file lock.

Commit state changes and corresponding events before publication. Serve JSON pages and SSE by reading committed event records. The sequence is the SSE reconnect cursor; event IDs and sequence values are retained across restarts. A page includes the committed log tail separately from its bounded list of rows.

Run accepted tasks in the background with configurable concurrency, default `4`. Keep the deterministic stub and introduce `normal`, `approval` and `wait` control-plane fixture scenarios. Their approval gate does not claim provider approval support.

On startup, leave terminal results intact, make queued tasks eligible for dispatch, pause interrupted active/approval-waiting/recovering runs, and expire stale pending approvals. Append recovery events. Do not automatically re-execute previously active work. Explicit retry creates a new ID and `previousRunId` link; it does not mutate or resume the original attempt.

Keep the server local-only. Default data is `~/.execvori/execvori.db`, overridable with `execvori.database.path`. Persisted prompts and workspace paths are plaintext; no encryption or credential-management claim is made.

## Consequences

The service can retain execution history and recover a coherent control-plane state after interruption. CLI commands can operate on persistent resources and SSE clients can reconnect from a processed cursor. A fixture success still provides no AI coding capability.

SQLite and process ownership are appropriate for the current local deployment. Remote shared storage, multiple schedulers, external provider resume, distributed leases, retention/backup automation and encrypted secrets require later designs. Resource/page bounds do not impose an arbitrary lifetime project/session/task-count limit.

## Acceptance approach

Unit/integration tests verify storage and lifecycle contracts. The packaged M1 smoke script uses a temporary database, exercises approval/cancellation/replay, force-kills the server and restarts against the same state. It checks retained event IDs, paused interrupted runs, expired approvals, unchanged completed results and linked new attempts. Observed results are recorded in [M1 verification](../verification/m1.md); this ADR alone is not evidence of a passing run.

SQLite's operating constraints are documented in its [official WAL reference](https://www.sqlite.org/wal.html).

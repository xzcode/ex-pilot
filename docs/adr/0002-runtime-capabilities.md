# ADR 0002: Explicit runtime capabilities and a deterministic demo

Status: accepted for M0

Date: 2026-11-30

## Context

Agent runtimes differ in session recovery, event semantics, approvals, cancellation and authentication. A uniform facade must not imply that every adapter implements every operation. A first build should exercise the interface without using credentials or changing a user's workspace.

## Decision

Describe each runtime with an identifier, name, version and a set of implemented capabilities. Define session lifecycle, typed callback events and cooperative cancellation in a plain Java SPI. Unsupported operations, including stub resume, fail explicitly.

Ship one `stub` runtime declaring streaming text and cancellation. Its deterministic text explicitly identifies the demonstration. Execution does not contact a provider, spawn a process or manipulate workspace files. UUIDs and timestamps are generated per invocation.

Expose the demonstration through a shared control facade, CLI and a local HTTP endpoint returning the completed result and event list. Keep in-memory demonstration results separate from future persisted sessions and run APIs.

## Consequences

Contract tests and packaging checks can run without a model account or paid service. The demo establishes API shape and lifecycle behavior, not AI capability, coding quality or provider compatibility. HTTP SSE, real approvals, durable replay and recovery need their own acceptance evidence later. Capability declarations must evolve with actual adapter support rather than optimistic product labels.

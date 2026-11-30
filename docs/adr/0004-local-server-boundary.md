# ADR 0004: Local-only M0 server

Status: accepted for M0

Date: 2026-11-30

## Context

M0 needs a real HTTP entry point to verify packaging and the runtime facade. It does not yet have authenticated users, a browser client or remote-worker credentials. Exposing this foundation as a public service would exceed its intended boundary.

## Decision

Bind to `127.0.0.1:7820` by default. Reject non-loopback bind addresses and a separately configured management port. Expose only basic health through Actuator by default. Reject unsafe requests containing a browser `Origin` header, require JSON for the demo, and bound request bodies and prompts.

Do not add an unauthenticated remote-mode override to make a demo easier to access. A later authenticated client/worker milestone will revise this boundary together with its threat model and acceptance tests.

## Consequences

Local CLI tools can exercise the API while the product has no remote authentication story. Other software on the machine can still reach it, and a reverse proxy or tunnel can expose it; the supported setup excludes those deployments. These controls are neither a sandbox nor a defense against a compromised local user. See the [threat model](../security/threat-model.md).

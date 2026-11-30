# ADR 0001: Modular Java foundation

Status: accepted for M0

Date: 2026-11-30

## Context

Execvori EX needs a common execution boundary for external runtimes and a later native harness. The first milestone must build and run locally without requiring a distributed platform or a model account. Java 21 and Maven are the established engineering baseline.

## Decision

Use a Maven multi-module build with six initial modules: domain, runtime SPI, stub runtime, control, server and CLI. Domain, SPI, stub and control have no third-party runtime dependencies. The server uses Spring Boot 3.5.16 / WebFlux; the CLI is a plain Java executable. Both invoke the shared demo facade.

Pin the Maven distribution, build plugins and dependency management centrally. Compile for Java 21. Use a common build-output timestamp to support reproducible packaging; reproducibility claims require observed comparisons recorded in verification, not merely this setting.

Add persistence, clients and worker modules when a functioning vertical slice needs them. SQLite remains the first planned storage adapter. Avoid mandatory distributed infrastructure for local use.

## Consequences

The core can be tested without Spring and can be reused by future clients. The initial control facade is intentionally small and synchronous; the server schedules it outside event-loop threads. Durable orchestration, backpressure and remote execution require later designs. M0 does not establish a forever-stable public SDK.

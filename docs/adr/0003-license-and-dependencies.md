# ADR 0003: Apache-2.0 and dependency policy

Status: accepted for M0

Date: 2026-11-30

## Context

The planning baseline left licensing undecided and recommended Apache-2.0. Completing M0 includes making that decision concrete. The project is intended to support local use, extension and possible future commercial services.

## Decision

License project-owned source under Apache License, Version 2.0. Include the canonical [license text](../../LICENSE), a project [NOTICE](../../NOTICE) and license metadata in the Maven build. Copyright attribution is `2026 Execvori EX contributors`.

The source of the license text is the [Apache Software Foundation](https://www.apache.org/licenses/LICENSE-2.0.txt). Use the canonical English text; the Chinese README describes the choice without substituting a translation of the terms.

Document dependency selection, version management and attribution in the [dependency policy](../dependency-policy.md). Keep the inner runtime modules free of third-party runtime dependencies. Preserve the terms of each third-party package and do not import reference-product source without checking its origin and license.

## Consequences

Source users have a concrete license rather than relying on public repository visibility. The license includes its own redistribution conditions; this ADR does not replace them. Third-party licensing, trademarks and provider-service terms remain separate matters. M0 establishes a policy, not a completed legal audit of future products or dependencies.

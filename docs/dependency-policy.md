# Dependency and attribution policy

## M0 baseline

Project-owned source is Apache-2.0. The [LICENSE](../LICENSE) is the canonical full text published by the [Apache Software Foundation](https://www.apache.org/licenses/LICENSE-2.0.txt); the project [NOTICE](../NOTICE) records attribution. Third-party packages keep their own licenses and notices.

| Area | Current dependency boundary |
| --- | --- |
| Domain, runtime SPI, stub and control | JDK only at runtime |
| CLI | Project modules only at runtime |
| Server | Spring Boot / WebFlux / Actuator and their managed dependencies |
| Unit tests | JUnit Jupiter; server tests also use Spring's test facilities |
| Build | Maven Wrapper, centrally pinned Maven plugins and Spring Boot dependency BOM |

The exact dependency graph is determined by POMs and the resolved Maven artifacts, not this summary. M0 does not claim a completed automated vulnerability scan or exhaustive transitive-license audit. The build and smoke checks verify compilation and behavior, not the security or license status of every dependency.

## Adding or updating a dependency

1. Explain the required capability and why the JDK or an existing dependency is insufficient.
2. Prefer an upstream-maintained package and its official repository/artifact. Pin a version, or use an explicit centrally managed BOM version. Avoid dynamic ranges and third-party snapshot dependencies in a distributable build.
3. Inspect the direct and relevant transitive licenses, copyright notices and redistribution requirements. Record additional notices when needed; do not assume all dependencies share the project's license.
4. Review maintenance status, advisories and runtime permissions relevant to the use case. Record compatibility tradeoffs when an upgrade changes behavior.
5. Verify the affected contract or workflow and document the observed result. Keep framework/vendor dependencies outside the domain and runtime SPI.

Maven distribution updates must update the wrapper distribution URL and checksum together. See the [official Maven Wrapper documentation](https://maven.apache.org/wrapper/) for supported wrapper configuration.

## Source and distribution rules

Do not copy code, branding, fixtures or assets from reference products without recording their origin and applicable terms. Studying an interface or architectural pattern does not require importing that product's implementation. M0 imports no source from Codex, T3 Code or other agent products.

Preserve applicable `LICENSE`, `NOTICE` and copyright files when packaging project source and dependencies. The server's nested dependencies retain their own embedded metadata. Before publishing a distributable release, review the resolved runtime graph and ship additional attributions required by the actual packaged artifacts. Source licensing does not settle trademarks, model-service terms or subscription authentication rules.

Generated outputs, local caches, downloaded SDKs and private package credentials do not belong in Git. Builds must not depend on an undocumented private artifact repository. Any future commercial integration needs its own documented interface and redistribution review.

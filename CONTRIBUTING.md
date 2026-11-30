# Contributing to Execvori EX

Start with the [development guide](docs/development.md), [architecture](docs/architecture.md) and [roadmap](docs/roadmap.md). Work toward the next verified vertical slice and keep implemented behavior distinct from planned features.

## Development workflow

1. Install JDK 21 and use the repository's Maven wrapper.
2. Keep domain and runtime interfaces independent of Spring or a vendor SDK.
3. Make a focused change with meaningful validation of the behavior or failure mode it introduces.
4. Run `./mvnw -B -ntp clean verify`; run `python3 scripts/smoke.py` when entry points, packaging or HTTP behavior change.
5. Document the observed results and any untested platform or external integration. Do not mark a milestone complete from a model's statement alone.

Use `mvnw.cmd` and an available Python 3 launcher on Windows. CI is useful evidence only when its run has actually completed successfully; a committed workflow is not a passing run.

## Changes and dependencies

Record changes to architecture boundaries in `docs/adr/`. Update both README languages when changing user-facing setup or scope. Add dependencies through the root build and follow the [dependency policy](docs/dependency-policy.md). Keep generated files, downloaded toolchains, logs, credentials and local environment configuration out of commits.

Tests should target contracts and material regressions, especially state transitions, cancellation, capability errors and access boundaries. Avoid tests that merely restate configuration or repeatedly exercise unchanged code without resolving a remaining risk.

## License

Contributions intentionally submitted for inclusion are governed by the project's [Apache License 2.0](LICENSE), unless explicitly stated otherwise. Preserve applicable copyright, license and attribution notices. Disclose the origin and license of any third-party source included in a change.

Security reports should describe a reproducible impact without including credentials or private user data. See the [threat model](docs/security/threat-model.md) for the supported M0 boundary.

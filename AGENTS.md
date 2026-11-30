# Working on Execvori EX

## Current scope

Read `docs/roadmap.md` and `docs/handoff.md` before extending the application. M0 provides a
local demonstration runtime and build foundation. Real agents, durable sessions, a desktop
client and remote workers have separate acceptance gates; do not describe planned features as shipped.

## Architecture

- Use Java 21 and the checked-in Maven Wrapper. Keep dependency and plugin versions in the parent POM.
- Domain, runtime SPI, stub and control modules use the JDK only in production. Spring belongs in the server adapter.
- The CLI and server share application services. Keep provider-specific assumptions out of the domain model.
- Advertise only implemented runtime capabilities. An unsupported feature must be explicit.
- Terminal run states are immutable; a retry is a new attempt. Preserve typed event IDs and ordering.
- M0 binds loopback only, stores no credentials and executes no shell commands. Adding any execution or remote access requires implementing its permission boundary as part of that feature.

## Verification and documentation

Run `./mvnw -B -ntp clean verify` (Windows: `mvnw.cmd`) for the Maven acceptance gate, then
`python3 scripts/smoke.py` against the packaged applications. The smoke command starts and
stops its own server on an ephemeral local port. Add tests for concrete lifecycle, integration
or permission risks; avoid repeating checks with no remaining risk to resolve.

Update the English and Chinese READMEs together when user-facing behavior changes. Record
actual commands, outcomes and remaining limitations in the milestone evidence and handoff.
Never put credentials, private project content, build output or execution logs into Git.

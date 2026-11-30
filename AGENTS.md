# Working on Execvori EX

## Current scope

Read `docs/roadmap.md` and `docs/handoff.md` before extending the application. M1 adds local
SQLite persistence, durable event replay, approvals, cancellation and recovery to the demonstration
runtime. Real agents, a desktop client and remote workers have later acceptance gates;
do not describe planned features as shipped.

## Architecture

- Use Java 21 and the checked-in Maven Wrapper. Keep dependency and plugin versions in the parent POM.
- Domain, runtime SPI, stub and control modules use the JDK only in production. Spring belongs in the server adapter.
- The CLI and server share application services. Keep provider-specific assumptions out of the domain model.
- Advertise only implemented runtime capabilities. An unsupported feature must be explicit.
- Terminal run states are immutable; a retry is a new attempt. Preserve typed event IDs and ordering.
- Commit run state and its events atomically. Publish only committed events; reconnect with durable per-run sequence IDs.
- One process owns a database, and one worker owns a session at a time. Restart pauses interrupted work; retries are explicit linked attempts.
- The server binds loopback only, stores no provider credentials and executes no shell commands. Adding any execution or remote access requires implementing its permission boundary as part of that feature.

## Verification and documentation

Run `./mvnw -B -ntp clean verify` (Windows: `mvnw.cmd`) for the Maven acceptance gate, then
`python3 scripts/smoke.py` and `python3 scripts/m1-smoke.py` against the packaged applications.
Both commands use temporary databases and ephemeral local ports; M1 smoke deliberately
terminates and restarts its own child server to verify recovery. Add tests for concrete lifecycle, integration
or permission risks; avoid repeating checks with no remaining risk to resolve.

Update the English and Chinese READMEs together when user-facing behavior changes. Record
actual commands, outcomes and remaining limitations in the milestone evidence and handoff.
Never put credentials, private project content, build output or execution logs into Git.

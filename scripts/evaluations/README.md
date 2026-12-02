# Task and adapter contract evaluation

`python3 scripts/m11-evaluate.py --list` prints the versioned task catalog, protocol scenarios,
required capabilities, platform requirements and live-account prerequisites without starting a
provider. The current task is `intervals-v1`, shared with the existing M2/M3 real-provider gates.
Its unchanged independent verifier covers eight behavioral requirements.

## Default fixture gate

After building the packaged application, run:

```sh
python3 scripts/m11-evaluate.py --java /absolute/path/to/java
```

The default evaluates Codex, Claude Code and OpenCode through the actual packaged management
service using dedicated checked-in Python protocol peers. It creates disposable Git repositories,
grants only those repositories and submits an immutable defect seed. Each peer proposes its edit
through its real adapter approval path and writes only after approval. The evaluator never writes
the corrected answer. The verifier is outside the provider workspace; its hash is checked before
the candidate is assessed in a separate Python process.

Use `--provider codex`, `--provider claude-code` or `--provider opencode` for a focused adapter
diagnostic. Use `--output /path/to/new/evidence` to preserve another run. An existing nonempty
evidence directory is refused rather than silently mixing old and new results. `--startup-timeout`
and `--run-timeout` bound the owned application and task lifetimes; the independent verifier has
its own ten-second deadline.

For an already built candidate at another location, `--server-jar /absolute/path/to/server.jar`
selects that exact package. The report retains its actual manifest version and SHA-256. Testing
an earlier package is a diagnostic only and does not establish acceptance of newer source.

| Scenario | Required observation | Task success |
| --- | --- | --- |
| `repair` | One approved real source change, unchanged Git history/scope, successful runtime and all independent checks pass | True |
| `false-success` | Runtime reports success but source remains defective and unchanged | False |
| `faulty-repair` | Runtime reports success after one approved real edit, but independent behavior still fails | False |
| `denied` | A complete proposal is actually denied, source remains unchanged and the verifier fails | False |
| `crash` | The owned peer exits unexpectedly; the attempt fails without a source mutation | False |
| `cancel` | A started peer is observed waiting, canceled and stopped before the terminal result | False |

Each supported adapter also checks contiguous durable events, a matching terminal event, exactly
one owned provider execution per attempt, process cleanup and workspace-guard release. A protocol
completion alone never establishes task success. OpenCode can finish its protocol turn after a
denied tool; the denied task still scores false. Negative scenarios can pass their **contract**
while their **task** remains unsuccessful.

Windows explicitly refuses the current Claude/OpenCode file profiles. The gate actually attempts
session creation and verifies `503 RUNTIME_UNAVAILABLE`, no created session and zero peer
executions. Its six task scenarios are then `NOT_RUN_UNSUPPORTED`, with `contractPassed: null`;
they are not counted as passed cases. Unexpected account/policy blocks on a supported host fail
the gate and retain their diagnostic rather than becoming platform skips.

## Evidence and interpretation

The default output is `target/m11-evaluation-fixture/`. `result.json` has schema version 1,
`mode: CONTRACT_FIXTURE`, `realProviderCalled: false`, source/JAR/runner/peer/catalog/verifier
identities, provider capabilities/prerequisites and the per-scenario results. Each executed case
retains its events, actual Git diff, source checksum, before/after independent result and reviewed
approval receipt. `contractPassed` and `taskSucceeded` are independent fields. Summary counts
separate executed contract cases, unsupported cases, positive fixture tasks, rejected negative
tasks and live-provider tasks.

These deterministic repairs establish adapter wiring and the evaluator's ability to reject false
success. They do not measure model capability, model success rate, the real OpenCode Node guard,
network availability or live provider quality. Existing account/destination-dependent gates remain
open. No fixture selects a production CLI or contacts a model endpoint. Operator HOME, CODEX_HOME,
credentials and mandatory policy files remain unchanged; only the owned fixture server receives
the explicit test peer and the account-free in-memory fixture setting.

## Later, separately authorized live acceptance

`--mode live` requires one `--provider`, its actual `--executable`, and the explicit
`--run-real-provider` flag. It delegates the existing `scripts/m2-codex-smoke.py` or
`scripts/m3-provider-smoke.py` gate using the same task seed/specification/verifier, retaining their
approval, cancellation, process-failure and provider-policy checks. `--model` is optional. There
is no automatic live fallback, authentication change, credential copy or policy workaround.

The current M11 acceptance does **not** execute this mode. A command-line opt-in does not resolve
an unavailable account or an external-destination approval rejection. Consult the preserved
[live scope](../../docs/verification/m3-live-scope.md) and account prerequisites before any later
authorized run. A new live launch must produce a fresh successful underlying report; an earlier
result cannot satisfy it. Even a passed live result establishes one scoped task, not a broad model
benchmark. Its report uses `REAL_PROVIDER` and never joins fixture success counts.

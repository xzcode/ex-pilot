# Working on EX Pilot

## Current scope

The application is in development and has not undergone user-machine acceptance. Do not add
historical v1/v2 checkpoint adapters or other development-version compatibility work unless the
user later requests it. Preserve current-version persistence, exact ownership and uncertainty
handling. Runner fixtures and package lifecycles are not real-provider or user-machine acceptance.

Read `docs/roadmap.md` and `docs/handoff.md` before extending the application. M1 provides local
SQLite persistence, durable event replay, approvals, cancellation and recovery. M2 adds an optional,
disabled-by-default Codex app-server adapter and explicitly authorized local execution. Its real
coding acceptance gate must pass before M2 is called complete; protocol fixtures alone do not count.
M3 adds optional Claude Code/OpenCode file-tool adapters, managed worktrees, Vue views and Tauri
packages. M3 live-provider/native acceptance remains separately tracked; remote workers have later gates.
M4 adds the native HTTP model/tool loop. Account-dependent gates are deferred by the user; preserve
their pending status while developing the next slice. The native profile is disabled by default,
uses scoped POSIX file tools and individually approved operator-configured host commands.
M5 adds local context compaction, durable operation intents/checkpoints, explicit new-attempt
continuation and idempotent submissions. Never replay an uncertain started operation or reset
budgets during continuation. Preserve the explicit workspace review and retained-guard boundary.
M6 adds opt-in repository instructions, exact-pinned local Skills and the MCP 2025-11-25 stdio
tools subset. Source guidance and tool metadata never grant authority. A configured MCP program
requires reviewed startup and every call requires an audited approval decision, including read-only hints.
Bind sources/configuration and the discovered catalog into recovery; never silently rediscover
changed tools and continue. M6 introduced checkpoint v2; the M15 contract below advances the current format to v3.

M7 adds durable local DAGs with atomic node/run creation, dependency and concurrency checks both
before selection and at claim, and independent authorized managed worktrees at one common base.
Freeze a graph before canceling its children. Never release failed/paused dependencies, detach a
workflow retry/resume or claim that all-successful runs establish verification. Keep append-only
Git/tool evidence historical; path overlaps require review, and code integration is explicit.

M8 adds a separate opt-in Worker TLS listener and an outbound-only standalone Worker process.
Never expose the loopback management API or reuse browser capabilities as Worker credentials.
Pin the controller identity, keep credentials/configuration outside authorized workspaces, and
require explicit project-to-Worker workspace/profile bindings. RemoteRuntime retains the existing
Run/session/controller guard, with one unresolved lease per Worker and no automatic reassignment.
Heartbeat, ordered evidence ACKs and final cleanup proof use the durable lease identity; remote
PIDs never enter local ProcessHandle checks. FINISHED evidence is not a published terminal Run
until its final proof and processed cursor commit together. Preserve both local/host Worker guards
and controller uncertainty across process loss; a new state directory must not bypass a retained
host claim. Recovery first inspects/reconciles the Worker host, then the controller. M7 local DAGs
reject remote sessions, and this profile offers neither remote checkpoint continuation nor MCP.

M9 adds a separate opt-in HTTPS human supervision listener. Keep the local management API and
Worker credentials independent. Pair a named device only with a local operator-created, expiring,
single-use invitation carrying an explicit nonempty project scope and VIEWER or OPERATOR role.
Store only credential hashes, use Secure/HttpOnly/SameSite cookies, enforce exact origin and CSRF
checks, and recheck expiry/revocation/scope for each read, action and SSE page. VIEWER is read-only;
the base OPERATOR profile may decide existing approvals or cancel tasks. The explicitly requested
Web/native-mobile extension adds a separate `allowTaskCreation` capability, default false and
frozen on a new OPERATOR invitation/device. Existing devices never inherit it. Only this capability
can submit ordinary tasks to existing scoped sessions or reviewed successful follow-ups; it cannot
retry/resume work, change grants, reconcile uncertainty or administer Workers/devices. Recheck current
workspace authorization inside dispatch, including stub sessions. Do not let direct IDs bypass scope.
Device revocation and remote actions use the dedicated access gate; never hold the store monitor
while entering ExecutionService's dispatch gate. Audit requested and observed outcomes separately.
Remote UI state and streams clear on authentication loss, and credentials never enter browser
storage or URLs. Device-bound request UUIDs use durable idempotency; an absent receipt never proves
nonexecution or permits automatic replay. Follow-up display uses explicit retained user-prompt
metadata, not parsing the internal execution prompt. The standalone Kotlin Android and SwiftUI iOS
clients share the HTTPS Web task views and provide native connection/lifecycle controls. Keep HTTPS,
same-origin navigation, session-clearing on connection change, and stale callback rejection; do not
add a privileged JavaScript bridge or TLS bypass. Build and verify the actual APK, simulator app and
unsigned device archive separately. Public hosting, signing, physical-device and live-provider
acceptance remain explicit separate outcomes.

M10 adds default-off host-configured engineering profiles. Bind immutable plans, dedicated sessions
and runs atomically; approve each fixed BUILD/TEST/REVIEW or separate Git/CI/deployment action.
Use DURABLE_OPERATIONS without RESUME, and reject generic creation, retries, continuation and DAG
bypasses. Retain source/configuration/executable identities and recheck after approval. Successful
checks require explicit evidence review; milestone acceptance binds the exact review revision and
requires review again when that revision changes. Git/HTTP uncertainty keeps its intent and guard;
record stopped-process and target observations through engineering reconciliation, then explicitly
retire the paused attempt. Never replay an uncertain effect or equate a remote receipt with job or
deployment completion. M9 approve/cancel must refuse engineering runtime sessions.

M11 adds build-owned product metadata, package inventory verification and offline SQLite data
protection. Keep compatibility/history checks read-only before write-open or journal changes;
create a verified private snapshot before a nonempty schema migration. Database identity must
have a verified single hard link so aliases cannot bypass ownership or select a different WAL.
Snapshots preserve history but use non-executable container headers; restore only to a new,
checksum-selected isolated copy. Never activate old queues, credentials or revoked devices from
a snapshot. Maintenance shares the database lease and refuses an online store; it is not exposed
through HTTP or M9. Preserve incomplete destinations on failed publication and report uncertainty.
Package checks run before Java and cover the complete resource inventory; unsigned inventories
are consistency checks, not publisher authentication. Keep build revisions honest and distinguish
the accepted implementation from later documentation. Only locale/theme cross UI tabs.

M12 adds explicit single-deployment team governance, scoped M9 member pairing and observed usage.
Unmanaged resources retain prior behavior until explicitly assigned; no flag may bypass persisted
governance. Team ownership is permanent in this version; require idle resources and revoke old
project-scoped access on adoption. Managed-worktree children inherit their parent team. Enforce
runtime admission and quota at common run insertion/claim and before queue pagination; retain
guarded/uncertain work in quota accounting. Team changes never release guards or replay effects.
Use the M9 access gate before the store for permission changes; no store-to-execution lock inversion.
Team/device scope and role remain intersections, never new human administration/engineering authority.
Suspension, member removal and restrictive policy changes permanently revoke affected credentials;
re-enabling does not revive them. Require matching project/Worker ownership at original bind/offer
transactions and current policy before an offered lease is claimed, while accepting existing
heartbeat/evidence/cleanup under the old lease identity.
Freeze run attribution at admission and sum unique MODEL_USAGE increments, not cumulative values;
missing reports stay unknown. Usage is non-monetary evidence, not paid settlement or a provider invoice.
The local administrator remains trusted; this is not hostile-tenant or OS isolation.

M13 adds source-bound development-preview preparation. Keep the product version/channel separate
from the delivery-tooling stage. Select successful core/native push-to-master runs at one exact
commit, including executed platform gates, and verify official artifact ZIP digests before extracting
only the expected downloads. Preserve actual embedded revisions and original package bytes.
Publishing tools create drafts with the prerelease flag only; they never overwrite assets, delete
partial drafts or retry unknown remote mutations. Source evidence and checksum inventories are not
code signatures or completed public-distribution dependency attribution reviews. PR validation stays
read-only; only the separately scoped trusted-master draft job receives repository write access.

M14 adds a local Agent workbench with persistent providers, model configurations and reusable
templates. The user authorized graphical configuration and explicit permission-policy automation.
Bind each configured runtime to an immutable revision, including its model, instructions, prices
and policy. Editing settings must not silently retarget existing sessions, queued work or native
checkpoints. Disable/delete must respect unfinished attempts and retained workspace guards.
Keep credentials in the private application-encrypted configuration store; never return a key to
the browser or include it in run/event/checkpoint history. Browser storage must not retain keys.
The local operator controls these settings; M9 devices gain no configuration authority.

Policies default to individual review. Explicit automatic read rules apply only to typed trusted
local-file operations within an already authorized workspace, with a durable per-call decision.
An MCP read-only hint or a provider-supplied description grants no automatic authority. Team
runtime restrictions still match the exact configured runtime identity. Keep denied operations
and policy revisions visible in the audit history.

A follow-up to a completed task is a new user-authorized turn with recorded source/context identity;
portable reviewed conversation context is not an external provider's private thread. Model changes
must be explicit and preserve that lineage. Interrupted native continuation still uses its exact
checkpoint and retained budgets; never replay an uncertain operation as a fresh follow-up.
Usage estimates use configured prices and actually reported increments. Missing usage, model-call
timing or prices stays unknown; an estimate is neither a provider bill nor a spending guarantee.

M15 adds explicit project memory, frozen reviewed inputs and native Harness state. Catalog mutations
require revisions; selection is per-task and never grants authority. Commit each run and its exact
note snapshot/idempotency receipt together, rechecking the catalog inside admission. Replay existing
receipts before current-state validation; changed bodies conflict. Memory edits/deletion must not
retarget queued/running history, retries or checkpoint continuation. The memory API is local only.

Native v3 checkpoints retain plans, correction counts, refusal fingerprints and exact unexecuted-call
receipts. Earlier v1/v2 images are historical and explicitly refused, never silently migrated. Plans
are model-reported progress, not independent verification or permission. Confirmed tool errors and
pure whole-batch preflight rejections may provide bounded feedback; unknown outcomes, malformed
protocols and denied requests do not authorize automatic replay. Check a stopped lineage before
starting MCP or any other effect. Compaction retains original/latest context, plans, tool identities
and every cumulative budget. Budget artifacts describe the exact request before sending, while
final observed usage remains separately reported.

M16 adds reviewed model-generated local collaboration plans, deterministic allocation among
operator-selected eligible sessions, and explicit queued reassignment or stopped-node takeover.
Only completed run TextDelta output may supply graph text; model output never supplies workspace,
session or runtime authority. Revalidate the exact source and plan hash, and atomically save the
source receipt with the DAG, initial attempts and idempotency receipt. Replay an existing receipt
before current eligibility checks. Preserve every prior attempt's run/session/workspace ownership;
replacing the current node must not enable generic retry/resume, bypass team quotas or release a
retained guard. Manual new attempts have no arbitrary lifetime-count limit; history is paginated.

Git integration uses an independently authorized idle target managed worktree. Bind each preview
to current node attempts, source identities, HEADs and actual tracked/untracked file contents.
Create source snapshots with private indexes; never alter workers' real index, files or branches.
Compute actual Git merge results and refuse conflicts. Apply only the reviewed result after exact
source/target revalidation, with a durable intent and target reservation before effects. An unknown
outcome preserves recovery state and never triggers automatic replay/reset. Successful integration
is a local Git result, not a push, test pass or independent verification of model-written code.

M17's first UI slice reorganizes the existing execution APIs into a conversation workspace,
session tabs, settings and an execution inspector. Drafts and reading positions are presentation
state, not authority: do not cache grants or review confirmations as permission to act. Preserve
project/session/run identity and let a newer user navigation supersede an older awaited response.
Restore the saved SSE cursor even when a cached status is terminal; a status poll may precede
the final event. Closing a tab does not cancel its task, retire an uncertain request or release
execution ownership. Keep workflow attempt identity intact when restoring a cached session.
Do not present artifact viewing as a workspace file API or logs as an interactive PTY terminal.
Attachment, file-tree/diff and terminal features require their own actual service implementation.

## Architecture

- Use Java 21 and the checked-in Maven Wrapper. Keep dependency and plugin versions in the parent POM.
- Domain, runtime SPI, stub and control modules use the JDK only in production. Spring belongs in the server adapter.
- The CLI and server share application services. Keep provider-specific assumptions out of the domain model.
- Advertise only implemented runtime capabilities. An unsupported feature must be explicit.
- Terminal run states are immutable; a retry is a new attempt. Preserve typed event IDs and ordering.
- Commit run state and its events atomically. Publish only committed events; reconnect with durable per-run sequence IDs.
- One process owns a database, and one worker owns a session at a time. External execution also has an exclusive canonical workspace guard. Restart pauses interrupted work and preserves that guard until explicit reconciliation; retries are linked attempts.
- The server binds loopback only. M14 provider credentials are confined to its private encrypted configuration store. Optional execution uses direct process argv, a separately authorized workspace and Codex's verified workspace-write policy. Never turn a timeout, unknown protocol result or unconfirmed cleanup into success.
- A cancellation request is durable before cleanup; the final canceled result requires observed owned processes to have stopped. Unconfirmed cleanup pauses execution and retains the workspace guard.
- Use the shared `ProcessAncestry` identity checks for owned subprocesses. Never discover new descendants from an exited PID or kill a candidate without verified creation time and parent identity. Keep unknown ownership explicit, and distinguish the OS process state from a delayed Java reaper callback.
- Keep provider auth and mandatory local policies intact. Never copy credentials or weaken inherited policies to make acceptance pass.

## Verification and documentation

Run `./mvnw -B -ntp clean verify` (Windows: `mvnw.cmd`) for the Maven acceptance gate, then
`python3 scripts/smoke.py`, `python3 scripts/m1-smoke.py` and `python3 scripts/m2-smoke.py`
against the packaged applications. M3 also has browser, desktop and explicitly opted-in
`scripts/m3-provider-smoke.py` gates; retain the distinction between fixture/CLI handshake and real
model execution. These use temporary databases and ephemeral local ports.
M4 additionally runs `python3 scripts/m4-smoke.py` against a loopback model fixture with real
synthetic file/command operations, plus its browser flow. This is not a real-model acceptance pass.
M5 adds `python3 scripts/m5-smoke.py` for compaction, real checkpoint continuations, request
deduplication, changed-configuration refusal and forced JVM loss during model/command work.
Recovery smoke deliberately terminates and restarts its own child server. M2's protocol fixture
launches a controlled subprocess but makes no model call. The separately opted-in
`scripts/m2-codex-smoke.py` is the real-provider gate. Add tests for concrete lifecycle, integration
or permission risks; avoid repeating checks with no remaining risk to resolve.
M6 adds `python3 scripts/m6-smoke.py` with actual owned stdio processes, pinned instruction/skill
sources, approval denial, catalog mutation, checkpoint continuation and JVM-loss uncertainty.
Its deterministic loopback model does not establish real-provider quality or broad MCP compatibility.

M7 additionally runs `python3 scripts/m7-smoke.py`: actual isolated Git worktrees, concurrent approvals,
dependency gating, durable cancellation/JVM-loss handling, evidence history and native fixture tools.
Its loopback model does not complete any pending real-provider gate.

M8 additionally runs `python3 scripts/m8-smoke.py` against actual separate controller/Worker
processes and a real pinned TLS channel, plus explicit protocol fixtures and a Linux loopback
model with real approved file/command work. Core tests cover authentication, lease/terminal races,
framing and process-crash workspace claims; the browser flow enrolls and executes an actual
Worker. Fixture and same-host transport checks do not establish live-provider quality or WAN
availability. The bundled JDK must include `jdk.httpserver` for the independent listener.

M9 additionally runs `python3 scripts/m9-smoke.py` against real HTTPS and independent device
sessions. Cover local CLI pairing, role/project isolation, approvals/cancellation, artifact/event
access, durable restart, logout/revocation and forbidden administration routes. Browser acceptance
uses separate device contexts and mobile viewport checks. Fixture certificates are trusted only
inside temporary tests; do not weaken operator TLS trust or count same-host testing as WAN proof.

M10 additionally runs `python3 scripts/m10-smoke.py`: actual portable child commands, exact-index
commit and exact-SHA push to a disposable bare remote, single-request HTTP peers, real HTTPS M9
authority refusal, lost responses and forced JVM loss with no replay. Exercise the engineering
browser flow against freshly packaged assets. Live CI/deployment accounts remain separate gates.

M11 additionally runs `python3 scripts/m11-smoke.py`: actual packaged CLI/HTTP metadata, offline
ownership, snapshot/isolated recovery and schema-upgrade checks, plus the three-adapter task
contract evaluator. The evaluator uses real temporary Git edits and an independent verifier;
protocol completion is not task success and fixture tasks are not live-model quality evidence.
Use fresh evidence directories. Native CI also runs the data gate with its bundled Java/CLI,
and the Linux browser gate includes four M11 preference/About/theme cases. Retain explicit
Windows unsupported-adapter cases; do not convert them into successful task executions.

M12 additionally runs `python3 scripts/m12-smoke.py` against actual team governance, M9 HTTPS,
member revocation/SSE, scheduling quotas, a separate TLS Worker and usage/restart persistence.
Native CI runs its bundled-Java/CLI subset; omitted HTTPS/Worker groups remain explicit, not passes.
Verify schema-8 migration snapshots, fixed attribution, duplicate usage rejection, unknown coverage
and common submission paths. Fixtures establish neither real provider bills nor public hosting.

For preview-delivery changes, run `python3 scripts/test_release_candidate.py`,
`python3 scripts/test_fetch_preview_inputs.py` and `python3 scripts/test_publish_preview.py`.
These use local synthetic artifacts and injected API responses; separately record actual selected
CI inputs, assembled package hashes and any observed draft publication. Changes to the application
or packaged guides still require their normal core/native gates. Unbundled acceptance documents
and an explicit draft request alone do not require rebuilding an unchanged application.

Update the English and Chinese READMEs together when user-facing behavior changes. Record
actual commands, outcomes and remaining limitations in the milestone evidence and handoff.
Never put credentials, private project content, build output or execution logs into Git.

For M14, exercise actual packaged settings CRUD, revision conflicts, encrypted credentials,
immutable runtime bindings, explicit follow-up lineage, policy decisions and restart behavior with
`python3 scripts/m14-smoke.py`. Run its bundled-runtime path in native CI, and inspect the new
workbench/chat browser screenshots. Keep fixture and real-provider acceptance separate.

For M15, run `python3 scripts/m15-smoke.py` against freshly packaged applications and its bundled
native path. Exercise project isolation/CAS, exact review, atomic frozen receipts, restart/idempotency,
actual planning/schema correction/file reads and repeated-error/refusal stopping. Inspect actual
new Harness desktop/mobile browser screenshots. Keep platform refusal and real-provider gates explicit.

For M16, run `python3 scripts/m16-smoke.py` against the fresh packaged server/CLI and the bundled
native runtime. Exercise strict plan provenance, admission, atomic receipts, queued reassignment,
failed-node takeover, dependency freeze, historical ownership and restart. Use real temporary Git
repositories for private-index snapshots, clean integration, conflicts, stale-review refusal and
uncertain-apply recovery. Distinguish fixture-authored changes from model-authored work. Inspect
actual Collaboration desktop/mobile browser evidence and preserve all platform limitations.

For M17, run the complete browser suite against freshly packaged Web/server assets, including
`apps/web/tests/workspace.spec.ts`, and record the exact tested revision. Component-only or
fixture-response layout checks do not replace real-backend approval/recovery/navigation tests.
Inspect the whole workspace in four themes and Chinese mobile layout, including keyboard pane
resizing, draft/scroll restoration, tab closure during approval and rapid navigation. Keep actual
Mac Dock rendering and title-bar/window-control interaction separate from source icon checks,
headless lifecycle tests and Linux browser evidence. Native artifacts require their own exact-source
four-target gates. Never relabel earlier M16 results as acceptance of the M17 source.

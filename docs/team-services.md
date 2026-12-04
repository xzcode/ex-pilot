# Teams, Worker resources and usage evaluation

M12 adds a **single-deployment team governance foundation**. The current M17 application version is
`0.17.0-SNAPSHOT`, with Web/native version `0.17.0` and database schema 12. The foundation gives the
local administrator explicit team/project/Worker ownership, scoped members, enforceable policies,
usage reports and an append-only governance audit. It does not offer a paid cloud service, purchase
machines, collect payments or expose the local management listener as a public multi-tenant API.

Existing projects and Workers remain unmanaged until explicitly assigned. There is no global
switch that can disable an already assigned resource's persisted policy. The free local-first
client and the Apache-2.0 source remain available; provider credentials stay with their existing
runtime and host. Observed acceptance belongs in [M12 verification](verification/m12.md).

## Identity and responsibility

| Identity | Authority |
| --- | --- |
| Local administrator | Manage teams, project and Worker assignments, members and policies through local Web/CLI/API |
| Team member | A locally registered name, fixed VIEWER/OPERATOR role and explicit project list; not an externally verified account |
| Paired M9 device | Original device credential, role and project scope, further restricted by the current member/team policy |
| M8 Worker | Independent Worker credential, pinned TLS identity, explicit workspace/runtime binding and existing lease protocol |

The local management listener still trusts local callers. Teams do not separate OS users,
databases or hostile tenants from that administrator. Do not reverse-proxy it onto the Internet.
The M9 human listener continues to allow only scoped supervision; it does not expose team,
membership, usage, Worker or engineering administration. A member cannot start, retry or resume
work, alter workspace grants, reconcile uncertainty, or approve/cancel engineering work through M9.

## Create and configure a team

Open **Teams & resources** in the local console, or use the online CLI with an explicit JSON file:

```json
{
  "name": "Development team",
  "policy": {
    "allowedRuntimeIds": ["stub"],
    "maxActiveRuns": 0,
    "remoteOperatorAllowed": false,
    "maxSessionSeconds": 3600
  }
}
```

```sh
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  teams create --file team.json

java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar teams list
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar teams show TEAM_UUID
```

A team starts `ACTIVE` at revision 1. Policy and ownership changes require the exact current
`expectedRevision`, and successful changes advance it. Member creation/revocation and inherited
worktree ownership also advance the team revision. An HTTP 409 requires reloading the team
and reviewing the latest configuration; clients do not automatically overwrite a competing change.
Team creation and invitation minting are not automatically retried after a lost response. Inspect
the team list, member invitations and audit before submitting another operation.

| Policy | Enforced meaning |
| --- | --- |
| `allowedRuntimeIds` | Explicit nonempty list of built-in IDs (`stub`, `codex`, `claude-code`, `opencode`, `native-api`, `remote`, `engineering`) and/or exact `workbench-...` IDs for saved Agent configurations |
| `maxActiveRuns` | Optional team scheduling limit; `0` adds no team limit. The existing global execution limit still applies. |
| `remoteOperatorAllowed` | Whether a member/device already granted OPERATOR may perform the existing M9 non-engineering actions |
| `maxSessionSeconds` | Maximum new team-device session lifetime, from 60 through 604800 seconds |
| Team `status` | `SUSPENDED` prevents new admissions/claims and revokes existing team invitations and devices |

Adding a runtime to the team allowlist does not enable that runtime or grant a workspace. Its
existing host configuration, availability, approvals and mandatory policies remain required.
A configured Agent requires its exact immutable `workbench-...` runtime identity; allowing only
its base adapter (such as `native-api`) does not admit that configuration. Editing a model or
template creates a new identity that needs explicit allowance when selected for new team work.
`remote` is the controller runtime; a remote binding's actual `stub` or `native-api` runtime must
also be allowed. Team scheduling limits do not set lifetime project, member or task-count quotas.

Policy checks run at common run insertion and again at actual claim, covering normal submissions,
retries, checkpoint continuations, task graphs and dedicated engineering submissions. Managed
worktree children inherit team ownership. Queued selection filters unavailable team capacity
before its page limit so one limited team cannot hide other teams' eligible work.

Queued work remains queued when current policy or capacity prevents dispatch and can be explicitly
canceled. A policy change does not claim that an already executing operation has stopped. Paused
work with retained ownership or an unresolved Worker lease continues to consume team capacity;
normal reconciliation remains necessary. Existing lease heartbeat, evidence and cleanup proof
continue to be processed after a team is suspended. No automatic reassignment or replay is added.

## Assign projects and existing Workers

Registration does not automatically assign a resource to a team. In the team page choose an
existing project or already enrolled Worker. CLI assignment files contain its identifier and the
team's current revision:

```json
{"projectId":"PROJECT_UUID","expectedRevision":1}
```

```sh
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  teams assign-project TEAM_UUID --file assignment.json
```

Worker assignment uses `{"workerId":"WORKER_UUID","expectedRevision":CURRENT_REVISION}` and
`teams assign-worker TEAM_UUID --file worker-assignment.json`. First assignment is permanent in
this version: transfer, removal from governance and reparenting are not implemented. Ownership
cannot be changed around queued/running/paused unresolved work, workspace guards or unsettled
leases. Existing explicit Worker bindings must also be consistent with team ownership.

For an already bound project/Worker pair, assign the idle Worker first, then assign its project
to the same team using the refreshed revision. New execution through that binding is refused
until both assignments agree. One Worker cannot serve governed projects in different teams.

**Assigning a project revokes existing M9 invitations and devices that include that project.**
This includes an older device that also supervised other projects. The operation returns actual
revoked invitation/device counts and records them in the audit. Create a fresh member-scoped
invitation after reviewing the new assignment. Historical runs remain in the database and are
not retrospectively attributed to the team.

Use the existing [Worker enrollment and binding flow](remote-workers.md) to connect a machine
and bind the exact project, Worker, authorized workspace alias and supported runtime. Team
ownership is checked in the original binding and lease-admission transactions, not just in the
new UI. An offered lease is checked again before the Worker claims it; a newly suspended team
cannot start that unclaimed work. An ineligible offer keeps its identity and original expiry so
the existing uncertainty and cleanup protocol can resolve it. A governed project and its Worker
must belong to the same team. A team resource list is
an inventory of real registered Workers, not a cloud provisioning receipt or a promise of OS isolation.

## Members and device pairing

A member is a local administrator's label plus an immutable role and nonempty project list.
Projects must already belong to that team. The member's identity is not an email address, password
account or SSO assertion. Each paired device still authenticates through M9's protected credential.

```json
{
  "expectedRevision": 2,
  "name": "Project reviewer",
  "role": "VIEWER",
  "projectIds": ["PROJECT_UUID"]
}
```

```sh
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  teams member-add TEAM_UUID --file member.json
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  teams members TEAM_UUID
```

Issue a one-use invitation from that member, supplying only a device label and lifetimes:

```json
{"name":"Review phone","ttlSeconds":600,"sessionSeconds":3600}
```

```sh
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  teams invite TEAM_UUID MEMBER_UUID --file invitation.json
```

The plaintext token is returned once and is never saved in shared browser storage. Pair it using
the existing [human HTTPS console](remote-access.md). The member supplies the invitation's role
and project scope; request bodies cannot override them. Legacy M9 invitations not associated
with a team member cannot be created for governed projects.

Authentication, reads, actions and each event-stream page recheck the team/member restriction.
The device's original projects and role remain an upper bound: adding another team project does
not expand old device access, and enabling OPERATOR policy does not upgrade a VIEWER.

Member revocation permanently revokes that member's existing invitations and devices. Suspension
and restrictive policy updates, including a tighter concurrency limit, permanently revoke all
existing member invitations and devices in the team. Re-enabling the team or loosening the policy does not resurrect old
credentials. A revoked member must be replaced with a new member identity and newly reviewed
pairing. Local controls and Worker cleanup/reconciliation remain available under their existing
authority; losing remote access does not mean an external process has stopped.

## Usage reports and exports

Reports use **run creation time** to choose the interval `[from, to)`. They show the selected runs'
persisted evidence as of `asOf`; they are not provider invoices or cloud-runtime billing periods.
Team/project/runtime ownership and the admission policy revision are frozen when each new run is
created. Pre-assignment history is not backfilled into a team, and repeated idempotent run requests
do not create additional usage records. A retry/continuation is its own attempt and keeps that identity.

```sh
java -jar execvori-cli/target/execvori-cli-0.17.0-SNAPSHOT.jar \
  teams usage TEAM_UUID --from 2026-12-01T00:00:00Z --to 2027-01-01T00:00:00Z \
  --limit 100 --offset 0
```

The JSON response includes the interval, collection time, full selected-run count, reported and
unreported run counts, token coverage, observed token sums and a page of rows. Each row identifies
the run/project/runtime, admission policy revision, current state, timestamps and usage-event count.
It contains no prompt, filesystem path, artifact content, credential or provider account data.
Use CLI output redirection to export the JSON; apply normal private-file handling to identifiers.

Token totals sum individual committed `MODEL_USAGE` event increments. They do not sum
`cumulativeTokens`, which can span a continuation chain. No usage event means `NOT_REPORTED`
and null token totals, rather than invented zero consumption. A mixed report uses `PARTIAL` and
counts both covered and uncovered runs. A reported zero is distinguishable from missing evidence.
Known token evidence is not proof that an unconfirmed provider operation has stopped consuming.

No monetary price, payment method, charge, invoice or `PAID` state is generated. Cancellation and
controller timing do not prove provider-side billing termination. The report is a verifiable
input for later commercial evaluation, with real payment/settlement integration still separate.

## Audit, upgrades and the remaining service evaluation

`teams audit TEAM_UUID` returns fixed governance actions, resource identities, accepted revisions,
revocation counts and timestamps. It does not record invitation secrets. Existing M9 requested
and observed action audits remain independent of these local configuration changes.

M12 adds schema 9. An existing schema-8 M11 database follows the established read-only preflight,
private verified pre-migration snapshot and transactional upgrade. Existing task evidence,
revocations, unknown-operation intents and ownership guards must remain intact. The M11 offline
tools continue to create non-executable backups and isolated recovery copies; no team feature
activates a snapshot or repairs external effects automatically.

The commercial evaluation resolves these next-step boundaries:

| Area | M12 implementation/evaluation result | Remaining integration |
| --- | --- | --- |
| Team access | Explicit governed resources, scoped pairing and persisted policy enforcement | External user identity, SSO and hostile-tenant isolation |
| Hosted Workers | Existing Worker ownership, exact binding and lifecycle-preserving admission | Cloud provider provisioning, machine isolation, capacity operations and WAN acceptance |
| Billing | Frozen run attribution, observed usage/coverage and JSON export | Pricing, provider reconciliation, payment, invoicing and settlement |
| Enterprise policy | Runtime admission, scheduling quota and remote role/session restrictions | Organization identity, external policy administration and audited deployment operations |

There is no implied public hosting, account subscription, paid service activation, signed release
or deployment. See [ADR 0011](adr/0011-team-governance-and-usage.md) for the design and
[M12 verification](verification/m12.md) for actual gates and their limits.

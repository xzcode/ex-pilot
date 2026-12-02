# ADR 0011: Single-deployment team governance and observed usage

Status: Accepted for M12 implementation.

## Context

The M12 roadmap asks to evaluate hosted Workers, teams, billing and enterprise policies after
the local product milestone. M8 already has independent authenticated Worker leases; M9 has
project-scoped human devices; M10 retains local engineering authority; M11 protects package/data
identity. None of these establishes public multi-tenant hosting or a paid service. The user has
authorized M12 development while existing account-dependent acceptance remains deferred.

## Decision

Add local team governance to the existing JDK-only control layer and single-owner SQLite adapter.
Unmanaged projects/Workers retain current behavior until explicit assignment; no global disable
flag can remove persisted governance. Team ownership is permanent in this first version. Reject
adoption of resources with unresolved work and revoke earlier access that would bypass governance.

Freeze team/project/runtime/admission-policy attribution in the same transaction that creates
each run. Enforce policy in common insertion and actual claim, including retry, continuation,
workflow and engineering paths. Managed worktree children inherit ownership. Filter team capacity
before queue pagination and recheck atomically at claim. Unknown guarded work continues to consume
capacity. Quota changes never clear guards, replay work or promise already running effects stopped.

Keep M9 as the only remote human identity. A locally named member has a fixed original role and
explicit project list. A team invitation uses those fields and the existing one-use token/hash
protocol. Each request and SSE page applies the current team/member restriction in addition to
the original device ceiling. Governance changes use the existing access gate before entering the
store; never invert the access/dispatch/store lock order. Suspension, member revocation and policy
tightening permanently revoke affected credentials so future relaxation cannot resurrect them.

Require matching team ownership at the original M8 binding and lease-admission transactions.
Recheck current team status and runtime policy before an offered lease becomes active; retain
an ineligible offer's identity and expiry for the existing uncertainty protocol. Retain exact
explicit Worker/workspace/runtime selection. Existing heartbeat, evidence and cleanup
remain accepted during suspension; team status does not release leases or reassign unknown work.

Report persisted run cohorts and `MODEL_USAGE` increments with stable event identity. Never sum
continuation cumulative values. Preserve missing reports as unknown and partial coverage explicitly.
The output is non-monetary usage evidence, not a supplier invoice, payment receipt or billing-stop
acknowledgment. No new provider, payment or cloud account is selected or contacted.

## Consequences

- The same local Web/CLI/API can manage concrete teams and real existing resources without a new
  remote management surface or distributed identity system.
- Local administrator trust remains explicit. This is not a tenant, process, filesystem or OS sandbox.
- Schema 9 is an additive migration through M11's verified pre-upgrade snapshot path; earlier
  migrations, historical task state and credential revocations remain unchanged.
- Resource transfer, external identity, hosted machine provisioning, paid settlement and public
  deployment require their own designs and observed acceptance. No finished fixture implies them.
- Existing provider/account gates, M7 integration acceptance and M8/M9/M10 authority remain independent.

Operating details: [team services](../team-services.md). Observed gates: [M12 verification](../verification/m12.md).

# M10 engineering automation

M10 adds a local, operator-configured engineering catalog. A pipeline runs fixed **BUILD → TEST → REVIEW** commands in one authorized Git checkout. Git commit, Git push, CI dispatch and deployment dispatch are separate executions that consume an explicitly accepted pipeline result. Each command or external request needs its own local approval.

The persisted execution identifies its profile, configuration digest, canonical checkout, exact source commit, index and source fingerprint, dedicated session and run. A successful process or HTTP response is retained as evidence. It does not accept a milestone, merge work, or establish remote CI/deployment success.

## Run an engineering pipeline

1. Configure the host catalog and enable `execvori.engineering.enabled`. Profiles cannot be created or edited through a run, repository instruction, model response, remote device or HTTP submission.
2. Register the local Git checkout and authorize its canonical workspace through the existing project controls.
3. Select a pipeline in **Engineering** in the local console, or submit the profile ID through the local API/CLI. Execution creation requires an `Idempotency-Key`; preserve that key and the original request if the response is lost.
4. Inspect each approval's command, executable digest, source identity, workspace, environment names and time/output limits. Approving BUILD does not approve TEST or REVIEW.
5. After all three commands succeed, inspect the retained evidence and record an `ACCEPTED` or `REJECTED` review. Automatic success leaves the execution at `REVIEW_REQUIRED`.
6. Explicitly accept a milestone against the exact successful execution and review. Acceptance history retains the evidence digest and decision that were used at that time. A newer review of the pipeline makes the milestone `REVIEW_REQUIRED`; accepting the newer result is another explicit revision-checked action.
7. Submit any Git, CI or deployment action separately, referring to the accepted pipeline execution. The action has its own run, operation identity and approval. Its recorded source must still match.

An engineering execution cannot use generic run start, retry, checkpoint resume or M7 DAG submission. A new execution means a new immutable plan and fresh approvals. A repeated submission with the original key retrieves the existing execution; it does not replay its operations.

## Host configuration

Engineering automation is disabled by default. The following is an illustrative host configuration; use the actual absolute executable paths and targets installed on the operator's computer. On Windows, use an absolute executable such as `C:/tools/build.exe`; shell scripts and shell expansion are not synthesized by the controller.

```yaml
execvori:
  engineering:
    enabled: true
    profiles:
      checks:
        name: Project checks
        kind: PIPELINE
        steps:
          - stage: BUILD
            argv: [/usr/bin/make, build]
            environment: [HOME]
            timeout-seconds: 300
            max-output-bytes: 65536
          - stage: TEST
            argv: [/usr/bin/make, test]
            environment: [HOME]
            timeout-seconds: 300
            max-output-bytes: 65536
          - stage: REVIEW
            argv: [/usr/bin/make, review]
            environment: [HOME]
            timeout-seconds: 120
            max-output-bytes: 65536
      commit-reviewed-index:
        name: Commit reviewed index
        kind: GIT_COMMIT
        git:
          executable: /usr/bin/git
          message: Apply the reviewed change
          timeout-seconds: 120
          max-output-bytes: 65536
      push-reviewed-head:
        name: Push reviewed commit
        kind: GIT_PUSH
        git:
          executable: /usr/bin/git
          remote: https://git.example.invalid/team/project.git
          target-ref: refs/heads/reviewed
          timeout-seconds: 120
          max-output-bytes: 65536
      dispatch-ci:
        name: Request source-bound CI
        kind: CI
        http:
          endpoint: https://ci.example.invalid/api/dispatch
          body: '{"commit":"${sourceCommit}","evidence":"${evidenceSha256}","workflow":"verify"}'
          token-environment: EX_CI_DISPATCH_TOKEN
          timeout-seconds: 30
          max-response-bytes: 65536
      dispatch-deployment:
        name: Request reviewed staging deployment
        kind: DEPLOY
        http:
          endpoint: https://deploy.example.invalid/api/requests
          body: '{"commit":"${sourceCommit}","evidence":"${evidenceSha256}","environment":"staging","artifact":"sha256:REPLACE_WITH_EXACT_ARTIFACT_DIGEST"}'
          token-environment: EX_DEPLOY_DISPATCH_TOKEN
          timeout-seconds: 30
          max-response-bytes: 65536
```

CI and deployment profiles are fixed POST adapters for an operator-controlled endpoint. They are not automatic discovery of a GitHub account, workflow or cloud environment. The host sets the endpoint and full request template; the only substitutions are the validated hexadecimal `${sourceCommit}` and `${evidenceSha256}` values. An artifact target, workflow identifier or environment belongs in the fixed template. Configure a new reviewed profile when the target changes.

The dedicated bearer token is read from the named host environment variable only when needed. It is excluded from the immutable plan and approval. Response bodies and headers are not retained as text, so a target that echoes a token cannot insert it into receipt evidence. Evidence records the HTTP status and bounded response length/digest. HTTPS uses platform certificate validation and hostname verification. There is one connection/send path, with no redirects or automatic application-level request retry. Numeric-loopback plain HTTP and local bare Git remotes require the explicitly named test options; they are fixture gates, not production transport defaults.

The catalog has bounded profile, argv, environment, request, output and execution-time limits. Commands use fixed direct argv and a named environment allowlist plus essential platform variables. A fixed build executable can itself execute build scripts, spawn tools or access resources with the host user's permissions. Workspace ownership and approval govern execution; they do not provide an operating-system sandbox. Environment names are visible in approval; put credentials in dedicated integration profiles rather than command arguments or build output.

## Source identity and Git behavior

Engineering source observations include the Git checkout identity, exact HEAD, attached branch, index and tracked/nonignored untracked content. Ignored generated outputs are excluded from the source fingerprint so ordinary build artifacts can be produced. Such outputs are not automatically verified deployment artifacts. If a deployment requires a specific artifact, independently establish its digest and pin it in the host profile.

The executable and source are rechecked after approval and between steps. A changed source, executable or profile invalidates the pending plan. A source observation is historical evidence; it is not a filesystem transaction against unrelated programs modifying the checkout. Run the controller in a checkout whose other writers the operator controls.

`GIT_COMMIT` commits the exact approved index with the configured message. The working tree must match that index and contain no nonignored untracked files, so the checked source is the source being committed. It does not stage files, amend a commit, merge branches or resolve conflicts. The observed result must have the approved parent and tree. A commit changes HEAD, so a later push/CI/deployment requires a pipeline and review for that new source identity.

Git push, CI and deployment require a clean tracked/index/nonignored-untracked source. They refuse an accepted pipeline for uncommitted changes: sending its old HEAD would identify different code from the code actually checked. Ignored generated outputs may remain but are outside this source identity.

`GIT_PUSH` sends the exact approved source SHA to one configured branch ref using a normal non-force push. It does not delete refs, mirror the repository, push unrelated branches or automatically follow tags. Git credential/trust configuration remains the operator's configuration. Active hooks, signing requirements and unsupported destination rewrites are refused where their effects cannot be bounded by this adapter; they are not disabled to make automation pass. Use the operator's normal Git client for those policies.

## Interruption, cancellation and reconciliation

Before an effect begins, the existing durable operation journal commits `STARTED`. A known outcome is committed with the next evidence checkpoint only after the operation and owned local cleanup are observed. Refused approval, nonzero exit, bounded-output failure, timeout or cancellation prevents successor steps from running.

A transport loss, process outcome that cannot be confirmed, database acknowledgement failure or controller crash can leave an operation pending. The execution is `PAUSED`, and its canonical workspace guard remains held. Local process cleanup does not prove that a remote push, CI request or deployment was undone. A 2xx receipt establishes only request acceptance; external job/deployment completion is outside M10's receipt contract.

Inspect the owned processes, current checkout and configured target. The engineering reconciliation endpoint requires both `confirmedStopped` and `confirmedTargetReviewed`, with a retained note explaining the observations. It can release the matching guard after local activity has stopped. Reconciliation preserves the original paused run and `STARTED` operation; it does not mark that operation completed or replay it. Explicitly cancel the reconciled paused attempt before submitting new work. That retirement records `CANCELED` for the attempt while retaining the unresolved operation and its original uncertainty. Generic workspace reconciliation is refused for an engineering-owned run.

## Local API and CLI

The namespace is `/api/v1/engineering`. GET collections accept bounded `limit` and `offset` parameters. Project collections require `projectId`. Mutating browser requests use the existing local origin/capability protections.

| Operation | Local endpoint |
| --- | --- |
| Catalog | `GET /profiles` |
| Submit / list | `POST /executions`, `GET /executions?projectId=…` |
| Execution and evidence | `GET /executions/{id}`, `GET /executions/{id}/evidence` |
| Cancel | `POST /executions/{id}/cancel` |
| Append review / history | `POST /executions/{id}/review`, `GET /executions/{id}/reviews` |
| Record reconciliation / history | `POST /executions/{id}/reconcile`, `GET /executions/{id}/reconciliations` |
| Create / list milestones | `POST /milestones`, `GET /milestones?projectId=…` |
| Milestone details / history | `GET /milestones/{id}`, `GET /milestones/{id}/history` |
| Accept an exact result | `POST /milestones/{id}/accept` |

Execution and milestone creation require `Idempotency-Key`. Reviews and milestone acceptance use `expectedRevision` to reject concurrent or repeated decisions. Existing local run events, approvals, operation status and artifacts remain available using the execution's `runId`.

For example, save an execution request as UTF-8 JSON:

```json
{"projectId":"PROJECT_UUID","profileId":"checks","name":"Release checks"}
```

Then use the packaged CLI:

```text
engineering profiles
engineering submit --file request.json --idempotency-key release-checks-01
engineering show EXECUTION_UUID
approvals list --run RUN_UUID
approvals approve APPROVAL_UUID
engineering evidence EXECUTION_UUID
engineering review EXECUTION_UUID --file review.json
engineering milestone-create --file milestone.json --idempotency-key release-milestone-01
engineering milestone-accept MILESTONE_UUID --file acceptance.json
engineering reconcile EXECUTION_UUID --confirm-stopped --confirm-target-reviewed --notes "Observed processes and target result"
```

Review JSON includes `decision`, `expectedRevision`, `evidenceSha256` and `notes`. Milestone acceptance includes `executionId`, `expectedRevision` and `notes`. An action submission adds `sourceExecutionId` and chooses its separate configured profile. The CLI routes these requests to the loopback control service and never opens SQLite directly.

## Remote authority and verification

M8 Worker execution and M9 human supervision retain their existing authority. Engineering runs cannot be assigned to a Worker or submitted as M7 nodes. M9 project-scoped readers can inspect permitted run evidence, but neither VIEWER nor OPERATOR can approve or cancel engineering effects through the older remote endpoints. Engineering review, milestone acceptance, profile configuration and reconciliation are local operations.

[`verification/m10.md`](verification/m10.md) records the source and actual verification results. `scripts/m10-smoke.py` exercises packaged JARs with real child processes, real Git repositories and a controlled HTTP peer, including lost response and forced JVM loss. The browser gate exercises the real local console. Live provider/account CI and deployment remain separate gates; local fixtures do not establish them.

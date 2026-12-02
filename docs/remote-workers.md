# Secure remote Workers (M8)

A Worker is a separate Java process that connects outbound to an explicitly enabled Worker
listener. It executes tasks in directories and runtime profiles configured by the Worker host
operator. The existing controller keeps the durable Run, approvals, event history and local
workspace ownership; the Worker keeps its own durable execution database and delivery journal.

This guide describes the implemented protocol and operating procedure. It does not establish
live-model acceptance or a security certification. Real-provider gates remain separately tracked.

## Deployment and authority

| Component | Address / authority |
| --- | --- |
| Controller Web/CLI/desktop management | Existing loopback HTTP listener, normally `127.0.0.1:7820`. Browser same-origin controls remain in effect. |
| Worker gateway | Separate listener, disabled by default. Normally HTTPS on an operator-selected numeric bind address and port `7830`. Only Worker protocol routes exist here. |
| Worker process | Outbound client; no HTTP, browser or administration listener. One active lease at a time. |
| Controller project directory | Existing, explicitly authorized local scope anchor for Run/session/guard ownership. |
| Worker workspace | Existing canonical directory selected by an opaque alias in the Worker configuration. This is where the selected runtime executes. |

The Worker credential cannot call management APIs or decide approvals. Enabling the Worker
listener does not expose the local management API. Remote browser/mobile supervision is M9;
continue to use the controller's local console or CLI to manage M8 work.

There is **no automatic source synchronization**. A local scope anchor need not contain the
same files as the remote workspace, and registering or binding one does not copy a repository.
Prepare and review the remote checkout separately. The existing M7 local DAG and Git-evidence
profile rejects `remote` nodes because its local worktree checks do not verify a remote checkout.

## 1. Configure the controller's TLS listener

Use Java 21 and the built server/CLI JARs. Examples use the development filenames
`execvori-server-0.11.0-SNAPSHOT.jar` and `execvori-cli-0.11.0-SNAPSHOT.jar`; adjust the paths to your
actual build. Replace example addresses, paths and identifiers before running commands.

The gateway requires a PKCS12 key store containing exactly one private-key certificate identity,
and a separate UTF-8 file containing its password. A trailing newline in the password file is
accepted. The certificate must be valid and its subject alternative names must cover the hostname
or IP used by Workers. The Worker pins the complete leaf certificate's SHA-256 digest and also
uses HTTPS endpoint identification; this is not an SPKI/public-key pin.

Keep both TLS files outside executable workspaces, in an operator-owned private directory.
On POSIX systems the files must have no group/other permissions, for example:

```bash
chmod 700 /srv/execvori-controller/private
chmod 600 /srv/execvori-controller/private/worker-gateway.p12
chmod 600 /srv/execvori-controller/private/tls-password.txt
```

A reviewed self-signed certificate can be used with the explicit certificate pin. For example,
after creating the private password file, Java's `keytool` can create one identity without
putting the password value in command-line arguments:

```bash
umask 077
keytool -genkeypair \
  -alias worker-gateway \
  -keyalg RSA -keysize 3072 -validity 365 \
  -dname 'CN=controller.example.internal' \
  -ext 'SAN=dns:controller.example.internal' \
  -storetype PKCS12 \
  -keystore /srv/execvori-controller/private/worker-gateway.p12 \
  -storepass:file /srv/execvori-controller/private/tls-password.txt
```

The example DNS name must resolve to your controller and match the certificate. Use an IP SAN
instead when Workers connect by IP. On Windows, TLS/password/token files need a verifiable
owner-only ACL: disable broad inherited permissions and allow the owning account access. The
application rejects unsupported permission models and grants to other principals that allow
reading, writing or taking ownership of these secret files. It does not silently relax them.

Start the controller with the separate listener enabled. `192.0.2.10` below is a documentation
address; use the actual numeric IP of the controller interface that Workers should reach.

```bash
java -jar execvori-server/target/execvori-server-0.11.0-SNAPSHOT.jar \
  --execvori.database.path=/srv/execvori-controller/controller.db \
  --execvori.remote.enabled=true \
  --execvori.remote.address=192.0.2.10 \
  --execvori.remote.port=7830 \
  --execvori.remote.key-store=/srv/execvori-controller/private/worker-gateway.p12 \
  --execvori.remote.key-store-password-file=/srv/execvori-controller/private/tls-password.txt \
  --execvori.remote.lease-seconds=30
```

The management listener still uses its default loopback bind. Allow the chosen Worker port
through the host/network firewall for the intended Workers; do not publish or proxy the
unauthenticated management port. The gateway accepts TLS 1.2/1.3, Worker bearer credentials
and a narrow JSON protocol. It does not expose CORS, cookies, UI content or management routes.

Read the effective listener status and its certificate digest **locally on the controller**:

```bash
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar workers gateway
```

The JSON includes `enabled`, `listening`, `address`, `port`, `tls`, `certificateSha256` and
`leaseSeconds`. Copy the exact 64-character `certificateSha256` to the Worker configuration
through a channel you trust. Do not learn the trusted pin from an unauthenticated remote page.
Certificate expiry, a different certificate or a hostname mismatch stops the Worker connection.

For isolated test fixtures only, `execvori.remote.allow-loopback-http=true` permits HTTP when
the gateway binds a **numeric loopback address** and no TLS key-store options are configured.
The Worker must independently opt in using `allowLoopbackHttp: true` and a numeric-loopback
HTTP origin. This cannot enable plaintext transport to another host.

## 2. Create a short-lived enrollment

On the controller, use the Workers page or the local CLI:

```bash
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar \
  workers enroll --name 'build-linux-01' --ttl-seconds 600
```

This returns `{id, token, expiresAt}`. The default CLI/UI lifetime is 600 seconds; the supported
range is 30–3600 seconds. The token authorizes one Worker enrollment. The controller stores only
its digest and does not provide a later token-display endpoint.

Transfer only the token value through your existing authenticated file-transfer mechanism and
save it on the Worker host, for example `/srv/execvori-worker/private/enrollment.token`. Keep
it outside all Worker workspaces. On POSIX systems use a private parent directory and mode `600`
for the file. On Windows use an owner-only ACL. Do not put it in a prompt, repository, command
argument or shared log. CLI enrollment output itself is sensitive; redirect it to a private file
if the terminal's output is retained by other users.

Before making its first enrollment request, the Worker creates and durably saves its own random
32-byte credential. It then sends that credential with the token over the pinned TLS connection;
the controller stores only the credential digest. If the response is lost, repeating the same
token and the same credential returns the same Worker identity. Another credential cannot reuse
a consumed token. This recovery does not authorize a second Worker or revive a revoked one.

## 3. Prepare the Worker configuration

Create canonical, non-root directories on local disk. The Worker state directory must be
separate from, and must not contain or be contained by, any executable workspace. Workspace
aliases must not overlap each other. The configuration file and enrollment token must also be
outside every workspace, including after resolving aliases through parent directories.

For a first transport check, configure only `stub`:

```json
{
  "controller": "https://controller.example.internal:7830",
  "serverCertificateSha256": "REPLACE_WITH_THE_64_CHARACTER_CERTIFICATE_SHA256",
  "stateDirectory": "/srv/execvori-worker/state",
  "enrollmentTokenFile": "/srv/execvori-worker/private/enrollment.token",
  "workspaces": {
    "demo": {
      "path": "/srv/worker-checkouts/demo",
      "runtimes": ["stub"]
    }
  }
}
```

Save it at an absolute path such as `/srv/execvori-worker/private/worker.json`. The pin placeholder
is deliberately invalid until replaced. Make the configuration operator-owned; mode `600` is
appropriate on POSIX systems. Windows uses absolute Windows paths with JSON-escaped backslashes.
Workspace paths must already exist, be canonical without symbolic-link aliases and expose stable
filesystem identities for profiles that can execute file tools. The Worker rechecks the configured
directory before accepting work.

Java 21's Windows implementation returns no public `fileKey`
([fixed OpenJDK 21.0.13 source](https://github.com/openjdk/jdk21u/blob/jdk-21.0.13%2B8/src/java.base/windows/classes/sun/nio/fs/WindowsFileAttributes.java)).
When that key is missing, only a workspace whose runtime list is exactly `["stub"]` may use the
limited portable fallback. Its private manifest keeps the canonical path and an identity marked
`stub-only:` followed by the directory creation time; verification requires those values to remain
unchanged. A real file key is marked separately with `file-key:`. The fallback detects some
directory changes but does not provide the stable underlying file identity required for file-tool
execution. Canonical-path, link, overlap, private-state and persistent host-claim checks still apply.
A `native-api` workspace or mixed `["stub", "native-api"]` workspace continues to require a real
file key and the existing supported POSIX/secure-directory capability; the fallback grants no
native file or command authority.

The `stub` profile validates scheduling, authenticated delivery and durable results. It makes no
model calls and performs no coding task. To execute the native harness, configure a separate
reviewed Worker profile on a host that supports the native secure-file capability:

```json
{
  "controller": "https://controller.example.internal:7830",
  "serverCertificateSha256": "REPLACE_WITH_THE_64_CHARACTER_CERTIFICATE_SHA256",
  "stateDirectory": "/srv/execvori-native-worker/state",
  "enrollmentTokenFile": "/srv/execvori-native-worker/private/enrollment.token",
  "workspaces": {
    "coding": {
      "path": "/srv/worker-checkouts/coding",
      "runtimes": ["native-api"]
    }
  },
  "nativeApi": {
    "enabled": true,
    "endpoint": "https://model.example.invalid/v1/chat/completions",
    "model": "YOUR_SUPPORTED_MODEL",
    "apiKeyEnvironment": "EX_NATIVE_API_KEY",
    "requestTimeoutSeconds": 30,
    "runTimeoutSeconds": 300,
    "commands": {}
  }
}
```

The model URL and model name are placeholders for an operator-selected endpoint implementing
the exact streaming profile in [Native harness](native-harness.md). Supply the model key through
the named environment variable **on the Worker host**, using your existing credential mechanism.
The key is not part of enrollment, a binding, a Run request or the controller's database.
Do not change provider credentials or inherited policies to bypass a rejected integration.

The existing native file profile requires the supported POSIX/secure-directory implementation;
the project's Java 21 Windows/macOS native refusal remains explicit. A supported `stub` Worker
on those platforms does not establish native file-tool support. Runtime availability is checked
before the Worker starts its normal connection loop. Offline inspection/reconciliation remains
available when the model key or native runtime is temporarily unavailable.

Only `stub` and `native-api` are accepted Worker runtime aliases. This Worker configuration does
not expose Codex/Claude/OpenCode processes, remote MCP/Skills configuration or checkpoint resume.
Optional named native commands use fixed operator-configured argv and their existing per-operation
approval. For example, a `commands.verify` array can name a canonical trusted executable and fixed
arguments; see the native guide for executable/hash checks and the host-permission boundary.

Start the Worker with the **same server JAR**, using its separate Worker entry point:

```bash
java -jar execvori-server/target/execvori-server-0.11.0-SNAPSHOT.jar \
  worker run --config /srv/execvori-worker/private/worker.json
```

`worker --config ...` is also accepted and defaults to `run`. This process starts no management
listener. Its private state includes `identity.json`, `workspaces.json`, `execution.db` and
per-lease journals under `leases/`. Keep the state directory on local disk and retain its SQLite
sidecars. Files are plaintext and protected by host permissions; there is no application-level
encryption or OS keychain integration.

After successful enrollment, the stored identity is used for later connections. The token file
is no longer required to authenticate that identity, but the existing controller origin, certificate
pin and workspace manifest stay fixed for this state directory.

## 4. Bind a local project and start a remote Run

On the controller, create an existing local directory to act as the explicit scope anchor, then
register and authorize it. These commands use the controller's loopback API:

```bash
mkdir -p /srv/controller-scopes/demo

java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar \
  projects create --name 'Remote demo' --workspace /srv/controller-scopes/demo

java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar \
  projects authorize PROJECT_ID --workspace /srv/controller-scopes/demo

java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar workers list

java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar \
  workers bind --project PROJECT_ID --worker WORKER_ID --workspace demo --runtime stub

java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar \
  sessions create --project PROJECT_ID --runtime remote

java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar \
  runs start --session SESSION_ID --prompt 'Check this remote connection.' \
  --idempotency-key remote-demo-001
```

Replace `PROJECT_ID`, `WORKER_ID` and `SESSION_ID` with the IDs returned by the preceding operations.
For a native coding Worker, bind its declared alias and `--runtime native-api` instead. The
controller session still uses `--runtime remote`. Only the `normal` scenario is supported for
remote Runs; local fixture scenario flags are not remote execution modes.

The `--workspace` value passed to `workers bind` is the Worker-declared alias, such as `demo` or
`coding`. It is not a path and cannot select an arbitrary directory or executable on that host.
The controller retains a reviewed workspace/profile identity with the binding. A changed
catalogue requires explicit review and rebinding. Binding does not automatically authorize the
local anchor, synchronize files or grant a second project access to the same Worker workspace.

A Worker has one active execution slot. Another independent Run may wait while it is owned;
per-controller concurrency and local session/guard checks still apply. Failed communication does
not make the slot available for a replacement attempt. Active or unresolved work prevents
rebinding, and one Worker/workspace pair cannot be bound to multiple projects.

The Web console's Workers page exposes enrollment, gateway status, Worker identity/heartbeat,
revocation and lease history. A selected project's remote section exposes binding and matching
lease controls. The UI derives connection freshness from `lastSeenAt`; enrollment alone is not
proof that a Worker is currently connected. Idle polling refreshes this timestamp.

## Observe approvals, output and completion

Remote output uses the existing durable Run views and CLI commands:

```bash
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar runs watch RUN_ID
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar approvals list --run RUN_ID
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar approvals approve APPROVAL_ID
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar runs artifacts RUN_ID
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar workers leases --worker WORKER_ID
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar workers lease LEASE_ID
```

Use `approvals deny APPROVAL_ID` to refuse an operation. Native file writes and named commands
retain their existing full-description, single-use approval boundary. A Worker can request a
decision for its current lease and retained request; it cannot manufacture a controller approval
or use another lease's decision. Heartbeats continue while an approval is pending.

Text, tool state, actual exit/output information, artifacts and model usage are forwarded as
explicit typed events. The controller assigns its own durable Run event sequence and keeps the
Worker frame sequence separately. Artifacts retain their source; a Worker-reported success or
command result does not establish independent testing of the resulting repository. Remote process
IDs are never interpreted as controller-local process identities.

| Lease state | Meaning |
| --- | --- |
| `OFFERED` | Durable lease exists; the Worker has not claimed it through polling. |
| `ACTIVE` | The matching Worker process owns the lease and may execute within its remaining budget. |
| `CANCELING` | Cancellation is durable; wait for the Worker to stop its runtime and tools. |
| `FINISHED` | The Worker reported a terminal outcome with confirmed cleanup. The slot remains owned until the corresponding local Run terminal event is committed. |
| `UNCERTAIN` | Execution, delivery or cleanup cannot be confirmed. The lease is not reassigned; inspect and reconcile. |
| `RECONCILED` | An operator confirmed the stopped execution. This records review, not task success or rollback. |

The local terminal Run commit rechecks lease identity, Worker revocation/boot, ordered publication
and cancellation in the same SQLite transaction. If cancellation was already requested, a late
successful Worker result cannot become local success. A completed and fully published lease stays
historical; a later Worker revocation or boot change does not turn that history back into active work.

## Cancellation, disconnection and recovery

Request cancellation through the local Run API or CLI:

```bash
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar runs cancel RUN_ID
```

The controller records cancellation before sending it to the Worker. A response can still show
an executing Run while cleanup proceeds. Final cancellation requires confirmed cleanup. The
cancellation deadline is bounded from the first cancellation request, so repeated heartbeats cannot
extend a canceling task indefinitely.

Worker leases default to 30 seconds. The client measures the budget with a monotonic clock from
the start of the poll/heartbeat request, and a separate watchdog requests local cancellation when
the budget ends. A blocked network exchange does not suspend that watchdog. The Worker stops
accepting further authority after an expired/revoked/uncertain lease. This does not prove that a
remote model provider stopped generation or billing, nor does it supervise malicious detached
host processes.

A lost response retries only the same durably recorded pending frame. The same sequence and
canonical payload can receive the same acknowledgement after the server has committed it;
conflicting content or sequence gaps freeze the lease. Losing a terminal ACK does not start the
task again: the Worker retains its exact completion frame and asks for that existing ACK.

Controller restart freezes previously owned leases. Worker restart uses a new boot identity,
pauses prior started local execution and cancels earlier queued local attempts before starting its
scheduler. Already accepted journals do not authorize execution on restart. If Run creation
committed before its journal pointer was saved, inspection finds the original Run through the
fixed session and idempotency identity; it never calls `startRun` to recover it.

### Recovery procedure: Worker first, then controller

1. Stop the original Worker process if it is still running. Inspect its host, runtime and child
   tools, and review the workspace changes and possible external effects. An unreachable host or
   elapsed lease is not evidence that all processes stopped.
2. On that same Worker host, retain the original configuration and state and inspect its journals:

   ```bash
   java -jar execvori-server/target/execvori-server-0.11.0-SNAPSHOT.jar \
     worker inspect --config /srv/execvori-worker/private/worker.json
   ```

   This reports the controller lease/Run IDs, local Run/state, completion flag and acknowledged
   cursor without displaying credentials or task content. Inspection owns the state database
   while it runs; a concurrently running Worker must be stopped first.
3. After actually confirming that the prior runtime and its tools have stopped, reconcile the
   specific lease locally:

   ```bash
   java -jar execvori-server/target/execvori-server-0.11.0-SNAPSHOT.jar \
     worker reconcile --config /srv/execvori-worker/private/worker.json \
     --lease LEASE_ID --confirm-stopped
   ```

   This reconciles the retained local execution guard, cancels a still-paused local attempt and
   clears that lease's retained host workspace claim. It preserves the journal as history.
4. On the controller, reconcile the **same lease** after reviewing the remote workspace:

   ```bash
   java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar \
     workers reconcile LEASE_ID --confirm-stopped
   ```

   The controller requires the matching inactive paused Run and resolves both the remote lease
   and its local scope-anchor guard. A repeated successful reconciliation is idempotent and does
   not clear a later attempt's guard. This management operation remains available when new remote
   execution is disabled.
5. Restart the Worker with its original configuration. Submit an explicit new task, or an explicit
   linked retry if appropriate. A retry may repeat earlier effects; there is no transparent remote
   continuation, rollback or automatic reassignment of the uncertain attempt.

Do not delete a journal, database or host claim to force dispatch. In addition to per-state process
locks, the Worker records overlapping workspace ownership under
`${user.home}/.execvori/worker-ownership`. An `activeLeaseId` survives process death, so starting a
second Worker with another state directory cannot silently take over an uncertain workspace.
The original state can be opened for inspection/reconciliation; its normal run mode refuses to
reconnect while that retained claim remains unresolved. These checks cover participating Workers
running under the same host account, not arbitrary unrelated applications or other OS users.

### Revocation and connection-identity changes

Revoke a Worker from the local Workers page or with:

```bash
java -jar execvori-cli/target/execvori-cli-0.11.0-SNAPSHOT.jar workers revoke WORKER_ID
```

Revocation is durable before further authorization. It prevents new delivery, renewal and
credential use; unresolved work retains its guard and slot. It cannot immediately stop a machine
that is disconnected. Use the recovery procedure to confirm stopped work. There is no un-revoke
operation or in-place credential rotation in this profile; enroll a new identity when needed.

The private manifest fixes the controller origin, certificate pin, HTTP-fixture choice and exact
workspace identities/profiles for a Worker state directory. Changing these in an existing file
is refused. Before changing the controller endpoint, rotating its certificate, or changing Worker
workspace authority, finish/reconcile existing work using the original configuration, revoke the
retired identity as appropriate, and use a new enrollment and state directory. Preserve the old
state and host registry until its ownership is resolved. A new directory is not a bypass for an
old active claim.

## Protocol limits and remaining scope

| Boundary | Implemented limit |
| --- | --- |
| Enrollment lifetime | 30–3600 seconds; CLI/UI default 600. |
| Lease duration | 5–300 seconds; default 30. Heartbeats normally occur at most 3 seconds apart while work is active. |
| Worker network exchange | 2-second connect timeout; 5-second complete-response deadline. Use a lease budget that allows expected transport latency. |
| Gateway request lifetime | 10-second request watchdog plus bounded connection/header handling. |
| Ordinary Worker JSON request | 65,536 bytes. |
| Worker frame request / response | 1,048,576 bytes for the HTTP envelope/response; canonical individual frame at most 1,000,000 bytes. |
| Retained frame history per lease | At most 20,000 frames and 8,388,608 canonical UTF-8 bytes, including framing overhead. |
| Worker configuration | 65,536 bytes; 1–64 explicit, non-overlapping workspace aliases. |
| Runtime prompt | Existing limit of 16,384 UTF-16 code units; ordinary management HTTP body limits also apply. |
| Concurrent execution | One lease per Worker, plus the existing controller concurrency/session/workspace limits. |

Exceeding a limit is explicit; it does not silently truncate an approval or turn missing evidence
into success. Native model/tool budgets continue to apply independently; see the
[native harness guide](native-harness.md). These are per-operation and active-work bounds, not
an arbitrary lifetime cap on projects, sessions or completed tasks.

The gateway's complete remote route set is `POST /worker/v1/enroll`, `/hello`, `/poll`,
`/heartbeat` and `/frame` under the same `/worker/v1` prefix. Enrollment sends `{token,credential}`;
all other calls use `Authorization: Bearer <worker-credential>` and bind the process boot identity.
Lease traffic additionally binds `leaseId` and `generation`. Ordinary event frames cannot submit
state transitions, local-PID startup events, controller approvals or checkpoint-control events.
No JSON class-name or polymorphic type discovery is used for Worker payloads.

The local management API provides `/api/v1/workers`, `/workers/gateway`, `/workers/enrollments`,
`/workers/{id}`, `/workers/{id}/revoke`, `/projects/{id}/remote-binding`, `/worker-leases`,
`/worker-leases/{id}` and `/worker-leases/{id}/reconcile`, all under `/api/v1`. `RemoteProtocol`,
`RemoteCoordinator`, `RemoteWorkerStore` and `RemoteFrameCodec` define the corresponding values
and strict serialization. Migration V006 adds the durable remote records without rewriting prior
migration checksums or changing native checkpoint formats.

TLS and scoped Worker identity protect the transport; they do not attest to a hostile Worker host.
The Worker executable, its operator configuration and authorized foreground programs are trusted.
A Git checkout, canonical path guard or host ownership record is **not an OS sandbox**. Approved
native commands run with that host account's permissions and may access files/network beyond the
workspace. No container, separate OS user, memory/CPU isolation, surviving external supervisor,
remote Git integration or automatic code merge is supplied by M8. Keep real-provider quality,
independent code verification and later M9 remote-user access separate from this transport's results.

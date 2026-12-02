#!/usr/bin/env python3
"""Packaged M8 acceptance: real TLS and separate Worker JVMs, with synthetic tasks only.

The protocol fixtures are explicitly separate from the actual Worker process checks.
Linux additionally runs the real native file/command harness against M4's loopback
model fixture. No result here establishes live-provider/model acceptance.
"""

import argparse
from contextlib import closing
import hashlib
from http.client import HTTPSConnection
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import sqlite3
import ssl
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPSHandler, ProxyHandler, Request, build_opener
import uuid


ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("execvori_m4_smoke", ROOT / "scripts" / "m4-smoke.py")
M4 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M4)
M2, M1 = M4.M2, M4.M1
require, successful, request = M1.require, M1.successful, M1.request


def private_file(path, data=None, *, java):
    """Create/restrict an operator file without putting its secret in process argv."""
    if data is not None:
        with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as output:
            if os.name == "nt":
                owner_acl(path, java)
            output.write(data if isinstance(data, bytes) else data.encode("utf-8"))
    if os.name != "nt":
        path.chmod(0o600)
        return
    if data is None:
        owner_acl(path, java)


def owner_acl(path, java):
    # Use the same JDK ACL operation as the Windows gateway/client tests, retaining the owner.
    helper = ROOT / "scripts" / "fixtures" / "M8PrivateFile.java"
    completed = subprocess.run([java, "-Dfile.encoding=UTF-8", "--source", "21", str(helper), str(path)],
                               capture_output=True, timeout=30)
    diagnostic = (completed.stderr or completed.stdout).decode("utf-8", errors="replace")[-4096:]
    require(completed.returncode == 0, "Could not restrict a temporary M8 operator file to its owner: " + diagnostic)


def wait_for(action, message, timeout=20):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = action()
        if value:
            return value
        time.sleep(0.1)
    raise AssertionError(message)


def json_output(completed):
    try:
        return json.loads(completed["stdout"])
    except json.JSONDecodeError:
        raise AssertionError("The packaged command did not produce one complete JSON response") from None


class WorkerProcess:
    def __init__(self, args, jar, host_home, config, log):
        self.arguments = [args.java, "-Dfile.encoding=UTF-8", f"-Duser.home={host_home}",
                          "-jar", str(jar), "worker"]
        self.config, self.log, self.timeout = config, log, args.startup_timeout
        self.process = None

    def launch(self):
        with self.log.open("wb") as output:
            self.process = subprocess.Popen([*self.arguments, "--config", str(self.config)],
                                            cwd=ROOT, stdout=output, stderr=subprocess.STDOUT)

    def connected(self, base, name, previous_boot=None):
        self.launch()

        def ready():
            content = self.log.read_text(encoding="utf-8", errors="replace")
            if self.process.poll() is not None:
                # Public management metadata identifies the failing handshake stage without reading credentials.
                observed = [{"id": item["id"], "bootId": item["bootId"], "workspaces": item["workspaces"]}
                            for item in successful(base, "/api/v1/workers") if item["name"] == name]
                raise AssertionError("Actual Worker exited before connecting: " + content
                                     + "; controller identity metadata: " + json.dumps(observed))
            match = re.search(r"Worker connected: ([a-f0-9-]+); boot ([a-f0-9-]+);", content)
            if not match:
                return None
            worker = successful(base, f"/api/v1/workers/{match.group(1)}")
            require(worker["name"] == name and worker["bootId"] == match.group(2), "Worker handshake identity differs")
            require(worker["bootId"] != previous_boot, "A restarted Worker reused its boot identity")
            return worker

        return wait_for(ready, "Actual Worker did not connect", self.timeout)

    def rejected(self):
        self.launch()
        try:
            code = self.process.wait(timeout=self.timeout)
        except subprocess.TimeoutExpired:
            raise AssertionError("A Worker that must refuse its scope/configuration stayed running") from None
        content = self.log.read_text(encoding="utf-8", errors="replace")
        require(code == 1 and "Worker stopped:" in content and "Worker connected:" not in content,
                "Worker did not explicitly refuse before connecting: " + content)

    def idle_after(self, lease_id):
        marker = f"Worker retained outcome for lease {lease_id}: FINISHED"

        def acknowledged():
            require(self.process.poll() is None, "Actual Worker exited before confirming cleanup")
            return marker in self.log.read_text(encoding="utf-8", errors="replace")

        wait_for(acknowledged, "Worker did not durably acknowledge terminal cleanup")

    def command(self, action, *arguments):
        return M2.command([*self.arguments, action, "--config", self.config, *arguments], timeout=self.timeout)

    def stop(self, force=False):
        if self.process is None or self.process.poll() is not None:
            return
        self.process.kill() if force else self.process.terminate()
        try:
            self.process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait(timeout=10)


class WorkerTransport:
    """Explicit protocol fixture client; not an implementation of the actual Worker."""
    def __init__(self, origin, certificate):
        self.origin = origin
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_verify_locations(cadata=ssl.DER_cert_to_PEM_cert(certificate))
        self.context = context
        self.opener = build_opener(ProxyHandler({}), HTTPSHandler(context=context))

    def reject_oversized_body(self):
        # An already-sending oversized body can race the listener's deliberate immediate close.
        # Send only its declared size, proving refusal happens before any request body is read.
        origin = urlsplit(self.origin)
        connection = HTTPSConnection(origin.hostname, origin.port, context=self.context, timeout=8)
        try:
            connection.putrequest("POST", "/worker/v1/enroll")
            connection.putheader("Content-Type", "application/json")
            connection.putheader("Content-Length", "70000")
            connection.endheaders()
            response = connection.getresponse()
            require(response.status == 413, "The listener did not reject an oversized body before reading it")
            response.read(4096)
        finally:
            connection.close()

    def call(self, route, body, credential=None, expected=200, headers=None):
        values = {"Accept": "application/json", "Content-Type": "application/json"}
        if credential is not None:
            values["Authorization"] = "Bearer " + credential
        values.update(headers or {})
        path = route if route.startswith("/") else "/worker/v1/" + route
        operation = Request(self.origin + path, data=json.dumps(body).encode("utf-8"), headers=values)
        try:
            response = self.opener.open(operation, timeout=8)
        except HTTPError as failure:
            response = failure
        except Exception as failure:
            raise AssertionError(f"Protocol fixture {path}: transport failed with {type(failure).__name__}") from None
        with response:
            raw = response.read(1_048_577)
            require(len(raw) <= 1_048_576, "Worker response exceeded its byte budget")
            require(response.status == expected, f"Protocol fixture {path}: HTTP {response.status}, expected {expected}")
            return json.loads(raw) if raw else None


def frame(sequence, kind="EVENT", **changes):
    value = {"sequence": sequence, "kind": kind, "eventType": None, "payload": None,
             "approval": None, "result": None, "summary": None, "cleanupConfirmed": False}
    value.update(changes)
    return value


def exercise(args, jars, evidence, checks, facts, secret_values):
    def passed(name):
        checks.append(name)
        print("PASS " + name, flush=True)

    with tempfile.TemporaryDirectory(prefix="execvori-m8-") as temporary:
        task = Path(temporary).resolve()
        host_home = task / "worker-host-home"
        host_home.mkdir()
        workers, servers = [], []
        model = M4.LocalModel()
        verifier = task / "verify.py"
        verifier.write_text("from pathlib import Path\nassert Path('sample.txt').read_bytes() == b'after\\n'\n"
                            "print('INDEPENDENT_VERIFY_OK')\n", encoding="utf-8")
        python = str(Path(sys.executable).resolve())
        native_options = {"enabled": True, "endpoint": model.endpoint, "model": "loopback-fixture",
                          "apiKeyEnvironment": "", "allowLoopbackHttp": True, "requestTimeoutSeconds": 10,
                          "runTimeoutSeconds": 60, "maxTurns": 8, "maxToolCalls": 24,
                          "maxReportedTokens": 1000, "maxCompletionTokens": 128, "maxRequestBytes": 1_048_576,
                          "maxResponseBytes": 2_097_152, "maxOutputChars": 65_536, "maxFileBytes": 16_384,
                          "commandTimeoutSeconds": 20, "commands": {"verify": [python, "-I", str(verifier)]},
                          "maxContextBytes": 262_144}
        try:
            password = secrets.token_urlsafe(32)
            secret_values.append(password)
            password_file, key_store, certificate_file = task / "tls-password", task / "worker.p12", task / "worker.der"
            private_file(password_file, password + "\n", java=args.java)
            java_path = Path(args.java).resolve()
            keytool = java_path.with_name("keytool.exe" if os.name == "nt" else "keytool")
            require(keytool.is_file(), "The M8 TLS gate requires keytool alongside the selected Java executable")
            M2.command([keytool, "-genkeypair", "-alias", "m8-fixture", "-keyalg", "RSA", "-keysize", "2048",
                        "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1,dns:localhost",
                        "-storetype", "PKCS12", "-keystore", key_store, "-storepass:file", password_file, "-noprompt"])
            private_file(key_store, java=args.java)
            M2.command([keytool, "-exportcert", "-alias", "m8-fixture", "-keystore", key_store,
                        "-storepass:file", password_file, "-file", certificate_file])
            certificate = certificate_file.read_bytes()
            pin = hashlib.sha256(certificate).hexdigest()
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as reservation:
                reservation.bind(("127.0.0.1", 0))
                tls_port = reservation.getsockname()[1]
            origin = f"https://127.0.0.1:{tls_port}"
            transport = WorkerTransport(origin, certificate)
            properties = ["--execvori.remote.enabled=true", "--execvori.remote.address=127.0.0.1",
                          f"--execvori.remote.port={tls_port}", f"--execvori.remote.key-store={key_store}",
                          f"--execvori.remote.key-store-password-file={password_file}", "--execvori.remote.lease-seconds=15",
                          # Discovery only: every tested task is a remote Session on an actual Worker.
                          "--execvori.native-api.enabled=true", f"--execvori.native-api.endpoint={model.endpoint}",
                          "--execvori.native-api.model=loopback-fixture", "--execvori.native-api.api-key-environment=",
                          "--execvori.native-api.allow-loopback-http=true"]

            def start_controller(label):
                server = M2.ConfiguredServer(args.java, jars["server"], task / "controller.db", evidence / (label + ".log"),
                                             args.startup_timeout, properties)
                servers.append(server)
                return server, server.start()

            server, base = start_controller("controller-first")
            gateway = successful(base, "/api/v1/workers/gateway")
            require(gateway["enabled"] and gateway["listening"] and gateway["tls"]
                    and gateway["port"] == tls_port and gateway["certificateSha256"] == pin,
                    "The local management API did not report the actual TLS identity")
            facts["gateway"] = {"tls": True, "leaseSeconds": gateway["leaseSeconds"], "certificateSha256": pin}
            facts["syntheticModelOnly"] = True
            # Initialize the packaged protocol mapper on a JDK listener thread before local enrollment.
            # Its context loader must not decide whether mandatory ISO Instant handling is installed.
            transport.call("poll", {"bootId": str(uuid.uuid4())}, secrets.token_urlsafe(32), expected=401)

            def enrollment(name):
                issued = successful(base, "/api/v1/workers/enrollments", {"name": name, "ttlSeconds": 600})
                secret_values.append(issued["token"])
                return issued["token"]

            def configuration(name, workspace, native=False):
                token_file = task / (name + "-token")
                private_file(token_file, enrollment(name) + "\n", java=args.java)
                value = {"controller": origin, "serverCertificateSha256": gateway["certificateSha256"],
                         "allowLoopbackHttp": False, "stateDirectory": str(task / (name + "-state")),
                         "enrollmentTokenFile": str(token_file),
                         "workspaces": {"checkout": {"path": str(workspace), "runtimes": ["native-api" if native else "stub"]}}}
                if native:
                    value["nativeApi"] = native_options
                config = task / (name + ".json")
                private_file(config, json.dumps(value), java=args.java)
                return config

            def worker_process(config, label):
                process = WorkerProcess(args, jars["server"], host_home, config, evidence / (label + ".log"))
                workers.append(process)
                return process

            def remote_project(name, worker, runtime="stub"):
                anchor = task / (name + "-controller-anchor")
                anchor.mkdir()
                (anchor / "sample.txt").write_bytes(b"controller anchor must remain unchanged\n")
                project = successful(base, "/api/v1/projects", {"name": name, "workspace": str(anchor)})
                M2.authorize(base, project, anchor)
                bound = successful(base, f"/api/v1/projects/{project['id']}/remote-binding",
                                   {"workerId": worker["id"], "workspaceId": "checkout", "runtimeId": runtime})
                require(bound["workerId"] == worker["id"] and bound["runtimeId"] == runtime, "Remote binding differs")
                session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "remote"})
                return project, session, anchor

            def leases(worker_id):
                return successful(base, "/api/v1/worker-leases?workerId=" + worker_id)

            def run_lease(worker_id, run_id):
                return wait_for(lambda: next((lease for lease in leases(worker_id) if lease["runId"] == run_id), None),
                                "The remote run has no durable lease")

            def pending(run_id):
                def next_approval():
                    approvals = successful(base, f"/api/v1/runs/{run_id}/approvals")
                    ready = next((item for item in approvals if item["status"] == "PENDING"), None)
                    state = successful(base, f"/api/v1/runs/{run_id}")["run"]["state"]
                    require(state not in M1.TERMINAL and state != "PAUSED", "Run ended before its expected approval: " + state)
                    return ready
                return wait_for(next_approval, "Remote approval did not reach the controller")

            def guarded(project, run_id):
                guard = successful(base, f"/api/v1/projects/{project['id']}/execution-guard")
                require(guard is not None and guard["runId"] == run_id, "Interrupted remote workspace guard was lost")

            def no_new_run(session):
                status, _ = request(base, "/api/v1/runs", {"sessionId": session["id"], "prompt": "M8 synthetic blocked attempt"})
                require(status == 403, "An unreconciled remote workspace accepted another run")

            def reconcile_controller(lease_id):
                def confirmed():
                    status, value = request(base, f"/api/v1/worker-leases/{lease_id}/reconcile", {"confirmedStopped": True})
                    # PAUSED is committed just before the supervising executor leaves its finalizer.
                    require(status in (200, 409), f"Controller reconciliation returned HTTP {status}")
                    return value if status == 200 else None
                return wait_for(confirmed, "Controller supervision did not stop before reconciliation")

            workspace = task / "stub-worker-workspace"
            workspace.mkdir()
            (workspace / "marker.txt").write_bytes(b"remote stub workspace\n")
            config = configuration("M8 actual stub Worker", workspace)
            actual = worker_process(config, "actual-stub-first")
            stub = actual.connected(base, "M8 actual stub Worker")
            require(stub["workspaces"][0]["path"] == str(workspace), "Actual Worker advertised another workspace")
            transport.call("poll", {"bootId": str(uuid.uuid4())}, expected=401)
            transport.reject_oversized_body()
            transport.call("/api/v1/workers/enrollments", {"name": "cannot enroll through worker TLS", "ttlSeconds": 600}, expected=404)
            transport.call("poll", {"bootId": stub["bootId"]}, expected=403, headers={"Origin": "https://invalid.example"})
            require(not model.requests, "Readiness or stub enrollment unexpectedly contacted a model")
            passed("actual Worker: owner-private enrollment, real pinned TLS, hostname validation and separate management listener")

            project, session, anchor = remote_project("M8 real remote stub", stub)
            first_run = M2.start_run(base, session, "M8 synthetic actual remote stub first")
            M1.wait_state(base, first_run, {"SUCCEEDED"})
            first_lease = run_lease(stub["id"], first_run)
            actual.idle_after(first_lease["id"])
            first_events = M2.all_events(base, first_run)
            require(any(row["type"] == "TEXT_DELTA" for row in first_events), "Actual remote stub text was not forwarded")
            require(M1.sse_replay(base, first_run, 0) == first_events, "Remote SSE differs from durable history")
            cli = [args.java, "-jar", jars["cli"], "--server", base]
            require(json_output(M2.command([*cli, "workers", "gateway"]))["certificateSha256"] == pin, "CLI gateway fingerprint differs")
            shown = json_output(M2.command([*cli, "workers", "show", stub["id"]]))
            require(shown["id"] == stub["id"], "CLI did not return the actual Worker")
            shown_lease = json_output(M2.command([*cli, "workers", "lease", first_lease["id"]]))
            require(shown_lease["runId"] == first_run and shown_lease["state"] == "FINISHED", "CLI lease history differs")
            require(json_output(M2.command([*cli, "runs", "show", first_run]))["run"]["state"] == "SUCCEEDED", "CLI run query differs")
            require((anchor / "sample.txt").read_bytes() == b"controller anchor must remain unchanged\n"
                    and (workspace / "marker.txt").read_bytes() == b"remote stub workspace\n", "Stub touched a workspace")
            facts["actualStub"] = {"workerId": stub["id"], "firstRunId": first_run, "firstLeaseId": first_lease["id"],
                                   "firstEventCount": len(first_events)}
            passed("actual Worker: remote stub execution, packaged CLI queries and durable SSE with a separate controller anchor")

            duplicate_config = configuration("M8 blocked duplicate scope", workspace)
            worker_process(duplicate_config, "actual-duplicate-scope-refused").rejected()
            require(all(item["name"] != "M8 blocked duplicate scope" for item in successful(base, "/api/v1/workers")),
                    "The second state enrolled before rejecting the occupied host workspace")
            require(actual.process.poll() is None and M2.all_events(base, first_run) == first_events, "Scope refusal disturbed the first Worker")
            actual.stop()
            restarted = worker_process(config, "actual-stub-restarted")
            next_stub = restarted.connected(base, "M8 actual stub Worker", stub["bootId"])
            require(next_stub["id"] == stub["id"], "Idle Worker restart changed its enrolled identity")
            second_run = M2.start_run(base, session, "M8 synthetic actual remote stub after restart")
            M1.wait_state(base, second_run, {"SUCCEEDED"})
            second_lease = run_lease(stub["id"], second_run)
            restarted.idle_after(second_lease["id"])
            require(second_lease["bootId"] == next_stub["bootId"] and second_lease["id"] != first_lease["id"], "New task reused an old lease")
            require(len(leases(stub["id"])) == 2 and M2.all_events(base, first_run) == first_events, "Idle restart replayed old work")
            facts["actualStub"]["secondRunId"] = second_run
            passed("actual Worker: second state cannot take an occupied scope; idle restart changes boot identity without replay")

            def fixture(name):
                credential = secrets.token_urlsafe(32)
                secret_values.append(credential)
                token = enrollment(name)
                registered = transport.call("enroll", {"token": token, "credential": credential})
                replay = transport.call("enroll", {"token": token, "credential": credential})
                require(replay["id"] == registered["id"], "Enrollment response-loss retry changed identity")
                transport.call("enroll", {"token": token, "credential": secrets.token_urlsafe(32)}, expected=401)
                fixture_path = task / (name + "-workspace")
                fixture_path.mkdir()
                boot = str(uuid.uuid4())
                registered = transport.call("hello", {"bootId": boot, "workspaces": [
                    {"id": "checkout", "path": str(fixture_path), "runtimes": ["stub"]}]}, credential)
                return registered, credential

            fixture_a, credential_a = fixture("M8 protocol fixture A")
            fixture_b, credential_b = fixture("M8 protocol fixture B")
            fixture_project, fixture_session, _ = remote_project("M8 protocol fixture project", fixture_b)
            fixture_run = M2.start_run(base, fixture_session, "M8 synthetic protocol fixture permission checks")

            def poll_fixture():
                return transport.call("poll", {"bootId": fixture_b["bootId"]}, credential_b)["lease"]

            lease = wait_for(poll_fixture, "Protocol fixture B did not receive its lease")
            lease_body = {"bootId": fixture_b["bootId"], "leaseId": lease["id"], "generation": lease["generation"]}
            other_body = dict(lease_body, bootId=fixture_a["bootId"])
            text_frame = frame(1, eventType="TEXT_DELTA", payload={"text": "M8 synthetic protocol event"})
            transport.call("heartbeat", other_body, credential_a, expected=401)
            transport.call("frame", dict(other_body, frame=text_frame), credential_a, expected=401)
            first_ack = transport.call("frame", dict(lease_body, frame=text_frame), credential_b)
            require(transport.call("frame", dict(lease_body, frame=text_frame), credential_b) == first_ack, "Exact frame replay was not idempotent")
            for forbidden in ("RUNTIME_STARTED", "STATE_CHANGED", "APPROVAL_RESOLVED"):
                transport.call("frame", dict(lease_body, frame=frame(2, eventType=forbidden, payload={})), credential_b, expected=400)
            approval_frame = frame(2, "APPROVAL", approval={"providerRequestId": "fixture-review", "operation": "fixture.only",
                                                          "description": "Synthetic protocol fixture; no operation will execute"})
            transport.call("frame", dict(lease_body, frame=approval_frame), credential_b)
            review = pending(fixture_run)
            heartbeat = transport.call("heartbeat", lease_body, credential_b)
            require(not heartbeat["decisions"], "Worker received a decision before controller review")
            transport.call(f"/api/v1/approvals/{review['id']}/decision", {"approved": True}, credential_b, expected=404)
            require(successful(base, f"/api/v1/runs/{fixture_run}/approvals")[0]["status"] == "PENDING", "Worker transport resolved a controller approval")
            successful(base, f"/api/v1/approvals/{review['id']}/decision", {"approved": False})
            decision = wait_for(lambda: transport.call("heartbeat", lease_body, credential_b)["decisions"],
                                "The controller decision was not delivered to the fixture")
            require(decision == [{"frameSequence": 2, "requestId": "fixture-review", "approved": False}], "Worker decision differs from controller denial")
            finished = frame(3, "FINISHED", result="SUCCEEDED", summary="Protocol fixture completed without executing tools", cleanupConfirmed=True)
            transport.call("frame", dict(lease_body, frame=finished), credential_b)
            M1.wait_state(base, fixture_run, {"SUCCEEDED"})
            fixture_events = M2.all_events(base, fixture_run)
            terminal_ack = transport.call("frame", dict(lease_body, frame=finished), credential_b)
            require(terminal_ack["state"] == "FINISHED", "Terminal ACK replay changed lease state")
            transport.call("frame", dict(lease_body, frame=frame(1, eventType="TEXT_DELTA", payload={"text": "conflicting fixture replay"})), credential_b, expected=409)
            require(M2.all_events(base, fixture_run) == fixture_events and sum(row["type"] == "TEXT_DELTA" for row in fixture_events) == 1,
                    "Duplicate/conflicting frames changed completed history")
            require(successful(base, f"/api/v1/runs/{fixture_run}")["run"]["state"] == "SUCCEEDED", "Conflicting replay mutated a terminal run")
            passed("protocol fixtures: credential/lease isolation, exact ACK replay, terminal conflict refusal and controller-only approvals/events")

            interrupted = M2.start_run(base, fixture_session, "M8 synthetic protocol fixture controller interruption")
            interrupted_lease = wait_for(poll_fixture, "Protocol fixture did not receive the interruption lease")
            require(interrupted_lease["runId"] == interrupted, "Fixture polled the wrong run")
            interrupted_body = {"bootId": fixture_b["bootId"], "leaseId": interrupted_lease["id"], "generation": interrupted_lease["generation"]}
            transport.call("heartbeat", interrupted_body, credential_b)
            server.stop(force=True)
            server, base = start_controller("controller-restarted")
            require(successful(base, "/api/v1/workers/gateway")["certificateSha256"] == pin, "Controller restart changed the pinned TLS origin")
            M1.wait_state(base, interrupted, {"PAUSED"})
            guarded(fixture_project, interrupted)
            no_new_run(fixture_session)
            retained = successful(base, f"/api/v1/worker-leases/{interrupted_lease['id']}")
            require(retained["state"] == "UNCERTAIN" and poll_fixture() is None, "Controller restart redispatched an assigned lease")
            require(transport.call("heartbeat", interrupted_body, credential_b)["state"] == "UNCERTAIN", "A stale heartbeat reactivated an uncertain lease")
            late = frame(1, "FINISHED", result="SUCCEEDED", summary="Late synthetic fixture completion", cleanupConfirmed=True)
            late_ack = transport.call("frame", dict(interrupted_body, frame=late), credential_b)
            require(late_ack["state"] == "UNCERTAIN" and late_ack["lastSequence"] == 0, "Late completion was accepted or removed uncertainty")
            require(successful(base, f"/api/v1/runs/{interrupted}")["run"]["state"] == "PAUSED", "Late frame completed a paused run")
            require(M2.all_events(base, first_run) == first_events and M1.sse_replay(base, first_run, 0) == first_events,
                    "Controller restart changed the real Worker's completed history")
            reconciled = reconcile_controller(interrupted_lease["id"])
            require(reconciled["state"] == "RECONCILED", "The non-executing protocol fixture could not be explicitly reconciled")
            successful(base, f"/api/v1/workers/{fixture_b['id']}/revoke", {})
            transport.call("poll", {"bootId": fixture_b["bootId"]}, credential_b, expected=401)
            transport.call("heartbeat", interrupted_body, credential_b, expected=401)
            transport.call("frame", dict(interrupted_body, frame=late), credential_b, expected=401)
            require(transport.call("poll", {"bootId": fixture_a["bootId"]}, credential_a)["lease"] is None,
                    "Revoking fixture B changed fixture A's identity")
            passed("protocol fixture: controller JVM loss retains PAUSED guard/uncertainty without redelivery; revocation immediately blocks its credential")

            native_workspace = task / "native-worker-workspace"
            native_workspace.mkdir()
            (native_workspace / "sample.txt").write_bytes(b"before\n")
            native_config = configuration("M8 actual native Worker", native_workspace, native=True)
            native_process = worker_process(native_config, "actual-native-first")
            native_status = next(item for item in successful(base, "/api/v1/runtimes/status") if item["id"] == "native-api")
            if not sys.platform.startswith("linux"):
                require(not native_status["available"] and "POSIX" in native_status["message"], "Native secure-directory limitation is not explicit")
                native_process.rejected()
                require(not model.requests and not model.errors, "Unsupported native profile contacted a model")
                require(all(item["name"] != "M8 actual native Worker" for item in successful(base, "/api/v1/workers")),
                        "Unavailable native Worker advertised execution readiness")
                facts["nativeProfile"] = {"supported": False, "reason": native_status["message"]}
                passed("native Worker: unsupported POSIX secure-directory profile refuses startup before enrollment or model contact")
                return

            require(native_status["available"], "Linux secure-directory execution is unavailable")
            native = native_process.connected(base, "M8 actual native Worker")
            native_project, native_session, native_anchor = remote_project("M8 actual native remote coding", native, "native-api")
            coding = M2.start_run(base, native_session, "M4 fixture coding")
            review = pending(coding)
            require((native_workspace / "sample.txt").read_bytes() == b"before\n", "Remote file changed before controller approval")
            require("before" in review["description"] and "after" in review["description"], "Remote write review omitted proposed content")
            successful(base, f"/api/v1/approvals/{review['id']}/decision", {"approved": True})
            command_review = pending(coding)
            require("Exact argv" in command_review["description"] and str(verifier) in command_review["description"]
                    and "without an OS sandbox" in command_review["description"], "Remote host command authority was not fully disclosed")
            successful(base, f"/api/v1/approvals/{command_review['id']}/decision", {"approved": True})
            M1.wait_state(base, coding, {"SUCCEEDED"}, timeout=30)
            coding_lease = run_lease(native["id"], coding)
            native_process.idle_after(coding_lease["id"])
            require((native_workspace / "sample.txt").read_bytes() == b"after\n", "Reviewed native write did not reach the remote workspace")
            require((native_anchor / "sample.txt").read_bytes() == b"controller anchor must remain unchanged\n", "Remote execution modified the controller anchor")
            independent = M2.command([python, "-I", verifier], cwd=native_workspace)
            require("INDEPENDENT_VERIFY_OK" in independent["stdout"], "Independent verifier did not pass")
            coding_events = M2.all_events(base, coding)
            require(any(row["type"] == "TOOL_UPDATED" and row["payload"].get("exitCode") == 0
                        and "INDEPENDENT_VERIFY_OK" in row["payload"]["output"] for row in coding_events), "Actual remote command output/status did not return")
            require(any(row["type"] == "ARTIFACT" for row in coding_events), "Remote write artifact did not return")
            require([row["payload"]["cumulativeTokens"] for row in coding_events if row["type"] == "MODEL_USAGE"] == [30, 60, 90, 120],
                    "Remote model usage did not persist across turns")
            require(not any(row["type"] == "RUNTIME_STARTED" for row in coding_events), "A remote process identity was treated as a controller PID")
            require(len(model.requests["coding"]) == 4 and M1.sse_replay(base, coding, 0) == coding_events, "Native remote model/SSE history differs")
            facts["nativeProfile"] = {"supported": True, "workerId": native["id"], "codingRunId": coding,
                                      "modelTurns": 4, "cumulativeFixtureTokens": 120, "independentVerifierPassed": True}
            passed("actual Linux native Worker: approved remote write/command, independent verifier, unchanged local anchor and real output/artifact/usage/SSE")

            canceled = M2.start_run(base, native_session, "M4 fixture cancel-stream")
            require(model.stalled.wait(15), "Remote native model stream did not start")
            successful(base, f"/api/v1/runs/{canceled}/cancel", {})
            M1.wait_state(base, canceled, {"PAUSED"}, timeout=20)
            require(model.disconnected.wait(5), "Remote canceled model connection remained open")
            canceled_lease = run_lease(native["id"], canceled)
            require(canceled_lease["state"] == "UNCERTAIN", "Canceled in-flight model work published a confirmed remote outcome")
            marker = f"Worker retained outcome for lease {canceled_lease['id']}: UNCERTAIN"
            wait_for(lambda: marker in native_process.log.read_text(encoding="utf-8", errors="replace"),
                     "Worker did not acknowledge the actual uncertain outcome")
            guarded(native_project, canceled)
            no_new_run(native_session)
            require(not any(row["type"] == "RUN_FINISHED" for row in M2.all_events(base, canceled)),
                    "Canceled in-flight model work emitted a terminal result")
            require(request(base, f"/api/v1/runs/{canceled}/retry", {})[0] == 403,
                    "Unresolved remote model work accepted a retry")
            require(request(base, f"/api/v1/runs/{canceled}/cancel", {})[0] == 409,
                    "Cancel bypassed remote workspace reconciliation")
            native_process.stop()
            inspected = json_output(native_process.command("inspect"))
            canceled_local = next(item for item in inspected if item["leaseId"] == canceled_lease["id"])
            require(canceled_local["localState"] == "PAUSED", "Worker did not retain its local paused attempt")
            native_state = Path(json.loads(native_config.read_text(encoding="utf-8"))["stateDirectory"])

            def local_cancel_evidence():
                # The Worker is stopped. Read actual persisted evidence without opening a writer
                # or treating its transport ACK as proof that the model operation completed.
                with closing(sqlite3.connect((native_state / "execution.db").as_uri() + "?mode=ro", uri=True)) as database:
                    return {
                        "state": database.execute("SELECT state FROM runs WHERE id=?", (canceled_local["localRunId"],)).fetchone()[0],
                        "pending": database.execute("SELECT operation_id,kind,status FROM runtime_operations WHERE run_id=? AND status='STARTED'",
                                                    (canceled_local["localRunId"],)).fetchall(),
                        "guard": database.execute("SELECT run_id,workspace FROM workspace_execution_guards WHERE run_id=?",
                                                  (canceled_local["localRunId"],)).fetchall(),
                    }

            def native_host_claim():
                rows = [json.loads(path.read_text(encoding="utf-8"))
                        for path in (host_home / ".execvori" / "worker-ownership").glob("*.claim.json")]
                matches = [row for row in rows if str(native_workspace) in row["roots"]]
                require(len(matches) == 1, "The actual native host claim is missing or ambiguous")
                return matches[0]

            retained_cancel = local_cancel_evidence()
            require(retained_cancel["state"] == "PAUSED" and retained_cancel["pending"] == [("model-1", "model", "STARTED")]
                    and retained_cancel["guard"] == [(canceled_local["localRunId"], str(native_workspace))],
                    "Worker cleanup lost its actual model intent or local workspace guard")
            require(native_host_claim()["activeLeaseId"] == canceled_lease["id"],
                    "Canceled model cleanup released the persistent host lease")
            worker_process(native_config, "actual-native-cancel-unreconciled-refused").rejected()
            cancel_replacement = configuration("M8 blocked canceled replacement", native_workspace, native=True)
            worker_process(cancel_replacement, "actual-native-cancel-new-state-refused").rejected()
            require(all(item["name"] != "M8 blocked canceled replacement" for item in successful(base, "/api/v1/workers")),
                    "A new Worker state bypassed the retained canceled lease")
            local_receipt = json_output(native_process.command("reconcile", "--lease", canceled_lease["id"], "--confirm-stopped"))
            require(local_receipt["localStoppedConfirmed"] and local_receipt["leaseId"] == canceled_lease["id"],
                    "Host review did not reconcile the exact canceled lease")
            reviewed_cancel = local_cancel_evidence()
            require(reviewed_cancel["state"] == "CANCELED" and reviewed_cancel["pending"] == retained_cancel["pending"]
                    and not reviewed_cancel["guard"] and native_host_claim()["activeLeaseId"] is None,
                    "Explicit host retirement erased uncertainty or failed to release its reviewed ownership")
            guarded(native_project, canceled)
            require(successful(base, f"/api/v1/worker-leases/{canceled_lease['id']}")["state"] == "UNCERTAIN",
                    "Host reconciliation silently changed controller uncertainty")
            remote_receipt = reconcile_controller(canceled_lease["id"])
            require(remote_receipt["state"] == "RECONCILED", "Controller review did not reconcile the canceled lease")
            require(successful(base, f"/api/v1/projects/{native_project['id']}/execution-guard") is None,
                    "Explicit controller review failed to release its guard")
            successful(base, f"/api/v1/runs/{canceled}/cancel", {})
            M1.wait_state(base, canceled, {"CANCELED"})
            native_process = worker_process(native_config, "actual-native-after-cancel-reconciled")
            reconnected_native = native_process.connected(base, "M8 actual native Worker", native["bootId"])
            require(reconnected_native["id"] == native["id"] and len(model.requests["cancel-stream"]) == 1,
                    "Reviewed canceled attempt changed Worker identity or replayed its model request")
            native = reconnected_native
            facts["nativeProfile"]["cancellationRetainedModelIntentAndBothGuards"] = True
            passed("actual Linux native Worker: stream cancellation retains model intent and host/local/controller guards; ordered explicit review retires without replay")

            crashed = M2.start_run(base, native_session, "M4 fixture crash-approval")
            pending(crashed)
            crashed_lease = run_lease(native["id"], crashed)
            request_count = len(model.requests["crash-approval"])
            native_process.stop(force=True)
            M1.wait_state(base, crashed, {"PAUSED"}, timeout=30)
            guarded(native_project, crashed)
            no_new_run(native_session)
            require(not (native_workspace / "crash-approval.txt").exists(), "Unapproved remote write executed")
            approvals = successful(base, f"/api/v1/runs/{crashed}/approvals")
            require(approvals and all(item["status"] == "EXPIRED" for item in approvals), "Lost Worker approval remained usable")
            worker_process(native_config, "actual-native-unreconciled-refused").rejected()
            replacement_config = configuration("M8 blocked crash replacement", native_workspace, native=True)
            worker_process(replacement_config, "actual-native-new-state-refused").rejected()
            require(all(item["name"] != "M8 blocked crash replacement" for item in successful(base, "/api/v1/workers")),
                    "A new state directory bypassed the persistent host lease")
            inspected = json_output(native_process.command("inspect"))
            owned = next(item for item in inspected if item["leaseId"] == crashed_lease["id"])
            require(owned["localState"] == "PAUSED" and not owned["completed"], "Local inspect did not retain the interrupted attempt")
            local_receipt = json_output(native_process.command("reconcile", "--lease", crashed_lease["id"], "--confirm-stopped"))
            require(local_receipt["localStoppedConfirmed"] and local_receipt["leaseId"] == crashed_lease["id"], "Local recovery did not confirm its exact lease")
            remote_receipt = reconcile_controller(crashed_lease["id"])
            require(remote_receipt["state"] == "RECONCILED", "Controller recovery did not reconcile the matching lease")
            require(successful(base, f"/api/v1/projects/{native_project['id']}/execution-guard") is None, "Reviewed remote guard was not released")
            recovered_process = worker_process(native_config, "actual-native-recovered")
            recovered_worker = recovered_process.connected(base, "M8 actual native Worker", native["bootId"])
            require(recovered_worker["id"] == native["id"], "Recovery changed enrolled Worker identity")
            recovered = M2.start_run(base, native_session, "M4 fixture after-recovery")
            M1.wait_state(base, recovered, {"SUCCEEDED"})
            recovered_lease = run_lease(native["id"], recovered)
            recovered_process.idle_after(recovered_lease["id"])
            require(len(model.requests["crash-approval"]) == request_count == 1 and not (native_workspace / "crash-approval.txt").exists(),
                    "Worker recovery replayed the interrupted native task")
            require(M2.all_events(base, coding) == coding_events and len(leases(native["id"])) == 4, "Recovery changed completed history or duplicated a lease")
            require((native_anchor / "sample.txt").read_bytes() == b"controller anchor must remain unchanged\n", "Recovery touched the local controller anchor")
            facts["nativeProfile"].update({"canceledRunId": canceled, "interruptedRunId": crashed, "recoveredRunId": recovered,
                                           "interruptedModelRequests": request_count, "localAndControllerReconciled": True})
            passed("actual Linux native Worker: JVM loss blocks both old/new state; explicit local inspect/reconcile plus controller reconciliation enables only a new task")
            require(not model.errors, "Loopback model contract errors: " + repr(model.errors))
        finally:
            for process in reversed(workers):
                process.stop()
            for controller in reversed(servers):
                controller.stop()
            model.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=int, default=60)
    args = parser.parse_args()
    args.java = str(Path(shutil.which(args.java) or args.java).resolve())
    evidence = ROOT / "target" / "m8-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks, facts, secret_values = [], {}, []
    report = {"kind": "packaged-real-tls-workers-and-explicit-protocol-fixtures", "platform": sys.platform,
              "version": M2.project_version(), "realProvider": False, "passed": checks, "evidence": facts}
    try:
        exercise(args, M2.packaged_jars(report["version"]), evidence, checks, facts, secret_values)
        for log in evidence.glob("*.log"):
            content = log.read_text(encoding="utf-8", errors="replace")
            require(not any(secret in content for secret in secret_values), "A temporary enrollment/TLS secret appeared in a process log")
        report["success"] = True
    except Exception as error:
        message = str(error)
        for secret in secret_values:
            message = message.replace(secret, "[redacted]")
        report.update(success=False, error=message)
        print("FAIL M8 packaged gate: " + message, file=sys.stderr, flush=True)
    (evidence / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if report["success"]:
        print(f"M8 packaged gate passed: {len(checks)} groups. Actual Workers and protocol fixtures are labelled separately; live-provider acceptance remains separate.", flush=True)
    return 0 if report["success"] else 1


if __name__ == "__main__":
    sys.exit(main())

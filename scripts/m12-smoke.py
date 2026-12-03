#!/usr/bin/env python3
"""Packaged M12 team governance, real device TLS and explicitly owned Worker acceptance.

The core gate uses actual server/CLI JARs, two HTTPS listeners and a separate stub Worker JVM.
Bundled mode verifies the same team/admission/usage/restart path without requiring keytool.
No provider, payment processor or cloud provisioning endpoint is contacted.
"""

import argparse
from datetime import datetime, timedelta, timezone
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
from urllib.parse import urlencode
from urllib.request import Request
import uuid

from product_metadata import check_versions, cli_information, jar_information


ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("m12_existing_https", ROOT / "scripts/m9-smoke.py")
M9 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M9)
M8, M2, M1 = M9.M8, M9.M2, M9.M1
require, successful, request = M1.require, M1.successful, M1.request
API = "/api/v1/teams"


def digest(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def revocation_stream(peer, run_id, ready):
    """Observe the explicit revocation frame, not merely the normal five-second SSE expiry."""
    operation = Request(peer.origin + f"/api/v1/runs/{run_id}/events/stream?after=0",
                        headers=peer.headers(accept="text/event-stream"))
    ended, event_type = False, None
    deadline = time.monotonic() + 12
    with peer.opener.open(operation, timeout=12) as response:
        require(response.status == 200 and "text/event-stream" in response.headers.get("Content-Type", ""),
                "Member SSE did not open an actual event stream")
        while True:
            require(time.monotonic() < deadline, "Member SSE exceeded its bounded epoch")
            raw = response.readline(1_048_577)
            require(len(raw) <= 1_048_576, "Member SSE line exceeded its byte bound")
            ready.set()
            if not raw:
                return ended
            line = raw.decode("utf-8").rstrip("\r\n")
            if line.startswith("event: "):
                event_type = line[7:]
            elif line.startswith("data: ") and event_type == "access-ended":
                require(json.loads(line[6:]) == {"code": "SESSION_INVALID"}, "Revocation SSE returned an unexpected outcome")
                ended = True
            elif not line:
                event_type = None


class Server:
    """Own the controller through the existing desktop parent-lifetime pipe on every OS."""

    def __init__(self, args, jar, database, log, properties):
        self.args, self.jar, self.database, self.log = args, jar, database, log
        self.properties, self.process = list(properties), None

    def start(self):
        with self.log.open("wb") as output:
            self.process = subprocess.Popen([
                str(self.args.java), "-Dfile.encoding=UTF-8", "-jar", str(self.jar),
                "--server.address=127.0.0.1", "--server.port=0", "--execvori.desktop.enabled=true",
                "--spring.main.banner-mode=off", "--logging.level.root=ERROR",
                f"--execvori.database.path={self.database}", *self.properties,
            ], cwd=ROOT, stdin=subprocess.PIPE, stdout=output, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + self.args.startup_timeout
        while time.monotonic() < deadline:
            content = self.log.read_text(encoding="utf-8", errors="replace")
            require(self.process.poll() is None, "M12 controller exited before readiness: " + content)
            match = re.search(r"EXECVORI_DESKTOP_READY=(\{[^\n]+\})", content)
            if match:
                ready = json.loads(match.group(1))
                require(ready["pid"] == self.process.pid, "Readiness identified a different controller")
                return f"http://127.0.0.1:{ready['port']}"
            time.sleep(.1)
        raise AssertionError("The owned M12 controller did not become ready")

    def stop(self):
        if self.process is None or self.process.poll() is not None:
            return
        self.process.stdin.close()
        try:
            code = self.process.wait(timeout=35)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait(timeout=5)
            raise AssertionError("M12 controller failed to stop through its parent-lifetime pipe") from None
        require(code == 0, f"M12 controller exited {code} during graceful stop")


def tls_fixture(args, task, secret_values):
    """Trust only this temporary certificate; do not change host trust or product validation."""
    password = secrets.token_urlsafe(32)
    secret_values.append(password)
    password_file, key_store, cert_file = task / "tls-password", task / "m12.p12", task / "m12.der"
    M8.private_file(password_file, password + "\n", java=args.java)
    keytool = Path(args.java).with_name("keytool.exe" if os.name == "nt" else "keytool")
    require(keytool.is_file(), "Core M12 HTTPS acceptance requires keytool beside the selected JDK")
    M2.command([keytool, "-genkeypair", "-alias", "m12-fixture", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1,dns:localhost",
                "-storetype", "PKCS12", "-keystore", key_store,
                "-storepass:file", password_file, "-noprompt"])
    M8.private_file(key_store, java=args.java)
    M2.command([keytool, "-exportcert", "-alias", "m12-fixture", "-keystore", key_store,
                "-storepass:file", password_file, "-file", cert_file])
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as human_socket, \
            socket.socket(socket.AF_INET, socket.SOCK_STREAM) as worker_socket:
        human_socket.bind(("127.0.0.1", 0))
        worker_socket.bind(("127.0.0.1", 0))
        human_port, worker_port = human_socket.getsockname()[1], worker_socket.getsockname()[1]
    require(human_port != worker_port, "Human and Worker port reservations collided")
    human_origin, worker_origin = f"https://127.0.0.1:{human_port}", f"https://127.0.0.1:{worker_port}"
    properties = ["--execvori.access.enabled=true", "--execvori.access.address=127.0.0.1",
                  f"--execvori.access.port={human_port}", f"--execvori.access.origin={human_origin}",
                  f"--execvori.access.key-store={key_store}",
                  f"--execvori.access.key-store-password-file={password_file}",
                  "--execvori.remote.enabled=true", "--execvori.remote.address=127.0.0.1",
                  f"--execvori.remote.port={worker_port}", f"--execvori.remote.key-store={key_store}",
                  f"--execvori.remote.key-store-password-file={password_file}"]
    return properties, human_origin, worker_origin, cert_file.read_bytes()


def exercise(args, jars, evidence, checks, facts, secret_values):
    def passed(label):
        checks.append(label)
        print("PASS M12 " + label, flush=True)

    product = jar_information(jars["server"])
    require(cli_information(jars["cli"]) == product, "Bundled server and CLI metadata differ")
    if os.environ.get("GITHUB_SHA"):
        require(product["buildRevision"] == os.environ["GITHUB_SHA"], "Build does not identify the actual CI checkout")
    facts.update(product=product, serverSha256=digest(jars["server"]), cliSha256=digest(jars["cli"]),
                 runtimeMode="BUNDLED" if args.resources else "HOST_JDK",
                 humanHttps="NOT_RUN_BUNDLED" if args.resources else "PENDING",
                 separateWorker="NOT_RUN_BUNDLED" if args.resources else "PENDING")
    cohort_from = (datetime.now(timezone.utc) - timedelta(minutes=1)).isoformat().replace("+00:00", "Z")
    cohort_to = (datetime.now(timezone.utc) + timedelta(days=1)).isoformat().replace("+00:00", "Z")
    with tempfile.TemporaryDirectory(prefix="execvori-m12-") as temporary:
        task = Path(temporary).resolve()
        # HTTP JSON retains Unicode names. Host-JDK argv remains ASCII as in the existing Windows gates.
        require(os.name != "nt" or str(task).isascii(), "Use an ASCII temporary directory for host argument paths")
        properties, human_origin, worker_origin, certificate = [], None, None, None
        if not args.resources:
            properties, human_origin, worker_origin, certificate = tls_fixture(args, task, secret_values)
        database = task / "controller.sqlite"
        servers, workers = [], []
        team_runs, project_index = {}, {}

        def start(label):
            controller = Server(args, jars["server"], database, evidence / (label + ".log"), properties)
            servers.append(controller)
            return controller, controller.start()

        def cli(*arguments):
            completed = M2.command([args.java, "-Dfile.encoding=UTF-8", "-jar", jars["cli"],
                                    "--server", base, *arguments])
            return json.loads(completed["stdout"])

        def call(path, body=None, *, expected=200, key=None):
            headers = {"Idempotency-Key": key} if key is not None else None
            status, result = request(base, path, body, headers=headers, timeout=20)
            require(status == expected, f"M12 {path}: HTTP {status}, expected {expected}: {result}")
            if expected == 409:
                require(result["code"] == "CONFLICT", "A policy/CAS rejection lost its conflict identity")
            return result

        def team(identifier):
            return call(API + "/" + identifier)

        def update(identifier, *, policy=None, status="ACTIVE", expected=None):
            current = team(identifier)
            return call(API + "/" + identifier + "/policy", {
                "expectedRevision": current["revision"] if expected is None else expected,
                "name": current["name"], "status": status, "policy": policy or current["policy"],
            }, expected=409 if expected is not None and expected != current["revision"] else 200)

        def assign(identifier, kind, resource, *, expected=200):
            return call(API + "/" + identifier + "/" + kind + "s", {
                kind + "Id": resource, "expectedRevision": team(identifier)["revision"],
            }, expected=expected)

        def project(label):
            workspace = task / label
            workspace.mkdir()
            value = call("/api/v1/projects", {"name": "M12 " + label + " 中文", "workspace": str(workspace)})
            project_index[value["id"]] = value
            return value

        def session(project_value, runtime="stub"):
            return call("/api/v1/sessions", {"projectId": project_value["id"], "runtimeId": runtime})

        def run(session_value, *, team_id=None, scenario="normal", prompt="M12 actual packaged stub task", key=None):
            revision = team(team_id)["revision"] if team_id else None
            result = call("/api/v1/runs", {"sessionId": session_value["id"], "prompt": prompt,
                                           "scenario": scenario}, key=key)
            identifier = result["run"]["id"]
            if team_id:
                team_runs[team_id].setdefault(identifier, {"runId": identifier,
                    "projectId": session_value["projectId"], "runtimeId": session_value["runtimeId"],
                    "policyRevision": revision})
            return identifier

        def cancel(identifier):
            call(f"/api/v1/runs/{identifier}/cancel", {})
            return M1.wait_state(base, identifier, {"CANCELED"})

        def member(identifier, name, role, projects, *, expected=200):
            return call(API + "/" + identifier + "/members", {
                "expectedRevision": team(identifier)["revision"], "name": name,
                "role": role, "projectIds": [p["id"] for p in projects],
            }, expected=expected)

        def invitation(identifier, person, name="M12 device", seconds=3600, *, expected=200):
            value = call(API + f"/{identifier}/members/{person['id']}/invitations", {
                "name": name, "ttlSeconds": 600, "sessionSeconds": seconds,
            }, expected=expected)
            if expected == 200:
                secret_values.append(value["token"])
            return value

        def device(invite):
            peer = M9.Device(human_origin, certificate, secret_values)
            peer.pair(invite)
            return peer

        def usage(identifier, *, start_time=cohort_from, end_time=cohort_to, limit=100, offset=0):
            query = urlencode({"from": start_time, "to": end_time, "limit": limit, "offset": offset})
            return call(API + f"/{identifier}/usage?{query}")

        def stable_report(report):
            return {key: value for key, value in report.items() if key != "asOf"}

        try:
            controller, base = start("controller-initial")
            information = call("/api/v1/system/info")
            require(information["milestone"] == product["milestone"] and information["database"]["schemaVersion"] == 11
                    and information["buildRevision"] == product["buildRevision"], "M12 product/schema identity is incorrect")
            require(cli("system", "info") == information, "Packaged HTTP and CLI diagnostics differ")
            project_a, project_b = project("team-a"), project("team-b")
            session_a, session_b = session(project_a), session(project_b)
            historical = run(session_a, prompt="Completed before any team assignment")
            M1.wait_state(base, historical, {"SUCCEEDED"})
            old_device, old_unused = None, None
            if not args.resources:
                legacy_body = {"name": "M12 old personal grant", "role": "OPERATOR", "projectIds": [project_a["id"]],
                               "ttlSeconds": 600, "sessionSeconds": 3600}
                old_used = call("/api/v1/access/invitations", legacy_body)
                secret_values.append(old_used["token"])
                old_device = device(old_used)
                old_unused = call("/api/v1/access/invitations", {**legacy_body, "name": "M12 unpaired personal grant"})
                secret_values.append(old_unused["token"])
            default_policy = {"allowedRuntimeIds": ["stub", "remote"], "maxActiveRuns": 0,
                              "remoteOperatorAllowed": True, "maxSessionSeconds": 3600}
            first = call(API, {"name": "Team Alpha 中文", "policy": default_policy})
            second = call(API, {"name": "Team Beta", "policy": default_policy})
            a, b = first["id"], second["id"]
            team_runs[a], team_runs[b] = {}, {}
            adopted = assign(a, "project", project_a["id"])
            assign(b, "project", project_b["id"])
            update(a, expected=first["revision"])
            assign(b, "project", project_a["id"], expected=409)
            require([entry["projectId"] for entry in call(API + f"/{a}/projects")] == [project_a["id"]],
                    "Failed cross-team transfer changed ownership")
            require({entry["id"] for entry in cli("teams", "list")} == {a, b}, "Packaged CLI lost team identities")
            require(cli("teams", "show", a) == team(a), "Packaged CLI team view differs")
            require(team(a)["policy"]["maxActiveRuns"] == 0, "The default fixture invented a lifetime/task quota")
            facts["teamIds"] = [a, b]
            passed("Matching packaged metadata, explicit two-team ownership, CAS rejection and local CLI agreement")

            if not args.resources:
                require(adopted["revokedDevices"] >= 1 and adopted["revokedInvitations"] >= 1,
                        "Project adoption did not report its previous device/invitation revocations")
                old_device.call("/api/v1/projects", expected=401)
                M9.Device(human_origin, certificate, secret_values).call(
                    "/api/v1/access/pair", {"token": old_unused["token"]}, expected=401)
                call("/api/v1/access/invitations", legacy_body, expected=409)
                require(usage(a)["runCount"] == 0, "Project adoption reassigned a historical personal run")
                passed("Team adoption permanently revokes legacy human grants and closes the old invitation API bypass")

                alice = member(a, "Alice", "OPERATOR", [project_a])
                viewer_member = member(a, "Read-only observer", "VIEWER", [project_a])
                bob = member(b, "Bob", "OPERATOR", [project_b])
                member(a, "Wrong scope", "VIEWER", [project_b], expected=409)
                operator = device(invitation(a, alice))
                viewer = device(invitation(a, viewer_member))
                other_operator = device(invitation(b, bob))
                call(API + f"/{b}/members/{alice['id']}/invitations", {
                    "name": "Cross-team member ID", "ttlSeconds": 600, "sessionSeconds": 3600}, expected=404)
                hidden = run(session_b, team_id=b, scenario="approval", prompt="Only Team Beta may supervise this task")
                visible = run(session_a, team_id=a, scenario="approval", prompt="Team Alpha scoped approval")
                M1.wait_state(base, hidden, {"WAITING_APPROVAL"})
                M1.wait_state(base, visible, {"WAITING_APPROVAL"})
                hidden_approval = call(f"/api/v1/runs/{hidden}/approvals")[0]
                visible_approval = call(f"/api/v1/runs/{visible}/approvals")[0]
                require([row["id"] for row in operator.call("/api/v1/projects")] == [project_a["id"]], "Team scope leaked")
                for path in [f"/api/v1/sessions/{session_b['id']}", f"/api/v1/runs/{hidden}",
                             f"/api/v1/runs/{hidden}/events", f"/api/v1/runs/{hidden}/artifacts"]:
                    operator.call(path, expected=404)
                operator.call(f"/api/v1/approvals/{hidden_approval['id']}/decision", {"approved": True}, expected=404)
                other_operator.call(f"/api/v1/runs/{visible}/cancel", {}, expected=404)
                viewer.call(f"/api/v1/approvals/{visible_approval['id']}/decision", {"approved": True}, expected=403)
                for path in [API, API + "/" + a, API + f"/{a}/members", API + f"/{a}/usage?from={cohort_from}&to={cohort_to}"]:
                    operator.call(path, expected=404)
                operator.call(API + f"/{a}/policy", {"expectedRevision": team(a)["revision"], "name": "Forbidden",
                    "status": "ACTIVE", "policy": default_policy}, expected=404)
                operator.call(f"/api/v1/approvals/{visible_approval['id']}/decision", {"approved": True})
                M1.wait_state(base, visible, {"SUCCEEDED"})
                cancel(hidden)
                project_extra = project("team-a-extra")
                assign(a, "project", project_extra["id"])
                extra_session = session(project_extra)
                operator.call(f"/api/v1/sessions/{extra_session['id']}", expected=404)
                require([row["id"] for row in operator.call("/api/v1/projects")] == [project_a["id"]],
                        "Adding a team project expanded a previously paired device grant")
                passed("Real HTTPS member scopes, direct-ID refusal, role ceilings and inaccessible team administration")

                unused_member_invite = invitation(a, alice, "Unpaired Alice device")
                stream_run = run(session_a, team_id=a, scenario="wait", prompt="Re-authorize member access during live SSE")
                M1.wait_state(base, stream_run, {"RUNNING"})
                ready, finished, stream_result = threading.Event(), threading.Event(), {}

                def read_stream():
                    try:
                        stream_result["accessEnded"] = revocation_stream(operator, stream_run, ready)
                    except Exception as error:
                        stream_result["error"] = type(error).__name__ + ": " + str(error)
                    finally:
                        finished.set()

                thread = threading.Thread(target=read_stream, daemon=True)
                thread.start()
                require(ready.wait(5), "Member SSE did not start before revocation")
                changed = call(API + f"/{a}/members/{alice['id']}/revoke", {"expectedRevision": team(a)["revision"]})
                require(changed["revokedDevices"] >= 1 and changed["revokedInvitations"] >= 1,
                        "Member revocation did not revoke existing and pending device authority")
                require(finished.wait(8) and stream_result.get("accessEnded") is True,
                        "Member revocation did not emit its explicit SSE access-ended frame: " + str(stream_result))
                operator.call("/api/v1/projects", expected=401)
                anonymous = M9.Device(human_origin, certificate, secret_values)
                anonymous.call("/api/v1/access/pair", {"token": unused_member_invite["token"]}, expected=401)
                replacement = member(a, "Alice", "OPERATOR", [project_a])
                require(replacement["id"] != alice["id"], "Re-adding a member revived the old membership identity")
                replacement_device = device(invitation(a, replacement))
                require(replacement_device.call("/api/v1/projects"), "A fresh reviewed member invitation cannot read its project")
                operator.call("/api/v1/projects", expected=401)
                anonymous.call("/api/v1/access/pair", {"token": unused_member_invite["token"]}, expected=401)
                cancel(stream_run)
                passed("Member revocation ends live access; fresh membership cannot revive old devices or unused invitations")

                pending_policy_invite = invitation(a, replacement, "Pending before policy change")
                restrictive = {**default_policy, "remoteOperatorAllowed": False, "maxSessionSeconds": 60}
                tightened = update(a, policy=restrictive)
                require(tightened["revokedDevices"] >= 1 and tightened["revokedInvitations"] >= 1,
                        "A tighter role/session policy retained older human credentials")
                replacement_device.call("/api/v1/projects", expected=401)
                invitation(a, replacement, seconds=60, expected=409)
                invitation(a, viewer_member, seconds=3600, expected=409)
                short_device = device(invitation(a, viewer_member, seconds=60))
                require(short_device.identity["role"] == "VIEWER", "Tighter policy upgraded a viewer")
                update(a, policy=default_policy, status="SUSPENDED")
                short_device.call("/api/v1/projects", expected=401)
                update(a, policy=default_policy)
                replacement_device.call("/api/v1/projects", expected=401)
                short_device.call("/api/v1/projects", expected=401)
                anonymous.call("/api/v1/access/pair", {"token": pending_policy_invite["token"]}, expected=401)
                passed("Policy tightening, suspension and later restoration preserve permanent revocation and session limits")
                facts["humanHttps"] = "PASSED"
            else:
                project_extra = project("team-a-extra")
                assign(a, "project", project_extra["id"])
                extra_session = session(project_extra)

            # Different sessions/projects remove ordinary session/workspace serialization as a reason to queue.
            quota_policy = {**default_policy, "maxActiveRuns": 1}
            update(a, policy=quota_policy)
            occupied = run(session_a, team_id=a, scenario="wait", prompt="Occupy one team scheduling slot")
            M1.wait_state(base, occupied, {"RUNNING"})
            request_key = "m12-queued-" + str(uuid.uuid4())
            queued = run(extra_session, team_id=a, prompt="Admitted once; claim must recheck current team policy", key=request_key)
            replayed = run(extra_session, team_id=a, prompt="Admitted once; claim must recheck current team policy", key=request_key)
            require(queued == replayed, "Idempotent retry created another governed run")
            M1.wait_state(base, queued, {"QUEUED"})
            queued_events = M2.all_events(base, queued)
            independent = run(session_b, team_id=b, prompt="Another team is not starved by Alpha's occupied slot")
            M1.wait_state(base, independent, {"SUCCEEDED"})
            require(call(f"/api/v1/runs/{queued}")["run"]["state"] == "QUEUED", "Team concurrency did not hold the second run")
            update(a, policy={**quota_policy, "allowedRuntimeIds": ["remote"]})
            call("/api/v1/runs", {"sessionId": extra_session["id"], "prompt": "Forbidden by the actual runtime allowlist",
                                  "scenario": "normal"}, expected=409)
            cancel(occupied)
            # The dispatcher has processed a real terminal transition; its denied candidate must remain unchanged.
            for _ in range(5):
                require(call(f"/api/v1/runs/{queued}")["run"]["state"] == "QUEUED", "A denied queued runtime was claimed")
                time.sleep(.1)
            require(M2.all_events(base, queued) == queued_events, "Policy denial changed a queued run's retained events")
            update(a, policy=quota_policy, status="SUSPENDED")
            call("/api/v1/runs", {"sessionId": extra_session["id"], "prompt": "Suspended team admission",
                                  "scenario": "normal"}, expected=409)
            require(call(f"/api/v1/runs/{queued}")["run"]["state"] == "QUEUED", "A suspended team claimed queued work")
            update(a, policy=default_policy)
            M1.wait_state(base, queued, {"SUCCEEDED"})
            require(len(call("/api/v1/runs?sessionId=" + extra_session["id"])) == 1,
                    "Rejected requests or idempotent replay created extra runs")
            passed("Legacy run API enforces admission, atomic team concurrency, queued policy rechecks and idempotency")

            if not args.resources:
                worker_workspace, worker_home = task / "worker-checkout", task / "worker-host"
                worker_workspace.mkdir()
                worker_home.mkdir()
                enrollment = call("/api/v1/workers/enrollments", {"name": "M12 explicit existing Worker", "ttlSeconds": 600})
                secret_values.append(enrollment["token"])
                token_file, config_file, state = task / "worker-token", task / "worker.json", task / "worker-state"
                M8.private_file(token_file, enrollment["token"] + "\n", java=args.java)
                M8.private_file(config_file, json.dumps({"controller": worker_origin,
                    "serverCertificateSha256": hashlib.sha256(certificate).hexdigest(), "allowLoopbackHttp": False,
                    "stateDirectory": str(state), "enrollmentTokenFile": str(token_file),
                    "workspaces": {"checkout": {"path": str(worker_workspace), "runtimes": ["stub"]}}}), java=args.java)
                worker_process = M8.WorkerProcess(args, jars["server"], worker_home, config_file, evidence / "worker.log")
                workers.append(worker_process)
                worker = worker_process.connected(base, "M12 explicit existing Worker")
                M2.authorize(base, project_a, Path(project_a["workspace"]))
                M2.authorize(base, project_b, Path(project_b["workspace"]))
                binding = {"workerId": worker["id"], "workspaceId": "checkout", "runtimeId": "stub"}
                call(f"/api/v1/projects/{project_a['id']}/remote-binding", binding, expected=409)
                assign(a, "worker", worker["id"])
                assign(b, "worker", worker["id"], expected=409)
                call(f"/api/v1/projects/{project_b['id']}/remote-binding", binding, expected=409)
                call(f"/api/v1/projects/{project_a['id']}/remote-binding", binding)
                remote_session = session(project_a, "remote")
                remote_run = run(remote_session, team_id=a, prompt="An explicit team-owned Worker completes an actual stub lease")
                M1.wait_state(base, remote_run, {"SUCCEEDED"})
                lease = next(value for value in call("/api/v1/worker-leases?workerId=" + worker["id"])
                             if value["runId"] == remote_run)
                worker_process.idle_after(lease["id"])
                require(lease["state"] == "FINISHED" and lease["processedSequence"] == lease["lastSequence"],
                        "The actual Worker did not complete the retained terminal-evidence boundary")
                fresh_person = member(a, "Worker observer", "VIEWER", [project_a])
                fresh_device = device(invitation(a, fresh_person))
                require(fresh_device.call(f"/api/v1/runs/{remote_run}")["run"]["state"] == "SUCCEEDED",
                        "A scoped human device cannot observe the team Worker's actual result")
                worker_credential = json.loads((state / "identity.json").read_text(encoding="utf-8"))["credential"]
                secret_values.append(worker_credential)
                M9.Device(human_origin, certificate, secret_values).call("/api/v1/projects", expected=401,
                    headers={"Cookie": M9.Device.COOKIE + "=" + worker_credential})
                M8.WorkerTransport(worker_origin, certificate).call("poll", {"bootId": str(uuid.uuid4())},
                    fresh_device.cookie.partition("=")[2], expected=401)
                worker_process.stop()
                facts["separateWorker"] = "PASSED"
                facts["actualWorker"] = {"workerId": worker["id"], "runId": remote_run, "leaseId": lease["id"],
                                          "leaseState": lease["state"], "runtimeId": "stub"}
                passed("Actual separate TLS Worker requires same-team binding and retains independent human/Worker credentials")

            def checked_usage(identifier):
                report = usage(identifier)
                expected = team_runs[identifier]
                require(report["runCount"] == len(expected) and {row["runId"] for row in report["rows"]} == set(expected),
                        "Team usage duplicated/reassigned a run or lost a newly admitted run")
                require(historical not in {row["runId"] for row in report["rows"]}, "A prior personal run was retroactively attributed")
                require(report["reportedRunCount"] == 0 and report["notReportedRunCount"] == len(expected)
                        and report["tokenStatus"] == "NOT_REPORTED", "Missing provider usage was presented as reported")
                require(all(report[field] is None for field in ["promptTokens", "completionTokens", "totalTokens"]),
                        "Unknown token use was represented by a zero charge/token claim")
                for row in report["rows"]:
                    require(all(row[field] == expected[row["runId"]][field]
                                for field in ["projectId", "runtimeId", "policyRevision"]),
                            "Run attribution or admission policy revision was rewritten")
                    require(row["state"] in {"SUCCEEDED", "CANCELED"} and row["tokenStatus"] == "NOT_REPORTED"
                            and row["usageEventCount"] == 0 and all(row[field] is None for field in
                                ["promptTokens", "completionTokens", "totalTokens"]), "A stub row invented model usage or lost its outcome")
                return report

            report_a, report_b = checked_usage(a), checked_usage(b)
            paged = usage(a, limit=1)
            require(len(paged["rows"]) == 1 and paged["runCount"] == report_a["runCount"],
                    "Usage pagination changed the cohort total")
            cutoff = report_a["rows"][0]
            require(cutoff["runId"] not in {row["runId"] for row in usage(a, end_time=cutoff["createdAt"])["rows"]},
                    "Usage to boundary was not exclusive")
            require(cutoff["runId"] in {row["runId"] for row in usage(a, start_time=cutoff["createdAt"])["rows"]},
                    "Usage from boundary was not inclusive")
            cli_usage = cli("teams", "usage", a, "--from", cohort_from, "--to", cohort_to)
            require(stable_report(cli_usage) == stable_report(report_a), "Packaged CLI usage differs from the HTTP cohort")
            passed("Stable admission attribution, half-open cohort pagination and explicit unknown usage without duplicate counting")

            before_events = {identifier: M2.all_events(base, identifier)
                             for tracked in team_runs.values() for identifier in tracked}
            before_teams = {identifier: team(identifier) for identifier in [a, b]}
            before_audit = {identifier: call(API + f"/{identifier}/audit") for identifier in [a, b]}
            for identifier, rows in before_audit.items():
                require(rows and all(row["teamId"] == identifier for row in rows)
                        and len({row["id"] for row in rows}) == len(rows), "Team audit is absent, duplicated or cross-scoped")
            controller.stop()
            controller, base = start("controller-restarted")
            require(stable_report(checked_usage(a)) == stable_report(report_a)
                    and stable_report(checked_usage(b)) == stable_report(report_b),
                    "Controller restart changed the stable cohort or admitted policy attribution")
            require(all(team(identifier) == before_teams[identifier] for identifier in [a, b]), "Team policy/ownership revision changed on restart")
            require(all(call(API + f"/{identifier}/audit") == before_audit[identifier] for identifier in [a, b]),
                    "Restart rewrote or duplicated team audit history")
            require(all(M2.all_events(base, identifier) == entries for identifier, entries in before_events.items()),
                    "Restart replayed a completed or canceled governed task")
            if not args.resources:
                old_device.call("/api/v1/projects", expected=401)
                operator.call("/api/v1/projects", expected=401)
                replacement_device.call("/api/v1/projects", expected=401)
                anonymous.call("/api/v1/access/pair", {"token": pending_policy_invite["token"]}, expected=401)
                require(fresh_device.call("/api/v1/access/session")["authenticated"], "An unchanged valid team member failed after restart")
            controller.stop()
            for file in task.glob("controller.sqlite*"):
                if file.is_file():
                    stored = file.read_bytes()
                    require(not any(value.encode("utf-8") in stored for value in secret_values),
                            "SQLite retained a raw invitation, session or TLS secret")
            serialized = json.dumps(before_audit, ensure_ascii=False)
            require(not any(value in serialized for value in secret_values), "Team audit disclosed a secret")
            facts["usage"] = {"alphaRuns": report_a["runCount"], "betaRuns": report_b["runCount"],
                              "tokenStatus": report_a["tokenStatus"], "historicalPersonalRunExcluded": True,
                              "duplicateRunCount": 0, "attributionSurvivesRestart": True}
            facts["auditEntries"] = {identifier: len(rows) for identifier, rows in before_audit.items()}
            passed("Graceful restart preserves policy, attribution, audit and revocation without replay or stored raw credentials")
        finally:
            for worker_process in reversed(workers):
                worker_process.stop()
            for controller in reversed(servers):
                controller.stop()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--resources", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--startup-timeout", type=float, default=60)
    args = parser.parse_args()
    version = check_versions()["version"]
    args.java = str(Path(shutil.which(args.java) or args.java).resolve())
    jars = {name: ROOT / f"execvori-{name}/target/execvori-{name}-{version}.jar" for name in ["server", "cli"]}
    if args.resources:
        args.resources = args.resources.resolve()
        args.java = str(args.resources / ("runtime/bin/java.exe" if os.name == "nt" else "runtime/bin/java"))
        jars = {name: args.resources / f"{name}/execvori-{name}.jar" for name in ["server", "cli"]}
    evidence = (args.output or ROOT / "target" / ("m12-desktop-smoke" if args.resources else "m12-smoke")).resolve()
    require(not evidence.exists() or not any(evidence.iterdir()), "Use a fresh M12 evidence directory")
    evidence.mkdir(parents=True, exist_ok=True)
    secret_values = []
    result = {"status": "FAILED", "kind": "packaged-team-governance", "version": version, "platform": sys.platform,
              "realProviderCalled": False, "paymentProcessorCalled": False, "cloudProvisioned": False,
              "bundledRuntime": bool(args.resources), "checks": [], "facts": {}}
    try:
        exercise(args, jars, evidence, result["checks"], result["facts"], secret_values)
        for log in evidence.glob("*.log"):
            content = log.read_text(encoding="utf-8", errors="replace")
            require(not any(value in content for value in secret_values), "A temporary M12 secret appeared in a process log")
        result["status"] = "PASSED"
    except Exception as error:
        message = str(error)
        for value in secret_values:
            message = message.replace(value, "[redacted]")
        result["error"] = message
        print("FAIL M12 packaged gate: " + message, file=sys.stderr, flush=True)
    (evidence / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if result["status"] == "PASSED":
        print(f"M12 smoke passed ({len(result['checks'])} groups); live providers, payments and hosted provisioning remain separate.", flush=True)
    return 0 if result["status"] == "PASSED" else 1


if __name__ == "__main__":
    sys.exit(main())

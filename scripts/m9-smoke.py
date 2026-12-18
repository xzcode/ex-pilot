#!/usr/bin/env python3
"""M9 packaged HTTPS human supervision with separate device sessions and synthetic work.

The existing Codex protocol fixture is a controlled subprocess, not a live provider.
Its approved file change and retained artifacts exercise actual controller behavior.
"""

import argparse
from collections import deque
from contextlib import contextmanager
import hashlib
from http.cookies import SimpleCookie
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import ssl
import sys
import tempfile
import threading
import time
import traceback
import uuid
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPSHandler, HTTPRedirectHandler, ProxyHandler, Request, build_opener


ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("execvori_m8_smoke", ROOT / "scripts" / "m8-smoke.py")
M8 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M8)
M2, M1 = M8.M2, M8.M1
require, successful = M1.require, M1.successful


def exception_trace(error):
    # Source lines, locals and exception messages can contain credentials or request data.
    return {"exceptionType": type(error).__module__ + "." + type(error).__name__,
            "traceback": [{"file": Path(frame.filename).name, "line": frame.lineno,
                           "function": frame.name} for frame in traceback.extract_tb(error.__traceback__)]}


class RequestDiagnostics:
    def __init__(self):
        self.stage = "TLS and controller setup"
        self.requests = deque(maxlen=24)

    @contextmanager
    def request(self, surface, method, path):
        # Retain the route shape only: no host, query, fragment, request headers or body.
        route = re.sub(r"(?i)\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\b", "{id}", urlsplit(path).path)
        entry = {"stage": self.stage, "surface": surface, "method": method, "path": route}
        self.requests.append(entry)
        started = time.monotonic()
        try:
            yield
            entry["completed"] = True
        except Exception as error:
            entry.update(completed=False, **exception_trace(error))
            error.m9_request = entry
            raise
        finally:
            entry["elapsedMs"] = round((time.monotonic() - started) * 1000, 3)


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Device:
    """HTTP test peer emulating browser headers; actual UI acceptance is separate."""
    COOKIE = "__Host-Execvori-Session"

    def __init__(self, origin, certificate, secret_values, diagnostics=None):
        self.origin, self.secret_values = origin, secret_values
        self.diagnostics = diagnostics
        self.cookie, self.csrf, self.identity = None, None, None
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_verify_locations(cadata=ssl.DER_cert_to_PEM_cert(certificate))
        self.opener = build_opener(ProxyHandler({}), HTTPSHandler(context=context), NoRedirect())

    def headers(self, mutation=False, accept="application/json"):
        values = {"Accept": accept, "Sec-Fetch-Site": "same-origin", "Sec-Fetch-Mode": "cors",
                  "Sec-Fetch-Dest": "empty"}
        if self.cookie:
            values["Cookie"] = self.cookie
        if mutation:
            values.update({"Origin": self.origin, "Content-Type": "application/json", "X-Execvori-Remote": "1"})
            if self.csrf:
                values["X-Execvori-CSRF"] = self.csrf
        return values

    def call(self, path, body=None, *, expected=200, headers=None, method=None, text=False):
        if self.diagnostics is None:
            return self._call(path, body, expected=expected, headers=headers, method=method, text=text)
        with self.diagnostics.request("human HTTPS", method or ("POST" if body is not None else "GET"), path):
            return self._call(path, body, expected=expected, headers=headers, method=method, text=text)

    def _call(self, path, body=None, *, expected=200, headers=None, method=None, text=False):
        verb = method or ("POST" if body is not None else "GET")
        values = self.headers(verb == "POST", "text/plain" if text else "application/json")
        for key, value in (headers or {}).items():
            if value is None:
                values.pop(key, None)
            else:
                values[key] = value
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
        req = Request(self.origin + path, data=data, headers=values, method=verb)
        try:
            response = self.opener.open(req, timeout=12)
        except HTTPError as failure:
            response = failure
        with response:
            raw = response.read(2_097_153)
            require(len(raw) <= 2_097_152, "Remote response exceeded the fixture byte budget")
            require(response.status == expected, f"Human HTTPS {verb} {path}: {response.status}, expected {expected}")
            require("no-store" in response.headers.get("Cache-Control", ""), "Remote response was cacheable")
            require(response.headers.get("X-Content-Type-Options") == "nosniff", "Remote nosniff header is absent")
            if not text and 200 <= response.status < 300:
                require("application/json" in response.headers.get("Content-Type", ""), "Remote JSON response type differs")
            result = raw.decode("utf-8") if text else json.loads(raw) if raw else None
            if path == "/api/v1/access/pair" and response.status == 200:
                cookies = SimpleCookie()
                cookies.load(response.headers.get("Set-Cookie", ""))
                require(self.COOKIE in cookies, "Pairing did not set the host-only session cookie")
                cookie = cookies[self.COOKIE]
                require(cookie["secure"] and cookie["httponly"] and cookie["samesite"].lower() == "strict"
                        and cookie["path"] == "/" and not cookie["domain"], "Session cookie protections differ")
                require(cookie.value and cookie.value not in raw.decode("utf-8"), "Session credential was exposed in JSON")
                self.secret_values.append(cookie.value)
                self.cookie = self.COOKIE + "=" + cookie.value
                self.csrf, self.identity = result["csrfToken"], result["device"]
                self.secret_values.append(self.csrf)
            return result

    def pair(self, invitation):
        return self.call("/api/v1/access/pair", {"token": invitation["token"]})

    def stream(self, run_id, after=0, last_event_id=None, ready=None):
        if self.diagnostics is None:
            return self._stream(run_id, after, last_event_id, ready)
        with self.diagnostics.request("human HTTPS SSE", "GET", f"/api/v1/runs/{run_id}/events/stream"):
            return self._stream(run_id, after, last_event_id, ready)

    def _stream(self, run_id, after=0, last_event_id=None, ready=None):
        values = self.headers(accept="text/event-stream")
        if last_event_id is not None:
            values["Last-Event-ID"] = str(last_event_id)
        request = Request(f"{self.origin}/api/v1/runs/{run_id}/events/stream?after={after}", headers=values)
        result, fields, data = [], {}, []
        deadline = time.monotonic() + 12
        with self.opener.open(request, timeout=12) as response:
            require(response.status == 200 and "text/event-stream" in response.headers.get("Content-Type", ""),
                    "Authenticated SSE did not start")
            while True:
                require(time.monotonic() < deadline, "SSE exceeded its bounded epoch")
                raw = response.readline(1_048_577)
                require(len(raw) <= 1_048_576, "SSE line exceeded its byte limit")
                if ready is not None:
                    ready.set()
                if not raw:
                    break
                line = raw.decode("utf-8").rstrip("\r\n")
                if not line:
                    if data and "id" in fields:
                        event = json.loads("\n".join(data))
                        require(int(fields["id"]) == event["sequence"] and fields["event"] == event["type"],
                                "SSE identity differs from its retained event")
                        result.append(event)
                    fields, data = {}, []
                elif not line.startswith(":"):
                    key, _, value = line.partition(":")
                    value = value[1:] if value.startswith(" ") else value
                    if key == "data":
                        data.append(value)
                    else:
                        fields[key] = value
        return result


def exercise(args, jars, evidence, checks, facts, secret_values, diagnostics=None):
    diagnostics = diagnostics or RequestDiagnostics()
    def passed(label):
        checks.append(label)
        print("PASS M9 " + label, flush=True)

    with tempfile.TemporaryDirectory(prefix="execvori-m9-") as temporary:
        task = Path(temporary).resolve()
        servers, workers = [], []
        password = secrets.token_urlsafe(32)
        secret_values.append(password)
        password_file, key_store, cert_file = task / "tls-password", task / "human.p12", task / "human.der"
        M8.private_file(password_file, password + "\n", java=args.java)
        keytool = Path(args.java).with_name("keytool.exe" if os.name == "nt" else "keytool")
        require(keytool.is_file(), "M9 requires keytool beside the selected JDK 21 executable")
        M2.command([keytool, "-genkeypair", "-alias", "m9-fixture", "-keyalg", "RSA", "-keysize", "2048",
                    "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1,dns:localhost",
                    "-storetype", "PKCS12", "-keystore", key_store, "-storepass:file", password_file, "-noprompt"])
        M8.private_file(key_store, java=args.java)
        M2.command([keytool, "-exportcert", "-alias", "m9-fixture", "-keystore", key_store,
                    "-storepass:file", password_file, "-file", cert_file])
        certificate = cert_file.read_bytes()
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as reservation:
            reservation.bind(("127.0.0.1", 0))
            port = reservation.getsockname()[1]
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as reservation:
            reservation.bind(("127.0.0.1", 0))
            worker_port = reservation.getsockname()[1]
        require(worker_port != port, "The two temporary listener port reservations collided")
        origin = f"https://127.0.0.1:{port}"
        worker_origin = f"https://127.0.0.1:{worker_port}"
        properties = ["--execvori.access.enabled=true", "--execvori.access.address=127.0.0.1",
                      f"--execvori.access.port={port}", f"--execvori.access.origin={origin}",
                      f"--execvori.access.key-store={key_store}",
                      f"--execvori.access.key-store-password-file={password_file}",
                      "--execvori.remote.enabled=true", "--execvori.remote.address=127.0.0.1",
                      f"--execvori.remote.port={worker_port}", f"--execvori.remote.key-store={key_store}",
                      f"--execvori.remote.key-store-password-file={password_file}",
                      "--execvori.codex.enabled=true", f"--execvori.codex.executable={sys.executable}",
                      f"--execvori.codex.arguments[0]={ROOT / 'scripts' / 'fixtures' / 'codex_app_server.py'}",
                      "--execvori.codex.run-timeout-seconds=60"]

        def start(label):
            server = M2.ConfiguredServer(args.java, jars["server"], task / "state.db", evidence / (label + ".log"),
                                         args.startup_timeout, properties)
            servers.append(server)
            return server, server.start()

        def cli(base, *arguments):
            completed = M2.command([args.java, "-Dfile.encoding=UTF-8", "-jar", jars["cli"],
                                    "--server", base, *arguments])
            return json.loads(completed["stdout"])

        try:
            server, base = start("controller-first")
            diagnostics.stage = "HTTPS identity and anonymous access"
            anonymous = Device(origin, certificate, secret_values, diagnostics)
            require(anonymous.call("/api/v1/access/session") == {"mode": "remote", "authenticated": False},
                    "Unauthenticated mode lookup disclosed additional state")
            anonymous.call("/api/v1/projects", expected=401)
            anonymous.call("/api/v1/projects", expected=403, headers={"Origin": "https://outside.invalid"})
            local = successful(base, "/api/v1/access/session")
            require(local["mode"] == "local", "The loopback console mode changed")
            gateway = cli(base, "access", "gateway")
            require(gateway["enabled"] and gateway["listening"] and gateway["tls"] and gateway["origin"] == origin
                    and gateway["certificateSha256"] == hashlib.sha256(certificate).hexdigest(),
                    "TLS gateway metadata differs from the actual listener identity")
            facts["tls"] = {"certificateSha256": gateway["certificateSha256"], "browserHeadersEmulated": True}
            # Exercise the packaged mapper on a JDK listener before any local pairing operation.
            anonymous.call("/api/v1/access/pair", {"token": secrets.token_urlsafe(32)}, expected=401)
            passed("separate real HTTPS identity, anonymous refusal and unchanged loopback management")

            diagnostics.stage = "project grants and device pairing"
            workspace = task / "granted"
            M2.initialize_repository(workspace, {"fixture-output.txt": "before fixture\n", ".gitignore": "__pycache__/\n"})
            project, session = M2.create_project_session(base, workspace, "Granted synthetic task")
            M2.authorize(base, project, workspace)
            hidden_path = task / "hidden"
            hidden_path.mkdir()
            hidden = successful(base, "/api/v1/projects", {"name": "Unshared project", "workspace": str(hidden_path)})
            hidden_session = successful(base, "/api/v1/sessions", {"projectId": hidden["id"], "runtimeId": "stub"})
            hidden_run = successful(base, "/api/v1/runs", {"sessionId": hidden_session["id"], "prompt": "Unshared approval",
                                                           "scenario": "approval"})["run"]["id"]
            M1.wait_state(base, hidden_run, {"WAITING_APPROVAL"})
            hidden_approval = successful(base, f"/api/v1/runs/{hidden_run}/approvals")[0]

            def invite(name, role):
                value = cli(base, "access", "invite", "--name", name, "--role", role,
                            "--projects", project["id"], "--ttl-seconds", "600", "--session-seconds", "3600")
                secret_values.append(value["token"])
                return value

            viewer_invite, operator_invite = invite("Read-only phone", "viewer"), invite("Review device", "operator")
            viewer = Device(origin, certificate, secret_values, diagnostics)
            operator = Device(origin, certificate, secret_values, diagnostics)
            viewer.pair(viewer_invite)
            operator.pair(operator_invite)
            anonymous.call("/api/v1/access/pair", {"token": viewer_invite["token"]}, expected=401)
            obsolete = invite("Unused device", "viewer")
            cli(base, "access", "revoke-invitation", obsolete["id"])
            anonymous.call("/api/v1/access/pair", {"token": obsolete["token"]}, expected=401)
            public_metadata = json.dumps(cli(base, "access", "invitations")) + json.dumps(cli(base, "access", "devices"))
            require(not any(secret in public_metadata for secret in secret_values), "Local list metadata disclosed a secret")
            require(viewer.identity["role"] == "VIEWER" and operator.identity["role"] == "OPERATOR", "Pairing role changed")
            passed("local CLI explicit grants, protected session cookies and one-use/revocable invitations")

            diagnostics.stage = "project and route isolation"
            require([item["id"] for item in viewer.call("/api/v1/projects")] == [project["id"]], "Project scope leaked")
            require([item["id"] for item in viewer.call("/api/v1/sessions?projectId=" + project["id"])] == [session["id"]],
                    "Granted session was not visible")
            for path in ["/api/v1/sessions?projectId=" + hidden["id"], "/api/v1/sessions/" + hidden_session["id"],
                         "/api/v1/runs?sessionId=" + hidden_session["id"], "/api/v1/runs/" + hidden_run,
                         f"/api/v1/runs/{hidden_run}/events", f"/api/v1/runs/{hidden_run}/approvals",
                         f"/api/v1/runs/{hidden_run}/artifacts"]:
                operator.call(path, expected=404)
            operator.call(f"/api/v1/approvals/{hidden_approval['id']}/decision", {"approved": True}, expected=404)
            operator.call(f"/api/v1/runs/{hidden_run}/cancel", {}, expected=404)
            require(successful(base, f"/api/v1/runs/{hidden_run}/approvals")[0]["status"] == "PENDING",
                    "Cross-project decision changed the hidden approval")
            for path in ["/api/v1/access/devices", "/api/v1/workers", "/api/v1/runtimes/status",
                         "/api/v1/system", "/actuator/health"]:
                operator.call(path, expected=404)
            for path, body in [("/api/v1/projects", {"name": "forbidden", "workspace": str(workspace)}),
                               ("/api/v1/access/invitations", {}), ("/api/v1/runs", {"sessionId": session["id"]}),
                               (f"/api/v1/projects/{project['id']}/execution-guard/reconcile", {"confirmedStopped": True})]:
                operator.call(path, body, expected=404)
            passed("project and direct-ID isolation with an explicit remote route allowlist")

            diagnostics.stage = "approval boundary: start controlled run"
            run_id = M2.start_run(base, session, "[fixture:approval] M9 remote approval of a controlled synthetic file edit.")
            diagnostics.stage = "approval boundary: await pending action"
            M1.wait_state(base, run_id, {"WAITING_APPROVAL"}, timeout=40)
            approval = operator.call(f"/api/v1/runs/{run_id}/approvals")[0]
            diagnostics.stage = "approval boundary: viewer decision refusal"
            viewer.call(f"/api/v1/approvals/{approval['id']}/decision", {"approved": True}, expected=403)
            diagnostics.stage = "approval boundary: viewer cancellation refusal"
            viewer.call(f"/api/v1/runs/{run_id}/cancel", {}, expected=403)
            for label, headers in [("missing CSRF", {"X-Execvori-CSRF": None}),
                                   ("wrong CSRF", {"X-Execvori-CSRF": "wrong"}),
                                   ("foreign origin", {"Origin": "https://outside.invalid"}),
                                   ("cross-site fetch", {"Sec-Fetch-Site": "cross-site"}),
                                   ("missing remote marker", {"X-Execvori-Remote": None})]:
                diagnostics.stage = "approval boundary: " + label
                operator.call(f"/api/v1/approvals/{approval['id']}/decision", {"approved": True}, expected=403, headers=headers)
            diagnostics.stage = "approval boundary: non-boolean decision refusal"
            operator.call(f"/api/v1/approvals/{approval['id']}/decision", {"approved": "true"}, expected=400)
            diagnostics.stage = "approval boundary: rejected requests leave action pending"
            require(successful(base, f"/api/v1/runs/{run_id}/approvals")[0]["status"] == "PENDING",
                    "A rejected remote request changed approval state")
            diagnostics.stage = "approval boundary: exact approved decision"
            operator.call(f"/api/v1/approvals/{approval['id']}/decision", {"approved": True})
            diagnostics.stage = "approval boundary: observe actual file change"
            M1.wait_state(base, run_id, {"SUCCEEDED"}, timeout=40)
            require((workspace / "fixture-output.txt").read_text(encoding="utf-8") == "after simulated fixture\n",
                    "Approved synthetic file operation did not run")
            passed("viewer denial, strict same-origin/CSRF decisions and actual approved fixture file change")

            diagnostics.stage = "durable events and artifacts"
            retained = M2.all_events(base, run_id)
            remote_events = viewer.call(f"/api/v1/runs/{run_id}/events?after=0&limit=100")
            require(remote_events["events"] == retained, "Remote retained events differ from local committed history")
            replay = viewer.stream(run_id, after=1, last_event_id=2)
            require([event["sequence"] for event in replay] == [event["sequence"] for event in retained if event["sequence"] > 2],
                    "Remote SSE did not honor the greatest durable cursor")
            artifacts = viewer.call(f"/api/v1/runs/{run_id}/artifacts")
            require(artifacts, "Synthetic provider produced no retained artifacts")
            for artifact in artifacts:
                content = viewer.call(f"/api/v1/runs/{run_id}/artifacts/{artifact['id']}/content", text=True)
                encoded = content.encode("utf-8")
                require(len(encoded) == artifact["byteCount"] and hashlib.sha256(encoded).hexdigest() == artifact["sha256"],
                        "Remote artifact bytes differ from their retained checksum")
                require(encoded == M2.artifact_content(base, run_id, artifact["id"]), "Remote artifact altered local evidence")
                operator.call(f"/api/v1/runs/{hidden_run}/artifacts/{artifact['id']}/content", expected=404)
            facts["retainedRun"] = {"id": run_id, "events": len(retained), "artifacts": len(artifacts),
                                     "provenance": "controlled Codex protocol fixture; no provider"}
            passed("durable SSE replay, log equality and checksum-verified text artifact access")

            diagnostics.stage = "owned process cancellation"
            cancel_id = M2.start_run(base, session, "[fixture:wait] M9 remote cancellation after owned process startup.")
            started = M2.wait_runtime_started(base, cancel_id)
            operator.call(f"/api/v1/runs/{cancel_id}/cancel", {})
            M1.wait_state(base, cancel_id, {"CANCELED"})
            M2.await_process_exit(int(started["processId"]))
            passed("remote cancellation retains actual owned-process cleanup semantics")

            # Exercise both independent TLS listeners and an actual outbound M8 Worker together.
            diagnostics.stage = "independent Worker supervision"
            worker_workspace, host_home = task / "worker-workspace", task / "worker-host"
            worker_workspace.mkdir()
            host_home.mkdir()
            enrollment = successful(base, "/api/v1/workers/enrollments", {"name": "M9 actual Worker", "ttlSeconds": 600})
            secret_values.append(enrollment["token"])
            token_file, config_file = task / "worker-token", task / "worker.json"
            worker_state = task / "worker-state"
            M8.private_file(token_file, enrollment["token"] + "\n", java=args.java)
            M8.private_file(config_file, json.dumps({"controller": worker_origin,
                            "serverCertificateSha256": hashlib.sha256(certificate).hexdigest(),
                            "allowLoopbackHttp": False, "stateDirectory": str(worker_state),
                            "enrollmentTokenFile": str(token_file),
                            "workspaces": {"checkout": {"path": str(worker_workspace), "runtimes": ["stub"]}}}), java=args.java)
            worker_process = M8.WorkerProcess(args, jars["server"], host_home, config_file, evidence / "worker.log")
            workers.append(worker_process)
            worker = worker_process.connected(base, "M9 actual Worker")
            successful(base, f"/api/v1/projects/{project['id']}/remote-binding",
                       {"workerId": worker["id"], "workspaceId": "checkout", "runtimeId": "stub"})
            worker_session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "remote"})
            worker_run = successful(base, "/api/v1/runs", {"sessionId": worker_session["id"],
                                                           "prompt": "Observe an actual separate Worker from a human device",
                                                           "scenario": "normal"})["run"]["id"]
            M1.wait_state(base, worker_run, {"SUCCEEDED"})
            lease = next(item for item in successful(base, "/api/v1/worker-leases?workerId=" + worker["id"])
                         if item["runId"] == worker_run)
            worker_process.idle_after(lease["id"])
            require(operator.call(f"/api/v1/runs/{worker_run}")["run"]["state"] == "SUCCEEDED",
                    "Human session did not observe the actual Worker terminal run")
            require(viewer.call(f"/api/v1/runs/{worker_run}/events?after=0&limit=100")["events"] == M2.all_events(base, worker_run),
                    "Human and local Worker run evidence differ")
            worker_credential = json.loads((worker_state / "identity.json").read_text(encoding="utf-8"))["credential"]
            secret_values.append(worker_credential)
            anonymous.call("/api/v1/projects", expected=401,
                           headers={"Cookie": Device.COOKIE + "=" + worker_credential})
            M8.WorkerTransport(worker_origin, certificate).call("poll", {"bootId": str(uuid.uuid4())},
                    operator.cookie.partition("=")[2], expected=401)
            worker_process.stop()
            passed("actual separate Worker supervision over dual TLS listeners with disjoint human and Worker credentials")

            # A live stream is short-lived and re-authorized; revocation also blocks its next request.
            diagnostics.stage = "live stream revocation"
            wait_session = successful(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "stub"})
            wait_id = successful(base, "/api/v1/runs", {"sessionId": wait_session["id"], "prompt": "M9 bounded live stream",
                                                       "scenario": "wait"})["run"]["id"]
            M1.wait_state(base, wait_id, {"RUNNING"})
            ready, finished = threading.Event(), threading.Event()
            failures = []

            def read_live():
                try:
                    viewer.stream(wait_id, ready=ready)
                except Exception as error:
                    failures.append(type(error).__name__)
                finally:
                    finished.set()

            reader = threading.Thread(target=read_live, daemon=True)
            reader.start()
            require(ready.wait(5), "Live SSE did not become readable")
            successful(base, f"/api/v1/access/devices/{viewer.identity['id']}/revoke", {})
            require(finished.wait(8), "Revoked device stream did not close within its bound")
            require(not failures, "Revocation left an incomplete or failing SSE exchange: " + str(failures))
            viewer.call("/api/v1/projects", expected=401)
            require(viewer.call("/api/v1/access/session")["authenticated"] is False, "Revoked session stayed authenticated")
            successful(base, f"/api/v1/runs/{wait_id}/cancel", {})
            M1.wait_state(base, wait_id, {"CANCELED"})
            passed("bounded live-stream completion after device revocation and retained session credential refusal")

            # Restart with the identical reviewed HTTPS origin and private key, preserving the DB.
            diagnostics.stage = "same-database restart"
            successful(base, f"/api/v1/runs/{hidden_run}/cancel", {})
            M1.wait_state(base, hidden_run, {"CANCELED"})
            server.stop(force=True)
            server, base = start("controller-restarted")
            renewed = operator.call("/api/v1/access/session")
            require(renewed["authenticated"] and renewed["device"]["id"] == operator.identity["id"],
                    "Unexpired device session was not recovered from durable state")
            require(renewed["csrfToken"] == operator.csrf, "Restart changed the credential-bound CSRF value")
            require(operator.call(f"/api/v1/runs/{run_id}/events?after=0&limit=100")["events"] == retained,
                    "Controller restart changed completed run history")
            viewer.call("/api/v1/projects", expected=401)
            anonymous.call("/api/v1/access/pair", {"token": viewer_invite["token"]}, expected=401)
            passed("same-database restart retains grants, revocations, one-use tokens and committed history")

            diagnostics.stage = "logout and credential storage"
            retained_cookie = operator.cookie
            operator.call("/api/v1/access/logout", {})
            operator.cookie = retained_cookie
            operator.call("/api/v1/projects", expected=401)
            audit = cli(base, "access", "audit", "--limit", "100")
            audit_text = json.dumps(audit)
            require(audit and not any(secret in audit_text for secret in secret_values), "Audit is empty or contains a secret")
            require(operator.identity["id"] in audit_text, "Device-attributed audit metadata is absent")
            server.stop()
            for database in task.glob("state.db*"):
                if database.is_file():
                    stored = database.read_bytes()
                    require(not any(secret.encode("utf-8") in stored for secret in secret_values),
                            "A raw invitation/session/CSRF secret was retained in SQLite")
            passed("server-side logout, device-attributed audit and hash-only durable credential storage")
        finally:
            for worker in reversed(workers):
                worker.stop()
            for server in reversed(servers):
                server.stop()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=int, default=60)
    args = parser.parse_args()
    args.java = str(Path(shutil.which(args.java) or args.java).resolve())
    evidence = ROOT / "target" / "m9-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    checks, facts, secret_values = [], {}, []
    report = {"kind": "packaged-https-device-supervision", "platform": sys.platform,
              "version": M2.project_version(), "realProvider": False, "passed": checks, "evidence": facts}
    diagnostics = RequestDiagnostics()
    original_request, configured_request = M1.request, M2.request

    def local_request(base_url, path, body=None, method=None, headers=None, timeout=5):
        with diagnostics.request("local HTTP", method or ("POST" if body is not None else "GET"), path):
            return original_request(base_url, path, body, method, headers, timeout)

    # Scope instrumentation to this invocation; imports of Device by other gates retain their behavior.
    M1.request = M2.request = local_request
    try:
        exercise(args, M2.packaged_jars(report["version"]), evidence, checks, facts, secret_values, diagnostics)
        for log in evidence.glob("*.log"):
            content = log.read_text(encoding="utf-8", errors="replace")
            require(not any(secret in content for secret in secret_values), "A temporary human/TLS secret appeared in a process log")
        report["success"] = True
    except Exception as error:
        detail = exception_trace(error)
        request = getattr(error, "m9_request", None)
        if request is not None:
            detail["request"] = request
        message = type(error).__name__ + " during " + diagnostics.stage
        report.update(success=False, error=message, failure=detail)
        print("FAIL M9 packaged gate: " + message, file=sys.stderr, flush=True)
        print(json.dumps(detail, ensure_ascii=False), file=sys.stderr, flush=True)
    finally:
        M1.request, M2.request = original_request, configured_request
        facts["requestDiagnostics"] = {"stage": diagnostics.stage, "recentRequests": list(diagnostics.requests)}
    (evidence / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if report["success"]:
        print(f"M9 packaged gate passed: {len(checks)} groups. Real HTTPS and device sessions; controlled protocol fixture only.", flush=True)
    return 0 if report["success"] else 1


if __name__ == "__main__":
    sys.exit(main())

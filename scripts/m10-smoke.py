#!/usr/bin/env python3
"""Packaged M10 acceptance using real child processes, Git and loopback integration peers.

This does not contact a live CI/deployment provider. A 202 response is request acceptance,
never evidence that a remote workflow passed or a deployment completed.
"""
import argparse
from collections import Counter
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import sys
import tempfile
import threading
import time
import uuid

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("execvori_m9_smoke", ROOT / "scripts" / "m9-smoke.py")
M9 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M9)
M8, M2, M1 = M9.M8, M9.M2, M9.M1
require, successful, request = M1.require, M1.successful, M1.request
API = "/api/v1/engineering"


class IntegrationPeer:
    def __init__(self, token):
        self.received, self.token = [], token
        self.hold_received, self.release = threading.Event(), threading.Event()
        owner = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *args):
                pass

            def do_POST(self):
                size = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(size)
                owner.received.append({"path": self.path, "body": json.loads(body),
                                       "authorized": self.headers.get("Authorization") == "Bearer " + owner.token})
                if self.path == "/hold":
                    owner.hold_received.set()
                    owner.release.wait(45)
                    self.close_connection = True
                    return
                if self.path == "/unknown":
                    self.close_connection = True
                    return
                # Deliberately echo the token: the product must retain only a bounded response digest.
                response = json.dumps({"accepted": True, "echo": owner.token}).encode("utf-8")
                self.send_response(202)
                self.send_header("Content-Length", str(len(response)))
                self.send_header("Content-Type", "application/json")
                self.send_header("Connection", "close")
                self.end_headers()
                self.wfile.write(response)
                self.close_connection = True

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.origin = f"http://127.0.0.1:{self.server.server_port}"

    def close(self):
        self.release.set()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(5)


def exercise(args, jars, evidence, passed, facts, secret_values):
    def check(label):
        passed.append(label)
        print("PASS M10 " + label, flush=True)

    with tempfile.TemporaryDirectory(prefix="execvori-m10-") as temporary:
        task = Path(temporary).resolve()
        workspace, bare, marker = task / "工程 workspace", task / "remote.git", task / "executed.jsonl"
        fixture = (ROOT / "scripts" / "fixtures" / "engineering_command.py").read_text(encoding="utf-8")
        initial = M2.initialize_repository(workspace, {"fixture.py": fixture, "source.txt": "baseline\n"})
        git = lambda *values: M2.git(workspace, *values).strip()
        git("config", "user.name", "Execvori Engineering Fixture")
        git("config", "user.email", "fixture@example.invalid")
        M2.command(["git", "init", "--bare", "--quiet", "--template=", bare])
        (workspace / "source.txt").write_text("approved staged source\n", encoding="utf-8")
        git("add", "source.txt")
        staged_tree = git("write-tree")
        token = secrets.token_urlsafe(32)
        secret_values.append(token)
        previous_token = os.environ.get("EX_ENGINEERING_FIXTURE_TOKEN")
        os.environ["EX_ENGINEERING_FIXTURE_TOKEN"] = token
        peer, servers = IntegrationPeer(token), []
        password = secrets.token_urlsafe(32)
        secret_values.append(password)
        password_file, key_store, certificate_file = task / "password", task / "human.p12", task / "human.der"
        M8.private_file(password_file, password + "\n", java=args.java)
        keytool = Path(args.java).with_name("keytool.exe" if os.name == "nt" else "keytool")
        M2.command([keytool, "-genkeypair", "-alias", "m10", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                    "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1,dns:localhost", "-storetype", "PKCS12",
                    "-keystore", key_store, "-storepass:file", password_file, "-noprompt"])
        M8.private_file(key_store, java=args.java)
        M2.command([keytool, "-exportcert", "-alias", "m10", "-keystore", key_store,
                    "-storepass:file", password_file, "-file", certificate_file])
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            port = reservation.getsockname()[1]
        human_origin = f"https://127.0.0.1:{port}"
        properties = ["--execvori.engineering.enabled=true", "--execvori.access.enabled=true",
                      f"--execvori.access.port={port}", f"--execvori.access.origin={human_origin}",
                      f"--execvori.access.key-store={key_store}", f"--execvori.access.key-store-password-file={password_file}"]

        def setting(profile, field, value):
            properties.append(f"--execvori.engineering.profiles.{profile}.{field}={value}")

        for profile, first_stage in (("checks", "BUILD"), ("failure", "FAIL")):
            setting(profile, "name", profile)
            setting(profile, "kind", "PIPELINE")
            for number, stage in enumerate(("BUILD", "TEST", "REVIEW")):
                setting(profile, f"steps[{number}].stage", stage)
                values = [str(Path(sys.executable).resolve()), "-I", "-X", "utf8", "fixture.py",
                          first_stage if number == 0 else stage, str(marker)]
                for index, value in enumerate(values):
                    setting(profile, f"steps[{number}].argv[{index}]", value)
                setting(profile, f"steps[{number}].timeout-seconds", "20")
                setting(profile, f"steps[{number}].max-output-bytes", "4096")
        git_executable = str(Path(shutil.which("git")).resolve())
        for profile, kind in (("commit", "GIT_COMMIT"), ("push", "GIT_PUSH")):
            setting(profile, "name", profile)
            setting(profile, "kind", kind)
            setting(profile, "git.executable", git_executable)
            setting(profile, "git.timeout-seconds", "20")
            if kind == "GIT_COMMIT":
                setting(profile, "git.message", "M10 approved exact-index fixture commit")
            else:
                setting(profile, "git.remote", str(bare))
                setting(profile, "git.target-ref", "refs/heads/accepted")
                setting(profile, "git.allow-local-remote-test", "true")
        for profile, kind in (("ci", "CI"), ("deploy", "DEPLOY"), ("unknown", "CI"), ("hold", "DEPLOY")):
            setting(profile, "name", profile)
            setting(profile, "kind", kind)
            setting(profile, "http.endpoint", peer.origin + "/" + profile)
            setting(profile, "http.body", '{"source":"${sourceCommit}","evidence":"${evidenceSha256}","target":"fixture"}')
            setting(profile, "http.token-environment", "EX_ENGINEERING_FIXTURE_TOKEN")
            setting(profile, "http.allow-loopback-http-test", "true")
            setting(profile, "http.timeout-seconds", "30")
            setting(profile, "http.max-response-bytes", "4096")

        def start(label):
            server = M2.ConfiguredServer(args.java, jars["server"], task / "engineering.db", evidence / (label + ".log"),
                                         args.startup_timeout, properties)
            servers.append(server)
            return server, server.start()

        def mutate(path, body, *, key=None, expected=200):
            status, result = request(base, API + path, body,
                                     headers={"Idempotency-Key": key or str(uuid.uuid4())}, timeout=45)
            require(status == expected, f"Engineering {path}: {status}, expected {expected}: {result}")
            return result

        def execution(identifier):
            return successful(base, API + "/executions/" + identifier)

        def entries():
            return [json.loads(line) for line in marker.read_text(encoding="utf-8").splitlines()] if marker.exists() else []

        def submit(profile="checks", source=None, key=None, name=None):
            body = {"projectId": project["id"], "profileId": profile, "name": name or profile}
            if source is not None:
                body["sourceExecutionId"] = source["id"]
            return mutate("/executions", body, key=key)

        def approval(item):
            def pending():
                found = successful(base, f"/api/v1/runs/{item['runId']}/approvals")
                return next((row for row in found if row["status"] == "PENDING"), None)
            return M8.wait_for(pending, "Engineering approval did not appear", 30)

        def approve(item):
            decision = approval(item)
            successful(base, f"/api/v1/approvals/{decision['id']}/decision", {"approved": True})
            return decision

        def completed(item, *, stages=1):
            for _ in range(stages):
                approve(item)
            M1.wait_state(base, item["runId"], {"SUCCEEDED"}, timeout=40)
            result = execution(item["id"])
            require(result["state"] == "REVIEW_REQUIRED", "Automatic execution incorrectly accepted its own result")
            report = successful(base, API + f"/executions/{item['id']}/evidence")
            require(report and hashlib.sha256(report["content"].encode()).hexdigest() == report["sha256"],
                    "Retained engineering evidence digest differs")
            require(report["sha256"] == result["evidenceSha256"], "Execution did not bind its retained evidence")
            require(not any(secret in json.dumps(report) for secret in secret_values), "A secret entered engineering evidence")
            return result

        def accepted_pipeline():
            result = completed(submit(), stages=3)
            mutate(f"/executions/{result['id']}/review", {"decision": "ACCEPTED", "expectedRevision": 0,
                   "evidenceSha256": result["evidenceSha256"], "notes": "Inspected exact source and actual fixture outputs."})
            return execution(result["id"])

        try:
            server, base = start("controller-first")
            profiles = successful(base, API + "/profiles")
            require(len(profiles) == 8, "The configured catalog was not exposed exactly")
            project = successful(base, "/api/v1/projects", {"name": "M10 real工程", "workspace": str(workspace)})
            M2.authorize(base, project, workspace)
            require(request(base, "/api/v1/sessions", {"projectId": project["id"], "runtimeId": "engineering"})[0] in {400, 409},
                    "Generic session creation bypassed the engineering plan")
            first = submit(key="pipeline-one")
            require(submit(key="pipeline-one")["id"] == first["id"], "Lost-response lookup created another engineering operation")
            mutate("/executions", {"projectId": project["id"], "profileId": "checks", "name": "changed"}, key="pipeline-one", expected=409)
            require(request(base, "/api/v1/runs", {"sessionId": first["sessionId"], "prompt": "forged", "scenario": "normal"})[0] in {400, 409},
                    "Generic run creation bypassed an engineering-owned session")
            for verb in ("retry", "resume"):
                require(request(base, f"/api/v1/runs/{first['runId']}/{verb}", {"confirmWorkspaceReviewed": True} if verb == "resume" else {})[0] == 409,
                        "Generic recovery bypassed the immutable engineering plan")
            check("immutable catalog, atomic execution ownership and idempotent submission")

            pending = approval(first)
            require(not entries(), "A command ran before its step approval")
            invitation = successful(base, "/api/v1/access/invitations", {"name": "M10 scope probe", "role": "OPERATOR",
                                      "projectIds": [project["id"]], "ttlSeconds": 600, "sessionSeconds": 3600})
            secret_values.append(invitation["token"])
            remote = M9.Device(human_origin, certificate_file.read_bytes(), secret_values)
            remote.pair(invitation)
            remote.call(f"/api/v1/runs/{first['runId']}")
            remote.call(f"/api/v1/approvals/{pending['id']}/decision", {"approved": True}, expected=409)
            remote.call(f"/api/v1/runs/{first['runId']}/cancel", {}, expected=409)
            remote.call(API + "/executions", {"projectId": project["id"]}, expected=404)
            require(not entries(), "Remote human supervision acquired engineering command authority")
            check("real HTTPS M9 operator cannot approve, cancel or submit engineering effects")

            first = completed(first, stages=3)
            require([row["stage"] for row in entries()] == ["BUILD", "TEST", "REVIEW"], "Actual steps ran out of order")
            require(all(row["cwd"] == str(workspace) for row in entries()), "Command workspace identity differed")
            review_body = {"decision": "ACCEPTED", "expectedRevision": 0, "evidenceSha256": first["evidenceSha256"],
                           "notes": "Reviewed staged source and three actual process outputs."}
            review = mutate(f"/executions/{first['id']}/review", review_body)
            mutate(f"/executions/{first['id']}/review", review_body, expected=409)
            first = execution(first["id"])
            require(first["state"] == "ACCEPTED", "Explicit human review was not retained")
            milestone_body = {"projectId": project["id"], "name": "M10 fixture milestone", "description": "Exact staged source passes all three checks."}
            milestone = mutate("/milestones", milestone_body, key="milestone-one")
            require(mutate("/milestones", milestone_body, key="milestone-one")["id"] == milestone["id"], "Milestone creation was not idempotent")
            mutate(f"/milestones/{milestone['id']}/accept", {"executionId": first["id"], "expectedRevision": 0,
                                                            "notes": "Accepted this reviewed execution only."})
            history = successful(base, API + f"/milestones/{milestone['id']}/history")
            require(len(history) == 1 and history[0]["reviewId"] == review["id"], "Milestone did not bind the exact review")
            check("real ordered build/test/review, evidence SHA, append-only review and milestone acceptance")

            for profile in ("push", "ci", "deploy"):
                mutate("/executions", {"projectId": project["id"], "profileId": profile,
                       "name": "Reject dirty source publication", "sourceExecutionId": first["id"]}, expected=400)
            require(not peer.received, "An uncommitted source was published as its old HEAD")

            commit = submit("commit", first)
            approval(commit)
            require(git("rev-parse", "HEAD") == initial, "Git committed before approval")
            completed(commit)
            committed = git("rev-parse", "HEAD")
            require(committed != initial and git("rev-parse", "HEAD^") == initial
                    and git("rev-parse", "HEAD^{tree}") == staged_tree, "Git did not commit exactly the approved index")
            check("real Git commit preserves approved parent and exact staged tree")

            current = accepted_pipeline()
            push = submit("push", current)
            approval(push)
            before_refs = M2.command(["git", "--git-dir", bare, "show-ref"], expected=1)["stdout"]
            require(not before_refs, "Remote fixture had a ref before the approved push")
            completed(push)
            remote_commit = M2.command(["git", "--git-dir", bare, "rev-parse", "refs/heads/accepted"])["stdout"].strip()
            require(remote_commit == committed, "Push changed a different target or source commit")
            facts["git"] = {"initial": initial, "stagedTree": staged_tree, "committed": committed, "pushed": remote_commit}
            check("real exact-SHA push to the configured bare remote ref")

            for profile in ("ci", "deploy"):
                action = submit(profile, current)
                approval(action)
                require(not any(row["path"] == "/" + profile for row in peer.received), "HTTP was sent before approval")
                completed(action)
                received = [row for row in peer.received if row["path"] == "/" + profile]
                require(len(received) == 1 and received[0]["authorized"], "Integration sent zero, duplicate or unauthenticated requests")
                require(received[0]["body"]["source"] == committed
                        and received[0]["body"]["evidence"] == current["evidenceSha256"], "HTTP payload did not bind reviewed source and evidence")
            check("single approved CI/deployment POST with exact source/evidence and credential-free receipt")

            before = len(entries())
            rejected = submit()
            decision = approval(rejected)
            successful(base, f"/api/v1/approvals/{decision['id']}/decision", {"approved": False})
            M1.wait_state(base, rejected["runId"], {"FAILED", "CANCELED"})
            require(len(entries()) == before, "Denied pipeline created command effects")
            failed = submit("failure")
            approve(failed)
            M1.wait_state(base, failed["runId"], {"FAILED"})
            require([row["stage"] for row in entries()[before:]] == ["FAIL"], "Nonzero step released its successors")
            changed = submit()
            approval(changed)
            original = (workspace / "source.txt").read_bytes()
            (workspace / "source.txt").write_bytes(original + b"changed while approval pending\n")
            approve(changed)
            M1.wait_state(base, changed["runId"], {"FAILED"})
            require(len(entries()) == before + 1, "Changed source used an obsolete approval")
            (workspace / "source.txt").write_bytes(original)
            check("approval refusal, failing-step stop and source-change revalidation prevent successor effects")

            unknown = submit("unknown", current)
            approve(unknown)
            M1.wait_state(base, unknown["runId"], {"PAUSED"})
            checkpoint = successful(base, f"/api/v1/runs/{unknown['runId']}/checkpoint")
            require(checkpoint["pendingOperation"] and not checkpoint["recoverable"], "Unknown HTTP outcome lost its intent")
            guard = successful(base, f"/api/v1/projects/{project['id']}/execution-guard")
            require(guard and guard["runId"] == unknown["runId"], "Unknown outcome released workspace ownership")
            require(request(base, f"/api/v1/projects/{project['id']}/execution-guard/reconcile",
                            {"runId": unknown["runId"], "confirmedStopped": True})[0] == 409,
                    "Generic reconciliation bypassed external-target review")
            mutate(f"/executions/{unknown['id']}/reconcile", {"confirmedStopped": True, "confirmedTargetReviewed": False,
                   "notes": "Target not checked yet."}, expected=400)
            mutate(f"/executions/{unknown['id']}/reconcile", {"confirmedStopped": True, "confirmedTargetReviewed": True,
                   "notes": "Fixture received one request; all owned local resources stopped. Result intentionally remains unknown."})
            require(len(successful(base, API + f"/executions/{unknown['id']}/reconciliations")) == 1, "Target review was not retained")
            require(execution(unknown["id"])["runState"] == "PAUSED", "Reconciliation rewrote the uncertain run outcome")
            mutate(f"/executions/{unknown['id']}/cancel", {})
            require(execution(unknown["id"])["runState"] == "CANCELED", "Explicit retirement did not close the reconciled paused attempt")
            require(successful(base, f"/api/v1/runs/{unknown['runId']}/checkpoint")["pendingOperation"],
                    "Explicit retirement erased the historical unknown operation")
            check("lost HTTP response retains intent/guard and requires recorded process plus target review")

            interrupted = submit("hold", current, key="interrupted-action")
            approve(interrupted)
            require(peer.hold_received.wait(15), "Fixture never received the in-flight deployment request")
            server.stop(force=True)
            peer.release.set()
            server, base = start("controller-restarted")
            require(execution(interrupted["id"])["runState"] == "PAUSED", "JVM loss replayed or completed interrupted operation")
            checkpoint = successful(base, f"/api/v1/runs/{interrupted['runId']}/checkpoint")
            require(checkpoint["pendingOperation"] and not checkpoint["recoverable"], "JVM loss discarded uncertain operation evidence")
            require(submit("hold", current, key="interrupted-action")["id"] == interrupted["id"], "Idempotency lookup replayed interrupted action")
            require(Counter(row["path"] for row in peer.received) == Counter({"/ci": 1, "/deploy": 1, "/unknown": 1, "/hold": 1}),
                    "A request was repeated during transport failure or restart")
            require(len(successful(base, API + f"/milestones/{milestone['id']}/history")) == 1, "Restart lost accepted milestone history")
            facts["requests"] = dict(Counter(row["path"] for row in peer.received))
            facts["interruptedRunId"] = interrupted["runId"]
            check("forced JVM loss preserves pending operation and milestone history without retransmission")

            # Exercise the packaged CLI against the same real durable API, not a route-only stub.
            def cli(*arguments):
                return json.loads(M2.command([args.java, "-Dfile.encoding=UTF-8", "-jar", jars["cli"],
                                             "--server", base, *arguments])["stdout"])
            require(cli("engineering", "show", interrupted["id"])["runState"] == "PAUSED", "Packaged CLI lost retained state")
            require(len(cli("engineering", "profiles")) == 8, "Packaged CLI catalog differs")
            require(cli("engineering", "milestone", milestone["id"])["state"] == "ACCEPTED", "Packaged CLI milestone differs")
            server.stop()
            for database in task.glob("engineering.db*"):
                if database.is_file():
                    content = database.read_bytes()
                    require(not any(secret.encode() in content for secret in secret_values), "A raw secret was retained in SQLite")
            check("packaged CLI reads durable engineering state and storage excludes echoed credentials")
        finally:
            for server in reversed(servers):
                server.stop()
            peer.close()
            if previous_token is None:
                os.environ.pop("EX_ENGINEERING_FIXTURE_TOKEN", None)
            else:
                os.environ["EX_ENGINEERING_FIXTURE_TOKEN"] = previous_token


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--startup-timeout", type=int, default=60)
    args = parser.parse_args()
    args.java = str(Path(shutil.which(args.java) or args.java).resolve())
    evidence = ROOT / "target" / "m10-smoke"
    evidence.mkdir(parents=True, exist_ok=True)
    passed, facts, secret_values = [], {}, []
    report = {"kind": "packaged-engineering-automation", "platform": sys.platform, "version": M2.project_version(),
              "liveCiOrDeployment": False, "passed": passed, "evidence": facts}
    try:
        exercise(args, M2.packaged_jars(report["version"]), evidence, passed, facts, secret_values)
        for path in evidence.glob("*.log"):
            content = path.read_text(encoding="utf-8", errors="replace")
            require(not any(secret in content for secret in secret_values), "A fixture credential appeared in server logs")
        report["success"] = True
    except Exception as error:
        message = str(error)
        for secret in secret_values:
            message = message.replace(secret, "[redacted]")
        report.update(success=False, error=message)
        print("FAIL M10 packaged gate: " + message, file=sys.stderr, flush=True)
    (evidence / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if report["success"]:
        print(f"M10 packaged gate passed: {len(passed)} groups. Real processes/Git; controlled HTTP peers, no live CI/deployment.", flush=True)
    return 0 if report["success"] else 1


if __name__ == "__main__":
    sys.exit(main())

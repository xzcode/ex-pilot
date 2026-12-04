#!/usr/bin/env python3
"""Exercise packaged project memory, reviewed input, native plans and bounded correction.

Uses the actual packaged HTTP service, SQLite, owned restarts and a loopback streaming
model fixture. It never contacts a real model provider. Unsupported native platforms
still execute the portable memory/review/receipt/restart groups.
"""
import argparse
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
import os
from pathlib import Path
import secrets
import shutil
import sys
import tempfile
import threading
import time

from product_metadata import check_versions, cli_information, jar_information

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("m15_owned_controller", ROOT / "scripts/m12-smoke.py")
M12 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M12)
M2, M1 = M12.M2, M12.M1
require, request = M1.require, M1.request
API = "/api/v1/harness"


class ModelFixture:
    def __init__(self, credential):
        self.requests, self.errors = [], []
        self.lock = threading.Lock()
        fixture = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                try:
                    require(self.path == "/v1/chat/completions", "Unexpected fixture path")
                    require(self.headers.get("Authorization") == "Bearer " + credential,
                            "Credential did not reach the explicitly configured loopback fixture")
                    count = int(self.headers.get("Content-Length", "0"))
                    require(0 < count <= 1_048_576, "Unbounded native request")
                    body = json.loads(self.rfile.read(count))
                    require(body["stream"] and not body["store"] and body["stream_options"]["include_usage"],
                            "Streaming, no-storage or usage semantics changed")
                    model = body["model"]
                    require(model in {"m15-correct", "m15-repeat", "m15-denied"}, "Unexpected model")
                    with fixture.lock:
                        fixture.requests.append({"body": body, "bytes": count})
                    tools = {item["function"]["name"] for item in body["tools"]}
                    require("update_plan" in tools and "read_file" in tools, "Native planning schema is absent")
                    history = [item for item in body["messages"] if item["role"] == "tool"]
                    previous = history[-1] if history else None
                    previous_id = previous.get("tool_call_id") if previous else None
                    call, answer = None, None
                    if model == "m15-correct":
                        require("cobalt project decision" in json.dumps(body["messages"], ensure_ascii=False),
                                "Explicitly selected project memory did not reach the model")
                        if previous is None:
                            call = ("m15-plan-1", "update_plan", {"revision": 0, "steps": [
                                {"id": "inspect", "title": "Read the local fixture", "status": "IN_PROGRESS"},
                                {"id": "report", "title": "Explain the verified read", "status": "PENDING"}]})
                        elif previous_id == "m15-plan-1":
                            call = ("m15-read-invalid", "read_file", {"path": 42})
                        elif previous_id == "m15-read-invalid":
                            require(json.loads(previous["content"])["error"] is True,
                                    "Pure schema rejection did not reach the model as an error")
                            call = ("m15-read-valid", "read_file", {"path": "sample.txt"})
                        elif previous_id == "m15-read-valid":
                            require(json.loads(previous["content"])["content"] == "cobalt\n",
                                    "Real approved file result is absent")
                            call = ("m15-plan-2", "update_plan", {"revision": 1, "steps": [
                                {"id": "inspect", "title": "Read the local fixture", "status": "COMPLETED"},
                                {"id": "report", "title": "Explain the verified read", "status": "COMPLETED"}]})
                        elif previous_id == "m15-plan-2":
                            answer = "## Verified cobalt\n\nThe selected project note and the actual local file agree."
                        else:
                            raise AssertionError("Unexpected correction sequence: " + str(previous_id))
                    elif model == "m15-repeat":
                        call = ("m15-repeat-" + str(len(history)), "read_file", {"path": 42})
                    else:
                        call = ("m15-denied-" + str(len(history)), "write_file",
                                {"path": "blocked.txt", "content": "must not execute"})
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                    self.send_header("Connection", "close")
                    self.end_headers()

                    def emit(delta, finish=None, usage=None, choices=True):
                        value = {"id": "m15-fixture", "object": "chat.completion.chunk", "model": model,
                                 "choices": [{"index": 0, "delta": delta, "finish_reason": finish}] if choices else []}
                        if usage is not None:
                            value["usage"] = usage
                        self.wfile.write(("data: " + json.dumps(value, ensure_ascii=False) + "\n\n").encode("utf-8"))
                        self.wfile.flush()
                    if call:
                        identifier, name, args = call
                        emit({"role": "assistant", "tool_calls": [{"index": 0, "id": identifier,
                             "type": "function", "function": {"name": name, "arguments": json.dumps(args)}}]}, "tool_calls")
                    else:
                        emit({"role": "assistant", "content": answer[:12]})
                        emit({"content": answer[12:]}, "stop")
                    emit({}, usage={"prompt_tokens": 20, "completion_tokens": 10, "total_tokens": 30}, choices=False)
                    self.wfile.write(b"data: [DONE]\n\n")
                    self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError):
                    pass
                except Exception as error:
                    with fixture.lock:
                        fixture.errors.append(str(error))
                finally:
                    self.close_connection = True

        self.http = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.http.daemon_threads = True
        self.thread = threading.Thread(target=self.http.serve_forever, daemon=True)
        self.thread.start()

    @property
    def endpoint(self):
        return f"http://127.0.0.1:{self.http.server_port}/v1/chat/completions"

    def close(self):
        self.http.shutdown()
        self.http.server_close()
        self.thread.join(timeout=2)


def exercise(args, jars, evidence, checks, facts, secrets_used):
    def passed(label):
        checks.append(label)
        print("PASS M15 " + label, flush=True)

    product = jar_information(jars["server"])
    require(product == cli_information(jars["cli"]), "CLI/server product identity differs")
    require(product["milestone"] == "M17" and product["version"] == "0.17.0-SNAPSHOT", "Wrong package identity")
    if os.environ.get("GITHUB_SHA"):
        require(product["buildRevision"] == os.environ["GITHUB_SHA"], "Package does not identify its actual CI source")
    facts.update(product=product, runtimeMode="BUNDLED" if args.resources else "HOST_JDK",
                 serverSha256=M12.digest(jars["server"]), cliSha256=M12.digest(jars["cli"]), nativeExecution="PENDING")
    credential = "synthetic-m15-" + secrets.token_hex(24)
    secrets_used.append(credential)
    fixture = ModelFixture(credential)
    controllers = []
    with tempfile.TemporaryDirectory(prefix="ex-pilot-m15-") as temporary:
        task = Path(temporary).resolve()
        database, workspace = task / "harness.sqlite", task / "workspace"
        workspace.mkdir()
        (workspace / "sample.txt").write_text("cobalt\n", encoding="utf-8")

        def start(label):
            owner = M12.Server(args, jars["server"], database, evidence / (label + ".log"), [])
            controllers.append(owner)
            return owner, owner.start()

        def call(path, body=None, *, expected=200, key=None):
            status, data = request(base, path, body, headers={} if key is None else {"Idempotency-Key": key}, timeout=30)
            require(status == expected, f"M15 {path}: HTTP {status}, expected {expected}: {data}")
            require(credential not in json.dumps(data, ensure_ascii=False), "API leaked a provider credential")
            return data

        def memory_path(project_id):
            return API + f"/projects/{project_id}/memories"

        def catalog(project_id):
            return call(memory_path(project_id))

        def add(project_id, title, content):
            return call(memory_path(project_id), {"revision": catalog(project_id)["revision"],
                                                "title": title, "content": content})["entry"]

        def review(session, note_ids, prompt):
            return call(API + f"/sessions/{session['id']}/context-preview", {"prompt": prompt, "memoryIds": note_ids})

        def submission(reviewed):
            return {"prompt": reviewed["prompt"], "memoryIds": [m["id"] for m in reviewed["memories"]],
                    "memoryRevision": reviewed["memoryRevision"], "contextSha256": reviewed["contextSha256"]}

        def finish(identifier, wanted="SUCCEEDED"):
            try:
                result = M1.wait_state(base, identifier, {wanted}, timeout=40)
                deadline = time.monotonic() + 10
                while time.monotonic() < deadline:
                    if call(f"/api/v1/projects/{pid}/execution-guard") is None:
                        return result
                    time.sleep(.05)
                raise AssertionError("Terminal fixture retained its workspace guard after cleanup")
            except Exception as failed:
                raise AssertionError(str(failed) + "; fixture=" + str(fixture.errors)
                                     + "; events=" + json.dumps(M2.all_events(base, identifier), ensure_ascii=False)) from failed

        def artifact(events, name):
            found = [entry["payload"] for entry in events if entry["type"] == "ARTIFACT"
                     and entry["payload"]["name"] == name]
            require(found and all(p["provenance"] == "native-harness" and not p["truncated"] for p in found),
                    "Missing complete native harness evidence: " + name)
            value = json.loads(found[-1]["content"])
            require(value["version"] == 1, "Unknown harness evidence version")
            return value

        try:
            controller, base = start("initial")
            info = call("/api/v1/system/info")
            require(info["database"]["schemaVersion"] == 12, "Harness migration was not applied")
            project = call("/api/v1/projects", {"name": "M15 memory fixture", "workspace": str(workspace)})
            other_dir = task / "other"
            other_dir.mkdir()
            other = call("/api/v1/projects", {"name": "Separate project", "workspace": str(other_dir)})
            pid = project["id"]
            require(catalog(pid)["revision"] == 0 and catalog(pid)["total"] == 0, "New project has inherited memory")
            note = add(pid, "Design decision", "Original cobalt project decision.")
            second = add(pid, "Verification rule", "Only report commands actually executed.")
            foreign = add(other["id"], "Private other project", "must not cross the project boundary")
            page = call(memory_path(pid) + "?limit=1&offset=0")
            following = call(memory_path(pid) + "?limit=1&offset=1")
            require(page["total"] == 2 and len(page["entries"]) == 1 and page["entries"][0]["id"] != following["entries"][0]["id"],
                    "Memory pagination is unstable")
            call(memory_path(pid), {"revision": 0, "title": "Stale", "content": "refuse"}, expected=409)
            call(memory_path(pid), {"revision": 2, "title": "Unknown", "content": "refuse", "authority": "admin"}, expected=400)
            require(catalog(pid)["revision"] == 2, "Rejected memory mutation changed revision")
            passed("Schema 12 identity, project-isolated memory CRUD, pagination and strict CAS/field rejection")

            session = call("/api/v1/sessions", {"projectId": pid, "runtimeId": "stub"})
            reviewed = review(session, [note["id"]], "Use the reviewed project choice.")
            require(reviewed["contextSha256"] == hashlib.sha256(reviewed["composedPrompt"].encode()).hexdigest()
                    and reviewed["utf8Bytes"] == len(reviewed["composedPrompt"].encode()), "Review bytes/hash mismatch")
            call(API + f"/sessions/{session['id']}/context-preview", {"prompt": "Cross project", "memoryIds": [foreign["id"]]}, expected=404)
            call(API + f"/sessions/{session['id']}/context-preview", {"prompt": "Duplicate", "memoryIds": [note["id"], note["id"]]}, expected=400)
            call(API + f"/sessions/{session['id']}/runs", {**submission(reviewed), "contextSha256": "0" * 64}, expected=409, key="m15-wrong-context")
            changed = call(memory_path(pid) + f"/{note['id']}", {"revision": 2, "title": note["title"],
                         "content": "Reviewed cobalt project decision."})["entry"]
            call(API + f"/sessions/{session['id']}/runs", submission(reviewed), expected=409, key="m15-stale-context")
            reviewed = review(session, [changed["id"]], "Use the reviewed project choice.")
            body = submission(reviewed)
            passed("Exact reviewed UTF-8 context identity, foreign/duplicate selection refusal and stale-review rejection")

            created = call(API + f"/sessions/{session['id']}/runs", body, key="m15-frozen-start")
            rid = created["run"]["run"]["id"]
            require(created["context"]["runId"] == rid
                    and all(created["context"].get(field) == value for field, value in reviewed.items()),
                    "Submission did not return the complete reviewed context for its run")
            # These sequential HTTP checks establish the returned and persisted receipt and
            # exactly one session run. Storage JUnit tests exercise atomic transaction rollback.
            receipt = call(API + f"/runs/{rid}/context")
            require(receipt == created["context"], "Persisted frozen receipt differs from the submission response")

            def require_single_reviewed_run():
                attempts = call(f"/api/v1/runs?sessionId={session['id']}&limit=2")
                require([attempt["run"]["id"] for attempt in attempts] == [rid],
                        "Reviewed submissions created an unexpected extra session run")

            require_single_reviewed_run()
            finish(rid)
            call(memory_path(pid) + f"/{changed['id']}/delete", {"revision": catalog(pid)["revision"]})
            replay = call(API + f"/sessions/{session['id']}/runs", body, key="m15-frozen-start")
            require(replay["run"]["run"]["id"] == rid and replay["context"] == receipt, "Deleted memory invalidated a committed receipt")
            call(API + f"/sessions/{session['id']}/runs", {**body, "prompt": "Changed task"}, expected=409, key="m15-frozen-start")
            require_single_reviewed_run()
            require(call(API + f"/runs/{rid}/context") == receipt, "Memory deletion rewrote historical context")
            before = M2.all_events(base, rid)
            native_note = add(pid, "Current decision", "Retain the cobalt project decision.")
            passed("Matching submitted/persisted context, immutable deleted-note snapshot and same-key replay to exactly one run")

            saved_catalog = catalog(pid)
            controller.stop()
            controller, base = start("restarted")
            require(catalog(pid) == saved_catalog and M2.all_events(base, rid) == before, "Restart changed memory or committed events")
            replay = call(API + f"/sessions/{session['id']}/runs", body, key="m15-frozen-start")
            require(replay["run"]["run"]["id"] == rid and replay["context"] == receipt, "Restart lost durable submission/context receipt")
            require_single_reviewed_run()
            require(not fixture.requests, "Portable context work unexpectedly contacted a model")
            facts.update(memoryRevision=saved_catalog["revision"], frozenContextSha256=receipt["contextSha256"],
                         retainedDeletedNote=True, duplicateSubmissions=0)
            passed("Project memories, frozen context and idempotency survive a controlled JVM restart")

            def save_workbench(kind, values):
                state = call("/api/v1/workbench")
                return call("/api/v1/workbench/" + kind, {"expectedRevision": state["revision"], **values})

            provider = save_workbench("providers", {"name": "M15 synthetic model", "kind": "native-api", "enabled": True,
                "endpoint": fixture.endpoint, "allowLoopbackHttp": True, "apiKeyEnvironment": "", "apiKey": credential,
                "runTimeoutSeconds": 45})["providers"][0]
            profiles = {}
            for name, policy in [("m15-correct", "AUTO_READ"), ("m15-repeat", "AUTO_READ"), ("m15-denied", "READ_ONLY")]:
                state = save_workbench("models", {"providerId": provider["id"], "name": name, "model": name,
                    "maxTurns": 8, "maxToolCalls": 8, "maxReportedTokens": 2000, "maxCompletionTokens": 128,
                    "requestTimeoutSeconds": 10})
                model = next(item for item in state["models"] if item["name"] == name)
                state = save_workbench("templates", {"name": name, "modelId": model["id"], "instructions": "",
                    "approvalPolicy": policy})
                profiles[name] = next(item for item in state["templates"] if item["name"] == name)["runtimeId"]
            M2.authorize(base, project, workspace)
            available = next(item for item in call("/api/v1/runtimes/status") if item["id"] == profiles["m15-correct"])
            if not available["available"]:
                require(not sys.platform.startswith("linux") and "POSIX" in available["message"], "Unexpected native unavailability")
                facts.update(nativeExecution="NOT_RUN_UNSUPPORTED_SECURE_DIRECTORY", nativeUnavailableReason=available["message"], modelRequests=0)
                print("NOT_RUN M15 native execution: platform secure-directory profile unavailable", flush=True)
                return

            def native_start(name, key):
                owner = call("/api/v1/sessions", {"projectId": pid, "runtimeId": profiles[name]})
                context = review(owner, [native_note["id"]], "Inspect sample.txt and explain the project decision.")
                submitted = submission(context)
                attempt = call(API + f"/sessions/{owner['id']}/runs", submitted, key=key)
                return owner, submitted, attempt["run"]["run"]["id"]

            owner, native_body, native_id = native_start("m15-correct", "m15-correct-start")
            finish(native_id)
            native_events = M2.all_events(base, native_id)
            plan = artifact(native_events, "native-task-plan.json")
            correction = artifact(native_events, "native-correction.json")
            require(plan["modelReported"] is True and plan["revision"] == 2 and all(s["status"] == "COMPLETED" for s in plan["steps"]), "Plan was not durably updated")
            require(correction["attempts"] == 1 and correction["maxAttempts"] == 3 and not correction["stopped"], "Schema correction exceeded its expected scope")
            approvals = call(f"/api/v1/runs/{native_id}/approvals")
            require(len(approvals) == 1 and approvals[0]["status"] == "APPROVED", "Plan/schema handling bypassed or duplicated a file approval")
            require((workspace / "sample.txt").read_text() == "cobalt\n", "Read-only fixture unexpectedly changed data")
            passed("Actual native plan, unexecuted schema-error feedback, fresh corrected read and durable per-call approval")

            budgets = [json.loads(e["payload"]["content"]) for e in native_events if e["type"] == "ARTIFACT"
                       and e["payload"]["name"] == "native-context-budget.json"]
            sent = [entry for entry in fixture.requests if entry["body"]["model"] == "m15-correct"]
            require(len(sent) == 5 and len(budgets) == len(sent), "Every actual model request must have budget evidence")
            require(all(b["requestBytes"] == r["bytes"] and b["requestBytes"] <= b["maxContextBytes"]
                        and b["requestBytes"] <= b["maxRequestBytes"] for b, r in zip(budgets, sent)), "Context evidence differs from actual encoded requests")
            usage = call(f"/api/v1/workbench/runs/{native_id}/usage")
            require(usage["modelCalls"] == 5 and usage["totalTokens"] == 150, "Corrected calls lost accounting or summed cumulative usage")
            passed("Exact encoded request budgets, reported incremental usage and complete immutable run context")

            _, _, repeated_id = native_start("m15-repeat", "m15-repeat-start")
            finish(repeated_id, "FAILED")
            repeated = artifact(M2.all_events(base, repeated_id), "native-correction.json")
            require(repeated["stopped"] and repeated["attempts"] <= 3, "Repeated identical failure did not stop")
            require(len([r for r in fixture.requests if r["body"]["model"] == "m15-repeat"]) == 2
                    and call(f"/api/v1/runs/{repeated_id}/approvals") == [], "Invalid arguments caused effects or repeated model work")
            passed("Repeated identical confirmed failure stops without an unbounded model loop or file effect")

            _, _, denied_id = native_start("m15-denied", "m15-denied-start")
            finish(denied_id, "FAILED")
            denied = call(f"/api/v1/runs/{denied_id}/approvals")
            require(len(denied) == 1 and denied[0]["status"] == "DENIED" and not (workspace / "blocked.txt").exists(),
                    "Automatic correction replayed a denied operation")
            passed("Read-only denial remains final for the request and cannot be bypassed by correction")

            total_requests = len(fixture.requests)
            native_receipt = call(API + f"/runs/{native_id}/context")
            controller.stop()
            controller, base = start("native-evidence-restarted")
            replay = call(API + f"/sessions/{owner['id']}/runs", native_body, key="m15-correct-start")
            require(replay["run"]["run"]["id"] == native_id and replay["context"] == native_receipt,
                    "Native task replay changed the frozen receipt")
            require(M2.all_events(base, native_id) == native_events and len(fixture.requests) == total_requests,
                    "Restart lost native plan/correction evidence or replayed provider work")
            facts.update(nativeExecution="PASSED", modelRequests=total_requests, correctedModelRequests=5,
                         correctedTokenIncrements=150, planRevision=2, correctionAttempts=1, duplicateModelRequests=0)
            passed("Native plan/correction/context evidence and exact submission survive restart without model replay")
            require(not fixture.errors, "Loopback fixture errors: " + str(fixture.errors))
        finally:
            for owner in reversed(controllers):
                owner.stop()
            fixture.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--resources", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--startup-timeout", type=float, default=60)
    args = parser.parse_args()
    version = check_versions()["version"]
    args.java = str(Path(shutil.which(args.java) or args.java).resolve())
    jars = {kind: ROOT / f"execvori-{kind}/target/execvori-{kind}-{version}.jar" for kind in ["server", "cli"]}
    if args.resources:
        args.resources = args.resources.resolve()
        args.java = str(args.resources / ("runtime/bin/java.exe" if os.name == "nt" else "runtime/bin/java"))
        jars = {kind: args.resources / f"{kind}/execvori-{kind}.jar" for kind in ["server", "cli"]}
    evidence = (args.output or ROOT / "target" / ("m15-desktop-smoke" if args.resources else "m15-smoke")).resolve()
    require(not evidence.exists() or not any(evidence.iterdir()), "Use a fresh M15 evidence directory")
    evidence.mkdir(parents=True, exist_ok=True)
    secrets_used = []
    result = {"status": "FAILED", "kind": "packaged-harness-enhancement", "version": version, "platform": sys.platform,
              "realProviderCalled": False, "bundledRuntime": bool(args.resources), "checks": [], "facts": {}}
    try:
        exercise(args, jars, evidence, result["checks"], result["facts"], secrets_used)
        for log in evidence.glob("*.log"):
            require(not any(secret in log.read_text(encoding="utf-8", errors="replace") for secret in secrets_used),
                    "A credential appeared in a process log")
        result["status"] = "PASSED"
    except Exception as error:
        message = str(error)
        for secret in secrets_used:
            message = message.replace(secret, "[redacted]")
        result["error"] = message
        print("FAIL M15 packaged gate: " + message, file=sys.stderr, flush=True)
    (evidence / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if result["status"] == "PASSED":
        print(f"M15 packaged smoke passed ({len(result['checks'])} groups); native coverage is explicit in result.json.", flush=True)
    return 0 if result["status"] == "PASSED" else 1


if __name__ == "__main__":
    sys.exit(main())

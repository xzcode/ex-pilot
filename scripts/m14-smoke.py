#!/usr/bin/env python3
"""Exercise the packaged M14 workbench with private settings and a local synthetic model.

Runs the real server/CLI JAR metadata, HTTP configuration API, encrypted persistence,
revision conflicts, immutable profiles, native policies, follow-up/model switching and
reported usage. No external provider, account, package registry or pricing service is used.
"""

import argparse
from decimal import Decimal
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
SPEC = importlib.util.spec_from_file_location("m14_owned_controller", ROOT / "scripts/m12-smoke.py")
M12 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(M12)
M2, M1 = M12.M2, M12.M1
require, request = M1.require, M1.request
API = "/api/v1/workbench"


class LocalModel:
    """Inspect the actual native request and return bounded deterministic streaming replies."""

    def __init__(self, credential):
        self.requests, self.errors = [], []
        self.lock = threading.Lock()
        fixture = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                try:
                    require(self.path == "/v1/chat/completions", "Unexpected fixture destination")
                    require(self.headers.get("Authorization") == "Bearer " + credential,
                            "Stored credential did not reach only the configured fixture")
                    length = int(self.headers.get("Content-Length", "0"))
                    require(0 < length <= 1_048_576, "Model request exceeded its byte bound")
                    body = json.loads(self.rfile.read(length))
                    require(body["stream"] is True and body["store"] is False
                            and body["stream_options"]["include_usage"] is True,
                            "Model request lost streaming, no-storage or usage semantics")
                    model = body["model"]
                    require(model in {"m14-first", "m14-second", "m14-readonly", "m14-manual"},
                            "Unexpected configured model")
                    with fixture.lock:
                        fixture.requests.append(body)
                    tool_result = next((item for item in reversed(body["messages"])
                                        if item["role"] == "tool"), None)
                    call, answer = None, ""
                    if model == "m14-first" and tool_result is None:
                        call = {"name": "read_file", "arguments": json.dumps({"path": "sample.txt"})}
                    elif model == "m14-first":
                        require(json.loads(tool_result["content"])["content"] == "sapphire\n",
                                "Actual native read result did not return to the model")
                        answer = "## Sapphire decision\n\nThe saved choice is **sapphire**.\n\n```python\nprint('sapphire')\n```"
                        answer += "\n\nReviewed fixture context: " + "sapphire detail; " * 1200
                    elif model == "m14-second":
                        sent = json.dumps(body["messages"], ensure_ascii=False)
                        require(any(item["role"] == "user" and len(item["content"]) > 16384 for item in body["messages"]),
                                "The switched model did not receive context beyond the former single-prompt bound")
                        require(all(text in sent for text in ["Remember the sapphire choice", "Sapphire decision",
                                                               "Add the settings panel"]),
                                "Switched model did not receive prior user, assistant and new user content")
                        answer = "The settings panel preserves the sapphire decision."
                    elif tool_result is None:
                        call = {"name": "write_file", "arguments": json.dumps({"path": "forbidden.txt", "content": "not allowed"})}
                    else:
                        require("denied" in tool_result["content"].lower(), "Denied write did not reach the model as a refusal")
                        answer = "The requested write was declined."
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                    self.send_header("Connection", "close")
                    self.end_headers()

                    def emit(delta, finish=None, usage=None, choices=True):
                        value = {"id": "m14-fixture", "object": "chat.completion.chunk", "model": model,
                                 "choices": [{"index": 0, "delta": delta, "finish_reason": finish}] if choices else []}
                        if usage is not None:
                            value["usage"] = usage
                        self.wfile.write(("data: " + json.dumps(value, ensure_ascii=False) + "\n\n").encode("utf-8"))
                        self.wfile.flush()

                    if call:
                        emit({"role": "assistant", "tool_calls": [
                            {"index": 0, "id": "m14-tool", "type": "function", "function": call}]}, "tool_calls")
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


def exercise(args, jars, evidence, checks, facts, secret_values):
    def passed(label):
        checks.append(label)
        print("PASS M14 " + label, flush=True)

    product = jar_information(jars["server"])
    require(cli_information(jars["cli"]) == product, "Packaged server and CLI metadata differ")
    require(product["milestone"] == "M16" and product["version"] == "0.16.0-SNAPSHOT", "Wrong current package identity for the M14 regression gate")
    if os.environ.get("GITHUB_SHA"):
        require(product["buildRevision"] == os.environ["GITHUB_SHA"], "Packages do not identify the actual CI checkout")
    facts.update(product=product, runtimeMode="BUNDLED" if args.resources else "HOST_JDK",
                 serverSha256=M12.digest(jars["server"]), cliSha256=M12.digest(jars["cli"]),
                 nativeExecution="PENDING", providerThreadResumed=False)
    credential = "synthetic-m14-" + secrets.token_hex(24)
    secret_values.append(credential)
    model_fixture = LocalModel(credential)
    controllers = []
    with tempfile.TemporaryDirectory(prefix="execvori-m14-") as temporary:
        task = Path(temporary).resolve()
        database = task / "controller.sqlite"
        settings = task / "controller.sqlite.workbench"
        workspace = task / "workspace"
        workspace.mkdir()
        (workspace / "sample.txt").write_text("sapphire\n", encoding="utf-8")

        def start(label):
            owner = M12.Server(args, jars["server"], database, evidence / (label + ".log"), [])
            controllers.append(owner)
            return owner, owner.start()

        def call(path, body=None, *, expected=200, key=None, headers=None):
            request_headers = dict(headers or {})
            if key is not None:
                request_headers["Idempotency-Key"] = key
            status, result = request(base, path, body, headers=request_headers, timeout=25)
            require(status == expected, f"M14 {path}: HTTP {status}, expected {expected}: {result}")
            require(credential not in json.dumps(result, ensure_ascii=False), "Public API disclosed the stored credential")
            return result

        def snapshot():
            return call(API)

        def save(kind, body, expected=200):
            return call(API + "/" + kind, {"expectedRevision": snapshot()["revision"], **body}, expected=expected)

        def model(name, *, price=2):
            result = save("models", {"providerId": provider["id"], "name": name, "model": name,
                                     "maxTurns": 4, "maxToolCalls": 4, "maxReportedTokens": 1000,
                                     "maxCompletionTokens": 128, "requestTimeoutSeconds": 10,
                                     "inputPricePerMillion": price, "outputPricePerMillion": price * 2, "currency": "USD"})
            return next(row for row in result["models"] if row["name"] == name)

        def template(label, selected, policy):
            result = save("templates", {"name": label, "modelId": selected["id"], "instructions": "Preserve the user's design decisions.",
                                        "approvalPolicy": policy})
            return next(row for row in result["templates"] if row["name"] == label)

        def run(runtime_id, prompt):
            session = call("/api/v1/sessions", {"projectId": project["id"], "runtimeId": runtime_id})
            value = call("/api/v1/runs", {"sessionId": session["id"], "prompt": prompt, "scenario": "normal"})
            return session, value["run"]["id"]

        def finished(identifier):
            try:
                M1.wait_state(base, identifier, {"SUCCEEDED"}, timeout=30)
            except Exception as failed:
                detail = {"modelErrors": model_fixture.errors, "events": M2.all_events(base, identifier)}
                raise AssertionError(str(failed) + "; actual evidence=" + json.dumps(detail, ensure_ascii=False)) from failed
            deadline = time.monotonic() + 10
            while time.monotonic() < deadline:
                status, result = request(base, API + f"/runs/{identifier}/follow-up-context")
                if status == 200:
                    return result
                require(status == 409, f"Unexpected follow-up readiness failure: {status}: {result}")
                time.sleep(.05)
            raise AssertionError("Completed work retained active ownership after cleanup")

        try:
            controller, base = start("controller-initial")
            info = call("/api/v1/system/info")
            require(info["milestone"] == "M16" and info["database"]["schemaVersion"] == 12, "Product/schema identity differs")
            initial = snapshot()
            require(initial["revision"] == 0 and not initial["providers"] and not initial["profiles"], "New workbench is not empty")
            require({item["kind"] for item in initial["discovery"]} == {"codex", "claude-code", "opencode"}, "CLI discovery is incomplete")
            require(not model_fixture.requests, "Discovery unexpectedly contacted the model")
            provider_input = {"name": "M14 synthetic native", "kind": "native-api", "enabled": True,
                              "endpoint": model_fixture.endpoint, "apiKeyEnvironment": "", "apiKey": credential,
                              "allowLoopbackHttp": True, "runTimeoutSeconds": 30}
            created = save("providers", provider_input)
            provider = created["providers"][0]
            require(provider["hasApiKey"] and created["revision"] == 1, "Stored-key presence/revision missing")
            call(API + "/providers", {"expectedRevision": 0, **provider_input}, expected=409)
            call(API + "/providers", {"expectedRevision": 1, **provider_input, "unexpected": True}, expected=400)
            require(snapshot()["revision"] == 1, "Rejected writes advanced the settings revision")
            passed("Packaged identity, empty discovery, private stored credentials and revision/field rejection")

            first = model("m14-first")
            second = model("m14-second", price=3)
            readonly = model("m14-readonly")
            manual = model("m14-manual")
            auto_template = template("Automatic local reads", first, "AUTO_READ")
            read_template = template("Read-only task", readonly, "READ_ONLY")
            call(API + f"/models/{first['id']}/delete", {"expectedRevision": snapshot()["revision"]}, expected=409)
            call(API + f"/providers/{provider['id']}/delete", {"expectedRevision": snapshot()["revision"]}, expected=409)
            invalid_revision = snapshot()["revision"]
            save("models", {"providerId": provider["id"], "name": "invalid", "model": "invalid", "maxTurns": 0}, expected=400)
            require(snapshot()["revision"] == invalid_revision, "Invalid model altered persisted configuration")
            cli_state = save("providers", {"name": "Disabled CLI", "kind": "codex", "enabled": False})
            cli_provider = next(row for row in cli_state["providers"] if row["kind"] == "codex")
            cli_state = save("models", {"providerId": cli_provider["id"], "name": "CLI default", "model": ""})
            cli_model = next(row for row in cli_state["models"] if row["providerId"] == cli_provider["id"])
            save("templates", {"name": "Unclassified CLI policy", "modelId": cli_model["id"], "approvalPolicy": "AUTO_READ"}, expected=400)
            call(API + f"/models/{cli_model['id']}/delete", {"expectedRevision": snapshot()["revision"]})
            call(API + f"/providers/{cli_provider['id']}/delete", {"expectedRevision": snapshot()["revision"]})
            passed("Provider/model/template lifecycle, dependency checks, bounded parameters and honest CLI policy support")

            before_restart = snapshot()
            key_before = hashlib.sha256((settings / "settings.key").read_bytes()).hexdigest()
            require(credential.encode() not in (settings / "settings.bin").read_bytes(), "Credential was saved as plaintext")
            if os.name != "nt":
                require(settings.stat().st_mode & 0o077 == 0, "Settings directory is not owner-private")
                require(all(path.stat().st_mode & 0o077 == 0 for path in settings.iterdir()), "A settings file is not owner-private")
            controller.stop()
            controller, base = start("controller-restored")
            restored = snapshot()
            require(all(restored[name] == before_restart[name] for name in ["revision", "providers", "models", "templates", "profiles"]),
                    "Restart changed saved settings or immutable bindings")
            require(hashlib.sha256((settings / "settings.key").read_bytes()).hexdigest() == key_before, "Restart replaced the local encryption key")
            require(not model_fixture.requests, "Saving/restarting settings contacted the model")
            passed("Encrypted owner-private configuration survives an actual owned JVM restart without startup flags")

            project = call("/api/v1/projects", {"name": "M14 actual fixture", "workspace": str(workspace)})
            M2.authorize(base, project, workspace)
            status = next(row for row in call("/api/v1/runtimes/status") if row["id"] == auto_template["runtimeId"])
            if not status["available"]:
                require(not sys.platform.startswith("linux") and "POSIX" in status["message"],
                        "Configured native runtime is unexpectedly unavailable: " + status["message"])
                require(not model_fixture.requests, "Unavailable native profile contacted a model")
                facts["nativeExecution"] = "NOT_RUN_UNSUPPORTED_SECURE_DIRECTORY"
                facts["nativeUnavailableReason"] = status["message"]
                print("NOT_RUN M14 native execution: platform secure-directory profile unavailable", flush=True)
            else:
                first_session, first_run = run(auto_template["runtimeId"], "Remember the sapphire choice")
                context = finished(first_run)
                require(context["characterCount"] > 16384, "Long reviewed conversation was truncated before follow-up")
                approvals = call(f"/api/v1/runs/{first_run}/approvals")
                require(len(approvals) == 1 and approvals[0]["status"] == "APPROVED", "Typed local read lacks its durable approval")
                audit = json.dumps(M2.all_events(base, first_run), ensure_ascii=False)
                require("AUTO_READ" in audit, "Automatic decision did not retain its configured policy")
                usage = call(API + f"/runs/{first_run}/usage")
                require((usage["promptTokens"], usage["completionTokens"], usage["totalTokens"], usage["modelCalls"]) == (40, 20, 60, 2),
                        "Usage increments or observed calls were counted incorrectly")
                require(usage["usageCoverage"] == "complete" and Decimal(usage["estimatedCost"]) == Decimal("0.00016")
                        and usage["averageModelLatencyMillis"] is not None, "Observed timing or frozen-price estimate is missing")
                passed("Actual native streamed model request, stored key injection, audited automatic read and reported usage")

                followup_input = {"runtimeId": second["runtimeId"], "prompt": "Add the settings panel", "contextSha256": context["sha256"]}
                call(API + f"/runs/{first_run}/follow-up", {**followup_input, "contextSha256": "0" * 64}, expected=409, key="m14-wrong-context")
                followup = call(API + f"/runs/{first_run}/follow-up", followup_input, key="m14-followup")
                second_run = followup["attempt"]["run"]["id"]
                finished(second_run)
                require(followup["session"]["id"] != first_session["id"] and not followup["providerThreadResumed"]
                        and followup["mode"] == "reviewed-transcript", "Follow-up falsely claimed private provider thread continuation")
                repeat = call(API + f"/runs/{first_run}/follow-up", followup_input, key="m14-followup")
                require(repeat["attempt"]["run"]["id"] == second_run and len(model_fixture.requests) == 3, "Retry duplicated the model task")
                call(API + f"/runs/{first_run}/follow-up", {**followup_input, "prompt": "Changed task"}, expected=409, key="m14-followup")
                switched_usage = call(API + f"/runs/{second_run}/usage")
                require(switched_usage["model"] == "m14-second" and switched_usage["sourceRunId"] == first_run
                        and switched_usage["contextSha256"] == context["sha256"]
                        and switched_usage["userPrompt"] == "Add the settings panel", "Follow-up lineage/user turn/model were not retained")
                passed("Reviewed conversation reaches the switched model with durable lineage and no duplicate submission")

                _, readonly_run = run(read_template["runtimeId"], "Decline any requested write")
                finished(readonly_run)
                refused = call(f"/api/v1/runs/{readonly_run}/approvals")
                require(len(refused) == 1 and refused[0]["status"] == "DENIED" and not (workspace / "forbidden.txt").exists(),
                        "Read-only policy executed a write or omitted the denial record")
                _, manual_run = run(manual["runtimeId"], "Ask before any requested write")
                M1.wait_state(base, manual_run, {"WAITING_APPROVAL"})
                revision_before_disable = snapshot()["revision"]
                save("providers", {**provider_input, "id": provider["id"], "enabled": False}, expected=409)
                require(snapshot()["revision"] == revision_before_disable, "Busy-provider disable partially committed")
                pending = next(row for row in call(f"/api/v1/runs/{manual_run}/approvals") if row["status"] == "PENDING")
                call(f"/api/v1/approvals/{pending['id']}/decision", {"approved": False})
                finished(manual_run)
                require(not (workspace / "forbidden.txt").exists(), "Manual refusal still allowed a write")
                passed("Read-only denial, default manual review and atomic refusal to disable an unfinished provider")

                before_events = M2.all_events(base, first_run)
                changed = save("models", {"id": first["id"], "providerId": provider["id"], "name": "Edited model", "model": "m14-first",
                                          "inputPricePerMillion": 99, "outputPricePerMillion": 199, "currency": "USD"})
                replacement = next(row for row in changed["models"] if row["id"] == first["id"])
                require(replacement["runtimeId"] != first["runtimeId"], "Model update reused a mutable runtime identity")
                archived = next(row for row in changed["profiles"] if row["runtimeId"] == auto_template["runtimeId"])
                require(not archived["selectable"] and archived["enabled"], "Edited template did not preserve existing sessions")
                call("/api/v1/sessions", {"projectId": project["id"], "runtimeId": archived["runtimeId"]}, expected=409)
                require(call(API + f"/runs/{first_run}/usage")["estimatedCost"] == usage["estimatedCost"], "Editing price changed historical usage")
                controller.stop()
                controller, base = start("controller-history-restored")
                replay = call(API + f"/runs/{first_run}/follow-up", followup_input, key="m14-followup")
                require(replay["attempt"]["run"]["id"] == second_run and len(model_fixture.requests) == 7,
                        "Restart replayed a completed task or lost follow-up idempotency")
                require(M2.all_events(base, first_run) == before_events, "Restart changed durable task evidence")
                require(call(API + f"/runs/{first_run}/usage")["estimatedCost"] == usage["estimatedCost"], "Restart lost frozen prices")
                facts.update(nativeExecution="PASSED", modelRequests=len(model_fixture.requests),
                             tokenIncrementsVerified=60, continuedContextChars=context["characterCount"],
                             sourceRuntimeArchived=True, duplicateModelRequests=0)
                passed("Immutable profile/price history, source evidence and follow-up idempotency survive restart")

            require(not model_fixture.errors, "Local model protocol errors: " + str(model_fixture.errors))
            disabled = save("providers", {**provider_input, "id": provider["id"], "enabled": False, "clearApiKey": True, "apiKey": ""})
            require(not next(row for row in disabled["providers"] if row["id"] == provider["id"])["hasApiKey"],
                    "Explicit key clear did not change the current provider revision")
            require(all(not row["enabled"] for row in disabled["profiles"] if row["providerId"] == provider["id"]),
                    "Disabling provider left an archived runtime executable")
            facts["savedRevision"] = disabled["revision"]
            passed("Explicit current-key removal and provider disable revoke every archived runtime's execution")
            controller.stop()
            for candidate in task.glob("controller.sqlite*"):
                if candidate.is_file():
                    require(credential.encode() not in candidate.read_bytes(), "Database stored raw provider credentials")
        finally:
            for controller in reversed(controllers):
                controller.stop()
            model_fixture.close()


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
    evidence = (args.output or ROOT / "target" / ("m14-desktop-smoke" if args.resources else "m14-smoke")).resolve()
    require(not evidence.exists() or not any(evidence.iterdir()), "Use a fresh M14 evidence directory")
    evidence.mkdir(parents=True, exist_ok=True)
    secret_values = []
    result = {"status": "FAILED", "kind": "packaged-agent-workbench", "version": version, "platform": sys.platform,
              "realProviderCalled": False, "bundledRuntime": bool(args.resources), "checks": [], "facts": {}}
    try:
        exercise(args, jars, evidence, result["checks"], result["facts"], secret_values)
        for log in evidence.glob("*.log"):
            content = log.read_text(encoding="utf-8", errors="replace")
            require(not any(value in content for value in secret_values), "A synthetic credential appeared in a process log")
        result["status"] = "PASSED"
    except Exception as error:
        message = str(error)
        for value in secret_values:
            message = message.replace(value, "[redacted]")
        result["error"] = message
        print("FAIL M14 packaged gate: " + message, file=sys.stderr, flush=True)
    (evidence / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if result["status"] == "PASSED":
        print(f"M14 packaged smoke passed ({len(result['checks'])} groups); native coverage is explicit in result.json.", flush=True)
    return 0 if result["status"] == "PASSED" else 1


if __name__ == "__main__":
    sys.exit(main())

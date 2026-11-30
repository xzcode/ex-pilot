#!/usr/bin/env python3
"""SIMULATION ONLY: deterministic Codex app-server protocol peer for packaged CI tests."""

import json
import os
from pathlib import Path
import sys
import threading
import time


OUTPUT_LOCK = threading.Lock()
PENDING_LOCK = threading.Lock()
PENDING = {}
STOP = threading.Event()
INTERRUPTED = threading.Event()
THREAD_ID = f"fixture-thread-{os.getpid()}"
TURN_ID = "fixture-turn-1"
WORKSPACE = Path.cwd()
WORKER = None
FEATURES = {
    "apps": False, "plugins": False, "remote_plugin": False, "hooks": False,
    "skill_search": False, "skill_mcp_dependency_install": False, "browser_use": False,
    "computer_use": False, "image_generation": False,
}


def send(value):
    with OUTPUT_LOCK:
        sys.stdout.write(json.dumps(value, ensure_ascii=True, separators=(",", ":")) + "\n")
        sys.stdout.flush()


def result(identifier, value):
    send({"id": identifier, "result": value})


def notice(method, **params):
    send({"method": method, "params": {"threadId": THREAD_ID, "turnId": TURN_ID, **params}})


def turn(status, error=None):
    return {"id": TURN_ID, "items": [], "status": status, "error": error}


def finish(status="completed", error=None):
    notice("turn/completed", turn=turn(status, error))


def ask(identifier, method, params):
    # Preserve JSON number/string identity: 53 and "53" are not interchangeable.
    key = (type(identifier).__name__, identifier)
    entry = {"ready": threading.Event(), "response": None}
    with PENDING_LOCK:
        PENDING[key] = entry
    send({"id": identifier, "method": method,
          "params": {"threadId": THREAD_ID, "turnId": TURN_ID, **params}})
    deadline = time.monotonic() + 45
    try:
        while not STOP.is_set() and not INTERRUPTED.is_set():
            if entry["ready"].wait(0.05):
                response = entry["response"]
                if "error" in response:
                    return "decline"
                return response.get("result", {}).get("decision", "decline")
            if time.monotonic() > deadline:
                raise RuntimeError("Fixture approval response timed out or used the wrong typed ID")
        return "cancel"
    finally:
        with PENDING_LOCK:
            PENDING.pop(key, None)


def is_accepted(decision):
    return decision in {"accept", "acceptForSession"}


def message(text):
    item = {"id": "message-1", "type": "agentMessage", "text": "", "phase": "final_answer"}
    notice("item/started", item=item)
    notice("item/agentMessage/delta", itemId=item["id"], delta=text)
    notice("item/completed", item={**item, "text": text})


def run_turn(prompt):
    try:
        notice("turn/started", turn=turn("inProgress"))
        if "[fixture:process-fail]" in prompt:
            os._exit(23)
        if "[fixture:fail]" in prompt:
            finish("failed", {"message": "Simulated provider failure; no AI model was called.",
                              "codexErrorInfo": None, "additionalDetails": None})
            return
        if "[fixture:wait]" in prompt:
            message("SIMULATION: waiting for cancellation; no model or external tool is running.")
            while not STOP.is_set() and not INTERRUPTED.wait(0.05):
                pass
            if not STOP.is_set():
                finish("interrupted")
            return

        command = {"id": "command-1", "type": "commandExecution", "command": "fixture-check",
                   "cwd": str(WORKSPACE), "processId": None, "status": "inProgress",
                   "commandActions": [], "aggregatedOutput": None, "exitCode": None, "durationMs": None}
        notice("item/started", item=command)
        approval = "[fixture:approval]" in prompt or "[fixture:deny]" in prompt
        if "[fixture:command-deny]" in prompt:
            decision = ask(53, "item/commandExecution/requestApproval", {
                "itemId": command["id"], "command": command["command"], "cwd": str(WORKSPACE),
                "commandActions": [], "reason": "SIMULATED command approval must be declined by the strict adapter policy.",
            })
            if not is_accepted(decision):
                notice("item/completed", item={**command, "status": "declined", "aggregatedOutput": "Approval declined.", "exitCode": None})
                finish("interrupted" if decision == "cancel" else "failed", None if decision == "cancel" else {
                    "message": "Simulated command approval was denied.", "codexErrorInfo": None, "additionalDetails": None,
                })
                return
        notice("item/commandExecution/outputDelta", itemId=command["id"], delta="SIMULATED fixture check passed.\n")
        notice("item/completed", item={**command, "status": "completed", "aggregatedOutput": "SIMULATED fixture check passed.\n",
                                       "exitCode": 0, "durationMs": 1})

        patch = "diff --git a/fixture-output.txt b/fixture-output.txt\n--- a/fixture-output.txt\n+++ b/fixture-output.txt\n@@ -1 +1 @@\n-before fixture\n+after simulated fixture\n"
        change = {"id": "file-1", "type": "fileChange", "status": "inProgress", "changes": [
            {"path": str(WORKSPACE / "fixture-output.txt"), "kind": {"type": "update", "move_path": None}, "diff": patch}
        ]}
        notice("item/started", item=change)
        if approval:
            decision = ask("file-approval-53", "item/fileChange/requestApproval", {
                "itemId": change["id"], "reason": "SIMULATED in-workspace file approval with a string request ID.",
            })
            if not is_accepted(decision):
                notice("item/completed", item={**change, "status": "declined"})
                finish("interrupted" if decision == "cancel" else "failed", None if decision == "cancel" else {
                    "message": "Simulated file approval was denied.", "codexErrorInfo": None, "additionalDetails": None,
                })
                return
        if INTERRUPTED.is_set() or STOP.is_set():
            if not STOP.is_set():
                finish("interrupted")
            return
        # This is a controlled fixture edit, not an AI-generated result or a sandbox test.
        (WORKSPACE / "fixture-output.txt").write_text("after simulated fixture\n", encoding="utf-8")
        notice("item/completed", item={**change, "status": "completed"})
        notice("turn/diff/updated", diff=patch)
        message("SIMULATION completed. No AI provider was contacted; this only exercises the app-server protocol.")
        finish()
    except Exception as error:
        finish("failed", {"message": str(error), "codexErrorInfo": None, "additionalDetails": None})


def handle(request):
    global WORKSPACE, WORKER
    if "method" not in request:
        identifier = request.get("id")
        key = (type(identifier).__name__, identifier)
        with PENDING_LOCK:
            pending = PENDING.get(key)
            if pending is not None:
                pending["response"] = request
                pending["ready"].set()
        return
    method, params = request["method"], request.get("params") or {}
    identifier = request.get("id")
    if method == "initialize":
        result(identifier, {"userAgent": "codex-fixture/0.0.0 (SIMULATION)", "platformFamily": "fixture", "platformOs": sys.platform})
    elif method == "initialized":
        return
    elif method == "config/read":
        result(identifier, {"config": {"mcp_servers": {}, "features": FEATURES, "web_search": "disabled",
                                       "skills": {"bundled": {"enabled": False}, "include_instructions": False}},
                            "origins": {}, "layers": None})
    elif method in {"mcpServerStatus/list", "mcpServersStatus/list"}:
        result(identifier, {"data": [], "nextCursor": None})
    elif method == "skills/list":
        result(identifier, {"data": [{"cwd": str(WORKSPACE), "skills": [], "errors": []}]})
    elif method == "thread/start":
        WORKSPACE = Path(params.get("cwd", str(Path.cwd())))
        sandbox = {"type": "workspaceWrite", "writableRoots": [str(WORKSPACE)], "networkAccess": False,
                   "excludeTmpdirEnvVar": True, "excludeSlashTmp": True}
        result(identifier, {"thread": {"id": THREAD_ID, "preview": "SIMULATION", "turns": []},
                            "model": "fixture-model", "modelProvider": "fixture", "cwd": str(WORKSPACE),
                            "approvalPolicy": "on-request", "approvalsReviewer": "user", "sandbox": sandbox,
                            "reasoningEffort": None})
    elif method == "turn/start":
        if WORKER is not None:
            send({"id": identifier, "error": {"code": -32000, "message": "Fixture permits one turn per process"}})
            return
        prompt = "\n".join(item.get("text", "") for item in params.get("input", []) if item.get("type") == "text")
        result(identifier, {"turn": turn("inProgress")})
        WORKER = threading.Thread(target=run_turn, args=(prompt,), daemon=True)
        WORKER.start()
    elif method == "turn/interrupt":
        INTERRUPTED.set()
        result(identifier, {})
    else:
        if "id" in request:
            send({"id": identifier, "error": {"code": -32601, "message": f"Fixture does not implement {method}"}})


def main():
    arguments = sys.argv[1:]
    if "--version" in arguments:
        print("codex-cli 0.0.0-fixture (SIMULATION ONLY)")
        return
    if "login" in arguments and "status" in arguments:
        print("Logged in using ChatGPT (SIMULATED STATUS; no account used)")
        return
    try:
        for raw in sys.stdin.buffer:
            handle(json.loads(raw.decode("utf-8")))
    finally:
        STOP.set()
        INTERRUPTED.set()
        if WORKER is not None:
            WORKER.join(timeout=2)


if __name__ == "__main__":
    main()

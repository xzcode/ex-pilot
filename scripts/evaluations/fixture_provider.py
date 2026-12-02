#!/usr/bin/env python3
"""Controlled protocol peer only. No model, network, account or benchmark-quality claim.

The peer, not the evaluator, proposes and performs a real approved source edit. Deliberately
incorrect/no-op peers test whether independent scoring rejects a false provider success.
"""
import difflib
import importlib.util
import json
import os
from pathlib import Path
import re
import sys


PROVIDER = sys.argv[1]
SOURCE = Path("src/intervals.py")


def audit(phase):
    # Dedicated disposable test evidence, never a production provider configuration.
    path = os.environ.get("EXECVORI_EVALUATION_AUDIT")
    if path:
        with Path(path).open("a", encoding="utf-8") as output:
            output.write(json.dumps({"provider": PROVIDER, "phase": phase, "pid": os.getpid()}) + "\n")


def send(message):
    print(json.dumps(message, ensure_ascii=True, separators=(",", ":")), flush=True)


def read():
    line = sys.stdin.buffer.readline()
    return json.loads(line.decode("utf-8")) if line else None


def scenario(prompt):
    match = re.search(r"\[m11:(repair|false-success|faulty-repair|denied|crash|cancel)\]", prompt)
    if not match:
        raise ValueError("The controlled peer requires a known M11 scenario")
    return match.group(1)


def proposal(mode):
    """A deterministic synthetic edit; it is never presented as a model-generated repair."""
    before = SOURCE.read_text(encoding="utf-8")
    if "start < result[-1][1]" not in before:
        raise ValueError("Controlled peer did not receive the expected defective task seed")
    after = before.replace("start < result[-1][1]", "start <= result[-1][1]")
    if mode != "faulty-repair":
        after = after.replace("result[-1][1] = end", "result[-1][1] = max(result[-1][1], end)")
        after = after.replace("    result = []\n", "    if any(start > end for start, end in intervals):\n"
                              "        raise ValueError('reversed interval')\n    result = []\n")
    return before, after


def codex():
    spec = importlib.util.spec_from_file_location("codex_evaluation_peer", Path(__file__).parents[1] / "fixtures/codex_app_server.py")
    peer = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(peer)

    def run_turn(prompt):
        try:
            mode = scenario(prompt)
            peer.notice("turn/started", turn=peer.turn("inProgress"))
            if mode == "crash":
                os._exit(23)
            if mode == "cancel":
                peer.message("CONTRACT FIXTURE waiting for cancellation; no model was called.")
                while not peer.STOP.is_set() and not peer.INTERRUPTED.wait(0.05):
                    pass
                if not peer.STOP.is_set():
                    peer.finish("interrupted")
                return
            if mode == "false-success":
                peer.message("CONTRACT FIXTURE claims success without changing the source.")
                peer.finish()
                return
            before, after = proposal(mode)
            patch = "diff --git a/src/intervals.py b/src/intervals.py\n" + "".join(difflib.unified_diff(
                before.splitlines(keepends=True), after.splitlines(keepends=True),
                fromfile="a/src/intervals.py", tofile="b/src/intervals.py"))
            change = {"id": "m11-file-1", "type": "fileChange", "status": "inProgress", "changes": [
                {"path": str(SOURCE.resolve()), "kind": {"type": "update", "move_path": None}, "diff": patch}]}
            peer.notice("item/started", item=change)
            decision = peer.ask("m11-file-approval-1", "item/fileChange/requestApproval",
                                {"itemId": change["id"], "reason": "Controlled synthetic task edit, reviewed once."})
            if not peer.is_accepted(decision):
                peer.notice("item/completed", item={**change, "status": "declined"})
                peer.finish("interrupted" if decision == "cancel" else "failed", None if decision == "cancel" else
                            {"message": "Controlled proposal denied", "codexErrorInfo": None, "additionalDetails": None})
                return
            SOURCE.write_text(after, encoding="utf-8", newline="\n")
            peer.notice("item/completed", item={**change, "status": "completed"})
            peer.notice("turn/diff/updated", diff=patch)
            peer.message("CONTRACT FIXTURE completed its approved edit; independent verification is still required.")
            peer.finish()
        except Exception as failure:
            peer.finish("failed", {"message": str(failure), "codexErrorInfo": None, "additionalDetails": None})

    peer.run_turn = run_turn
    peer.main()


def claude_result(session, failed=False):
    send({"type": "result", "subtype": "success", "is_error": failed, "session_id": session})
    while read() is not None:
        pass


def claude():
    initialize = read()
    send({"type": "control_response", "response": {"subtype": "success", "request_id": initialize["request_id"],
          "response": {"hook_on_failure_supported": True, "hooks_applied": True}}})
    prompt = read()
    if prompt is None:
        return
    session = prompt["session_id"]
    mode = scenario(prompt["message"]["content"])
    send({"type": "system", "subtype": "init", "session_id": session, "cwd": str(Path.cwd()),
          "permissionMode": "default", "tools": ["Read", "Edit", "Write", "Grep"], "mcp_servers": []})
    if mode == "crash":
        os._exit(23)
    if mode == "cancel":
        send({"type": "assistant", "session_id": session, "message": {"content": [
            {"type": "text", "text": "CONTRACT FIXTURE waiting for cancellation."}]}})
        while read() is not None:
            pass
        return
    if mode == "false-success":
        send({"type": "assistant", "session_id": session, "message": {"content": [
            {"type": "text", "text": "CONTRACT FIXTURE claims success without an edit."}]}})
        claude_result(session)
        return
    _, after = proposal(mode)
    tool = {"file_path": "src/intervals.py", "content": after}
    send({"type": "control_request", "request_id": "m11-hook", "request": {"subtype": "hook_callback",
          "callback_id": "execvori_workspace_guard", "input": {"hook_event_name": "PreToolUse",
          "tool_name": "Write", "tool_input": tool}}})
    guarded = read()
    if not guarded or guarded["response"]["response"]["hookSpecificOutput"]["permissionDecision"] == "deny":
        claude_result(session, True)
        return
    send({"type": "assistant", "session_id": session, "message": {"content": [
          {"type": "tool_use", "id": "m11-tool", "name": "Write", "input": tool}]}})
    send({"type": "control_request", "request_id": "m11-permission", "request": {"subtype": "can_use_tool",
          "tool_name": "Write", "tool_use_id": "m11-tool", "input": tool}})
    decision = read()
    allowed = bool(decision and decision["response"]["response"].get("behavior") == "allow")
    if allowed:
        SOURCE.write_text(after, encoding="utf-8", newline="\n")
    send({"type": "user", "session_id": session, "message": {"content": [
          {"type": "tool_result", "tool_use_id": "m11-tool", "is_error": not allowed,
           "content": "controlled approved edit" if allowed else "denied"}]}})
    claude_result(session, not allowed)


def opencode_update(update):
    send({"jsonrpc": "2.0", "method": "session/update", "params": {"sessionId": "m11-session", "update": update}})


def opencode():
    while True:
        request = read()
        if request is None:
            return
        method, result = request.get("method"), {}
        if method == "initialize":
            result = {"protocolVersion": 1, "agentInfo": {"name": "OpenCode", "version": "2.4.3"}}
        elif method == "session/new":
            # A protocol fixture acknowledgement, not proof that the real Node guard executed.
            config = json.loads(os.environ["OPENCODE_CONFIG_CONTENT"])
            options = config["plugins"][-1]["options"]
            Path(options["proof"]).write_text(json.dumps({"root": options["root"], "nonce": options["nonce"],
                                                        "guardVersion": 2}), encoding="utf-8")
            result = {"sessionId": "m11-session"}
        elif method == "session/set_config_option":
            result = {"configOptions": [{"id": request["params"]["configId"], "currentValue": request["params"]["value"]}]}
        elif method == "session/prompt":
            mode = scenario("\n".join(piece.get("text", "") for piece in request["params"]["prompt"]))
            if mode == "crash":
                os._exit(23)
            if mode == "cancel":
                opencode_update({"sessionUpdate": "agent_message_chunk", "content": {
                    "type": "text", "text": "CONTRACT FIXTURE waiting for cancellation."}})
                while read() is not None:
                    pass
                return
            if mode == "false-success":
                opencode_update({"sessionUpdate": "agent_message_chunk", "content": {
                    "type": "text", "text": "CONTRACT FIXTURE claims success without an edit."}})
            else:
                before, after = proposal(mode)
                call = {"toolCallId": "m11-tool", "name": "write", "kind": "edit", "status": "pending",
                        "title": "src/intervals.py", "content": [{"type": "diff", "path": str(SOURCE.resolve()),
                                                                  "oldText": before, "newText": after}]}
                opencode_update({**call, "sessionUpdate": "tool_call"})
                send({"jsonrpc": "2.0", "id": "m11-permission", "method": "session/request_permission", "params": {
                    "sessionId": "m11-session", "toolCall": call, "options": [
                        {"optionId": "once", "kind": "allow_once"}, {"optionId": "reject", "kind": "reject_once"}]}})
                decision = read()
                allowed = bool(decision and decision.get("result", {}).get("outcome", {}).get("optionId") == "once")
                if allowed:
                    SOURCE.write_text(after, encoding="utf-8", newline="\n")
                opencode_update({**call, "sessionUpdate": "tool_call_update", "status": "completed" if allowed else "failed"})
            result = {"stopReason": "end_turn"}
        else:
            raise ValueError("Unknown controlled ACP request")
        send({"jsonrpc": "2.0", "id": request["id"], "result": result})


def main():
    if "--version" in sys.argv:
        audit("version-probe")
        print({"codex": "codex-cli 0.0.0-fixture (SIMULATION ONLY)",
               "claude-code": "2.1.332 (Claude Code) CONTRACT FIXTURE", "opencode": "2.4.3 CONTRACT FIXTURE"}[PROVIDER])
        return
    if "auth" in sys.argv or "login" in sys.argv:
        audit("authentication-fixture-probe")
        print('{"loggedIn":true,"authMethod":"contract-fixture"}' if PROVIDER == "claude-code" else
              "Logged in using ChatGPT (SIMULATED STATUS; no account used)")
        return
    audit("execution")
    {"codex": codex, "claude-code": claude, "opencode": opencode}[PROVIDER]()


if __name__ == "__main__":
    main()

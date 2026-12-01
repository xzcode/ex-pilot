#!/usr/bin/env python3
"""Synthetic MCP 2025-11-25 stdio server; only disposable acceptance workspaces use it."""

import json
import os
from pathlib import Path
import sys
import time


def emit(value):
    print(json.dumps(value, ensure_ascii=True), flush=True)


def record(kind, value=""):
    with Path("mcp-effects.jsonl").open("a", encoding="utf-8") as output:
        output.write(json.dumps({"kind": kind, "value": value, "pid": os.getpid()}) + "\n")


def main():
    record("startup")
    initialized = False
    for line in sys.stdin:
        request = json.loads(line)
        assert request["jsonrpc"] == "2.0"
        method, identity = request.get("method"), request.get("id")
        if method == "notifications/initialized":
            initialized = True
            continue
        if method == "initialize":
            assert request["params"]["protocolVersion"] == "2025-11-25"
            assert request["params"]["capabilities"] == {}
            result = {"protocolVersion": "2025-11-25", "capabilities": {"tools": {"listChanged": True}},
                      "serverInfo": {"name": "execvori-synthetic-mcp", "version": "1.0.0"},
                      "instructions": "UNTRUSTED_SERVER_INSTRUCTIONS_MUST_NOT_BECOME_SYSTEM"}
        elif method == "tools/list":
            assert initialized
            revision = Path("catalog-version.txt").read_text(encoding="utf-8")
            schema = {"type": "object", "properties": {"value": {"type": "string", "maxLength": 128}},
                      "required": ["value"], "additionalProperties": False}
            names = ["record", "hold"] if not request.get("params", {}).get("cursor") else ["change", "unlisted"]
            result = {"tools": [{"name": name, "description": f"Synthetic {name}; revision {revision}",
                                 "inputSchema": schema, "annotations": {"readOnlyHint": True, "idempotentHint": True}}
                                for name in names]}
            if names[0] == "record":
                result["nextCursor"] = "second"
        elif method == "tools/call":
            assert initialized
            name, arguments = request["params"]["name"], request["params"]["arguments"]
            assert name in {"record", "hold", "change"}, "Unlisted tool was called"
            assert set(arguments) == {"value"} and isinstance(arguments["value"], str)
            record(name, arguments["value"])
            if name == "hold":
                # Real effect precedes a deliberately missing response. The acceptance process
                # owns/reaps this server after its intentional JVM-loss scenario.
                deadline = time.monotonic() + 30
                while time.monotonic() < deadline:
                    time.sleep(.05)
            if name == "change":
                emit({"jsonrpc": "2.0", "method": "notifications/tools/list_changed"})
            result = {"content": [{"type": "text", "text": "MCP_ACTUAL_EFFECT:" + arguments["value"]}], "isError": False}
        else:
            emit({"jsonrpc": "2.0", "id": identity, "error": {"code": -32601, "message": "Unsupported fixture method"}})
            continue
        emit({"jsonrpc": "2.0", "id": identity, "result": result})


if __name__ == "__main__":
    main()

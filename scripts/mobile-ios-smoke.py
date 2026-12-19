#!/usr/bin/env python3
"""Boot an owned simulator, install/launch the compiled app, then retain native UI evidence."""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import time
import uuid
from pathlib import Path

APP = "com.exzone.pilot.mobile"


def command(*arguments: str, timeout: int = 120) -> str:
    return subprocess.run(list(arguments), check=True, text=True, capture_output=True, timeout=timeout).stdout


def simctl(*arguments: str, timeout: int = 120) -> str:
    return command("xcrun", "simctl", *arguments, timeout=timeout)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--app", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--revision", required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    runtimes = json.loads(simctl("list", "runtimes", "--json"))["runtimes"]
    available = [runtime for runtime in runtimes if runtime.get("isAvailable") and ".iOS-" in runtime["identifier"]]
    runtime = sorted(available, key=lambda item: tuple(int(part) for part in item["version"].split(".")), reverse=True)[0]
    types = json.loads(simctl("list", "devicetypes", "--json"))["devicetypes"]
    phone = next(item for item in reversed(types) if item.get("productFamily") == "iPhone" and "Max" not in item["name"])
    device = simctl("create", "EX-Pilot-mobile-" + str(uuid.uuid4()), phone["identifier"], runtime["identifier"]).strip()
    try:
        simctl("boot", device)
        simctl("bootstatus", device, "-b", timeout=240)
        simctl("ui", device, "appearance", "light")
        simctl("install", device, str(args.app.resolve()))
        launches = []
        for locale, language in [("en_US", "en"), ("zh_CN", "zh-Hans")]:
            output = simctl("launch", "--terminate-running-process", device, APP, "-AppleLanguages", "(" + language + ")", "-AppleLocale", locale)
            match = re.search(re.escape(APP) + r":\s*(\d+)", output)
            if not match:
                raise RuntimeError("Simulator did not return an application PID")
            pid = match.group(1)
            time.sleep(2)
            executable = command("ps", "-p", pid, "-o", "command=")
            if "EXPilotMobile.app/EXPilotMobile" not in executable:
                raise RuntimeError("The installed simulator application did not remain running")
            destination = args.output / ("ios-connections-" + language + ".png")
            simctl("io", device, "screenshot", str(destination.resolve()))
            if not destination.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"):
                raise RuntimeError("Simulator screenshot is not a PNG")
            launches.append({"language": language, "launch": "passed", "remainedRunning": True})
        result = {"sourceRevision": args.revision, "platform": "ios-simulator", "runtime": runtime["identifier"],
                  "deviceType": phone["identifier"], "installed": True, "launches": launches,
                  "physicalDevice": "NOT_RUN", "liveProvider": "NOT_RUN", "remoteAuthenticatedTask": "NOT_RUN"}
        (args.output / "result.json").write_text(json.dumps(result, indent=2) + "\n")
        print(json.dumps(result))
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", device], capture_output=True, timeout=45)
        subprocess.run(["xcrun", "simctl", "delete", device], check=True, capture_output=True, timeout=45)


if __name__ == "__main__":
    main()

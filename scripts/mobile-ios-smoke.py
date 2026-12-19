#!/usr/bin/env python3
"""Boot an owned simulator, install/launch the compiled app, then retain native UI evidence."""
from __future__ import annotations

import argparse
import json
import re
import shlex
import subprocess
import time
import uuid
from pathlib import Path

APP = "com.exzone.pilot.mobile"


def command(*arguments: str, timeout: int = 120) -> str:
    result = subprocess.run(list(arguments), text=True, capture_output=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f"{shlex.join(arguments)} exited {result.returncode}\n{result.stdout}\n{result.stderr}")
    return result.stdout


def simctl(*arguments: str, timeout: int = 120) -> str:
    return command("xcrun", "simctl", *arguments, timeout=timeout)


def select_phone(runtimes: list[dict], types: list[dict], devices: dict) -> tuple[dict, dict]:
    available = [runtime for runtime in runtimes if runtime.get("isAvailable") and ".iOS-" in runtime["identifier"]]
    available.sort(key=lambda item: tuple(int(part) for part in item["version"].split(".")), reverse=True)
    for runtime in available:
        supported = {item["identifier"] for item in runtime.get("supportedDeviceTypes", [])}
        if not supported:
            # Older simctl versions expose compatibility through the installed devices instead.
            # We only read these devices; installation and launch use a newly created owned UUID.
            supported = {item["deviceTypeIdentifier"] for item in devices.get(runtime["identifier"], [])
                         if item.get("isAvailable") and item.get("deviceTypeIdentifier")}
        phones = [item for item in types if item["identifier"] in supported
                  and item["name"].startswith("iPhone ") and "Max" not in item["name"]]
        if phones:
            def rank(item: dict) -> tuple[int, bool, str]:
                generation = re.search(r"^iPhone (\d+)", item["name"])
                return (int(generation.group(1)) if generation else 0, "Pro" in item["name"], item["name"])
            return runtime, max(phones, key=rank)
    raise RuntimeError("No available iOS runtime reports a compatible iPhone device type; see simulator-inventory.json")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--app", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--revision", required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    runtimes = json.loads(simctl("list", "runtimes", "--json"))["runtimes"]
    types = json.loads(simctl("list", "devicetypes", "--json"))["devicetypes"]
    devices = json.loads(simctl("list", "devices", "--json"))["devices"]
    (args.output / "simulator-inventory.json").write_text(json.dumps({"runtimes": runtimes, "deviceTypes": types, "devices": devices}, indent=2) + "\n")
    runtime, phone = select_phone(runtimes, types, devices)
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

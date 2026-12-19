#!/usr/bin/env python3
"""Install this build in the CI emulator and exercise the native connection form."""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

APP = "com.exzone.pilot.mobile"


def adb(*arguments: str, timeout: int = 45) -> str:
    result = subprocess.run(["adb", *arguments], check=True, text=True, capture_output=True, timeout=timeout)
    return result.stdout


def hierarchy() -> ET.Element:
    adb("shell", "uiautomator", "dump", "/sdcard/ex-pilot-mobile-smoke.xml")
    return ET.fromstring(adb("shell", "cat", "/sdcard/ex-pilot-mobile-smoke.xml"))


def wait_for(predicate, label: str) -> ET.Element:
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        tree = hierarchy()
        if predicate(tree):
            return tree
        time.sleep(0.5)
    raise RuntimeError("Native Android UI did not reach " + label)


def node(tree: ET.Element, key: str, value: str) -> ET.Element:
    return next(item for item in tree.iter("node") if item.get(key) == value)


def tap(item: ET.Element) -> None:
    numbers = [int(value) for value in re.findall(r"\d+", item.attrib["bounds"])]
    left, top, right, bottom = numbers
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def screenshot(path: Path) -> None:
    result = subprocess.run(["adb", "exec-out", "screencap", "-p"], check=True, capture_output=True, timeout=30)
    path.write_bytes(result.stdout)
    if not result.stdout.startswith(b"\x89PNG\r\n\x1a\n"):
        raise RuntimeError("Android screenshot is not a PNG")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--revision", required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    adb("wait-for-device")
    adb("install", "-r", str(args.apk.resolve()), timeout=90)
    try:
        adb("shell", "am", "start", "-W", "-n", APP + "/.MainActivity")
        tree = wait_for(lambda view: any(item.get("content-desc") == "HTTPS address" for item in view.iter("node")), "the connection page")
        assert any(item.get("text") == "EX Pilot" for item in tree.iter("node"))
        screenshot(args.output / "android-connections.png")
        tap(node(tree, "content-desc", "Connection name"))
        adb("shell", "input", "text", "Preview")
        tree = hierarchy()
        tap(node(tree, "content-desc", "HTTPS address"))
        adb("shell", "input", "text", "http://example.invalid")
        adb("shell", "input", "keyevent", "4")
        tree = wait_for(lambda view: any(item.get("text") == "Save and connect" for item in view.iter("node")), "the connect action")
        tap(node(tree, "text", "Save and connect"))
        tree = wait_for(lambda view: "Enter an HTTPS origin" in ET.tostring(view, encoding="unicode"), "the HTTP-address rejection")
        assert not any(item.get("class") == "android.webkit.WebView" for item in tree.iter("node"))
        assert adb("shell", "pidof", APP).strip()
        screenshot(args.output / "android-invalid-address.png")
        result = {"sourceRevision": args.revision, "platform": "android-emulator", "installed": True,
                  "nativeConnectionPage": "passed", "httpAddressRejectedBeforeWebView": "passed",
                  "liveProvider": "NOT_RUN", "physicalDevice": "NOT_RUN", "remoteAuthenticatedTask": "NOT_RUN"}
        (args.output / "result.json").write_text(json.dumps(result, indent=2) + "\n")
        print(json.dumps(result))
    finally:
        adb("shell", "am", "force-stop", APP)


if __name__ == "__main__":
    main()

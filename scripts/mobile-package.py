#!/usr/bin/env python3
"""Verify actual native build identities and package them without claiming store signing."""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import plistlib
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

APP = "com.exzone.pilot.mobile"
VERSION = "0.1.0-preview.1"


def run(*arguments: str) -> str:
    return subprocess.run(list(arguments), check=True, capture_output=True, text=True).stdout.strip()


def checksum(path: Path) -> dict:
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    path.with_name(path.name + ".sha256").write_text(digest + "  " + path.name + "\n")
    return {"file": path.name, "bytes": path.stat().st_size, "sha256": digest}


def copy_runtime_notices(inventory: Path, output: Path) -> dict:
    """Preserve embedded legal files from the exact runtime archives resolved by Gradle."""
    artifacts = json.loads(inventory.read_text())
    if not artifacts or not isinstance(artifacts, list):
        raise ValueError("Android runtime artifact inventory is empty or invalid")
    notices = output / "third-party-notices"
    notices.mkdir()
    records = []
    activity_license = False
    for source in artifacts:
        archive_path = Path(source)
        if archive_path.suffix not in {".jar", ".aar"}:
            raise ValueError(f"Unexpected runtime archive: {archive_path.name}")
        digest = hashlib.sha256(archive_path.read_bytes()).hexdigest()
        directory = notices / (re.sub(r"[^A-Za-z0-9._-]", "_", archive_path.stem) + "-" + digest[:12])
        legal = []

        def preserve(archive: zipfile.ZipFile, prefix: str = "") -> None:
            nonlocal activity_license
            for name in sorted(archive.namelist()):
                if re.fullmatch(r"(?:LICENSE|NOTICE)(?:[._-].*)?", Path(name).name, flags=re.IGNORECASE):
                    directory.mkdir(exist_ok=True)
                    content = archive.read(name)
                    destination = directory / (f"{len(legal) + 1:03d}-" + re.sub(r"[^A-Za-z0-9._-]", "_", Path(name).name))
                    destination.write_bytes(content)
                    legal.append({"archiveEntry": prefix + name, "file": str(destination.relative_to(output)),
                                  "sha256": hashlib.sha256(content).hexdigest(), "bytes": len(content)})
                    if name == "META-INF/androidx/activity/activity/LICENSE.txt":
                        activity_license = True

        with zipfile.ZipFile(archive_path) as archive:
            preserve(archive)
            if archive_path.suffix == ".aar":
                for name in archive.namelist():
                    if name == "classes.jar" or (name.startswith("libs/") and name.endswith(".jar")):
                        with zipfile.ZipFile(io.BytesIO(archive.read(name))) as nested:
                            preserve(nested, name + "!/")
        records.append({"artifact": archive_path.name, "sha256": digest, "embeddedLegalFiles": legal})
    if not activity_license:
        raise ValueError("The actual AndroidX Activity license is missing from the resolved runtime artifacts")
    manifest = notices / "manifest.json"
    manifest.write_text(json.dumps({"source": "Gradle debugRuntimeClasspath", "artifacts": records}, indent=2) + "\n")
    return {"file": str(manifest.relative_to(output)), "sha256": hashlib.sha256(manifest.read_bytes()).hexdigest(),
            "runtimeArchives": len(records), "embeddedLegalFiles": sum(len(item["embeddedLegalFiles"]) for item in records)}


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("platform", choices=["android", "ios"])
    parser.add_argument("--revision", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--runtime-artifacts", type=Path)
    parser.add_argument("--simulator-app", type=Path)
    parser.add_argument("--device-archive", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    if not re.fullmatch(r"[0-9a-f]{40}", args.revision) or run("git", "-C", str(root), "rev-parse", "HEAD") != args.revision:
        raise SystemExit("Native package source must be the checked-out exact commit")
    args.output.mkdir(parents=True, exist_ok=True)
    result = {"sourceRevision": args.revision, "version": VERSION, "platform": args.platform,
              "publicStoreRelease": False, "physicalDeviceAcceptance": "NOT_RUN", "files": []}
    if args.platform == "android":
        if args.apk is None or args.runtime_artifacts is None:
            parser.error("Android packaging requires --apk and --runtime-artifacts")
        sdk = Path(os.environ["ANDROID_HOME"])
        analyzer = sdk / "cmdline-tools/latest/bin/apkanalyzer"
        manifest = ET.fromstring(run(str(analyzer), "manifest", "print", str(args.apk)))
        android = "{http://schemas.android.com/apk/res/android}"
        assert manifest.get("package") == APP
        assert manifest.get(android + "versionName") == VERSION
        assert manifest.find("uses-sdk").get(android + "minSdkVersion") == "26"
        assert manifest.find("uses-sdk").get(android + "targetSdkVersion") == "36"
        assert manifest.find("application").get(android + "debuggable") == "true"
        assert manifest.find("application").get(android + "usesCleartextTraffic") == "false"
        with zipfile.ZipFile(args.apk) as archive:
            dex = [archive.read(name) for name in archive.namelist() if re.fullmatch(r"classes\d*\.dex", name)]
            assert any(args.revision.encode("ascii") in value for value in dex), "Missing embedded build revision"
        signer = sdk / "build-tools/35.0.0/apksigner"
        signature = run(str(signer), "verify", "--verbose", "--print-certs", str(args.apk))
        assert "Signer #1 certificate SHA-256 digest:" in signature
        (args.output / "android-signature.txt").write_text(signature + "\n")
        destination = args.output / f"EX-Pilot-Mobile-{VERSION}-android-debug.apk"
        shutil.copyfile(args.apk, destination)
        result["files"].append(checksum(destination))
        result["signing"] = "Android development/debug certificate; not production-store signing"
        result["minimumAndroidAPI"] = 26
        result["dependencyNotices"] = copy_runtime_notices(args.runtime_artifacts, args.output)
    else:
        if args.simulator_app is None or args.device_archive is None:
            parser.error("iOS packaging requires --simulator-app and --device-archive")
        app_paths = [("simulator", args.simulator_app), ("device", args.device_archive / "Products/Applications/EXPilotMobile.app")]
        info = {}
        for kind, path in app_paths:
            with (path / "Info.plist").open("rb") as stream:
                data = plistlib.load(stream)
            assert data["CFBundleIdentifier"] == APP
            assert data["CFBundleShortVersionString"] == "0.1.0"
            assert data["EXBuildRevision"] == args.revision
            assert tuple(int(part) for part in data["MinimumOSVersion"].split(".")) >= (16, 4)
            assert data["DTPlatformName"] == ("iphonesimulator" if kind == "simulator" else "iphoneos")
            executable = path / data["CFBundleExecutable"]
            architectures = run("xcrun", "lipo", "-archs", str(executable)).split()
            assert "arm64" in architectures
            info[kind] = {"platform": data["DTPlatformName"], "architectures": architectures, "minimumOS": data["MinimumOSVersion"]}
        destination = args.output / f"EX-Pilot-Mobile-{VERSION}-ios-simulator.zip"
        run("ditto", "-c", "-k", "--keepParent", str(args.simulator_app), str(destination))
        result["files"].append(checksum(destination))
        destination = args.output / f"EX-Pilot-Mobile-{VERSION}-ios-device-unsigned.xcarchive.zip"
        run("ditto", "-c", "-k", "--keepParent", str(args.device_archive), str(destination))
        result["files"].append(checksum(destination))
        result["builds"] = info
        result["signing"] = "Device archive built with CODE_SIGNING_ALLOWED=NO; not an installable signed IPA or TestFlight upload"
    shutil.copyfile(root / "docs/mobile-client.md", args.output / "mobile-client.md")
    result["projectLegalFiles"] = []
    for name in ["LICENSE", "NOTICE"]:
        destination = args.output / name
        shutil.copyfile(root / name, destination)
        result["projectLegalFiles"].append({"file": name, "sha256": hashlib.sha256(destination.read_bytes()).hexdigest(),
                                          "bytes": destination.stat().st_size})
    (args.output / "manifest.json").write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()

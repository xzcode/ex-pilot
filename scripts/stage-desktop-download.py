#!/usr/bin/env python3
"""Validate native branding and stage named downloads without changing installation identities."""

import argparse
import configparser
import hashlib
import json
import os
from pathlib import Path
import platform
import plistlib
import re
import shutil
import subprocess
import tarfile
import tempfile

from product_metadata import check_versions

ROOT = Path(__file__).resolve().parents[1]
TAURI = ROOT / "apps/desktop/src-tauri"
IDENTITY = "Execvori EX"
DISPLAY_NAME = "EX Pilot"
ARCHITECTURES = {"x86_64": "x64", "aarch64": "arm64"}


def host_target():
    operating_system = {"Linux": "linux", "Windows": "windows", "Darwin": "macos"}.get(platform.system())
    architecture = {"amd64": "x86_64", "x86_64": "x86_64", "arm64": "aarch64", "aarch64": "aarch64"}.get(platform.machine().lower())
    if operating_system is None or architecture is None:
        raise ValueError("This host has no supported native download target")
    return operating_system, architecture


def validate_identity(manifest, version, target, revision=None):
    if not isinstance(manifest, dict) or manifest.get("formatVersion") != 1 or manifest.get("product") != IDENTITY:
        raise ValueError("The native inventory does not have the retained installation identity")
    if manifest.get("version") != version or not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise ValueError("The native inventory version differs from this product build")
    os_name, arch = target
    if os_name not in ("linux", "windows", "macos") or arch not in ARCHITECTURES:
        raise ValueError("The native inventory has an unsupported target")
    if (manifest.get("os"), manifest.get("arch")) != target:
        raise ValueError("The native inventory target differs from this build host")
    recorded = manifest.get("buildRevision", "")
    if recorded != "unknown" and not re.fullmatch(r"[0-9a-f]{40}", recorded):
        raise ValueError("The native inventory has an invalid build revision")
    if revision and recorded != revision:
        raise ValueError("The native inventory revision differs from the CI checkout")
    return f"EX-Pilot-{version}-{os_name}-{ARCHITECTURES[arch]}"


def single_candidate(directory, pattern, name):
    candidates = list(directory.glob(pattern))
    expected = directory / name
    if candidates != [expected] or expected.is_symlink() or not expected.is_file():
        raise ValueError(f"Expected exactly one current native package: {expected}")
    return expected


def same_manifest(path, expected):
    if path.is_symlink() or not path.is_file() or json.loads(path.read_text(encoding="utf-8")) != expected:
        raise ValueError(f"The tested installation has a different native inventory: {path}")


def verify_linux(package, installed, manifest):
    fields = subprocess.run(["dpkg-deb", "--field", str(package), "Package", "Version", "Architecture"],
                            check=True, text=True, encoding="utf-8", capture_output=True).stdout
    actual = dict(line.split(": ", 1) for line in fields.splitlines())
    arch = {"x86_64": "amd64", "aarch64": "arm64"}[manifest["arch"]]
    if actual != {"Package": "execvori-ex", "Version": manifest["version"], "Architecture": arch}:
        raise ValueError("Debian package identity, version or architecture changed")
    desktop = configparser.ConfigParser(interpolation=None)
    desktop.read(installed / f"usr/share/applications/{IDENTITY}.desktop", encoding="utf-8")
    entry = desktop["Desktop Entry"]
    if any(entry.get(key) != value for key, value in {
        "Name": DISPLAY_NAME, "Exec": "execvori-desktop", "Icon": "execvori-desktop", "Type": "Application"
    }.items()):
        raise ValueError("The installed Linux launcher changed its display name or execution identity")
    same_manifest(installed / f"usr/lib/{IDENTITY}/resources/manifest.json", manifest)


def verify_macos(application, manifest):
    if application.is_symlink() or not application.is_dir():
        raise ValueError("The complete macOS application bundle is missing")
    with (application / "Contents/Info.plist").open("rb") as source:
        info = plistlib.load(source)
    expected = {"CFBundleName": DISPLAY_NAME, "CFBundleDisplayName": DISPLAY_NAME,
                "CFBundleIdentifier": "io.execvori.desktop", "CFBundleExecutable": "execvori-desktop",
                "CFBundleShortVersionString": manifest["version"]}
    if any(info.get(key) != value for key, value in expected.items()):
        raise ValueError("The macOS application has inconsistent display names or compatibility identity")
    same_manifest(application / "Contents/Resources/resources/manifest.json", manifest)
    for name in ("Contents/MacOS/execvori-desktop", "Contents/Resources/resources/runtime/bin/java"):
        path = application / name
        if not path.is_file() or not path.stat().st_mode & 0o111:
            raise ValueError(f"The macOS application has a missing or non-executable launcher: {name}")


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def publish(source, destination, archive=False):
    """Publish only a complete candidate; never overwrite an existing download or modify its source."""
    destination.parent.mkdir(parents=True, exist_ok=True)
    if destination.exists() or destination.is_symlink():
        raise ValueError(f"The download already exists; use a fresh output directory: {destination}")
    with tempfile.TemporaryDirectory(prefix=".desktop-download-", dir=destination.parent) as temporary:
        staged = Path(temporary) / destination.name
        if archive:
            # tar retains the original .app name, links, complete layout and executable modes.
            with tarfile.open(staged, "w:gz", dereference=False) as output:
                output.add(source, arcname=source.name)
            with tarfile.open(staged, "r:gz") as output:
                for name in ("Contents/MacOS/execvori-desktop", "Contents/Resources/resources/runtime/bin/java"):
                    member = output.getmember(f"{source.name}/{name}")
                    if not member.isfile() or member.mode & 0o111 != (source / name).stat().st_mode & 0o111:
                        raise ValueError("The macOS download lost a launcher's executable permissions")
        else:
            before = sha256(source)
            shutil.copyfile(source, staged)
            if sha256(staged) != before or sha256(source) != before:
                raise ValueError("The copied native package differs from its source")
        # Same-filesystem hard-link publication is atomic and refuses an existing destination.
        os.link(staged, destination)
    return {"file": destination.name, "size": destination.stat().st_size, "sha256": sha256(destination)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--resources", type=Path, default=TAURI / "resources")
    parser.add_argument("--bundles", type=Path, default=TAURI / "target/release/bundle")
    parser.add_argument("--linux-installed", type=Path, default=ROOT / "target/desktop-installed")
    parser.add_argument("--output", type=Path, default=ROOT / "target/desktop-downloads")
    args = parser.parse_args()
    version = check_versions()["releaseVersion"]
    config = json.loads((TAURI / "tauri.conf.json").read_text(encoding="utf-8"))
    if config["productName"] != IDENTITY or config["identifier"] != "io.execvori.desktop":
        raise ValueError("Download branding must not change the native installation identity")
    manifest = json.loads((args.resources / "manifest.json").read_text(encoding="utf-8"))
    basename = validate_identity(manifest, version, host_target(), os.environ.get("GITHUB_SHA"))
    if manifest["os"] == "linux":
        arch = {"x86_64": "amd64", "aarch64": "arm64"}[manifest["arch"]]
        source = single_candidate(args.bundles / "deb", "*.deb", f"{IDENTITY}_{version}_{arch}.deb")
        verify_linux(source, args.linux_installed, manifest)
        receipt = publish(source, args.output / f"{basename}.deb")
    elif manifest["os"] == "windows":
        arch = ARCHITECTURES[manifest["arch"]]
        source = single_candidate(args.bundles / "nsis", "*.exe", f"{IDENTITY}_{version}_{arch}-setup.exe")
        receipt = publish(source, args.output / f"{basename}.exe")
    else:
        source = args.bundles / f"macos/{IDENTITY}.app"
        verify_macos(source, manifest)
        receipt = publish(source, args.output / f"{basename}.tar.gz", archive=True)
    print(json.dumps({"displayName": DISPLAY_NAME, "installationIdentity": IDENTITY,
                      "buildRevision": manifest["buildRevision"], **receipt}, indent=2))


if __name__ == "__main__":
    main()

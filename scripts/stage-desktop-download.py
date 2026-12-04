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
from macos_signing import verify_runtime_signatures

ROOT = Path(__file__).resolve().parents[1]
TAURI = ROOT / "apps/desktop/src-tauri"
IDENTITY = "Execvori EX"
DISPLAY_NAME = "EX Pilot"
MACOS_APP_NAME = f"{DISPLAY_NAME}.app"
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
    if application.name != MACOS_APP_NAME:
        raise ValueError(f"macOS application must be named {MACOS_APP_NAME}")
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


def verify_macos_architecture(application, manifest):
    expected = {"aarch64": "arm64", "x86_64": "x86_64"}[manifest["arch"]]
    for name in ("Contents/MacOS/execvori-desktop", "Contents/Resources/resources/runtime/bin/java"):
        actual = subprocess.run(["lipo", "-archs", str(application / name)], check=True,
                                text=True, capture_output=True).stdout.split()
        if actual != [expected]:
            raise ValueError(f"Wrong Mach-O architecture for {name}: {actual}; expected {expected}")


def verify_macos_signature(application):
    subprocess.run(["codesign", "--verify", "--deep", "--strict", "--verbose=2", str(application)],
                   check=True, timeout=180)
    verify_runtime_signatures(application / "Contents/Resources/resources/runtime")


def seal_macos_application(application, manifest):
    verify_macos(application, manifest)
    verify_macos_architecture(application, manifest)
    # Nested runtime Mach-O signatures were checked before inventory hashing.
    # Sign the outer app last, without changing those recorded resource bytes.
    verify_runtime_signatures(application / "Contents/Resources/resources/runtime")
    subprocess.run(["codesign", "--force", "--sign", "-", "--timestamp=none", str(application)],
                   check=True, timeout=180)
    verify_macos_signature(application)


def report_gatekeeper(application):
    # Ad-hoc signatures prove local integrity, not Developer ID or notarization.
    # Report the actual system assessment separately; never disable Gatekeeper.
    result = subprocess.run(["spctl", "--assess", "--type", "execute", "--verbose=4", str(application)],
                            capture_output=True, text=True, timeout=120)
    print(json.dumps({"gatekeeperAccepted": result.returncode == 0,
                      "gatekeeperExitCode": result.returncode,
                      "gatekeeperDetails": (result.stdout + result.stderr).strip(),
                      "developerIdSigned": False, "notarized": False}, indent=2))


def make_dmg(application, destination):
    """Build a drag-to-Applications disk image from the unmodified tested app."""
    destination.parent.mkdir(parents=True, exist_ok=True)
    if destination.exists() or destination.is_symlink():
        raise ValueError(f"The disk image already exists: {destination}")
    with tempfile.TemporaryDirectory(prefix=".desktop-dmg-", dir=destination.parent) as temporary:
        root = Path(temporary)
        staging = root / "volume"
        staging.mkdir()
        subprocess.run(["ditto", str(application), str(staging / application.name)], check=True)
        (staging / "Applications").symlink_to("/Applications", target_is_directory=True)
        image = root / destination.name
        subprocess.run(["hdiutil", "create", "-srcfolder", str(staging), "-volname", DISPLAY_NAME,
                        "-fs", "HFS+", "-format", "UDZO", str(image)], check=True, timeout=300)
        return publish(image, destination)


def verify_dmg_installation(image, manifest):
    """Verify and mount the actual delivered image, copy the app and exercise its lifecycle."""
    if not image.is_file() or image.is_symlink():
        raise ValueError(f"Missing disk image: {image}")
    before = sha256(image)
    subprocess.run(["hdiutil", "verify", str(image)], check=True, timeout=180)
    with tempfile.TemporaryDirectory(prefix="ex-pilot-dmg-test-") as temporary:
        # macOS TMPDIR can begin with /var, a symlink to /private/var.
        # Tauri rejects symlink ancestors of its startup binary. Use the real
        # installation directory, without weakening the production path guard.
        root = Path(temporary).resolve(strict=True)
        mount = root / "mounted"
        mount.mkdir()
        subprocess.run(["hdiutil", "attach", "-readonly", "-nobrowse", "-mountpoint",
                        str(mount), str(image)], check=True, timeout=180)
        try:
            shortcut = mount / "Applications"
            if not shortcut.is_symlink() or os.readlink(shortcut) != "/Applications":
                raise ValueError("DMG must provide the Applications drag-install shortcut")
            application = mount / MACOS_APP_NAME
            verify_macos(application, manifest)
            verify_macos_architecture(application, manifest)
            verify_macos_signature(application)
            installed = root / "Installed apps" / application.name
            installed.parent.mkdir()
            subprocess.run(["ditto", str(application), str(installed)], check=True)
            verify_macos(installed, manifest)
            verify_macos_architecture(installed, manifest)
            verify_macos_signature(installed)
            report_gatekeeper(installed)
            subprocess.run([str(installed / "Contents/MacOS/execvori-desktop"), "--smoke-test"],
                           check=True, timeout=180)
        finally:
            subprocess.run(["hdiutil", "detach", str(mount)], check=True, timeout=120)
    if sha256(image) != before:
        raise ValueError("DMG changed during verification")
    print(json.dumps({"dmg": image.name, "sha256": before, "architecture": manifest["arch"],
                      "mountCopyLifecycle": "passed"}, indent=2))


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
    actions = parser.add_mutually_exclusive_group()
    actions.add_argument("--verify-dmg", action="store_true", help="Mount and exercise the staged macOS DMG")
    actions.add_argument("--sign-macos", action="store_true", help="Ad-hoc seal the assembled macOS application")
    args = parser.parse_args()
    version = check_versions()["releaseVersion"]
    config = json.loads((TAURI / "tauri.conf.json").read_text(encoding="utf-8"))
    if config["productName"] != IDENTITY or config["identifier"] != "io.execvori.desktop":
        raise ValueError("Download branding must not change the native installation identity")
    manifest = json.loads((args.resources / "manifest.json").read_text(encoding="utf-8"))
    basename = validate_identity(manifest, version, host_target(), os.environ.get("GITHUB_SHA"))
    if manifest["os"] == "macos":
        override = json.loads((TAURI / "tauri.macos.conf.json").read_text(encoding="utf-8"))
        if override != {"productName": DISPLAY_NAME}:
            raise ValueError("The macOS application must use the EX Pilot product name and retained bundle identifier")
    if args.sign_macos:
        if manifest["os"] != "macos":
            raise ValueError("macOS signing requires a native macOS host")
        seal_macos_application(args.bundles / "macos" / MACOS_APP_NAME, manifest)
        return
    if args.verify_dmg:
        if manifest["os"] != "macos":
            raise ValueError("DMG installation verification requires a native macOS host")
        verify_dmg_installation(args.output / f"{basename}.dmg", manifest)
        return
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
        source = args.bundles / "macos" / MACOS_APP_NAME
        verify_macos(source, manifest)
        verify_macos_architecture(source, manifest)
        verify_macos_signature(source)
        receipt = make_dmg(source, args.output / f"{basename}.dmg")
    print(json.dumps({"displayName": DISPLAY_NAME, "installationIdentity": IDENTITY,
                      "buildRevision": manifest["buildRevision"], **receipt}, indent=2))


if __name__ == "__main__":
    main()

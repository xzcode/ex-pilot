#!/usr/bin/env python3
"""Stage the current platform's bundled Java runtime/server and dependency notices for Tauri."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

from windows_jvm_manifest import enable_utf8_manifest

ROOT = Path(__file__).resolve().parents[1]
TAURI = ROOT / "apps/desktop/src-tauri"
VERSION = "0.3.0-SNAPSHOT"


def run(argv, **kwargs):
    # Cargo metadata is UTF-8 JSON, including author/description text. Windows' ANSI
    # locale can be cp1252 and must not be used to decode that subprocess protocol.
    return subprocess.run(argv, cwd=ROOT, check=True, text=True, encoding="utf-8", **kwargs)


def main():
    java_home = os.environ.get("JAVA_HOME")
    if not java_home:
        raise SystemExit("JAVA_HOME must point to the full JDK 21 for the target platform")
    suffix = ".exe" if os.name == "nt" else ""
    jlink = Path(java_home) / "bin" / f"jlink{suffix}"
    version = run([str(jlink), "--version"], capture_output=True).stdout.strip()
    if not version.startswith("21.") and version != "21":
        raise SystemExit(f"JDK 21 is required; jlink reported {version}")
    jar = ROOT / f"execvori-server/target/execvori-server-{VERSION}.jar"
    with zipfile.ZipFile(jar) as archive:
        if "BOOT-INF/classes/static/index.html" not in archive.namelist():
            raise SystemExit("Build apps/web before packaging Maven: the server JAR has no Web console")
        if "BOOT-INF/classes/io/execvori/server/DesktopLifecycle.class" not in archive.namelist():
            raise SystemExit("Rebuild the server JAR: desktop lifecycle support is missing")
    metadata = json.loads(run([
        "cargo", "metadata", "--locked", "--format-version", "1", "--manifest-path", str(TAURI / "Cargo.toml")
    ], capture_output=True).stdout)
    stage = Path(tempfile.mkdtemp(prefix=".desktop-resources-", dir=TAURI))
    try:
        run([str(jlink), "--add-modules", "java.se,jdk.unsupported,jdk.crypto.ec,jdk.zipfs,jdk.charsets,jdk.httpserver",
             "--strip-debug", "--no-header-files", "--no-man-pages", "--compress=zip-6",
             "--output", str(stage / "runtime")])
        if os.name == "nt":
            enable_utf8_manifest(stage / "runtime/bin/java.exe", stage / "runtime-notices/windows-java-launcher")
        (stage / "server").mkdir()
        shutil.copy2(jar, stage / "server/execvori-server.jar")
        shutil.copy2(ROOT / "LICENSE", stage / "LICENSE")
        shutil.copy2(ROOT / "NOTICE", stage / "NOTICE")
        if os.name == "nt":
            with (stage / "NOTICE").open("a", encoding="utf-8") as notice:
                notice.write("\nThe bundled Windows Java launcher's manifest is modified for Unicode paths.\n"
                             "See runtime-notices/windows-java-launcher for source/result hashes and signature notice.\n")
        shutil.copytree(ROOT / "assets/ex-brand", stage / "brand")
        notices = stage / "third-party"
        notices.mkdir()
        packages = []
        for package in metadata["packages"]:
            if package.get("source") is None:
                continue
            name = package["name"] + "-" + package["version"]
            source = Path(package["manifest_path"]).parent
            destination = notices / name
            destination.mkdir()
            copied = []
            for path in sorted(source.iterdir()):
                if path.is_file() and path.name.lower().startswith(("license", "licence", "copying", "copyright", "notice")):
                    shutil.copy2(path, destination / path.name)
                    copied.append(path.name)
            if package.get("license_file"):
                path = source / package["license_file"]
                if path.is_file() and path.name not in copied:
                    shutil.copy2(path, destination / path.name)
                    copied.append(path.name)
            # Some crates put their required license text in the README, inside their published source.
            if not copied:
                for path in sorted(source.glob("README*")):
                    if path.is_file():
                        shutil.copy2(path, destination / path.name)
                        copied.append(path.name)
            packages.append({"name": package["name"], "version": package["version"],
                             "license": package.get("license"), "repository": package.get("repository"),
                             "notices": copied})
        (notices / "index.json").write_text(json.dumps(packages, indent=2) + "\n", encoding="utf-8")
        manifest = []
        for path in sorted(stage.rglob("*")):
            if path.is_file():
                # Tauri refreshes copied resources on each build. Preserve executable bits,
                # but allow this build owner to replace copied jlink/legal read-only files.
                path.chmod(path.stat().st_mode | stat.S_IWUSR)
                manifest.append({"path": path.relative_to(stage).as_posix(), "size": path.stat().st_size,
                                 "sha256": hashlib.sha256(path.read_bytes()).hexdigest()})
        (stage / "manifest.json").write_text(json.dumps({"jdk": version, "files": manifest}, indent=2) + "\n", encoding="utf-8")
        destination = TAURI / "resources"
        if destination.exists():
            shutil.rmtree(destination)
        stage.rename(destination)
        print(f"Prepared {len(manifest)} bundled files with JDK {version} at {destination}")
    finally:
        if stage.exists():
            shutil.rmtree(stage)


if __name__ == "__main__":
    main()

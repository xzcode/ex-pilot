#!/usr/bin/env python3
"""Stage the current platform's bundled Java runtime/server and dependency notices for Tauri."""

import hashlib
from io import BytesIO
import json
import os
import platform
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile

from windows_jvm_manifest import enable_utf8_manifest
from product_metadata import check_versions, jar_information, cli_information, product_version

from macos_signing import repair_runtime_signatures
from pty_notices import supplement_pty_notices

ROOT = Path(__file__).resolve().parents[1]
TAURI = ROOT / "apps/desktop/src-tauri"
VERSION = product_version()


def run(argv, **kwargs):
    # Cargo metadata is UTF-8 JSON, including author/description text. Windows' ANSI
    # locale can be cp1252 and must not be used to decode that subprocess protocol.
    return subprocess.run(argv, cwd=ROOT, check=True, text=True, encoding="utf-8", **kwargs)


def runtime_architecture(java):
    # jlink's generated release file does not promise an OS_ARCH entry. Ask the
    # actual bundled VM, retaining only this property rather than logging settings.
    probe = run([str(java), "-XshowSettings:properties", "-version"], capture_output=True, timeout=30)
    values = [line.strip().removeprefix("os.arch = ") for line in probe.stderr.splitlines()
              if line.strip().startswith("os.arch = ")]
    if len(values) != 1:
        raise SystemExit("The bundled Java runtime did not report one verifiable architecture")
    architecture = {"amd64": "x86_64", "x86_64": "x86_64", "arm64": "aarch64", "aarch64": "aarch64"}.get(values[0].lower())
    if architecture is None:
        raise SystemExit("The bundled Java runtime reports an unsupported architecture")
    return architecture


def java_notices(jar, stage):
    """Retain notices from the exact nested artifacts, also covering the bundled shaded CLI."""
    inventory = []
    root = stage / "notices/java"
    root.mkdir(parents=True)
    with zipfile.ZipFile(jar) as server:
        for entry in sorted(name for name in server.namelist() if name.startswith("BOOT-INF/lib/") and name.endswith(".jar")):
            name = Path(entry).name
            data = server.read(entry)
            destination = root / name.removesuffix(".jar")
            destination.mkdir()
            copied = []
            with zipfile.ZipFile(BytesIO(data)) as library:
                for source in sorted(library.namelist()):
                    basename = source.rsplit("/", 1)[-1]
                    if not basename.upper().startswith(("LICENSE", "LICENCE", "NOTICE", "COPYING", "COPYRIGHT", "AL2.0", "LGPL")):
                        continue
                    info = library.getinfo(source)
                    if info.is_dir() or info.file_size > 2 * 1024 * 1024:
                        continue
                    # Never interpret archive paths as filesystem destinations.
                    target = str(len(copied)) + "-" + basename.replace("\\", "_").replace(":", "_")
                    (destination / target).write_bytes(library.read(source))
                    copied.append({"source": source, "file": target})
            copied.extend(supplement_pty_notices(name, data, destination))
            inventory.append({"artifact": name, "sha256": hashlib.sha256(data).hexdigest(), "notices": copied})
    (root / "index.json").write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")


def main():
    check_versions()
    java_home = os.environ.get("JAVA_HOME")
    if not java_home:
        raise SystemExit("JAVA_HOME must point to the full JDK 21 for the target platform")
    suffix = ".exe" if os.name == "nt" else ""
    jlink = Path(java_home) / "bin" / f"jlink{suffix}"
    version = run([str(jlink), "--version"], capture_output=True).stdout.strip()
    if not version.startswith("21.") and version != "21":
        raise SystemExit(f"JDK 21 is required; jlink reported {version}")
    jar = ROOT / f"execvori-server/target/execvori-server-{VERSION}.jar"
    product = jar_information(jar)
    cli = ROOT / f"execvori-cli/target/execvori-cli-{VERSION}.jar"
    if cli_information(cli) != product:
        raise SystemExit("Bundled CLI and service do not describe the same product build")
    expected_revision = os.environ.get("GITHUB_SHA")
    if expected_revision and product["buildRevision"] != expected_revision:
        raise SystemExit("Package build revision does not match the actual CI checkout")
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
        if platform.system() == "Darwin":
            repair_runtime_signatures(stage / "runtime")
        if os.name == "nt":
            enable_utf8_manifest(stage / "runtime/bin/java.exe", stage / "runtime-notices/windows-java-launcher")
        (stage / "server").mkdir()
        shutil.copy2(jar, stage / "server/execvori-server.jar")
        (stage / "cli").mkdir()
        shutil.copy2(cli, stage / "cli/execvori-cli.jar")
        shutil.copy2(ROOT / "LICENSE", stage / "LICENSE")
        shutil.copy2(ROOT / "NOTICE", stage / "NOTICE")
        shutil.copy2(ROOT / "docs/product-quality.md", stage / "DATA-AND-UPGRADES.md")
        shutil.copy2(ROOT / "docs/team-services.md", stage / "TEAMS-AND-USAGE.md")
        shutil.copy2(ROOT / "docs/agent-workbench.md", stage / "AGENT-WORKBENCH.md")
        shutil.copy2(ROOT / "docs/harness-enhancement.md", stage / "HARNESS-GUIDE.md")
        shutil.copy2(ROOT / "docs/agent-collaboration.md", stage / "COLLABORATION-GUIDE.md")
        java_notices(jar, stage)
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
        os_name = {"Linux": "linux", "Darwin": "macos", "Windows": "windows"}.get(platform.system())
        arch = {"amd64": "x86_64", "x86_64": "x86_64", "arm64": "aarch64", "aarch64": "aarch64"}.get(platform.machine().lower())
        if os_name is None or arch is None:
            raise SystemExit("This platform/architecture has no supported native package profile")
        runtime_arch = runtime_architecture(stage / "runtime/bin" / f"java{suffix}")
        if runtime_arch != arch:
            raise SystemExit(f"The bundled JDK architecture {runtime_arch} does not match the native package target {arch}")
        inventory = {"formatVersion": 1, "product": product["product"], "version": product["releaseVersion"],
                     "buildRevision": product["buildRevision"], "jdk": version, "os": os_name, "arch": arch, "files": manifest}
        (stage / "manifest.json").write_text(json.dumps(inventory, indent=2) + "\n", encoding="utf-8")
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

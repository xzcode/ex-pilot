#!/usr/bin/env python3
"""Check product versions and inspect build-owned JAR metadata without starting the application."""
import argparse
from io import BytesIO
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def product_version():
    version = ET.parse(ROOT / "pom.xml").getroot().findtext("m:version", namespaces=NS)
    if not version or not re.fullmatch(r"\d+\.\d+\.\d+-SNAPSHOT", version):
        raise ValueError("The development Maven version must be an explicit semantic SNAPSHOT version")
    return version


def check_versions():
    version = product_version()
    release = version.removesuffix("-SNAPSHOT")
    for pom in sorted(ROOT.glob("execvori-*/pom.xml")):
        parent = ET.parse(pom).getroot().findtext("m:parent/m:version", namespaces=NS)
        if parent != version:
            raise ValueError(f"Product parent version differs: {pom.relative_to(ROOT)}")
    for folder in ["apps/web", "apps/desktop"]:
        package = json.loads((ROOT / folder / "package.json").read_text(encoding="utf-8"))
        lock = json.loads((ROOT / folder / "package-lock.json").read_text(encoding="utf-8"))
        if package["version"] != release or lock["version"] != release or lock["packages"][""]["version"] != release:
            raise ValueError(f"Product/package-lock versions differ: {folder}")
    config = json.loads((ROOT / "apps/desktop/src-tauri/tauri.conf.json").read_text(encoding="utf-8"))
    cargo = (ROOT / "apps/desktop/src-tauri/Cargo.toml").read_text(encoding="utf-8")
    cargo_lock = (ROOT / "apps/desktop/src-tauri/Cargo.lock").read_text(encoding="utf-8")
    package_version = re.search(r'(?m)^version = "([^"]+)"$', cargo).group(1)
    locked_version = re.search(r'name = "execvori-desktop"\nversion = "([^"]+)"', cargo_lock).group(1)
    if config["version"] != release or package_version != release or locked_version != release:
        raise ValueError("Native shell, installer and Maven product versions differ")
    return {"product": "Execvori EX", "version": version, "releaseVersion": release}


def jar_information(jar):
    expected = check_versions()
    with zipfile.ZipFile(jar) as archive:
        control = f"BOOT-INF/lib/execvori-control-{expected['version']}.jar"
        with zipfile.ZipFile(BytesIO(archive.read(control))) as library:
            raw = library.read("io/execvori/control/product.properties").decode("ascii")
    return validate_metadata(raw, expected)


def cli_information(jar):
    with zipfile.ZipFile(jar) as archive:
        raw = archive.read("io/execvori/control/product.properties").decode("ascii")
    return validate_metadata(raw, check_versions())


def validate_metadata(raw, expected):
    metadata = dict(line.split("=", 1) for line in raw.splitlines() if line and not line.startswith("#"))
    if metadata.get("version") != expected["version"] or metadata.get("channel") != "DEVELOPMENT":
        raise ValueError("Packaged service metadata differs from the configured product")
    revision = metadata.get("buildRevision", "")
    if revision != "unknown" and not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("Packaged source revision is invalid")
    if metadata.get("milestone") != "M11":
        raise ValueError("Packaged service milestone differs from this product stage")
    return {**expected, "milestone": metadata["milestone"], "channel": metadata["channel"], "buildRevision": revision}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server-jar", type=Path)
    arguments = parser.parse_args()
    print(json.dumps(jar_information(arguments.server_jar) if arguments.server_jar else check_versions(), indent=2))


if __name__ == "__main__":
    main()

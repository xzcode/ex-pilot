#!/usr/bin/env python3
"""Investigate Windows JDK startup in disposable copies; never patch production resources."""

import argparse
import importlib.util
import json
import os
from pathlib import Path
import shutil
import tempfile
from windows_jvm_manifest import enable_utf8_manifest


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--resources", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if os.name != "nt":
        raise SystemExit("This diagnostic requires a real Windows host")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    spec = importlib.util.spec_from_file_location("desktop_start_diagnostic",
                                               Path(__file__).with_name("diagnose-desktop-start.py"))
    diagnostic = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(diagnostic)
    result = {"source": "owned packaged runtime and server", "productionResourcesChanged": False, "probes": []}
    try:
        with tempfile.TemporaryDirectory(prefix="execvori-jvm-variants-") as temporary:
            resources = Path(temporary) / "Execvori 中文 空格/resources"
            resources.mkdir(parents=True)
            for name in ("runtime", "server"):
                shutil.copytree(args.resources / name, resources / name)
            for name, options in [("original-absolute", {}), ("original-relative-jar", {"relative_jar": True})]:
                observation = diagnostic.probe(resources, False, **options)
                observation["case"] = name
                result["probes"].append(observation)
            result["manifest"] = enable_utf8_manifest(resources / "runtime/bin/java.exe", args.output.parent)
            observation = diagnostic.probe(resources, False, unicode_data=True)
            observation["case"] = "utf8-manifest-absolute-and-unicode-database"
            result["probes"].append(observation)
    except Exception as error:
        result["experimentError"] = str(error)
        raise
    finally:
        args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(result, indent=2), flush=True)


if __name__ == "__main__":
    main()

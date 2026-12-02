#!/usr/bin/env python3
"""Capture an installed desktop JVM's startup failure without changing launcher policy."""

import argparse
import json
import os
from pathlib import Path
import queue
import subprocess
import tempfile
import threading


def verbatim(path):
    text = str(path.resolve())
    if os.name != "nt" or text.startswith("\\\\?\\"):
        return text
    return "\\\\?\\UNC\\" + text[2:] if text.startswith("\\\\") else "\\\\?\\" + text


def probe(resources, extended, *, relative_jar=False, unicode_data=False):
    java = resources / ("runtime/bin/java.exe" if os.name == "nt" else "runtime/bin/java")
    jar = resources / "server/execvori-server.jar"
    path_arg = verbatim if extended else lambda path: str(path.resolve())
    output = {"pathForm": "verbatim" if extended else "normal"}
    with tempfile.TemporaryDirectory(prefix="execvori-native-diagnostic-") as temporary:
        data = Path(temporary) / "database 中文" if unicode_data else Path(temporary)
        data.mkdir(exist_ok=True)
        database = data / "execvori.db"
        argv = [path_arg(java), "-jar", jar.name if relative_jar else path_arg(jar),
                "--server.address=127.0.0.1", "--server.port=0",
                "--execvori.desktop.enabled=true", f"--execvori.database.path={database}",
                "--spring.main.banner-mode=off", "--logging.level.root=ERROR"]
        output["argv"] = argv
        process = subprocess.Popen(argv, cwd=jar.parent if relative_jar else data,
                                   stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=subprocess.PIPE, creationflags=0x08000000 if os.name == "nt" else 0)
        ready = queue.Queue()
        streams = {"stdout": bytearray(), "stderr": bytearray()}

        def drain(name, pipe):
            for line in iter(pipe.readline, b""):
                # No model, credentials or user task is supplied. Still bound diagnostic output.
                if len(streams[name]) < 32768 and not line.startswith(b"Picked up "):
                    streams[name].extend(line[:32768 - len(streams[name])])
                if line.startswith(b"EXECVORI_DESKTOP_READY="):
                    ready.put(True)
            if name == "stdout":
                ready.put(False)

        readers = [threading.Thread(target=drain, args=(name, getattr(process, name)), daemon=True)
                   for name in streams]
        for reader in readers:
            reader.start()
        try:
            output["ready"] = ready.get(timeout=60)
        except queue.Empty:
            output["ready"] = False
            output["timeout"] = True
        process.stdin.close()
        try:
            output["exitCode"] = process.wait(timeout=35)
        except subprocess.TimeoutExpired:
            # This process owns a fresh empty database and was never submitted a run.
            process.terminate()
            output["exitCode"] = process.wait(timeout=5)
            output["forcedDiagnosticCleanup"] = True
        for reader in readers:
            reader.join(timeout=5)
        output["databaseExists"] = database.is_file()
        output.update({name: bytes(value).decode("utf-8", errors="replace") for name, value in streams.items()})
    return output


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--resources", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    resources = args.resources.resolve(strict=True)
    results = [probe(resources, False)]
    if os.name == "nt":
        results.append(probe(resources, True))
    args.output.write_text(json.dumps(results, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(results, indent=2))


if __name__ == "__main__":
    main()

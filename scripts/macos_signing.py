"""Mac development signing: repair invalid runtime signatures before inventory hashing."""
from pathlib import Path
import stat
import subprocess


def macho_paths(runtime: Path):
    paths = []
    for path in sorted(runtime.rglob("*")):
        if path.is_symlink() or not path.is_file():
            continue
        result = subprocess.run(["file", "-b", str(path)], check=True,
                                capture_output=True, text=True, timeout=30)
        if result.stdout.startswith("Mach-O"):
            paths.append(path)
    if runtime / "bin/java" not in paths:
        raise ValueError("The bundled macOS runtime has no Mach-O Java launcher")
    return paths


def verify_runtime_signatures(runtime: Path):
    for path in macho_paths(runtime):
        subprocess.run(["codesign", "--verify", "--strict", str(path)],
                       check=True, timeout=60)


def repair_runtime_signatures(runtime: Path):
    # jlink can produce or alter native binaries. Seal them before computing
    # the immutable resource inventory. Keep valid existing vendor signatures.
    paths = macho_paths(runtime)
    repaired = 0
    for path in paths:
        probe = subprocess.run(["codesign", "--verify", "--strict", str(path)],
                               capture_output=True, timeout=60)
        if probe.returncode:
            path.chmod(path.stat().st_mode | stat.S_IWUSR)
            subprocess.run(["codesign", "--force", "--sign", "-", "--timestamp=none", str(path)],
                           check=True, timeout=60)
            repaired += 1
        subprocess.run(["codesign", "--verify", "--strict", str(path)], check=True, timeout=60)
    print(f"Verified {len(paths)} macOS runtime signatures; repaired {repaired} before inventory hashing")

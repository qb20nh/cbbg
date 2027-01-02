"""Repeat just the one-CPU modern Forge preparation outside the compiler trace."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time

import cache_scan_probe as scan

GROUPS = (("1.21.11-forge",), ("1.21.1-forge",), ("26.4-forge", "26.2-forge"),
          ("26.3-forge", "26.1.2-forge"))
ORDERS = ("ARGLP", "RLAPG", "LPRGA", "PGLAR")


def locked(owners):
    pins = {}
    versions = {target.removesuffix("-forge") for target in owners}
    for target in owners:
        lock = json.loads(Path(f"runtime-locks/{target}-linux-x86_64.json").read_bytes())
        for name, digest in lock["files"].items():
            if name.startswith("libraries/") and name.endswith((".jar", ".zip")):
                # Test both Mavenizer repositories without a previous build's path index.
                for repo in ("mojang", "forge"):
                    key = repo + "/" + name.removeprefix("libraries/")
                    assert pins.setdefault(key, digest) == digest
    for line in Path("build-config/forge-modern/mavenizer.sha256").read_text().splitlines():
        if line and not line.startswith("#"):
            digest, name, targets = line.split()
            if versions.intersection(targets.split(",")):
                assert pins.setdefault(name, digest) == digest
    return pins


def stage(pins):
    base = scan.GRADLE / "caches"
    copies = set()
    for name, digest in pins.items():
        assert re.fullmatch(r"(?:mojang|forge|mcp-tools)/[a-zA-Z0-9_+./-]+\.(?:jar|zip)", name)
        assert ".." not in name and "//" not in name and re.fullmatch("[0-9a-f]{64}", digest)
        _, *group, artifact, version, filename = name.split("/")
        assert group and all(x not in ("", ".") for x in name.split("/"))
        directory = base / "modules-2/files-2.1" / ".".join(group) / artifact / version
        dest = base / scan.LOADER_DIRS["mavenizer"] / "maven" / name
        sidecar = Path(str(dest) + ".sha1")
        if dest.exists() or sidecar.exists() or directory.resolve() != directory:
            continue
        assert dest.resolve() == dest and sidecar.resolve() == sidecar
        for path in sorted(directory.glob("*/" + filename)):
            if path.is_file() and path.resolve() == path and scan.file_digest(path) == digest:
                dest.parent.mkdir(parents=True, exist_ok=True)
                with dest.open("xb") as out, path.open("rb") as src:
                    shutil.copyfileobj(src, out)
                assert scan.file_digest(dest) == digest
                # Mavenizer expects a SHA-1 companion. Validation above uses the repository's SHA-256 pin.
                with sidecar.open("x") as out, dest.open("rb") as src:
                    out.write(hashlib.file_digest(src, "sha1").hexdigest())
                copies.add(str(dest.relative_to(base)))
                break
    return copies


def command(root, target, cpu):
    return ["taskset", "--cpu-list", str(cpu), str(root / "gradlew"), "-p", str(root / "build-config/forge-modern"),
            "--no-daemon", "--no-watch-fs", "--project-cache-dir", str(root / ".gradle/codeql" / target),
            "-Ptarget=" + target, "--max-workers=1", "compileJava", "--rerun-tasks", "--no-build-cache", "--dry-run"]


def marker(marks, msg, t):
    if msg.startswith("Retrying Forge Maven download once:"):
        marks["retries"] = marks.get("retries", 0) + 1
    elif m := re.match(r"Preparing (\d+) missing Forge Mavenizer inputs for ", msg):
        marks.update(pins=int(m[1]), pin_start=t)
    elif msg.startswith("Minecraft Mavenizer "):
        marks.setdefault("start", t)
    elif msg.startswith("Minecraft Maven has finished, took "):
        marks["end"] = t
    elif msg in scan.MAVEN_STAGES:
        marks.setdefault(msg, t)
    elif m := re.fullmatch(r"download\[[0-9.]+]\[(client|server)]", msg):
        marks[m[1]] = t
    elif msg.startswith("BUILD SUCCESSFUL"):
        marks["success"] = t


def measure(target, cpu, mode, slot):
    root = Path.cwd() / ".gradle/codeql-results/sources" / target
    assert not root.exists()
    subprocess.run(["git", "checkout-index", "--all", "--prefix=" + str(root) + "/"], check=True)
    env = os.environ.copy()
    env["JAVA_HOME"] = env["JAVA_HOME_25_X64"]
    env["JAVA_TOOL_OPTIONS"] = (env.get("JAVA_TOOL_OPTIONS", "") + " -XX:TieredStopAtLevel=1").strip()
    marks, counts = {}, {}
    started, received, cpu_start = time.monotonic(), scan.net_bytes(), scan.cpu_time()
    with subprocess.Popen(command(root, target, cpu), cwd=root, env=env, text=True, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, errors="replace") as child:
        for row in child.stdout:
            line = row.strip()
            marker(marks, line, round(time.monotonic() - started, 3))
            for phase in ("pin_start", "start", "end"):
                if phase in marks and phase not in counts:
                    counts[phase] = scan.net_bytes() - received
            for key in ("Could not GET", "timed out", "FAILED", "No space left", "OutOfMemoryError"):
                if key in line:
                    counts[key] = counts.get(key, 0) + 1
    scan.emit("preparation", target=target, mode=mode, slot=slot, marks=marks, counts=counts, status=child.returncode,
              elapsed=round(time.monotonic() - started, 3), received=scan.net_bytes() - received,
              cpu_s=round(scan.cpu_time() - cpu_start, 3))
    return child.returncode == 0 and "success" in marks


def prepared_jars():
    root = scan.GRADLE / "caches" / scan.LOADER_DIRS["mavenizer"] / "forge"
    files = {}
    for jar in sorted(root.rglob("*.jar")):
        if not jar.is_file():
            continue
        assert jar.resolve() == jar
        files[str(jar.relative_to(root))] = scan.file_digest(jar)
    assert files
    return files


def main():
    scan.clean_runner_checkout()
    assert os.environ["MODULES_VERIFIED"] == "true"
    assert scan.GRADLE == Path("/home/runner/.gradle") and scan.GRADLE.resolve() == scan.GRADLE
    assert not scan.SEED.exists()
    cpus = sorted(os.sched_getaffinity(0))
    targets = os.environ["TARGETS"].split(",")
    owners = GROUPS[scan.BATCH - 1]
    found = {t["id"] for t in json.loads(Path("targets.json").read_bytes())["targets"]
             if t["id"] in targets and t["buildProfile"] == "forge-modern"}
    assert set(owners) == found and len(cpus) == 4
    half = ORDERS[scan.BATCH - 1]
    order = "T" + half + half[::-1]
    scan.emit("setup", order=order, targets=targets, owners=owners, cpu=cpus[0],
              java=Path(os.environ["JAVA_HOME_25_X64"]).parent.name)
    baseline = prepared_jars()
    scan.GRADLE.rename(scan.SEED)
    ok = True
    for slot, mode in enumerate(order):
        scan.clean_runner_checkout()
        scan.reset("A")
        if mode == "L":
            start = time.monotonic()
            copies = stage(locked(owners))
            elapsed = time.monotonic() - start
            learned = {entry[1] for entry in json.loads(manifest[0])}
            scan.emit("local", copies=len(copies), matched=len(learned & copies), slot=slot,
                      copy_bytes=sum((scan.GRADLE / "caches" / path).stat().st_size for path in copies),
                      import_ms=round(elapsed * 1000))
        elif mode in "RPG":
            scan.import_mavenizer(mode, manifest)
        assert prepared_jars() == baseline
        for target in owners:
            if not measure(target, cpus[0], mode, slot):
                ok = False
        end = prepared_jars()
        scan.emit("outputs", mode=mode, slot=slot, jars=len(end), seed_jars=len(baseline),
                  original=sum(end.get(k) == v for k, v in baseline.items()),
                  digest=hashlib.sha256(json.dumps(end, sort_keys=True).encode()).hexdigest())
        if mode == "T":
            assert ok
            manifest = scan.stage_mavenizer(targets, full=False)
            assert json.loads(manifest[0])
    assert ok


if __name__ == "__main__":
    main()

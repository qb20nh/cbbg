"""Matched cache trials on copies of a single restored Gradle home, only on the hosted runner."""
from collections import Counter
from concurrent.futures import ThreadPoolExecutor, wait
import hashlib
import json
import os
from pathlib import Path
import re
import resource
import shutil
import subprocess
import sys
import time
import traceback

from codeql_benchmark import BATCH, CLI, SCAN, signature


SOURCE = "8bf9fa3507bebc21b054d2818d0d98fffebdbadd"
# Alternate the order within each runner and counterbalance positions across batches.
ORDERS = ("AFOWFA", "FAOWAF", "FAWOAF", "AFWOFA")
GRADLE = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
SEED = GRADLE.with_name(".cache-seed")
VERSIONS = ("8.14.9", "9.9.4")
PREFIX = re.compile(r"^\[B(\d+) CPU(\d+) ([\w.+-]+)(?:\] CodeQL: .* \(([\w-]+)\)| (trace|prepare|init|finalize|analyze)\] (.*))")
REQUIRED = {":compileJava", ":core:compileJava", ":cbbg-utilities:compileJava"}
TASK = re.compile(r"> Task (:[\w.:-]*:compileJava|:compileJava)(?:\s+(\S+))?$")
MAVEN_STAGES = {"downloadLauncherManifest", "extra[client]", "listLibraries", "stripClient", "extractServer",
                "stripServer", "merge", "modifyAccess", "decompile", "patch", "Classes", "Metadata"}


def emit(kind, **data):
    print("MEASURE " + json.dumps(dict(kind=kind, batch=BATCH, **data), separators=(",", ":")), flush=True)


def compiler_sizes(home):
    results = {}
    for version in VERSIONS:
        for name in ("jarAnalysis", "classAnalysis"):
            f = home / "caches" / version / "javaCompile" / (name + ".bin")
            results[version + "/" + name] = f.stat().st_size if f.is_file() else 0
    return results


def reset(mode):
    if GRADLE.exists():
        assert GRADLE.is_dir() and GRADLE.resolve() == GRADLE
        shutil.rmtree(GRADLE)
    shutil.copytree(SEED, GRADLE, symlinks=True)
    for version in VERSIONS:
        root = GRADLE / "caches" / version / "javaCompile"
        assert root.resolve() == root
        if mode == "J":
            (root / "jarAnalysis.bin").unlink()
        elif mode in "NF":
            shutil.rmtree(root)
    if mode == "F":
        init = GRADLE / "init.d/cbbg-nonincremental.gradle"
        assert not init.exists() and init.resolve() == init
        init.write_text("allprojects { tasks.withType(JavaCompile).configureEach { options.incremental = false } }\n")


def observe(rows, line, t):
    match = PREFIX.match(line)
    if not match:
        return
    batch, cpu, target, profile, stage, text = match.groups()
    assert int(batch) == BATCH
    if profile:
        assert target not in rows
        rows[target] = dict(target=target, profile=profile, cpu=int(cpu), start=t, tasks=[], queries=[], heap=0)
        return
    row = rows[target]
    assert row["cpu"] == int(cpu)
    if stage == "prepare" and row["profile"] == "forge-modern":
        label = text.strip()
        marks = row.setdefault("maven", {})
        if label in MAVEN_STAGES:
            marks.setdefault(label, t)
        elif label.startswith("Minecraft Mavenizer "):
            marks.setdefault("start", t)
        elif label.startswith("Minecraft Maven has finished, took "):
            marks["end"] = t
        elif m := re.fullmatch(r"download\[[0-9.]+]\[(client|server)]", label):
            marks[m[1]] = t
        elif m := re.match(r"Preparing (\d+) missing Forge Mavenizer inputs for ", label):
            marks["missing"] = int(m[1])
    elif stage == "trace":
        if text in ("started", "finished"):
            row[text] = t
        elif m := TASK.search(text):
            if not m[2]:
                row["tasks"].append(m[1])
    elif stage == "analyze":
        row.setdefault("analyze", t)
        row["end"] = t
        if text.startswith("Starting evaluation of "):
            row["queries"].append(text.strip())
            row.setdefault("first", t)
        if text.startswith("Shutting down query evaluator."):
            row["shutdown"] = t
        if text.startswith("Not caching stages during query-loading"):
            row["heap"] += 1


def check_reports(mode, targets, rows):
    plan = json.loads((SCAN / "plan.json").read_bytes())
    assert sorted(r["id"] for r in plan) == sorted(targets) == sorted(rows)
    reports = {p.stem for p in (SCAN / "sarif").glob("*.sarif")}
    expected = {r["id"]: r["category"] for r in plan}
    if "/language:java-kotlin" in expected.values():
        expected["26.2-fabric-target"] = "/language:java-kotlin/target:26.2-fabric"
    assert reports == set(expected)
    comparisons = {}
    for name, category in expected.items():
        row = rows[name.removesuffix("-target")]
        assert REQUIRED.issubset(row["tasks"])
        report = SCAN / "sarif" / (name + ".sarif")
        run, = json.loads(report.read_bytes())["runs"]
        assert run["automationDetails"]["id"].rstrip("/") == category
        stats = signature(report, row["queries"])
        tasks = sorted(row["tasks"])
        comparisons[name] = [stats, tasks]
        emit("coverage", mode=mode, name=name, tasks=tasks, **stats)
    for row in rows.values():
        marks = [row[k] for k in ("start", "started", "finished", "analyze", "first", "shutdown", "end")]
        assert marks == sorted(marks)
        times = dict(zip(("prepare", "trace", "finalize", "load", "eval", "export"),
                         [round(y - x, 3) for x, y in zip(marks, marks[1:])]))
        emit("target", mode=mode, **{k: row[k] for k in ("target", "profile", "cpu", "start", "end", "heap")}, **times)
        if "maven" in row:
            emit("maven", mode=mode, target=row["target"], marks=row["maven"])
    return comparisons


def net_bytes():
    return sum(int(line.split(":")[1].split()[0]) for line in Path("/proc/net/dev").read_text().splitlines()
               if ":" in line and line.split(":")[0].strip() != "lo")


def cpu_time():
    usage = resource.getrusage(resource.RUSAGE_CHILDREN)
    return usage.ru_utime + usage.ru_stime


def scan(mode, targets):
    rows = {}
    args = ["./gradlew", "--no-daemon", "--max-workers=4", "codeqlScan", "-PcodeqlParallel=true",
            f"-PcodeqlExecutable={CLI}", "-PcodeqlLegacyTarget=26.2-fabric", f"-PcodeqlBatch={BATCH}"]
    start_cpu, received, started = cpu_time(), net_bytes(), time.monotonic()
    with subprocess.Popen(args, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, errors="replace") as proc:
        signals = Counter()
        for line in proc.stdout:
            observe(rows, line.strip(), round(time.monotonic() - started, 3))
            for reason in ("Could not resolve", "Could not GET", "OutOfMemoryError", "No space left",
                           "timed out", "FAILED", "Exception", "BUILD SUCCESSFUL"):
                if reason in line:
                    signals[reason] += 1
    elapsed = round(time.monotonic() - started, 3)
    emit("run", mode=mode, elapsed=elapsed, cpu_s=round(cpu_time() - start_cpu, 3),
         received=net_bytes() - received, status=proc.returncode, signals=signals, sizes=compiler_sizes(GRADLE))
    assert proc.returncode == 0
    return check_reports(mode, targets, rows)


def transforms(root):
    # Compare by path and content locally. Publish only counts and byte totals.
    files = {}
    for version in VERSIONS:
        base = root / "caches" / version / "transforms"
        for path in base.rglob("*"):
            if not path.is_file() or path.is_symlink() or path.suffix == ".lock":
                continue
            with path.open("rb") as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
            files[str(path.relative_to(root))] = (digest, path.stat().st_size)
    return files


def changes(mode, original, current):
    added = {n for n, v in current.items() if original.get(n) != v}
    lost = {n for n, v in original.items() if current.get(n) != v}
    known = {v for v in original.values()}
    names = {Path(n).name for n in original}
    stats = Counter()
    for n in added:
        digest, size = current[n]
        stats["bytes"] += size
        if (digest, size) in known:
            stats["repeated"] += size
        if Path(n).name in names:
            stats["same_basename"] += size
        if n.endswith(".jar"):
            stats["jar_bytes"] += size
        if "instrumented" in n:
            stats["instrumented"] += size
        if "analysis" in n:
            stats["analysis"] += size
        if re.search(r"(?i)(minecraft|forge|fabric|loom|mcp)", n):
            stats["game_related"] += size
    emit("transforms", mode=mode, total=len(current), added=len(added), lost=len(lost),
         lost_bytes=sum(original[n][1] for n in lost), **stats)


def clean_runner_checkout():
    # Only disposable outputs of this job can be removed. Do not touch a developer checkout.
    assert os.environ.get("GITHUB_ACTIONS") == "true" and os.environ["GITHUB_REPOSITORY"] == "qb20nh/cbbg"
    assert os.environ["GITHUB_REF"] == "refs/heads/bench/codeql-evaluator-249"
    assert Path.cwd() == Path(os.environ["GITHUB_WORKSPACE"]) == Path("/home/runner/work/cbbg/cbbg")
    assert subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip() == SOURCE
    subprocess.run(["git", "diff", "--quiet", "HEAD"], check=True)
    subprocess.run(["git", "clean", "-fdxq"], check=True)


LOADER_DIRS = {
    "fabric": "fabric-loom",
    "neoform": "neoformruntime",
    "classic": "forge_gradle",
    "mavenizer": "minecraftforge/forgegradle/mavenizer/caches",
}
WARM = Path(os.environ["RUNNER_TEMP"]) / "loader-reuse"


def file_digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def loader_files(label):
    base = GRADLE / "caches"
    stem = base / LOADER_DIRS[label]
    for path in stem.rglob("*"):
        relative = path.relative_to(base)
        if not path.is_file() or path.resolve() != path or path.name.endswith((".lock", ".lck")):
            continue
        if label == "classic" and path.is_relative_to(stem / "minecraft_user_repo"):
            continue
        if label == "mavenizer" and path.is_relative_to(stem / "forge"):
            continue
        if (SEED / "caches" / relative).exists():
            continue
        yield relative, path


def stage_loaders(groups=None):
    # Discard these local streams at the end of the runner. Do not add a GitHub cache entry.
    WARM.mkdir()
    manifest = {}
    if groups is None:
        groups = {label: sorted(loader_files(label)) for label in LOADER_DIRS}
    for label, files in groups.items():
        if not files:
            continue
        names = b"".join(os.fsencode(n) + b"\0" for n, _ in files)
        archive = WARM / (label + ".tar.zst")
        start = time.monotonic()
        subprocess.run(["tar", "--posix", "-cf", archive, "--use-compress-program", "zstdmt",
                        "--null", "--no-recursion", "--files-from", "-"], cwd=GRADLE / "caches",
                       input=names, check=True, stderr=subprocess.PIPE)
        elapsed = time.monotonic() - start
        manifest[label] = {n: (p.stat().st_size, file_digest(p)) for n, p in files}
        emit("loader", group=label, files=len(files), raw=sum(v[0] for v in manifest[label].values()),
             packed=archive.stat().st_size, pack_ms=round(elapsed * 1000))
    return manifest


def warm_loaders(manifest):
    base = GRADLE / "caches"
    for label, entries in manifest.items():
        assert all(not (base / n).exists() and (base / n).resolve() == base / n for n in entries)
        start = time.monotonic()
        subprocess.run(["tar", "-xf", WARM / (label + ".tar.zst"), "--keep-old-files",
                        "--use-compress-program", "unzstd"], cwd=base, check=True, stderr=subprocess.PIPE)
        end = time.monotonic()
        assert all(file_digest(base / n) == sha for n, (_, sha) in entries.items())
        emit("restore", group=label, unpack_ms=round(1000 * (end - start)),
             check_ms=round(1000 * (time.monotonic() - end)))


def osv_loaders(manifest):
    sys.path.insert(0, str(Path.cwd() / ".github/scripts"))
    import osv_cache

    assert osv_cache.CACHE == GRADLE / "caches"
    start = time.monotonic()
    osv_cache.restore()
    # Classic Forge must run its injection compiler again inside the trace.
    classic = GRADLE / "caches/forge_gradle/minecraft_user_repo"
    if classic.exists():
        assert classic.resolve() == classic
        shutil.rmtree(classic)
    emit("osv", import_ms=round(1000 * (time.monotonic() - start)))
    for label in ("fabric", "neoform", "classic"):
        matched = manifest.get(label, {})
        files = {n: p.stat().st_size for n, p in loader_files(label)}
        same = [n for n, length in files.items() if n in matched and matched[n][0] == length
                and file_digest(GRADLE / "caches" / n) == matched[n][1]]
        emit("overlap", group=label, files=len(files), raw=sum(files.values()),
             same_files=len(same), same_bytes=sum(files[n] for n in same))


def mavenizer_pins(targets):
    catalog = json.loads(Path("targets.json").read_bytes())["targets"]
    owners = [t for t in catalog if t["id"] in targets and t["buildProfile"] == "forge-modern"]
    assert 1 <= len(owners) <= 2
    pins = set()
    for target in owners:
        lock = json.loads(Path(f"runtime-locks/{target['id']}-linux-x86_64.json").read_bytes())
        pins.update((Path(name).name, digest) for name, digest in lock["files"].items()
                    if name.endswith((".jar", ".zip")))
        for line in Path("build-config/forge-modern/mavenizer.sha256").read_text().splitlines():
            if line and not line.startswith("#"):
                digest, name, versions = line.split()
                if target["minecraft"] in versions.split(","):
                    pins.add((Path(name).name, digest))
    return pins


def stage_mavenizer(targets, full=True):
    # Separate files already in the verified input tree from additional, independently pinned downloads.
    pins = mavenizer_pins(targets)
    names = {name for name, _ in pins}
    source = SEED / "caches"
    modules = {}
    for path in sorted((source / "modules-2/files-2.1").rglob("*")):
        if path.name in names and path.is_file() and path.resolve() == path:
            modules[path.name, file_digest(path)] = path.relative_to(source)
    files = sorted(loader_files("mavenizer"))
    root = Path(LOADER_DIRS["mavenizer"])
    paths = dict(files)
    copies, extra, generated = [], [], []
    for dest, path in files:
        if dest.is_relative_to(root / "mcp") and dest.suffix == ".jar":
            marker = Path(str(dest) + ".cache")
            if marker in paths:
                generated.extend([(dest, path), (marker, paths[marker])])
        if not dest.is_relative_to(root / "maven") or dest.name not in names:
            continue
        identity = dest.name, file_digest(path)
        if identity not in pins:
            continue
        sidecar = Path(str(dest) + ".sha1")
        if identity in modules:
            # Retain Mavenizer's small sidecar only for a byte-exact, SHA-256-pinned JAR or ZIP.
            metadata = paths[sidecar].read_text() if sidecar in paths else ""
            assert not metadata or re.fullmatch("[a-f0-9A-F]{40}", metadata)
            copies.append((str(modules[identity]), str(dest), identity[1], metadata))
        else:
            extra.append((dest, path))
            if sidecar in paths:
                extra.append((sidecar, paths[sidecar]))
    index = json.dumps(copies, separators=(",", ":")).encode()
    emit("reuse", copies=len(copies), index=len(index), pins=sum(d.suffix != ".sha1" for d, _ in extra),
         generated=len(generated) // 2, copy_bytes=sum((source / row[0]).stat().st_size for row in copies),
         extra_bytes=sum(path.stat().st_size for _, path in extra))
    groups = {"pins": extra, "mcp": generated}
    if full:
        groups["mavenizer"] = files
    archives = stage_loaders(groups)
    assert not full or "mavenizer" in archives
    return index, archives


def import_mavenizer(mode, staged):
    index, archives = staged
    base = GRADLE / "caches"
    started = time.monotonic()
    assert mode in ("R", "P", "G", "M")
    if mode in ("R", "P", "G"):
        for src, dest, expected, metadata in json.loads(index):
            original, copy = base / src, base / dest
            assert original.resolve() == original and copy.resolve() == copy and not copy.exists()
            assert file_digest(original) == expected
            copy.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(original, copy)
            assert file_digest(copy) == expected
            if metadata:
                with Path(str(copy) + ".sha1").open("x") as output:
                    output.write(metadata)
    group = {"P": "pins", "G": "mcp", "M": "mavenizer"}.get(mode)
    if group in archives:
        warm_loaders({group: archives[group]})
    emit("import", mode=mode, import_ms=round(1000 * (time.monotonic() - started)))


def main():
    clean_runner_checkout()
    assert os.environ["MODULES_VERIFIED"] == "true"
    assert GRADLE == Path("/home/runner/.gradle") and GRADLE.resolve() == GRADLE and not SEED.exists()
    targets = os.environ["TARGETS"].split(",")
    mavenizer = sys.argv[1:] == ["--mavenizer"]
    assert not mavenizer or BATCH == 4
    order = "ARPGMMGPRA" if mavenizer else ORDERS[BATCH - 1]
    sizes = compiler_sizes(GRADLE)
    emit("setup", order=order, sizes=sizes, cpus=sorted(os.sched_getaffinity(0)), targets=targets)
    assert len(os.sched_getaffinity(0)) == 4 and all(sizes.values())
    GRADLE.rename(SEED)
    before = transforms(SEED)
    assert before
    results = []
    manifest = None
    with ThreadPoolExecutor(max_workers=1) as pool:
        for mode in order:
            clean_runner_checkout()
            if mavenizer:
                reset("A")
                if mode != "A":
                    import_mavenizer(mode, manifest)
            else:
                reset("F" if mode in "OW" else mode)
            if mode == "O":
                osv_loaders(manifest)
            if mode == "W":
                warm_loaders(manifest)
            emit("begin", mode=mode, free=shutil.disk_usage(GRADLE).free, sizes=compiler_sizes(GRADLE))
            job = pool.submit(scan, mode, targets)
            mem, disk = [], []
            while True:
                mem.append(int(re.search(r"MemAvailable:\s+(\d+)", Path("/proc/meminfo").read_text())[1]) // 1024)
                disk.append(shutil.disk_usage(GRADLE).free // 2**20)
                if wait([job], timeout=2).done:
                    break
            emit("resources", mode=mode, available_mib=min(mem), disk_mib=min(disk))
            try:
                results.append((mode, job.result()))
            except Exception as exc:
                emit("failure", mode=mode, reason=type(exc).__name__, lines=[x.lineno for x in traceback.extract_tb(exc.__traceback__)])
            changes(mode, before, transforms(GRADLE))
            if manifest is None:
                assert results and mode in "AF"
                manifest = stage_mavenizer(targets) if mavenizer else stage_loaders()
                assert manifest
    assert len(results) == len(order)
    reference = next(stats for mode, stats in results if mode == "A")
    for mode, result in results:
        matches = sum(stats == reference[name] for name, stats in result.items())
        emit("verified", mode=mode, matches=matches, reports=len(result))
    assert all(result == reference for _, result in results)


if __name__ == "__main__":
    main()

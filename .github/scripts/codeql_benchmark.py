#!/usr/bin/env python3
"""One-off Java scan experiment for #249. No changes to the production Gradle task."""

from collections import Counter
from concurrent.futures import ThreadPoolExecutor, wait
import hashlib
import json
import os
from pathlib import Path
import queue
import re
import resource
import shutil
import subprocess
import sys
import tempfile
import time


# (workers, CLI threads per worker, analysis memory in MB)
TRIALS = {"A": (4, 1, 2560), "Q": (4, 1, 3328), "C": (2, 2, 5120), "E": (4, 1, 2560)}
ORDERS = ("AQEC", "QCAE", "CEQA", "EACQ")
PROFILES = ("26.4-fabric", "26.1.2-neoforge", "26.4-forge", "1.12.2-forge")
CLI = os.environ["CODEQL_EXECUTABLE"]
BATCH = int(os.environ["BATCH"])
ROOT = Path(os.environ["RUNNER_TEMP"]) / "codeql-experiment"
SCAN = Path(".gradle/codeql-results")


def emit(kind, **fields):
    print("BENCH " + json.dumps(dict(kind=kind, batch=BATCH, **fields), separators=(",", ":")), flush=True)


def signature(path, queries):
    # Compare identities of extracted files, not just a count or an empty result set.
    run, = json.loads(path.read_bytes())["runs"]
    invocation, = run["invocations"]
    if not invocation["executionSuccessful"] or len(queries) != 80 or len(set(queries)) != 80:
        raise ValueError("Incomplete CodeQL analysis")
    files = sorted(location["physicalLocation"]["artifactLocation"]["uri"]
                   for item in invocation["toolExecutionNotifications"]
                   if item.get("descriptor", {}).get("id") == "java/diagnostics/successfully-extracted-files"
                   for location in item["locations"])
    if not files:
        raise ValueError("No successfully extracted files")
    fields = [run["automationDetails"], sorted(queries), files,
              sorted(rule["id"] for rule in run["tool"]["driver"]["rules"]), run["results"]]
    return dict(digest=hashlib.sha256(json.dumps(fields, sort_keys=True).encode()).hexdigest(),
                extracted=len(files), unpacked=sum("/tmp/.cache/expanded/" in uri for uri in files),
                queries=len(queries), results=len(run["results"]))


def analyze(args, label, cpus, profile=False):
    mode = label[-1]
    _, threads, ram = TRIALS[mode]
    target = Path(args[2]).name
    report = Path(next(arg.split("=", 1)[1] for arg in args if arg.startswith("--output=")))
    args = [arg for arg in args if not arg.startswith(("--threads=", "--ram="))]
    args.extend([f"--threads={threads}", f"--ram={ram}"])
    if profile:
        args.extend([f"--evaluator-log={ROOT}/events.jsonl", "--evaluator-log-minify"])
    env = os.environ.copy()
    if mode in ("E", "Q"):
        # The nested Gradle compile already uses this setting. Test it only on analysis here.
        env["JAVA_TOOL_OPTIONS"] = (env.get("JAVA_TOOL_OPTIONS", "") + " -XX:TieredStopAtLevel=1").strip()
    queries = []
    times = {}
    log = ROOT / label / (target + ".log")
    start = time.monotonic()
    cmd = ["taskset", "-c", ",".join(map(str, cpus)), CLI, *args]
    with log.open("w") as dest, subprocess.Popen(cmd, env=env, text=True, stdout=subprocess.PIPE,
                                                 stderr=subprocess.STDOUT) as proc:
        for line in proc.stdout:
            elapsed = round(time.monotonic() - start, 3)
            dest.write(line)
            if line.startswith("Starting evaluation of "):
                queries.append(line.strip())
                times.setdefault("first", elapsed)
            elif line.startswith("Shutting down query evaluator."):
                times["shutdown"] = elapsed
            elif line.startswith("Not caching stages during query-loading"):
                times["heap_warning_mb"] = int(re.search(r"(\d+) MB", line)[1])
            elif "Evaluation done" in line and "OverlyLargeRange.bqrs" in line:
                times["range"] = re.search(r"eval ([^\]]+)", line)[1]
    times["seconds"] = round(time.monotonic() - start, 3)
    if proc.returncode:
        emit("cli-error", label=label, target=target, code=proc.returncode, **times)
        print(log.read_text()[-3000:], file=sys.stderr)
        raise subprocess.CalledProcessError(proc.returncode, cmd)
    if not label.startswith("replay-"):
        usage = resource.getrusage(resource.RUSAGE_CHILDREN)
        times["cpu_seconds"] = round(usage.ru_utime + usage.ru_stime, 3)
        times["peak_mib"] = round(usage.ru_maxrss / 1024)
    stats = signature(report, queries)
    reference = ROOT / "warm-A" / (target + ".json")
    if label == "warm-A":
        reference.write_text(json.dumps(stats))
    elif stats != json.loads(reference.read_text()):
        raise ValueError(f"{target} scope or results changed in {label}: {stats}")
    emit("analysis", label=label, target=target, cpus=cpus, ram=ram, **times, **stats)


def wrapper(args):
    # Gradle pins each worker to the first CPU in its slot. Keep the Forge preparation unchanged.
    anchor, = os.sched_getaffinity(0)
    cpus = next(group for group in json.loads(os.environ["SLOTS"]) if group[0] == anchor)
    os.sched_setaffinity(0, cpus)
    if args[1] != "analyze":
        if args[1] == "finalize":
            args = [f"--threads={len(cpus)}" if x.startswith("--threads=") else x for x in args]
        os.execv(CLI, [CLI, *args])
    label = os.environ["TRIAL"]
    target = Path(args[2]).name
    if label == "warm-A":
        shutil.copytree(args[2], ROOT / "databases" / target)
        (ROOT / label / (target + ".args")).write_text(json.dumps(args))
    analyze(args, label, cpus, label == "warm-A" and target == PROFILES[BATCH - 1])


def scan(label, slots, targets):
    (ROOT / label).mkdir()
    # Production starts without ForgeGradle's patched jars. Reusing one skips the
    # injection compiler, changing the set of extracted files on the next scan.
    home = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
    classic = home / "caches/forge_gradle/minecraft_user_repo"
    if classic.exists():
        if label == "warm-A":
            raise ValueError("Expected an empty classic Forge output directory")
        shutil.move(classic, ROOT / label / "previous-classic")
    env = dict(os.environ, TRIAL=label, SLOTS=json.dumps(slots))
    start = time.monotonic()
    subprocess.run(["./gradlew", "--no-daemon", f"--max-workers={len(slots)}", "codeqlScan",
                    "-PcodeqlParallel=true", f"-PcodeqlExecutable={Path(__file__).resolve()}",
                    "-PcodeqlLegacyTarget=26.2-fabric", f"-PcodeqlBatch={BATCH}"], env=env, check=True)
    elapsed = time.monotonic() - start
    rows = json.loads((SCAN / "plan.json").read_bytes())
    expected = {row["id"] for row in rows}
    reports = {p.stem for p in (SCAN / "sarif").glob("*.sarif")}
    if any(row["category"] == "/language:java-kotlin" for row in rows):
        expected.add("26.2-fabric-target")
    if reports != expected or sorted(row["id"] for row in rows) != sorted(targets):
        raise ValueError("Unexpected report or target set")
    emit("batch", label=label, seconds=round(elapsed, 3), targets=len(rows), reports=len(reports))


def replay(label, slots, targets):
    # Each trial starts with the same finalized databases, before any queries ran.
    out = ROOT / label
    out.mkdir()
    pending = queue.SimpleQueue()
    with tempfile.TemporaryDirectory(dir=ROOT) as tmp:
        for target in targets:
            args = json.loads((ROOT / "warm-A" / (target + ".args")).read_bytes())
            args[2] = str(shutil.copytree(ROOT / "databases" / target, Path(tmp) / target))
            pending.put([f"--output={tmp}/{target}.sarif" if x.startswith("--output=") else x for x in args])

        def worker(cpus):
            while True:
                try:
                    args = pending.get_nowait()
                except queue.Empty:
                    return
                analyze(args, label, cpus)

        start = time.monotonic()
        with ThreadPoolExecutor(max_workers=len(slots)) as pool:
            list(pool.map(worker, slots))
        emit("batch", label=label, seconds=round(time.monotonic() - start, 3), targets=len(targets))


def summarize(target):
    # Stream the CLI's predicate summary. Never publish raw logs, source paths or SARIF.
    totals = Counter()
    libraries = Counter()
    with subprocess.Popen([CLI, "generate", "log-summary", "--format=predicates", "--minify-output",
                           "--", ROOT / "events.jsonl"], stdout=subprocess.PIPE) as proc:
        for line in proc.stdout:
            row = json.loads(line)
            ms = row.get("millis", 0)
            if not ms:
                continue
            queries = {name for names in row["appearsAs"].values() for name in names if name.endswith(".ql")}
            totals["total_ms"] += ms
            if len(queries) > 1:
                totals["shared_ms"] += ms
            if row["queryCausingWork"].endswith("/OverlyLargeRange.ql"):
                totals["range_ms"] += ms
                if len(queries) > 1:
                    totals["range_shared_ms"] += ms
                libraries[Path(row.get("position", "")).name.split(":")[0]] += ms
    if proc.returncode or not totals["total_ms"]:
        raise ValueError("Missing evaluator summary")
    emit("profile", target=target, libraries=libraries.most_common(8), **totals)


def main():
    targets = os.environ["TARGETS"].split(",")
    cpus = sorted(os.sched_getaffinity(0))
    if PROFILES[BATCH - 1] not in targets:
        raise ValueError("Expected profiling target absent from batch")
    if len(cpus) != 4:
        raise ValueError(f"Expected four runner CPUs, got {cpus}")
    # Keep the first two pins as the worker identifiers. Avoid pinning both threads to SMT siblings.
    cores = [Path(f"/sys/devices/system/cpu/cpu{cpu}/topology/thread_siblings_list").read_text() for cpu in cpus]
    paired = cpus[:2] + cpus[2:][::-1] if cores[0] == cores[2] else cpus
    slots = {mode: [paired[i::workers] for i in range(workers)] if workers == 2 else [[cpu] for cpu in cpus]
             for mode, (workers, _, _) in TRIALS.items()}
    order = ORDERS[BATCH - 1]
    emit("setup", order=order, targets=targets, cpu_slots=slots, variants=TRIALS)
    ROOT.mkdir()
    scan("warm-A", slots["A"], targets)
    summarize(PROFILES[BATCH - 1])
    # A failed trial must still fail the job, without losing unrelated comparisons.
    failures = []
    with ThreadPoolExecutor(max_workers=1) as pool:
        for name, action, modes in (("replay", replay, order), ("scan", scan, reversed(order))):
            for mode in modes:
                label = name + "-" + mode
                trial = pool.submit(action, label, slots[mode], targets)
                available = []
                while True:
                    info = Path("/proc/meminfo").read_text()
                    available.append(int(re.search(r"MemAvailable:\s+(\d+)", info)[1]) // 1024)
                    if wait([trial], timeout=1).done:
                        break
                emit("memory", label=label, min_available_mib=min(available))
                try:
                    trial.result()
                except (subprocess.CalledProcessError, ValueError) as error:
                    emit("failed", label=label, reason=str(error))
                    failures.append(label)
    if failures:
        raise RuntimeError("Failed comparisons: " + ", ".join(failures))


if __name__ == "__main__":
    if sys.argv[1:2] == ["database"]:
        wrapper(sys.argv[1:])
    else:
        main()

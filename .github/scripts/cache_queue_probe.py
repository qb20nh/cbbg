"""Match cold and warm Forge preparations on one runner. Only the outer queue is instrumented."""
from concurrent.futures import ThreadPoolExecutor, wait
from pathlib import Path
import hashlib
import json
import os
import re
import shutil
import sys
import traceback

import cache_scan_probe as probe


SOURCE = Path("build-logic/src/main/groovy/cbbg/gradle/CodeqlScan.groovy")
DIGEST = "0e0c8e4e70049500f0383440b89e20c767088c19b439feb55961db6553cf2d07"
ORDER = ["warm-exit", "warm-wait", "cold-exit", "cold-wait",
         "cold-wait", "cold-exit", "warm-wait", "warm-exit"]
FORGE = Path("caches/minecraftforge/forgegradle/mavenizer/caches/forge")


def instrument(source):
    # Both arms compile this same outer build. The tracked index used for all target checkouts stays clean.
    assert hashlib.sha256(source.encode()).hexdigest() == DIGEST
    inserts = {
        "        private boolean preparingForge": """
        final boolean waitForForge = System.getenv('CBBG_QUEUE_WAIT') == '1'
        int blockedPolls
        int claimed
        long releasedAt
        long gapNanos = -1""",
        "        Map poll() {\n            synchronized (lock) {": """
                if (!failed && preparingForge && !targets.isEmpty() &&
                        targets.every { it.target.buildProfile == FORGE_MODERN }) {
                    blockedPolls++
                    while (waitForForge && !failed && preparingForge && !targets.isEmpty()) {
                        lock.wait()
                    }
                }""",
        "                if (job.target.buildProfile == FORGE_MODERN) {": """
                    if (preparingForge) throw new IllegalStateException('Overlapping Forge traces')
                    if (claimed > 0) gapNanos = System.nanoTime() - releasedAt
                    claimed++""",
        "                preparingForge = false": """
                releasedAt = System.nanoTime()
                lock.notifyAll()""",
        "                failed = true": """
                lock.notifyAll()""",
        "            queue.await()": """
            def observed = pending.get().batch
            new File(output, 'queue.json').text = JsonOutput.toJson([
                waitForForge: observed.waitForForge, blockedPolls: observed.blockedPolls,
                claimed: observed.claimed, gapNanos: observed.gapNanos])""",
    }
    for marker, addition in inserts.items():
        assert source.count(marker) == 1, marker
        source = source.replace(marker, marker + addition)
    return source


def forge_inputs():
    sys.path.insert(0, str(Path.cwd() / ".github/scripts"))
    import forge_cache

    root = probe.GRADLE / FORGE
    assert root.resolve() == root
    catalog = json.loads(Path("targets.json").read_bytes())["targets"]
    owners = {}
    for name in ("26.4-forge", "26.2-forge"):
        target, = [item for item in catalog if item["id"] == name]
        key = forge_cache.cache_key(target)
        manifest = json.loads((Path.home() / ".cache/cbbg-forge" / key / "files.json").read_bytes())
        files = {str(p): probe.file_digest(root / p) for p in forge_cache.outputs(root, target)}
        assert files and manifest == {"key": key, "files": files}
        owners[name] = target, files
    assert owners["26.4-forge"][1].keys().isdisjoint(owners["26.2-forge"][1])
    return owners


def prepare(owners, cold):
    import forge_cache

    probe.reset("A")
    root = probe.GRADLE / FORGE
    assert root.resolve() == root
    if cold:
        # Omit only the files imported for 26.4 from this trial's copy, leaving the seed and archives intact.
        for name in owners["26.4-forge"][1]:
            path = root / name
            assert path.resolve() == path and path.is_relative_to(root)
            path.unlink()
    counts = {}
    for name, (target, files) in owners.items():
        expected = {} if cold and name == "26.4-forge" else files
        actual = {str(p): probe.file_digest(root / p) for p in forge_cache.outputs(root, target)}
        assert actual == expected
        counts[name] = len(actual)
    return counts


def main():
    probe.clean_runner_checkout()
    assert os.environ["MODULES_VERIFIED"] == "true" and probe.BATCH == 3
    assert probe.GRADLE == Path("/home/runner/.gradle") and not probe.SEED.exists()
    assert SOURCE.resolve() == Path.cwd() / SOURCE
    original = SOURCE.read_text()
    patched = instrument(original)
    targets = os.environ["TARGETS"].split(",")
    owners = forge_inputs()
    assert len(targets) == 7 and set(owners).issubset(targets)
    cpus = sorted(os.sched_getaffinity(0))
    assert len(cpus) == 4
    probe.emit("setup", order=ORDER, sizes=probe.compiler_sizes(probe.GRADLE), targets=targets, cpus=cpus,
               original=DIGEST, instrumented=hashlib.sha256(patched.encode()).hexdigest())
    probe.GRADLE.rename(probe.SEED)
    before = probe.transforms(probe.SEED)
    results = []
    with ThreadPoolExecutor(max_workers=1) as pool:
        for mode in ORDER:
            probe.clean_runner_checkout()
            counts = prepare(owners, mode.startswith("cold"))
            standby = mode.endswith("wait")
            os.environ["CBBG_QUEUE_WAIT"] = "1" if standby else "0"
            probe.emit("begin", mode=mode, forge=counts, sizes=probe.compiler_sizes(probe.GRADLE))
            SOURCE.write_text(patched)
            try:
                task = pool.submit(probe.scan, mode, targets)
                available = disk = sys.maxsize
                while True:
                    memory = int(re.search(r"MemAvailable:\s+(\d+)", Path("/proc/meminfo").read_text())[1])
                    available = min(available, memory // 1024)
                    disk = min(disk, shutil.disk_usage(probe.GRADLE).free // 2**20)
                    if wait([task], timeout=2).done:
                        break
                probe.emit("resources", mode=mode, available_mib=available, disk_mib=disk)
                stats = task.result()
                queue = json.loads((probe.SCAN / "queue.json").read_bytes())
                probe.emit("queue", mode=mode, **queue)
                assert queue["waitForForge"] == standby and queue["claimed"] == 2 and queue["gapNanos"] >= 0
                results.append((mode, stats))
            except Exception as exc:
                probe.emit("failure", mode=mode, reason=type(exc).__name__,
                           lines=[x.lineno for x in traceback.extract_tb(exc.__traceback__)])
                if not results:
                    raise
            finally:
                SOURCE.write_text(original)
            probe.changes(mode, before, probe.transforms(probe.GRADLE))
    reference = results[0][1]
    for mode, stats in results:
        matches = sum(stats[k] == reference[k] for k in reference)
        probe.emit("verified", mode=mode, matches=matches, reports=len(stats))
    assert len(results) == len(ORDER) and all(stats == reference for _, stats in results)


if __name__ == "__main__":
    main()

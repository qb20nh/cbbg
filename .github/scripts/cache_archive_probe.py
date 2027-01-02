"""Measure only the selected exact hits on a disposable GitHub-hosted runner."""
from collections import Counter, defaultdict
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time

import gradle_modules as gm


ROOT = Path.home() / ".cache-probe"
GRADLE = Path.home() / ".gradle"
MODULES = gm.archive("java")
STORE = Path("caches/modules-2/files-2.1")
BATCHES = range(1, 5)


def emit(kind, **data):
    print("PROBE " + json.dumps(dict(kind=kind, **data), separators=(",", ":")), flush=True)


def packed(files, key=None):
    # Keep the same paths, order, tar metadata and zstd settings for both layouts.
    with tempfile.TemporaryFile(dir=ROOT) as out:
        with subprocess.Popen(["zstd", "-q", "-3", "-T1", "-c"], stdin=subprocess.PIPE, stdout=out) as proc:
            with tarfile.open(fileobj=proc.stdin, mode="w|") as tar:
                if key:
                    index = json.dumps({"key": key, "files": {n: v[1] for n, v in files.items()}},
                                       sort_keys=True).encode()
                    assert len(index) <= gm.INDEX_LIMIT
                    entry = tarfile.TarInfo("index.json")
                    entry.size = len(index)
                    tar.addfile(entry, io.BytesIO(index))
                for name, (path, _) in sorted(files.items()):
                    entry = tarfile.TarInfo(name)
                    entry.size = path.stat().st_size
                    with path.open("rb") as src:
                        tar.addfile(entry, src)
        assert proc.returncode == 0
        return out.tell()


def group(name, family):
    parts = name.split("/")
    if family == "transforms":
        if parts[-1] in {"metadata.bin", "results.bin", "transforms.lock"}:
            return parts[-1]
        if "instrumented" in parts or "instrumented-" in parts[-1]:
            return "instrumented"
        if "analysis" in name.lower():
            return "analysis"
        return "transformed" if "transformed" in parts else "other"
    if parts[0] != "caches":
        return parts[0] if parts[0] in {"notifications", ".setup-gradle"} else "other"
    p = parts[1]
    if p in {"8.14.9", "9.9.4"}:
        if parts[2] == "javaCompile" and parts[-1] in {"classAnalysis.bin", "jarAnalysis.bin"}:
            return p + "/javaCompile/" + parts[-1]
        if parts[2] in {"fileHashes", "fileContent", "javaCompile", "groovy-dsl", "transforms",
                        "generated-gradle-jars", "dependencies-accessors", "jvms", "workerMain"}:
            return p + "/" + parts[2]
        return p + "/other"
    if p in {"retro_futura_gradle", "unimined", "minecraft", "minecraftforge", "modules-2"}:
        child = parts[2] if parts[2] in {"mc-vanilla", "mcp", "fernflower-cache", "maven", "net", "de",
                                         "forgegradle", "jarJar", "files-2.1", "resources-2.1"} else "other"
        return p + "/" + child
    if p in {"build-cache-1", "fabric-loom", "forge_gradle", "jars-9", "journal-1", "neoformruntime"}:
        return p
    return "other"


def snapshot(root, family, batch, gen):
    state = ROOT / f"{family}-{batch}.json"
    old = json.loads(state.read_bytes()) if state.exists() else {}
    files, data = {}, {}
    groups = defaultdict(dict)
    for p in root.rglob("*"):
        assert not p.is_symlink()
        if not p.is_file():
            continue
        n = str(p.relative_to(root))
        with p.open("rb") as stream:
            sha = hashlib.file_digest(stream, "sha256").hexdigest()
        files[n] = (p, sha)
        data[n] = [p.stat().st_size, sha]
        groups[group(n, family)][n] = files[n]
    assert files
    for label in {group(n, family) for n in old}:
        groups[label]
    for label, subset in [("ALL", files), *sorted(groups.items())]:
        prev = {n: v for n, v in old.items() if label == "ALL" or group(n, family) == label}
        inventory = Counter(v[1] for v in prev.values())
        counts = Counter()
        for n, (_, sha) in subset.items():
            flag = "new" if n not in prev else "same" if prev[n][1] == sha else "changed"
            counts[flag] += 1
            counts[flag + "_bytes"] += data[n][0]
            if inventory[sha]:
                counts["same_content_bytes"] += data[n][0]
                inventory[sha] -= 1
        removed = set(prev) - subset.keys()
        emit("directory", family=family, batch=batch, gen=gen, group=label, files=len(subset),
             raw=sum(data[n][0] for n in subset), packed=packed(subset) if subset else 0,
             removed=len(removed), removed_bytes=sum(prev[n][0] for n in removed), **counts)
    state.write_text(json.dumps(data))


def collect(label):
    family, batch, gen = label.split("-")
    root = MODULES if family in ("modules", "tools") else GRADLE
    if os.environ["EXACT"] != "true":
        emit("unavailable", label=label)
        if root.exists():
            shutil.move(root, ROOT / ("miss-" + label))
        return
    key = os.environ["CACHE_KEY"]
    assert root.is_dir() and root.resolve() == root
    if family in ("home", "transforms"):
        snapshot(root, family, int(batch), int(gen))
        shutil.rmtree(root)
    elif family == "fallback":
        assert (root / STORE).is_dir()
        shutil.move(root, ROOT / ("fallback-" + batch))
    else:
        scope = "java" if family == "modules" else "tools"
        gm.LIVE = ROOT / ("jars-" + batch)
        gm.transfer(scope, key, True)
        (ROOT / ("expected-" + batch)).write_text(scope + "=" + key + "\n")
        shutil.move(root, ROOT / ("verified-" + batch))
    emit("collected", label=label, free=shutil.disk_usage(ROOT).free)


def read_jars(batch):
    root = ROOT / f"jars-{batch}"
    manifest = json.loads((ROOT / f"verified-{batch}/index.json").read_bytes())
    return {n: (root / n, sha) for n, sha in manifest["files"].items()}


def size(files):
    return sum(p.stat().st_size for p, _ in files.values())


def subset(files, names):
    return {n: files[n] for n in names}


def common(maps):
    return {n for n in set.intersection(*(set(m) for m in maps))
            if len({m[n][1] for m in maps}) == 1}


def measure(case, batch, files, key=None):
    emit("layout", case=case, batch=batch, files=len(files), raw=size(files),
         packed=packed(files, key) if files else 0)


def round_trip(batch, shared, rest, expected):
    gm.LIVE = ROOT / f"round-trip-{batch}"
    started = time.monotonic()
    for k, part in enumerate([shared, rest]):
        if not part:
            continue
        key = "cbbg-modules-v1-java-" + str(k) * 64
        for n, (path, _) in part.items():
            destination = MODULES / n
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(path, destination)
        index = {"key": key, "files": {n: sha for n, (_, sha) in part.items()}}
        (MODULES / "index.json").write_text(json.dumps(index, sort_keys=True))
        gm.transfer("java", key, True)
        shutil.rmtree(MODULES)
    actual = {str(p.relative_to(gm.LIVE)): gm.digest(p) for p in gm.LIVE.rglob("*.jar")}
    assert actual == {n: sha for n, (_, sha) in expected.items()}
    emit("roundtrip", batch=batch, files=len(actual), ms=round(1000 * (time.monotonic() - started)))
    shutil.rmtree(gm.LIVE)


def compare():
    tools = read_jars(0)
    modules = {i: read_jars(i) for i in BATCHES}
    fixed = common(modules.values())
    key = "cbbg-modules-v1-java-" + "0" * 64
    shared = subset(modules[1], fixed)
    measure("shared", 0, shared, key)
    measure("tools-in-shared", 0, subset(tools, common([tools, shared])), key)
    full, other = {}, {}
    for i, jars in modules.items():
        rest = subset(jars, jars.keys() - fixed)
        measure("current", i, jars, key)
        measure("remainder", i, rest, key)
        round_trip(i, shared, rest, jars)
        root = ROOT / f"fallback-{i}" / STORE
        fallback, extra = {}, {}
        for p in root.rglob("*"):
            assert not p.is_symlink()
            if p.is_file():
                name = str(p.relative_to(root))
                sha = gm.digest(p) if gm.eligible(p, root, "java") else None
                fallback[name] = (p, sha)
                if sha:
                    extra[name] = (p, sha)
        overlap = common([jars, extra])
        assert len(overlap) == len(jars.keys() & extra.keys())
        full[i] = jars | extra
        other[i] = subset(fallback, fallback.keys() - extra.keys())
        measure("fallback", i, fallback)
        measure("fallback-jars", i, extra, key)
        measure("overlap-within-job", i, subset(jars, overlap), key)
        measure("fallback-nonjar", i, other[i])
    all_shared = common(full.values())
    pool = subset(full[1], all_shared)
    measure("expanded-shared", 0, pool, key)
    measure("expanded-tools-in-shared", 0, subset(tools, common([tools, pool])), key)
    for i, files in full.items():
        rest = subset(files, files.keys() - all_shared)
        measure("expanded-remainder", i, rest, key)
        if size(pool) <= gm.LIMIT["java"] and size(rest) <= gm.LIMIT["java"]:
            round_trip(10 + i, pool, rest, files)
    for label, maps in [("staged", modules), ("all", full)]:
        versions = Counter((n, sha) for m in maps.values() for n, (_, sha) in m.items())
        unique = {(n, sha): p.stat().st_size for m in maps.values() for n, (p, sha) in m.items()}
        for k in BATCHES:
            matching = [v for n, v in unique.items() if versions[n] == k]
            emit("multiplicity", scope=label, copies=k, files=len(matching), raw=sum(matching))
    for family in ["home", "transforms"]:
        snapshots = [json.loads((ROOT / f"{family}-{i}.json").read_bytes()) for i in BATCHES]
        latest = Counter((n, v[1]) for m in snapshots for n, v in m.items())
        sizes = {(n, v[1]): v[0] for m in snapshots for n, v in m.items()}
        for k in BATCHES:
            matching = [v for n, v in sizes.items() if latest[n] == k]
            emit("multiplicity", scope=family, copies=k, files=len(matching), raw=sum(matching))


def main(label):
    assert os.environ.get("GITHUB_ACTIONS") == "true" and os.environ["GITHUB_REPOSITORY"] == "qb20nh/cbbg"
    assert os.environ["GITHUB_REF"] == "refs/heads/bench/codeql-evaluator-249"
    assert GRADLE == Path("/home/runner/.gradle") and gm.GRADLE == GRADLE
    if label == "begin":
        ROOT.mkdir()
        for directory in [GRADLE, MODULES]:
            if directory.exists():
                assert directory.resolve() == directory
                shutil.move(directory, ROOT / ("pre-" + directory.name))
        emit("start", free=shutil.disk_usage(ROOT).free)
    elif label == "compare":
        compare()
        for directory in [GRADLE, MODULES]:
            original = ROOT / ("pre-" + directory.name)
            if original.exists():
                assert not directory.exists()
                shutil.move(original, directory)
    else:
        assert re.fullmatch("(home|transforms|modules|fallback|tools)-[0-4]-[1-3]", label)
        collect(label)


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Exception as failure:
        import traceback
        emit("error", type=type(failure).__name__, lines=[f.lineno for f in traceback.extract_tb(failure.__traceback__)])
        sys.exit(1)

"""Time native tar round-trips and classify changed transform payloads. No archive leaves the runner."""
from collections import Counter, defaultdict
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import traceback
import zipfile

import cache_archive_probe as probe
from cache_archive_probe import GRADLE, ROOT, emit, gm


def content(root):
    data = {}
    for p in root.rglob("*"):
        assert not p.is_symlink()
        if p.is_file():
            with p.open("rb") as src:
                digest = hashlib.file_digest(src, "sha256").hexdigest()
            data[str(p.relative_to(root))] = (p.stat().st_size, digest)
    return data


def repack(batch):
    original = content(GRADLE)
    assert original
    excludes = [f"caches/{version}/javaCompile" for version in ["8.14.9", "9.9.4"]]
    archive = ROOT / "experiment.tar.zst"
    expanded = ROOT / "expanded"
    for trial, order in enumerate(["AJN", "JNA", "NAJ"], 1):
        for mode in order:
            paths = [] if mode == "A" else [n + ("/jarAnalysis.bin" if mode == "J" else "") for n in excludes]
            selected = {n: val for n, val in original.items() if not any(n == s or n.startswith(s + "/") for s in paths)}
            expanded.mkdir()
            start = time.monotonic()
            cmd = ["tar", "--posix", "--sort=name", "--pax-option=delete=atime,delete=ctime",
                   "-cf", archive, "--use-compress-program", "zstdmt", *["--exclude=" + s for s in paths],
                   *sorted(p.name for p in GRADLE.iterdir())]
            subprocess.run(cmd, cwd=GRADLE, check=True, stderr=subprocess.PIPE)
            middle = time.monotonic()
            subprocess.run(["tar", "-xf", archive, "--use-compress-program", "unzstd"],
                           cwd=expanded, check=True, stderr=subprocess.PIPE)
            finish = time.monotonic()
            assert content(expanded) == selected
            emit("native", batch=batch, trial=trial, mode=mode, files=len(selected),
                 raw=sum(v[0] for v in selected.values()), packed=archive.stat().st_size,
                 pack_ms=round(1000 * (middle - start)), unpack_ms=round(1000 * (finish - middle)))
            archive.unlink()
            shutil.rmtree(expanded)


def family(name):
    if Path(name).name in {"metadata.bin", "results.bin"}:
        return "index"
    for word in ("mappings", "minecraft", "fabric", "loom", "mcp", "forge", "neoform", "instrumented",
                 "cbbg", "build-logic", "gradle", "kotlin", "guava", "annotations"):
        if word in name.lower():
            return word
    return "other"


def kind(name):
    ext = Path(name).suffix.lower()
    return ext if ext in {".class", ".jar", ".zip", ".json", ".tiny", ".css", ".dat", ".png",
                          ".bin", ".txt", ".xml", ".java", ".csv", ".tsrg", ".properties", ".so"} else "other"


def zip_info(path):
    if not zipfile.is_zipfile(path):
        return None
    values = Counter()
    with zipfile.ZipFile(path) as archive:
        if sum(item.file_size for item in archive.infolist()) > 512 * 1024**2:
            return None
        for item in archive.infolist():
            if item.is_dir():
                continue
            with archive.open(item) as stream:
                checksum = hashlib.file_digest(stream, "sha256").hexdigest()
            values[item.filename, checksum, item.file_size] += 1
    return values


def compare(old, new):
    a, b = content(old), content(new)
    removed = {n: v for n, v in a.items() if b.get(n) != v}
    added = {n: v for n, v in b.items() if a.get(n) != v}
    same_hash = {v for v in a.values()}
    seen = defaultdict(list)
    for name in removed:
        seen[Path(name).name].append(name)
    groups = defaultdict(Counter)
    for name, (size, checksum) in sorted(added.items()):
        stats = groups[family(name), kind(name)]
        stats["files"] += 1
        stats["bytes"] += size
        peers = seen[Path(name).name]
        if peers:
            stats["same_basename"] += size
        if (size, checksum) in same_hash:
            stats["exact_bytes"] += size
            continue
        new_zip = zip_info(new / name)
        if new_zip is None:
            continue
        stats["zip_bytes"] += size
        if not peers:
            continue
        matches = [(v, sum((v & new_zip).values())) for p in peers if (v := zip_info(old / p)) is not None]
        if not matches:
            continue
        old_zip, _ = max(matches, key=lambda p: p[1])
        stats["zip_paired_bytes"] += size
        if old_zip == new_zip:
            stats["identical_payload_bytes"] += size
        stats["total_payload_bytes"] += sum(n * count for (_, _, n), count in new_zip.items())
        for (entry, _, n), count in (new_zip - old_zip).items():
            stats["different_payload_bytes"] += n * count
            stats["different_entries"] += count
            if entry.endswith(".class"):
                stats["different_classes"] += count
    for (label, ext), counts in sorted(groups.items()):
        emit("changes", label=label, extension=ext, **counts)
    emit("comparison", previous=len(a), current=len(b), added=len(added), removed=len(removed),
         changed=sum(size for size, _ in added.values()))


def bundle(case, batch, files, staged=True):
    # Every variant uses the same GNU tar flags, directory layout and JAR validator.
    stage = ROOT / "stage"
    archive = ROOT / f"{case}-{batch}.tar.zst"
    stage.mkdir()
    key = None
    if staged:
        key = "cbbg-modules-v1-java-" + hashlib.sha256(archive.name.encode()).hexdigest()
        index = {"key": key, "files": {n: sha for n, (_, sha) in files.items()}}
        (stage / "index.json").write_text(json.dumps(index, sort_keys=True))
    for name, (src, _) in files.items():
        target = stage / name
        assert target.is_relative_to(stage) and ".." not in target.parts
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src, target)
    start = time.monotonic()
    subprocess.run(["tar", "--posix", "--sort=name", "--pax-option=delete=atime,delete=ctime",
                    "-cf", archive, "--use-compress-program", "zstdmt", "."],
                   cwd=stage, check=True, stderr=subprocess.PIPE)
    emit("bundle", batch=batch, case=case, files=len(files), packed=archive.stat().st_size,
         pack_ms=round(1000 * (time.monotonic() - start)))
    shutil.rmtree(stage)
    return archive, key


def import_bundles(batch, layout, bundles, expected):
    gm.LIVE = ROOT / "imported"
    gm.LIVE.mkdir()
    unpack = verify = separate = 0
    roots = []
    for index, (archive, key) in enumerate(bundles):
        target = gm.LIVE
        if key:
            target = gm.archive("java")
            target.mkdir(parents=True)
        start = time.monotonic()
        subprocess.run(["tar", "-xf", archive, "--use-compress-program", "unzstd"],
                       cwd=target, check=True, stderr=subprocess.PIPE)
        middle = time.monotonic()
        unpack += middle - start
        if key:
            gm.transfer("java", key, True)
            verify += time.monotonic() - middle
            root = ROOT / f"import-{index}"
            target.rename(root)
            roots.append((root, key))
    assert content(gm.LIVE) == expected
    for root, key in reversed(roots):
        target = gm.archive("java")
        root.rename(target)
        start = time.monotonic()
        gm.transfer("java", key, False)
        separate += time.monotonic() - start
        assert content(target / "used").keys() == json.loads((target / "index.json").read_bytes())["files"].keys()
        shutil.rmtree(target)
    emit("import", batch=batch, layout=layout, files=len(expected), archives=len(bundles),
         unpack_ms=round(1000 * unpack), verify_ms=round(1000 * verify), separate_ms=round(1000 * separate))
    shutil.rmtree(gm.LIVE)


def jar_layouts():
    jars = {i: probe.read_jars(i) for i in probe.BATCHES}
    fallback, complete, nonjar = {}, {}, {}
    for i in probe.BATCHES:
        base = ROOT / f"fallback-{i}" / probe.STORE
        other = {}
        for p in base.rglob("*"):
            assert not p.is_symlink()
            if p.is_file():
                digest = gm.digest(p) if gm.eligible(p, base, "java") else None
                other[str(p.relative_to(base))] = (p, digest)
        assert not jars[i].keys() & other.keys()
        fallback[i] = other
        complete[i] = jars[i] | {n: v for n, v in other.items() if v[1]}
        nonjar[i] = {n: v for n, v in other.items() if not v[1]}
    first, full = probe.common(jars.values()), probe.common(complete.values())
    fixed = bundle("shared", 0, probe.subset(jars[1], first))
    expanded = bundle("expanded-shared", 0, probe.subset(complete[1], full))
    for i in probe.BATCHES:
        inputs = content(ROOT / f"jars-{i}") | content(ROOT / f"fallback-{i}" / probe.STORE)
        current = bundle("current", i, jars[i])
        base = bundle("fallback", i, fallback[i], False)
        rest = bundle("remainder", i, probe.subset(jars[i], jars[i].keys() - first))
        private = bundle("expanded-remainder", i, probe.subset(complete[i], complete[i].keys() - full))
        residual = bundle("fallback-nonjar", i, nonjar[i], False)
        options = {"A": [base, current], "S": [base, fixed, rest], "X": [residual, expanded, private]}
        for mode in ("ASX", "SXA", "XAS", "XSA")[i - 1]:
            import_bundles(i, mode, options[mode], inputs)
        for archive, _ in [current, base, rest, private, residual]:
            archive.unlink()


def main(label):
    assert os.environ.get("GITHUB_ACTIONS") == "true" and os.environ["GITHUB_REPOSITORY"] == "qb20nh/cbbg"
    assert os.environ["GITHUB_REF"] == "refs/heads/bench/codeql-evaluator-249"
    assert GRADLE == Path("/home/runner/.gradle") and GRADLE.resolve() == GRADLE
    if label == "begin":
        ROOT.mkdir()
        assert not gm.archive("java").exists()
        if GRADLE.exists():
            GRADLE.rename(ROOT / "previous")
        return
    if label == "finish":
        if (ROOT / "previous").exists():
            (ROOT / "previous").rename(GRADLE)
        return
    if label == "jars":
        if all((ROOT / f"{prefix}-{i}").exists() for i in probe.BATCHES for prefix in ["jars", "fallback"]):
            jar_layouts()
        else:
            emit("missing", label="jar-inputs")
        return
    if label.startswith(("modules-", "fallback-")):
        probe.collect(label)
        return
    if os.environ["EXACT"] != "true":
        emit("missing", label=label)
    elif re.fullmatch(r"home-[1-4]-3", label):
        repack(int(label[5]))
    elif label == "transforms-2-2":
        GRADLE.rename(ROOT / "older")
    elif label == "transforms-2-3" and (ROOT / "older").exists():
        compare(ROOT / "older", GRADLE)
    if GRADLE.exists():
        shutil.rmtree(GRADLE)


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Exception as exc:
        emit("error", reason=type(exc).__name__, lines=[x.lineno for x in traceback.extract_tb(exc.__traceback__)])
        sys.exit(1)

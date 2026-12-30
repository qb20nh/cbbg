"""Share identical loader JARs in the OSV archive only, never in a running build."""

from collections import defaultdict
import hashlib
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile


CACHE = Path.home() / ".gradle/caches"
ARCHIVE = Path.home() / ".cache/cbbg-osv"
LOADERS = ("fabric-loom", "forge_gradle", "neoformruntime")
METADATA = ARCHIVE / "duplicates.json"


def files(root):
    for name in LOADERS:
        directory = root / name
        if directory.is_symlink():
            raise ValueError("Unexpected loader link")
        for path in directory.rglob("*"):
            if path.is_symlink() or not (path.is_dir() or path.is_file()):
                raise ValueError("Unexpected loader entry")
            if path.is_file():
                yield path


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def stage():
    # A private snapshot lets GNU tar store one data stream per inode.
    ARCHIVE.mkdir(parents=True)
    groups = defaultdict(list)
    for path in files(CACHE):
        size = path.stat().st_size
        if size >= 1024 * 1024 and path.name.endswith((".jar", ".jar.backup")):
            groups[size].append(path)
        else:
            link(path, path)
    metadata = {}
    saved = 0
    for size, group in groups.items():
        if len(group) == 1:
            link(group[0], group[0])
            continue
        seen = {}
        for path in group:
            sha = digest(path)
            first = seen.setdefault((sha, path.stat().st_mode), path)
            if first != path:
                for member in (first, path):
                    metadata[str(member.relative_to(CACHE))] = [sha, member.stat().st_mtime_ns]
                saved += size
            link(first, path)
    METADATA.write_text(json.dumps(metadata, sort_keys=True))
    print(f"Shared {saved / 1048576:.1f} MiB of identical OSV loader JARs")


def link(source, path):
    copy = ARCHIVE / path.relative_to(CACHE)
    copy.parent.mkdir(parents=True, exist_ok=True)
    os.link(source, copy)


def restore():
    if ARCHIVE.is_symlink() or METADATA.is_symlink():
        raise ValueError("Unexpected archive link")
    metadata = json.loads(METADATA.read_bytes())
    if not isinstance(metadata, dict):
        raise ValueError("Invalid loader metadata")
    for name in LOADERS:
        current = CACHE / name
        if current.is_symlink() or (current.exists() and any(current.iterdir())):
            raise ValueError("Occupied loader directory")
    checked = {}
    # Only look up discovered files. Never open a path supplied by duplicates.json.
    for path in files(ARCHIVE):
        info = path.stat()
        name = str(path.relative_to(ARCHIVE))
        if name not in metadata:
            if info.st_nlink != 1:
                raise ValueError("Untracked hard link")
            continue
        sha, mtime = metadata.pop(name)
        if info.st_ino not in checked:
            checked[info.st_ino] = digest(path)
        if checked[info.st_ino] != sha:
            raise ValueError("Damaged loader JAR")
        if info.st_nlink > 1:
            with tempfile.NamedTemporaryFile(dir=ARCHIVE, delete=False) as detached:
                shutil.copy2(path, detached.name)
                os.replace(detached.name, path)
        os.utime(path, ns=(info.st_atime_ns, mtime))
    if metadata:
        raise ValueError("Incomplete loader archive")
    CACHE.mkdir(parents=True, exist_ok=True)
    for name in LOADERS:
        if (ARCHIVE / name).is_dir():
            (ARCHIVE / name).rename(CACHE / name)
    print(f"Restored independent OSV loader files from {len(checked)} shared JARs")


if __name__ == "__main__":
    if sys.argv[1:] == ["stage"]:
        stage()
    elif sys.argv[1:] == ["restore"]:
        try:
            restore()
        except (OSError, TypeError, ValueError, OverflowError):
            print("::warning::Ignoring invalid OSV loader cache")
    else:
        raise SystemExit("Expected stage or restore")

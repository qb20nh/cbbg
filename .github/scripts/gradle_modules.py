"""Keep immutable JARs out of setup-gradle's frequently changing dependency archives."""

import hashlib
import json
import os
from pathlib import Path
import re
import sys


HOME = Path.home()
GRADLE = Path(os.environ.get("GRADLE_USER_HOME") or HOME / ".gradle")
LIVE = GRADLE / "caches/modules-2/files-2.1"

# Build tools are always kept out of target-specific archives.
TOOL_ONLY = {
    "com.diffplug.durian", "com.diffplug.spotless", "com.fasterxml.jackson.core",
    "com.fasterxml.woodstox", "com.google.errorprone", "com.google.guava", "com.google.protobuf",
    "com.guardsquare", "com.networknt", "com.uber.nullaway", "commons-io", "io.github.eisop",
    "net.sf.saxon", "net.sourceforge.pmd", "org.apache.commons", "org.apache.maven",
    "org.apache.maven.resolver", "org.checkerframework", "org.cyclonedx", "org.eclipse.jgit",
    "org.eclipse.platform", "org.jetbrains.kotlin", "org.xmlresolver",
}
# All twelve sampled package graphs also used 42 identical library JARs.
# Share those first. Older owner archives and targets that need other versions
# can still supply them. Only verified matches leave the live cache before staging.
SHARED = TOOL_ONLY | {
    "com.fasterxml.jackson.dataformat", "com.github.ben-manes.caffeine", "com.google.inject",
    "com.squareup.okhttp3", "com.squareup.okio", "dev.equo.ide", "info.picocli",
    "org.apache.logging.log4j", "org.codehaus.plexus", "org.codehaus.woodstox",
    "org.eclipse.sisu", "org.junit.jupiter", "org.junit.platform", "org.yaml",
}
# Observed package extras reached 164 MiB and batch dependency archives 461 MiB.
# Bound new immutable uploads. Any excess stays available to setup-gradle.
INDEX_LIMIT = 4 * 1024**2
LIMIT = {"tools": 96 * 1024**2, "owner": 192 * 1024**2, "java": 448 * 1024**2}


def archive(scope):
    return HOME / ".cache" / ("cbbg-owner" if scope == "owner" else "cbbg-modules")


def key(scope, targets):
    inputs = [os.environ[name] for name in ("GITHUB_REPOSITORY_ID", "RUNNER_OS", "RUNNER_ARCH")]
    files = ["gradle/wrapper/gradle-wrapper.properties", "build-logic/build.gradle",
             "gradle/ci-maven.init.gradle"]
    if scope == "tools":
        inputs.append(sorted(SHARED))
    if scope in ("tools", "java"):
        quality = Path("build-logic/src/main/groovy/cbbg/gradle/QualityPlugin.groovy")
        inputs.extend(line.strip() for line in quality.read_text().splitlines() if "_VERSION =" in line)
    if scope != "tools":
        catalog = {row["id"]: row for row in json.loads(Path("targets.json").read_bytes())["targets"]}
        profiles = set()
        for target in sorted(targets.split(",")):
            row = catalog[target]
            inputs.append([target, row["buildProfile"], row["java"], row.get("buildJava"), row["dependencies"]])
            profiles.add(row["buildProfile"])
        for profile in sorted(profiles):
            if not re.fullmatch("[a-z0-9-]+", profile):
                raise ValueError("Invalid build profile")
            build = Path("build-config", profile, "build.gradle").read_text()
            # The catalog covers game dependencies. Also include plugin pins and
            # inline coordinates such as compileOnly annotations used by javac.
            inputs.append(sorted(re.findall(r"(?m)^\s*id\s+(.+)$", build)))
            inputs.append(sorted(re.findall(r"""['"]([\w.-]+:[\w.-]+:[^'"\s]+)['"]""", build)))
            files.append(f"build-config/{profile}/settings.gradle")
        if "fabric-modern" in profiles:
            files.append("build-config/fabric-loom-settings.gradle")
        if "fabric-upstream" in profiles:
            inputs.extend(line for line in Path("gradle.properties").read_text().splitlines()
                          if line.startswith("loom_version="))
        if "forge-classic" in profiles:
            files.append("build-config/forge-classic/gradle/wrapper/gradle-wrapper.properties")
    inputs.extend(hashlib.sha256(Path(name).read_bytes()).hexdigest() for name in files)
    digest = hashlib.sha256(json.dumps(inputs, sort_keys=True).encode()).hexdigest()
    print(f"{scope}=cbbg-modules-v1-{scope}-{digest}")


def eligible(path, root, scope):
    parts = path.relative_to(root).parts
    if (len(parts) != 5 or (scope == "tools" and parts[0] not in SHARED)
            or (scope == "owner" and parts[0] in TOOL_ONLY)):
        return False
    return (re.fullmatch("[0-9a-f]{1,40}", parts[3]) and path.suffix == ".jar"
            and path.is_file() and path.resolve() == path.absolute() and path.stat().st_nlink == 1)


def digest(path):
    # The directory is Gradle's SHA-1 file-store identifier. Use SHA-256 to verify the transfer.
    identity = hashlib.sha1(usedforsecurity=False)
    checksum = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(1024**2):
            identity.update(chunk)
            checksum.update(chunk)
    # Gradle can write the file-store directory without leading zeroes.
    full = identity.hexdigest()
    if path.parent.name not in (full, full.lstrip("0") or "0"):
        return None
    return checksum.hexdigest()


def stage(scope, cache_key):
    root = archive(scope)
    if root.exists() or root.resolve() != root.absolute():
        raise ValueError("Occupied staging directory")
    remaining = LIMIT[scope]
    files = {}
    candidates = sorted(p for p in LIVE.rglob("*.jar") if eligible(p, LIVE, scope))
    total = sum(p.stat().st_size for p in candidates)
    for path in candidates:
        if path.stat().st_size > remaining:
            continue
        sha = digest(path)
        if sha:
            remaining -= path.stat().st_size
            files[str(path.relative_to(LIVE))] = sha
    print(f"Staging {len(files)}/{len(candidates)} {scope} JARs "
          f"({LIMIT[scope] - remaining}/{total} bytes)", file=sys.stderr)
    if not files:
        return
    index = json.dumps({"key": cache_key, "files": files}, sort_keys=True)
    if len(index) > INDEX_LIMIT:
        raise ValueError("Oversize module index")
    root.mkdir(parents=True)
    (root / "index.json").write_text(index)
    # All Gradle tasks have finished. Keep metadata, locks, transforms and all other
    # dependencies in the job's strict Gradle home for the action's post step.
    for name in files:
        move(LIVE / name, root / name)
    print("ready=true")


def move(source, destination):
    if destination.resolve() != destination.absolute() or destination.exists():
        raise ValueError("Occupied destination")
    destination.parent.mkdir(parents=True, exist_ok=True)
    source.rename(destination)


def report_overlap(scope, source, destination, verified, files):
    # Read-only trial. Compare verified public dependencies without logging paths.
    count = total = 0
    sample = []
    for name in verified:
        live = destination / name
        size = (source / name).stat().st_size
        same = (eligible(live, destination, scope) and live.stat().st_size == size
                and digest(live) == files[name])
        if same:
            count += 1
            total += size
        if os.environ.get("GITHUB_EVENT_NAME") == "pull_request":
            group = name.partition("/")[0]
            sample.append([hashlib.sha256(group.encode()).hexdigest()[:16],
                           hashlib.sha256((name + files[name]).encode()).hexdigest()[:24],
                           size, int(bool(same))])
    print(f"Already present: {count} {scope} JARs ({total} bytes)", file=sys.stderr)
    for i in range(0, len(sample), 48):
        print("Archive sample", scope, json.dumps(sample[i:i + 48], separators=(",", ":")), file=sys.stderr)


def transfer(scope, cache_key, restore):
    root = archive(scope)
    index = root / "index.json"
    if not index.is_file() or index.resolve() != index.absolute() or index.stat().st_size > INDEX_LIMIT:
        raise ValueError("Invalid index")
    data = json.loads(index.read_bytes())
    if not isinstance(data, dict) or data.get("key") != cache_key or not isinstance(data.get("files"), dict):
        raise ValueError("Unexpected key")
    files = data["files"]
    remaining = LIMIT[scope]
    verified = []
    source, destination = (root, LIVE) if restore else (LIVE, root / "used")
    # Walk the filesystem. Never construct a path from a manifest entry.
    for path in source.rglob("*.jar"):
        name = str(path.relative_to(source))
        if name not in files or not eligible(path, source, scope):
            continue
        remaining -= path.stat().st_size
        if remaining < 0:
            raise ValueError("Oversize dependency archive")
        sha = digest(path)
        if sha and files[name] == sha:
            verified.append(name)
    if restore and (not verified or len(verified) != len(files)):
        raise ValueError("Invalid JARs")
    if restore:
        report_overlap(scope, source, destination, verified, files)
    for name in verified:
        if not (destination / name).exists():
            move(source / name, destination / name)
    print(f"Verified {len(verified)} {scope} JARs ({LIMIT[scope] - remaining} bytes)", file=sys.stderr)
    if restore:
        print("ready=true")


if __name__ == "__main__":
    command, kind, *args = sys.argv[1:]
    if kind not in LIMIT:
        raise SystemExit("Unknown cache group")
    if command == "key":
        key(kind, args[0] if args else "")
        if kind == "tools" and args:
            key("owner", args[0])
    else:
        identity = os.environ["MODULE_KEY"]
        try:
            if not re.fullmatch(f"cbbg-modules-v1-{kind}-[0-9a-f]{{64}}", identity):
                raise ValueError("Invalid key")
            if command == "stage":
                stage(kind, identity)
            elif command in ("restore", "separate"):
                transfer(kind, identity, command == "restore")
            else:
                raise SystemExit("Unknown command")
        except (OSError, TypeError, ValueError, RuntimeError):
            print(f"::warning::Ignoring unavailable {kind} dependency cache during {command}", file=sys.stderr)

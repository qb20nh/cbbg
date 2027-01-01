"""Share versioned Forge Mavenizer outputs between Linux CI jobs."""

import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile


PROFILE = Path("build-config/forge-modern")
GRADLE = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
# Keep warm v1 entries readable while newly prepared owners use the compact bundle.
PREFIX = "cbbg-forge-v1-"
JAR_LIMIT = 256 * 1024 * 1024


def tool_pins(mc):
    for line in (PROFILE / "mavenizer.sha256").read_text().splitlines():
        if line and not line.startswith("#"):
            digest, path, versions = line.split()
            if mc in versions.split(","):
                yield path, digest


def cache_key(target):
    mc = target["minecraft"]
    owner = target["id"]
    if (owner != f"{mc}-forge" or not re.fullmatch(r"[0-9]+(?:[.][0-9]+)+", mc)
            or not re.fullmatch(r"[0-9]+(?:[.][0-9]+)+", target["dependencies"]["forge"])):
        raise ValueError(f"Invalid Forge owner: {owner}")
    # Match PackageChecks.forgeAdapter, including 26.4.1's shared rules.
    adapter = "26.4" if target["renderer"] == "renderpearl" and mc.startswith("26.4.") else mc
    tools = sorted(tool_pins(mc))
    # Mavenizer hashes the absolute library paths into the decompile stage.
    # The supported patch list affects mods.toml, not the Forge preparation.
    preparation = {k: v for k, v in target.items() if k != "compatibleMinecraft"}
    inputs = [preparation, tools, os.environ["RUNNER_OS"], os.environ["RUNNER_ARCH"], str(GRADLE)]
    jdk = Path(os.environ["JAVA_HOME"])
    toolchain = Path(os.environ.get(f"JAVA_HOME_{target['java']}_{os.environ['RUNNER_ARCH']}", jdk))
    for path in (PROFILE / "build.gradle", PROFILE / "settings.gradle",
                 Path("gradle/wrapper/gradle-wrapper.properties"), jdk / "release", toolchain / "release",
                 Path(f"runtime-locks/{owner}-linux-x86_64.json"),
                 Path(f"adapters/forge/{adapter}/src/main/resources/META-INF/accesstransformer.cfg")):
        inputs.append(hashlib.sha256(path.read_bytes()).hexdigest())
    fingerprint = hashlib.sha256(json.dumps(inputs, sort_keys=True).encode()).hexdigest()
    return f"{PREFIX}{owner}-{fingerprint}"


def outputs(root, target):
    mc = target["minecraft"]
    version = target["dependencies"]["forge"]
    version_dir = root / "net/minecraftforge/forge" / f"{mc}-{version}"
    mcp, = (Path(path).parent.name for path, _ in tool_pins(mc) if "/mcp_config/" in path)
    stages = (root / ".global/mcp" / mcp / "forge").glob("*")
    for folder in [version_dir, *(p for p in stages if re.fullmatch("[0-9a-f]{40}", p.name))]:
        for path in folder.rglob("*"):
            if path.is_file() and path.suffix in {".jar", ".cache", ".variants", ".cfg", ".pom",
                                                  ".zip", ".json", ".properties", ".sha1"}:
                if path.resolve() != path.absolute():
                    raise ValueError("Unexpected symlink in Forge preparation")
                yield path.relative_to(root)


def unpack_jars(bundle, destination, target):
    # A full owner is currently below 150 MiB. Bound decoding and reject links.
    remaining = JAR_LIMIT
    extracted = set()
    with subprocess.Popen(["zstd", "-qdc", "--memory=64MB", bundle], stdout=subprocess.PIPE) as process:
        with tarfile.open(fileobj=process.stdout, mode="r|") as stream:
            for member in stream:
                remaining -= member.size
                path = Path(member.name)
                if (member.size < 0 or remaining < 0 or not member.isreg() or member.issparse() or
                        path.suffix != ".jar" or path.is_absolute() or ".." in path.parts or path in extracted):
                    raise ValueError("Invalid Forge cache member")
                # Preserve Mavenizer timestamps, never ownership or executable bits.
                data = member.replace(uid=None, gid=None, uname=None, gname=None,
                                      mode=member.mode & 0o644, deep=False)
                stream.extract(data, destination, filter="data")
                extracted.add(path)
        # Consume the tar padding so zstd can check its frame checksum.
        padding = process.stdout.read(tarfile.RECORDSIZE + 1)
        if len(padding) > tarfile.RECORDSIZE or padding.strip(b"\0") or process.wait():
            raise ValueError("Damaged Forge cache stream")
    if not extracted or extracted != set(outputs(destination, target)):
        raise ValueError("Unexpected Forge cache contents")


def transfer(target, key, stage):
    live = GRADLE / "caches/minecraftforge/forgegradle/mavenizer/caches/forge"
    archive = Path.home() / ".cache/cbbg-forge" / key
    bundle = archive / "jars.zst"
    if stage or not bundle.exists():
        return transfer_files(target, key, live, archive, stage)
    with tempfile.TemporaryDirectory(dir=archive.parent) as directory:
        try:
            if bundle.is_symlink() or not bundle.is_file():
                raise ValueError("Invalid Forge cache bundle")
            unpack_jars(bundle, Path(directory), target)
        except (OSError, ValueError, EOFError, OverflowError, tarfile.TarError):
            print(f"::warning::Ignoring damaged Forge cache for {target['id']}")
            return False
        return transfer_files(target, key, live, archive, stage, Path(directory))


def transfer_files(target, key, live, archive, stage, unpacked=None):
    source, destination = (live, archive) if stage else (archive, live)
    manifest = archive / "files.json"
    files = {}
    paths = {path: source / path for path in outputs(source, target)}
    if unpacked:
        if any(path.suffix == ".jar" for path in paths):
            print(f"::warning::Mixed Forge cache formats for {target['id']}")
            return False
        paths.update({path: unpacked / path for path in outputs(unpacked, target)})
    for path, original in paths.items():
        with original.open("rb") as stream:
            files[str(path)] = hashlib.file_digest(stream, "sha256").hexdigest()
    for marker in ("decompile/decompile.jar", f"official/{target['minecraft']}/recompiled.jar",
                   "metadata.zip.variants"):
        if not any(name.endswith("/" + marker) and name + ".cache" in files for name in files):
            print(f"::warning::Incomplete Forge preparation for {target['id']}, missing {marker} or sidecar")
            return False
    record = {"key": key, "files": files}
    if not stage:
        try:
            valid = json.loads(manifest.read_bytes()) == record
        except (FileNotFoundError, ValueError):
            valid = False
        if not valid:
            print(f"::warning::Ignoring damaged Forge cache for {target['id']}")
            return False
    jars = [p for p in paths if p.suffix == ".jar"] if stage else []
    if stage and sum(paths[p].stat().st_size for p in jars) > JAR_LIMIT:
        print(f"::warning::Skipping oversized Forge preparation for {target['id']}")
        return False
    for path, original in paths.items():
        if stage and path.suffix == ".jar":
            continue
        (destination / path).parent.mkdir(parents=True, exist_ok=True)
        if unpacked and original.is_relative_to(unpacked):
            shutil.move(original, destination / path)
        else:
            shutil.copy2(original, destination / path)
    if stage:
        # Keep similar JARs within a 64 MiB window, even when their ZIP headers differ.
        jars.sort(key=lambda p: (-paths[p].stat().st_size, p))
        subprocess.run(["tar", "--posix", "--hard-dereference", "-I", "zstd -1 --long=26 --single-thread",
                        "-cf", archive / "jars.zst", "-C", live, "--", *jars], check=True)
        manifest.write_text(json.dumps(record, sort_keys=True))
    print(f"{'Staged' if stage else 'Restored'} {len(files)} files for {target['id']}")
    return True


def main(command, *args):
    catalog = json.loads(Path("targets.json").read_text())
    owners = {t["id"]: t for t in catalog["targets"]
              if t.get("buildProfile") == "forge-modern" and t["implemented"] and not t.get("artifactOf")}
    if command == "keys":
        targets = args[0].split(",") if args else catalog["ciTargets"]
        selected = [owners[name] for name in targets if name in owners]
        for index, target in enumerate(selected, 1):
            print(f"key{index if index > 1 else ''}={cache_key(target)}")
    elif command in ("restore", "stage"):
        for index, key in enumerate(args, 1):
            if not key:
                continue
            target = owners[key.removeprefix(PREFIX).rsplit("-", 1)[0]]
            if key != cache_key(target):
                raise ValueError("Forge inputs changed")
            valid = transfer(target, key, command == "stage")
            if command == "stage" and valid:
                with Path(os.environ["GITHUB_OUTPUT"]).open("a") as output:
                    print(f"key{index if index > 1 else ''}={key}", file=output)
    else:
        raise ValueError(command)


if __name__ == "__main__":
    main(*sys.argv[1:])

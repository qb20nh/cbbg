"""Share versioned Forge Mavenizer outputs between Linux CI jobs."""

import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import sys


PROFILE = Path("build-config/forge-modern")
GRADLE = Path(os.environ.get("GRADLE_USER_HOME") or Path.home() / ".gradle")
PREFIX = "cbbg-forge-v1-"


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
    inputs = [target, tools, os.environ["RUNNER_OS"], os.environ["RUNNER_ARCH"], str(GRADLE)]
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


def transfer(target, key, stage):
    live = GRADLE / "caches/minecraftforge/forgegradle/mavenizer/caches/forge"
    archive = Path.home() / ".cache/cbbg-forge" / key
    source, destination = (live, archive) if stage else (archive, live)
    manifest = archive / "files.json"
    files = {}
    for path in outputs(source, target):
        with (source / path).open("rb") as stream:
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
    for path in files:
        (destination / path).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source / path, destination / path)
    if stage:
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

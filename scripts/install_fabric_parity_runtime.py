#!/usr/bin/env python3
"""Install a catalog-pinned Fabric, Quilt or Legacy Fabric runtime for packaged-artifact tests."""

import argparse
import hashlib
from importlib.metadata import version
import io
import json
from pathlib import Path
from urllib.parse import quote
import zipfile

from runtime_catalog import load_catalog, loader_profile, select_targets
from fabric_runtime_lock import (capture_runtime, fabric_1165_libraries, fabric_command,
                                 profile_sha256, verify_runtime)


QUILT_MAVEN = 'https://maven.quiltmc.org/repository/release/'


def quilt_profile(target, content):
    """Use the pinned loader's client classpath, in the order used by the installed smoke."""
    pins = target['dependencies']
    if hashlib.sha256(content).hexdigest() != pins['loaderSha256']:
        raise ValueError('Quilt loader checksum mismatch')
    with zipfile.ZipFile(io.BytesIO(content)) as jar:
        spec = json.loads(jar.read('quilt_installer.json'))
    minecraft = target['minecraft']
    libraries = [{'name': 'org.quiltmc:quilt-loader:' + pins['loader'], 'url': QUILT_MAVEN}]
    for side in ('common', 'client'):
        libraries.extend({'name': lib['name'], 'url': lib['url']} for lib in spec['libraries'][side])
    if minecraft.startswith('1.'):
        libraries.append({'name': 'net.fabricmc:intermediary:' + minecraft + ':v2',
                          'url': 'https://maven.fabricmc.net/'})
    return {'id': loader_profile(target), 'inheritsFrom': minecraft, 'jar': minecraft,
            'mainClass': spec['mainClass']['client'], 'libraries': libraries}


def validate_profile(profile, target, loader=None):
    loader = loader or target["dependencies"]["loader"]
    identity = loader_profile(target, loader)
    quilt = target.get('loader') == 'quilt'
    main_class = ('org.quiltmc' if quilt else 'net.fabricmc') + '.loader.impl.launch.knot.KnotClient'
    if (profile.get('id') != identity or profile.get('inheritsFrom') != target['minecraft']
            or profile.get('mainClass') != main_class):
        raise ValueError('Loader profile identity mismatch')
    coordinate = 'org.quiltmc:quilt-loader:' if quilt else 'net.fabricmc:fabric-loader:'
    loaders = [lib['name'] for lib in profile.get('libraries', [])
               if lib['name'].startswith(('net.fabricmc:fabric-loader:', 'org.quiltmc:quilt-loader:'))]
    if loaders != [coordinate + loader]:
        raise ValueError('Profile loader mismatch')
    return identity


def require_hash(path, algorithm, expected):
    with path.open('rb') as stream:
        if hashlib.file_digest(stream, algorithm).hexdigest() != expected:
            raise ValueError(f'Runtime checksum mismatch: {path}')


def _mojang_version(minecraft):
    import requests

    response = requests.get('https://piston-meta.mojang.com/mc/game/version_manifest_v2.json', timeout=30)
    response.raise_for_status()
    try:
        return next(item for item in response.json()['versions'] if item['id'] == minecraft)
    except StopIteration as error:
        raise ValueError(f'Minecraft {minecraft} is missing from the Mojang manifest') from error


def install_locked(runtime, profile, lock, callback):
    identity = profile['id']
    parent = profile['inheritsFrom']
    entry = _mojang_version(parent)
    from minecraft_launcher_lib.command import inherit_json
    from minecraft_launcher_lib.install import download_file, install_assets, install_libraries
    from minecraft_launcher_lib.natives import get_natives

    base_name = f'versions/{parent}/{parent}.json'
    base = runtime / base_name
    download_file(entry['url'], str(base), callback, sha1=entry['sha1'])
    require_hash(base, 'sha256', lock['files'][base_name])
    metadata = json.loads(base.read_bytes())
    client = metadata['downloads']['client']
    download_file(client['url'], str(base.with_suffix('.jar')), callback, sha1=client['sha1'])

    # Launcher-lib interprets the legacy LWJGL coordinate as already downloaded
    # when extracting its native classifier. Install that archive in Maven layout.
    for library in profile['libraries']:
        classifier = get_natives(library)
        if classifier and 'downloads' not in library:
            group, artifact, revision = library['name'].split(':')
            coordinate = Path(*group.split('.'), artifact, revision, f'{artifact}-{revision}-{classifier}.jar')
            url = library['url'] + '/'.join(quote(part, safe='') for part in coordinate.parts)
            path = runtime / 'libraries' / coordinate
            download_file(url, str(path), callback)
            require_hash(path, 'sha256', lock['files']['libraries/' + coordinate.as_posix()])
    # Launcher-lib 8 installs the base coordinate even for a classified JAR.
    if identity.startswith('quilt-loader-') and parent.startswith('1.'):
        relative = f'libraries/net/fabricmc/intermediary/{parent}/intermediary-{parent}-v2.jar'
        download_file('https://maven.fabricmc.net/' + relative.removeprefix('libraries/'),
                      str(runtime / relative), callback)
        require_hash(runtime / relative, 'sha256', lock['files'][relative])
    if parent == '1.16.5':
        install_1165_libraries(runtime, callback)
    libraries = inherit_json(profile, runtime)['libraries']
    if identity.startswith('quilt-loader-'):
        # LWJGL 3.2.2 native JARs overwrite each other's manifests and module
        # descriptors in parallel. Keep only native payloads in the extraction.
        for library in libraries:
            if library.get('natives') and 'downloads' in library:
                library.setdefault('extract', {'exclude': ['META-INF/']})
    install_libraries(identity, libraries, str(runtime), callback, max_workers=4)
    verify_runtime(runtime, identity, fabric_command(runtime, identity), lock)

    install_assets(metadata, str(runtime), callback, max_workers=4)
    assets = metadata['assetIndex']
    asset_index = runtime / 'assets' / 'indexes' / (metadata['assets'] + '.json')
    require_hash(asset_index, 'sha1', assets['sha1'])
    for content_hash in {entry['hash'] for entry in json.loads(asset_index.read_bytes())['objects'].values()}:
        require_hash(runtime / 'assets' / 'objects' / content_hash[:2] / content_hash, 'sha1', content_hash)
    logging = metadata.get('logging', {}).get('client')
    if logging:
        file = logging['file']
        path = runtime / 'assets' / 'log_configs' / file['id']
        download_file(file['url'], str(path), callback, sha1=file['sha1'])
        require_hash(path, 'sha1', file['sha1'])


def _installation_options():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", required=True)
    parser.add_argument("--runtime", type=Path, required=True)
    parser.add_argument("--shared-runtime", type=Path)
    parser.add_argument("--runtime-lock", type=Path, help="Pinned Linux x86-64 lock for Legacy Fabric and Quilt")
    parser.add_argument("--resume", action="store_true")
    parser.add_argument("--loader-version", help="Loader under compatibility testing")
    args = parser.parse_args()
    selected = select_targets(load_catalog(), args.target)
    if len(selected) != 1 or selected[0]["loader"] not in ("fabric", "legacy-fabric", "quilt"):
        parser.error("Select exactly one Fabric, Legacy Fabric or Quilt target")
    target = selected[0]
    locked = target["loader"] in ("legacy-fabric", "quilt")
    if locked and (args.runtime_lock is None or args.loader_version not in (None, target["dependencies"]["loader"])):
        parser.error("Legacy Fabric or Quilt installation requires --runtime-lock and the catalog-pinned loader")
    if not locked and args.runtime_lock is not None:
        parser.error("--runtime-lock is for Legacy Fabric or Quilt installations")
    return args, target, locked


def _locked_profile(path, identity, profile_hash):
    if path is None:
        return None, None
    lock_data = path.read_bytes()
    lock = json.loads(lock_data)
    if (lock["profile"] != identity
            or lock.get("profileTimestampFieldsExcluded") != ["time", "releaseTime"]
            or lock["files"][f"versions/{identity}/{identity}.json"] != profile_hash):
        raise ValueError("Loader profile differs from the runtime lock")
    return lock, hashlib.sha256(lock_data).hexdigest()


def _prepare_installation(args, runtime, receipt_path, receipt):
    if args.resume:
        previous = json.loads(receipt_path.read_text(encoding="utf-8"))
        keys = ("target", "profile", "profileSha256", "expectedRuntimeLockSha256")
        if previous.get("installed") is not False or any(previous.get(key) != receipt.get(key) for key in keys):
            raise ValueError("Only an incomplete matching installation may be resumed")
    else:
        runtime.mkdir(parents=True, exist_ok=False)
    receipt_path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")


def install_1165_libraries(runtime, callback):
    from minecraft_launcher_lib.install import download_file

    for _, coordinate, digest in fabric_1165_libraries():
        destination = runtime / 'libraries' / coordinate
        download_file('https://repo.maven.apache.org/maven2/' + coordinate.as_posix(),
                      str(destination), callback)
        require_hash(destination, 'sha256', digest)


def _install_runtime(args, runtime, target, profile, profile_bytes, lock):
    from minecraft_launcher_lib.install import install_minecraft_version

    if args.shared_runtime and not args.resume:
        shared = args.shared_runtime.resolve()
        for name in ("assets", "libraries"):
            source = shared / name
            if not source.is_dir():
                raise ValueError("Shared runtime lacks " + name)
            (runtime / name).symlink_to(source, target_is_directory=True)
    identity = profile['id']
    profile_path = runtime / "versions" / identity / (identity + ".json")
    profile_path.parent.mkdir(parents=True, exist_ok=args.resume)
    profile_path.write_bytes(profile_bytes)
    callback = {"setStatus": lambda text: print(text, flush=True)}
    if lock is None:
        install_minecraft_version(identity, runtime, callback=callback)
        if target['minecraft'] == '1.16.5':
            install_1165_libraries(runtime, callback)
    else:
        install_locked(runtime, profile, lock, callback)
    pinned_loader = target["dependencies"]["loader"]
    loader = args.loader_version or pinned_loader
    if target['loader'] == 'quilt':
        jar = runtime / f'libraries/org/quiltmc/quilt-loader/{loader}/quilt-loader-{loader}.jar'
    else:
        jar = runtime / f'libraries/net/fabricmc/fabric-loader/{loader}/fabric-loader-{loader}.jar'
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()
    expected = target["dependencies"].get("loaderSha256") if loader == pinned_loader else None
    if expected is not None and digest != expected:
        raise ValueError("Installed loader checksum mismatch")
    if lock is None:
        lock = capture_runtime(runtime, identity, fabric_command(runtime, identity))
    lock_bytes = (json.dumps(lock, indent=2) + '\n').encode('utf-8')
    (runtime / 'cbbg-runtime-lock.json').write_bytes(lock_bytes)
    return digest, hashlib.sha256(lock_bytes).hexdigest()


def main():
    args, target, locked = _installation_options()
    loader = args.loader_version or target["dependencies"]["loader"]
    if version("minecraft-launcher-lib") != "8.0":
        raise ValueError("Use minecraft-launcher-lib==8.0 in an isolated environment")
    import requests

    if target['loader'] == 'quilt':
        url = QUILT_MAVEN + f'org/quiltmc/quilt-loader/{loader}/quilt-loader-{loader}.jar'
    else:
        host = "meta.legacyfabric.net" if target['loader'] == 'legacy-fabric' else "meta.fabricmc.net"
        url = ("https://" + host + "/v2/versions/loader/" + target["minecraft"]
               + "/" + loader + "/profile/json")
    response = requests.get(url, timeout=30)
    response.raise_for_status()
    if target['loader'] == 'quilt':
        profile = quilt_profile(target, response.content)
        profile_bytes = json.dumps(profile, indent=2).encode()
    else:
        profile = response.json()
        profile_bytes = response.content
    identity = validate_profile(profile, target, loader)
    profile_hash = profile_sha256(profile_bytes, exclude_timestamps=locked)
    lock, lock_hash = _locked_profile(args.runtime_lock, identity, profile_hash)
    runtime = args.runtime.resolve()
    receipt_path = runtime / "cbbg-install-receipt.json"
    receipt = {"target": target["id"], "profile": identity, "source": url,
               "profileSha256": profile_hash,
               "installed": False, "runtimeTested": False}
    if locked:
        receipt["expectedRuntimeLockSha256"] = lock_hash
    _prepare_installation(args, runtime, receipt_path, receipt)
    try:
        loader_hash, runtime_hash = _install_runtime(args, runtime, target, profile, profile_bytes, lock)
        receipt.update(installed=True, loaderSha256=loader_hash, runtimeLockSha256=runtime_hash)
    finally:
        receipt_path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()

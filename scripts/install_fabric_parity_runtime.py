#!/usr/bin/env python3
"""Install a catalog-pinned Fabric, Quilt or Legacy Fabric runtime for packaged-artifact tests."""

import argparse
import hashlib
from importlib.metadata import version
import io
import json
import shutil
from pathlib import Path
from urllib.parse import quote
import zipfile

from runtime_catalog import load_catalog, loader_profile, select_targets
from fabric_runtime_lock import (capture_runtime, checked_asset_index, fabric_1165_libraries,
                                 fabric_command, profile_sha256, verify_runtime)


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


# Mojang can replace a version's asset index. Resolve the locked SHA-256
# to its original package address, even across loaders for the same version.
MOJANG_PACKAGES = {
    '56dac2e1caa872d7e37a7b5523056cd812dca94f912ad2bd652817bee60edca4': '832d95b9f40699d4961394dcf6cf549e65f15dc5',
    '3eeeab7b3165cc5263dc26ff8fe114fdb718b75a0244efead9d19635d090ba72': 'fba9f7833e858a1257d810d21a3a9e3c967f9077',
    '9db1f31c8e862b5f59bd7da72aa2ff850ca35d709a8e3f300e027e5c5abfa828': '1a561f13f2d007d968f01636e726bbb5aabbf01f',
    '5b4ed0444276fe04346ac1147e22ade7f1779695baf3dc4daca6acf3901a14c7': '9ffd2bd611f007a11d9f1429f74b3d01bb8e84eb',
    '38b9d056dcfde60030f4cfebf168b76e1ad873366fdb03b715bb94ae0bb2fb1d': 'da2429a8f122eb71e48cf7f70a996536fba55088',
    'bb0a1413744530df54451e4f973bac81b1e27477999e79cfe7e66aaf6d4db6e6': 'dfd8a7b2515a97eeea2c32af7645bc7794911eec',
    'c777c905e70200bf7320364d9478b6c069c5599c348cbb22498b9d79e7f2faab': 'c3450e3aea95635510c29b470bb2b720023876e5',
    '834577b3e628e9f073426c0fc6692640bc138b86b855c610d7a16cbf3edde1f2': '956b9b8bbce1d125e058b3f9a813f3fd448f1793',
    '2a8f2b9937eaa72b06bd7e1ac21ce31c8232a21707c566a18e06a23fa2363482': '0cf08675e8ca56593f47d784776cb6cd39d1fde6',
    '265c7e47aad4c74f6085a49667d3a828f48d63f484def2ae70b5e426e5b7cba6': 'ed5d8789ed29872ea2ef1c348302b0c55e3f3468',
    '0367180c0857a595421b2f7b966a34dba073ed7eb2eef50acabd1cfcac17c419': 'b8f6498ca1d64b8bdec8f9fa2c639b910121e574',
    'cda135adc960bb36c4144fc25d98a01ac887c30df6b910613f641a495292375b': '5600da20e0cfb0d749bdf737e9911e95356557f2',
    '9f47a97f2238bb305f390c1127b8081cf452116341d979de4497dcfde67f28d9': 'fe16af51181f0517f35969b56e125d21c21bdf3f',
    '07326d3dfb8b03f6bcf50de5e96c5215fe465cfdc13b497c68556d8306fd0dcc': 'e8f220e0a86281990a85efb5691d99418186ebfb',
    '2cceac21852d11d421d82a87e5ea248793318d99b81157d9568148e90cf4f80a': 'dac648b20a6ee96e94654edc70c44738031e432e',
    '260abe9a23f9a195842ec243df21bfa4af8b38cd2f6a82e957b962ffd0cc5282': 'b8e468c898065999058a254550f4bfd8266ffa89',
    'dac46924cc1cf012a42ee43ef955c2a347639891bea62def98c9f8f8b09aa0ce': 'daeed026145a189ff7234dcd8ed5b916dc18fa9b',
    'c6507ef0176af6ab8a572d20b44f6f9818f0094c2c26ec99cbd20893941d1172': 'a49f7d618fe9028d0a983d6dc24c8194b0e5dfb7',
    'aecd9e63fe0361b934a76b5e41332ef571c2e2977ee68fdc9f4cbb79b5a37c76': '3a6156214e8e872d28b5b9e8a0ec6d668db7508c',
    '357e97fcea9159ae972397c8dcc6936b54725a203f9058f92cff145f87b4fcf2': '2e78ccd27d8b41f8450ba452a9d47689ee544578',
}


def download_locked_metadata(path, digest, download, callback):
    package = MOJANG_PACKAGES.get(digest)
    if not package:
        raise ValueError(f'No pinned Mojang package for {path.name} ({digest})')
    url = f'https://piston-meta.mojang.com/v1/packages/{package}/{path.name}'
    download(url, str(path), callback, sha1=package)
    require_hash(path, 'sha256', digest)
    return json.loads(path.read_bytes())


def library_batches(libraries):
    """Launcher-lib 8 writes the base JAR even for native and classifier entries."""
    batches = []
    counts = {}
    for library in libraries:
        coordinate = tuple(library['name'].split(':')[:3])
        index = counts.get(coordinate, 0)
        if index == len(batches):
            batches.append([])
        batches[index].append(library)
        counts[coordinate] = index + 1
    return batches


def configure_native_extraction(libraries, identity, parent):
    # LWJGL 3.2.2 native JARs overwrite each other's manifests and module
    # descriptors in parallel. Keep only native payloads in the extraction.
    if not identity.startswith('quilt-loader-') and parent not in ('1.16.5', '1.18.2'):
        return
    for library in libraries:
        if library.get('natives') and 'downloads' in library:
            library.setdefault('extract', {'exclude': ['META-INF/']})


def install_locked(runtime, profile, lock, callback):
    identity = profile['id']
    parent = profile['inheritsFrom']
    from minecraft_launcher_lib.command import inherit_json
    from minecraft_launcher_lib.install import download_file, install_libraries
    from minecraft_launcher_lib.natives import get_natives

    base_name = f'versions/{parent}/{parent}.json'
    base = runtime / base_name
    metadata = download_locked_metadata(base, lock['files'][base_name], download_file, callback)
    client = metadata['downloads']['client']
    download_file(client['url'], str(base.with_suffix('.jar')), callback, sha1=client['sha1'])

    profile_jar = f'versions/{identity}/{identity}.jar'
    if profile_jar in lock['files']:
        require_hash(base.with_suffix('.jar'), 'sha256', lock['files'][profile_jar])
        shutil.copyfile(base.with_suffix('.jar'), runtime / profile_jar)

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
    configure_native_extraction(libraries, identity, parent)
    for batch in library_batches(libraries):
        install_libraries(identity, batch, str(runtime), callback, max_workers=4)
    _install_locked_assets(runtime, metadata, callback)
    verify_runtime(runtime, identity, fabric_command(runtime, identity), lock)


def _install_locked_assets(runtime, metadata, callback):
    from minecraft_launcher_lib.install import download_file, install_assets

    install_assets(metadata, str(runtime), callback, max_workers=4)
    asset_index = checked_asset_index(runtime, metadata)
    for content_hash in {entry['hash'] for entry in json.loads(asset_index.read_bytes())['objects'].values()}:
        require_hash(runtime / 'assets' / 'objects' / content_hash[:2] / content_hash, 'sha1', content_hash)
    logging = metadata.get('logging', {}).get('client')
    if logging:
        file = logging['file']
        path = runtime / 'assets' / 'log_configs' / file['id']
        download_file(file['url'], str(path), callback, sha1=file['sha1'])
        require_hash(path, 'sha1', file['sha1'])


def parse_installation_options(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target", required=True)
    parser.add_argument("--runtime", type=Path, required=True)
    parser.add_argument("--shared-runtime", type=Path)
    parser.add_argument("--runtime-lock", type=Path, help="Pinned Linux x86-64 lock (required for Legacy Fabric and Quilt)")
    parser.add_argument("--resume", action="store_true")
    parser.add_argument("--loader-version", help="Loader under compatibility testing")
    args = parser.parse_args(argv)
    selected = select_targets(load_catalog(), args.target)
    if len(selected) != 1 or selected[0]["loader"] not in ("fabric", "legacy-fabric", "quilt"):
        parser.error("Select exactly one Fabric, Legacy Fabric or Quilt target")
    target = selected[0]
    if target["loader"] != "fabric" and args.runtime_lock is None:
        parser.error("Legacy Fabric or Quilt installation requires --runtime-lock")
    if args.runtime_lock is not None and args.loader_version not in (None, target["dependencies"]["loader"]):
        parser.error("Locked installation requires the catalog-pinned loader")
    return args, target, args.runtime_lock is not None


def _legacy_profile(profile, files):
    # Legacy Meta omits this section if it cannot read Mojang's manifest.
    # Restore only a missing group. The entire profile still has to match its lock.
    libraries = profile['libraries']
    if any(lib['name'].startswith('org.lwjgl.lwjgl:') for lib in libraries):
        return profile
    versions = [path.split('/')[-2] for path in files if path.startswith('libraries/org/lwjgl/lwjgl/lwjgl/')]
    if len(versions) != 1:
        return profile
    lwjgl = [{'name': f'org.lwjgl.lwjgl:{name}:{versions[0]}', 'url': 'https://maven.legacyfabric.net/'}
             for name in ('lwjgl', 'lwjgl_util', 'lwjgl-platform')]
    lwjgl[-1].update(extract={'exclude': ['META-INF/']},
                     natives={system: 'natives-' + system for system in ('linux', 'osx', 'windows')})
    return dict(profile, libraries=libraries + lwjgl)


def _runtime_lock(path, identity):
    if path is None:
        return None, None
    lock_data = path.read_bytes()
    lock = json.loads(lock_data)
    if lock["profile"] != identity or lock.get("profileTimestampFieldsExcluded") != ["time", "releaseTime"]:
        raise ValueError("Loader profile differs from the runtime lock")
    return lock, lock_data


def _prepare_installation(args, runtime, receipt_path, receipt):
    if args.resume:
        previous = json.loads(receipt_path.read_text(encoding="utf-8"))
        keys = ("target", "profile", "profileSha256", "expectedRuntimeLockSha256")
        if previous.get("installed") is not False or any(previous.get(key) != receipt.get(key) for key in keys):
            raise ValueError("Only an incomplete matching installation may be resumed")
        if (runtime / 'assets').is_symlink():
            raise ValueError('Cannot resume with shared asset indexes. Use a new runtime directory.')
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


def link_shared_runtime(runtime, shared):
    for name in ('assets', 'libraries'):
        if not (shared / name).is_dir():
            raise ValueError('Shared runtime lacks ' + name)
    # Two pinned versions of the same index (e.g. 34.json) can name different objects.
    objects = shared / 'assets' / 'objects'
    objects.mkdir(exist_ok=True)
    (runtime / 'assets').mkdir()
    (runtime / 'assets/objects').symlink_to(objects, target_is_directory=True)
    (runtime / 'libraries').symlink_to(shared / 'libraries', target_is_directory=True)


def _install_runtime(args, runtime, target, profile, profile_bytes, lock, lock_bytes):
    from minecraft_launcher_lib.install import install_minecraft_version

    if args.shared_runtime and not args.resume:
        link_shared_runtime(runtime, args.shared_runtime.resolve())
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
    args, target, locked = parse_installation_options()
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
    lock, lock_bytes = _runtime_lock(args.runtime_lock, identity)
    if target['loader'] == 'legacy-fabric':
        profile = _legacy_profile(profile, lock['files'])
        profile_bytes = json.dumps(profile, indent=2).encode()
    profile_hash = profile_sha256(profile_bytes, exclude_timestamps=locked)
    if locked and lock["files"][f"versions/{identity}/{identity}.json"] != profile_hash:
        raise ValueError("Loader profile differs from the runtime lock")
    runtime = args.runtime.resolve()
    receipt_path = runtime / "cbbg-install-receipt.json"
    receipt = {"target": target["id"], "profile": identity, "source": url,
               "profileSha256": profile_hash,
               "installed": False, "runtimeTested": False}
    if locked:
        receipt["expectedRuntimeLockSha256"] = hashlib.sha256(lock_bytes).hexdigest()
    _prepare_installation(args, runtime, receipt_path, receipt)
    try:
        loader_hash, runtime_hash = _install_runtime(args, runtime, target, profile, profile_bytes, lock, lock_bytes)
        receipt.update(installed=True, loaderSha256=loader_hash, runtimeLockSha256=runtime_hash)
    finally:
        receipt_path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()

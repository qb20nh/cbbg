"""Fingerprint installed Fabric launch inputs; does not establish runtime acceptance."""

import argparse
import hashlib
from importlib.metadata import version
import json
import os
from pathlib import Path
import re


# Client XML from Mojang's 1.7.10 and 1.12.2–1.16.5 version manifests.
# The runtime locks cover the profiles and JARs, not assets/log_configs.
CLIENT_112_LOGGING = ('client-1.12.xml', '03e30ee5bd5c1fc723d1049e2e4e8b3ad4c4992514f3206fc4b54637488b83e4')
LEGACY_LOGGING = {
    '1.7.10': ('client-1.7.xml', 'dca9a1804df74776ddcb5f50ddc3f86fff51a656352f7990ede50fe74c988eea'),
    '1.12.2': CLIENT_112_LOGGING,
    '1.16.5': CLIENT_112_LOGGING,
}


def verify_legacy_logging(runtime, profile, command):
    runtime = Path(runtime)
    metadata = json.loads((runtime / 'versions' / profile / (profile + '.json')).read_bytes())
    name, expected = LEGACY_LOGGING[metadata['inheritsFrom']]
    path = runtime / 'assets' / 'log_configs' / name
    options = [arg for arg in command
               if arg.partition('=')[0] in ('-Dlog4j.configurationFile', '-Dlog4j2.configurationFile')]
    if (options != ['-Dlog4j.configurationFile=' + str(path)]
            or command.index(options[0]) >= command.index(metadata['mainClass'])):
        raise ValueError('Expected only the Mojang client logging configuration')
    if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError('Missing or changed Mojang client logging configuration')


def profile_sha256(data, *, exclude_timestamps):
    if exclude_timestamps:
        metadata = json.loads(data)
        metadata.pop('time', None)
        metadata.pop('releaseTime', None)
        data = json.dumps(metadata, sort_keys=True, separators=(',', ':')).encode('utf-8')
    return hashlib.sha256(data).hexdigest()

def installed_profiles(runtime, profile):
    profiles = []
    files = {}
    current = profile
    while current is not None:
        if (not isinstance(current, str) or not re.fullmatch(r'[A-Za-z0-9_.+\-]+', current)
                or current in ('.', '..') or current in profiles):
            raise ValueError('Invalid or cyclic profile inheritance')
        profiles.append(current)
        name = f'versions/{current}/{current}.json'
        metadata = json.loads((runtime / name).read_text(encoding='utf-8'))
        if metadata.get('id') != current:
            raise ValueError('Profile identity mismatch')
        files[name] = metadata
        current = metadata.get('inheritsFrom')
    return profiles, files


def capture_runtime(runtime, profile, command, *, exclude_profile_timestamps=True):
    runtime = Path(runtime).absolute()

    def relative(path):
        # Keep logical paths through shared library symlinks, but reject paths
        # outside the runtime rather than recording arbitrary host files.
        return Path(os.path.abspath(path)).relative_to(runtime).as_posix()

    classpath = launch_classpath(command, relative)
    profiles, profile_files = installed_profiles(runtime, profile)
    files = set(classpath) | profile_files.keys()

    native_directories = [relative(arg.split('=', 1)[1]) for arg in command
                          if arg.startswith('-Djava.library.path=')]
    if len(native_directories) != 1:
        raise ValueError('Expected exactly one native library directory')
    for directory in native_directories:
        files.update(relative(path) for path in (runtime / directory).rglob('*') if path.is_file())
    digests = runtime_file_digests(runtime, files, profile, exclude_profile_timestamps)
    lock = {'schemaVersion': 1, 'scope': 'classpath-profiles-native-libraries',
            'profile': profile, 'profiles': profiles, 'classpath': classpath,
            'nativeDirectories': native_directories, 'files': digests}
    if exclude_profile_timestamps:
        lock['profileTimestampFieldsExcluded'] = ['time', 'releaseTime']
    return lock


def launch_classpath(command, relative):
    if command.count('-cp') != 1:
        raise ValueError('Expected exactly one launch classpath')
    classpath = command[command.index('-cp') + 1].split(os.pathsep)
    if not classpath or any(not path for path in classpath):
        raise ValueError('Empty launch classpath')
    return [relative(path) for path in classpath]


def runtime_file_digests(runtime, files, profile, exclude_profile_timestamps):
    digests = {}
    for name in sorted(files):
        if exclude_profile_timestamps and name == f'versions/{profile}/{profile}.json':
            digests[name] = profile_sha256((runtime / name).read_bytes(), exclude_timestamps=True)
        else:
            with (runtime / name).open('rb') as stream:
                digests[name] = hashlib.file_digest(stream, 'sha256').hexdigest()
    return digests


def checked_asset_index(runtime, metadata):
    index = runtime / 'assets/indexes' / (metadata['assets'] + '.json')
    if not index.is_file():
        raise ValueError(f'Missing Minecraft asset index: {index}')
    with index.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha1').hexdigest() != metadata['assetIndex']['sha1']:
            raise ValueError(f'Minecraft asset index differs from the pinned version: {index}')
    return index


def verify_runtime(runtime, profile, command, expected):
    policy = expected.get('profileTimestampFieldsExcluded')
    if policy not in (None, ['time', 'releaseTime']):
        raise ValueError('Unknown profile hash policy')
    if capture_runtime(runtime, profile, command,
                       exclude_profile_timestamps=policy is not None) != expected:
        raise ValueError('Runtime inputs differ from the recorded lock')
    runtime = Path(runtime)
    parent = expected['profiles'][-1]
    metadata = json.loads((runtime / 'versions' / parent / (parent + '.json')).read_bytes())
    if 'assetIndex' in metadata:
        checked_asset_index(runtime, metadata)


def fabric_1165_libraries():
    """Use the same Java 8 libraries for installed 1.16.5 checks as the packaged smoke."""
    for group, name, old, new, digest in (
        ('net/sf/jopt-simple', 'jopt-simple', '5.0.3', '5.0.4',
         'df26cc58f235f477db07f753ba5a3ab243ebe5789d9f89ecf68dd62ea9a66c28'),
        ('org/apache/logging/log4j', 'log4j-api', '2.8.1', '2.26.1',
         'f1810a4704ccce019d02bba029dc02a4f2ac0c997f647b465e7d409c1927f822'),
        ('org/apache/logging/log4j', 'log4j-core', '2.8.1', '2.26.1',
         '2ec8c3bf5a6d7c89be8620116a2fc973f7dda1ad0261ad393c4d4726edfd3dcb'),
    ):
        directory = Path(group, name)
        yield directory / old / f'{name}-{old}.jar', directory / new / f'{name}-{new}.jar', digest


def resolve_fabric_command(runtime, profile, command):
    """Resolve installed client libraries before locking or launching."""
    runtime = Path(runtime).absolute()
    path = runtime / 'versions' / profile / (profile + '.json')
    metadata = json.loads(path.read_text(encoding='utf-8'))
    libraries = metadata.get('libraries', [])
    if metadata.get('inheritsFrom') == '1.16.5':
        directory = runtime / 'libraries'
        replacements = {str(directory / old): str(directory / new)
                        for old, new, _ in fabric_1165_libraries()}
        return _replace_classpath(command, replacements)
    if not any(lib['name'].startswith('net.legacyfabric:intermediary:') for lib in libraries):
        return command

    parent = metadata['inheritsFrom']
    parent_path = runtime / 'versions' / parent / (parent + '.json')
    parent_libraries = json.loads(parent_path.read_text(encoding='utf-8'))['libraries']
    # Launcher-lib 8.0 expands native-only coordinates as ordinary JARs. For
    # Maven classifiers without a downloads block it also puts the classifier
    # in the version directory, instead of only in the filename.
    replacements = {str(path.with_suffix('.jar')): str(parent_path.with_suffix('.jar'))}
    for library in libraries + parent_libraries:
        natives = library.get('natives', {})
        if not natives or 'artifact' in library.get('downloads', {}):
            continue
        group, artifact, library_version = library['name'].split(':')
        directory = runtime.joinpath('libraries', *group.split('.'), artifact)
        jar = artifact + '-' + library_version
        replacements[str(directory / library_version / (jar + '.jar'))] = None
        if 'downloads' not in library:
            for classifier in natives.values():
                filename = jar + '-' + classifier + '.jar'
                replacements[str(directory / (library_version + '-' + classifier) / filename)] = (
                    str(directory / library_version / filename))

    return _replace_classpath(command, replacements)


def _replace_classpath(command, replacements):
    index = command.index('-cp') + 1
    entries = [replacements.get(entry, entry) for entry in command[index].split(os.pathsep)]
    return command[:index] + [os.pathsep.join(entry for entry in entries if entry is not None)] + command[index + 1:]


def fabric_command(runtime, profile):
    if version('minecraft-launcher-lib') != '8.0':
        raise ValueError('Use minecraft-launcher-lib==8.0 in an isolated environment')
    from minecraft_launcher_lib.command import get_minecraft_command
    # This is only command resolution. Never persist authentication arguments.
    command = get_minecraft_command(profile, str(Path(runtime).absolute()), {
        'username': 'CbbgParity', 'uuid': '00000000000000000000000000000001', 'token': '0'})
    return resolve_fabric_command(runtime, profile, command)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime', type=Path, required=True)
    parser.add_argument('--profile', required=True)
    parser.add_argument('--lock', type=Path, required=True)
    parser.add_argument('--verify', action='store_true')
    args = parser.parse_args()
    command = fabric_command(args.runtime, args.profile)
    if args.verify:
        verify_runtime(args.runtime, args.profile, command,
                       json.loads(args.lock.read_text(encoding='utf-8')))
        print('Runtime lock verified')
    else:
        lock = capture_runtime(args.runtime, args.profile, command)
        with args.lock.open('x', encoding='utf-8') as stream:
            stream.write(json.dumps(lock, indent=2) + '\n')
        print(f'Recorded {len(lock["files"])} runtime inputs; runtime acceptance remains separate')


if __name__ == '__main__':
    main()

"""Fingerprint installed Fabric launch inputs; does not establish runtime acceptance."""

import argparse
import hashlib
from importlib.metadata import version
import json
import os
from pathlib import Path
import re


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


def verify_runtime(runtime, profile, command, expected):
    policy = expected.get('profileTimestampFieldsExcluded')
    if policy not in (None, ['time', 'releaseTime']):
        raise ValueError('Unknown profile hash policy')
    if capture_runtime(runtime, profile, command,
                       exclude_profile_timestamps=policy is not None) != expected:
        raise ValueError('Runtime inputs differ from the recorded lock')


def resolve_fabric_command(runtime, profile, command):
    """Resolve Legacy Fabric’s client and native-only archives before locking or launching."""
    runtime = Path(runtime).absolute()
    path = runtime / 'versions' / profile / (profile + '.json')
    metadata = json.loads(path.read_text(encoding='utf-8'))
    libraries = metadata.get('libraries', [])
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

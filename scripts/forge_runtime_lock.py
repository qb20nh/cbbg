"""Record and verify the libraries and profiles of an installed Forge client."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import sys
from zipfile import BadZipFile, ZipFile

from fabric_runtime_lock import fabric_command as minecraft_command, installed_profiles
from parity_evidence import digest, read_json


def absolute_launcher_paths(command, option, relative):
    if command.count(option) != 1 or command.index(option) + 1 == len(command):
        raise ValueError(f'Expected exactly one {option} path list')
    paths = command[command.index(option) + 1].split(os.pathsep)
    if any(not Path(path).is_absolute() for path in paths):
        raise ValueError(f'Expected absolute paths for {option}')
    return [relative(path) for path in paths]


def installed_library_paths(libraries, relative):
    # FML loads patched clients and language providers outside the JVM paths.
    # Native libraries shipped inside the installed JARs are covered here too.
    files = set()
    for path in libraries.rglob('*'):
        if path.is_symlink() and path.is_dir():
            raise ValueError('Library subdirectories must be listed directly')
        if path.suffix == '.jar':
            files.add(relative(path))

    return files


def profile_digests(runtime, metadata, profile_json):
    digests = {}
    for name, data in metadata.items():
        if name == profile_json:
            fields = {key: value for key, value in data.items() if key not in ('time', 'releaseTime')}
            content = json.dumps(fields, sort_keys=True, separators=(',', ':')).encode('utf-8')
            digests[name] = hashlib.sha256(content).hexdigest()
        else:
            digests[name] = digest(runtime / name)
    return digests


def capture_runtime(runtime, profile, command, installer):
    runtime = Path(os.path.abspath(runtime))
    profiles, metadata = installed_profiles(runtime, profile)
    profile_json = f'versions/{profile}/{profile}.json'
    with ZipFile(installer) as archive:
        installer_profile = json.loads(archive.read('version.json'))
    if (installer_profile.get('id') != profile
            or installer_profile.get('inheritsFrom') != metadata[profile_json].get('inheritsFrom')):
        raise ValueError('Installer and installed profile differ')

    def relative(path):
        return Path(os.path.abspath(path)).relative_to(runtime).as_posix()

    classpath = absolute_launcher_paths(command, '-cp', relative)
    module_path = absolute_launcher_paths(command, '-p', relative)
    library_directories = [relative(arg.split('=', 1)[1]) for arg in command
                           if arg.startswith('-DlibraryDirectory=')]
    libraries = runtime / 'libraries'
    if library_directories != ['libraries'] or not libraries.is_dir():
        raise ValueError('Expected the installed libraries directory')

    files = set(classpath) | set(module_path)
    # The launcher adds a synthetic profile JAR for inherited versions. Forge
    # supplies its patched client in libraries instead of creating this file.
    profile_jar = f'versions/{profile}/{profile}.jar'
    absent = []
    if profile_jar in classpath and profile_jar not in module_path:
        path = runtime / profile_jar
        if not path.exists() and not path.is_symlink():
            files.remove(profile_jar)
            absent.append(profile_jar)

    files.update(installed_library_paths(libraries, relative))
    digests = {name: digest(runtime / name) for name in sorted(files)}
    digests.update(profile_digests(runtime, metadata, profile_json))
    return {'schemaVersion': 1, 'scope': 'forge-installed-libraries',
            'platform': f'{sys.platform}-{platform.machine()}',
            'installerSha256': digest(installer), 'profile': profile, 'profiles': profiles,
            'classpath': classpath, 'modulePath': module_path, 'absentClasspathEntries': absent,
            'files': dict(sorted(digests.items()))}


def verify_runtime(runtime, profile, command, installer, expected):
    if capture_runtime(runtime, profile, command, installer) != expected:
        raise ValueError('Forge runtime inputs differ from the recorded lock')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime', type=Path, required=True)
    parser.add_argument('--profile', required=True)
    parser.add_argument('--installer', type=Path, required=True)
    parser.add_argument('--lock', type=Path, required=True)
    parser.add_argument('--verify', action='store_true')
    args = parser.parse_args()
    try:
        installed_profiles(args.runtime, args.profile)
        command = minecraft_command(args.runtime, args.profile)
        if args.verify:
            verify_runtime(args.runtime, args.profile, command, args.installer, read_json(args.lock))
            print('Forge runtime lock verified')
        else:
            lock = capture_runtime(args.runtime, args.profile, command, args.installer)
            with args.lock.open('x', encoding='utf-8') as stream:
                stream.write(json.dumps(lock, indent=2) + '\n')
            print(f'Recorded {len(lock["files"])} Forge runtime inputs')
    except (BadZipFile, KeyError, OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == '__main__':
    main()

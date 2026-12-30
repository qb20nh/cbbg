"""Record and verify an installed Forge or NeoForge client."""

import argparse
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path
import platform
import struct
import sys
from zipfile import BadZipFile, ZipFile

from fabric_runtime_lock import fabric_command as minecraft_command, installed_profiles
from parity_evidence import digest, read_json


NEOFORGE_CLIENT = 'net.neoforged.fml.startup.Client'
FORGE_BOOTSTRAP = 'net.minecraftforge.bootstrap.ForgeBootstrap'
FORGE_CLIENT_TARGET = 'forge_client'
FORGE_MODLAUNCHER = 'cpw.mods.modlauncher.Launcher'
FORGE_1165_SRG = 'libraries/net/minecraft/client/1.16.5-20210115.111550/client-1.16.5-20210115.111550-srg.jar'
LAUNCHWRAPPER = 'net.minecraft.launchwrapper.Launch'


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


def special_source_digest(path):
    """Ignore only the DOS timestamps SpecialSource writes at install time."""
    data = bytearray(path.read_bytes())
    with ZipFile(BytesIO(data)) as archive:
        central = archive.start_dir
        for entry in archive.infolist():
            local = entry.header_offset
            # Hash both ZIP headers, compressed bytes and metadata in their original order.
            if (data[local:local + 4] != b'PK\x03\x04' or data[central:central + 4] != b'PK\x01\x02'
                    or data[local + 10:local + 14] != data[central + 12:central + 16]):
                raise ValueError('Inconsistent SpecialSource ZIP headers')
            data[local + 10:local + 14] = data[central + 12:central + 16] = bytes(4)
            # Each central directory record ends with a variable filename, extra field and comment.
            central += 46 + sum(struct.unpack_from('<HHH', data, central + 28))
    return hashlib.sha256(data).hexdigest()


def installed_digests(runtime, launched, libraries, launcher):
    # The 1.16.5 binary patcher consumes the SRG file during installation.
    # Anything on the launch paths, including the patched client, keeps its raw digest.
    files = {name: digest(runtime / name) for name in launched}
    for name in libraries - launched:
        intermediate = launcher == FORGE_MODLAUNCHER and name == FORGE_1165_SRG
        files[name] = (special_source_digest if intermediate else digest)(runtime / name)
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


def verify_forge_1165(command, installer_profile):
    arguments = installer_profile.get('arguments', {}).get('game', [])
    if (installer_profile.get('inheritsFrom') != '1.16.5' or arguments[:2] != ['--launchTarget', 'fmlclient']
            or len(arguments) % 2):
        raise ValueError('Unexpected Forge 1.16.5 installer profile')
    game = command[command.index(FORGE_MODLAUNCHER) + 1:]
    for option, value in zip(arguments[::2], arguments[1::2]):
        if game.count(option) != 1 or game[game.index(option) + 1:][:1] != [value]:
            raise ValueError(f'Unexpected Forge 1.16.5 launch argument: {option}')
        if any(arg.startswith(option + '=') for arg in game):
            raise ValueError(f'Duplicate Forge 1.16.5 launch argument: {option}')


def resolve_inherited_client(runtime, installed, entries):
    profile = installed['id']
    parent = installed['inheritsFrom']
    # Later 1.12.2 installers omit "jar". The launcher then names a nonexistent child
    # JAR instead of the inherited client, leaving Forge without Minecraft classes.
    child = runtime / 'versions' / profile / f'{profile}.jar'
    client = runtime / 'versions' / parent / f'{parent}.jar'
    if ('jar' not in installed and 'downloads' not in installed and str(child) in entries
            and not child.exists() and not child.is_symlink() and str(client) not in entries):
        entries[entries.index(str(child))] = str(client)


def launchwrapper_command(runtime, profile, command):
    """Resolve inherited game files and omit native-only Maven placeholders."""
    runtime = Path(runtime).absolute()
    profiles, metadata = installed_profiles(runtime, profile)
    if len(profiles) != 2 or profiles[1] not in ('1.7.10', '1.12.2'):
        raise ValueError('Unexpected Forge LaunchWrapper inheritance')
    parent = profiles[1]
    parent_metadata = metadata[f'versions/{parent}/{parent}.json']
    placeholders = set()
    for library in parent_metadata['libraries']:
        if library.get('natives') and 'artifact' not in library.get('downloads', {}):
            group, artifact, version = library['name'].split(':')
            directory = runtime.joinpath('libraries', *group.split('.'), artifact, version)
            placeholders.add(str(directory / f'{artifact}-{version}.jar'))
    result = list(command)
    index = result.index('-cp') + 1
    entries = result[index].split(os.pathsep)
    installed = metadata[f'versions/{profile}/{profile}.json']
    resolve_inherited_client(runtime, installed, entries)
    result[index] = os.pathsep.join(path for path in entries if path not in placeholders)
    native = runtime / 'versions' / parent / 'natives'
    return [f'-Djava.library.path={native}' if arg.startswith('-Djava.library.path=') else arg for arg in result]


def verify_tweaker(parent, installer_profile, game):
    prefix = {'1.7.10': 'cpw.mods', '1.12.2': 'net.minecraftforge'}.get(parent)
    tweaker = f'{prefix}.fml.common.launcher.FMLTweaker'
    for args in (installer_profile['minecraftArguments'].split(), game):
        if (not prefix or args.count('--tweakClass') != 1 or any(arg.startswith('--tweakClass=') for arg in args)
                or args[args.index('--tweakClass') + 1:][:1] != [tweaker]):
            raise ValueError('Unexpected Forge LaunchWrapper tweaker')


def launchwrapper_files(runtime, command, installer_profile, relative):
    parent = installer_profile['inheritsFrom']
    game = command[command.index(LAUNCHWRAPPER) + 1:]
    verify_tweaker(parent, installer_profile, game)
    native = runtime / 'versions' / parent / 'natives'
    paths = [arg for arg in command if arg.startswith('-Djava.library.path=')]
    if (paths != [f'-Djava.library.path={native}'] or paths[0] in game
            or not native.is_dir() or native.is_symlink()):
        raise ValueError('Unexpected Forge LaunchWrapper native directory')
    files = list(native.iterdir())
    if not files or any(path.is_symlink() or not path.is_file() for path in files):
        raise ValueError('Expected directly installed Forge native files')
    return {relative(path) for path in files}


def module_paths(command, relative, launcher, installer_profile):
    if launcher not in (FORGE_BOOTSTRAP, NEOFORGE_CLIENT, FORGE_MODLAUNCHER, LAUNCHWRAPPER):
        return absolute_launcher_paths(command, '-p', relative)
    if (installer_profile.get('mainClass') != launcher or command.count(launcher) != 1
            or any(arg.split('=', 1)[0] in ('-p', '--module-path') for arg in command)):
        name = {FORGE_BOOTSTRAP: 'modern Forge', NEOFORGE_CLIENT: 'modern NeoForge',
                FORGE_MODLAUNCHER: 'Forge 1.16.5', LAUNCHWRAPPER: 'Forge LaunchWrapper'}[launcher]
        raise ValueError(f'Unexpected {name} launcher command')
    if launcher == FORGE_MODLAUNCHER:
        verify_forge_1165(command, installer_profile)
    if (launcher == FORGE_BOOTSTRAP and (command.count('--launchTarget') != 1
            or command[command.index('--launchTarget') + 1:][:1] != [FORGE_CLIENT_TARGET])):
        raise ValueError('Unexpected modern Forge client launch target')
    return []


def profile_classpath(runtime, profile, classpath, module_path, installed, modern_neoforge):
    # Inherited versions have a synthetic profile JAR. Record its absence.
    # Modern NeoForge omits that nonexistent entry from its effective launch.
    profile_jar = f'versions/{profile}/{profile}.jar'
    inherited = modern_neoforge and installed.get('inheritsFrom') and 'downloads' not in installed
    if profile_jar in module_path or (profile_jar not in classpath and not inherited):
        return classpath, []
    path = runtime / profile_jar
    if path.exists() or path.is_symlink():
        return classpath, []
    effective = [name for name in classpath if name != profile_jar] if inherited else classpath
    return effective, [profile_jar]


def neoforge_bootstrap(installer_profile, launcher, command):
    # NeoForge 21.1 shares BootstrapLauncher with Forge and still needs its module path.
    if '--fml.neoForgeVersion' not in installer_profile.get('arguments', {}).get('game', []):
        return False
    if (launcher != 'cpw.mods.bootstraplauncher.BootstrapLauncher'
            or installer_profile.get('mainClass') != launcher or command.count(launcher) != 1):
        raise ValueError('Unexpected NeoForge bootstrap launcher')
    version = installer_profile['id'].removeprefix('neoforge-')
    for option, value in (('--fml.neoForgeVersion', version), ('--launchTarget', 'forgeclient')):
        if command.count(option) != 1 or command[command.index(option) + 1:][:1] != [value]:
            raise ValueError(f'Unexpected NeoForge bootstrap argument: {option}')
    return True


def capture_runtime(runtime, profile, command, installer):
    runtime = Path(os.path.abspath(runtime))
    profiles, metadata = installed_profiles(runtime, profile)
    profile_json = f'versions/{profile}/{profile}.json'
    installed_profile = metadata[profile_json]
    with ZipFile(installer) as archive:
        if installed_profile.get('mainClass') == LAUNCHWRAPPER:
            install = json.loads(archive.read('install_profile.json'))
            if 'versionInfo' in install:
                installer_profile = install['versionInfo']
            elif install.get('json') == '/version.json' and install.get('version') == profile:
                installer_profile = json.loads(archive.read('version.json'))
            else:
                raise ValueError('Unexpected Forge LaunchWrapper installer profile')
        else:
            installer_profile = json.loads(archive.read('version.json'))
    if (installer_profile.get('id') != profile
            or installer_profile.get('inheritsFrom') != installed_profile.get('inheritsFrom')):
        raise ValueError('Installer and installed profile differ')

    def relative(path):
        return Path(os.path.abspath(path)).relative_to(runtime).as_posix()

    classpath = absolute_launcher_paths(command, '-cp', relative)
    launcher = installed_profile.get('mainClass')
    module_path = module_paths(command, relative, launcher, installer_profile)
    library_directories = [relative(arg.split('=', 1)[1]) for arg in command
                           if arg.startswith('-DlibraryDirectory=')]
    libraries = runtime / 'libraries'
    expected_directories = [] if launcher in (FORGE_BOOTSTRAP, FORGE_MODLAUNCHER, LAUNCHWRAPPER) else ['libraries']
    if library_directories != expected_directories or not libraries.is_dir():
        raise ValueError('Expected the installed libraries directory')

    modern_neoforge = launcher == NEOFORGE_CLIENT
    classpath, absent = profile_classpath(runtime, profile, classpath, module_path, installed_profile, modern_neoforge)
    files = (set(classpath) | set(module_path)) - set(absent)

    if launcher == LAUNCHWRAPPER:
        files.update(launchwrapper_files(runtime, command, installer_profile, relative))
    digests = installed_digests(runtime, files, installed_library_paths(libraries, relative), launcher)
    digests.update(profile_digests(runtime, metadata, profile_json))
    neoforge = modern_neoforge or neoforge_bootstrap(installer_profile, launcher, command)
    scope = 'neoforge-installed-libraries' if neoforge else 'forge-installed-libraries'
    return {'schemaVersion': 1, 'scope': scope,
            'platform': f'{sys.platform}-{platform.machine()}',
            'installerSha256': digest(installer), 'profile': profile, 'profiles': profiles,
            'classpath': classpath, 'modulePath': module_path, 'absentClasspathEntries': absent,
            'files': dict(sorted(digests.items()))}


def verify_runtime(runtime, profile, command, installer, expected):
    if capture_runtime(runtime, profile, command, installer) != expected:
        raise ValueError('Runtime inputs differ from the recorded lock')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime', type=Path, required=True)
    parser.add_argument('--profile', required=True)
    parser.add_argument('--installer', type=Path, required=True)
    parser.add_argument('--lock', type=Path, required=True)
    parser.add_argument('--verify', action='store_true')
    args = parser.parse_args()
    try:
        _, metadata = installed_profiles(args.runtime, args.profile)
        command = minecraft_command(args.runtime, args.profile)
        if metadata[f'versions/{args.profile}/{args.profile}.json'].get('mainClass') == LAUNCHWRAPPER:
            command = launchwrapper_command(args.runtime, args.profile, command)
        if args.verify:
            expected = read_json(args.lock)
            verify_runtime(args.runtime, args.profile, command, args.installer, expected)
            loader = 'NeoForge' if expected['scope'] == 'neoforge-installed-libraries' else 'Forge'
            print(f'{loader} runtime lock verified')
        else:
            lock = capture_runtime(args.runtime, args.profile, command, args.installer)
            with args.lock.open('x', encoding='utf-8') as stream:
                stream.write(json.dumps(lock, indent=2) + '\n')
            loader = 'NeoForge' if lock['scope'] == 'neoforge-installed-libraries' else 'Forge'
            print(f'Recorded {len(lock["files"])} {loader} runtime inputs')
    except (BadZipFile, KeyError, OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == '__main__':
    main()

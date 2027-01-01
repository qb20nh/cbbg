"""Run the installed Forge or NeoForge window smoke driver."""

import argparse
from hashlib import file_digest
from importlib.metadata import version
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import BadZipFile, ZipFile

from fabric_parity_runtime import java_identity
from forge_parity_runtime import launch_capacity
from forge_runtime_lock import verify_runtime
from parity_evidence import digest, read_json
from runtime_catalog import load_catalog, select_targets

TARGETS = ('1.21.1-forge', '1.21.1-neoforge', '1.21.11-forge', '1.21.11-neoforge', '26.1.2-forge', '26.1.2-neoforge',
           '26.2-forge', '26.2-neoforge')
BACKENDS = ('opengl', 'vulkan')
STAGES = ('SETTINGS_OK', 'BACKEND', 'WORLD_OK', 'DISABLED_OK', 'REENABLED_OK')
DRIVER_CLASS = 'com/qb20nh/cbbg/parity/NativeWindowSmoke.class'
OPTIONS = ('onboardAccessibility:false\nrenderDistance:6\nsimulationDistance:5\n'
           'enableVsync:false\nmaxFps:90\nfullscreen:false\nlang:en_us\n')
CONFIG = {'mode': 'ENABLED', 'pixelFormat': 'RGBA16F', 'stbnSize': 16, 'stbnDepth': 8,
          'stbnSeed': 0, 'strength': 2.0}


def _smoke_markers(log, sodium):
    markers = re.findall(r'\bCBBG_SMOKE_([A-Z_]+)([^\r\n]*)', log)
    if sodium:
        if not markers or markers[0][0] != 'SODIUM_SETTINGS_OK' or markers[0][1].strip():
            raise ValueError('Missing or invalid Sodium settings stage')
        markers = markers[1:]
    if tuple(name for name, _ in markers) != STAGES:
        raise ValueError('Missing, repeated or out-of-order CBBG smoke stages')
    return tuple(detail.strip() for _, detail in markers)


def observe(log, backend, *, sodium=False):
    failure = re.search(r'Window\$WindowInitFailed: (GLFW error [^\r\n]+)', log)
    if failure:
        raise ValueError(f'Window initialization failed: {failure[1]}')
    if re.search(r"Couldn't load mod:cbbg(?:_smoke)? pack metadata:", log):
        raise ValueError('Invalid CBBG pack metadata')
    settings, device, enabled, disabled, reenabled = _smoke_markers(log, sodium)
    renderer = re.fullmatch(r'(OpenGL|Vulkan) \(([^\r\n]+)\)', device, re.IGNORECASE)
    if settings or renderer is None or renderer[1].lower() != backend:
        raise ValueError('Smoke driver recorded an unexpected graphics backend')
    if disabled != 'format=RGBA8_UNORM ditherAdvances=0':
        raise ValueError('Disabled CBBG did not use RGBA8 and stop dithering')
    counts = []
    for stage in (enabled, reenabled):
        match = re.fullmatch(r'format=RGBA16_FLOAT ditherAdvances=(\d+)', stage)
        if match is None or int(match[1]) < 24:
            raise ValueError('Active CBBG did not use RGBA16F and advance dithering')
        counts.append(int(match[1]))
    return {'backend': backend, 'vendor': renderer[2],
            'enabled_advances': counts[0], 'reenabled_advances': counts[1]}


def command_for(args, target, lock, game):
    if args.backend not in target['backends']:
        raise ValueError(f"Unsupported graphics backend for {target['id']}: {args.backend}")
    if version('minecraft-launcher-lib') != '8.0':
        raise ValueError('Use minecraft-launcher-lib==8.0 in an isolated environment')
    from minecraft_launcher_lib.command import get_minecraft_command

    java = java_identity(args.java)
    java_version = target['java']
    if not re.search(rf'version "{java_version}(?:\.|\")', java['versionOutput']):
        raise ValueError(f'The installed window smoke test requires Java {java_version}')
    minecraft = target['minecraft']
    loader = target['loader']
    profile = (f"{minecraft}-forge-{target['dependencies']['forge']}" if loader == 'forge'
               else 'neoforge-' + target['dependencies']['loader'])
    if lock['profile'] != profile or lock['scope'] != f'{loader}-installed-libraries':
        raise ValueError(f"Installed runtime lock differs from {target['id']}")
    runtime = args.runtime.resolve()
    command = get_minecraft_command(profile, str(runtime), {
        'username': 'CbbgSmoke', 'uuid': '00000000000000000000000000000001', 'token': '0',
        'executablePath': java['executable'], 'gameDirectory': str(game),
        'nativesDirectory': str(game / 'natives'), 'customResolution': True,
        'resolutionWidth': '800', 'resolutionHeight': '540',
        'jvmArguments': ['-Xms512m', '-Xmx2G', '-XX:ActiveProcessorCount=4',
                         '-XX:-CreateCoredumpOnCrash', f'-Dcbbg.test.backend={args.backend}',
                         '-DMC_DEBUG_ENABLED=true',
                         '-DMC_DEBUG_PREFER_WAYLAND=' + str(bool(args.wayland_display)).lower()],
    })
    verify_runtime(runtime, profile, command, args.installer, lock)
    command[command.index('-cp') + 1] = os.pathsep.join(
        str(runtime / name) for name in lock['classpath'] if name not in lock['absentClasspathEntries'])
    assets = args.assets.resolve()
    index = read_json(runtime / 'versions' / minecraft / f'{minecraft}.json')['assetIndex']
    index_path = assets / 'indexes' / (index['id'] + '.json')
    with index_path.open('rb') as stream:
        if file_digest(stream, 'sha1').hexdigest() != index['sha1'] or not (assets / 'objects').is_dir():
            raise ValueError(f'Minecraft assets do not match the pinned {minecraft} asset index')
    command[command.index('--assetsDir') + 1] = str(assets)
    if target['renderer'] == 'blaze-gpu-format':
        command += ['--graphicsBackend', args.backend]
    return command, java


def launch_environment(args):
    env = {key: val for key, val in os.environ.items()
           if key not in ('DISPLAY', 'WAYLAND_DISPLAY', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS',
                          '_JAVA_OPTIONS', 'LD_PRELOAD')}
    env.update(XDG_RUNTIME_DIR=str(args.xdg_runtime_dir.resolve()), ALSOFT_DRIVERS='null',
               DISABLE_MANGOHUD='1', DISABLE_VKBASALT='1', DISABLE_GAMESCOPE_WSI='1')
    if args.wayland_display:
        if Path(args.wayland_display).name != args.wayland_display:
            raise ValueError('Specify the Wayland socket name')
        if not (args.xdg_runtime_dir / args.wayland_display).is_socket():
            raise ValueError('The requested Wayland socket is unavailable')
        env.update(WAYLAND_DISPLAY=args.wayland_display, XDG_SESSION_TYPE='wayland', SDL_VIDEODRIVER='wayland')
    else:
        display = re.fullmatch(r':(\d+)(?:\.\d+)?', args.x_display or '')
        # X11 uses this well-known socket directory. We only inspect the socket type.
        # skipcq: BAN-B108
        if display is None or not Path('/tmp/.X11-unix', 'X' + display[1]).is_socket():
            raise ValueError('Specify an available local X11 display')
        env.update(DISPLAY=args.x_display, XDG_SESSION_TYPE='x11', SDL_VIDEODRIVER='x11')
    return env


def run(args):
    target, = select_targets(load_catalog(), args.target)
    game = args.results.resolve()
    if game.exists() or args.results.is_symlink():
        raise ValueError('Choose a new smoke result directory')
    env = launch_environment(args)
    with ZipFile(args.driver) as driver:
        if DRIVER_CLASS not in driver.namelist() or driver.getinfo('cbbg-test.map').file_size == 0:
            raise ValueError('Use the installed smoke driver packaged with its optimized mapping')
    packages = {'cbbg.jar': args.mod, 'parity-driver.jar': args.driver}
    checksums = {name: digest(path) for name, path in packages.items()}
    world_hash = digest(args.world / 'level.dat')
    lock_hash = digest(args.runtime_lock)
    lock = read_json(args.runtime_lock)
    command, java = command_for(args, target, lock, game)
    game.parent.mkdir(parents=True, exist_ok=True)
    launch_capacity(game)
    game.mkdir()
    mods = game / 'mods'
    mods.mkdir()
    for name, path in packages.items():
        shutil.copyfile(path, mods / name)
    if any(digest(mods / name) != checksum for name, checksum in checksums.items()):
        raise ValueError('The smoke packages changed while staging')
    world = game / 'saves/CbbgSmoke'
    shutil.copytree(args.world, world, ignore=shutil.ignore_patterns('session.lock'))
    if digest(world / 'level.dat') != world_hash:
        raise ValueError('The smoke world changed while staging')
    (game / 'options.txt').write_text(OPTIONS, encoding='utf-8')
    config = game / 'config/cbbg.json'
    config.parent.mkdir()
    config.write_text(json.dumps(CONFIG) + '\n', encoding='utf-8')
    if args.disable_early_window:
        (config.parent / 'fml.toml').write_text('earlyWindowControl = false\n', encoding='utf-8')
    config_hash = digest(config)
    log = game / 'client.log'
    with log.open('x', encoding='utf-8') as stream:
        result = subprocess.run(command, cwd=game, env=env, stdout=stream, stderr=subprocess.STDOUT,
                                timeout=150, check=False)
    if result.returncode:
        raise ValueError(f'Client exited {result.returncode}. See {log}')
    if lock_hash != digest(args.runtime_lock) or any(
            digest(mods / name) != checksum for name, checksum in checksums.items()):
        raise ValueError('The locked smoke inputs changed during the run')
    report = {'target': args.target, 'exit_code': result.returncode, 'java': java,
              'early_window_disabled': args.disable_early_window,
              'runtime_lock_sha256': lock_hash, 'mods': checksums,
              'world_level_dat_sha256': world_hash, 'config_before_sha256': config_hash,
              'client_log_sha256': digest(log),
              'observations': observe(log.read_text(encoding='utf-8', errors='replace'), args.backend)}
    with (game / 'result.json').open('x', encoding='utf-8') as stream:
        json.dump(report, stream, indent=2)
        stream.write('\n')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--target', choices=TARGETS, required=True)
    parser.add_argument('--backend', choices=BACKENDS, required=True)
    parser.add_argument('--disable-early-window', action='store_true',
                        help='Disable the loader early window for this isolated smoke run')
    for option in ('runtime', 'runtime-lock', 'installer', 'java', 'assets', 'world', 'mod', 'driver',
                   'results', 'xdg-runtime-dir'):
        parser.add_argument('--' + option, type=Path, required=True)
    display = parser.add_mutually_exclusive_group(required=True)
    display.add_argument('--wayland-display')
    display.add_argument('--x-display')
    try:
        report = run(parser.parse_args())
    except (BadZipFile, KeyError, OSError, ValueError, subprocess.SubprocessError) as error:
        parser.error(str(error))
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()

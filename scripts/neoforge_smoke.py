"""Run or replay the installed NeoForge candidate smoke contract."""

import argparse
from importlib.metadata import version
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from types import SimpleNamespace

from candidate_manifest import client_candidate
from fabric_parity_runtime import java_identity, source_dirty
from forge_parity_runtime import launch_capacity, snapshot, source_head, verify_capture_dimensions
from forge_runtime_lock import verify_runtime
from parity_evidence import checked_file, digest, read_json
from runtime_catalog import ROOT

TARGET = '26.3-neoforge'
BACKENDS = {'opengl': 'OpenGL', 'vulkan': 'Vulkan'}
IMAGE = 'cbbg-iris-active.png'
VIEWPORT = (1024, 576)


def candidate_inputs(path):
    manifest, record, target = client_candidate(path, TARGET)
    tests = record['client_tests']
    base = path.parent
    contract_path = checked_file(base, tests['contract'])
    contract = read_json(contract_path)
    lock = read_json(checked_file(base, tests['dependency_lock']))
    runtime = read_json(checked_file(base, tests['runtime_lock']))
    if (target['loader'] != 'neoforge' or contract['target'] != TARGET or lock['target'] != TARGET
            or contract['schemaVersion'] != 1 or lock['schemaVersion'] != 1
            or contract['scope'] != 'installed-smoke'
            or runtime['scope'] != 'neoforge-installed-libraries'
            or runtime['profile'] != 'neoforge-' + target['dependencies']['loader']):
        raise ValueError('Candidate does not contain the NeoForge smoke contract')
    driver = tests['drivers']['ordinary']
    artifact = record['artifact']
    return SimpleNamespace(
        profiles=contract['profiles'], dependencies=lock['dependencies'], runtime=runtime,
        artifact=checked_file(base, artifact), driver=checked_file(base, driver),
        identity={'target': TARGET, 'release': manifest['release'], 'source_commit': manifest['commit'],
                  'manifest_sha256': digest(path), 'runner_sha256': digest(__file__),
                  'runtime_lock_sha256': tests['runtime_lock']['sha256'],
                  'dependency_lock_sha256': tests['dependency_lock']['sha256'],
                  'contract_sha256': tests['contract']['sha256'],
                  'candidate_sha256': artifact['sha256'], 'driver_sha256': driver['sha256']},
    )


def case_dependencies(inputs, backend, profile):
    if not re.fullmatch(r'[a-z0-9+]+', profile) or backend not in BACKENDS:
        raise ValueError('Invalid NeoForge smoke profile or backend')
    if profile not in inputs.profiles or backend not in inputs.profiles[profile]['backends']:
        raise ValueError('Unsupported NeoForge smoke profile or backend')
    names = inputs.profiles[profile]['dependencies']
    if any(not re.fullmatch(r'[a-zA-Z0-9]+', name) or name == 'cbbg' for name in names):
        raise ValueError('Invalid NeoForge dependency name')
    return {name: inputs.dependencies[name]['sha256'] for name in names}


def expected_jars(inputs, dependencies):
    jars = {'cbbg.jar': inputs.identity['candidate_sha256'], 'parity-driver.jar': inputs.identity['driver_sha256']}
    jars.update({name + '.jar': checksum for name, checksum in dependencies.items()})
    return jars


def presentation_marker(log, stage):
    matches = list(re.finditer(rf'CBBG_SMOKE_{stage}_OK format=RGBA16_FLOAT presentations=(\d+)', log))
    if len(matches) != 1 or int(matches[0][1]) < 24:
        raise ValueError(f'Missing NeoForge {stage.lower()} presentation evidence')
    return matches[0]


def observe(game, backend, shader):
    log = (game / 'client.log').read_text(encoding='utf-8', errors='replace')
    renderer = re.findall(r'Using graphics backend ([^,]+), using drivers: ([^\r\n]+)', log)
    if (len(renderer) != 1 or renderer[0][0] != BACKENDS[backend]
            or log.count('CBBG_SMOKE_SETTINGS_OK') != 1 or 'cbbg_lib (jar(mods/cbbg.jar > ' not in log):
        raise ValueError('Missing or mismatched NeoForge settings, renderer, or bundled library evidence')
    world = presentation_marker(log, 'WORLD')
    reload = presentation_marker(log, 'RELOAD')
    if reload.start() <= world.start():
        raise ValueError('NeoForge resource reload must follow the initial world check')
    disabled = 'CBBG_SMOKE_DISABLED_OK format=RGBA8_UNORM presentations=0'
    reenabled = presentation_marker(log, 'REENABLED')
    if log.count(disabled) != 1 or not reload.start() < log.index(disabled) < reenabled.start():
        raise ValueError('Missing or out-of-order NeoForge disable and re-enable evidence')
    if shader:
        markers = ('CBBG_SMOKE_IRIS_ACTIVE_OK format=RGBA8_UNORM',
                   'CBBG_SMOKE_IRIS_RECOVERY_OK format=RGBA16_FLOAT')
        if any(log.count(marker) != 1 for marker in markers):
            raise ValueError('Missing NeoForge shader activation or recovery evidence')
        if not world.start() < log.index(markers[0]) < log.index(markers[1]) < reload.start():
            raise ValueError('NeoForge shader activation and recovery must occur before resource reload')
        verify_capture_dimensions(game, {IMAGE: VIEWPORT})
    return {'graphics_driver': renderer[0][1], 'presentations': int(world[1]),
            'reload_presentations': int(reload[1]), 'reenabled_presentations': int(reenabled[1]), 'shader': shader}


def case_identity(inputs, backend, profile, deps):
    return dict(inputs.identity, backend=backend, profile=profile, mods=expected_jars(inputs, deps))


def verify_case(inputs, results, backend, profile):
    deps = case_dependencies(inputs, backend, profile)
    game = results / backend / profile
    if game.resolve() != game:
        raise ValueError('NeoForge evidence directory must be inside the result bundle')
    row = read_json(game / 'result.json')
    expected = case_identity(inputs, backend, profile, deps)
    if row['identity'] != expected or row['exit_code'] != 0:
        raise ValueError('NeoForge result differs from the candidate inputs or did not exit cleanly')
    if {p.name for p in (game / 'mods').iterdir()} != expected['mods'].keys():
        raise ValueError('NeoForge installed mod set differs')
    for name, checksum in expected['mods'].items():
        checked_file(game, {'path': 'mods/' + name, 'sha256': checksum})
    shader = 'iris' in deps
    files = ['client.log', IMAGE] if shader else ['client.log']
    if row['files'].keys() != set(files):
        raise ValueError('NeoForge evidence inventory differs')
    for name in files:
        checked_file(game, {'path': name, 'sha256': row['files'][name]})
    if row['observations'] != observe(game, backend, shader):
        raise ValueError('NeoForge runtime evidence changed')
    return {'backend': backend, 'profile': profile, 'receipt_sha256': digest(game / 'result.json'),
            'observations': row['observations']}


def launch_command(args, inputs, game):
    if version('minecraft-launcher-lib') != '8.0':
        raise ValueError('Use minecraft-launcher-lib==8.0 in an isolated environment')
    from minecraft_launcher_lib.command import get_minecraft_command

    java = java_identity(args.java)
    if not re.search(r'version "25(?:\.|")', java['versionOutput']):
        raise ValueError('NeoForge smoke requires Java 25')
    runtime = args.runtime.resolve()
    profile = inputs.runtime['profile']
    command = get_minecraft_command(profile, str(runtime), {
        'username': 'CbbgSmoke', 'uuid': '00000000000000000000000000000001', 'token': '0',
        'executablePath': java['executable'], 'gameDirectory': str(game),
        'nativesDirectory': str(game / 'natives'),
        'jvmArguments': ['-Xms512m', '-Xmx2G', '-XX:ActiveProcessorCount=4',
                         '-XX:-CreateCoredumpOnCrash', '-Djava.awt.headless=true'],
        'customResolution': True, 'resolutionWidth': str(VIEWPORT[0]), 'resolutionHeight': str(VIEWPORT[1]),
    })
    verify_runtime(runtime, profile, command, args.installer, inputs.runtime)
    command[command.index('-cp') + 1] = os.pathsep.join(str(runtime / name) for name in inputs.runtime['classpath'])
    return command + ['--graphicsBackend', args.backend], java


def dependency_paths(specifications, expected):
    paths = {}
    for spec in specifications:
        name, separator, path = spec.partition('=')
        if not separator or not path or name in paths:
            raise ValueError('Use distinct --dependency name=path arguments')
        paths[name] = Path(path)
    if paths.keys() != expected.keys() or any(digest(path) != expected[name] for name, path in paths.items()):
        raise ValueError('NeoForge dependency pin or checksum differs')
    return paths


def run_case(args, inputs):
    deps = case_dependencies(inputs, args.backend, args.profile)
    dependencies = dependency_paths(args.dependency, deps)
    if source_head() != inputs.identity['source_commit'] or source_dirty(ROOT):
        raise ValueError('Run NeoForge smoke from the clean candidate commit')
    game = args.results / args.backend / args.profile
    if game.resolve() != game or game.exists():
        raise ValueError('Choose a new NeoForge smoke result directory')
    game.parent.mkdir(parents=True, exist_ok=True)
    launch_capacity(game)
    command, java = launch_command(args, inputs, game)
    mods = game / 'mods'
    mods.mkdir(parents=True)
    shutil.copyfile(inputs.artifact, mods / 'cbbg.jar')
    shutil.copyfile(inputs.driver, mods / 'parity-driver.jar')
    for name, path in dependencies.items():
        shutil.copyfile(path, mods / (name + '.jar'))
    identity = case_identity(inputs, args.backend, args.profile, deps)
    for name, checksum in identity['mods'].items():
        checked_file(game, {'path': 'mods/' + name, 'sha256': checksum})
    shutil.copytree(args.world, game / 'saves/CbbgSmoke', ignore=shutil.ignore_patterns('session.lock'))
    (game / 'options.txt').write_text(
        'renderDistance:6\nsimulationDistance:5\nenableVsync:false\nmaxFps:90\nfullscreen:false\n', encoding='utf-8')
    env = {key: value for key, value in os.environ.items()
           if key not in ('DISPLAY', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'LD_PRELOAD')}
    env.update(XDG_RUNTIME_DIR=str(args.xdg_runtime_dir), WAYLAND_DISPLAY=args.wayland_display,
               XDG_SESSION_TYPE='wayland', ALSOFT_DRIVERS='null', DISABLE_MANGOHUD='1',
               DISABLE_VKBASALT='1', DISABLE_GAMESCOPE_WSI='1')
    with (game / 'client.log').open('x', encoding='utf-8') as stream:
        process = subprocess.run(command, cwd=game, env=env, stdout=stream, stderr=subprocess.STDOUT,
                                 timeout=150, check=False)
    if process.returncode != 0:
        raise ValueError(f'NeoForge client exited {process.returncode}. See {game / "client.log"}')
    shader = 'iris' in deps
    files = ['client.log', IMAGE] if shader else ['client.log']
    row = {'identity': identity, 'exit_code': process.returncode, 'java': java,
           'observations': observe(game, args.backend, shader), 'files': snapshot(game, files)}
    (game / 'result.json').write_text(json.dumps(row, indent=2) + '\n', encoding='utf-8')
    return verify_case(inputs, args.results, args.backend, args.profile)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--candidate', type=Path, required=True)
    parser.add_argument('--results', type=Path, required=True)
    commands = parser.add_subparsers(dest='command', required=True)
    run = commands.add_parser('run')
    for name in ('runtime', 'installer', 'java', 'world', 'xdg-runtime-dir'):
        run.add_argument('--' + name, type=Path, required=True)
    run.add_argument('--wayland-display', required=True)
    run.add_argument('--backend', choices=BACKENDS, required=True)
    run.add_argument('--profile', required=True)
    run.add_argument('--dependency', action='append', default=[])
    commands.add_parser('verify')
    args = parser.parse_args()
    try:
        args.results = args.results.resolve()
        inputs = candidate_inputs(args.candidate)
        if args.command == 'run':
            report = run_case(args, inputs)
        else:
            cases = [verify_case(inputs, args.results, backend, profile)
                     for profile, config in inputs.profiles.items() for backend in config['backends']]
            if not cases:
                raise ValueError('NeoForge smoke contract has no runtime cases')
            report = dict(inputs.identity, smokeComplete=True, releaseAcceptance=False, runs=cases)
        print(json.dumps(report, indent=2))
    except (KeyError, OSError, ValueError, subprocess.SubprocessError) as error:
        parser.error(str(error))


if __name__ == '__main__':
    main()

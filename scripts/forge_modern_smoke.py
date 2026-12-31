"""Run or verify installed modern Forge candidate smoke tests."""

import argparse
from importlib.metadata import version
import json
from pathlib import Path
import re
import shutil
import subprocess
import tomllib
from types import SimpleNamespace

import native_window_smoke
from candidate_manifest import client_candidate
from fabric_parity_runtime import java_identity, source_dirty
from forge_parity_runtime import launch_capacity, source_head, verify_capture_dimensions
from forge_runtime_lock import verify_runtime
from parity_evidence import checked_file, digest, read_json
from runtime_catalog import ROOT

BACKENDS = {'opengl': 'OpenGL', 'vulkan': 'Vulkan'}
READBACKS = {'readback-1.png': (2, 2), 'readback-2.png': (1, 1)}
EVIDENCE = ('client.log', 'smoke.json', *READBACKS)


def supports_modern_forge(target, backends):
    loader = target['loader']
    if loader == 'neoforge':
        if target['id'] not in native_window_smoke.TARGETS or target['renderer'] == 'renderpearl':
            return False
    elif loader != 'forge':
        return False
    if target['buildProfile'] != loader + '-modern':
        return False
    if target['id'] in ('1.21.1-' + loader, '1.21.11-' + loader):
        return target['java'] == 21 and backends == ['opengl']
    return (target['java'] == 25 and bool(backends) and len(backends) == len(set(backends))
            and set(backends) <= BACKENDS.keys())


def matches_smoke_contract(contract, target_id, backends, lock):
    profiles = {'none': {'backends': backends, 'dependencies': []}}
    dependencies = lock['dependencies']
    if not isinstance(dependencies, dict):
        return False
    if dependencies:
        minecraft = re.escape(target_id.removesuffix('-neoforge'))
        if (not target_id.endswith('-neoforge') or dependencies.keys() != {'sodium'}
                or not re.fullmatch(rf'mc{minecraft}-[0-9]+(?:[.][0-9]+)+-neoforge', dependencies['sodium']['version'])
                or not re.fullmatch(r'[a-f0-9]{64}', dependencies['sodium']['sha256'])):
            return False
        profiles['sodium'] = {'backends': backends, 'dependencies': ['sodium']}
    if lock != {'schemaVersion': 1, 'target': target_id, 'dependencies': dependencies}:
        return False
    return (contract['schemaVersion'] == 1 and contract['target'] == target_id
            and contract['scope'] == 'installed-smoke' and contract['additionalRuns'] == []
            and contract['profiles'] == profiles)


def candidate_inputs(path, target_id):
    manifest, record, target = client_candidate(path, target_id)
    tests = record['client_tests']
    base = path.parent
    contract = read_json(checked_file(base, tests['contract']))
    dependencies = read_json(checked_file(base, tests['dependency_lock']))
    runtime = read_json(checked_file(base, tests['runtime_lock']))
    backends = target['backends']
    loader = target['loader']
    profile = ('neoforge-' + target['dependencies']['loader'] if loader == 'neoforge'
               else f"{target['minecraft']}-forge-{target['dependencies']['forge']}")
    if (not supports_modern_forge(target, backends)
            or not matches_smoke_contract(contract, target_id, backends, dependencies)
            or runtime['scope'] != loader + '-installed-libraries' or runtime['profile'] != profile):
        raise ValueError('Candidate does not contain the modern Forge smoke contract')
    packages = {'cbbg.jar': record['artifact'], 'parity-driver.jar': tests['drivers']['ordinary']}
    return SimpleNamespace(
        backends=backends, runtime=runtime, target=target, sodium=dependencies['dependencies'].get('sodium'),
        packages={name: checked_file(base, ref) for name, ref in packages.items()},
        mods={name: ref['sha256'] for name, ref in packages.items()},
        identity={'target': target_id, 'release': manifest['release'], 'source_commit': manifest['commit'],
                  'manifest_sha256': digest(path), 'runner_sha256': digest(__file__),
                  'contract_sha256': tests['contract']['sha256'],
                  'runtime_lock_sha256': tests['runtime_lock']['sha256'],
                  'dependency_lock_sha256': tests['dependency_lock']['sha256'],
                  'candidate_sha256': packages['cbbg.jar']['sha256'],
                  'driver_sha256': packages['parity-driver.jar']['sha256']},
    )


def window_driver(inputs):
    return inputs.identity['target'] in native_window_smoke.TARGETS


def disable_early_window(inputs, backend, wayland):
    target = inputs.identity['target']
    # GLFW cannot query the position of NeoForge's early window on Wayland.
    return ((target == '1.21.11-neoforge' and wayland and backend == 'opengl')
            or (target == '26.2-neoforge' and backend == 'vulkan'))


def evidence_files(inputs, backend, wayland=False):
    if disable_early_window(inputs, backend, wayland):
        return ('client.log', 'config/fml.toml')
    return ('client.log',) if window_driver(inputs) else EVIDENCE


def observe(game, backend, inputs, wayland=False):
    if window_driver(inputs):
        log = (game / 'client.log').read_text(encoding='utf-8', errors='replace')
        observations = native_window_smoke.observe(log, backend, sodium=game.name == 'sodium')
        if disable_early_window(inputs, backend, wayland):
            config = (game / 'config/fml.toml').read_text(encoding='utf-8')
            if tomllib.loads(config).get('earlyWindowControl') is not False:
                raise ValueError('Missing NeoForge early window setting')
            observations['early_window_disabled'] = True
        return observations
    smoke = read_json(game / 'smoke.json')
    if (smoke['passed'] is not True or smoke['worldReadback'] is not True
            or smoke['backend'].lower() != backend or type(smoke['presentations']) is not int
            or smoke['presentations'] <= 0):
        raise ValueError('Missing modern Forge settings, presentation, or pixel evidence')
    log = (game / 'client.log').read_text(encoding='utf-8', errors='replace')
    renderers = re.findall(r'Using graphics backend ([^,]+), using drivers: ([^\r\n]+)', log)
    if len(renderers) != 1 or renderers[0][0] != BACKENDS[backend] or 'CbbgForgeTest joined the game' not in log:
        raise ValueError('Missing modern Forge renderer or world evidence')
    verify_capture_dimensions(game, READBACKS, minimum_bytes=24)
    return {'graphics_driver': renderers[0][1], 'presentations': smoke['presentations']}


def profiles_for(inputs):
    return ('none', 'sodium') if inputs.sodium else ('none',)


def profile_mods(inputs, profile):
    if profile not in profiles_for(inputs):
        raise ValueError('Unsupported modern Forge smoke profile')
    if profile == 'sodium':
        return {**inputs.mods, 'sodium.jar': inputs.sodium['sha256']}
    return inputs.mods


def verify_sodium_loaded(game, inputs):
    mc, version_number = inputs.sodium['version'].removesuffix('-neoforge').split('-', 1)
    marker = f'Sodium {version_number}+{mc} (sodium)'
    log = (game / 'client.log').read_text(encoding='utf-8', errors='replace')
    if not any(line.strip() == marker for line in log.splitlines()):
        raise ValueError('Missing pinned Sodium loader evidence')


def verify_case(inputs, results, backend, profile='none'):
    mods = profile_mods(inputs, profile)
    game = results / backend / profile
    if game.resolve() != game or not game.is_dir():
        raise ValueError('Missing or invalid modern Forge evidence profile')
    if any(p.name not in profiles_for(inputs) for p in game.parent.iterdir()):
        raise ValueError('Unexpected modern Forge evidence profile')
    receipt = read_json(game / 'result.json')
    wayland = receipt.get('wayland', False)
    if (type(wayland) is not bool or receipt['identity'] != dict(inputs.identity, backend=backend, profile=profile, mods=mods)
            or type(receipt['exit_code']) is not int or receipt['exit_code'] != 0
            or receipt['files'].keys() != set(evidence_files(inputs, backend, wayland))):
        raise ValueError('Modern Forge receipt differs from the candidate inputs')
    if {p.name for p in (game / 'mods').iterdir()} != mods.keys():
        raise ValueError('Modern Forge installed mod set differs')
    for name, checksum in mods.items():
        checked_file(game, {'path': 'mods/' + name, 'sha256': checksum})
    for name, checksum in receipt['files'].items():
        checked_file(game, {'path': name, 'sha256': checksum})
    if profile == 'sodium':
        verify_sodium_loaded(game, inputs)
    return {'backend': backend, 'profile': profile, 'receipt_sha256': digest(game / 'result.json'),
            'observations': observe(game, backend, inputs, wayland)}


def launch_command(args, inputs, game):
    if window_driver(inputs):
        if args.assets is None:
            raise ValueError('Native window smoke requires --assets')
        command, _ = native_window_smoke.command_for(args, inputs.target, inputs.runtime, game)
        return command
    if version('minecraft-launcher-lib') != '8.0':
        raise ValueError('Use minecraft-launcher-lib==8.0 in an isolated environment')
    from minecraft_launcher_lib.command import get_minecraft_command

    java = java_identity(args.java)
    if not re.search(r'version "25(?:\.|")', java['versionOutput']):
        raise ValueError('Modern Forge smoke requires Java 25')
    runtime = args.runtime.resolve()
    profile = inputs.runtime['profile']
    command = get_minecraft_command(profile, str(runtime), {
        'username': 'CbbgForgeTest', 'uuid': '00000000000000000000000000000000', 'token': '0',
        'executablePath': java['executable'], 'gameDirectory': str(game),
        'nativesDirectory': str(game / 'natives'),
        'jvmArguments': ['-Xmx1536m', '-XX:ActiveProcessorCount=4', '-XX:-CreateCoredumpOnCrash',
                         f'-Dcbbg.test.backend={args.backend}', f'-Dcbbg.test.report={game / "smoke.json"}',
                         '-Dcbbg.test.world=CbbgSmoke'],
        'customResolution': True, 'resolutionWidth': '800', 'resolutionHeight': '540',
    })
    verify_runtime(runtime, profile, command, args.installer, inputs.runtime)
    return command + ['--graphicsBackend', args.backend]


def run_case(args, inputs):
    if source_head() != inputs.identity['source_commit'] or source_dirty(ROOT):
        raise ValueError('Run modern Forge smoke from the clean candidate commit')
    if args.backend not in inputs.backends or not (args.world / 'level.dat').is_file():
        raise ValueError('Invalid modern Forge backend or world fixture')
    profile = 'sodium' if args.sodium else 'none'
    expected = profile_mods(inputs, profile)
    packages = dict(inputs.packages)
    if args.sodium:
        packages['sodium.jar'] = args.sodium
    game = args.results / args.backend / profile
    if game.resolve() != game or game.exists():
        raise ValueError('Choose a new modern Forge smoke result directory')
    game.parent.mkdir(parents=True, exist_ok=True)
    launch_capacity(game)
    wayland = bool(args.wayland_display)
    command = launch_command(args, inputs, game)
    mods = game / 'mods'
    mods.mkdir(parents=True)
    for name, package in packages.items():
        shutil.copyfile(package, mods / name)
        if digest(mods / name) != expected[name]:
            raise ValueError('Staged modern Forge mod differs from the candidate lock')
    shutil.copytree(args.world, game / 'saves/CbbgSmoke', ignore=shutil.ignore_patterns('session.lock'))
    if window_driver(inputs):
        (game / 'config').mkdir()
        (game / 'config/cbbg.json').write_text(json.dumps(native_window_smoke.CONFIG) + '\n', encoding='utf-8')
        if disable_early_window(inputs, args.backend, wayland):
            (game / 'config/fml.toml').write_text('earlyWindowControl = false\n', encoding='utf-8')
    (game / 'options.txt').write_text(native_window_smoke.OPTIONS, encoding='utf-8')
    env = native_window_smoke.launch_environment(args)
    with (game / 'client.log').open('x', encoding='utf-8') as stream:
        result = subprocess.run(command, cwd=game, env=env, stdout=stream, stderr=subprocess.STDOUT,
                                timeout=150, check=False)
    if result.returncode != 0:
        raise ValueError(f'Forge client exited {result.returncode}. See {game / "client.log"}')
    observe(game, args.backend, inputs, wayland)
    receipt = {'identity': dict(inputs.identity, backend=args.backend, profile=profile, mods=expected),
               'exit_code': result.returncode, 'wayland': wayland,
               'files': {name: digest(game / name) for name in evidence_files(inputs, args.backend, wayland)}}
    with (game / 'result.json').open('x', encoding='utf-8') as stream:
        json.dump(receipt, stream, indent=2)
        stream.write('\n')
    return verify_case(inputs, args.results, args.backend, profile)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--candidate', type=Path, required=True)
    parser.add_argument('--target', required=True)
    parser.add_argument('--results', type=Path, required=True)
    modes = parser.add_subparsers(dest='mode', required=True)
    modes.add_parser('verify')
    run = modes.add_parser('run')
    run.add_argument('--backend', choices=BACKENDS, required=True)
    for value in ('java', 'runtime', 'installer', 'world', 'xdg-runtime-dir'):
        run.add_argument('--' + value, type=Path, required=True)
    run.add_argument('--sodium', type=Path, help='Run the Sodium profile with this locked JAR')
    run.add_argument('--assets', type=Path, help='Minecraft asset directory for native window drivers')
    display = run.add_mutually_exclusive_group(required=True)
    display.add_argument('--wayland-display')
    display.add_argument('--x-display')
    args = parser.parse_args()
    args.results = args.results.absolute()
    try:
        inputs = candidate_inputs(args.candidate, args.target)
        if args.mode == 'run':
            report = run_case(args, inputs)
        else:
            if {p.name for p in args.results.iterdir()} != set(inputs.backends):
                raise ValueError('Modern Forge results must cover exactly the selected backends')
            report = dict(inputs.identity, smokeComplete=True, releaseAcceptance=False,
                          runs=[verify_case(inputs, args.results, backend, profile)
                                for backend in inputs.backends for profile in profiles_for(inputs)])
        print(json.dumps(report, sort_keys=True))
    except (KeyError, OSError, TypeError, ValueError, subprocess.SubprocessError) as failure:
        parser.error(str(failure))


if __name__ == '__main__':
    main()

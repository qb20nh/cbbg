"""Independently verify an installed Minecraft 1.20.1 Forge smoke receipt."""

import argparse
import json
from pathlib import Path
from types import SimpleNamespace

import forge_parity_runtime as launcher
from parity_evidence import checked_file, digest, read_json
from runtime_catalog import ROOT, load_catalog, select_targets


def verify_phase(game, args, target, expected_identity, phase, *, cache=None):
    lifecycle = getattr(args, 'lifecycle', False)
    resource_lifetime = launcher.resource_lifetime_requested(args)
    mesa_gl3 = launcher.mesa_gl3_requested(args)
    pixels = getattr(args, 'pixels', False)
    shader = getattr(args, 'shader_recovery', False)
    allocation = getattr(args, 'allocation_fallback', False)
    notifications = getattr(args, 'notifications', False)
    locales = getattr(args, 'locales', False)
    commands = getattr(args, 'commands', False)
    measure_generation = getattr(args, 'measure_generation', False)
    channels = launcher.notification_channels(args)
    name = cache or launcher.scenario_name(phase, lifecycle, pixels, shader, allocation, notifications,
                                           locales=locales, commands=commands)
    receipt = read_json(game / (name + '.json'))
    if (not isinstance(receipt, dict) or receipt.get('schemaVersion') != 1 or receipt.get('scenario') != name
            or receipt.get('passed') is not True or 'failure' in receipt
            or type(receipt.get('exitCode')) is not int or receipt['exitCode'] != 0):
        raise ValueError(f'Forge scenario failed or is incomplete: {name}')
    identity = receipt['identity']
    if (not isinstance(identity, dict) or not isinstance(identity.get('mods'), dict)
            or not isinstance(identity.get('dependencies'), dict) or not isinstance(receipt.get('evidence'), dict)):
        raise ValueError('Invalid Forge run identity or evidence inventory')
    if any(identity.get(key) != value for key, value in expected_identity.items()):
        raise ValueError('Forge receipt differs from the expected run inputs')
    if identity.get('sourceDirty') is not False:
        raise ValueError('Forge receipt requires a clean source commit')
    if (type(receipt.get('availableBytesBeforeLaunch')) is not int
            or receipt['availableBytesBeforeLaunch'] < 4.5 * 1024 ** 3
            or type(receipt.get('freeDiskBytesBeforeLaunch')) is not int
            or receipt['freeDiskBytesBeforeLaunch'] < 1024 ** 3):
        raise ValueError('Forge receipt lacks adequate launch capacity')
    installed = {}
    for artifact, checksum in identity['mods'].items():
        if Path(artifact).name != artifact or not artifact.endswith('.jar'):
            raise ValueError('Invalid installed JAR name')
        installed[artifact] = checked_file(game, {'path': 'mods/' + artifact, 'sha256': checksum})
    if {path.name for path in (game / 'mods').iterdir()} != installed.keys():
        raise ValueError('Installed JAR inventory differs')
    _, hashes = launcher.selected_artifacts(target, SimpleNamespace(
        compat=args.compat, candidate=installed[identity['candidate']], driver=installed[identity['driver']],
        candidate_sha256=args.candidate_sha256, driver_sha256=args.driver_sha256,
        dependency=[f'{key}={installed[file]}' for key, file in identity['dependencies'].items()],
    ))
    if hashes != identity['mods']:
        raise ValueError('Unexpected JAR in receipt')

    paths = {path: checked_file(game, {'path': path, 'sha256': checksum})
             for path, checksum in receipt['evidence'].items()}
    if locales and read_json(paths['locale-files.json']) != launcher.packaged_locale_counts(
            installed[identity['candidate']]):
        raise ValueError('Forge locale inventory differs from the installed candidate')
    log_name, input_name = name + '-client.log', name + '-inputs.json'
    observations, expected_files = launcher.observe(
        game, paths[log_name].read_text(errors='replace'), phase, args.compat,
        lifecycle=lifecycle, pixels=pixels, cache=cache, shader=shader, allocation=allocation,
        notifications=notifications, measure_generation=measure_generation, channels=channels,
        locales=locales, commands=commands, resource_lifetime=resource_lifetime, mesa_gl3=mesa_gl3)
    if receipt['result'] != observations:
        raise ValueError('Forge observations differ from the client evidence')
    expected_files.extend((log_name, input_name))
    config_files = launcher.smoke_config_files(args.compat)
    expected_files.extend(f'{name}-initial/{file}' for file in config_files)
    initial = game / (name + '-initial')
    if receipt['initialConfig'] != launcher.snapshot(initial, config_files):
        raise ValueError('Initial config hashes differ from the saved files')
    if phase != 'read' and (read_json(initial / 'config/cbbg.json')
                            != launcher.initial_config(pixels, cache, allocation, notifications,
                                                       channels=channels, locales=locales, commands=commands)
                            or (initial / 'options.txt').read_text() != launcher.OPTIONS):
        raise ValueError('Unexpected initial Forge smoke configuration')
    if args.compat in launcher.CONTEXT_MODS and (initial / launcher.FML_CONTEXT_CONFIG).read_text() != (
            launcher.FML_CONTEXT_SETTINGS):
        raise ValueError('The OpenGL changer requires the early display to be disabled')
    if phase:
        expected_files.extend(f'{name}-state/{file}' for file in launcher.STATE_FILES)
        state = game / (name + '-state')
        launcher.shader_state(state, phase == 'write')
        if receipt['savedState'] != launcher.snapshot(state, launcher.STATE_FILES):
            raise ValueError('Saved restart state differs from its receipt')
    if set(paths) != set(expected_files):
        raise ValueError('Forge evidence inventory differs')
    keys = ['schemaVersion', 'identity', 'scenario', 'initialConfig',
            'availableBytesBeforeLaunch', 'freeDiskBytesBeforeLaunch']
    if phase == 'read':
        keys.append('writerSha256')
    if pixels or allocation:
        keys.append('pixelInput')
        if receipt['pixelInput'] != launcher.snapshot(game / 'pixel-input', launcher.pixel_cache_files()):
            raise ValueError('Recorded pixel input differs from the fixed noise cache')
    if cache:
        keys.append('cacheInput')
        if receipt['cacheInput'] != launcher.snapshot(game / 'cache-input', launcher.classic_cache_input(cache)):
            raise ValueError('Recorded startup cache input differs from the saved files')
    if shader:
        keys.append('shaderInput')
        if receipt['shaderInput'] != launcher.snapshot(game / 'shader-pack-input', launcher.OPENGL_BROKEN_SHADER):
            raise ValueError('Recorded shader pack input differs from the saved files')
    if read_json(paths[input_name]) != {**{key: receipt[key] for key in keys}, 'passed': False}:
        raise ValueError('Recorded pre-launch inputs differ from the final receipt')
    return receipt


def verify(game, args):
    game = Path(game)
    target, = select_targets(load_catalog(args.catalog), launcher.TARGET)
    lock = args.runtime_lock or ROOT / f'runtime-locks/1.20.1-{args.loader}-linux-x86_64.json'
    loader_version = target['dependencies'][launcher.LOADERS[args.loader]]
    runtime = f'{target["minecraft"]}-forge-{loader_version}'
    if read_json(lock).get('profile') != runtime:
        raise ValueError('Runtime lock differs from the expected loader')
    pixels = getattr(args, 'pixels', False)
    allocation = getattr(args, 'allocation_fallback', False)
    expected = {'target': launcher.TARGET, 'loader': args.loader, 'runtime': runtime,
                'profile': args.compat, 'sourceHead': args.source_commit,
                'viewport': list(launcher.scenario_viewport(pixels or allocation)),
                'runtimeLockSha256': digest(lock), 'catalogSha256': digest(args.catalog),
                'runnerSha256': args.runner_sha256}
    lifecycle = getattr(args, 'lifecycle', False)
    cache = getattr(args, 'cache_scenario', None)
    cache_lifecycle = getattr(args, 'cache_lifecycle', False)
    shader = getattr(args, 'shader_recovery', False)
    notifications = getattr(args, 'notifications', False)
    locales = getattr(args, 'locales', False)
    commands = getattr(args, 'commands', False)
    launcher.notification_channels(args)
    if launcher.resource_lifetime_requested(args):
        expected['resourceLifetime'] = True
    if launcher.mesa_gl3_requested(args):
        expected['mesaGl3'] = True
    if (lifecycle or pixels or cache or cache_lifecycle or shader or allocation or notifications or locales
            or commands) and (
            args.restart or args.compat not in launcher.GRAPHICS_PROFILES):
        raise ValueError('Graphics checks require the no-mod or standalone Embeddium profile')
    if cache or cache_lifecycle:
        expected['cacheFixtureSha256'] = digest(launcher.CACHE_FIXTURE_PATH)
    if cache_lifecycle:
        runs = {name: verify_phase(game / name, args, target, expected, None, cache=name)
                for name in launcher.CLASSIC_CACHE_SCENARIOS}
        cold = runs['cache-cold']
        cold_identity = {key: value for key, value in cold['identity'].items() if key != 'display'}
        for receipt in runs.values():
            shared_identity = {key: value for key, value in receipt['identity'].items() if key != 'display'}
            if (shared_identity != cold_identity or receipt['initialConfig'] != cold['initialConfig']
                    or receipt['result']['renderer'] != cold['result']['renderer']):
                raise ValueError('Forge cache runs do not share the same inputs and renderer')
        if runs['cache-damaged']['result']['cache']['output'] != cold['result']['cache']['output']:
            raise ValueError('Damaged Forge cache did not regenerate the cold-start bytes')
        return {'target': launcher.TARGET, 'runtime': runtime, 'source_commit': args.source_commit,
                'profile': args.compat, 'releaseAcceptance': False,
                'receipts': launcher.snapshot(game, [f'{name}/{name}.json' for name in runs])}
    if args.restart:
        if args.compat != 'oculus':
            raise ValueError('Restart verification requires the Oculus profile')
        writer = verify_phase(game, args, target, expected, 'write')
        reader = verify_phase(game, args, target, expected, 'read')
        if (reader['writerSha256'] != digest(game / 'restart-write.json')
                or writer['identity'] != reader['identity']
                or reader['initialConfig'] != {file: writer['savedState'][file] for file in launcher.CONFIG_FILES}
                or any(reader['savedState'][file] != writer['savedState'][file]
                       for file in launcher.STATE_FILES if file.startswith('shaderpacks/'))):
            raise ValueError('Forge restart phases do not share the same inputs')
        names = ['restart-write.json', 'restart-read.json']
    else:
        verify_phase(game, args, target, expected, None, cache=cache)
        names = [(cache or launcher.scenario_name(None, lifecycle, pixels, shader, allocation, notifications,
                                                  locales=locales, commands=commands)) + '.json']
    return {'target': launcher.TARGET, 'runtime': runtime, 'source_commit': args.source_commit,
            'profile': args.compat, 'receipts': launcher.snapshot(game, names), 'releaseAcceptance': False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--game-dir', type=Path, required=True)
    parser.add_argument('--loader', choices=launcher.LOADERS, required=True)
    parser.add_argument('--compat', default='none')
    scenario = parser.add_mutually_exclusive_group()
    scenario.add_argument('--restart', action='store_true')
    scenario.add_argument('--lifecycle', action='store_true')
    parser.add_argument('--resource-lifetime', action='store_true')
    parser.add_argument('--mesa-gl3', action='store_true')
    scenario.add_argument('--pixels', action='store_true')
    scenario.add_argument('--cache-scenario', choices=launcher.CLASSIC_CACHE_SCENARIOS)
    scenario.add_argument('--cache-lifecycle', action='store_true')
    scenario.add_argument('--shader-recovery', action='store_true')
    scenario.add_argument('--allocation-fallback', action='store_true')
    scenario.add_argument('--notifications', action='store_true')
    scenario.add_argument('--locales', action='store_true')
    scenario.add_argument('--commands', action='store_true')
    parser.add_argument('--notification-channels', choices=launcher.NOTIFICATION_CHANNELS)
    parser.add_argument('--measure-generation', action='store_true')
    parser.add_argument('--catalog', type=Path, default=ROOT / 'targets.json')
    parser.add_argument('--runtime-lock', type=Path)
    parser.add_argument('--runner-sha256', default=digest(launcher.__file__))
    for name in ('source-commit', 'candidate-sha256', 'driver-sha256'):
        parser.add_argument('--' + name, required=True)
    args = parser.parse_args()
    try:
        print(json.dumps(verify(args.game_dir, args), indent=2))
    except (KeyError, OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == '__main__':
    main()

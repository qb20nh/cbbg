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
from zipfile import ZipFile

from candidate_manifest import client_candidate
from fabric_parity_runtime import java_identity, source_dirty
from forge_parity_runtime import launch_capacity, snapshot, source_head, verify_capture_dimensions
from forge_runtime_lock import verify_runtime
from parity_evidence import checked_file, digest, read_json
from runtime_catalog import ROOT

TARGET = '26.3-neoforge'
BACKENDS = {'opengl': 'OpenGL', 'vulkan': 'Vulkan'}
IMAGE = 'cbbg-iris-active.png'
READBACKS = {'cbbg-readback-1.png': (2, 2), 'cbbg-readback-2.png': (1, 1)}
VIEWPORT = (1024, 576)
WINDOW_STAGES = {'RESIZED': (854, 480), 'FULLSCREEN': VIEWPORT, 'WINDOWED': (854, 480), 'RESTORED': VIEWPORT}
WORLD_SCREENSHOTS = {'cbbg-world-screenshot.png': VIEWPORT, 'cbbg-world-reference.png': VIEWPORT}
WORLD_SOURCE = 'cbbg-world-source.rgba16.gz'
DEMO_SCREENSHOTS = {'cbbg-demo-screenshot.png': VIEWPORT, 'cbbg-demo-reference.png': VIEWPORT}
DEMO_SOURCE = 'cbbg-demo-source.rgba16.gz'
FIXTURE_SCREENSHOTS = {'cbbg-fixture-screenshot.png': VIEWPORT, 'cbbg-fixture-reference.png': VIEWPORT}
FIXTURE_SOURCE = 'cbbg-fixture-source.rgba16.gz'
SHADER_FALLBACK_IMAGE = 'cbbg-shader-fallback.png'
CONFIG = 'config/cbbg.json'
SAVED_CONFIG = 'before-restart-cbbg.json'
RESTART_LOG = 'restart.log'
CACHE_PREFIX = '.cbbg/stbn_128x128x64'
NOISE_GENERATED = 'STBN Images generated from math fields.'
CACHE_MANIFEST = CACHE_PREFIX + '.sha256'
CACHE_FRAMES = tuple(f'{CACHE_PREFIX}_{index}.png' for index in range(64))
COLD_MANIFEST = 'before-corruption.sha256'
DAMAGED_FRAME = 'corrupted-frame.bin'
CACHE_DAMAGE = b'CBBG smoke fixture: invalid PNG\n'


def candidate_inputs(path, target_id=TARGET):
    manifest, record, target = client_candidate(path, target_id)
    tests = record['client_tests']
    base = path.parent
    contract_path = checked_file(base, tests['contract'])
    contract = read_json(contract_path)
    lock = read_json(checked_file(base, tests['dependency_lock']))
    runtime = read_json(checked_file(base, tests['runtime_lock']))
    if (target['loader'] != 'neoforge' or contract['target'] != target_id or lock['target'] != target_id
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
        identity={'target': target_id, 'release': manifest['release'], 'source_commit': manifest['commit'],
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


def graphics_driver(log, backend):
    renderer = re.findall(r'Using graphics backend ([^,]+), using drivers: ([^\r\n]+)', log)
    if (len(renderer) != 1 or renderer[0][0] != BACKENDS[backend]
            or log.count('CBBG_SMOKE_SETTINGS_OK') != 1 or 'cbbg_lib (jar(mods/cbbg.jar > ' not in log):
        raise ValueError('Missing or mismatched NeoForge settings, renderer, or bundled library evidence')
    return renderer[0][1]


def observe(game, backend, shader):
    log = (game / 'client.log').read_text(encoding='utf-8', errors='replace')
    driver = graphics_driver(log, backend)
    world = presentation_marker(log, 'WORLD')
    reload = presentation_marker(log, 'RELOAD')
    if reload.start() <= world.start():
        raise ValueError('NeoForge resource reload must follow the initial world check')
    disabled = 'CBBG_SMOKE_DISABLED_OK format=RGBA8_UNORM presentations=0'
    reenabled = presentation_marker(log, 'REENABLED')
    if log.count(disabled) != 1 or not reload.start() < log.index(disabled) < reenabled.start():
        raise ValueError('Missing or out-of-order NeoForge disable and re-enable evidence')
    allocation = 'CBBG_SMOKE_ALLOCATION_OK requested=RGBA16_FLOAT fallback=RGBA8_UNORM'
    if log.count(allocation) != 1 or not world.start() < log.index(allocation) < reload.start():
        raise ValueError('Missing or out-of-order NeoForge framebuffer allocation evidence')
    readback = 'CBBG_SMOKE_READBACK_OK format=RGBA16_FLOAT native=2x2 downscaled=1x1'
    if log.count(readback) != 1 or not log.index(allocation) < log.index(readback) < reload.start():
        raise ValueError('Missing or out-of-order NeoForge screenshot pixel evidence')
    verify_capture_dimensions(game, READBACKS, minimum_bytes=24)
    screenshot = observe_screenshot(game, log, log.index(readback), reload.start(), 'world', WORLD_SCREENSHOTS)
    world_screenshot = log.index('CBBG_SMOKE_WORLD_SCREENSHOT_OK', log.index(readback))
    demo = observe_screenshot(game, log, log.index(readback), world_screenshot, 'demo', DEMO_SCREENSHOTS)
    fixture = observe_screenshot(game, log, world_screenshot, reload.start(), 'fixture', FIXTURE_SCREENSHOTS)
    fixture_end = log.index('CBBG_SMOKE_FIXTURE_SCREENSHOT_OK', world_screenshot)
    shader_failure, recovered = observe_shader_failure(game, log, fixture_end, reload.start())
    if shader:
        verify_shader(game, log[recovered:reload.start()])
    window_start = log.index('CBBG_SMOKE_IRIS_RECOVERY_OK', recovered) if shader else recovered
    window = observe_window(log, window_start, reload.start())
    reentry = observe_reentry(log, log.index('CBBG_SMOKE_WINDOW_RESTORED_OK', window_start), reload.start())
    generation = observe_generation(log, reenabled.end())
    locales = observe_locales(game, log[:world.start()])
    debug = observe_debug(log, backend)
    return {'graphics_driver': driver, 'presentations': int(world[1]), 'allocation_fallback': 'RGBA8_UNORM',
            'readback_dimensions': {name: list(size) for name, size in READBACKS.items()},
            'demo_screenshot': demo, 'world_screenshot': screenshot, 'generation': generation, 'window': window,
            'world_reentry': reentry, 'gradient_fixture': fixture, 'shader_failure': shader_failure,
            'locales': locales, 'debug': debug,
            'reload_presentations': int(reload[1]), 'reenabled_presentations': int(reenabled[1]), 'shader': shader}


def observe_locales(game, log):
    with ZipFile(game / 'mods/cbbg.jar') as artifact:
        expected = {Path(name).stem: len(json.loads(artifact.read(name))) for name in artifact.namelist()
                    if re.fullmatch(r'assets/cbbg/lang/[a-z0-9_]+\.json', name)}
    observed = re.findall(r'CBBG_SMOKE_LOCALE_OK locale=([a-z0-9_]+) keys=(\d+)', log)
    restored = 'CBBG_SMOKE_LOCALES_RESTORED_OK locale=en_us'
    if len(expected) < 2 or [(code, int(keys)) for code, keys in observed] != sorted(expected.items()):
        raise ValueError('NeoForge locale evidence does not cover the packaged languages')
    if log.count(restored) != 1 or log.index(restored) < log.rindex('CBBG_SMOKE_LOCALE_OK'):
        raise ValueError('Missing NeoForge locale restoration evidence')
    return {'translated_keys': expected, 'restored': 'en_us'}


def observe_debug(log, backend):
    rows = re.findall(r'CBBG_SMOKE_DEBUG_([A-Z_]+)_OK (cbbg: mode=[^\r\n]+)', log)
    if [stage for stage, _ in rows] != ['ENABLED', 'DEMO', 'SHADER_FAILED', 'DISABLED']:
        raise ValueError('Missing or out-of-order NeoForge debug evidence')
    if any(f' backend={BACKENDS[backend].lower()}' not in line.lower() for _, line in rows):
        raise ValueError('NeoForge debug renderer does not match the installed backend')
    return dict(rows)


def observe_shader_failure(game, log, start, end):
    fallback = list(re.finditer(r'CBBG_SMOKE_SHADER_FALLBACK_OK attempts=(\d+) presentations=0 closed=true', log))
    recovery = presentation_marker(log, 'SHADER_RECOVERY')
    if len(fallback) != 1 or int(fallback[0][1]) < 1 or not start < fallback[0].start() < recovery.start() < end:
        raise ValueError('Missing or out-of-order NeoForge shader fallback evidence')
    if log[start:fallback[0].start()].count('CBBG rendering disabled after a noise or GPU failure') != 1:
        raise ValueError('Missing NeoForge shader failure diagnostic')
    verify_capture_dimensions(game, {SHADER_FALLBACK_IMAGE: VIEWPORT})
    return ({'compiler_attempts': int(fallback[0][1]), 'previous_textures_closed': True,
             'fallback_presentations': 0, 'recovered_presentations': int(recovery[1])}, recovery.end())


def observe_reentry(log, start, end):
    exited = 'CBBG_SMOKE_WORLD_EXIT_OK connected=false'
    reentry = presentation_marker(log, 'WORLD_REENTRY')
    if log.count(exited) != 1 or not start < log.index(exited) < reentry.start() < end:
        raise ValueError('Missing or out-of-order NeoForge world re-entry evidence')
    return {'disconnected': True, 'format': 'RGBA16_FLOAT', 'presentations': int(reentry[1])}


def observe_window(log, start, end):
    stages = {}
    for stage, (width, height) in WINDOW_STAGES.items():
        fullscreen = stage == 'FULLSCREEN'
        marker = (f'CBBG_SMOKE_WINDOW_{stage}_OK size={width}x{height} fullscreen={str(fullscreen).lower()}'
                  r' format=RGBA16_FLOAT presentations=(\d+) closed=true')
        matches = list(re.finditer(marker, log))
        if len(matches) != 1 or not start < matches[0].start() < end or int(matches[0][1]) < 24:
            raise ValueError(f'Missing or out-of-order NeoForge {stage.lower()} window evidence')
        start = matches[0].end()
        stages[stage.lower()] = {'viewport': [width, height], 'fullscreen': fullscreen,
                                  'presentations': int(matches[0][1]), 'previous_textures_closed': True}
    return stages


def observe_generation(log, start):
    for state in ('NOTIFIED', 'MUTED'):
        marker = f'CBBG_SMOKE_GENERATION_{state}_OK format=RGBA8_UNORM presentations=0'
        if log.count(marker) != 1:
            raise ValueError(f'Missing NeoForge generation {state.lower()} evidence')
        end = log.index(marker)
        if end <= start or log[start:end].count(NOISE_GENERATED) != 1:
            raise ValueError(f'Out-of-order or missing NeoForge regeneration before {state.lower()} evidence')
        start = end + len(marker)
    return {'format': 'RGBA8_UNORM', 'presentations': 0, 'notified': True, 'muted': True}


def observe_screenshot(game, log, start, end, kind, images):
    markers = re.findall(rf'CBBG_SMOKE_{kind.upper()}_SCREENSHOT_OK frame=(\d+) plain=(\d+) double=(\d+)'
                         r' boundaryAdjustments=(\d+)', log[start:end])
    if len(markers) != 1:
        raise ValueError(f'Missing same-frame NeoForge {kind} screenshot comparison')
    frame, plain, double, adjusted = map(int, markers[0])
    if frame >= len(CACHE_FRAMES) or min(plain, double) <= 0:
        raise ValueError(f'NeoForge {kind} screenshot cannot distinguish one dither pass')
    verify_capture_dimensions(game, images)
    return {'noise_frame': frame, 'different_from_plain': plain, 'different_from_double': double,
            'boundary_adjustments': adjusted}


def verify_shader(game, log):
    ready = list(re.finditer(r'CBBG_SMOKE_IRIS_DRAW_READY frames=(\d+)', log))
    markers = ('CBBG_SMOKE_IRIS_ACTIVE_OK format=RGBA8_UNORM',
               'CBBG_SMOKE_IRIS_RECOVERY_OK format=RGBA16_FLOAT')
    if len(ready) != 1 or int(ready[0][1]) < 1:
        raise ValueError('NeoForge Iris screenshot needs a rendered shader frame')
    if any(log.count(marker) != 1 for marker in markers):
        raise ValueError('Missing NeoForge shader activation or recovery evidence')
    if not ready[0].start() < log.index(markers[0]) < log.index(markers[1]):
        raise ValueError('NeoForge Iris activation and recovery must follow a rendered frame')
    verify_capture_dimensions(game, {IMAGE: VIEWPORT})


def observe_restart(game, backend, driver):
    saved = read_json(game / SAVED_CONFIG)
    if saved.get('mode') != 'DISABLED' or digest(game / SAVED_CONFIG) != digest(game / CONFIG):
        raise ValueError('NeoForge disabled settings changed across restart')
    log = (game / RESTART_LOG).read_text(encoding='utf-8', errors='replace')
    marker = 'CBBG_SMOKE_RESTART_OK format=RGBA8_UNORM presentations=0'
    if graphics_driver(log, backend) != driver or log.count(marker) != 1:
        raise ValueError('Missing NeoForge disabled rendering or matching backend after restart')
    return {'mode': 'DISABLED', 'format': 'RGBA8_UNORM', 'presentations': 0}


def validate_noise_cache(game):
    manifest = (game / CACHE_MANIFEST).read_text(encoding='utf-8')
    lines = manifest.splitlines()
    if (len(lines) != 2 + len(CACHE_FRAMES) or lines[0] != '# seed 0'
            or not lines[1].startswith('# algorithm ')):
        raise ValueError('Invalid NeoForge noise cache manifest')
    for name, entry in zip(CACHE_FRAMES, lines[2:]):
        checksum, separator, frame_name = entry.partition('  ')
        if not separator or frame_name != Path(name).name:
            raise ValueError('Unexpected NeoForge noise cache frame')
        checked_file(game, {'path': name, 'sha256': checksum})


def observe_cache(game):
    initial = (game / 'client.log').read_text(encoding='utf-8', errors='replace')
    restarted = (game / RESTART_LOG).read_text(encoding='utf-8', errors='replace')
    warm = 'STBN Frames loaded from cache.'
    if NOISE_GENERATED not in initial[:initial.index('CBBG_SMOKE_WORLD_OK')]:
        raise ValueError('No NeoForge cold cache generation before entering the world')
    disabled = initial.index('CBBG_SMOKE_DISABLED_OK')
    reenabled = initial.index('CBBG_SMOKE_REENABLED_OK')
    if warm not in initial[disabled:reenabled] or NOISE_GENERATED in initial[disabled:reenabled]:
        raise ValueError('No NeoForge warm cache hit after re-enabling')
    recovered = presentation_marker(restarted, 'CACHE_RECOVERY')
    if NOISE_GENERATED not in restarted[restarted.index('CBBG_SMOKE_RESTART_OK'):recovered.start()]:
        raise ValueError('No NeoForge cache regeneration after the corrupted-frame restart')
    validate_noise_cache(game)
    if (digest(game / COLD_MANIFEST) != digest(game / CACHE_MANIFEST)
            or (game / DAMAGED_FRAME).read_bytes() != CACHE_DAMAGE):
        raise ValueError('NeoForge regenerated cache differs from the original noise frames')
    return {'frames': len(CACHE_FRAMES), 'recovered_presentations': int(recovered[1]),
            'manifest_sha256': digest(game / CACHE_MANIFEST)}


def evidence_files(shader):
    files = ['client.log', RESTART_LOG, SAVED_CONFIG, CONFIG, COLD_MANIFEST, DAMAGED_FRAME,
             CACHE_MANIFEST, *CACHE_FRAMES, *READBACKS, *WORLD_SCREENSHOTS, WORLD_SOURCE,
             *DEMO_SCREENSHOTS, DEMO_SOURCE, *FIXTURE_SCREENSHOTS, FIXTURE_SOURCE, SHADER_FALLBACK_IMAGE]
    if shader:
        files.append(IMAGE)
    return files


def case_identity(inputs, backend, profile, deps):
    return dict(inputs.identity, backend=backend, profile=profile, mods=expected_jars(inputs, deps))


def verify_case(inputs, results, backend, profile):
    deps = case_dependencies(inputs, backend, profile)
    game = results / backend / profile
    if game.resolve() != game:
        raise ValueError('NeoForge evidence directory must be inside the result bundle')
    row = read_json(game / 'result.json')
    expected = case_identity(inputs, backend, profile, deps)
    if row['identity'] != expected or row['exit_codes'] != [0, 0]:
        raise ValueError('NeoForge result differs from the candidate inputs or did not exit cleanly')
    if {p.name for p in (game / 'mods').iterdir()} != expected['mods'].keys():
        raise ValueError('NeoForge installed mod set differs')
    for name, checksum in expected['mods'].items():
        checked_file(game, {'path': 'mods/' + name, 'sha256': checksum})
    shader = 'iris' in deps
    files = evidence_files(shader)
    if row['files'].keys() != set(files):
        raise ValueError('NeoForge evidence inventory differs')
    for name in files:
        checked_file(game, {'path': name, 'sha256': row['files'][name]})
    observations = observe(game, backend, shader)
    restart = observe_restart(game, backend, observations['graphics_driver'])
    cache = observe_cache(game)
    if row['observations'] != observations or row['restart'] != restart or row['cache'] != cache:
        raise ValueError('NeoForge runtime evidence changed')
    return {'backend': backend, 'profile': profile, 'receipt_sha256': digest(game / 'result.json'),
            'observations': observations, 'restart': restart, 'cache': cache}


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


def run_client(game, command, env, log_name):
    with (game / log_name).open('x', encoding='utf-8') as stream:
        process = subprocess.run(command, cwd=game, env=env, stdout=stream, stderr=subprocess.STDOUT,
                                 timeout=150, check=False)
    if process.returncode != 0:
        raise ValueError(f'NeoForge client exited {process.returncode}. See {game / log_name}')
    return process.returncode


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
    config = game / CONFIG
    config.parent.mkdir()
    config.write_text('{"strength":2.0}\n', encoding='utf-8')
    (game / 'options.txt').write_text(
        'onboardAccessibility:false\n'
        'pauseOnLostFocus:false\n'
        'renderDistance:6\nsimulationDistance:5\nenableVsync:false\nmaxFps:90\nfullscreen:false\nlang:en_us\n',
        encoding='utf-8')
    env = {key: value for key, value in os.environ.items()
           if key not in ('DISPLAY', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS', 'LD_PRELOAD')}
    env.update(XDG_RUNTIME_DIR=str(args.xdg_runtime_dir), WAYLAND_DISPLAY=args.wayland_display,
               XDG_SESSION_TYPE='wayland', ALSOFT_DRIVERS='null', DISABLE_MANGOHUD='1',
               DISABLE_VKBASALT='1', DISABLE_GAMESCOPE_WSI='1')
    shader = 'iris' in deps
    first = run_client(game, command, env, 'client.log')
    observations = observe(game, args.backend, shader)
    if read_json(game / CONFIG).get('mode') != 'DISABLED':
        raise ValueError('NeoForge did not save the disabled mode before restart')
    shutil.copyfile(game / CONFIG, game / SAVED_CONFIG)
    validate_noise_cache(game)
    shutil.copyfile(game / CACHE_MANIFEST, game / COLD_MANIFEST)
    (game / DAMAGED_FRAME).write_bytes(CACHE_DAMAGE)
    shutil.copyfile(game / DAMAGED_FRAME, game / CACHE_FRAMES[-1])
    launch_capacity(game)
    restarted = [command[0], '-Dcbbg.neoforge.smoke.restart=true', *command[1:]]
    second = run_client(game, restarted, env, RESTART_LOG)
    row = {'identity': identity, 'exit_codes': [first, second], 'java': java, 'observations': observations,
           'restart': observe_restart(game, args.backend, observations['graphics_driver']),
           'cache': observe_cache(game),
           'files': snapshot(game, evidence_files(shader))}
    temporary = game / 'result.tmp'
    temporary.write_text(json.dumps(row, indent=2) + '\n', encoding='utf-8')
    temporary.replace(game / 'result.json')
    return verify_case(inputs, args.results, args.backend, args.profile)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--candidate', type=Path, required=True)
    parser.add_argument('--target', default=TARGET)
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
        inputs = candidate_inputs(args.candidate, args.target)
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

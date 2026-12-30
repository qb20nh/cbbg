"""Run a locked packaged Fabric client on an explicitly supplied local test display."""

import argparse
import hashlib
from importlib.metadata import version
import json
import os
import platform
from pathlib import Path
import shutil
import subprocess
import zipfile

from fabric_classic_scenarios import (CLASSIC_CACHE_FRAMES, CLASSIC_CACHE_MANIFEST,
                                      CLASSIC_CACHE_SCENARIOS, CLASSIC_IRIS_OPTIONS, CLASSIC_LOCALES,
                                      CLASSIC_MODE_RESTART,
                                      CLASSIC_MODE_RESTART_PROFILES, CLASSIC_OPTIONS, CLASSIC_RESTART_FILES,
                                      OPENGL_ALLOCATION_CASES, OPENGL_BROKEN_SHADER, OPENGL_LIFECYCLE,
                                      OPENGL_PIXEL_SCENARIOS, OPENGL_SHADER_RECOVERY,
                                      REDUCED_GL_SCENARIO,
                                      SETTINGS_MANIFEST, SETTINGS_NOISE_FRAMES,
                                      VMA_PROBE_AGENT,
                                      classic_config, classic_jvm_arguments,
                                      classic_result, classic_viewport, packaged_locale_counts, pixel_cache_files,
                                      prepare_classic_cache,
                                      retain_classic_cache,
                                      validate_classic_choice, vulkan_probe_agent)
from fabric_dependency_lock import verify_dependencies, verify_gametest_api
from fabric_legacy_scenarios import (LEGACY_CONFIG, LEGACY_EVIDENCE, LEGACY_OPTIONS,
                                     legacy_result, legacy_scenarios)
from fabric_runtime_lock import resolve_fabric_command, verify_legacy_logging, verify_runtime
from fabric_scenario_evidence import (STARTUP_CACHE_FILES, STARTUP_DRIVER, graphics_identity,
                                      validate_scenarios, validate_shutdown, validate_startup)
from runtime_catalog import load_catalog, loader_profile, select_targets, uses_classic_fabric_driver

ROOT = Path(__file__).resolve().parents[1]

RESTART_DRIVERS = {
    ('opengl', 'iris'): 'iris',
    ('opengl', 'com.qb20nh.cbbg.gametest.IrisRestartGameTest'): 'iris',
    ('opengl', 'com.qb20nh.cbbg.gametest.ReleaseIrisRestartGameTest'): 'iris',
}


def digest(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def prepare_startup_cache(game, evidence, mode, source):
    cache = game / '.cbbg'
    cache.mkdir()
    if source is not None:
        if mode == 'seed-mismatch' and not (source / 'stbn_16x16x8.sha256').read_text().startswith('# seed 0\n'):
            raise ValueError('Seed mismatch requires a seed-zero cache')
        for name in STARTUP_CACHE_FILES:
            shutil.copyfile(source / name, cache / name)
        if mode == 'damaged':
            (cache / 'stbn_16x16x8_7.png').write_bytes(bytes([1, 2, 3]))
        for path in cache.iterdir():
            os.utime(path, (946684800, 946684800))
    evidence.mkdir(parents=True, exist_ok=True)
    record = {'mode': mode, 'files': {path.name: {'sha256': digest(path),
              'mtimeNs': path.stat().st_mtime_ns} for path in sorted(cache.iterdir())}}
    if mode == 'seed-mismatch':
        record['cachedSeed'] = 0
    (evidence / 'startup-input.json').write_text(json.dumps(record, indent=2) + '\n')


def _git_output(root, *arguments):
    git = shutil.which('git')
    if git is None:
        raise FileNotFoundError('Git is required to record the acceptance source')
    return subprocess.check_output([os.path.abspath(git), *arguments], cwd=root, text=True)


def source_dirty(root):
    # Local plans and test records are deliberately excluded from version control.
    return bool(_git_output(root, 'status', '--porcelain', '--untracked-files=all', '--', '.',
                            ':(top,exclude)docs/**'))


def java_environment():
    environment = os.environ.copy()
    for name in ('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS'):
        environment.pop(name, None)
    return environment


def java_identity(executable, *, legacy=False):
    executable = Path(executable).resolve()
    result = subprocess.run([str(executable), '-version'], capture_output=True, env=java_environment(),
                            text=True, check=True, timeout=15)
    home = executable.parent.parent
    version_output = (result.stdout + result.stderr).strip()
    if legacy:
        if 'version "1.8.0_' not in version_output:
            raise ValueError('This Fabric target requires Java 8')
        release = home.parent / 'release' if home.name == 'jre' else home / 'release'
        runtime = home / 'jre' if (home / 'jre').is_dir() else home
        files = {'release': release, 'rt.jar': runtime / 'lib/rt.jar',
                 'libjvm': runtime / 'lib/amd64/server/libjvm.so'}
    else:
        files = {'release': home / 'release', 'modules': home / 'lib/modules',
                 'libjvm': home / 'lib/server/libjvm.so'}
    files['java'] = executable
    return {'executable': str(executable), 'versionOutput': version_output,
            'files': {name: digest(path) for name, path in files.items()}}


def validate_restart_choice(backend, scenarios, profile, *, require_shader=True):
    if backend == 'opengl' and scenarios == [CLASSIC_MODE_RESTART] and profile in CLASSIC_MODE_RESTART_PROFILES:
        return
    shader = RESTART_DRIVERS.get((backend, scenarios[0])) if len(scenarios) == 1 else None
    if not shader or require_shader and shader not in profile.split('+'):
        raise ValueError('Unsupported restart scenario, profile or backend')


def restart_state(game, scenario=None):
    files = [game / 'config/cbbg.json']
    if scenario == CLASSIC_MODE_RESTART:
        files.extend(game / '.cbbg' / name for name in (CLASSIC_CACHE_MANIFEST, *CLASSIC_CACHE_FRAMES))
    else:
        pack = sorted(path for path in (game / 'shaderpacks/cbbg-parity').rglob('*') if path.is_file())
        if not pack:
            raise ValueError('Restart shader pack is missing')
        files.extend([game / 'config/iris.properties', *pack])
    return {path.relative_to(game).as_posix(): digest(path) for path in files}


def verify_external_library(candidate, library):
    with zipfile.ZipFile(candidate) as jar:
        metadata = json.loads(jar.read('fabric.mod.json'))
        nested = metadata.get('jars', [])
        if metadata.get('id') != 'cbbg' or len(nested) != 1:
            raise ValueError('External library requires a CBBG candidate with one nested library')
        path = nested[0].get('file')
        if not isinstance(path, str) or not path.startswith('META-INF/jars/'):
            raise ValueError('Invalid nested library path')
        if jar.read(path) != Path(library).read_bytes():
            raise ValueError('External library differs from the nested library')


def _parse_launch_options():
    selection = argparse.ArgumentParser(add_help=False, allow_abbrev=False)
    selection.add_argument('--probe-catalog', type=Path, default=ROOT / 'targets.json',
                           help='Use the range scanner’s test-only catalog. Its digest is recorded in the receipt.')
    options, _ = selection.parse_known_args()
    targets = load_catalog(options.probe_catalog)['targets']
    parser = argparse.ArgumentParser(description=__doc__, parents=[selection])
    profiles = {t['id']: t.get('buildProfile') for t in targets}
    parser.add_argument('--target', choices=[
        t['id'] for t in targets if t['loader'] in ('fabric', 'legacy-fabric', 'quilt')
        and profiles[t.get('artifactOf', t['id'])] in (
            'fabric-modern', 'fabric-upstream', 'fabric-classic', 'legacy-fabric')],
        default='26.3-fabric')
    for name in ('runtime', 'java', 'game-dir', 'candidate', 'driver',
                 'runtime-lock', 'dependency-lock', 'xdg-runtime-dir'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--gametest-api', type=Path)
    parser.add_argument('--classic-scenario')
    parser.add_argument('--dependency', action='append', default=[], metavar='NAME=JAR')
    parser.add_argument('--external-library', type=Path,
                        help='Install the exact nested library as a separate mod too')
    parser.add_argument('--backend', choices=['opengl', 'vulkan'], required=True)
    parser.add_argument('--compat', default='none')
    parser.add_argument('--loader-version', help='Loader under compatibility testing')
    parser.add_argument('--fabric-api-version', help='Fabric API under compatibility testing')
    parser.add_argument('--gametest-api-version', help='Fabric API source version for the fixed test framework')
    parser.add_argument('--test-dependency-minimums', action='store_true',
                        help='Test CBBG dependency minimums without changing candidate bytes')
    parser.add_argument('--timeout', type=int, default=240)
    parser.add_argument('--dsa-mode', choices=['auto', 'emulated'])
    parser.add_argument('--restart-phase', choices=['prepare', 'verify', 'control'])
    parser.add_argument('--cbbg-config', type=Path,
                        help='Initial CBBG settings for a fresh, non-restart run')
    parser.add_argument('--startup-mode', choices=['cold', 'warm', 'damaged', 'seed-mismatch'])
    parser.add_argument('--startup-cache', type=Path,
                        help='Cache directory copied into a fresh warm/damaged startup test')
    display = parser.add_mutually_exclusive_group(required=True)
    display.add_argument('--wayland-display')
    display.add_argument('--x-display')
    args = parser.parse_args()
    return parser, args


def _read_initial_config(args, parser):
    if not 1 <= args.timeout <= 600:
        parser.error('Timeout must be between 1 and 600 seconds')
    initial_config = None
    if args.cbbg_config:
        if args.restart_phase:
            parser.error('Initial config cannot replace restart settings')
        initial_config = args.cbbg_config.read_bytes()
        try:
            if not isinstance(json.loads(initial_config), dict):
                parser.error('Initial CBBG config must be a JSON object')
        except ValueError:
            parser.error('Initial CBBG config must be a JSON object')
    return initial_config


def _validate_target_options(args, parser, classic, initial_config, *, legacy=False):
    if legacy:
        if (not args.x_display or args.backend != 'opengl'
                or any((args.classic_scenario, args.gametest_api, args.gametest_api_version,
                        args.dsa_mode, args.startup_mode, args.startup_cache, args.restart_phase,
                        args.test_dependency_minimums, args.external_library,
                        args.loader_version, args.fabric_api_version))):
            parser.error('Legacy Fabric runs require the locked OpenGL presentation driver and an X display')
        if initial_config is not None and json.loads(initial_config) != LEGACY_CONFIG:
            parser.error('Legacy Fabric settings differ from the fixed workload')
        return (json.dumps(LEGACY_CONFIG, indent=2) + '\n').encode()
    if classic:
        if (not args.classic_scenario or not args.x_display
                or any((args.gametest_api, args.gametest_api_version, args.dsa_mode,
                        args.startup_mode, args.startup_cache,
                        args.test_dependency_minimums, args.external_library,
                        args.loader_version, args.fabric_api_version))):
            parser.error('Classic runs require a packaged scenario and X display without GameTest options')
        config = classic_config(args.backend, args.classic_scenario)
        if initial_config is not None and json.loads(initial_config) != config:
            parser.error('Classic scenario settings differ from the fixed workload')
        initial_config = (json.dumps(config, indent=2) + '\n').encode()
    elif not args.gametest_api or args.classic_scenario:
        parser.error('GameTest runs require the API and cannot select a classic scenario')
    return initial_config


def _runtime_target(args, parser, target, gametest_version):
    if args.gametest_api_version and args.gametest_api_version != gametest_version:
        parser.error('GameTest API must match the catalog build dependency')
    if target.get('loader') == 'quilt' and (args.loader_version or args.fabric_api_version):
        parser.error('Quilt requires the catalog-pinned loader and API')
    if args.loader_version or args.fabric_api_version:
        target = dict(target, dependencies=dict(target['dependencies']))
        if args.loader_version:
            target['dependencies']['loader'] = args.loader_version
        if args.fabric_api_version:
            target['dependencies']['fabricApi'] = args.fabric_api_version
    if args.backend not in target['compatibilityProfiles'].get(args.compat, []):
        parser.error('Backend is not supported by the selected catalog profile')
    return target


def _resolve_launch_dependencies(args, parser, target, gametest_target, packaged):
    dependencies = {}
    for value in args.dependency:
        name, separator, path = value.partition('=')
        if not separator or not name or not path or name in dependencies:
            parser.error('Dependencies must be unique NAME=JAR entries')
        dependencies[name] = Path(path).resolve()
    dependency_bytes = args.dependency_lock.read_bytes()
    dependency_lock = json.loads(dependency_bytes)
    verify_dependencies(target, args.compat, dependencies, dependency_lock)
    if not packaged:
        verify_gametest_api(gametest_target, args.gametest_api, dependency_lock)
    return dependencies, dependency_bytes, dependency_lock


def _read_driver_scenarios(args, classic, *, legacy=False):
    with zipfile.ZipFile(args.driver) as jar:
        metadata = json.loads(jar.read('fabric.mod.json'))
    driver_id = metadata['id']
    if legacy:
        expected = legacy_scenarios(metadata)
    elif classic:
        validate_classic_choice(metadata, args.classic_scenario, args.compat, args.backend)
        expected = [args.classic_scenario]
    else:
        expected = metadata['entrypoints']['fabric-client-gametest']
        if driver_id not in ('cbbg-renderer-test', 'cbbg-library-test') or not expected:
            raise ValueError('Unexpected packaged test driver')
    return driver_id, expected


def _validate_startup_selection(args, parser, expected, initial_config):
    if ((args.startup_mode or STARTUP_DRIVER in expected or args.startup_cache)
            and (expected != [STARTUP_DRIVER] or not args.startup_mode or args.restart_phase
                or initial_config is None or args.compat != 'none'
                or (args.startup_mode == 'cold') != (args.startup_cache is None))):
        parser.error('Startup requires its dedicated driver, initial config and matching cache input')



def _validate_driver_selection(args, parser, expected, initial_config, classic):
    if args.external_library:
        verify_external_library(args.candidate, args.external_library)
    if args.dsa_mode and (args.backend != 'opengl'
                         or 'com.qb20nh.cbbg.gametest.DsaBenchmarkGameTest' not in expected):
        parser.error('DSA selection requires the OpenGL benchmark driver')
    _validate_startup_selection(args, parser, expected, initial_config)
    try:
        if args.restart_phase:
            validate_restart_choice(args.backend, expected, args.compat, require_shader=classic)
        elif args.classic_scenario == CLASSIC_MODE_RESTART:
            raise ValueError('Classic mode restart requires a restart phase')
    except ValueError as error:
        parser.error(str(error))



def _gametest_jvm_arguments(args, target, gametest_target, evidence, driver_id):
    display_jvm_arguments = ['-DMC_DEBUG_ENABLED=true',
                             '-DMC_DEBUG_PREFER_WAYLAND=' + str(bool(args.wayland_display)).lower()]
    jvm_arguments = [
        '-Xmx2G', *display_jvm_arguments, '-Dfabric.client.gametest',
        '-Dcbbg.test.dsa=' + (args.dsa_mode or 'auto'),
        '-Dcbbg.test.restart=' + (args.restart_phase or ''),
        '-Dfabric.client.gametest.modid=' + driver_id,
        '-Dcbbg.test.backend=' + args.backend,
        '-Dcbbg.test.artifact-target=' + (gametest_target.get('artifactOf') or gametest_target['id']),
        '-Dcbbg.test.compat=' + args.compat,
    ]
    if 'modMenu' in target['dependencies']:
        jvm_arguments.append('-Dcbbg.test.modmenu.version=' + target['dependencies']['modMenu'])
    jvm_arguments.append('-Dcbbg.test.evidence=' + str(evidence))
    return jvm_arguments


def _build_launch_command(args, get_minecraft_command, target, gametest_target, classic, runtime,
                          game, evidence, identity, driver_id, probe_agent, *, legacy=False):
    width, height = classic_viewport(args.classic_scenario) if classic else (960, 540)
    jvm_arguments = ['-Djava.awt.headless=true']
    if target.get('java') != 8:
        jvm_arguments.insert(0, '-XX:-CreateCoredumpOnCrash')
    if legacy:
        jvm_arguments = ['-Xms256m', '-Xmx1g', '-XX:ActiveProcessorCount=2',
                         '-Dcbbg.test.optimizedReport=' + str(evidence / LEGACY_EVIDENCE[2])]
    elif classic:
        jvm_arguments += classic_jvm_arguments(game / 'mods/candidate.jar',
                                               args.classic_scenario, args.backend, args.compat,
                                               args.restart_phase)
        if probe_agent:
            jvm_arguments.append('-javaagent:' + str(evidence / probe_agent))
            if probe_agent == VMA_PROBE_AGENT:
                jvm_arguments[-1] += '=' + str(game / 'mods/vulkanMod.jar')
    else:
        jvm_arguments += _gametest_jvm_arguments(args, target, gametest_target, evidence, driver_id)
    command = get_minecraft_command(identity, str(runtime), {
        'username': 'CbbgParity', 'uuid': '00000000000000000000000000000001', 'token': '0',
        'executablePath': str(args.java.resolve()), 'gameDirectory': str(game),
        'jvmArguments': jvm_arguments, 'customResolution': True, 'enableLoggingConfig': legacy,
        'resolutionWidth': str(width), 'resolutionHeight': str(height)})
    if legacy or target.get('minecraft') == '1.16.5':
        command = resolve_fabric_command(runtime, identity, command)
    elif not classic:
        command += ['--graphicsBackend', args.backend, '--vulkanValidation', '--renderDebugLabels']
    runtime_bytes = args.runtime_lock.read_bytes()
    verify_runtime(runtime, identity, command, json.loads(runtime_bytes))
    if legacy:
        verify_legacy_logging(runtime, identity, command)
    # LWJGL extracts verified native jars on first use. Keep those generated files
    # in the fresh game directory so launching cannot change the installed lock.
    command = [argument for argument in command
               if not argument.startswith('-Dorg.lwjgl.system.SharedLibraryExtractPath=')]
    command.insert(1, '-Dorg.lwjgl.system.SharedLibraryExtractPath=' + str(game / 'natives'))
    return command, runtime_bytes


def _launch_environment(args, classic):
    environment = dict(java_environment(), XDG_RUNTIME_DIR=str(args.xdg_runtime_dir.resolve()),
                       ALSOFT_DRIVERS='null', DISABLE_MANGOHUD='1', DISABLE_VKBASALT='1',
                       DISABLE_GAMESCOPE_WSI='1')
    environment.pop('DISPLAY', None)
    environment.pop('WAYLAND_DISPLAY', None)
    if args.wayland_display:
        environment.update(WAYLAND_DISPLAY=args.wayland_display, XDG_SESSION_TYPE='wayland',
                           SDL_VIDEODRIVER='wayland')
    else:
        environment.update(DISPLAY=args.x_display, XDG_SESSION_TYPE='x11', SDL_VIDEODRIVER='x11')
    if classic and args.classic_scenario == REDUCED_GL_SCENARIO:
        # Xwayland can select NVIDIA's GLX library before Mesa sees its overrides.
        environment.update(__GLX_VENDOR_LIBRARY_NAME='mesa', LIBGL_ALWAYS_SOFTWARE='1',
                           LP_NUM_THREADS='4', MESA_GL_VERSION_OVERRIDE='3.0')
    return environment


def _stage_game_directory(args, game, dependencies, packaged):
    # A new directory prevents interference with personal profiles and stale evidence.
    if args.restart_phase != 'verify':
        game.mkdir(parents=True, exist_ok=False)
    mods = game / 'mods'
    if args.restart_phase != 'verify':
        mods.mkdir()
    (game / 'natives').mkdir(exist_ok=True)
    sources = {'candidate.jar': args.candidate, 'driver.jar': args.driver,
               **{name + '.jar': path for name, path in dependencies.items()}}
    if not packaged:
        sources['fabric-gametest-api.jar'] = args.gametest_api
    if args.external_library:
        sources['external-library.jar'] = args.external_library
    return mods, sources


def _verify_prepared_restart_files(game, mods, previous, sources):
    if {p.name for p in mods.iterdir()} != set(previous['artifacts']):
        raise ValueError('Restart mod set changed')
    if {name: digest(source) for name, source in sources.items()} != previous['artifacts']:
        raise ValueError('Restart source artifacts changed')
    for name, expected_hash in previous['artifacts'].items():
        if digest(mods / name) != expected_hash:
            raise ValueError('Restart installed artifact changed: ' + name)
    for name, expected_hash in previous['evidence'].items():
        if digest(game / name) != expected_hash:
            raise ValueError('Restart prepare evidence changed: ' + name)



def _verify_prepared_restart(args, game, mods, evidence, log_path, receipt_path, receipt, sources, classic):
    previous_path = game / 'prepare-probe.json'
    previous = json.loads(previous_path.read_text())
    if (previous.get('restartPhase') != 'prepare' or previous.get('exitCode') != 0
            or 'failure' in previous or 'scenarios' not in previous):
        raise ValueError('Restart requires a successful prepare receipt')
    for key in ('target', 'backendRequested', 'profile', 'java', 'catalogSha256',
                'scenarioSha256', 'runtimeLockSha256', 'dependencyLockSha256',
                'sourceHead', 'sourceDirty'):
        if previous[key] != receipt[key]:
            raise ValueError('Restart identity changed: ' + key)
    if any(path.exists() for path in (evidence, log_path, receipt_path)):
        raise FileExistsError('Restart verify output already exists')
    _verify_prepared_restart_files(game, mods, previous, sources)
    state = restart_state(game, args.classic_scenario)
    if state != previous['persistedState']:
        raise ValueError('Restart persisted state changed')
    if classic:
        for name, filename in CLASSIC_RESTART_FILES.items():
            if digest(game / name) != previous['evidence'].get('evidence-prepare/prepared-' + filename):
                raise ValueError('Classic restart input changed: ' + name)
    receipt['prepareReceiptSha256'] = digest(previous_path)
    receipt['inputState'] = state



def _stage_initial_config(args, game, evidence, receipt, initial_config, classic):
    if classic and args.restart_phase == 'verify':
        evidence.mkdir()
        shutil.copyfile(game / 'config/cbbg.json', evidence / 'initial-cbbg.json')
        if args.classic_scenario == 'iris':
            shutil.copyfile(game / 'config/iris.properties', evidence / 'initial-iris.properties')
        for name, filename in CLASSIC_RESTART_FILES.items():
            shutil.copyfile(game / name, evidence / ('initial-' + filename))
        receipt['initialConfigSha256'] = digest(evidence / 'initial-cbbg.json')
    elif initial_config is not None:
        (game / 'config').mkdir()
        (game / 'config/cbbg.json').write_bytes(initial_config)
        evidence.mkdir(parents=True)
        (evidence / 'initial-cbbg.json').write_bytes(initial_config)
        receipt['initialConfigSha256'] = hashlib.sha256(initial_config).hexdigest()



def _stage_classic_fixtures(args, game, evidence):
    (game / 'options.txt').write_text(CLASSIC_OPTIONS)
    shutil.copyfile(game / 'options.txt', evidence / 'initial-options.txt')
    if 'iris' in args.compat.split('+'):
        (game / 'config/iris.properties').write_text(CLASSIC_IRIS_OPTIONS)
        shutil.copyfile(game / 'config/iris.properties', evidence / 'initial-iris.properties')
    if args.classic_scenario in ('vulkan-pixels', *OPENGL_PIXEL_SCENARIOS):
        cache = game / '.cbbg'
        cache.mkdir()
        retained = evidence / 'pixel-input'
        retained.mkdir()
        for name, contents in pixel_cache_files().items():
            (cache / name).write_bytes(contents)
            (retained / name).write_bytes(contents)
    if args.classic_scenario in CLASSIC_CACHE_SCENARIOS:
        prepare_classic_cache(game, evidence, args.classic_scenario)
    if args.classic_scenario == CLASSIC_LOCALES:
        (evidence / 'locale-files.json').write_text(
            json.dumps(packaged_locale_counts(args.candidate), sort_keys=True) + '\n')
    if args.classic_scenario == OPENGL_SHADER_RECOVERY:
        for name, contents in OPENGL_BROKEN_SHADER.items():
            for base in (game / 'resourcepacks/cbbg-test-broken-shader', evidence / 'shader-pack-input'):
                path = base / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(contents)



def _stage_dependency_overrides(args, game, receipt):
    if args.test_dependency_minimums:
        if args.restart_phase:
            raise ValueError('Dependency minimum tests require a fresh game directory')
        config = game / 'config'
        config.mkdir(exist_ok=True)
        overrides = {'version': 1, 'overrides': {
            'cbbg': {'-depends': {'fabricloader': '*', 'fabric-api': '*'},
                     '+depends': {'fabricloader': '*', 'fabric-api': '*'}},
            'cbbg-renderer-test': {'-depends': {'fabricloader': '*'},
                                   '+depends': {'fabricloader': '*'}}}}
        override_path = config / 'fabric_loader_dependencies.json'
        override_path.write_text(json.dumps(overrides, indent=2) + '\n')
        receipt['dependencyOverridesSha256'] = digest(override_path)



def _stage_installed_jars(args, evidence, receipt, mods, sources, dependencies, dependency_lock,
                           target, gametest_target, packaged, probe_agent):
    for name, source in sources.items():
        if args.restart_phase != 'verify':
            shutil.copyfile(source, mods / name)
        receipt['artifacts'][name] = digest(mods / name)
    verify_dependencies(target, args.compat,
                        {name: mods / (name + '.jar') for name in dependencies}, dependency_lock)
    if probe_agent:
        with zipfile.ZipFile(mods / 'driver.jar') as driver:
            (evidence / probe_agent).write_bytes(driver.read(probe_agent))
    if not packaged:
        verify_gametest_api(gametest_target, mods / 'fabric-gametest-api.jar', dependency_lock)



def _retain_classic_settings(args, game, evidence):
    if args.classic_scenario in ('iris', 'stack', CLASSIC_MODE_RESTART, OPENGL_LIFECYCLE, CLASSIC_LOCALES):
        shutil.copyfile(game / 'config/cbbg.json', evidence / 'final-cbbg.json')
        if args.classic_scenario == 'stack' and 'iris' in args.compat.split('+'):
            shutil.copyfile(game / 'stack-before-iris.json', evidence / 'stack-before-iris.json')
        if args.restart_phase and args.classic_scenario == 'iris':
            shutil.copyfile(game / 'config/iris.properties', evidence / 'final-iris.properties')
        if args.restart_phase == 'prepare':
            for name, filename in CLASSIC_RESTART_FILES.items():
                shutil.copyfile(game / name, evidence / ('prepared-' + filename))



def _retain_classic_outputs(args, game, evidence, probe_agent):
    for capture in game.glob('*.png'):
        capture.replace(evidence / capture.name)
    if args.classic_scenario in CLASSIC_CACHE_SCENARIOS:
        retain_classic_cache(game, evidence, args.classic_scenario)
    if args.classic_scenario == 'vulkan-settings':
        saved = evidence / 'settings-cache'
        saved.mkdir()
        shutil.copyfile(game / 'vulkan-settings-warm.sha256', saved / 'warm.sha256')
        for name in (SETTINGS_MANIFEST, *SETTINGS_NOISE_FRAMES):
            shutil.copyfile(game / '.cbbg' / name, saved / name)
    if probe_agent or args.classic_scenario in (*OPENGL_ALLOCATION_CASES, OPENGL_SHADER_RECOVERY):
        shutil.copyfile(game / 'config/cbbg.json', evidence / 'final-cbbg.json')
    _retain_classic_settings(args, game, evidence)



def _verify_launch_result(args, game, evidence, receipt, classic, expected, log_text, result, probe_agent,
                          *, legacy=False):
    if legacy:
        scenarios, receipt['graphics'] = legacy_result(
            evidence, log_text, result.returncode, receipt['java'], profile=args.compat,
            expected=expected)
    elif classic:
        _retain_classic_outputs(args, game, evidence, probe_agent)
        scenarios, receipt['graphics'] = classic_result(
            args.classic_scenario, args.compat, args.backend, log_text, evidence, result.returncode,
            args.restart_phase)
    else:
        scenarios = validate_scenarios(expected,
            (evidence / 'scenarios.tsv').read_text(), log_text,
            result.returncode, args.backend)
        validate_shutdown(expected, evidence / 'shutdown.json')
        validate_startup(expected, args.startup_mode, evidence, game / '.cbbg', log_text, args.backend, args.target)
        receipt['graphics'] = graphics_identity(log_text, args.backend)
        context = json.loads((evidence / 'graphics-context.json').read_text())
        if context.get('backend') != args.backend:
            raise ValueError('Recorded context backend mismatch')
        receipt['graphics']['context'] = context
        receipt['graphics']['contextProfile'] = context.get('profile')
    receipt['scenarios'] = scenarios
    if args.restart_phase:
        receipt['persistedState'] = restart_state(game, args.classic_scenario)



def _write_launch_receipt(game, evidence, log_path, receipt_path, receipt):
    evidence_files = [log_path, *sorted(evidence.rglob('*'))]
    receipt['evidence'] = {path.relative_to(game).as_posix(): digest(path)
                           for path in evidence_files if path.is_file()}
    pending_receipt = receipt_path.with_suffix('.json.tmp')
    pending_receipt.write_text(json.dumps(receipt, indent=2) + '\n', encoding='utf-8')
    pending_receipt.replace(receipt_path)


def _stage_runtime_fixtures(args, game, evidence, receipt, initial_config, classic, legacy):
    _stage_initial_config(args, game, evidence, receipt, initial_config, classic)
    if legacy:
        (game / 'options.txt').write_text(LEGACY_OPTIONS)
        shutil.copyfile(game / 'options.txt', evidence / LEGACY_EVIDENCE[1])
    if classic and args.restart_phase != 'verify':
        _stage_classic_fixtures(args, game, evidence)
    if args.startup_mode:
        prepare_startup_cache(game, evidence, args.startup_mode, args.startup_cache)


def main():
    parser, args = _parse_launch_options()
    initial_config = _read_initial_config(args, parser)
    target = select_targets(load_catalog(args.probe_catalog), args.target)[0]
    classic = uses_classic_fabric_driver(target)
    legacy = target['loader'] == 'legacy-fabric'
    packaged = classic or legacy
    initial_config = _validate_target_options(args, parser, classic, initial_config, legacy=legacy)
    gametest_target = target
    gametest_version = target['dependencies']['fabricApi']
    target = _runtime_target(args, parser, target, gametest_version)
    if version('minecraft-launcher-lib') != '8.0':
        raise ValueError('Use minecraft-launcher-lib==8.0 in an isolated environment')
    from minecraft_launcher_lib.command import get_minecraft_command

    dependencies, dependency_bytes, dependency_lock = _resolve_launch_dependencies(
        args, parser, target, gametest_target, packaged)
    driver_id, expected = _read_driver_scenarios(args, classic, legacy=legacy)
    _validate_driver_selection(args, parser, expected, initial_config, classic)

    runtime = args.runtime.resolve()
    game = args.game_dir.resolve()
    evidence = game / ('evidence-' + args.restart_phase if args.restart_phase else 'evidence')
    log_path = game / (args.restart_phase + '-launch.log' if args.restart_phase else 'launch.log')
    receipt_path = game / (args.restart_phase + '-probe.json' if args.restart_phase else 'probe.json')
    identity = loader_profile(target)
    probe_agent = vulkan_probe_agent(args.classic_scenario) if classic else None
    command, runtime_bytes = _build_launch_command(
        args, get_minecraft_command, target, gametest_target, classic, runtime,
        game, evidence, identity, driver_id, probe_agent, legacy=legacy)
    java = java_identity(args.java, legacy=legacy or target['java'] == 8)
    environment = _launch_environment(args, classic)

    mods, sources = _stage_game_directory(args, game, dependencies, packaged)
    receipt = {'target': args.target, 'backendRequested': args.backend, 'profile': args.compat,
               'gametestApiVersion': None if packaged else gametest_version,
               'timeoutSeconds': args.timeout, 'releaseAcceptance': False,
               'java': java, 'host': {'system': platform.system(), 'machine': platform.machine()},
               'catalogSha256': digest(args.probe_catalog),
               'scenarioSha256': hashlib.sha256(json.dumps(expected, separators=(',', ':')).encode()).hexdigest(),
               'renderer': target['renderer'], 'loaderProfile': identity,
               'requestedDsaMode': args.dsa_mode,
               'runtimeLockSha256': hashlib.sha256(runtime_bytes).hexdigest(),
               'dependencyLockSha256': hashlib.sha256(dependency_bytes).hexdigest(),
               'sourceHead': _git_output(ROOT, 'rev-parse', 'HEAD').strip(),
               'sourceDirty': source_dirty(ROOT),
               'artifacts': {}, 'restartPhase': args.restart_phase,
               'startupMode': args.startup_mode,
               'dependencyMinimumTest': args.test_dependency_minimums}
    if classic:
        receipt['classicScenario'] = args.classic_scenario
    if args.restart_phase == 'verify':
        _verify_prepared_restart(
            args, game, mods, evidence, log_path, receipt_path, receipt, sources, classic)
    try:
        _stage_runtime_fixtures(args, game, evidence, receipt, initial_config, classic, legacy)
        _stage_dependency_overrides(args, game, receipt)
        _stage_installed_jars(
            args, evidence, receipt, mods, sources, dependencies, dependency_lock,
            target, gametest_target, packaged, probe_agent)
        with log_path.open('w') as log:
            result = subprocess.run(command, cwd=game, env=environment, stdout=log,
                                    stderr=subprocess.STDOUT, timeout=args.timeout, check=False)
        receipt['exitCode'] = result.returncode
        if legacy:
            verify_runtime(runtime, identity, command, json.loads(runtime_bytes))
            verify_legacy_logging(runtime, identity, command)
        log_text = log_path.read_text()
        _verify_launch_result(args, game, evidence, receipt, classic, expected, log_text, result, probe_agent,
                              legacy=legacy)
    except Exception as failure:
        receipt['failure'] = {'type': type(failure).__name__, 'message': str(failure)}
        raise
    finally:
        _write_launch_receipt(game, evidence, log_path, receipt_path, receipt)
    print(json.dumps({'receipt': str(receipt_path), 'scenarios': receipt['scenarios']}))


if __name__ == '__main__':
    main()

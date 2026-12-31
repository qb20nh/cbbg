"""Run the packaged classic Forge smoke driver on a local test display."""

import argparse
import hashlib
from importlib.metadata import version
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess

from fabric_classic_scenarios import (
    CLASSIC_CACHE_MANIFEST, CLASSIC_CACHE_SCENARIOS, CONTEXT_MODS, OPENGL_BROKEN_SHADER,
    OPENGL_SHADER_RECOVERY, REDUCED_GL_SCENARIO,
    classic_cache_captures, classic_cache_input, opengl_lifecycle_dimensions, opengl_pixel_captures,
    opengl_shader_captures, packaged_locale_counts, pixel_cache_files, prepare_classic_cache,
    retain_classic_cache, validate_classic_gl_context, validate_opengl_allocation, verify_classic_locales,
)
from fabric_parity_runtime import java_environment, java_identity, source_dirty
from fabric_runtime_lock import verify_legacy_logging
from forge_runtime_lock import launchwrapper_command, verify_runtime
from parity_evidence import digest, read_json
from runtime_catalog import ROOT, load_catalog, select_targets

TARGET = '1.20.1-forge'
GL2_TARGET = '1.16.5-forge'
MIXIN_BOOTSTRAPS = {'1.7.10-forge': 'unimixins', '1.12.2-forge': 'mixinBooter'}
GL2_TARGETS = (*MIXIN_BOOTSTRAPS, GL2_TARGET)
TARGETS = (*GL2_TARGETS, '1.18.2-forge', '1.19.2-forge', TARGET)
LOADERS = {'forge': 'forge', 'early-neoforge': 'earlyNeoForge'}
GRAPHICS_PROFILES = ('none', 'embeddium')
GAMEPLAY_VARIANTS = ('absent', 'disabled', 'enabled')
NOTIFICATION_CHANNELS = ('both', 'chat', 'toast', 'none')
COMMAND_RESULTS = (
    ('1', 'help'), ('1', 'mode'), ('0', 'mode set unknown'), ('0', 'format set rgba8'),
    ('0', 'format set unknown'), ('0', 'stbn size 24'), ('0', 'stbn depth 12'),
    ('1', 'format set rgba16f'), ('1', 'stbn size 32'), ('1', 'stbn depth 16'),
    ('1', 'stbn seed -7'), ('1', 'notification chat true'), ('1', 'notification toast true'),
    ('1', 'stbn generate'),
)
CACHE_FIXTURE_PATH = Path(__file__).with_name('fabric_classic_scenarios.py')
OPENGL_ALLOCATION_FALLBACK = 'opengl-allocation-fallback'
RGBA16F_ALLOCATION_CASE = ('half', 34842, ('RGBA16F',))
MOD_NAMES = {'immediatelyfast': 'immediatelyFast', 'renderscale': 'renderScale',
             'embeddium': 'embeddium', 'oculus': 'oculus',
             'forcegl2': 'forceGl2', 'threatengl': 'threatenGl'}
CONFIG = {'mode': 'enabled', 'pixelFormat': 'RGBA16F', 'stbnSize': 64, 'stbnDepth': 8,
          'stbnSeed': 1234, 'strength': 1.0, 'notifyChat': False, 'notifyToast': False}
OPTIONS = ('version:3465\nrenderDistance:4\nsimulationDistance:5\nmaxFps:60\nenableVsync:false\n'
           'fullscreen:false\npauseOnLostFocus:false\nonboardAccessibility:false\n'
           'skipMultiplayerWarning:true\n')
CONFIG_FILES = ('config/cbbg.json', 'options.txt')
FML_CONTEXT_CONFIG = 'config/fml.toml'
FML_CONTEXT_SETTINGS = 'earlyWindowControl = false\n'
STATE_FILES = (*CONFIG_FILES, 'config/oculus.properties', 'saves/cbbg-forge-smoke/level.dat',
               'shaderpacks/cbbg-parity/shaders/final.fsh', 'shaderpacks/cbbg-parity/shaders/final.vsh')


def runtime_profile(target, loader):
    minecraft = target['minecraft']
    dependencies = target['dependencies']
    if target['id'] == '1.7.10-forge':
        return f'{minecraft}-Forge{dependencies["forgeSdk"].removeprefix(minecraft + "-")}'
    if target['id'] == '1.12.2-forge':
        return f'{minecraft}-forge{dependencies["forgeSdk"]}'
    return f'{minecraft}-forge-{dependencies[LOADERS[loader]]}'


def required_dependencies(target, profile):
    if target.get('id') in MIXIN_BOOTSTRAPS:
        if profile == 'none':
            return {MIXIN_BOOTSTRAPS[target['id']]}
        if target['id'] == '1.7.10-forge' and profile == 'angelica':
            return {'unimixins', 'angelica', 'gtnhlib'}
        if target['id'] == '1.12.2-forge' and profile == 'nothirium':
            return {'mixinBooter', 'nothirium', 'renderLib'}
        raise ValueError('Unknown legacy Forge OpenGL profile')
    if target['compatibilityProfiles'].get(profile) != ['opengl']:
        raise ValueError('Unknown Forge OpenGL profile')
    required = set() if profile == 'none' else {MOD_NAMES[name] for name in profile.split('+')}
    if 'oculus' in required:
        required.add('embeddium')
    if 'renderScale' in required:
        required.add('clothConfig')
    return required


def checked_dependencies(target, required, specifications):
    dependencies = {}
    for spec in specifications:
        name, sep, path = spec.partition('=')
        if not sep or not path or name in dependencies:
            raise ValueError('Dependencies must be distinct name=path arguments')
        dependencies[name] = Path(path)
    if dependencies.keys() != required:
        raise ValueError(f'Expected dependencies {sorted(required)}')
    for name, path in dependencies.items():
        algorithm = 'sha256' if target.get('id') in MIXIN_BOOTSTRAPS else 'sha512'
        with path.open('rb') as stream:
            actual = hashlib.file_digest(stream, algorithm).hexdigest()
        if actual != target['dependencies'][name + algorithm.capitalize()]:
            raise ValueError(f'Dependency checksum mismatch: {name}')
    return dependencies


def angelica_libraries(game):
    # GTNHLib loads additional JARs outside mods. Check the installed set after exit and on replay.
    expected = read_json(ROOT / 'runtime-locks/1.7.10-forge-angelica.json')
    directory = game / 'falsepattern'
    files = sorted(path.relative_to(game).as_posix() for path in directory.rglob('*.jar'))
    if (not files or directory.is_symlink() or any((game / name).is_symlink() for name in files)
            or snapshot(game, files) != expected):
        raise ValueError('Angelica runtime libraries differ from the lock')
    return files


def selected_artifacts(target, args):
    required = required_dependencies(target, args.compat)
    dependencies = checked_dependencies(target, required, args.dependency)
    sources = (args.candidate, args.driver, *dependencies.values())
    if len({path.name for path in sources}) != len(sources) or any(path.suffix != '.jar' for path in sources):
        raise ValueError('Test inputs must have distinct JAR filenames')
    hashes = {path.name: digest(path) for path in sources}
    if hashes[args.candidate.name] != args.candidate_sha256 or hashes[args.driver.name] != args.driver_sha256:
        raise ValueError('Candidate or smoke driver checksum mismatch')
    if getattr(args, 'gameplay', None) == 'absent':
        sources = sources[1:]
        del hashes[args.candidate.name]
    return sources, hashes


def snapshot(game, names):
    return {name: digest(game / name) for name in names}


def smoke_config_files(profile):
    return (*CONFIG_FILES, FML_CONTEXT_CONFIG) if profile in CONTEXT_MODS else CONFIG_FILES


def save_files(game, directory, names):
    destination = game / directory
    destination.mkdir()
    for name in names:
        path = destination / name
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(game / name, path)
    return [f'{directory}/{name}' for name in names]


def shader_state(game, active):
    config = read_json(game / 'config/cbbg.json')
    options = (game / 'config/oculus.properties').read_text().splitlines()
    if (config['mode'].lower() != 'enabled' or config['pixelFormat'] != 'RGBA16F'
            or [line for line in options if line.startswith('shaderPack=')] != ['shaderPack=cbbg-parity']
            or [line for line in options if line.startswith('enableShaders=')]
            != [f'enableShaders={str(active).lower()}']):
        raise ValueError('Unexpected saved CBBG or Oculus settings')


def scenario_name(phase, lifecycle, pixels=False, shader=False, allocation=False, notifications=False,
                  *, locales=False, commands=False):
    if phase:
        return f'restart-{phase}'
    if pixels:
        return 'pixels'
    if shader:
        return OPENGL_SHADER_RECOVERY
    if allocation:
        return OPENGL_ALLOCATION_FALLBACK
    if notifications:
        return 'notifications'
    if locales:
        return 'locales'
    if commands:
        return 'commands'
    return 'lifecycle' if lifecycle else 'smoke'


def scenario_viewport(pixels):
    return (803, 601) if pixels else (854, 480)


def notification_channels(args):
    channels = getattr(args, 'notification_channels', None)
    notifications = getattr(args, 'notifications', False)
    if channels is not None and (channels not in NOTIFICATION_CHANNELS or not notifications):
        raise ValueError('Notification channels require the notifications scenario')
    if getattr(args, 'measure_generation', False) and (not notifications or channels not in (None, 'both')):
        raise ValueError('Noise timing requires both notification channels')
    return channels or 'both'


def resource_lifetime_requested(args):
    lifetime = getattr(args, 'resource_lifetime', False)
    if lifetime and not (getattr(args, 'lifecycle', False) or getattr(args, 'commands', False)):
        raise ValueError('Resource lifetime checks require the lifecycle or commands scenario')
    return lifetime


def mesa_gl3_requested(args):
    mesa_gl3 = getattr(args, 'mesa_gl3', False)
    if mesa_gl3 and args.compat != 'forcegl2':
        raise ValueError('Mesa OpenGL 3.0 requires the ForceGL2 profile')
    return mesa_gl3


def initial_config(pixels, cache=None, allocation=False, notifications=False, *, channels='both',
                   locales=False, commands=False):
    if notifications:
        return dict(CONFIG, mode='ENABLED', stbnSize=128, stbnDepth=16,
                    notifyChat=channels in ('both', 'chat'), notifyToast=channels in ('both', 'toast'))
    if allocation:
        return dict(CONFIG, mode='DEMO', stbnSize=16, stbnSeed=0, strength=2)
    if pixels:
        return dict(CONFIG, stbnSize=16, stbnSeed=0, strength=2)
    if locales or commands:
        return dict(CONFIG, mode='ENABLED')
    return dict(CONFIG, stbnSize=16, stbnSeed=0) if cache else CONFIG


def observe_gl2(game, log, *, settings=False):
    # Forge 36 wraps stdout with the source class, method and line number.
    rows = re.findall(r'\[com\.qb20nh\.cbbg\.parity\.ForgeGl2Smoke:\w+:\d+\]: (CBBG .+|CBBG_FORGE_.+)$',
                      log, re.M)
    if settings:
        if rows[-2:-1] != ['CBBG GL2 settings returned']:
            raise ValueError('Missing Forge GL2 settings check')
        rows.pop(-2)
    if len(rows) != 6 or rows[-1] != 'CBBG GL2 PASS':
        raise ValueError('Incomplete Forge GL2 smoke sequence')
    demo = re.fullmatch(r'CBBG GL2 demo divider=(189|19[0-3]) varied=true', rows[1])
    if not demo:
        raise ValueError('Missing Forge GL2 demo pixel observations')
    expected = expected_framebuffers(None, False, False, False, False, False)
    formats, renderer = observe_framebuffers('\n'.join(rows), expected, False, False, False, False, False)
    captures = [name for name, _ in expected]
    verify_capture_dimensions(game, dict.fromkeys(captures, scenario_viewport(False)))
    return {'backend': 'opengl', 'renderer': renderer, 'divider': int(demo[1]),
            'formats': [list(row) for row in formats]}, captures


def verify_gl2_profile(log, profile):
    if profile == 'embeddium':
        message = 'Loaded configuration file for Embeddium:'
        xml = (r'<log4j:Event logger="Embeddium"[^>]*>\s*'
               r'<log4j:Message><!\[CDATA\[' + message)
        if '[Embeddium/]: ' + message not in log and not re.search(xml, log):
            raise ValueError('Missing Forge GL2 Embeddium initialization')
    if profile == 'nothirium' and not re.search(r'CBBG_FORGE_PROFILE_PASS nothirium$', log, re.M):
        raise ValueError('Missing Nothirium and RenderLib initialization')


def verify_render_log(log, lifecycle, shader):
    if lifecycle and 'GL_INVALID_OPERATION' in log:
        raise ValueError('OpenGL invalid operation during the lifecycle check')
    if not shader and 'Could not load the classic CBBG dither shader' in log:
        raise ValueError('CBBG shader failed to load during the installed smoke test')


def observe(game, log, phase, profile, *, target_id=TARGET, lifecycle=False, pixels=False, cache=None, shader=False,
            allocation=False, notifications=False, measure_generation=False, channels='both',
            locales=False, commands=False, resource_lifetime=False, mesa_gl3=False):
    if target_id in GL2_TARGETS:
        raw_log = log
        # Mojang's legacy logging configuration wraps stdout in one XML message per line.
        log = re.sub(r'^ *<log4j:Message><!\[CDATA\[(.*)\]\]></log4j:Message>$', r'\1', log, flags=re.M)
        verify_gl2_profile(raw_log if profile == "embeddium" else log, profile)
        return observe_gl2(game, log, settings=target_id == GL2_TARGET)
    scenario = scenario_name(phase, lifecycle, pixels, shader, allocation, notifications,
                             locales=locales, commands=commands)
    marker = 'CBBG_FORGE_' + scenario.replace('-', '_').upper() + '_PASS'
    verify_smoke_completion(game, log, scenario, marker, profile)
    verify_render_log(log, lifecycle, shader)
    expected = expected_framebuffers(phase, shader, allocation, notifications, locales, commands)
    formats, renderer = observe_framebuffers(
        log, expected, shader, allocation, notifications, locales, mesa_gl3)
    captures = [name for name, _ in expected]
    result = {'backend': 'opengl', 'renderer': renderer,
              'formats': [list(row) for row in formats]}
    observe_compatibility(log, phase, profile.split('+'), captures, result)
    viewport = scenario_viewport(pixels or allocation)
    dimensions = dict.fromkeys(captures, viewport)
    extra = []
    if cache:
        observe_cache(game, log, cache, marker, dimensions, extra, result)
    if shader:
        observe_shader_recovery(game, log, viewport, scenario, dimensions, extra, result)
    if lifecycle:
        observe_lifecycle(game, log, resource_lifetime, dimensions, extra, result)
    if pixels or allocation:
        observe_pixels(game, log, viewport, dimensions, extra, result)
    if allocation:
        observe_allocation(game, log, pixels, cache, viewport, extra, result)
    if notifications:
        observe_notifications(game, log, channels, measure_generation, viewport, dimensions, extra, result)
    if locales:
        observe_locales(game, log, viewport, dimensions, extra, result)
    if commands:
        observe_commands(game, log, resource_lifetime, extra, result)
    if any((lifecycle, pixels, shader, allocation, notifications, locales, commands, profile in CONTEXT_MODS)):
        observe_context(log, scenario, profile, mesa_gl3, result)
    verify_capture_dimensions(game, dimensions)
    return result, [*dimensions, *extra, scenario + '-pass.txt']


def verify_smoke_completion(game, log, scenario, marker, profile):
    if (log.splitlines().count(marker) != 1 or 'CBBG_FORGE_SMOKE_FAIL' in log
            or 'CBBG_FORGE_CONFIG_PASS' not in log
            or (game / (scenario + '-pass.txt')).read_text().strip() != marker):
        raise ValueError('Client did not complete the Forge smoke scenario')
    if re.findall(r'^CBBG_FORGE_PROFILE_PASS (.+)$', log, re.M) != [profile]:
        raise ValueError('Missing or unexpected loaded Forge compatibility profile')


def expected_framebuffers(phase, shader, allocation, notifications, locales, commands):
    expected = [('enabled.png', '34842'), ('demo.png', '34842'),
                ('disabled.png', '32856'), ('restored.png', '34842')]
    if phase == 'read':
        expected = [('restart-restored.png', '34842')]
    if shader or allocation or notifications or locales:
        expected = []
    if commands:
        expected = [('commands-world.png', '34842')]
    return expected


def observe_framebuffers(log, expected, shader, allocation, notifications, locales, mesa_gl3):
    formats = re.findall(r'^CBBG_FORGE_FORMAT_PASS (\S+) format=(\d+) renderer=(.+)$', log, re.M)
    if [(name, fmt) for name, fmt, _ in formats] != expected:
        raise ValueError('Missing or unexpected framebuffer observations')
    if shader:
        renderers = re.findall(r'^CBBG_FORGE_SHADER_RENDERER (.+)$', log, re.M)
    elif allocation:
        renderers = re.findall(r'^CBBG_FORGE_ALLOCATION_RENDERER (.+)$', log, re.M)
    elif notifications:
        renderers = re.findall(r'^CBBG_FORGE_NOTIFICATIONS_RENDERER (.+)$', log, re.M)
    elif locales:
        renderers = re.findall(r'^CBBG_FORGE_LOCALES_RENDERER (.+)$', log, re.M)
    else:
        renderers = {renderer for _, _, renderer in formats}
    if len(renderers) != 1 or (not mesa_gl3 and re.search(r'llvmpipe|softpipe', next(iter(renderers)), re.I)):
        raise ValueError('Expected a single OpenGL renderer matching the launch profile')
    return formats, next(iter(renderers))


def observe_compatibility(log, phase, selected, captures, result):
    shaders = re.findall(r'^CBBG_FORGE_SHADER_PASS (.+)$', log, re.M)
    if phase:
        state = 'active' if phase == 'write' else 'restart-active'
        if shaders != [f'{state} format=32856']:
            raise ValueError('Missing active Oculus observation')
        captures.append(f'shader-{state}.png')
    elif 'oculus' in selected:
        if shaders != ['active format=32856', 'reloaded format=32856', 'restored format=34842']:
            raise ValueError('Incomplete Oculus shader checks')
        captures.extend(('shader-active.png', 'shader-reloaded.png'))
        result['shaders'] = shaders
    if 'renderscale' in selected:
        scales = re.findall(r'^CBBG_FORGE_SCALE_PASS (.+)$', log, re.M)
        if scales != ['0.5x 427x240 format=34842 filter=9728', '1.0x 854x480 format=34842 filter=9729',
                      '2.0x 1708x960 format=34842 filter=9729']:
            raise ValueError('Incomplete RenderScale checks')
        result['scales'] = scales
    if 'immediatelyfast' in selected:
        atlas = re.findall(r'^CBBG_FORGE_ATLAS_PASS checks=7 hudFrames=(\d+)$', log, re.M)
        if len(atlas) != 1 or int(atlas[0]) == 0:
            raise ValueError('Incomplete ImmediatelyFast atlas or HUD checks')
        result.update(atlasChecks=7, hudFrames=int(atlas[0]))

def observe_cache(game, log, cache, marker, dimensions, extra, result):
    dimensions.update(classic_cache_captures(log, game, cache, pass_marker=marker))
    cache_files = snapshot(game / 'cache-output', pixel_cache_files())
    extra.extend(f'cache-input/{name}' for name in classic_cache_input(cache))
    extra.append(f'cache-output/{CLASSIC_CACHE_MANIFEST}')
    result['cache'] = {'scenario': cache, 'output': cache_files}


def observe_shader_recovery(game, log, viewport, scenario, dimensions, extra, result):
    frames = opengl_shader_captures(
        log, game, *viewport, initial_config=f'{scenario}-initial/config/cbbg.json')
    dimensions.update(frames)
    extra.extend(f'shader-pack-input/{name}' for name in OPENGL_BROKEN_SHADER)
    extra.append('final-cbbg.json')
    result['shaderRecovery'] = list(frames)


def observe_lifecycle(game, log, resource_lifetime, dimensions, extra, result):
    frames = opengl_lifecycle_dimensions(log, 854, 480)
    dimensions.update(frames)
    start, finish = 'lifecycle-start-cbbg.json', 'lifecycle-finish-cbbg.json'
    if (game / start).read_bytes() != (game / finish).read_bytes():
        raise ValueError('OpenGL lifecycle changed the saved configuration')
    extra[:] = [start, finish]
    result['lifecycle'] = {name: list(size) for name, size in frames.items()}
    if resource_lifetime:
        result['resourceLifetime'] = observe_resource_lifetime(log)


def observe_pixels(game, log, viewport, dimensions, extra, result):
    frames = opengl_pixel_captures(log, game, *viewport)
    dimensions.update(frames)
    for name, contents in pixel_cache_files().items():
        if (game / '.cbbg' / name).read_bytes() != contents:
            raise ValueError('The pixel run changed its deterministic cache')
        extra.extend((f'pixel-input/{name}', f'.cbbg/{name}'))
    result['pixels'] = {name: list(size) for name, size in frames.items()}


def observe_allocation(game, log, pixels, cache, viewport, extra, result):
    config = initial_config(pixels, cache, allocation=True)
    validate_opengl_allocation(log, game, RGBA16F_ALLOCATION_CASE, config, *viewport)
    extra.append('final-cbbg.json')
    result['allocationFailure'] = {'rejected': 'RGBA16F', 'exception': 'IllegalStateException'}


def observe_notifications(game, log, channels, measure_generation, viewport, dimensions, extra, result):
    events = re.findall(r'^CBBG_FORGE_NOTIFICATION_(CANCEL .+|TOAST .+|RESULT .+)$', log, re.M)
    expected_chat = 2 if channels in ('both', 'chat') else 0
    expected_toasts = 2 if channels in ('both', 'toast') else 0
    expected_events = ['CANCEL unchanged']
    if expected_toasts:
        expected_events.extend(('TOAST rendered=generating', 'TOAST rendered=complete'))
    expected_events.append(f'RESULT confirmations=2 chat={expected_chat} toasts={expected_toasts}')
    if events != expected_events:
        raise ValueError('Incomplete Forge settings confirmation or notifications')
    if log.count('Starting Async STBN Math Generation (128x128x16)') != 2:
        raise ValueError('Expected one cold generation and one confirmed regeneration')
    manifests = ('notifications-warm.sha256', 'notifications-complete.sha256')
    if (game / manifests[0]).read_bytes() != (game / manifests[1]).read_bytes():
        raise ValueError('Confirmed regeneration changed the saved noise manifest')
    if read_json(game / 'final-cbbg.json') != read_json(game / 'notifications-initial/config/cbbg.json'):
        raise ValueError('Regeneration changed the saved configuration')
    dimensions.update(dict.fromkeys(('notifications-complete.png', 'notifications-world.png'), viewport))
    extra.extend((*manifests, 'final-cbbg.json'))
    result['notifications'] = {'confirmations': 2, 'chat': expected_chat, 'toasts': expected_toasts}
    if measure_generation:
        result['generationTiming'] = observe_generation_timing(log)


def observe_locales(game, log, viewport, dimensions, extra, result):
    expected_locales = read_json(game / 'locale-files.json')
    verify_classic_locales(log, expected_locales)
    if read_json(game / 'final-cbbg.json') != read_json(game / 'locales-initial/config/cbbg.json'):
        raise ValueError('Locale checks changed the saved configuration')
    dimensions.update({f'locale-{locale}.png': viewport for locale in expected_locales})
    extra.extend(('locale-files.json', 'final-cbbg.json'))
    result['locales'] = expected_locales


def observe_commands(game, log, resource_lifetime, extra, result):
    marks = re.findall(r'^CBBG_FORGE_COMMAND result=(0|1) (.+)$', log, re.M)
    if tuple(marks) != COMMAND_RESULTS:
        raise ValueError('Missing or incorrect Forge command results')
    initial = read_json(game / 'commands-initial/config/cbbg.json')
    final = dict(initial, stbnSize=32, stbnDepth=16, stbnSeed=-7, notifyChat=True, notifyToast=True)
    if read_json(game / 'final-cbbg.json') != final:
        raise ValueError('Forge commands did not persist the expected settings')
    manifest = 'commands-noise.sha256'
    lines = (game / manifest).read_text().splitlines()
    noise = [f'.cbbg/stbn_32x32x16_{frame}.png' for frame in range(16)]
    expected_manifest = [f'{digest(game / name)}  {Path(name).name}' for name in noise]
    if (len(lines) != 18 or lines[0] != '# seed -7'
            or not re.fullmatch(r'# algorithm \d+', lines[1])
            or lines[2:] != expected_manifest
            or log.count('Starting Async STBN Math Generation (32x32x16)') != 1):
        raise ValueError('Invalid command-generated noise cache')
    extra.extend((manifest, 'final-cbbg.json', *noise))
    accepted = sum(value == '1' for value, _ in marks)
    result['commands'] = {'accepted': accepted, 'rejected': len(marks) - accepted,
                          'noiseFrames': len(noise)}
    if resource_lifetime:
        result['noiseTextureLifetime'] = observe_noise_texture_lifetime(log)


def observe_context(log, scenario, profile, mesa_gl3, result):
    context = re.findall(r'^CBBG_FORGE_GL_CONTEXT (.+?) \| (.+?) \| (\d+) \| (true|false) \| (true|false)$',
                         log, re.M)
    if len(context) != 1 or context[0][3] != 'true':
        raise ValueError('Missing OpenGL context capabilities')
    gl, glsl, profile_id, gl30, gl32 = context[0]
    result['context'] = {'gl': gl, 'glsl': glsl, 'profile': int(profile_id),
                         'openGL30': gl30 == 'true', 'openGL32': gl32 == 'true'}
    if profile in CONTEXT_MODS:
        gl_version = re.match(r'^(\d+\.\d+)(?=[. ]|$)', gl)
        if gl_version is None:
            raise ValueError('Missing actual OpenGL context version')
        context_scenario = REDUCED_GL_SCENARIO if mesa_gl3 else scenario
        result['contextChanger'] = validate_classic_gl_context(
            log, context_scenario, profile, result['renderer'], CONTEXT_MODS[profile],
            gl_version[1], profile_id, gl30, gl32, glsl)


def verify_capture_dimensions(game, dimensions, *, minimum_bytes=1000):
    for name, (width, height) in dimensions.items():
        with (game / name).open('rb') as stream:
            header = stream.read(24)
            minimum = 24 if name.startswith('cache-output/') else minimum_bytes
            if (header[:16] != b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR'
                    or int.from_bytes(header[16:20], 'big') != width
                    or int.from_bytes(header[20:24], 'big') != height
                    or stream.seek(0, os.SEEK_END) <= minimum):
                raise ValueError(f'Incomplete screenshot: {name}')

def observe_resource_lifetime(log):
    stages = re.split(r'^CBBG_CLASSIC_OPENGL_LIFECYCLE stage=(\w+) [^\n]*\n', log, flags=re.M)
    intervals = dict(zip(stages[1::2], stages[2::2]))
    released_targets = {}
    for stage in ('initial', 'resized', 'fullscreen', 'windowed'):
        handles = re.findall(
            r'^CBBG_FORGE_TARGET_RELEASE framebuffer=([1-9]\d*) color=([1-9]\d*) depth=([1-9]\d*)$',
            intervals.get(stage, ''), re.M)
        if not handles or any(color == depth for _, color, depth in handles):
            raise ValueError(f'Main framebuffer release was not verified after {stage}')
        released_targets[stage] = [list(map(int, row)) for row in handles]
    programs = re.findall(r'^CBBG_FORGE_PROGRAM_RELEASE old=([1-9]\d*) next=([1-9]\d*)$',
                          intervals['windowed'], re.M)
    if not programs or any(old == new for old, new in programs):
        raise ValueError('Dither shader replacement was not verified during resource reload')
    return {'mainTargets': released_targets, 'shaderPrograms': [list(map(int, row)) for row in programs]}


def observe_noise_texture_lifetime(log):
    marks = list(re.finditer(r'^CBBG_FORGE_NOISE_TEXTURES (\w+)=(.+)$', log, re.M))
    if ([mark[1] for mark in marks] != ['original', 'replacement', 'shutdown']
            or not marks[1].start() < log.index('CBBG_FORGE_COMMANDS_PASS') < marks[2].start()):
        raise ValueError('Incomplete command noise texture replacement or shutdown observations')
    original, replacement, shutdown = (json.loads(mark[2]) for mark in marks)
    for handles, count in ((original, 8), (replacement, 16)):
        if (not isinstance(handles, list) or len(handles) != count
                or any(type(handle) is not int or handle <= 0 for handle in handles)
                or len(set(handles)) != count):
            raise ValueError('Invalid OpenGL noise texture handles')
    if set(original) & set(replacement) or replacement != shutdown:
        raise ValueError('Released and replacement noise texture handles differ from observations')
    return {'originalReleased': original, 'shutdownReleased': shutdown}


def observe_generation_timing(log):
    phases = ('baseline', 'generation', 'settled')
    expected = tuple(f'{phase}-{boundary}' for phase in phases for boundary in ('start', 'end'))
    marks = re.findall(r'^CBBG_FORGE_NOISE_TIMING ([\w-]+) nanos=(\d+) cpu=(\d+) heap=(\d+)$', log, re.M)
    if tuple(mark[0] for mark in marks) != expected:
        raise ValueError('Missing or misordered Forge noise timing boundaries')
    stamps = [tuple(map(int, mark[1:])) for mark in marks]
    if any(a[0] >= b[0] or a[1] > b[1] for a, b in zip(stamps, stamps[1:])):
        raise ValueError('Forge noise timer is not monotonic')
    periods = {}
    for name, start, end in zip(phases, stamps[::2], stamps[1::2]):
        wall = end[0] - start[0]
        if name != 'generation' and wall < 2_000_000_000:
            raise ValueError('Forge noise control period was shorter than two seconds')
        periods[name] = {'startNanos': start[0], 'endNanos': end[0], 'wallNanos': wall,
                         'javaCpuNanos': end[1] - start[1], 'heapBeforeBytes': start[2], 'heapAfterBytes': end[2]}
    return periods


def observe_gameplay(game, log, variant, profile):
    marker = 'CBBG_FORGE_GAMEPLAY_PASS'
    raw_name = 'gameplay-frame-intervals.txt'
    if (log.splitlines().count(marker) != 1 or 'CBBG_FORGE_SMOKE_FAIL' in log
            or (game / 'gameplay-pass.txt').read_text().strip() != marker
            or re.findall(r'^CBBG_FORGE_PROFILE_PASS (.+)$', log, re.M) != [profile]):
        raise ValueError('Client did not complete the Forge gameplay scenario')
    sample, viewport, pose, gl_version, renderer = observe_gameplay_context(log, variant)
    stats = observe_gameplay_intervals(game / raw_name, sample, variant)
    return {'backend': 'opengl', 'glVersion': gl_version, 'renderer': renderer,
            'viewport': viewport, 'camera': pose, **stats}, ['gameplay-pass.txt', raw_name]


def observe_gameplay_context(log, variant):
    sample = re.findall(r'^CBBG_FORGE_GAMEPLAY_PASS variant=(\w+) frames=(\d+) ditherDraws=(\d+)$', log, re.M)
    graphics = re.findall(r'^CBBG_FORGE_GAMEPLAY_BACKEND (.+) \| (.+)$', log, re.M)
    views = re.findall(r'^CBBG_FORGE_GAMEPLAY_VIEW (.+)$', log, re.M)
    if len(sample) != 1 or sample[0][0] != variant or len(graphics) != 1 or len(views) != 1:
        raise ValueError('Missing Forge gameplay variant, viewport or graphics observation')
    width, height, *pose = views[0].split()
    if (int(width), int(height)) != scenario_viewport(False) or len(pose) != 5:
        raise ValueError('Unexpected Forge gameplay viewport or camera')
    gl_version, renderer = graphics[0]
    if re.search(r'llvmpipe|softpipe', renderer, re.I):
        raise ValueError('Expected hardware OpenGL')
    return sample[0], [int(width), int(height)], [float(value) for value in pose], gl_version, renderer


def observe_gameplay_intervals(path, sample, variant):
    samples = sorted(int(line) for line in path.read_text().splitlines())
    count = len(samples)
    draws = int(sample[2])
    duration = sum(samples)
    if (count != int(sample[1]) or count == 0 or samples[0] <= 0
            or duration < 30_000_000_000
            or (draws < count if variant == 'enabled' else draws != 0)):
        raise ValueError('Invalid Forge gameplay intervals or dither draw count')
    tail_1 = math.ceil(count / 100)
    tail_01 = math.ceil(count / 1000)
    return {
        'frameCount': count, 'ditherDraws': draws, 'variant': variant,
        'durationNanos': duration, 'averageNanos': duration / count,
        'slowest1PercentNanos': sum(samples[-tail_1:]) / tail_1,
        'slowestPoint1PercentNanos': sum(samples[-tail_01:]) / tail_01,
    }


def source_head():
    git = shutil.which("git")
    if git is None:
        raise ValueError("The Forge smoke runner requires Git")
    return subprocess.check_output([str(Path(git).resolve(strict=True)), "rev-parse", "HEAD"],
                                   cwd=ROOT, text=True).strip()


def observer_options(args, cache):
    return {
        'lifecycle': getattr(args, 'lifecycle', False),
        'resource_lifetime': resource_lifetime_requested(args),
        'mesa_gl3': mesa_gl3_requested(args),
        'pixels': getattr(args, 'pixels', False),
        'cache': cache,
        'shader': getattr(args, 'shader_recovery', False),
        'allocation': getattr(args, 'allocation_fallback', False),
        'notifications': getattr(args, 'notifications', False),
        'locales': getattr(args, 'locales', False),
        'commands': getattr(args, 'commands', False),
        'measure_generation': getattr(args, 'measure_generation', False),
        'channels': notification_channels(args),
    }


def verify_scenario_profile(profile, phase, gameplay, options):
    if phase and profile != 'oculus':
        raise ValueError('A restart requires the Oculus profile')
    scenarios = ('lifecycle', 'pixels', 'cache', 'shader', 'allocation', 'notifications', 'locales', 'commands')
    if (gameplay or any(options[name] for name in scenarios)) and (phase or profile not in GRAPHICS_PROFILES):
        raise ValueError('Graphics checks require the no-mod or standalone Embeddium profile')


def launch_arguments(profile, phase, gameplay, options):
    jvm = ['-Xmx1536m', f'-Dcbbg.test.forge.profile={profile}']
    if options['mesa_gl3']:
        jvm.append('-XX:-CreateCoredumpOnCrash')
    if phase:
        jvm.append(f'-Dcbbg.test.forge.restart={phase}')
    boolean_properties = (('lifecycle', 'lifecycle'), ('resource_lifetime', 'resourceLifetime'),
                          ('pixels', 'pixels'), ('shader', 'shaderRecovery'), ('notifications', 'notifications'),
                          ('locales', 'locales'), ('commands', 'commands'), ('measure_generation', 'measureGeneration'))
    jvm.extend(f'-Dcbbg.test.forge.{prop}=true' for name, prop in boolean_properties if options[name])
    if options['allocation']:
        jvm.append('-Dcbbg.test.openGlAllocation=' + RGBA16F_ALLOCATION_CASE[0])
    if options['notifications']:
        jvm.append(f'-Dcbbg.test.forge.notificationChannels={options["channels"]}')
    if gameplay:
        jvm.append(f'-Dcbbg.test.forge.gameplay={gameplay}')
    return jvm


def prepare_launch(args, target, game, runtime, phase, profile, gameplay, options, width, height):
    if version('minecraft-launcher-lib') != '8.0':
        raise ValueError('Use minecraft-launcher-lib==8.0 in an isolated environment')
    from minecraft_launcher_lib.command import get_minecraft_command

    version_id = runtime_profile(target, args.loader)
    lock = ROOT / f'runtime-locks/{target["minecraft"]}-{args.loader}-linux-x86_64.json'
    legacy = target['id'] in GL2_TARGETS
    java = java_identity(args.java, legacy=legacy)
    if not legacy and not re.search(r'version "17(?:\.|\")', java['versionOutput']):
        raise ValueError('The Forge smoke driver requires Java 17')
    jvm = launch_arguments(profile, phase, gameplay, options)
    command = get_minecraft_command(version_id, runtime, {
        'username': 'CbbgSmoke', 'uuid': '00000000000000000000000000000001', 'token': '0',
        'executablePath': java['executable'], 'gameDirectory': str(game),
        'nativesDirectory': str(game / 'natives'), 'jvmArguments': jvm, 'customResolution': True,
        'resolutionWidth': str(width), 'resolutionHeight': str(height), 'enableLoggingConfig': legacy,
    })
    if target['id'] in MIXIN_BOOTSTRAPS:
        command = launchwrapper_command(runtime, version_id, command)
    verify_runtime(runtime, version_id, command, args.installer, read_json(lock))
    if legacy:
        verify_legacy_logging(runtime, version_id, command)
    return command, version_id, lock, java


def run_identity(args, version_id, lock, hashes, java, width, height, gameplay, options):
    profile = args.compat
    identity = {'target': getattr(args, 'target', TARGET), 'loader': args.loader, 'runtime': version_id, 'profile': profile,
                'runtimeLockSha256': digest(lock), 'catalogSha256': digest(ROOT / 'targets.json'),
                'runnerSha256': digest(__file__), 'mods': hashes, 'java': java,
                'candidate': args.candidate.name, 'driver': args.driver.name,
                'dependencies': {spec.split('=', 1)[0]: Path(spec.split('=', 1)[1]).name
                                 for spec in args.dependency},
                'sourceHead': source_head(),
                'sourceDirty': source_dirty(ROOT), 'display': args.x_display, 'viewport': [width, height]}
    if options['resource_lifetime']:
        identity['resourceLifetime'] = True
    if options['mesa_gl3']:
        identity['mesaGl3'] = True
    if gameplay:
        identity['candidateSha256'] = args.candidate_sha256
    if options['cache']:
        identity['cacheFixtureSha256'] = digest(CACHE_FIXTURE_PATH)
    return identity


def launch_capacity(game):
    available = int(re.search(r'^MemAvailable:\s+(\d+) kB$', Path('/proc/meminfo').read_text(), re.M)[1]) * 1024
    free_disk = shutil.disk_usage(game.parent).free
    disk_gib = free_disk / 1024 ** 3
    memory_gib = available / 1024 ** 3
    if memory_gib < 4.5 or disk_gib < 1:
        raise ValueError(f'Client requires 4.5 GiB available memory and 1 GiB free disk. '
                         f'Found {memory_gib:.2f} GiB available memory and {disk_gib:.2f} GiB free disk.')

    return available, free_disk


def verify_restart_seed(game, profile, identity, output_paths):
    if any(path.exists() for path in output_paths):
        raise ValueError('Restart evidence already exists')
    writer = read_json(game / 'restart-write.json')
    writer_log = game / 'restart-write-client.log'
    observations, writer_files = observe(game, writer_log.read_text(errors='replace'), 'write', profile)
    writer_files.extend(f'restart-write-initial/{name}' for name in CONFIG_FILES)
    writer_files.extend(f'restart-write-state/{name}' for name in STATE_FILES)
    if (writer.get('passed') is not True or writer['identity'] != identity
            or writer['result'] != observations
            or writer['evidence'] != snapshot(game, [writer_log.name, 'restart-write-inputs.json', *writer_files])
            or writer['savedState'] != snapshot(game, STATE_FILES)):
        raise ValueError('Restart inputs differ from the verified writer run')
    shader_state(game, True)


def prepare_game(game, args, profile, gameplay, sources, options):
    game.mkdir()
    (game / 'mods').mkdir()
    (game / 'config').mkdir()
    for source in sources:
        shutil.copyfile(source, game / 'mods' / source.name)
    config = initial_config(
        options['pixels'], options['cache'], options['allocation'], options['notifications'],
        channels=options['channels'], locales=options['locales'], commands=options['commands'])
    if gameplay == 'disabled':
        config = dict(config, mode='DISABLED')
    (game / 'config/cbbg.json').write_text(json.dumps(config, indent=2) + '\n')
    if profile in CONTEXT_MODS:
        # The early display otherwise creates the context before the changer can apply its hints.
        (game / FML_CONTEXT_CONFIG).write_text(FML_CONTEXT_SETTINGS)
    if options['locales']:
        (game / 'locale-files.json').write_text(json.dumps(packaged_locale_counts(args.candidate)) + '\n')
    (game / 'options.txt').write_text(OPTIONS.replace('maxFps:60\n', 'maxFps:260\n') if gameplay else OPTIONS)
    if options['pixels'] or options['allocation']:
        for directory in ('pixel-input', '.cbbg'):
            (game / directory).mkdir()
            for name, contents in pixel_cache_files().items():
                (game / directory / name).write_bytes(contents)
    if options['cache']:
        prepare_classic_cache(game, game, options['cache'])
    if options['shader']:
        for directory in ('shader-pack-input', 'resourcepacks/cbbg-test-broken-shader'):
            for name, content in OPENGL_BROKEN_SHADER.items():
                path = game / directory / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(content)


def launch_environment(display, mesa_gl3):
    environment = java_environment()
    environment.pop('WAYLAND_DISPLAY', None)
    environment.update(DISPLAY=display, XDG_SESSION_TYPE='x11', SDL_VIDEODRIVER='x11')
    if mesa_gl3:
        environment.pop('MESA_GLSL_VERSION_OVERRIDE', None)
        environment.update(LIBGL_ALWAYS_SOFTWARE='1', __GLX_VENDOR_LIBRARY_NAME='mesa',
                           MESA_GL_VERSION_OVERRIDE='3.0')
    return environment


def input_receipt(game, phase, prefix, identity, config_files, available, free_disk, options):
    receipt = {'schemaVersion': 1, 'identity': identity, 'scenario': prefix,
               'initialConfig': snapshot(game, config_files),
               'availableBytesBeforeLaunch': available, 'freeDiskBytesBeforeLaunch': free_disk,
               'passed': False}
    if phase == 'read':
        receipt['writerSha256'] = digest(game / 'restart-write.json')
    if options['pixels'] or options['allocation']:
        receipt['pixelInput'] = snapshot(game / 'pixel-input', pixel_cache_files())
    if options['cache']:
        receipt['cacheInput'] = snapshot(game / 'cache-input', classic_cache_input(options['cache']))
    if options['shader']:
        receipt['shaderInput'] = snapshot(game / 'shader-pack-input', OPENGL_BROKEN_SHADER)
    return receipt


def observe_run(game, log, phase, profile, gameplay, options, target_id):
    if gameplay:
        return observe_gameplay(game, log, gameplay, profile)
    if options['cache']:
        retain_classic_cache(game, game, options['cache'])
    return observe(game, log, phase, profile, target_id=target_id, **options)


def selected_target(catalog, args):
    target, = select_targets(catalog, getattr(args, 'target', TARGET))
    key = 'forgeSdk' if args.loader == 'forge' and target['id'] in MIXIN_BOOTSTRAPS else LOADERS[args.loader]
    if key not in target['dependencies']:
        raise ValueError(f"Unsupported loader for {target['id']}: {args.loader}")
    if target['id'] in GL2_TARGETS:
        unsupported = ('restart', 'restart_phase', 'gameplay', 'pixels', 'lifecycle', 'cache_lifecycle',
                       'cache_scenario', 'shader_recovery', 'allocation_fallback', 'notifications',
                       'locales', 'commands', 'resource_lifetime', 'mesa_gl3', 'measure_generation')
        profiles = target.get('compatibilityProfiles', {'none': ['opengl']})
        if args.compat not in profiles or any(getattr(args, flag, False) for flag in unsupported):
            raise ValueError(f"{target['id']} supports only the plain smoke scenario for {profiles}")
    return target


def run(args):
    target = selected_target(load_catalog(), args)
    profile, phase = args.compat, args.restart_phase
    gameplay = getattr(args, 'gameplay', None)
    options = observer_options(args, getattr(args, 'cache_scenario', None))
    verify_scenario_profile(profile, phase, gameplay, options)
    game, runtime = args.game_dir.resolve(), args.runtime.resolve()
    if game == runtime or runtime in game.parents or game in runtime.parents:
        raise ValueError('Use separate runtime and game directories')
    sources, hashes = selected_artifacts(target, args)
    width, height = scenario_viewport(options['pixels'] or options['allocation'])
    command, version_id, lock, java = prepare_launch(
        args, target, game, runtime, phase, profile, gameplay, options, width, height)
    identity = run_identity(args, version_id, lock, hashes, java, width, height, gameplay, options)
    available, free_disk = launch_capacity(game)
    prefix = options['cache'] or ('gameplay' if gameplay else scenario_name(
        phase, options['lifecycle'], options['pixels'], options['shader'], options['allocation'],
        options['notifications'], locales=options['locales'], commands=options['commands']))
    receipt_path = game / (prefix + '.json')
    log_path = game / (prefix + '-client.log')
    inputs_path = game / (prefix + '-inputs.json')
    pending = receipt_path.with_suffix('.json.tmp')
    if phase == 'read':
        verify_restart_seed(game, profile, identity, (receipt_path, log_path, inputs_path, pending))
    else:
        prepare_game(game, args, profile, gameplay, sources, options)
    if {path.name: digest(path) for path in (game / 'mods').iterdir()} != hashes:
        raise ValueError('Installed mod set differs from its verified inputs')

    environment = launch_environment(args.x_display, options['mesa_gl3'])
    config_files = smoke_config_files(profile)
    receipt = input_receipt(game, phase, prefix, identity, config_files, available, free_disk, options)
    record_client_run(game, command, environment, receipt, phase, profile, gameplay, options)


def record_client_run(game, command, environment, receipt, phase, profile, gameplay, options):
    prefix = receipt['scenario']
    receipt_path = game / (prefix + '.json')
    log_path = game / (prefix + '-client.log')
    inputs_path = game / (prefix + '-inputs.json')
    pending = receipt_path.with_suffix('.json.tmp')
    config_files = smoke_config_files(profile)
    files = [log_path.name, inputs_path.name]
    output = log_path.open('x')
    try:
        with output:
            files.extend(save_files(game, prefix + '-initial', config_files))
            with inputs_path.open('x') as stream:
                stream.write(json.dumps(receipt, indent=2) + '\n')
            result = subprocess.run(command, cwd=game, env=environment, stdout=output,
                                    stderr=subprocess.STDOUT, timeout=150, check=False)
        receipt['exitCode'] = result.returncode
        if result.returncode != 0:
            raise ValueError(f'Client exited with code {result.returncode}')
        log = log_path.read_text(errors='replace')
        receipt['result'], observed_files = observe_run(
            game, log, phase, profile, gameplay, options, receipt['identity']['target'])
        files.extend(observed_files)
        if profile == 'angelica':
            files.extend(angelica_libraries(game))
        if phase:
            shader_state(game, phase == 'write')
            receipt['savedState'] = snapshot(game, STATE_FILES)
            files.extend(save_files(game, prefix + '-state', STATE_FILES))
        receipt['passed'] = True
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        receipt['failure'] = str(error)
        raise
    finally:
        receipt['evidence'] = snapshot(game, [name for name in files if (game / name).is_file()])
        with pending.open('x') as stream:
            stream.write(json.dumps(receipt, indent=2) + '\n')
        pending.replace(receipt_path)
    print(receipt_path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--target', choices=TARGETS, default=TARGET)
    parser.add_argument('--loader', choices=LOADERS, required=True)
    parser.add_argument('--compat', default='none')
    scenario = parser.add_mutually_exclusive_group()
    scenario.add_argument('--restart-phase', choices=('write', 'read'))
    scenario.add_argument('--lifecycle', action='store_true')
    parser.add_argument('--resource-lifetime', action='store_true')
    parser.add_argument('--mesa-gl3', action='store_true')
    scenario.add_argument('--pixels', action='store_true')
    scenario.add_argument('--gameplay', choices=GAMEPLAY_VARIANTS)
    scenario.add_argument('--cache-scenario', choices=CLASSIC_CACHE_SCENARIOS)
    scenario.add_argument('--shader-recovery', action='store_true')
    scenario.add_argument('--allocation-fallback', action='store_true')
    scenario.add_argument('--notifications', action='store_true')
    scenario.add_argument('--locales', action='store_true')
    scenario.add_argument('--commands', action='store_true')
    parser.add_argument('--notification-channels', choices=NOTIFICATION_CHANNELS)
    parser.add_argument('--measure-generation', action='store_true')
    parser.add_argument('--dependency', action='append', default=[])
    for name in ('candidate', 'driver', 'runtime', 'installer', 'java', 'game-dir'):
        parser.add_argument('--' + name, type=Path, required=True)
    for name in ('candidate-sha256', 'driver-sha256', 'x-display'):
        parser.add_argument('--' + name, required=True)
    args = parser.parse_args()
    try:
        run(args)
    except (KeyError, OSError, ValueError, subprocess.SubprocessError) as error:
        parser.error(str(error))


if __name__ == '__main__':
    main()

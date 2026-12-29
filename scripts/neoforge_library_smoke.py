"""Run and verify the standalone NeoForge library in an installed client."""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
import shutil
import subprocess
from types import SimpleNamespace
from zipfile import ZipFile

import native_window_smoke
from forge_modern_smoke import disable_early_window
from candidate_manifest import client_candidate
from fabric_parity_runtime import source_dirty
from forge_parity_runtime import launch_capacity, source_head
import neoforge_smoke as launcher
from parity_evidence import checked_file, digest, read_json
from runtime_catalog import ROOT

GL3_SHADER = 'assets/minecraft/shaders/include/cbbg_dither.glsl'
SHADER = 'assets/cbbg/shaders/include/dither.glsl'
LIBRARY_JAR = 'cbbg-lib.jar'
CONSUMER_JAR = 'cbbg-library-consumer.jar'
CLIENT_LOG = 'client.log'


def candidate_inputs(path, target_id=launcher.TARGET):
    manifest, record, target = client_candidate(path, target_id)
    tests = record['client_tests']
    base = path.parent
    contract = read_json(checked_file(base, tests['contract']))
    runtime = read_json(checked_file(base, tests['runtime_lock']))
    lock = read_json(checked_file(base, tests['dependency_lock']))
    backends = target['backends']
    if (backends not in (['opengl'], ['opengl', 'vulkan'])
            or manifest.get('product') != 'lib' or target['loader'] != 'neoforge'
            or contract['scope'] != 'installed-library'
            or contract['target'] != target_id or contract['schemaVersion'] != 1
            or contract['profiles'] != {'none': {'backends': backends, 'dependencies': []}}
            or contract['additionalRuns'] != [] or lock['target'] != target_id or lock['schemaVersion'] != 1
            or runtime['scope'] != 'neoforge-installed-libraries'
            or runtime['profile'] != 'neoforge-' + target['dependencies']['loader']):
        raise ValueError('Candidate does not contain the standalone NeoForge library contract')
    artifact = record['artifact']
    driver = tests['drivers']['ordinary']
    library = checked_file(base, artifact)
    with ZipFile(library) as archive:
        shader_sha256 = sha256(archive.read(GL3_SHADER if target['renderer'] == 'gl3' else SHADER)).hexdigest()
    return SimpleNamespace(
        target=target, artifact=library, driver=checked_file(base, driver), runtime=runtime, shader_sha256=shader_sha256,
        identity={'target': target_id, 'release': manifest['release'], 'source_commit': manifest['commit'],
                  'manifest_sha256': digest(path), 'runner_sha256': digest(__file__),
                  'launcher_sha256': digest(launcher.__file__),
                  'window_launcher_sha256': digest(native_window_smoke.__file__),
                  'runtime_lock_sha256': tests['runtime_lock']['sha256'],
                  'dependency_lock_sha256': tests['dependency_lock']['sha256'],
                  'contract_sha256': tests['contract']['sha256'],
                  'candidate_sha256': artifact['sha256'], 'driver_sha256': driver['sha256']},
    )


def case_identity(inputs, backend):
    mods = {LIBRARY_JAR: inputs.identity['candidate_sha256'], CONSUMER_JAR: inputs.identity['driver_sha256']}
    return dict(inputs.identity, backend=backend, profile='none', mods=mods)


def observe(log, backend, shader_sha256, target_id=None):
    renderer = re.findall(r'Using graphics backend ([^,]+), using drivers: ([^\r\n]+)', log)
    if target_id in ('1.21.1-neoforge', '1.21.11-neoforge', '26.1.2-neoforge'):
        renderer = [('OpenGL', driver) for driver in re.findall(r'CBBG_LIBRARY_GL driver=([^\r\n]+)', log)]
    if target_id == '1.21.1-neoforge':
        standalone = all(f'Found mod file "{name}" [locator: {{mods folder locator at ' in log
                         for name in (LIBRARY_JAR, CONSUMER_JAR))
    else:
        standalone = (f'cbbg_lib (jar(mods/{LIBRARY_JAR}))' in log
                      and f'cbbg_neoforge_library_consumer (jar(mods/{CONSUMER_JAR}))' in log)
    marker = (f'CBBG_NEOFORGE_LIBRARY_OK backend={launcher.BACKENDS[backend]} algorithm=3 '
              f'gpuCases=33 shaderSha256={shader_sha256}')
    markers = re.findall(r'CBBG_NEOFORGE_LIBRARY_OK[^\r\n]*', log)
    if (len(renderer) != 1 or renderer[0][0] != launcher.BACKENDS[backend] or markers != [marker]
            or not standalone
            or re.search(r'^ - cbbg \(jar\(', log, re.M)):
        raise ValueError('Missing or mismatched standalone library, backend, CPU/GPU, or shader evidence')
    return {'graphics_driver': renderer[0][1], 'gpu_cases': 33, 'shader_sha256': shader_sha256}


def verify_case(inputs, results, backend):
    game = results / backend / 'none'
    if game.resolve() != game:
        raise ValueError('NeoForge library evidence directory must be inside the result bundle')
    receipt = game / 'result.json'
    row = read_json(receipt)
    expected = case_identity(inputs, backend)
    if row['identity'] != expected or type(row['exit_code']) is not int or row['exit_code'] != 0:
        raise ValueError('NeoForge library result differs from the candidate inputs or did not exit cleanly')
    if {path.name for path in (game / 'mods').iterdir()} != expected['mods'].keys():
        raise ValueError('NeoForge library installed mod set differs')
    for name, checksum in expected['mods'].items():
        checked_file(game, {'path': 'mods/' + name, 'sha256': checksum})
    log = checked_file(game, {'path': CLIENT_LOG, 'sha256': row['client_log_sha256']})
    observations = observe(log.read_text(encoding='utf-8', errors='replace'), backend, inputs.shader_sha256,
                           inputs.identity['target'])
    if row['observations'] != observations:
        raise ValueError('NeoForge library observations changed')
    return {'backend': backend, 'profile': 'none', 'receipt_sha256': digest(receipt), 'observations': observations}


def run_case(args, inputs):
    if source_head() != inputs.identity['source_commit'] or source_dirty(ROOT):
        raise ValueError('Run the standalone NeoForge library check from the clean candidate commit')
    game = args.results / args.backend / 'none'
    if game.resolve() != game or game.exists():
        raise ValueError('Choose a new NeoForge library result directory')
    game.parent.mkdir(parents=True, exist_ok=True)
    launch_capacity(game)
    if inputs.target['id'] in native_window_smoke.TARGETS:
        if not args.assets:
            args.assets = args.runtime / 'assets'
        command, java = native_window_smoke.command_for(args, inputs.target, inputs.runtime, game)
    else:
        command, java = launcher.launch_command(args, inputs, game)
    mods = game / 'mods'
    mods.mkdir(parents=True)
    identity = case_identity(inputs, args.backend)
    for archive, name in ((inputs.artifact, LIBRARY_JAR), (inputs.driver, CONSUMER_JAR)):
        shutil.copyfile(archive, mods / name)
        checked_file(game, {'path': 'mods/' + name, 'sha256': identity['mods'][name]})
    (game / 'options.txt').write_text('onboardAccessibility:false\nenableVsync:false\nmaxFps:60\nlang:en_us\n',
                                      encoding='utf-8')
    if disable_early_window(inputs, args.backend, bool(args.wayland_display)):
        (game / 'config').mkdir()
        (game / 'config/fml.toml').write_text('earlyWindowControl = false\n', encoding='utf-8')
    env = native_window_smoke.launch_environment(args)
    exit_code = launcher.run_client(game, command, env, CLIENT_LOG)
    log = game / CLIENT_LOG
    observations = observe(log.read_text(encoding='utf-8', errors='replace'), args.backend, inputs.shader_sha256,
                           inputs.identity['target'])
    row = {'identity': identity, 'exit_code': exit_code, 'java': java, 'client_log_sha256': digest(log),
           'observations': observations}
    temporary = game / 'result.tmp'
    temporary.write_text(json.dumps(row, indent=2) + '\n', encoding='utf-8')
    temporary.replace(game / 'result.json')
    return verify_case(inputs, args.results, args.backend)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--candidate', type=Path, required=True)
    parser.add_argument('--target', default=launcher.TARGET)
    parser.add_argument('--results', type=Path, required=True)
    commands = parser.add_subparsers(dest='command', required=True)
    run = commands.add_parser('run')
    for name in ('runtime', 'installer', 'java', 'xdg-runtime-dir'):
        run.add_argument('--' + name, type=Path, required=True)
    run.add_argument('--assets', type=Path)
    display = run.add_mutually_exclusive_group(required=True)
    display.add_argument('--wayland-display')
    display.add_argument('--x-display')
    run.add_argument('--backend', choices=launcher.BACKENDS, required=True)
    commands.add_parser('verify')
    args = parser.parse_args()
    try:
        args.results = args.results.resolve()
        inputs = candidate_inputs(args.candidate, args.target)
        if args.command == 'run':
            report = run_case(args, inputs)
        else:
            cases = [verify_case(inputs, args.results, backend) for backend in inputs.target['backends']]
            report = dict(inputs.identity, smokeComplete=True, releaseAcceptance=False, runs=cases)
        print(json.dumps(report, indent=2))
    except (KeyError, OSError, ValueError, subprocess.SubprocessError) as error:
        parser.error(str(error))


if __name__ == '__main__':
    main()

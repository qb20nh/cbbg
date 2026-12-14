"""Check saved Fabric run files against the expected source, jars and locks."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import zipfile

from fabric_classic_scenarios import (CLASSIC_LOCALES, CLASSIC_MODE_RESTART, CLASSIC_RESTART_FILES,
                                      classic_result, packaged_locale_counts, validate_classic_choice,
                                      vulkan_probe_agent)
from fabric_dependency_lock import verify_dependencies, verify_gametest_api
from fabric_legacy_scenarios import LEGACY_EVIDENCE, legacy_result, legacy_scenarios
from fabric_parity_runtime import restart_state, validate_restart_choice, verify_external_library
from fabric_scenario_evidence import graphics_identity, validate_scenarios, validate_shutdown, validate_startup
from parity_evidence import EvidenceError, checked_file, digest, read_json
from runtime_catalog import load_catalog, loader_profile, select_targets, uses_classic_fabric_driver


def _verify_run_identity(report, target, source_commit):
    if ('failure' in report or type(report.get('exitCode')) is not int
            or report['exitCode'] != 0):
        raise EvidenceError('Client run failed')
    if report.get('sourceDirty') is not False or report.get('sourceHead') != source_commit:
        raise EvidenceError('Run source differs from expected clean commit')
    if report.get('target') != target['id'] or report.get('renderer') != target['renderer']:
        raise EvidenceError('Run target or renderer differs')
    profile = report['profile']
    backend = report['backendRequested']
    if backend not in target['compatibilityProfiles'].get(profile, []):
        raise EvidenceError('Unexpected compatibility profile or backend')
    if report.get('loaderProfile') != loader_profile(target):
        raise EvidenceError('Run loader profile differs')
    return profile, backend


def _verify_run_inputs(report, target, catalog_path, runtime_lock_path, dependency_lock_path, restart_phase):
    for key, path in [('catalogSha256', catalog_path), ('runtimeLockSha256', runtime_lock_path),
                      ('dependencyLockSha256', dependency_lock_path)]:
        if report.get(key) != digest(path):
            raise EvidenceError('Run input differs: ' + key)
    if target.get('loader') == 'quilt' and read_json(runtime_lock_path).get('profile') != loader_profile(target):
        raise EvidenceError('Quilt runtime lock profile differs')
    catalog_target = select_targets(read_json(catalog_path), target['id'])[0]
    if catalog_target != target:
        raise EvidenceError('Target differs from recorded catalog')

    if report.get('restartPhase') != restart_phase or report.get('requestedDsaMode') is not None:
        raise EvidenceError('Use the dedicated validator for restart or benchmark runs')


def _verify_installed_jars(report, game, target, profile, candidate_sha256, driver_sha256, lock_path):
    artifacts = report['artifacts']
    if (artifacts.get('candidate.jar') != candidate_sha256
            or artifacts.get('driver.jar') != driver_sha256):
        raise EvidenceError('Candidate or test driver differs')
    installed = {}
    for name, checksum in artifacts.items():
        if Path(name).name != name or not name.endswith('.jar'):
            raise EvidenceError('Invalid installed artifact name')
        installed[name] = checked_file(game, {'path': 'mods/' + name, 'sha256': checksum})
    if {p.name for p in (game / 'mods').iterdir()} != set(installed):
        raise EvidenceError('Installed mod inventory differs')
    lock = read_json(lock_path)
    dependencies = {name[:-4]: path for name, path in installed.items()
                    if name not in ('candidate.jar', 'driver.jar', 'fabric-gametest-api.jar', 'external-library.jar')}
    if 'external-library.jar' in installed:
        verify_external_library(installed['candidate.jar'], installed['external-library.jar'])
    verify_dependencies(target, profile, dependencies, lock)
    return installed, lock


def _expected_run_scenarios(report, target, installed, lock, profile, backend, classic):
    with zipfile.ZipFile(installed['driver.jar']) as jar:
        metadata = json.loads(jar.read('fabric.mod.json'))
    legacy = target.get('loader') == 'legacy-fabric'
    if classic or legacy:
        if (report.get('startupMode') is not None or report.get('gametestApiVersion') is not None
                or report.get('dependencyMinimumTest') is not False
                or {'fabric-gametest-api.jar', 'external-library.jar'} & installed.keys()):
            raise EvidenceError('Unexpected GameTest or external library fixtures in packaged smoke run')
        if legacy:
            if 'classicScenario' in report:
                raise EvidenceError('Unexpected classic scenario in Legacy Fabric run')
            expected = legacy_scenarios(metadata)
        else:
            scenario = report.get('classicScenario')
            validate_classic_choice(metadata, scenario, profile, backend)
            expected = [scenario]
    else:
        if 'fabric-gametest-api.jar' not in installed:
            raise EvidenceError('Missing gametest API')
        verify_gametest_api(target, installed['fabric-gametest-api.jar'], lock)
        if metadata.get('id') not in ('cbbg-renderer-test', 'cbbg-library-test') or 'classicScenario' in report:
            raise EvidenceError('Unexpected test driver')
        expected = metadata['entrypoints']['fabric-client-gametest']
    expected_hash = hashlib.sha256(json.dumps(expected, separators=(',', ':')).encode()).hexdigest()
    if report.get('scenarioSha256') != expected_hash:
        raise EvidenceError('Scenario contract differs from test driver')

    return expected


def _verify_classic_fixtures(report, directory, paths, installed, scenario):
    if report.get('initialConfigSha256') != report['evidence'][directory + '/initial-cbbg.json']:
        raise EvidenceError('Classic initial config hash differs')
    if (scenario == CLASSIC_LOCALES and read_json(paths[directory + '/locale-files.json'])
            != packaged_locale_counts(installed['candidate.jar'])):
        raise EvidenceError('Classic locale inventory differs from the candidate')
    probe_agent = vulkan_probe_agent(scenario)
    if probe_agent:
        with zipfile.ZipFile(installed['driver.jar']) as driver:
            if paths[directory + '/' + probe_agent].read_bytes() != driver.read(probe_agent):
                raise EvidenceError('Vulkan probe agent differs from the locked test driver')


def _verify_saved_evidence(report, game, installed, target, profile, backend, expected, classic, restart_phase):
    evidence = report['evidence']
    log_name = restart_phase + '-launch.log' if restart_phase else 'launch.log'
    directory = 'evidence-' + restart_phase if restart_phase else 'evidence'
    trace_name = directory + '/scenarios.tsv'
    context_name = directory + '/graphics-context.json'
    legacy = target.get('loader') == 'legacy-fabric'
    if legacy:
        required = {log_name, *(directory + '/' + name for name in LEGACY_EVIDENCE)}
    elif classic:
        required = {log_name, directory + '/initial-cbbg.json', directory + '/initial-options.txt'}
    else:
        required = {log_name, trace_name, context_name}
    if not required <= evidence.keys():
        raise EvidenceError('Missing log, scenario trace or graphics context')
    actual_files = {log_name} | {
        p.relative_to(game).as_posix() for p in (game / directory).rglob('*') if p.is_file()}
    if set(evidence) != actual_files:
        raise EvidenceError('Saved result inventory differs')
    paths = {name: checked_file(game, {'path': name, 'sha256': checksum})
             for name, checksum in evidence.items()}
    log = paths[log_name].read_text()
    if legacy:
        if report.get('initialConfigSha256') != evidence[directory + '/' + LEGACY_EVIDENCE[0]]:
            raise EvidenceError('Legacy Fabric initial config differs from saved evidence')
        results, graphics = legacy_result(
            game / directory, log, report['exitCode'], report['java'], profile=profile,
            expected=expected)
    elif classic:
        scenario = expected[0]
        _verify_classic_fixtures(report, directory, paths, installed, scenario)
        results, graphics = classic_result(scenario, profile, backend, log, game / directory,
                                           report['exitCode'], restart_phase)
    else:
        results = validate_scenarios(expected, paths[trace_name].read_text(),
                                     log, report['exitCode'], backend)
        validate_shutdown(expected, game / directory / 'shutdown.json')
        validate_startup(expected, report.get('startupMode'), game / directory, game / '.cbbg', log, backend, target['id'])
        graphics = graphics_identity(log, backend)
        context = read_json(paths[context_name])
        if context.get('backend') != backend:
            raise EvidenceError('Graphics context backend differs')
        graphics.update(context=context, contextProfile=context.get('profile'))
    return results, graphics, len(paths)


def _verify_run(receipt_path, target, *, source_commit, candidate_sha256,
                driver_sha256, catalog_path, runtime_lock_path, dependency_lock_path,
                restart_phase=None):
    if target.get('loader') not in ('fabric', 'legacy-fabric', 'quilt'):
        raise EvidenceError('Run validation requires a Fabric, Legacy Fabric or Quilt target')
    if target['loader'] == 'legacy-fabric' and restart_phase is not None:
        raise EvidenceError('Legacy Fabric presentation runs use a fresh client')
    receipt_path = Path(receipt_path)
    game = receipt_path.parent.resolve()
    report = read_json(receipt_path)
    profile, backend = _verify_run_identity(report, target, source_commit)
    _verify_run_inputs(report, target, catalog_path, runtime_lock_path, dependency_lock_path, restart_phase)
    installed, lock = _verify_installed_jars(
        report, game, target, profile, candidate_sha256, driver_sha256, dependency_lock_path)
    classic = uses_classic_fabric_driver(target)
    expected = _expected_run_scenarios(report, target, installed, lock, profile, backend, classic)
    results, graphics, evidence_files = _verify_saved_evidence(
        report, game, installed, target, profile, backend, expected, classic, restart_phase)
    if report.get('scenarios') != results:
        raise EvidenceError('Scenario summary differs from saved evidence')
    if report.get('graphics') != graphics:
        raise EvidenceError('Graphics summary differs from saved files')
    return {'target': target['id'], 'profile': profile, 'backend': backend,
            **({'rendererProvider': graphics['provider']} if classic else {}),
            'startupMode': report.get('startupMode'),
            'source_commit': source_commit, 'receipt_sha256': digest(receipt_path),
            'externalLibrary': 'external-library.jar' in installed,
            'scenarios': expected, 'evidence_files': evidence_files, 'releaseAcceptance': False}


def verify_run(receipt_path, target, **inputs):
    return _verify_run(receipt_path, target, **inputs)


def verify_classic_restart_snapshots(prepare, verified, before, after, scenario='iris'):
    prepared = prepare['evidence']
    reopened = verified['evidence']
    for name in CLASSIC_RESTART_FILES.values():
        expected = prepared.get('evidence-prepare/prepared-' + name)
        if not expected or expected != reopened.get('evidence-verify/initial-' + name):
            raise EvidenceError('Classic restart input snapshot differs: ' + name)
    settings = {'config/cbbg.json': 'cbbg.json'}
    mutable = 'config/cbbg.json' if scenario == CLASSIC_MODE_RESTART else 'config/iris.properties'
    if scenario == 'iris':
        settings['config/iris.properties'] = 'iris.properties'
    for path, name in settings.items():
        if (path not in before or before[path] != prepared.get('evidence-prepare/final-' + name)
                or before[path] != reopened.get('evidence-verify/initial-' + name)
                or after[path] != reopened.get('evidence-verify/final-' + name)):
            raise EvidenceError('Classic restart settings snapshot differs: ' + path)
    if any(after[path] != checksum for path, checksum in before.items() if path != mutable):
        raise EvidenceError('Classic restart changed a required persisted file')


def _verify_restart_state(game, prepare, verified):
    before = prepare.get('persistedState')
    after = verified.get('persistedState')
    if (not isinstance(before, dict) or not before or not isinstance(after, dict)
            or before.keys() != after.keys() or verified.get('inputState') != before
            or any(not isinstance(value, str) or not re.fullmatch('[0-9a-f]{64}', value)
                   for value in before.values())):
        raise EvidenceError('Restart input state differs from prepare result')
    for name, checksum in after.items():
        checked_file(game, {'path': name, 'sha256': checksum})
    scenario = verified.get('classicScenario')
    if restart_state(game, scenario) != after:
        raise EvidenceError('Restart saved state inventory differs')
    return before, after, scenario


def verify_restart(receipt_path, target, *, control_receipt_path, **inputs):
    receipt_path = Path(receipt_path)
    if receipt_path.name != 'verify-probe.json':
        raise EvidenceError('Restart validation requires the verify receipt')
    control_receipt_path = Path(control_receipt_path)
    if control_receipt_path.name != 'control-probe.json':
        raise EvidenceError('Restart validation requires the control receipt')
    game = receipt_path.parent.resolve()
    prepare_path = game / 'prepare-probe.json'
    prepare = read_json(prepare_path)
    verified = read_json(receipt_path)
    control = read_json(control_receipt_path)
    first = _verify_run(prepare_path, target, restart_phase='prepare', **inputs)
    second = _verify_run(receipt_path, target, restart_phase='verify', **inputs)
    control_result = _verify_run(control_receipt_path, target, restart_phase='control', **inputs)
    validate_restart_choice(second['backend'], second['scenarios'], second['profile'])
    if verified.get('prepareReceiptSha256') != digest(prepare_path):
        raise EvidenceError('Prepare receipt changed')
    for key in ('target', 'profile', 'backendRequested', 'loaderProfile', 'java', 'host',
                'catalogSha256', 'runtimeLockSha256', 'dependencyLockSha256',
                'sourceHead', 'sourceDirty', 'artifacts', 'scenarioSha256'):
        if key not in prepare or prepare[key] != verified.get(key):
            raise EvidenceError('Restart identity differs: ' + key)
        if prepare[key] != control.get(key):
            raise EvidenceError('Restart control identity differs: ' + key)
    before, after, scenario = _verify_restart_state(game, prepare, verified)
    if uses_classic_fabric_driver(target):
        verify_classic_restart_snapshots(prepare, verified, before, after, scenario)
    second.update(prepare_receipt_sha256=first['receipt_sha256'],
                  control_receipt_sha256=control_result['receipt_sha256'], restart=True,
                  evidence_files=(first['evidence_files'] + second['evidence_files']
                                  + control_result['evidence_files']))
    return second


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--receipt', type=Path, required=True)
    parser.add_argument('--restart', action='store_true', help='Validate a prepare/verify pair')
    parser.add_argument('--control-receipt', type=Path,
                        help='Explicit control-phase receipt required with --restart')
    parser.add_argument('--target', required=True)
    parser.add_argument('--source-commit', required=True)
    parser.add_argument('--candidate-sha256', required=True)
    parser.add_argument('--driver-sha256', required=True)
    for name in ('catalog', 'runtime-lock', 'dependency-lock'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        target = select_targets(load_catalog(args.catalog), args.target)[0]
        if args.restart and args.control_receipt is None:
            parser.error('--restart requires --control-receipt')
        if not args.restart and args.control_receipt is not None:
            parser.error('--control-receipt requires --restart')
        verifier = verify_restart if args.restart else verify_run
        extra = {'control_receipt_path': args.control_receipt} if args.restart else {}
        result = verifier(args.receipt, target, source_commit=args.source_commit,
                            candidate_sha256=args.candidate_sha256,
                            driver_sha256=args.driver_sha256, catalog_path=args.catalog,
                            runtime_lock_path=args.runtime_lock,
                            dependency_lock_path=args.dependency_lock, **extra)
    except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile) as error:
        parser.error(str(error))
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()

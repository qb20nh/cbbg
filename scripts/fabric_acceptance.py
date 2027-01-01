"""Select required Fabric runs and validate their saved results."""

import argparse
import json
from pathlib import Path
import re
import zipfile

from fabric_classic_scenarios import classic_scenarios
from fabric_legacy_scenarios import legacy_scenarios
from fabric_run_evidence import verify_run, verify_restart
from fabric_scenario_evidence import STARTUP_DRIVER
from candidate_manifest import client_candidate
from parity_evidence import EvidenceError, checked_file, digest, read_json, unique_by
from runtime_catalog import load_catalog, select_targets, uses_classic_fabric_driver
from fabric_test_cache import reuse_arguments

ROOT = Path(__file__).resolve().parents[1]


def required_runs(target, contract, root=ROOT, metadata_path=None):
    if contract.get('schemaVersion') != 1 or contract.get('target') != target['id']:
        raise EvidenceError('Scenario contract target or version differs')
    if metadata_path is None:
        metadata_path = (root / contract['ordinaryMetadata']).resolve()
        if root.resolve() not in metadata_path.parents:
            raise EvidenceError('Ordinary metadata is outside the repository')
    metadata = read_json(metadata_path)
    classic = uses_classic_fabric_driver(target)
    profiles, ordinary_suite, supported_scenarios = _ordinary_plan(target, contract, metadata, classic)
    suites = [ordinary_suite, *_additional_suites(contract['additionalRuns'], profiles, classic)]
    names = set()
    runs = []
    for suite in suites:
        name = suite['suite']
        if not isinstance(name, str) or not name or name in names:
            raise EvidenceError('Invalid or duplicate suite name')
        names.add(name)
        runs.extend(_suite_runs(suite, profiles, ordinary_suite['backends'], supported_scenarios))
    return runs


def _ordinary_plan(target, contract, metadata, classic):
    library = contract.get('product') == 'lib'
    if target.get('loader') == 'legacy-fabric':
        if library or contract['additionalRuns']:
            raise EvidenceError('Legacy Fabric acceptance requires its ordinary mod presentation contract')
        ordinary, supported_scenarios = legacy_scenarios(metadata), None
    else:
        ordinary, supported_scenarios = _ordinary_scenarios(metadata, library, classic)
    profiles = target['compatibilityProfiles']
    if library:
        if contract.get('ordinaryProfiles') != ['none']:
            raise EvidenceError('Library acceptance requires the independent consumer profile')
        profiles = {'none': target['backends']}
    available_backends = (list(dict.fromkeys(backend for supported in profiles.values()
                                            for backend in supported)) if classic else target['backends'])
    ordinary_suite = {'suite': 'ordinary', 'profiles': list(profiles),
                      'backends': available_backends, 'restart': False, 'entrypoints': ordinary}
    return profiles, ordinary_suite, supported_scenarios


def _ordinary_scenarios(metadata, library, classic):
    if classic:
        if library:
            raise EvidenceError('Unexpected classic test driver metadata')
        return ['world'], classic_scenarios(metadata)
    if metadata.get('id') != ('cbbg-library-test' if library else 'cbbg-renderer-test'):
        raise EvidenceError('Unexpected ordinary test metadata')
    return metadata['entrypoints']['fabric-client-gametest'], None


def _additional_suites(additions, profiles, classic):
    for extra in additions:
        suite = dict(extra)
        if ('profiles' in suite) == ('requiresMod' in suite):
            raise EvidenceError('Each extra suite needs profiles or a required mod')
        if 'requiresMod' in suite:
            suite['profiles'] = [profile for profile in profiles
                                 if suite['requiresMod'] in profile.split('+')]
        if not classic:
            suite['entrypoints'] = ['com.qb20nh.cbbg.gametest.' + name for name in suite['entrypoints']]
        yield suite


def _suite_startup_mode(suite, supported_scenarios):
    name = suite['suite']
    scenarios = suite['entrypoints']
    if (not isinstance(scenarios, list) or not scenarios
            or any(not isinstance(value, str) or not value for value in scenarios)
            or len(scenarios) != len(set(scenarios))):
        raise EvidenceError('Invalid suite entrypoints: ' + name)
    if supported_scenarios is not None and (len(scenarios) != 1 or scenarios[0] not in supported_scenarios):
        raise EvidenceError('Classic suite requires one supported scenario: ' + name)
    startup_mode = suite.get('startupMode')
    if STARTUP_DRIVER in scenarios:
        if (scenarios != [STARTUP_DRIVER]
                or startup_mode not in ('cold', 'warm', 'damaged', 'seed-mismatch')
                or suite['restart']):
            raise EvidenceError('Invalid startup suite: ' + name)
    elif startup_mode is not None:
        raise EvidenceError('Invalid startup suite: ' + name)
    return startup_mode


def _valid_selection(selected, available):
    return (isinstance(selected, list) and selected and len(selected) == len(set(selected))
            and set(selected) <= available)


def _suite_runs(suite, profiles, available_backends, supported_scenarios):
    startup_mode = _suite_startup_mode(suite, supported_scenarios)
    selected = suite['profiles']
    backends = suite['backends']
    name = suite['suite']
    if (not _valid_selection(selected, profiles.keys())
            or not _valid_selection(backends, set(available_backends))
            or type(suite['restart']) is not bool):
        raise EvidenceError('Invalid suite selection: ' + name)
    runs = [{'suite': name, 'profile': profile, 'backend': backend,
             'restart': suite['restart'], 'entrypoints': suite['entrypoints'],
             'startupMode': startup_mode,
             **({'externalLibrary': True} if suite.get('externalLibrary') else {})}
            for profile in selected for backend in backends if backend in profiles[profile]]
    if not runs:
        raise EvidenceError('Suite has no applicable configurations: ' + name)
    return runs


def _reserve_receipt(base, reference, paths):
    receipt = checked_file(base, reference)
    if receipt in paths:
        raise EvidenceError('Receipt reused for different required runs')
    paths.add(receipt)
    return receipt


def _control_receipt_argument(base, row, restart, paths):
    if restart:
        if 'control_receipt' not in row:
            raise EvidenceError('Restart result requires an explicit control receipt')
        return {'control_receipt_path': _reserve_receipt(base, row['control_receipt'], paths)}
    if 'control_receipt' in row:
        raise EvidenceError('Ordinary result cannot include a control receipt')
    return {}


def _verify_required_configuration(result, cell, requirement):
    if (result['profile'] != cell[1] or result['backend'] != cell[2]
            or result['scenarios'] != requirement['entrypoints']
            or result.get('startupMode') != requirement['startupMode']):
        raise EvidenceError('Saved run differs from required configuration: ' + str(cell))
    if result.get('externalLibrary', False) != requirement.get('externalLibrary', False):
        raise EvidenceError('Separate library installation differs from the required configuration')


def _reviewed_inputs(row, cell, reviewed_drivers):
    if reviewed_drivers is None:
        return {}
    if 'reuse' in row:
        raise EvidenceError('Cannot chain prior receipt reuse')
    tested = reviewed_drivers.get('/'.join(cell))
    if not tested:
        return {}
    return dict(driver_sha256=tested['driver'], source_commit=tested['source'])


def verify_results(index_path, target, contract_path, driver_hashes, *, metadata_path=None,
                   driver_paths=None, test_dependencies=None, acceptance_inputs=None, reviewed_drivers=None, **inputs):
    index_path = Path(index_path)
    required = required_runs(target, read_json(contract_path), metadata_path=metadata_path)
    def key(run):
        return run['suite'], run['profile'], run['backend']

    expected = unique_by(required, key, 'required run')
    supplied = unique_by(read_json(index_path), key, 'run result')
    if supplied.keys() != expected.keys():
        raise EvidenceError('Run coverage differs; missing=' + str(sorted(expected.keys() - supplied.keys()))
                            + '; unexpected=' + str(sorted(supplied.keys() - expected.keys())))
    suites = {run['suite'] for run in required}
    if (driver_hashes.keys() != suites or any(
            not isinstance(value, str) or not re.fullmatch('[0-9a-f]{64}', value)
            for value in driver_hashes.values())):
        raise EvidenceError('Expected driver hashes must cover every required suite')
    results = []
    paths = set()
    for cell, requirement in expected.items():
        row = supplied[cell]
        receipt = _reserve_receipt(index_path.parent, row['receipt'], paths)
        verifier = verify_restart if requirement['restart'] else verify_run
        extra = _control_receipt_argument(index_path.parent, row, requirement['restart'], paths)
        run_inputs = dict(inputs, driver_sha256=driver_hashes[cell[0]])
        run_inputs.update(_reviewed_inputs(row, cell, reviewed_drivers))
        if 'reuse' in row:
            if driver_paths is None or test_dependencies is None or acceptance_inputs is None:
                raise EvidenceError('Cached results require current test dependencies and execution inputs')
            run_inputs.update(reuse_arguments(row, receipt, target,
                current_driver=driver_paths[cell[0]], dependencies=test_dependencies,
                current_inputs=acceptance_inputs, base=index_path.parent))
        result = verifier(receipt, target, **extra, **run_inputs)
        _verify_required_configuration(result, cell, requirement)
        results.append(dict(result, suite=cell[0]))
    if metadata_path is None:
        metadata_path = ROOT / read_json(contract_path)['ordinaryMetadata']
    return {'target': target['id'], 'source_commit': inputs['source_commit'],
            'candidate_sha256': inputs['candidate_sha256'], 'drivers': driver_hashes,
            'contract_sha256': digest(contract_path), 'ordinary_metadata_sha256': digest(metadata_path),
            'index_sha256': digest(index_path), 'runs': results, 'releaseAcceptance': False}


def verify_candidate_results(manifest_path, target_id, index_path, *, reviewed_drivers=None):
    manifest_path = Path(manifest_path)
    manifest, target, specification = client_candidate(manifest_path, target_id)
    base = manifest_path.parent
    tests = target['client_tests']
    files = {kind: checked_file(base, tests[kind]) for kind in
             ('catalog', 'contract', 'ordinary_metadata', 'runtime_lock', 'dependency_lock')}
    for suite, reference in tests['drivers'].items():
        checked_file(base, reference)
    dependencies = read_json(checked_file(base, tests['test_dependencies'])) if 'test_dependencies' in tests else None
    result = verify_results(index_path, specification, files['contract'],
                            {suite: reference['sha256'] for suite, reference in tests['drivers'].items()},
                            metadata_path=files['ordinary_metadata'], reviewed_drivers=reviewed_drivers,
                            driver_paths={suite: checked_file(base, reference) for suite, reference in tests['drivers'].items()},
                            test_dependencies=dependencies,
                            acceptance_inputs=Path(index_path).parent.parent / 'inputs.json', source_commit=manifest['commit'],
                            candidate_sha256=target['artifact']['sha256'], catalog_path=files['catalog'],
                            runtime_lock_path=files['runtime_lock'], dependency_lock_path=files['dependency_lock'])
    result.update(manifest_sha256=digest(manifest_path), release=manifest['release'])
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--target', default='26.3-fabric')
    parser.add_argument('--contract', type=Path)
    parser.add_argument('--candidate', type=Path, help='Use the candidate manifest for all expected inputs')
    parser.add_argument('--results', type=Path, help='Index of saved run receipts to validate')
    parser.add_argument('--drivers', type=Path, help='Expected SHA-256 by suite name')
    parser.add_argument('--source-commit')
    parser.add_argument('--candidate-sha256')
    parser.add_argument('--catalog', type=Path, default=ROOT / 'targets.json')
    parser.add_argument('--runtime-lock', type=Path)
    parser.add_argument('--dependency-lock', type=Path)
    args = parser.parse_args()
    try:
        if args.candidate:
            if not args.results:
                parser.error('Candidate validation requires a result index')
            if any(value is not None for value in (args.contract, args.drivers, args.source_commit,
                    args.candidate_sha256, args.runtime_lock, args.dependency_lock)):
                parser.error('Candidate validation takes its expected inputs from the manifest')
            print(json.dumps(verify_candidate_results(args.candidate, args.target, args.results), indent=2))
            return
        if not args.contract:
            parser.error('Run selection requires a contract')
        target = select_targets(load_catalog(args.catalog), args.target)[0]
        if args.results:
            if any(value is None for value in (args.drivers, args.source_commit,
                    args.candidate_sha256, args.runtime_lock, args.dependency_lock)):
                parser.error('Result validation requires drivers, source commit, candidate hash and both locks')
            result = verify_results(args.results, target, args.contract, read_json(args.drivers),
                                    source_commit=args.source_commit, candidate_sha256=args.candidate_sha256,
                                    catalog_path=args.catalog, runtime_lock_path=args.runtime_lock,
                                    dependency_lock_path=args.dependency_lock)
        else:
            result = {'target': target['id'], 'runs': required_runs(target, read_json(args.contract)),
                      'releaseAcceptance': False}
    except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile) as error:
        parser.error(str(error))
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()

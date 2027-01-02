"""Verify installed client evidence before proposing extra Minecraft labels for review."""

import argparse
import json
from pathlib import Path
import re
import tempfile

from compatibility_ranges import artifact_requirements, probe_catalog, target_artifact
from fabric_acceptance import required_runs
from fabric_run_evidence import verify_run
from parity_evidence import digest, read_json
from runtime_catalog import ROOT, load_catalog, loader_profile, select_targets

WORLD_PIXELS = 'com.qb20nh.cbbg.gametest.ReleaseWorldPixelsGameTest'
PIXEL_TESTS = {WORLD_PIXELS, 'com.qb20nh.cbbg.gametest.ReleasePixelGameTest',
               'com.qb20nh.cbbg.gametest.ReleaseDitherGameTest'}


def check_trial(game, target, scan, receipt, checksum):
    if (target.get('implemented') is not False or not target.get('probeOf')
            or scan['sha256'] != checksum or scan['pinnedIssues'] or not scan['admittedPairs']):
        raise ValueError('The exact JAR and pinned dependencies must pass the extra version scan')
    if (receipt.get('dependencyMinimumTest') is not False or 'dependencyOverridesSha256' in receipt
            or (game / 'config/fabric_loader_dependencies.json').exists()
            or receipt['profile'] != 'none' or receipt['backendRequested'] not in target['backends']):
        raise ValueError('Use an unmodified installation without optional mods or dependency overrides')


def verified_version(artifact, target, scan):
    product = artifact_requirements(artifact.read_bytes())
    version, _, owner = product['version'].partition('+mc')
    if (not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z][A-Za-z0-9.-]*\.[1-9][0-9]*)?', version)
            or owner != target['artifactOf'] or artifact.name != 'cbbg-' + product['version'] + '.jar'
            or product['version'] != scan['version'] or product['sha256'] != scan['sha256']):
        raise ValueError('JAR, artifact owner or release differs from the compatibility scan')
    return version


def compatibility_runs(reference, backend):
    contract = read_json(ROOT / 'runtime-locks' / (reference['id'] + '-scenarios.json'))
    runs = {run['suite']: run['entrypoints'] for run in required_runs(reference, contract)
            if run['profile'] == 'none' and run['backend'] == backend and not run['restart']
            and not run['startupMode'] and not run.get('externalLibrary')}
    ordinary = runs.get('ordinary', [])
    # The GL2 world driver checks a flat patch on both sides of the demo divider.
    gl2_world = reference['renderer'] == 'gl2' and reference['minecraft'] == '1.16.5' and ordinary == ['world']
    if gl2_world or 'legacy-presentation' in ordinary or PIXEL_TESTS.intersection(ordinary):
        return ordinary, None
    if runs.get('opengl-pixels') == ['opengl-pixels']:
        return ordinary, runs['opengl-pixels']
    if runs.get('world-pixels') == [WORLD_PIXELS]:
        return ordinary, runs['world-pixels']
    raise ValueError('No pixel-level dithering test for this target and backend')


def verify_world_pixels(evidence):
    for mode in ('enabled', 'demo'):
        comparison = read_json(evidence / 'world-pixels' / mode / 'comparison.json')
        changed = comparison.get('changedChannels')
        mismatches = comparison.get('mismatchedChannels')
        if type(changed) is not int or changed <= 0 or type(mismatches) is not int or mismatches != 0:
            raise ValueError('World pixels did not match the dithering reference: ' + mode)


def verify_pixels(case, expected, backend, verify):
    if expected is None:
        return None
    if not case.get('pixel_receipt') or not case.get('pixel_driver'):
        raise ValueError('Supply pixel_receipt and pixel_driver for ' + ', '.join(expected))
    result = verify(case['pixel_receipt'], case['pixel_driver'])
    if (result['backend'] != backend or result['externalLibrary'] or result.get('startupMode')
            or result['scenarios'] != expected):
        raise ValueError('Use the matching packaged pixel test on the same backend')
    if expected == [WORLD_PIXELS]:
        verify_world_pixels(Path(case['pixel_receipt']).parent / 'evidence')
    return result['receipt_sha256']


def verify_trial(case, report, catalog_path, origin, jars):
    catalog = load_catalog(catalog_path)
    supported = load_catalog()
    if catalog != probe_catalog(supported, report['targets']):
        raise ValueError('Probe catalog differs from the scanned targets')
    target, = select_targets(catalog, case['target'])
    name = target['id']
    if target['loader'] not in ('fabric', 'quilt', 'legacy-fabric'):
        raise ValueError('This evidence reader requires a packaged Fabric-family client run')
    artifact = target_artifact(jars, target)
    scan = report['probes'][name]
    version = verified_version(artifact, target, scan)
    checksum = scan['sha256']
    runtime = Path(case['runtime_lock'])
    if read_json(runtime)['profile'] != loader_profile(target):
        raise ValueError('Wrong game or loader profile')

    def verify(path, driver):
        receipt = Path(path)
        check_trial(receipt.parent, target, scan, read_json(receipt), checksum)
        return verify_run(receipt, target, source_commit=origin, candidate_sha256=checksum,
                          driver_sha256=digest(Path(driver)), catalog_path=catalog_path,
                          runtime_lock_path=runtime, dependency_lock_path=Path(case['dependency_lock']))

    result = verify(case['receipt'], case['driver'])
    reference, = select_targets(supported, target['probeOf'])
    ordinary, expected_pixels = compatibility_runs(reference, result['backend'])
    if (not ordinary or result['scenarios'] != ordinary or result['externalLibrary'] or result['startupMode']):
        raise ValueError('Use the ordinary packaged client test for this artifact')
    record = dict(target=reference['id'], minecraft=target['minecraft'], artifact_sha256=checksum,
                  receipt_sha256=result['receipt_sha256'])
    pixels = verify_pixels(case, expected_pixels, result['backend'], verify)
    if pixels:
        record['pixel_receipt_sha256'] = pixels
    return version, record


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--scan', type=Path, default=ROOT / 'build/compatibility-ranges')
    parser.add_argument('--jars', type=Path, default=ROOT / 'build/targets')
    parser.add_argument('--source-commit', required=True, help='Clean runner commit used by the client tests')
    parser.add_argument('--cases', type=Path, required=True, help='JSON list of local client run inputs')
    args = parser.parse_args()
    if not re.fullmatch('[a-f0-9]{40}', args.source_commit):
        parser.error('Use the full source commit')
    cases = read_json(args.cases)
    if not cases or len({c['target'] for c in cases}) != len(cases):
        parser.error('Supply one receipt per extra Minecraft and loader combination')
    report = read_json(args.scan / 'ranges.json')
    verified = [verify_trial(case, report, args.scan / 'probe-targets.json', args.source_commit, args.jars)
                for case in cases]
    versions = {version for version, _ in verified}
    if len(versions) != 1:
        parser.error('Use JARs from a single release')
    results = [record for _, record in verified]
    output = args.scan / (versions.pop() + '.json')
    with tempfile.NamedTemporaryFile(mode='w', dir=args.scan, encoding='utf-8', delete=False) as tmp:
        tmp.write(json.dumps(results, indent=2) + '\n')
    Path(tmp.name).replace(output)
    print(f'Verified {len(results)} additional runs. Review {output} before changing any storefront labels.')


if __name__ == '__main__':
    main()

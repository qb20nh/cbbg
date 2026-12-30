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
    receipt = Path(case['receipt'])
    launch = read_json(receipt)
    scan = report['probes'][name]
    version = verified_version(artifact, target, scan)
    checksum = scan['sha256']
    check_trial(receipt.parent, target, scan, launch, checksum)
    runtime = Path(case['runtime_lock'])
    if read_json(runtime)['profile'] != loader_profile(target):
        raise ValueError('Wrong game or loader profile')
    result = verify_run(receipt, target, source_commit=origin, candidate_sha256=checksum,
                        driver_sha256=digest(Path(case['driver'])), catalog_path=catalog_path,
                        runtime_lock_path=runtime, dependency_lock_path=Path(case['dependency_lock']))
    reference, = select_targets(supported, target['probeOf'])
    contract = read_json(ROOT / 'runtime-locks' / (reference['id'] + '-scenarios.json'))
    ordinary = [s for s in required_runs(reference, contract)
                if s['suite'] == 'ordinary' and s['profile'] == 'none' and s['backend'] == result['backend']]
    if (not result['scenarios'] or result['externalLibrary'] or not any(
            s['entrypoints'] == result['scenarios'] and s['startupMode'] == result['startupMode']
            for s in ordinary)):
        raise ValueError('Use the ordinary packaged client test for this artifact')
    return version, dict(target=reference['id'], minecraft=target['minecraft'], artifact_sha256=checksum,
                         receipt_sha256=result['receipt_sha256'])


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

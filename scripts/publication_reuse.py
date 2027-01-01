"""Recheck original receipts against a reviewed pair of attested CBBG drafts."""
import argparse
import json
import re
import shutil
import subprocess
from pathlib import Path

from candidate_manifest import client_candidate
from parity_evidence import checked_file, digest, read_json


def require_match(before, after, review=None):
    if before['id'] != after['id'] or before['artifact'] != after['artifact']:
        raise ValueError('Different mod JAR or runtime requires fresh acceptance')
    old, new = (dict(record['client_tests']) for record in (before, after))
    if review and 'test_changes' in review:
        # Only the reviewed test archives and their generated graphs may differ.
        for name in ('drivers', 'test_dependencies'):
            pair = [old.pop(name), new.pop(name)]
            if pair != review['test_changes'][name]:
                raise ValueError('Unreviewed test input change: ' + name)
    if old != new:
        raise ValueError('Runtime, dependencies or test contract changed')


def verify_source(source, current):
    if not re.fullmatch('[a-f0-9]{40}', source):
        raise ValueError('Invalid supplemental test commit')
    git = shutil.which('git')
    if not git:
        raise FileNotFoundError('Git is required to verify supplemental test sources')
    subprocess.run([str(Path(git).absolute()), 'diff', '--exit-code', '--quiet', source, current, '--',
                    'scripts/fabric*.py', 'scripts/parity_evidence.py', 'scripts/runtime_catalog.py',
                    'targets.json'], check=True)


def replay_fabric(previous, target, results, policy, original_commit, current_commit):
    from fabric_acceptance import verify_candidate_results
    if policy['index'] != digest(results):
        raise ValueError('Reviewed receipt index changed')
    drivers = policy.get('supplemental_drivers', {})
    if drivers and 'test_changes' not in policy:
        raise ValueError('Supplemental drivers require an explicit test change review')
    for source in {item['source'] for item in drivers.values()} - {original_commit}:
        verify_source(source, current_commit)
    for row in read_json(results):
        key = '/'.join(row[k] for k in ('suite', 'profile', 'backend'))
        if key in drivers:
            receipt = checked_file(results.parent, row['receipt'])
            checked_file(receipt.parent, {'path': 'mods/driver.jar', 'sha256': drivers[key]['driver']})
    return verify_candidate_results(previous, target, results, reviewed_drivers=drivers)


def replay_installed(previous, target, results, spec, policy):
    if spec['loader'] == 'neoforge' and spec['renderer'] not in ('gl3', 'blaze-texture-format', 'blaze-gpu-format'):
        import neoforge_smoke as runner
        inputs = runner.candidate_inputs(previous, target)
        cases = [(backend, profile) for profile, config in inputs.profiles.items()
                 for backend in config['backends']]
    else:
        import forge_modern_smoke as runner
        inputs = runner.candidate_inputs(previous, target)
        if {p.name for p in results.iterdir()} != set(inputs.backends):
            raise ValueError('Unexpected modern Forge backend set')
        cases = [(backend, profile) for backend in inputs.backends for profile in runner.profiles_for(inputs)]
    inputs.identity['runner_sha256'] = policy['runner']
    runs = [runner.verify_case(inputs, results, *case) for case in cases]
    return dict(inputs.identity, smokeComplete=bool(runs), releaseAcceptance=False, runs=runs)


def replay(previous, candidate, target, results, review):
    old, before, spec = client_candidate(previous, target)
    new, after, _ = client_candidate(candidate, target)
    if (old['product'] != 'cbbg' or new['product'] != 'cbbg' or old['release'] != new['release']
            or old['catalog_sha256'] != new['catalog_sha256']
            or review['previous'] != digest(previous) or review['candidate'] != digest(candidate)):
        raise ValueError('Draft pair does not match the reviewed release')
    policy = review['targets'][target]
    require_match(before, after, policy)
    loader = spec['loader']
    if loader in ('fabric', 'legacy-fabric', 'quilt'):
        report = replay_fabric(previous, target, results, policy, old['commit'], new['commit'])
    elif loader not in ('forge', 'neoforge'):
        raise ValueError('Unsupported receipt loader')
    elif 'test_changes' in policy or not re.fullmatch('[a-f0-9]{64}', policy['runner']):
        raise ValueError('Expected an unchanged native driver and reviewed launcher')
    elif 'runtime_locks' in before['client_tests']:
        import forge_smoke_matrix
        report = forge_smoke_matrix.verify_candidate_matrix(previous, results, target,
                                                           tested_runner=policy['runner'])
    else:
        report = replay_installed(previous, target, results, spec, policy)
    if report['candidate_sha256'] != after['artifact']['sha256']:
        raise ValueError('Runtime tested another mod JAR')
    report['reviewed_inputs'] = policy
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('previous', 'candidate', 'results', 'review'):
        parser.add_argument('--' + arg, required=True, type=Path)
    parser.add_argument('--target', required=True)
    args = parser.parse_args()
    print(json.dumps(replay(args.previous, args.candidate, args.target, args.results, read_json(args.review))))

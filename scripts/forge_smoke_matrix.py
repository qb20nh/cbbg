"""Audit classic Forge and early NeoForge runtime receipts."""

import argparse
import json
import sys
from pathlib import Path
from types import SimpleNamespace

import forge_parity_runtime as launcher
from candidate_manifest import client_candidate
from forge_run_evidence import verify
from parity_evidence import checked_file, digest, read_json
from runtime_catalog import ROOT, load_catalog, select_targets


SCENARIO_CONTRACT = ROOT / 'runtime-locks/1.20.1-forge-scenarios.json'
GRAPHICS_SUITES = {
    'lifecycle': (('lifecycle.json',), {'lifecycle': True, 'resource_lifetime': True}),
    'pixels': (('pixels.json',), {'pixels': True}),
    'shader-recovery': ((launcher.OPENGL_SHADER_RECOVERY + '.json',), {'shader_recovery': True}),
    'allocation-fallback': ((launcher.OPENGL_ALLOCATION_FALLBACK + '.json',), {'allocation_fallback': True}),
    'locales': (('locales.json',), {'locales': True}),
    'commands': (('commands.json',), {'commands': True, 'resource_lifetime': True}),
    'cache-lifecycle': (tuple(f'{name}/{name}.json' for name in launcher.CLASSIC_CACHE_SCENARIOS),
                        {'cache_lifecycle': True}),
    **{f'notifications-{channels}': (('notifications.json',),
                                    {'notifications': True, 'notification_channels': channels})
       for channels in launcher.NOTIFICATION_CHANNELS},
}
CANDIDATE_SUITES = {'restart', 'reduced-context', *GRAPHICS_SUITES}


def required_runs(catalog, target_id=launcher.TARGET):
    if target_id not in launcher.TARGETS:
        raise ValueError('Unsupported classic Forge target')
    target, = select_targets(catalog, target_id)
    profiles = target.get('compatibilityProfiles')
    if target_id == '1.7.10-forge':
        if profiles != {'none': ['opengl'], 'angelica': ['opengl']}:
            raise ValueError('Expected plain and Angelica OpenGL profiles')
        return [('forge', 'smoke', 'none'), ('forge', 'smoke', 'angelica')]
    if target_id != launcher.TARGET:
        expected = ('none', 'nothirium') if target_id == '1.12.2-forge' else launcher.GRAPHICS_PROFILES
        if profiles != {name: ['opengl'] for name in expected}:
            raise ValueError(f'Expected Forge OpenGL profiles {expected}')
        return [('forge', 'smoke', name) for name in expected]
    return forge_and_neoforge_runs(profiles)


def forge_and_neoforge_runs(profiles):
    if 'none' not in profiles or 'oculus' not in profiles or any(
            backends != ['opengl'] for backends in profiles.values()):
        raise ValueError('Expected the Forge OpenGL smoke profiles and Oculus restart')
    runs = []
    for loader in launcher.LOADERS:
        runs.extend((loader, 'smoke', profile) for profile in profiles)
        runs.append((loader, 'restart', 'oculus'))
        if 'forcegl2' in profiles:
            runs.append((loader, 'reduced-context', 'forcegl2'))
    return runs


def required_suites(target_id):
    if target_id in launcher.GL2_TARGETS:
        return set()
    return CANDIDATE_SUITES if target_id == launcher.TARGET else set(GRAPHICS_SUITES)


def candidate_runs(catalog, contract_path=None, target_id=launcher.TARGET):
    runs = required_runs(catalog, target_id)
    if contract_path is None:
        contract_path = (SCENARIO_CONTRACT if target_id == launcher.TARGET
                         else ROOT / 'runtime-locks' / f'{target_id}-scenarios.json')
    contract = read_json(contract_path)
    suites = [entry['suite'] for entry in contract['additionalRuns']]
    expected = required_suites(target_id)
    if (contract['schemaVersion'] != 1 or contract['target'] != target_id
            or len(suites) != len(expected) or set(suites) != expected):
        raise ValueError('Incomplete or invalid Forge candidate scenario contract')
    if target_id == launcher.TARGET:
        target, = select_targets(catalog, target_id)
        if not {'forcegl2', *launcher.GRAPHICS_PROFILES} <= target['compatibilityProfiles'].keys():
            raise ValueError('Incomplete or invalid Forge candidate scenario contract')
    loaders = launcher.LOADERS if target_id == launcher.TARGET else ('forge',)
    runs.extend((loader, suite, profile) for loader in loaders
                for suite in suites if suite in GRAPHICS_SUITES for profile in launcher.GRAPHICS_PROFILES)
    return runs


def audit_run(args, bundle, loader, suite, profile):
    relative = Path(loader) / suite / profile
    game = bundle / relative
    if bundle not in game.parents or game.resolve() != game:
        raise ValueError('Forge smoke run directories must be distinct and inside the bundle')
    row = {'loader': loader, 'suite': suite, 'profile': profile, 'directory': relative.as_posix()}
    restart = suite == 'restart'
    smoke_names = ('restart-write.json', 'restart-read.json') if restart else ('smoke.json',)
    names, options = GRAPHICS_SUITES.get(suite, (smoke_names, {}))
    missing = [name for name in names if not (game / name).exists()]
    if missing:
        return dict(row, status='pending', missing=missing)
    try:
        if any((game / name).resolve() != game / name for name in names):
            raise ValueError('A Forge receipt must be local to its run directory')
        result = verify(game, SimpleNamespace(
            **vars(args), loader=loader, compat=profile, restart=restart,
            runtime_lock=getattr(args, 'runtime_locks', {}).get(loader),
            mesa_gl3=suite == 'reduced-context', **options,
        ))
        return dict(row, status='verified', receipts=result['receipts'])
    except (KeyError, OSError, ValueError) as error:
        return dict(row, status='invalid', reason=str(error))


def audit(args):
    bundle = args.bundle.resolve()
    if bundle.exists() and not bundle.is_dir():
        raise ValueError('Forge smoke bundle must be a directory')
    catalog = load_catalog(args.catalog)
    candidate = getattr(args, 'candidate_matrix', False)
    target_id = getattr(args, 'target', launcher.TARGET)
    required = (candidate_runs(catalog, getattr(args, 'contract_path', None), target_id)
                if candidate else required_runs(catalog, target_id))
    runs = [audit_run(args, bundle, loader, suite, profile) for loader, suite, profile in required]
    complete = 'candidateMatrixComplete' if candidate else 'smokeComplete'
    return {'target': target_id, 'source_commit': args.source_commit,
            'candidate_sha256': args.candidate_sha256, 'driver_sha256': args.driver_sha256,
            'runs': runs, complete: all(row['status'] == 'verified' for row in runs),
            'releaseAcceptance': False}


def verify_candidate_matrix(manifest_path, bundle, target_id=launcher.TARGET, *, tested_runner=None):
    manifest_path = Path(manifest_path)
    manifest_hash = digest(manifest_path)
    manifest, record, specification = client_candidate(manifest_path, target_id)
    if specification['loader'] != 'forge':
        raise ValueError('Forge acceptance requires the Forge candidate target')
    tests = record['client_tests']
    base = manifest_path.parent
    loaders = launcher.LOADERS.keys() if target_id == launcher.TARGET else {'forge'}
    if tests['runtime_locks'].keys() != loaders:
        raise ValueError("Forge acceptance requires the target's exact loader runtime locks")
    if tests['drivers'].keys() != {'ordinary', *required_suites(target_id)}:
        raise ValueError('Forge candidate does not specify every required driver suite')
    drivers = {checked_file(base, reference) for reference in tests['drivers'].values()}
    if len(drivers) != 1:
        raise ValueError('Forge acceptance requires one shared driver archive')
    report = audit(SimpleNamespace(
        bundle=bundle, target=target_id, candidate_matrix=True, source_commit=manifest['commit'],
        candidate_sha256=record['artifact']['sha256'], driver_sha256=tests['drivers']['ordinary']['sha256'],
        catalog=checked_file(base, tests['catalog']), contract_path=checked_file(base, tests['contract']),
        runtime_locks={loader: checked_file(base, reference) for loader, reference in tests['runtime_locks'].items()},
        runner_sha256=tested_runner or digest(launcher.__file__),
    ))
    if digest(manifest_path) != manifest_hash:
        raise ValueError('Candidate manifest changed during Forge runtime validation')
    return dict(report, manifest_sha256=manifest_hash, release=manifest['release'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--target', choices=launcher.TARGETS, default=launcher.TARGET)
    parser.add_argument('--bundle', type=Path, required=True)
    parser.add_argument('--candidate', type=Path, help='Read identities and locks from the candidate manifest')
    parser.add_argument('--candidate-matrix', action='store_true',
                        help='Require candidate graphics, cache, settings, and compatibility receipts')
    parser.add_argument('--catalog', type=Path)
    parser.add_argument('--runner-sha256')
    for name in ('source-commit', 'candidate-sha256', 'driver-sha256'):
        parser.add_argument('--' + name)
    args = parser.parse_args()
    try:
        report = command_report(args)
    except (KeyError, OSError, TypeError, ValueError) as error:
        parser.error(str(error))
    print(json.dumps(report, indent=2))
    complete = 'candidateMatrixComplete' if args.candidate or args.candidate_matrix else 'smokeComplete'
    if args.candidate and not report[complete]:
        incomplete = [row for row in report['runs'] if row['status'] != 'verified']
        first = incomplete[0]
        detail = first.get('reason') or ', '.join(first.get('missing', []))
        print(f"{len(incomplete)} Forge runs are incomplete. First {first['status']} run "
              f"is {first['directory']} ({detail}).", file=sys.stderr)
    return 0 if report[complete] else 1


def command_report(args):
    identities = (args.source_commit, args.candidate_sha256, args.driver_sha256)
    if args.candidate is not None:
        if any(value is not None for value in (*identities, args.catalog, args.runner_sha256)):
            raise ValueError('Candidate verification does not accept input overrides')
        return verify_candidate_matrix(args.candidate, args.bundle, args.target)
    if not all(identities):
        raise ValueError('Supply --candidate or specify the source commit, candidate hash and driver hash')
    args.catalog = args.catalog or ROOT / 'targets.json'
    args.runner_sha256 = args.runner_sha256 or digest(launcher.__file__)
    return audit(args)


if __name__ == '__main__':
    raise SystemExit(main())

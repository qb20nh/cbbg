"""Audit 1.20.1 Forge and early NeoForge runtime receipts."""

import argparse
import json
from pathlib import Path
from types import SimpleNamespace

import forge_parity_runtime as launcher
from forge_run_evidence import verify
from parity_evidence import digest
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


def required_runs(catalog):
    target, = select_targets(catalog, launcher.TARGET)
    profiles = target['compatibilityProfiles']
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


def candidate_runs(catalog):
    runs = required_runs(catalog)
    contract = json.loads(SCENARIO_CONTRACT.read_text(encoding='utf-8'))
    suites = [entry['suite'] for entry in contract['additionalRuns']]
    expected = {'restart', 'reduced-context', *GRAPHICS_SUITES}
    target, = select_targets(catalog, launcher.TARGET)
    if (contract['schemaVersion'] != 1 or contract['target'] != launcher.TARGET
            or len(suites) != len(expected) or set(suites) != expected
            or not {'forcegl2', *launcher.GRAPHICS_PROFILES} <= target['compatibilityProfiles'].keys()):
        raise ValueError('Incomplete or invalid Forge candidate scenario contract')
    runs.extend((loader, suite, profile) for loader in launcher.LOADERS
                for suite in suites if suite in GRAPHICS_SUITES for profile in launcher.GRAPHICS_PROFILES)
    return runs


def audit(args):
    bundle = args.bundle.resolve()
    if bundle.exists() and not bundle.is_dir():
        raise ValueError('Forge smoke bundle must be a directory')
    runs = []
    locations = set()
    catalog = load_catalog(args.catalog)
    candidate = getattr(args, 'candidate_matrix', False)
    required = candidate_runs(catalog) if candidate else required_runs(catalog)
    for loader, suite, profile in required:
        directory = bundle / loader / suite / profile
        game = directory.resolve()
        if bundle not in game.parents or game in locations or game != directory:
            raise ValueError('Forge smoke run directories must be distinct and inside the bundle')
        locations.add(game)
        restart = suite == 'restart'
        smoke_names = ('restart-write.json', 'restart-read.json') if restart else ('smoke.json',)
        names, options = GRAPHICS_SUITES.get(suite, (smoke_names, {}))
        row = {'loader': loader, 'suite': suite, 'profile': profile,
               'directory': directory.relative_to(bundle).as_posix()}
        missing = [name for name in names if not (game / name).exists()]
        if missing:
            row.update(status='pending', missing=missing)
        else:
            try:
                if any((game / name).resolve() != game / name for name in names):
                    raise ValueError('A Forge receipt must be local to its run directory')
                result = verify(game, SimpleNamespace(
                    **vars(args), loader=loader, compat=profile, restart=restart, runtime_lock=None,
                    mesa_gl3=suite == 'reduced-context', **options,
                ))
                row.update(status='verified', receipts=result['receipts'])
            except (KeyError, OSError, ValueError) as error:
                row.update(status='invalid', reason=str(error))
        runs.append(row)
    complete = 'candidateMatrixComplete' if candidate else 'smokeComplete'
    return {'target': launcher.TARGET, 'source_commit': args.source_commit,
            'candidate_sha256': args.candidate_sha256, 'driver_sha256': args.driver_sha256,
            'runs': runs, complete: all(row['status'] == 'verified' for row in runs),
            'releaseAcceptance': False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bundle', type=Path, required=True)
    parser.add_argument('--candidate-matrix', action='store_true',
                        help='Require candidate graphics, cache, settings, and compatibility receipts')
    parser.add_argument('--catalog', type=Path, default=ROOT / 'targets.json')
    parser.add_argument('--runner-sha256', default=digest(launcher.__file__))
    for name in ('source-commit', 'candidate-sha256', 'driver-sha256'):
        parser.add_argument('--' + name, required=True)
    args = parser.parse_args()
    try:
        report = audit(args)
    except (KeyError, OSError, ValueError) as error:
        parser.error(str(error))
    print(json.dumps(report, indent=2))
    complete = 'candidateMatrixComplete' if args.candidate_matrix else 'smokeComplete'
    return 0 if report[complete] else 1


if __name__ == '__main__':
    raise SystemExit(main())

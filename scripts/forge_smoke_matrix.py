"""Audit the 1.20.1 Forge smoke matrix and list unfinished runs."""

import argparse
import json
from pathlib import Path
from types import SimpleNamespace

import forge_parity_runtime as launcher
from forge_run_evidence import verify
from parity_evidence import digest
from runtime_catalog import ROOT, load_catalog, select_targets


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


def audit(args):
    bundle = args.bundle.resolve()
    if bundle.exists() and not bundle.is_dir():
        raise ValueError('Forge smoke bundle must be a directory')
    runs = []
    locations = set()
    for loader, suite, profile in required_runs(load_catalog(args.catalog)):
        directory = bundle / loader / suite / profile
        game = directory.resolve()
        if bundle not in game.parents or game in locations or game != directory:
            raise ValueError('Forge smoke run directories must be distinct and inside the bundle')
        locations.add(game)
        restart = suite == 'restart'
        names = ('restart-write.json', 'restart-read.json') if restart else ('smoke.json',)
        row = {'loader': loader, 'suite': suite, 'profile': profile,
               'directory': directory.relative_to(bundle).as_posix()}
        missing = [name for name in names if not (game / name).exists()]
        if missing:
            row.update(status='pending', missing=missing)
        else:
            try:
                if any((game / name).is_symlink() for name in names):
                    raise ValueError('A Forge receipt must be local to its run directory')
                result = verify(game, SimpleNamespace(
                    **vars(args), loader=loader, compat=profile, restart=restart, runtime_lock=None,
                    mesa_gl3=suite == 'reduced-context',
                ))
                row.update(status='verified', receipts=result['receipts'])
            except (KeyError, OSError, ValueError) as error:
                row.update(status='invalid', reason=str(error))
        runs.append(row)
    return {'target': launcher.TARGET, 'source_commit': args.source_commit,
            'candidate_sha256': args.candidate_sha256, 'driver_sha256': args.driver_sha256,
            'runs': runs, 'smokeComplete': all(row['status'] == 'verified' for row in runs),
            'releaseAcceptance': False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bundle', type=Path, required=True)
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
    return 0 if report['smokeComplete'] else 1


if __name__ == '__main__':
    raise SystemExit(main())

"""Run a separate OpenGL world probe with Quilted Fabric API and QSL."""

import argparse
import json
from pathlib import Path
import re
import subprocess
import sys

from parity_evidence import digest, read_json
from runtime_catalog import ROOT, load_catalog, select_targets


# Modrinth project qvIfYCYJ, primary file of each version. Keep these pins
# separate from the Fabric API dependencies used by release acceptance.
BUNDLES = {
    '1.18.2-quilt': ('U0wSVcD2', '1.0.0-beta.28+0.67.0-1.18.2',
                     '4a2a0ccf5e683f9a4e6c6705f20954f1e89ff38ebdd44ef6506c44589df3c190'),
    '1.19.2-quilt': ('aaucrsnr', '4.0.0-beta.30+0.77.0-1.19.2',
                     '4d8a1aa65b2cb34c1a0beff6767677e7346abe59a60a50ba8f55f5f824de4474'),
    '1.20.1-quilt': ('s8dfz9Xa', '7.7.0+0.92.2-1.20.1',
                     'b22e1f45ebea7c70b3bd86c9b2a5306f272d8aab76704505300fa5135babe708'),
}


def prepare(target_id, jar, output):
    version_id, version, checksum = BUNDLES[target_id]
    if digest(jar) != checksum:
        raise ValueError(f'Expected the QFAPI bundle from https://modrinth.com/mod/qsl/version/{version_id}')
    catalog = load_catalog()
    target, = select_targets(catalog, target_id)
    # The classic launcher stages one API JAR in the fabricApi slot.
    target['dependencies']['fabricApi'] = version
    lock = read_json(ROOT / 'runtime-locks' / f'{target_id}-mods.json')
    lock['dependencies']['fabricApi'] = {
        'pin': version, 'sha256': checksum, 'source': f'https://api.modrinth.com/v2/version/{version_id}',
    }
    output.mkdir(parents=True, exist_ok=False)
    (output / 'probe-catalog.json').write_text(json.dumps(catalog, indent=2) + '\n')
    (output / 'qfapi-lock.json').write_text(json.dumps(lock, indent=2) + '\n')


def check_modules(log):
    for module in ('quilt_loader', 'quilt_base', 'quilted_fabric_api'):
        if not re.search(rf'\| +{module} +\|', log):
            raise ValueError(f'Quilt loaded-mod table missing {module}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--target', required=True, choices=BUNDLES)
    for name in ('runtime', 'java', 'candidate', 'driver', 'qfapi', 'output', 'xdg-runtime-dir'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--x-display', required=True)
    args = parser.parse_args()
    prepare(args.target, args.qfapi, args.output)
    game = args.output / 'game'
    subprocess.run([
        sys.executable, ROOT / 'scripts/fabric_parity_runtime.py',
        '--target', args.target, '--probe-catalog', args.output / 'probe-catalog.json',
        '--runtime', args.runtime, '--runtime-lock', ROOT / 'runtime-locks' / f'{args.target}-linux-x86_64.json',
        '--dependency-lock', args.output / 'qfapi-lock.json', '--dependency', f'fabricApi={args.qfapi}',
        '--candidate', args.candidate, '--driver', args.driver, '--java', args.java,
        '--classic-scenario', 'world', '--backend', 'opengl', '--game-dir', game,
        '--xdg-runtime-dir', args.xdg_runtime_dir, '--x-display', args.x_display,
    ], check=True)
    check_modules((game / 'launch.log').read_text())


if __name__ == '__main__':
    main()

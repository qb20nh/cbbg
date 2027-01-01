"""Rebuild one release owner from HEAD and compare unmodified JARs across builders."""
import argparse
import hashlib
import json
import os
import shlex
import shutil
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
TARGETS = ('26.3-fabric', '26.3-neoforge', '1.12.2-forge')


def git_executable():
    git = shutil.which('git')
    if not git:
        raise FileNotFoundError('Git is required to rebuild candidate JARs')
    return str(Path(git).absolute())


def digest(data):
    return hashlib.sha256(data).hexdigest()


def jar_hashes(mod, library):
    hashes = {mod.name: digest(mod.read_bytes())}
    if library:
        hashes[library.name] = digest(library.read_bytes())
        with ZipFile(mod) as archive:
            nested = [entry for entry in archive.infolist()
                      if Path(entry.filename).name == library.name]
            if len(nested) != 1 or digest(archive.read(nested[0])) != hashes[library.name]:
                raise ValueError('Missing or different bundled library in ' + mod.name)
    return hashes


def compare(actual, reference):
    return bool(actual['jars']) and actual == reference


def toolchain(home):
    release = (home / 'release').read_text().splitlines()
    return {line.split('=', 1)[0]: line.split('=', 1)[1].strip('"') for line in release
            if line.startswith(('IMPLEMENTOR=', 'JAVA_VERSION=', 'JAVA_RUNTIME_VERSION=', 'OS_ARCH='))}


def rebuild(target, commit, destination, product, project, task, jdks):
    # Keep this directory on the output volume. No checkout, Gradle home or Maven local is reused.
    with tempfile.TemporaryDirectory(dir=destination) as temporary:
        base = Path(temporary)
        source = base / 'source'
        subprocess.run([git_executable(), 'clone', '--local', '--quiet', '--no-checkout', ROOT, source], check=True)
        subprocess.run([git_executable(), 'checkout', '--quiet', '--detach', commit], cwd=source, check=True)
        home = base / 'home'
        gradle = home / '.gradle'
        gradle.mkdir(parents=True)
        env = {key: os.environ[key] for key in ('PATH', 'LANG', 'LC_ALL', 'TZ') if key in os.environ}
        env.update(HOME=str(home), GRADLE_USER_HOME=str(gradle), JAVA_HOME=str(jdks['25']),
                   JAVA_TOOL_OPTIONS=shlex.quote('-Duser.home=' + str(home)))
        # Shells can drop environment names containing dots before Gradle starts.
        (gradle / 'gradle.properties').write_text(
            'org.gradle.java.installations.auto-detect=false\n'
            'org.gradle.java.installations.auto-download=false\n'
            'org.gradle.java.installations.fromEnv=JAVA_HOME_8_X64,JAVA_HOME_25_X64\n'
        )
        for version, path in jdks.items():
            env['JAVA_HOME_' + version + '_X64'] = str(path)
        args = ['./gradlew', '--no-daemon', '--no-build-cache', '--max-workers=1',
                '--console=plain', '-p', project, '-Ptarget=' + target, task]
        if product == 'cbbg':
            args.extend(['-x', ':build-logic:test'])
        subprocess.run(args, cwd=source, env=env, check=True)
        folder = 'targets' if product == 'cbbg' else 'libraries'
        record = json.loads((source / 'build' / folder / target / 'candidate-build-outputs.json').read_text())
        if (record['source_commit'] != commit or record['source_dirty'] is not False
                or record['target'] != target or record['product'] != product):
            raise ValueError('Wrong candidate identity or dirty source')
        ref = record['artifact']
        jar = (source / ref['path']).resolve()
        if (not jar.is_relative_to(source) or jar.name != ref['filename'] or jar.suffix != '.jar'
                or digest(jar.read_bytes()) != ref['sha256']):
            raise ValueError('Invalid build output')
        return Path(shutil.copyfile(jar, destination / jar.name)), args


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('target', choices=TARGETS)
    parser.add_argument('output', type=Path)
    parser.add_argument('--reference', type=Path)
    options = parser.parse_args()
    target = options.target
    commit = subprocess.check_output([git_executable(), 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    jdks = {v: Path(os.environ['JAVA_HOME_' + v + '_X64']).resolve() for v in ('8', '25')}
    tools = {v: toolchain(p) for v, p in jdks.items()}
    if not tools['8']['JAVA_VERSION'].startswith('1.8.') or not tools['25']['JAVA_VERSION'].startswith('25.'):
        parser.error('Expected Java 8 and Java 25 toolchains')
    report = {'target': target, 'commit': commit, 'toolchains': tools,
              'fresh_checkout_per_build': True, 'empty_gradle_home_per_build': True,
              'restored_caches': False, 'commands': []}
    reference = None
    if options.reference:
        reference = json.loads(options.reference.read_text())
        for key in ('target', 'commit', 'toolchains'):
            if report[key] != reference[key]:
                parser.error(f'Different {key}. Expected {reference[key]}, got {report[key]}')
    destination = options.output.resolve()
    destination.mkdir(parents=True, exist_ok=False)
    mod, command = rebuild(target, commit, destination, 'cbbg', '.', 'candidateBuildOutputs', jdks)
    report['commands'].append(command)
    library = None
    if target != '1.12.2-forge':
        project, task = (('libraries/fabric', 'candidateBuildOutputs') if target.endswith('-fabric')
                         else ('build-config/neoforge-modern', 'libraryCandidateBuildOutputs'))
        library, command = rebuild(target, commit, destination, 'lib', project, task, jdks)
        report['commands'].append(command)
    report['jars'] = jar_hashes(mod, library)
    text = json.dumps(report, indent=2, sort_keys=True)
    (destination / 'rebuild.json').write_text(text + '\n')
    print(text)
    if reference is not None:
        if not compare(report, reference):
            for key in report:
                if report[key] != reference.get(key):
                    print('Mismatch in', key, 'reference:', reference.get(key))
            raise SystemExit('Rebuild differs. Compare the retained files with diffoscope.')
        print('Reproduced', target, commit)


if __name__ == '__main__':
    main()

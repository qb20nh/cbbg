"""Raw-byte checks for the independent candidate rebuild."""
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

from rebuild_jars import compare, git_executable, jar_hashes, rebuild


class RebuildTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.lib = self.root / 'cbbg-lib-test.jar'
        with ZipFile(self.lib, 'w') as jar:
            jar.writestr('Example.class', b'example')
        self.mod = self.root / 'cbbg-test.jar'

    def test_nested_library_must_be_identical_to_standalone(self):
        with ZipFile(self.mod, 'w') as jar:
            jar.writestr('META-INF/jars/' + self.lib.name, self.lib.read_bytes())
        self.assertEqual(2, len(jar_hashes(self.mod, self.lib)))
        with ZipFile(self.lib, 'a') as jar:
            jar.comment = b'only the ZIP metadata changed'
        with self.assertRaisesRegex(ValueError, 'bundled'):
            jar_hashes(self.mod, self.lib)

    def test_missing_or_duplicate_library_fails(self):
        for prefixes in ([], ['jars', 'jarjar']):
            with ZipFile(self.mod, 'w') as jar:
                for prefix in prefixes:
                    jar.writestr('META-INF/' + prefix + '/' + self.lib.name, self.lib.read_bytes())
            with self.assertRaises(ValueError):
                jar_hashes(self.mod, self.lib)

    def test_legacy_rebuild_and_input_drift(self):
        hashes = jar_hashes(self.lib, None)
        report = {'commit': 'a', 'toolchains': {'25': 'jdk'}, 'jars': hashes}
        self.assertTrue(compare(report, report))
        for change in ({'commit': 'b'}, {'toolchains': {}}, {'jars': {}},
                       {'jars': {self.lib.name: 'different'}}):
            self.assertFalse(compare(report, report | change))

    def test_fresh_checkout_and_home_for_each_invocation(self):
        repo = self.root / 'repo'
        repo.mkdir()
        subprocess.run([git_executable(), 'init', '-q'], cwd=repo, check=True)
        wrapper = repo / 'gradlew'
        wrapper.write_text(f"""#!/usr/bin/env python3
import hashlib, json, os, shlex, subprocess, sys
from pathlib import Path
assert '--no-build-cache' in sys.argv
assert shlex.split(os.environ['JAVA_TOOL_OPTIONS']) == ['-Duser.home=' + str(Path.home())]
gradle = Path(os.environ['GRADLE_USER_HOME'])
assert list(gradle.iterdir()) == [gradle / 'gradle.properties']
assert (gradle / 'gradle.properties').read_text().splitlines() == [
    'org.gradle.java.installations.auto-detect=false',
    'org.gradle.java.installations.auto-download=false',
    'org.gradle.java.installations.fromEnv=JAVA_HOME_8_X64,JAVA_HOME_25_X64',
]
assert all(Path(os.environ[name]).is_dir() for name in ('JAVA_HOME_8_X64', 'JAVA_HOME_25_X64'))
assert not Path('build').exists()
assert not Path('untracked').exists()
assert not (Path.home() / '.m2').exists()
assert 'ORG_GRADLE_PROJECT_stageCandidate' not in os.environ
dest = Path('build/targets/1.12.2-forge')
dest.mkdir(parents=True)
jar = dest / 'test.jar'
jar.write_bytes(b'test')
data = dict(product='cbbg', target='1.12.2-forge', source_dirty=False,
            source_commit=subprocess.check_output([{git_executable()!r}, 'rev-parse', 'HEAD'], text=True).strip(),
            artifact=dict(path=str(jar), filename=jar.name, sha256=hashlib.sha256(jar.read_bytes()).hexdigest()))
(dest / 'candidate-build-outputs.json').write_text(json.dumps(data))
""")
        wrapper.chmod(0o755)
        subprocess.run([git_executable(), 'add', 'gradlew'], cwd=repo, check=True)
        subprocess.run([git_executable(), '-c', 'user.name=Test', '-c', 'user.email=test@example.invalid',
                        'commit', '--no-gpg-sign', '-qm', 'fixture'], cwd=repo, check=True)
        commit = subprocess.check_output([git_executable(), 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
        (repo / 'untracked').touch()
        output = self.root / 'rebuild output'
        output.mkdir()
        with patch('rebuild_jars.ROOT', repo):
            for _ in range(2):
                path, _args = rebuild('1.12.2-forge', commit, output, 'cbbg', '.',
                                      'candidateBuildOutputs', {'8': self.root, '25': self.root})
                self.assertEqual(b'test', path.read_bytes())

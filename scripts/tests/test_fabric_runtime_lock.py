import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from fabric_runtime_lock import (capture_runtime, fabric_1165_libraries, resolve_fabric_command,
                                 verify_legacy_logging, verify_runtime)


class RuntimeLockTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        for name, content in {
            'versions/fabric/fabric.json': json.dumps({
                'id': 'fabric', 'inheritsFrom': 'base',
                'time': '2026-09-26T15:06:17+0000',
                'releaseTime': '2026-09-26T15:06:17+0000'}),
            'versions/base/base.json': json.dumps({'id': 'base'}),
            'libraries/loader.jar': 'loader',
            'versions/base/base.jar': 'minecraft',
            'versions/base/natives/libtest.so': 'native',
        }.items():
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
        self.command = ['java', '-Djava.library.path=' + str(self.root / 'versions/base/natives'),
                        '-cp', os.pathsep.join(str(self.root / name) for name in
                        ('libraries/loader.jar', 'versions/base/base.jar')), 'Main',
                        '--accessToken', 'must-not-be-recorded']

    def test_legacy_log4j_requires_the_pinned_jvm_option_and_unchanged_file(self):
        (self.root / 'versions/fabric/fabric.json').write_text(json.dumps({
            'inheritsFrom': '1.7.10', 'mainClass': 'Main'}))
        config = self.root / 'assets/log_configs/client-1.7.xml'
        config.parent.mkdir(parents=True)
        config.write_bytes(b'known good client config')
        option = '-Dlog4j.configurationFile=' + str(config)
        pinned = hashlib.sha256(config.read_bytes()).hexdigest()
        with patch.dict('fabric_runtime_lock.LEGACY_LOGGING', {'1.7.10': (config.name, pinned)}):
            verify_legacy_logging(self.root, 'fabric', ['java', option, 'Main'])
            for options in ([], [option + '.bak'], [option, option],
                            [option, '-Dlog4j2.configurationFile=other.xml']):
                with self.subTest(options=options), self.assertRaises(ValueError):
                    verify_legacy_logging(self.root, 'fabric', ['java', *options, 'Main'])
            for args in (['java', 'Main', option], ['java', option, '-Dlog4j.configurationFile', 'Main']):
                with self.subTest(args=args), self.assertRaises(ValueError):
                    verify_legacy_logging(self.root, 'fabric', args)
            config.write_bytes(b'changed')
            with self.assertRaises(ValueError):
                verify_legacy_logging(self.root, 'fabric', ['java', option, 'Main'])
            config.unlink()
            with self.assertRaises(ValueError):
                verify_legacy_logging(self.root, 'fabric', ['java', option, 'Main'])

    def test_round_trip_excludes_credentials_and_keeps_classpath_order(self):
        lock = capture_runtime(self.root, 'fabric', self.command)
        verify_runtime(self.root, 'fabric', self.command, lock)
        self.assertNotIn('must-not-be-recorded', json.dumps(lock))
        self.assertEqual(lock['classpath'], ['libraries/loader.jar', 'versions/base/base.jar'])

    def test_pinned_parent_detects_replaced_or_missing_asset_index(self):
        index = self.root / 'assets/indexes/34.json'
        index.parent.mkdir(parents=True)
        index.write_bytes(b'{"objects":{}}')
        digest = hashlib.sha1(index.read_bytes(), usedforsecurity=False).hexdigest()
        (self.root / 'versions/base/base.json').write_text(json.dumps({
            'id': 'base', 'assets': '34', 'assetIndex': {'id': '34', 'sha1': digest}}))
        lock = capture_runtime(self.root, 'fabric', self.command)
        verify_runtime(self.root, 'fabric', self.command, lock)
        index.write_bytes(b'{"objects":{"other":{}}}')
        with self.assertRaisesRegex(ValueError, 'asset index'):
            verify_runtime(self.root, 'fabric', self.command, lock)
        index.unlink()
        with self.assertRaisesRegex(ValueError, 'asset index'):
            verify_runtime(self.root, 'fabric', self.command, lock)

    def test_1165_installer_hashes_match_the_locked_classpath(self):
        locks = Path(__file__).resolve().parents[2] / 'runtime-locks'
        for loader in ('fabric', 'quilt'):
            with self.subTest(loader=loader):
                lock = json.loads((locks / f'1.16.5-{loader}-linux-x86_64.json').read_text())
                for old, new, digest in fabric_1165_libraries():
                    self.assertNotIn('libraries/' + old.as_posix(), lock['classpath'])
                    path = 'libraries/' + new.as_posix()
                    self.assertEqual(lock['classpath'].count(path), 1)
                    self.assertEqual(lock['files'][path], digest)

    def test_1165_replaces_only_exact_vanilla_library_paths_in_place(self):
        (self.root / 'versions/fabric/fabric.json').write_text(json.dumps({'inheritsFrom': '1.16.5'}))
        jars = ['net/sf/jopt-simple/jopt-simple/5.0.3/jopt-simple-5.0.3.jar',
                'org/apache/logging/log4j/log4j-api/2.8.1/log4j-api-2.8.1.jar',
                'org/apache/logging/log4j/log4j-core/2.8.1/log4j-core-2.8.1.jar']
        paths = [str(self.root / 'libraries' / jar) for jar in jars]
        other = str(self.root / 'libraries/other/log4j-core-2.8.1.jar')
        command = ['java', '-cp', os.pathsep.join([other, *paths]), 'Main']
        expected = [p.replace('5.0.3', '5.0.4').replace('2.8.1', '2.26.1') for p in paths]
        self.assertEqual(resolve_fabric_command(self.root, 'fabric', command),
                         ['java', '-cp', os.pathsep.join([other, *expected]), 'Main'])

    def test_nonlegacy_profile_preserves_the_launcher_command(self):
        self.assertEqual(resolve_fabric_command(self.root, 'fabric', self.command), self.command)

    def test_legacy_profile_resolves_inherited_client_and_native_only_dependencies(self):
        legacy_profile = self.root / 'versions/fabric/fabric.json'
        legacy_profile.write_text(json.dumps({'id': 'fabric', 'inheritsFrom': 'base', 'libraries': [
            {'name': 'net.legacyfabric:intermediary:base'},
            {'name': 'org.lwjgl.lwjgl:lwjgl-platform:legacy', 'natives': {'linux': 'natives-linux'}},
        ]}))
        (self.root / 'versions/base/base.json').write_text(json.dumps({'id': 'base', 'libraries': [
            {'name': 'net.java.jinput:jinput-platform:2.0.5', 'natives': {'linux': 'natives-linux'},
             'downloads': {'classifiers': {'natives-linux': {}}}},
        ]}))
        lwjgl = 'libraries/org/lwjgl/lwjgl/lwjgl-platform/'
        jinput = 'libraries/net/java/jinput/jinput-platform/2.0.5/jinput-platform-2.0.5'
        entries = ['libraries/loader.jar', lwjgl + 'legacy/lwjgl-platform-legacy.jar',
                   lwjgl + 'legacy-natives-linux/lwjgl-platform-legacy-natives-linux.jar',
                   jinput + '.jar', jinput + '-natives-linux.jar', 'versions/fabric/fabric.jar']
        self.command[3] = os.pathsep.join(str(self.root / entry) for entry in entries)
        expected = ['libraries/loader.jar', lwjgl + 'legacy/lwjgl-platform-legacy-natives-linux.jar',
                    jinput + '-natives-linux.jar', 'versions/base/base.jar']
        resolved = resolve_fabric_command(self.root, 'fabric', self.command)
        self.assertEqual(resolved[:3] + resolved[4:], self.command[:3] + self.command[4:])
        self.assertEqual(resolved[3].split(os.pathsep), [str(self.root / entry) for entry in expected])

    def test_loader_profile_timestamps_do_not_change_runtime_identity(self):
        lock = capture_runtime(self.root, 'fabric', self.command)
        path = self.root / 'versions/fabric/fabric.json'
        profile = json.loads(path.read_text())
        profile['time'] = '2026-09-28T15:06:18+0000'
        profile['releaseTime'] = profile['time']
        path.write_text(json.dumps(profile))
        verify_runtime(self.root, 'fabric', self.command, lock)
        profile['libraries'] = [{'name': 'different:library:1.0'}]
        path.write_text(json.dumps(profile))
        with self.assertRaises(ValueError):
            verify_runtime(self.root, 'fabric', self.command, lock)

    def test_existing_schema_one_lock_uses_original_profile_hash(self):
        lock = capture_runtime(self.root, 'fabric', self.command)
        lock.pop('profileTimestampFieldsExcluded')
        path = self.root / 'versions/fabric/fabric.json'
        lock['files']['versions/fabric/fabric.json'] = hashlib.sha256(path.read_bytes()).hexdigest()
        verify_runtime(self.root, 'fabric', self.command, lock)

        profile = json.loads(path.read_text())
        profile['time'] = '2026-09-28T15:06:18+0000'
        path.write_text(json.dumps(profile))
        with self.assertRaises(ValueError):
            verify_runtime(self.root, 'fabric', self.command, lock)

    def test_unknown_profile_hash_policy_fails(self):
        lock = capture_runtime(self.root, 'fabric', self.command)
        lock['profileTimestampFieldsExcluded'] = ['releaseTime']
        with self.assertRaises(ValueError):
            verify_runtime(self.root, 'fabric', self.command, lock)

    def test_changed_library_metadata_native_and_added_native_fail(self):
        for name in ('libraries/loader.jar', 'versions/base/base.json',
                     'versions/base/natives/libtest.so', 'versions/base/natives/extra.so'):
            with self.subTest(name=name):
                lock = capture_runtime(self.root, 'fabric', self.command)
                path = self.root / name
                previous = path.read_bytes() if path.exists() else None
                path.write_text('{}' if name.endswith('.json') else 'changed')
                with self.assertRaises(ValueError):
                    verify_runtime(self.root, 'fabric', self.command, lock)
                if previous is None:
                    path.unlink()
                else:
                    path.write_bytes(previous)

    def test_reordered_classpath_fails(self):
        lock = capture_runtime(self.root, 'fabric', self.command)
        command = list(self.command)
        command[3] = os.pathsep.join(reversed(command[3].split(os.pathsep)))
        with self.assertRaises(ValueError):
            verify_runtime(self.root, 'fabric', command, lock)

    def test_profile_cycle_fails(self):
        (self.root / 'versions/base/base.json').write_text(
            json.dumps({'id': 'base', 'inheritsFrom': 'fabric'}))
        with self.assertRaises(ValueError):
            capture_runtime(self.root, 'fabric', self.command)

    def test_missing_and_external_classpath_fail(self):
        for path in (self.root / 'missing.jar', self.root.parent / 'external.jar'):
            command = list(self.command)
            command[3] = str(path)
            with self.assertRaises((ValueError, FileNotFoundError)):
                capture_runtime(self.root, 'fabric', command)


if __name__ == '__main__':
    unittest.main()

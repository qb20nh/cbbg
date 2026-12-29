import copy
import hashlib
import io
import json
from pathlib import Path
import sys
import tempfile
import types
import unittest
import zipfile
from unittest.mock import patch

import install_fabric_parity_runtime as installer
from install_fabric_parity_runtime import validate_profile
from runtime_catalog import load_catalog, select_targets


class FabricProfileTests(unittest.TestCase):
    def setUp(self):
        self.target = {"minecraft": "26.3", "dependencies": {"loader": "0.19.5"}}
        self.profile = {
            "id": "fabric-loader-0.19.5-26.3",
            "inheritsFrom": "26.3",
            "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
            "libraries": [{"name": "net.fabricmc:fabric-loader:0.19.5"}],
        }

    def test_quilt_locks_match_catalog_and_loader_classpath(self):
        root = Path(__file__).resolve().parents[2] / 'runtime-locks'
        targets = [target for target in select_targets(load_catalog()) if target['loader'] == 'quilt']
        self.assertTrue(targets)
        for target in targets:
            with self.subTest(target=target['id']):
                lock = json.loads((root / (target['id'] + '-linux-x86_64.json')).read_text())
                minecraft = target['minecraft']
                pins = target['dependencies']
                loader = pins['loader']
                self.assertEqual(lock['profile'], installer.loader_profile(target))
                self.assertEqual(lock['profiles'], [lock['profile'], minecraft])
                self.assertFalse(any('/natives/META-INF/' in path for path in lock['files']))
                first = lock['classpath'][0]
                self.assertEqual(first, f'libraries/org/quiltmc/quilt-loader/{loader}/quilt-loader-{loader}.jar')
                self.assertEqual(lock['files'][first], pins['loaderSha256'])
                self.assertFalse(any('/fabric-loader/' in path for path in lock['classpath']))
                intermediary = [path for path in lock['classpath'] if '/intermediary/' in path]
                expected = f'libraries/net/fabricmc/intermediary/{minecraft}/intermediary-{minecraft}-v2.jar'
                self.assertEqual(intermediary, [expected] if minecraft.startswith('1.') else [])

    def test_quilt_profile_uses_verified_loader_metadata_and_runtime_version(self):
        metadata = {'mainClass': {'client': 'org.quiltmc.loader.impl.launch.knot.KnotClient'},
                    'libraries': {'common': [{'name': 'test:common:1', 'url': 'https://maven.fabricmc.net/'}],
                                  'client': [{'name': 'test:client:1', 'url': installer.QUILT_MAVEN}],
                                  'server': [{'name': 'test:server:1'}]}}
        with io.BytesIO() as data:
            with zipfile.ZipFile(data, 'w') as jar:
                jar.writestr('quilt_installer.json', json.dumps(metadata))
            content = data.getvalue()
        for minecraft in ('1.20.1', '26.1.2'):
            target = {'minecraft': minecraft, 'loader': 'quilt',
                      'dependencies': {'loader': '0.30.2', 'loaderSha256': hashlib.sha256(content).hexdigest()}}
            profile = installer.quilt_profile(target, content)
            self.assertEqual(validate_profile(profile, target), 'quilt-loader-0.30.2-' + minecraft)
            self.assertEqual(profile['inheritsFrom'], minecraft)
            names = ['org.quiltmc:quilt-loader:0.30.2', 'test:common:1', 'test:client:1']
            if minecraft == '1.20.1':
                names.append('net.fabricmc:intermediary:1.20.1:v2')
            self.assertEqual([lib['name'] for lib in profile['libraries']], names)
            with self.assertRaisesRegex(ValueError, 'checksum'):
                installer.quilt_profile(target, b'corrupt')
            with self.assertRaisesRegex(ValueError, 'identity mismatch'):
                validate_profile(dict(profile, mainClass=self.profile['mainClass']), target)

    def test_matching_profile(self):
        self.assertEqual(validate_profile(self.profile, self.target), self.profile["id"])

    def test_each_26_1_patch_uses_its_own_runtime_profile(self):
        catalog = load_catalog()
        for target_id in ('26.1-fabric', '26.1.1-fabric', '26.1.2-fabric'):
            with self.subTest(target=target_id), tempfile.TemporaryDirectory() as temp:
                target = select_targets(catalog, target_id)[0]
                identity = 'fabric-loader-0.19.5-' + target['minecraft']
                profile = dict(self.profile, id=identity, inheritsFrom=target['minecraft'])
                content = json.dumps(profile).encode()
                # skipcq: PYL-W0640
                response = types.SimpleNamespace(content=content, json=lambda: profile,
                                                 raise_for_status=lambda: None)
                requests = types.ModuleType('requests')
                urls = []
                # skipcq: PYL-W0640
                requests.get = lambda url, timeout: (urls.append(url), response)[1]
                install = types.ModuleType('minecraft_launcher_lib.install')
                runtime = Path(temp) / 'runtime'

                # skipcq: PYL-W0613
                def install_version(selected, location, callback):
                    # skipcq: PYL-W0640
                    self.assertEqual(selected, identity)
                    pending = json.loads((location / 'cbbg-install-receipt.json').read_text())
                    self.assertEqual((pending['target'], pending['profile'], pending['installed']),
                                     # skipcq: PYL-W0640
                                     (target_id, identity, False))
                    jar = location / 'libraries/net/fabricmc/fabric-loader/0.19.5/fabric-loader-0.19.5.jar'
                    jar.parent.mkdir(parents=True)
                    jar.write_bytes(b'loader')

                install.install_minecraft_version = install_version
                with (patch.object(sys, 'argv', ['installer', '--target', target_id,
                                                '--runtime', str(runtime)]),
                      patch.object(installer, 'version', return_value='8.0'),
                      patch.dict(sys.modules, {'requests': requests,
                                                'minecraft_launcher_lib': types.ModuleType('minecraft_launcher_lib'),
                                                'minecraft_launcher_lib.install': install}),
                      patch.object(installer, 'fabric_command', return_value=['java']),
                      patch.object(installer, 'capture_runtime', return_value={'fixture': True})):
                    installer.main()
                self.assertEqual(urls, ['https://meta.fabricmc.net/v2/versions/loader/'
                                        + target['minecraft'] + '/0.19.5/profile/json'])
                receipt = json.loads((runtime / 'cbbg-install-receipt.json').read_text())
                self.assertEqual((receipt['target'], receipt['profile'], receipt['installed']),
                                 (target_id, identity, True))

    def test_explicit_loader_does_not_change_catalog_target(self):
        profile = copy.deepcopy(self.profile)
        profile['id'] = 'fabric-loader-0.19.3-26.3'
        profile['libraries'] = [{'name': 'net.fabricmc:fabric-loader:0.19.3'}]
        self.assertEqual(validate_profile(profile, self.target, '0.19.3'), profile['id'])
        self.assertEqual(self.target['dependencies']['loader'], '0.19.5')
        with self.assertRaises(ValueError):
            validate_profile(profile, self.target, '0.19.4')

    def test_locked_parent_uses_exact_package_for_every_loader(self):
        packages = {}
        root = Path(__file__).resolve().parents[2] / 'runtime-locks'
        for path in root.glob('*-linux-x86_64.json'):
            if not path.name.endswith(('-fabric-linux-x86_64.json', '-quilt-linux-x86_64.json')):
                continue
            minecraft = path.name.split('-')[0]
            files = json.loads(path.read_bytes())['files']
            if minecraft in ('1.16.5', '1.18.2'):
                self.assertFalse(any('/natives/META-INF/' in name for name in files), path.name)
            digest = files[f'versions/{minecraft}/{minecraft}.json']
            with self.subTest(lock=path.name):
                package = installer.MOJANG_PACKAGES[digest]
                self.assertRegex(package, '^[a-f0-9]{40}$')
                packages[path.name] = package
        self.assertNotEqual(packages['26.3-fabric-linux-x86_64.json'], packages['26.3-quilt-linux-x86_64.json'])

    def test_library_batches_serialize_writes_to_the_same_base_jar(self):
        base = {'name': 'org.lwjgl:lwjgl-opengl:3.2.2'}
        native = dict(base, natives={'linux': 'natives-linux'})
        classified = {'name': base['name'] + ':natives-linux'}
        other = {'name': 'org.lwjgl:lwjgl-openal:3.2.2'}
        libraries = [base, native, other, classified]
        self.assertEqual([[base, other], [native], [classified]], installer.library_batches(libraries))
        self.assertEqual([base, native, other, classified], libraries)

    def test_native_extraction_preserves_explicit_rules_and_other_libraries(self):
        for loader, parent, exclude in [('quilt-loader-1', '26.3', True), ('fabric-loader-1', '1.16.5', True),
                                        ('fabric-loader-1', '1.18.2', True), ('fabric-loader-1', '26.3', False)]:
            with self.subTest(loader=loader, parent=parent):
                native = {'natives': {'linux': 'natives-linux'}, 'downloads': {}}
                explicit = dict(native, extract={'exclude': ['custom/']})
                libraries = [native, explicit, {'downloads': {}}, {'natives': native['natives']}]
                original = copy.deepcopy(libraries)
                installer.configure_native_extraction(libraries, loader, parent)
                if exclude:
                    original[0]['extract'] = {'exclude': ['META-INF/']}
                self.assertEqual(original, libraries)

    def test_parent_checked_before_use(self):
        digest = hashlib.sha256(b'{}').hexdigest()
        download = unittest.mock.Mock()
        with (tempfile.TemporaryDirectory() as directory,
              patch.dict(installer.MOJANG_PACKAGES, {digest: 'a' * 40})):
            path = Path(directory) / '26.3.json'
            with self.assertRaisesRegex(ValueError, 'No pinned Mojang package'):
                installer.download_locked_metadata(path, '0' * 64, download, {})
            download.assert_not_called()
            path.write_bytes(b'changed')
            with self.assertRaisesRegex(ValueError, 'Runtime checksum mismatch'):
                installer.download_locked_metadata(path, digest, download, {})
            download.assert_called_once_with('https://piston-meta.mojang.com/v1/packages/' + 'a' * 40 + '/26.3.json',
                                             str(path), {}, sha1='a' * 40)
            path.write_bytes(b'{}')
            self.assertEqual({}, installer.download_locked_metadata(path, digest, download, {}))

    def test_fabric_lock_is_optional_and_requires_catalog_loader(self):
        args = ['--target', '26.3-fabric', '--runtime', 'runtime']
        self.assertFalse(installer.parse_installation_options(args)[2])
        args.extend(['--runtime-lock', 'lock.json'])
        self.assertTrue(installer.parse_installation_options(args)[2])
        args.extend(['--loader-version', '0.18.3'])
        with patch('sys.stderr', io.StringIO()), self.assertRaises(SystemExit):
            installer.parse_installation_options(args)

    def test_legacy_install_resumes_only_the_same_locked_profile(self):
        target = {'id': '1.7.10-legacy-fabric', 'loader': 'legacy-fabric', 'minecraft': '1.7.10',
                  'dependencies': {'loader': '0.18.3'}}
        profile_id = 'fabric-loader-0.18.3-1.7.10'
        profile = dict(self.profile, id=profile_id, inheritsFrom='1.7.10', time='first',
                       libraries=[{'name': 'net.fabricmc:fabric-loader:0.18.3'}])
        profile_name = f'versions/{profile_id}/{profile_id}.json'
        lwjgl = [{'name': f'org.lwjgl.lwjgl:{name}:2.9.4+legacyfabric.18',
                  'url': 'https://maven.legacyfabric.net/'} for name in ('lwjgl', 'lwjgl_util', 'lwjgl-platform')]
        lwjgl[-1].update(extract={'exclude': ['META-INF/']},
                         natives={'linux': 'natives-linux', 'osx': 'natives-osx', 'windows': 'natives-windows'})
        profile['libraries'].extend(lwjgl)
        response = types.SimpleNamespace(content=json.dumps(profile).encode(), json=lambda: profile,
                                         raise_for_status=lambda: None)
        requests = types.ModuleType('requests')
        requests.get = unittest.mock.Mock(return_value=response)
        install = types.ModuleType('minecraft_launcher_lib.install')
        install.install_minecraft_version = unittest.mock.Mock()
        with tempfile.TemporaryDirectory() as temp:
            runtime = Path(temp) / 'runtime'
            lock = Path(temp) / 'lock.json'
            lock.write_text(json.dumps({'profile': profile_id,
                'profileTimestampFieldsExcluded': ['time', 'releaseTime'],
                'files': {profile_name: installer.profile_sha256(response.content, exclude_timestamps=True),
                          'libraries/org/lwjgl/lwjgl/lwjgl/2.9.4+legacyfabric.18/lwjgl-2.9.4+legacyfabric.18.jar':
                              '1' * 64}}))
            running = ['installer', '--target', target['id'], '--runtime', str(runtime), '--runtime-lock', str(lock)]
            with (patch.object(sys, 'argv', running),
                  patch.object(installer, 'version', return_value='8.0'),
                  patch.object(installer, 'select_targets', return_value=[target]),
                  patch.dict(sys.modules, {'requests': requests,
                                            'minecraft_launcher_lib': types.ModuleType('minecraft_launcher_lib'),
                                            'minecraft_launcher_lib.install': install}),
                  patch.object(installer, 'install_locked', side_effect=OSError('download interrupted')) as stage):
                with self.assertRaisesRegex(OSError, 'interrupted'):
                    installer.main()
                requests.get.assert_called_once_with(
                    'https://meta.legacyfabric.net/v2/versions/loader/1.7.10/0.18.3/profile/json', timeout=30)
                receipt = runtime / 'cbbg-install-receipt.json'
                self.assertFalse(json.loads(receipt.read_bytes())['installed'])
                running.append('--resume')
                shared = Path(temp) / 'shared'
                shared.mkdir()
                (runtime / 'assets').symlink_to(shared, target_is_directory=True)
                with self.assertRaisesRegex(ValueError, 'shared asset indexes'):
                    installer.main()
                (runtime / 'assets').unlink()
                profile['time'] = 'updated by the server'
                # Legacy Meta can omit the entire LWJGL section when the game manifest is unavailable.
                del profile['libraries'][-3:]
                response.content = json.dumps(profile).encode()
                with self.assertRaisesRegex(OSError, 'interrupted'):
                    installer.main()
                self.assertEqual(2, stage.call_count)
                self.assertEqual(lwjgl, stage.call_args.args[1]['libraries'][-3:])
                self.assertEqual(lwjgl, json.loads((runtime / profile_name).read_bytes())['libraries'][-3:])
                for extra in (lwjgl[0], {'name': 'test:changed:1'}):
                    profile['libraries'].append(extra)
                    response.content = json.dumps(profile).encode()
                    with self.assertRaisesRegex(ValueError, 'differs from the runtime lock'):
                        installer.main()
                    self.assertEqual(2, stage.call_count)
                    profile['libraries'].pop()
                response.content = json.dumps(profile).encode()
                loader = runtime / 'libraries/net/fabricmc/fabric-loader/0.18.3/fabric-loader-0.18.3.jar'
                loader.parent.mkdir(parents=True)
                loader.write_bytes(b'loader')
                stage.side_effect = None
                installer.main()
                self.assertEqual(lock.read_bytes(), (runtime / 'cbbg-runtime-lock.json').read_bytes())
                saved = json.loads(receipt.read_bytes())
                self.assertEqual(saved['expectedRuntimeLockSha256'], saved['runtimeLockSha256'])
            install.install_minecraft_version.assert_not_called()

    def test_shared_runtime_keeps_same_named_indexes_local(self):
        with tempfile.TemporaryDirectory() as temp:
            shared = Path(temp) / 'shared'
            (shared / 'assets').mkdir(parents=True)
            (shared / 'libraries').mkdir()
            fabric, quilt = Path(temp) / 'fabric', Path(temp) / 'quilt'
            for runtime in (fabric, quilt):
                runtime.mkdir()
                installer.link_shared_runtime(runtime, shared)
                (runtime / 'assets/indexes').mkdir()
                (runtime / 'assets/indexes/34.json').write_text(runtime.name)
            self.assertTrue((fabric / 'libraries').samefile(quilt / 'libraries'))
            self.assertTrue((fabric / 'assets/objects').samefile(quilt / 'assets/objects'))
            self.assertEqual((fabric / 'assets/indexes/34.json').read_text(), 'fabric')
            self.assertEqual((quilt / 'assets/indexes/34.json').read_text(), 'quilt')
            self.assertFalse((shared / 'assets/indexes').exists())

    def test_wrong_runtime_identity(self):
        for key in ("id", "inheritsFrom", "mainClass"):
            with self.subTest(key=key):
                profile = dict(self.profile, **{key: "wrong"})
                with self.assertRaises(ValueError):
                    validate_profile(profile, self.target)

    def test_wrong_missing_or_duplicate_loader(self):
        for libraries in ([], [{"name": "net.fabricmc:fabric-loader:0.19.4"}],
                          self.profile["libraries"] * 2):
            with self.subTest(libraries=libraries):
                profile = copy.deepcopy(self.profile)
                profile["libraries"] = libraries
                with self.assertRaises(ValueError):
                    validate_profile(profile, self.target)


if __name__ == "__main__":
    unittest.main()

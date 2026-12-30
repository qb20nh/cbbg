import json
import os
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile, ZipInfo

from forge_runtime_lock import (
    FORGE_BOOTSTRAP, FORGE_CLIENT_TARGET, NEOFORGE_CLIENT, capture_runtime, launchwrapper_command, verify_runtime,
)


class ForgeRuntimeLockTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.runtime = Path(temporary.name)
        self.profile = '1.20.1-forge-47.4.23'
        self.profile_json = f'versions/{self.profile}/{self.profile}.json'
        self.profile_jar = f'versions/{self.profile}/{self.profile}.jar'
        self.metadata = {'id': self.profile, 'inheritsFrom': '1.20.1', 'time': 'old'}
        self.write(self.profile_json, json.dumps(self.metadata))
        self.write('versions/1.20.1/1.20.1.json', json.dumps({'id': '1.20.1'}))
        for name in ('bootstrap.jar', 'module-one.jar', 'module-two.jar', 'patched-client.jar'):
            self.write('libraries/' + name, name)
        self.installer = self.runtime / 'installer.jar'
        with ZipFile(self.installer, 'w') as archive:
            archive.writestr('version.json', json.dumps(self.metadata))
        self.command = [
            'java', '-cp', self.paths('libraries/bootstrap.jar', self.profile_jar),
            '-p', self.paths('libraries/module-one.jar', 'libraries/module-two.jar'),
            '-DlibraryDirectory=' + str(self.runtime / 'libraries'), 'Main',
            '--accessToken', 'must-not-be-recorded',
        ]
        self.lock = capture_runtime(self.runtime, self.profile, self.command, self.installer)

    def paths(self, *names):
        return os.pathsep.join(str(self.runtime / name) for name in names)

    def write(self, name, contents):
        path = self.runtime / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(contents, encoding='utf-8')

    def verify(self):
        verify_runtime(self.runtime, self.profile, self.command, self.installer, self.lock)

    def test_launchwrapper_resolves_only_native_placeholders(self):
        version = '1.12.2'
        self.metadata['inheritsFrom'] = version
        self.write(self.profile_json, json.dumps(self.metadata))
        libraries = [{'name': 'org.example:platform:1', 'natives': {'linux': 'natives-linux'}},
                     {'name': 'org.example:regular:1', 'natives': {'linux': 'natives-linux'},
                      'downloads': {'artifact': {'path': 'regular.jar'}}}]
        self.write(f'versions/{version}/{version}.json', json.dumps({'id': version, 'libraries': libraries}))
        regular = 'libraries/org/example/regular/1/regular-1.jar'
        placeholder = 'libraries/org/example/platform/1/platform-1.jar'
        command = ['java', '-Djava.library.path=old', '-cp', self.paths(placeholder, regular)]
        resolved = launchwrapper_command(self.runtime, self.profile, command)
        self.assertEqual(resolved[1], '-Djava.library.path=' + self.paths('versions/1.12.2/natives'))
        self.assertEqual(resolved[3], self.paths(regular))

    def test_launchwrapper_resolves_absent_inherited_client_jar(self):
        profile = '1.12.2-forge-14.23.5.2864'
        parent = 'versions/1.12.2/1.12.2.jar'
        child = f'versions/{profile}/{profile}.jar'
        self.write('versions/1.12.2/1.12.2.json', json.dumps({'id': '1.12.2', 'libraries': []}))
        self.write(f'versions/{profile}/{profile}.json', json.dumps({'id': profile, 'inheritsFrom': '1.12.2'}))
        self.write(parent, 'Minecraft')
        command = ['java', '-cp', self.paths('libraries/other.jar', child)]
        resolved = launchwrapper_command(self.runtime, profile, command)
        self.assertEqual(resolved[2], self.paths('libraries/other.jar', parent))
        self.assertEqual(launchwrapper_command(self.runtime, profile, resolved), resolved)
        both = ['java', '-cp', self.paths(child, parent)]
        self.assertEqual(launchwrapper_command(self.runtime, profile, both), both)
        self.write(child, 'Installed client')
        self.assertEqual(launchwrapper_command(self.runtime, profile, command), command)

    def test_launchwrapper_preserves_explicit_client_and_dangling_symlink(self):
        profile = '1.12.2-forge-14.23.5.2864'
        child = f'versions/{profile}/{profile}.jar'
        self.write('versions/1.12.2/1.12.2.json', json.dumps({'id': '1.12.2', 'libraries': []}))
        command = ['java', '-cp', self.paths(child)]
        for fields in ({'jar': profile}, {'downloads': {}}, {}):
            with self.subTest(fields=fields):
                metadata = {'id': profile, 'inheritsFrom': '1.12.2', **fields}
                self.write(f'versions/{profile}/{profile}.json', json.dumps(metadata))
                if not fields:
                    (self.runtime / child).symlink_to('missing.jar')
                self.assertEqual(launchwrapper_command(self.runtime, profile, command), command)

    def test_launchwrapper_locks_native_files_and_requires_exact_tweaker(self):
        launcher = 'net.minecraft.launchwrapper.Launch'
        for version, prefix in [('1.7.10', 'cpw.mods'), ('1.12.2', 'net.minecraftforge')]:
            tweaker = prefix + '.fml.common.launcher.FMLTweaker'
            profile = version + '-forge'
            native = f'versions/{version}/natives'
            metadata = dict(id=profile, inheritsFrom=version, mainClass=launcher,
                            minecraftArguments='--tweakClass ' + tweaker)
            self.write(f'versions/{profile}/{profile}.json', json.dumps(metadata))
            self.write(f'versions/{version}/{version}.json', json.dumps({'id': version}))
            self.write(native + '/liblwjgl64.so', 'lwjgl')
            with ZipFile(self.installer, 'w') as archive:
                archive.writestr('install_profile.json', json.dumps({'versionInfo': metadata}))
            command = ['java', '-Djava.library.path=' + self.paths(native),
                       '-cp', self.paths('libraries/bootstrap.jar'), launcher, '--tweakClass', tweaker]
            lock = capture_runtime(self.runtime, profile, command, self.installer)
            self.assertIn(native + '/liblwjgl64.so', lock['files'])
            self.assertEqual(lock['modulePath'], [])
            verify_runtime(self.runtime, profile, command, self.installer, lock)
            if version == '1.12.2':
                # Later 1.12.2 installers use a separate profile even with LaunchWrapper.
                with ZipFile(self.installer, 'w') as archive:
                    archive.writestr('install_profile.json', json.dumps({'json': '/version.json', 'version': 'other'}))
                    archive.writestr('version.json', json.dumps(metadata))
                with self.assertRaisesRegex(ValueError, 'Unexpected Forge LaunchWrapper installer profile'):
                    capture_runtime(self.runtime, profile, command, self.installer)
                with ZipFile(self.installer, 'w') as archive:
                    archive.writestr('install_profile.json', json.dumps({'json': '/version.json', 'version': profile}))
                    archive.writestr('version.json', json.dumps(metadata))
                with self.assertRaisesRegex(ValueError, 'inputs differ'):
                    verify_runtime(self.runtime, profile, command, self.installer, lock)
                lock = capture_runtime(self.runtime, profile, command, self.installer)
                verify_runtime(self.runtime, profile, command, self.installer, lock)
            for invalid in (command[:-1] + ['other'], command + ['--tweakClass', tweaker],
                            command + ['--tweakClass=other'], command + [command[1]],
                            command[:1] + command[2:], command[:1] + command[2:] + [command[1]],
                            command + ['-p', self.paths('module')]):
                with self.subTest(command=invalid), self.assertRaises(ValueError):
                    verify_runtime(self.runtime, profile, invalid, self.installer, lock)
            self.write(native + '/liblwjgl64.so', 'changed')
            with self.assertRaisesRegex(ValueError, 'inputs differ'):
                verify_runtime(self.runtime, profile, command, self.installer, lock)

    def test_round_trip_keeps_modules_and_locks_runtime_only_jars(self):
        self.assertNotIn('must-not-be-recorded', json.dumps(self.lock))
        self.assertEqual(self.lock['absentClasspathEntries'], [self.profile_jar])
        self.assertEqual(self.lock['modulePath'], ['libraries/module-one.jar', 'libraries/module-two.jar'])
        self.assertIn('libraries/patched-client.jar', self.lock['files'])
        self.verify()

    def test_rejects_changes_to_runtime_only_jar(self):
        self.write('libraries/patched-client.jar', 'changed')
        with self.assertRaisesRegex(ValueError, 'inputs differ'):
            self.verify()

    def test_neoforge_bootstrap_preserves_module_paths_and_identifies_the_loader(self):
        profile = 'neoforge-21.1.268'
        launcher = 'cpw.mods.bootstraplauncher.BootstrapLauncher'
        game = ['--fml.neoForgeVersion', '21.1.268', '--launchTarget', 'forgeclient']
        metadata = dict(id=profile, inheritsFrom='1.21.1', mainClass=launcher, arguments={'game': game})
        self.write(f'versions/{profile}/{profile}.json', json.dumps(metadata))
        self.write('versions/1.21.1/1.21.1.json', json.dumps({'id': '1.21.1'}))
        with ZipFile(self.installer, 'w') as archive:
            archive.writestr('version.json', json.dumps(metadata))
        command = [*self.command[:6], launcher, *game]
        command[2] = self.paths('libraries/bootstrap.jar', f'versions/{profile}/{profile}.jar')
        lock = capture_runtime(self.runtime, profile, command, self.installer)
        self.assertEqual(lock['scope'], 'neoforge-installed-libraries')
        self.assertEqual(lock['modulePath'], self.lock['modulePath'])
        self.assertEqual(lock['absentClasspathEntries'], [f'versions/{profile}/{profile}.jar'])
        self.assertIn('libraries/patched-client.jar', lock['files'])
        verify_runtime(self.runtime, profile, command, self.installer, lock)
        for invalid in (command[:-1] + ['forgeserver'], command[:-1], command + game,
                        command[:-3] + ['21.1.267', *game[-2:]], command[:6] + ['Main', *game]):
            with self.subTest(command=invalid), self.assertRaisesRegex(ValueError, 'NeoForge'):
                verify_runtime(self.runtime, profile, invalid, self.installer, lock)

    def test_neoforge_locks_its_classpath_and_rejects_bootstrap_changes(self):
        metadata = dict(self.metadata, mainClass=NEOFORGE_CLIENT)
        self.write(self.profile_json, json.dumps(metadata))
        with ZipFile(self.installer, 'w') as archive:
            archive.writestr('version.json', json.dumps(metadata))
        command = self.command[:3] + [self.command[5], NEOFORGE_CLIENT]
        lock = capture_runtime(self.runtime, self.profile, command, self.installer)
        self.assertEqual(lock['scope'], 'neoforge-installed-libraries')
        self.assertEqual(lock['classpath'], ['libraries/bootstrap.jar'])
        self.assertEqual(lock['modulePath'], [])
        self.assertEqual(lock['absentClasspathEntries'], [self.profile_jar])
        command[2] = self.paths('libraries/bootstrap.jar')
        verify_runtime(self.runtime, self.profile, command, self.installer, lock)
        with self.assertRaisesRegex(ValueError, 'Unexpected modern NeoForge launcher command'):
            capture_runtime(self.runtime, self.profile, command[:-1] + ['WrongClient'], self.installer)
        with self.assertRaisesRegex(ValueError, 'Unexpected modern NeoForge launcher command'):
            capture_runtime(self.runtime, self.profile, command + ['-p', self.paths('libraries/module-one.jar')],
                            self.installer)

    def test_rejects_module_order_change(self):
        self.command[4] = self.paths('libraries/module-two.jar', 'libraries/module-one.jar')
        with self.assertRaisesRegex(ValueError, 'inputs differ'):
            self.verify()

    def forge_1165(self):
        launcher = 'cpw.mods.modlauncher.Launcher'
        profile = '1.16.5-forge-36.2.42'
        game = ['--launchTarget', 'fmlclient', '--fml.forgeVersion', '36.2.42',
                '--fml.mcVersion', '1.16.5', '--fml.forgeGroup', 'net.minecraftforge',
                '--fml.mcpVersion', '20210115.111550']
        metadata = {'id': profile, 'inheritsFrom': '1.16.5', 'mainClass': launcher, 'arguments': {'game': game}}
        self.write('versions/1.16.5/1.16.5.json', json.dumps({'id': '1.16.5'}))
        self.write(f'versions/{profile}/{profile}.json', json.dumps(metadata))
        with ZipFile(self.installer, 'w') as archive:
            archive.writestr('version.json', json.dumps(metadata))
        command = ['java', '-cp', self.paths('libraries/bootstrap.jar'), launcher, *game]
        return profile, command

    def test_forge_1165_uses_the_installed_classpath_and_client_arguments(self):
        profile, command = self.forge_1165()
        launcher = command[3]
        lock = capture_runtime(self.runtime, profile, command, self.installer)
        self.assertEqual(lock['modulePath'], [])
        self.assertEqual(lock['scope'], 'forge-installed-libraries')
        self.assertIn('libraries/patched-client.jar', lock['files'])
        verify_runtime(self.runtime, profile, command, self.installer, lock)
        for invalid in (command + ['--module-path=extra'], command + [self.command[5]],
                        command + ['--launchTarget', 'fmlclient'], command + ['--launchTarget=fmlserver'],
                        command[:-1] + ['wrong'],
                        command[:5] + ['fmlserver'] + command[6:], command + [launcher]):
            with self.subTest(command=invalid), self.assertRaises(ValueError):
                verify_runtime(self.runtime, profile, invalid, self.installer, lock)

    def test_only_off_classpath_1165_srg_jar_ignores_installer_timestamps(self):
        profile, command = self.forge_1165()
        name = 'libraries/net/minecraft/client/1.16.5-20210115.111550/client-1.16.5-20210115.111550-srg.jar'
        jar = self.runtime / name
        jar.parent.mkdir(parents=True)

        def write_jar(year, payload=b'class bytes', comment=b''):
            with ZipFile(jar, 'w') as archive:
                for entry in ('A.class', 'nested/B.class'):
                    archive.writestr(ZipInfo(entry, (year, 1, 1, 0, 0, 0)), payload)
                archive.comment = comment

        write_jar(2025)
        lock = capture_runtime(self.runtime, profile, command, self.installer)
        self.assertIn(name, lock['files'])
        launched = list(command)
        launched[2] += os.pathsep + str(jar)
        launched_lock = capture_runtime(self.runtime, profile, launched, self.installer)
        write_jar(2026)
        verify_runtime(self.runtime, profile, command, self.installer, lock)
        with self.assertRaises(ValueError):
            verify_runtime(self.runtime, profile, launched, self.installer, launched_lock)
        malformed = bytearray(jar.read_bytes())
        malformed[10] ^= 1  # The local DOS time must agree with the central directory.
        jar.write_bytes(malformed)
        with self.assertRaisesRegex(ValueError, 'Inconsistent SpecialSource'):
            capture_runtime(self.runtime, profile, command, self.installer)
        for changes in ({'payload': b'changed'}, {'comment': b'unexpected'}):
            write_jar(2026, **changes)
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                verify_runtime(self.runtime, profile, command, self.installer, lock)

    def test_modern_forge_locks_classpath_bootstrap_and_client_target(self):
        metadata = dict(self.metadata, mainClass=FORGE_BOOTSTRAP)
        self.write(self.profile_json, json.dumps(metadata))
        with ZipFile(self.installer, 'w') as archive:
            archive.writestr('version.json', json.dumps(metadata))
        command = self.command[:3] + [FORGE_BOOTSTRAP, '--launchTarget', FORGE_CLIENT_TARGET]
        lock = capture_runtime(self.runtime, self.profile, command, self.installer)
        self.assertEqual(lock['scope'], 'forge-installed-libraries')
        self.assertEqual(lock['modulePath'], [])
        self.assertEqual(lock['classpath'], ['libraries/bootstrap.jar', self.profile_jar])
        self.assertEqual(lock['absentClasspathEntries'], [self.profile_jar])
        verify_runtime(self.runtime, self.profile, command, self.installer, lock)
        with self.assertRaisesRegex(ValueError, 'Unexpected modern Forge client launch target'):
            capture_runtime(self.runtime, self.profile, command[:-1] + ['forge_server'], self.installer)
        with self.assertRaisesRegex(ValueError, 'Unexpected modern Forge launcher command'):
            capture_runtime(self.runtime, self.profile, command + ['-p', self.paths('libraries/module-one.jar')],
                            self.installer)
        with self.assertRaisesRegex(ValueError, 'Expected the installed libraries directory'):
            capture_runtime(self.runtime, self.profile, command + [self.command[5]], self.installer)

    def test_rejects_new_jar_at_absent_classpath_entry(self):
        self.write(self.profile_jar, 'unexpected')
        with self.assertRaisesRegex(ValueError, 'inputs differ'):
            self.verify()

    def test_rejects_additional_and_missing_libraries(self):
        self.write('libraries/extra.jar', 'unexpected')
        with self.assertRaisesRegex(ValueError, 'inputs differ'):
            self.verify()
        (self.runtime / 'libraries/extra.jar').unlink()
        (self.runtime / 'libraries/patched-client.jar').unlink()
        with self.assertRaisesRegex(ValueError, 'inputs differ'):
            self.verify()

    def test_only_loader_profile_timestamps_are_ignored(self):
        self.write(self.profile_json, json.dumps(dict(self.metadata, time='new', releaseTime='new')))
        self.verify()
        self.write(self.profile_json, json.dumps(dict(self.metadata, mainClass='changed')))
        with self.assertRaisesRegex(ValueError, 'inputs differ'):
            self.verify()

    def test_rejects_changed_installer_bytes(self):
        with ZipFile(self.installer, 'a') as archive:
            archive.writestr('unexpected', 'changed')
        with self.assertRaisesRegex(ValueError, 'inputs differ'):
            self.verify()

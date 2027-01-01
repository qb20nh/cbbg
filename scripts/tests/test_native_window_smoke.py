from hashlib import sha1
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
from zipfile import ZipFile

from native_window_smoke import DRIVER_CLASS, TARGETS, command_for, launch_environment, observe, run


LOG = [
    'CBBG_SMOKE_SETTINGS_OK',
    'CBBG_SMOKE_BACKEND OpenGL (Intel(R) Corporation)',
    'CBBG_SMOKE_WORLD_OK format=RGBA16_FLOAT ditherAdvances=24',
    'CBBG_SMOKE_DISABLED_OK format=RGBA8_UNORM ditherAdvances=0',
    'CBBG_SMOKE_REENABLED_OK format=RGBA16_FLOAT ditherAdvances=25',
]


def formatted(lines):
    return '\n'.join('[Render thread/INFO]: ' + line for line in lines)


class NativeWindowSmokeTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(TemporaryDirectory()))

    def test_reports_window_startup_failure_even_if_client_exits_zero(self):
        failure = ('com.mojang.blaze3d.platform.Window$WindowInitFailed: GLFW error 65540: Vulkan: '
                   'Window surface creation requires the window to have the client API set to GLFW_NO_API')
        with self.assertRaisesRegex(ValueError, 'GLFW error 65540: Vulkan: .*GLFW_NO_API'):
            observe(failure, 'vulkan')

    def test_sodium_requires_one_settings_check_before_the_standard_stages(self):
        marker = 'CBBG_SMOKE_SODIUM_SETTINGS_OK'
        valid = formatted([marker, *LOG])
        self.assertEqual(observe(valid, 'opengl', sodium=True), observe(formatted(LOG), 'opengl'))
        with self.assertRaises(ValueError):
            observe(valid, 'opengl')
        for lines in (LOG, [marker, marker, *LOG], [*LOG, marker], [marker + ' failed', *LOG]):
            with self.subTest(lines=lines), self.assertRaises(ValueError):
                observe(formatted(lines), 'opengl', sodium=True)

    def test_accepts_complete_stages_with_backend_and_vendor(self):
        self.assertEqual(observe(formatted(LOG), 'opengl'), {
            'backend': 'opengl', 'vendor': 'Intel(R) Corporation',
            'enabled_advances': 24, 'reenabled_advances': 25,
        })

    def test_rejects_invalid_cbbg_pack_metadata_even_when_stages_pass(self):
        for mod in ('cbbg', 'cbbg_smoke'):
            error = f"Couldn't load mod:{mod} pack metadata: missing supported_formats"
            with self.subTest(mod=mod), self.assertRaisesRegex(ValueError, 'pack metadata'):
                observe(formatted([error, *LOG]), 'opengl')

    def test_rejects_missing_repeated_reordered_or_wrong_backend_stages(self):
        for log in (LOG[:-1], LOG + LOG[-1:], [*LOG[:2], LOG[3], LOG[2], LOG[4]]):
            with self.subTest(log=log), self.assertRaisesRegex(ValueError, 'smoke stages'):
                observe(formatted(log), 'opengl')
        with self.assertRaisesRegex(ValueError, 'unexpected graphics backend'):
            observe(formatted(LOG), 'vulkan')

    def test_requires_the_enabled_and_disabled_storage_and_dither_states(self):
        active = [*LOG[:2], LOG[2].replace('24', '23'), *LOG[3:]]
        disabled = [*LOG[:3], LOG[3].replace('RGBA8_UNORM', 'RGBA16_FLOAT'), LOG[4]]
        for log in (active, disabled):
            with self.subTest(log=log), self.assertRaisesRegex(ValueError, 'did not use RGBA'):
                observe(formatted(log), 'opengl')

    def test_explicit_display_selection_clears_the_other_backend(self):
        for wayland, x11, present, absent in (
                ('wayland-1', None, 'WAYLAND_DISPLAY', 'DISPLAY'),
                (None, ':0', 'DISPLAY', 'WAYLAND_DISPLAY')):
            args = SimpleNamespace(xdg_runtime_dir=self.root, wayland_display=wayland, x_display=x11)
            with self.subTest(display=present), patch.object(Path, 'is_socket', return_value=True), \
                    patch.dict('os.environ', {'DISPLAY': ':77', 'WAYLAND_DISPLAY': 'wayland-stale'}):
                environment = launch_environment(args)
            self.assertEqual(environment[present], wayland or x11)
            self.assertNotIn(absent, environment)
            self.assertEqual(environment['XDG_SESSION_TYPE'], 'wayland' if wayland else 'x11')

    def test_rejects_a_missing_local_display(self):
        args = SimpleNamespace(xdg_runtime_dir=self.root, wayland_display=None, x_display=':0')
        with patch.object(Path, 'is_socket', return_value=False), self.assertRaisesRegex(ValueError, 'local X11'):
            launch_environment(args)

    def test_command_selects_the_right_assets_and_backend_switch(self):
        self.assertIn('1.21.1-forge', TARGETS)
        self.assertIn('1.21.1-neoforge', TARGETS)
        self.assertIn('1.21.11-forge', TARGETS)
        self.assertIn('1.21.11-neoforge', TARGETS)
        self.assertIn('26.1.2-forge', TARGETS)
        for minecraft, loader, renderer, backend, dependencies, profile in (
                ('1.21.1', 'neoforge', 'gl3', 'opengl', {'loader': '21.1.268'}, 'neoforge-21.1.268'),
                ('1.21.1', 'forge', 'gl3', 'opengl', {'forge': '52.1.20'}, '1.21.1-forge-52.1.20'),
                ('1.21.11', 'forge', 'blaze-texture-format', 'opengl', {'forge': '61.2.1'},
                 '1.21.11-forge-61.2.1'),
                ('1.21.11', 'neoforge', 'blaze-texture-format', 'opengl', {'loader': '21.11.48'},
                 'neoforge-21.11.48'),
                ('26.1.2', 'forge', 'blaze-texture-format', 'opengl', {'forge': '64.1.3'},
                 '26.1.2-forge-64.1.3'),
                ('26.1.2', 'neoforge', 'blaze-texture-format', 'opengl', {'loader': '26.1.2.120'},
                 'neoforge-26.1.2.120'),
                ('26.2', 'neoforge', 'blaze-gpu-format', 'vulkan', {'loader': 'test'}, 'neoforge-test')):
            with self.subTest(minecraft=minecraft, loader=loader), TemporaryDirectory() as temporary:
                root = Path(temporary)
                java = 21 if minecraft in ('1.21.1', '1.21.11') else 25
                target = {'id': f'{minecraft}-{loader}', 'minecraft': minecraft, 'loader': loader,
                          'java': java, 'renderer': renderer, 'dependencies': dependencies, 'backends': [backend]}
                args = SimpleNamespace(runtime=root, assets=root, java=root / 'java',
                                       installer=root / 'installer.jar', backend=backend, wayland_display=None)
                (root / 'indexes').mkdir()
                (root / 'objects').mkdir()
                assets = b'{"objects": {}}'
                (root / 'indexes/index.json').write_bytes(assets)
                version = root / 'versions' / minecraft
                version.mkdir(parents=True)
                (version / f'{minecraft}.json').write_text(json.dumps({'assetIndex': {
                    'id': 'index', 'sha1': sha1(assets, usedforsecurity=False).hexdigest(),
                }}), encoding='utf-8')
                lock = {'profile': profile, 'scope': f'{loader}-installed-libraries',
                        'classpath': ['game.jar'], 'absentClasspathEntries': []}
                launcher = Mock(return_value=['java', '-cp', '-', '--assetsDir', '-'])
                identity = {'executable': str(args.java), 'versionOutput': f'openjdk version "{java}.0.1"'}
                with (patch.dict('sys.modules', {'minecraft_launcher_lib.command':
                                                SimpleNamespace(get_minecraft_command=launcher)}),
                      patch('native_window_smoke.version', return_value='8.0'),
                      patch('native_window_smoke.java_identity', return_value=identity),
                      patch('native_window_smoke.verify_runtime') as verify):
                    command, _ = command_for(args, target, lock, root / 'game')
                self.assertEqual(command[command.index('--assetsDir') + 1], str(root))
                self.assertEqual(command[command.index('-cp') + 1], str(root / 'game.jar'))
                self.assertEqual('--graphicsBackend' in command, minecraft == '26.2')
                self.assertEqual(verify.call_args.args[1], profile)
        for loader in ('forge', 'neoforge'):
            with self.subTest(loader=loader), self.assertRaisesRegex(ValueError, 'Unsupported graphics backend'):
                command_for(SimpleNamespace(backend='vulkan'),
                            {'id': f'26.1.2-{loader}', 'backends': ['opengl']}, {}, self.root)

    def test_rejects_java_mismatched_with_the_target(self):
        target = {'id': '1.21.11-neoforge', 'java': 21, 'backends': ['opengl']}
        args = SimpleNamespace(backend='opengl', java=self.root / 'java')
        identity = {'executable': str(args.java), 'versionOutput': 'openjdk version "25.0.1"'}
        launcher = Mock()
        with (patch.dict('sys.modules', {'minecraft_launcher_lib.command':
                                        SimpleNamespace(get_minecraft_command=launcher)}),
              patch('native_window_smoke.version', return_value='8.0'),
              patch('native_window_smoke.java_identity', return_value=identity),
              self.assertRaisesRegex(ValueError, 'requires Java 21')):
            command_for(args, target, {}, self.root)
        launcher.assert_not_called()

    def test_early_window_option_is_isolated_and_recorded(self):
        for disable in (False, True):
            with self.subTest(disable=disable), TemporaryDirectory() as temporary:
                root = Path(temporary)
                args = SimpleNamespace(target='26.2-neoforge', backend='vulkan',
                                       results=root / 'game', mod=root / 'mod.jar',
                                       driver=root / 'driver.jar', world=root / 'world',
                                       runtime_lock=root / 'lock.json', disable_early_window=disable)
                args.mod.write_bytes(b'mod')
                with ZipFile(args.driver, 'w') as driver:
                    driver.writestr(DRIVER_CLASS, b'class')
                    driver.writestr('cbbg-test.map', 'class mapping')
                args.world.mkdir()
                (args.world / 'level.dat').write_bytes(b'world')
                args.runtime_lock.write_text('{}', encoding='utf-8')

                def client(command, *, cwd, stdout, expected_disabled=disable, **kwargs):
                    self.assertEqual(command, ['java'])
                    config = cwd / 'config/fml.toml'
                    if expected_disabled:
                        self.assertEqual(config.read_text(encoding='utf-8'), 'earlyWindowControl = false\n')
                    else:
                        self.assertFalse(config.exists())
                    stdout.write(formatted(LOG).replace('OpenGL', 'Vulkan'))
                    return SimpleNamespace(returncode=0)

                with (patch('native_window_smoke.load_catalog'),
                      patch('native_window_smoke.select_targets', return_value=[{}]),
                      patch('native_window_smoke.launch_environment', return_value={}),
                      patch('native_window_smoke.command_for', return_value=(['java'], {})),
                      patch('native_window_smoke.launch_capacity'),
                      patch('native_window_smoke.subprocess.run', side_effect=client)):
                    self.assertEqual(run(args)['early_window_disabled'], disable)
                self.assertFalse((root / 'config').exists())

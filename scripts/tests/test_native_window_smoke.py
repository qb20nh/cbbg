from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from native_window_smoke import launch_environment, observe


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
    def test_accepts_complete_stages_with_backend_and_vendor(self):
        self.assertEqual(observe(formatted(LOG), 'opengl'), {
            'backend': 'opengl', 'vendor': 'Intel(R) Corporation',
            'enabled_advances': 24, 'reenabled_advances': 25,
        })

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
            args = SimpleNamespace(xdg_runtime_dir=Path('/tmp'), wayland_display=wayland, x_display=x11)
            with self.subTest(display=present), patch.object(Path, 'is_socket', return_value=True), \
                    patch.dict('os.environ', {'DISPLAY': ':77', 'WAYLAND_DISPLAY': 'wayland-stale'}):
                environment = launch_environment(args)
            self.assertEqual(environment[present], wayland or x11)
            self.assertNotIn(absent, environment)
            self.assertEqual(environment['XDG_SESSION_TYPE'], 'wayland' if wayland else 'x11')

    def test_rejects_a_missing_local_display(self):
        args = SimpleNamespace(xdg_runtime_dir=Path('/tmp'), wayland_display=None, x_display=':0')
        with patch.object(Path, 'is_socket', return_value=False), self.assertRaisesRegex(ValueError, 'local X11'):
            launch_environment(args)

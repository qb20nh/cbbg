import unittest

from native_window_smoke import observe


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

import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

from neoforge_smoke import (
    CONFIG, RESTART_LOG, SAVED_CONFIG, case_dependencies, case_identity, evidence_files,
    observe, observe_restart, verify_case,
)
from parity_evidence import digest


DISABLED = 'CBBG_SMOKE_DISABLED_OK format=RGBA8_UNORM presentations=0\n'
REENABLED = 'CBBG_SMOKE_REENABLED_OK format=RGBA16_FLOAT presentations=26\n'
RESTARTED = 'CBBG_SMOKE_RESTART_OK format=RGBA8_UNORM presentations=0\n'
BUNDLED_LIBRARY = 'cbbg_lib (jar(mods/cbbg.jar > cbbg-lib.jar))\n'
SETTINGS = 'CBBG_SMOKE_SETTINGS_OK\n'


def write_restart(game):
    (game / 'config').mkdir()
    config = '{"mode":"DISABLED","pixelFormat":"RGBA16F"}'
    (game / CONFIG).write_text(config)
    (game / SAVED_CONFIG).write_text(config)
    (game / RESTART_LOG).write_text(
        BUNDLED_LIBRARY + 'Using graphics backend OpenGL, using drivers: GPU\n' + SETTINGS + RESTARTED)


class NeoForgeSmokeTests(unittest.TestCase):
    def test_replays_installed_bytes_and_rejects_an_altered_driver(self):
        with tempfile.TemporaryDirectory() as temporary:
            results = Path(temporary)
            game = results / 'opengl' / 'none'
            (game / 'mods').mkdir(parents=True)
            candidate = game / 'mods/cbbg.jar'
            driver = game / 'mods/parity-driver.jar'
            candidate.write_bytes(b'mod')
            driver.write_bytes(b'driver')
            log = game / 'client.log'
            log.write_text(BUNDLED_LIBRARY + 'Using graphics backend OpenGL, using drivers: GPU\n'
                           + SETTINGS + 'CBBG_SMOKE_WORLD_OK format=RGBA16_FLOAT presentations=24\n'
                           'CBBG_SMOKE_RELOAD_OK format=RGBA16_FLOAT presentations=25\n'
                           + DISABLED + REENABLED)
            write_restart(game)
            inputs = SimpleNamespace(profiles={'none': {'backends': ['opengl'], 'dependencies': []}},
                                     identity={'candidate_sha256': digest(candidate), 'driver_sha256': digest(driver)})
            receipt = {'identity': case_identity(inputs, 'opengl', 'none', {}), 'exit_codes': [0, 0],
                       'observations': observe(game, 'opengl', False), 'restart': observe_restart(game, 'opengl', 'GPU'),
                       'files': {name: digest(game / name) for name in evidence_files(False)}}
            (game / 'result.json').write_text(json.dumps(receipt))
            report = verify_case(inputs, results, 'opengl', 'none')
            observations = report['observations']
            self.assertEqual('DISABLED', report['restart']['mode'])
            self.assertEqual(24, observations['presentations'])
            self.assertEqual(25, observations['reload_presentations'])
            self.assertEqual(26, observations['reenabled_presentations'])
            with self.assertRaisesRegex(ValueError, 'Unsupported'):
                case_dependencies(inputs, 'vulkan', 'none')
            driver.write_bytes(b'changed driver')
            with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
                verify_case(inputs, results, 'opengl', 'none')

    def test_rejects_out_of_order_stages_and_insufficient_presentations(self):
        with tempfile.TemporaryDirectory() as temporary:
            game = Path(temporary)
            log = game / 'client.log'
            header = ('cbbg_lib (jar(mods/cbbg.jar > cbbg-lib.jar))\n'
                      'Using graphics backend Vulkan, using drivers: GPU\n'
                      'CBBG_SMOKE_SETTINGS_OK\n')
            world = 'CBBG_SMOKE_WORLD_OK format=RGBA16_FLOAT presentations=24\n'
            reload = 'CBBG_SMOKE_RELOAD_OK format=RGBA16_FLOAT presentations=24\n'
            log.write_text(header + reload + world)
            with self.assertRaisesRegex(ValueError, 'must follow'):
                observe(game, 'vulkan', False)
            log.write_text(header + world + reload.replace('24', '23'))
            with self.assertRaisesRegex(ValueError, 'reload presentation evidence'):
                observe(game, 'vulkan', False)
            log.write_text(header + world + reload + REENABLED + DISABLED)
            with self.assertRaisesRegex(ValueError, 'out-of-order'):
                observe(game, 'vulkan', False)

    def test_restart_rejects_changed_settings_or_graphics_driver(self):
        with tempfile.TemporaryDirectory() as temporary:
            game = Path(temporary)
            write_restart(game)
            with self.assertRaisesRegex(ValueError, 'matching backend'):
                observe_restart(game, 'opengl', 'other GPU')
            (game / CONFIG).write_text('{"mode":"ENABLED"}')
            with self.assertRaisesRegex(ValueError, 'settings changed'):
                observe_restart(game, 'opengl', 'GPU')

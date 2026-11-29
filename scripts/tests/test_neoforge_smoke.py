import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

from neoforge_smoke import case_dependencies, case_identity, observe, verify_case
from parity_evidence import digest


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
            log.write_text('cbbg_lib (jar(mods/cbbg.jar > cbbg-lib.jar))\n'
                           'Using graphics backend OpenGL, using drivers: GPU\n'
                           'CBBG_SMOKE_SETTINGS_OK\n'
                           'CBBG_SMOKE_WORLD_OK format=RGBA16_FLOAT presentations=24\n'
                           'CBBG_SMOKE_RELOAD_OK format=RGBA16_FLOAT presentations=25\n')
            inputs = SimpleNamespace(profiles={'none': {'backends': ['opengl'], 'dependencies': []}},
                                     identity={'candidate_sha256': digest(candidate), 'driver_sha256': digest(driver)})
            receipt = {'identity': case_identity(inputs, 'opengl', 'none', {}), 'exit_code': 0,
                       'observations': observe(game, 'opengl', False), 'files': {'client.log': digest(log)}}
            (game / 'result.json').write_text(json.dumps(receipt))
            self.assertEqual(24, verify_case(inputs, results, 'opengl', 'none')['observations']['presentations'])
            self.assertEqual(25, observe(game, 'opengl', False)['reload_presentations'])
            with self.assertRaisesRegex(ValueError, 'Unsupported'):
                case_dependencies(inputs, 'vulkan', 'none')
            driver.write_bytes(b'changed driver')
            with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
                verify_case(inputs, results, 'opengl', 'none')

    def test_rejects_reload_marker_before_world_or_without_enough_presentations(self):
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

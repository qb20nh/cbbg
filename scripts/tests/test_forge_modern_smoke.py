import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

from forge_modern_smoke import EVIDENCE, READBACKS, verify_case
from parity_evidence import digest


class ModernForgeSmokeTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.results = Path(temporary.name)
        self.game = self.results / 'opengl' / 'none'
        (self.game / 'mods').mkdir(parents=True)
        jar = self.game / 'mods/cbbg.jar'
        jar.write_bytes(b'candidate')
        driver = self.game / 'mods/parity-driver.jar'
        driver.write_bytes(b'driver')
        self.inputs = SimpleNamespace(identity={'target': '26.3-forge'},
                                      mods={p.name: digest(p) for p in (jar, driver)})
        self.smoke = {'passed': True, 'backend': 'OpenGL', 'presentations': 6, 'worldReadback': True}
        self.write_smoke()
        (self.game / 'client.log').write_text(
            'Using graphics backend OpenGL, using drivers: driver\nCbbgForgeTest joined the game\n', encoding='utf-8')
        for name, (width, height) in READBACKS.items():
            (self.game / name).write_bytes(b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR'
                                           + width.to_bytes(4, 'big') + height.to_bytes(4, 'big') + b'body')
        self.receipt = {'identity': dict(self.inputs.identity, backend='opengl', profile='none', mods=self.inputs.mods),
                        'exit_code': 0, 'files': {name: digest(self.game / name) for name in EVIDENCE}}
        self.write_receipt()

    def write_receipt(self):
        (self.game / 'result.json').write_text(json.dumps(self.receipt), encoding='utf-8')

    def write_smoke(self):
        (self.game / 'smoke.json').write_text(json.dumps(self.smoke), encoding='utf-8')

    def verify(self):
        return verify_case(self.inputs, self.results, 'opengl')

    def test_replays_exact_candidate_result(self):
        self.assertEqual(self.verify()['observations'], {'graphics_driver': 'driver', 'presentations': 6})
        self.receipt['identity']['target'] = '26.2-forge'
        self.write_receipt()
        with self.assertRaisesRegex(ValueError, 'receipt differs'):
            self.verify()

    def test_rejects_replaced_driver(self):
        (self.game / 'mods/parity-driver.jar').write_bytes(b'replaced')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file: mods/parity-driver.jar'):
            self.verify()

    def test_menu_only_launch_cannot_satisfy_world_contract(self):
        self.smoke['worldReadback'] = False
        self.write_smoke()
        self.receipt['files']['smoke.json'] = digest(self.game / 'smoke.json')
        self.write_receipt()
        with self.assertRaisesRegex(ValueError, 'Missing modern Forge settings, presentation, or pixel evidence'):
            self.verify()

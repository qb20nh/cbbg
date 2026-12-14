import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

from forge_modern_smoke import EVIDENCE, READBACKS, evidence_files, supports_modern_forge, verify_case
from parity_evidence import digest


class ModernForgeSmokeTests(unittest.TestCase):
    def test_java_21_only_for_matching_forge_targets(self):
        target = {'loader': 'forge', 'buildProfile': 'forge-modern', 'java': 21}
        for target_id in ('1.21.1-forge', '1.21.11-forge'):
            target['id'] = target_id
            self.assertTrue(supports_modern_forge(target, ['opengl']))
            self.assertFalse(supports_modern_forge(target, ['vulkan']))
        target['id'] = '26.1.2-forge'
        self.assertFalse(supports_modern_forge(target, ['opengl']))
        target['java'] = 25
        self.assertTrue(supports_modern_forge(target, ['opengl']))

    def test_neoforge_window_contract_cannot_replace_renderpearl(self):
        target = {'loader': 'neoforge', 'buildProfile': 'neoforge-modern', 'java': 25,
                  'id': '26.2-neoforge', 'renderer': 'blaze-gpu-format'}
        self.assertTrue(supports_modern_forge(target, ['opengl', 'vulkan']))
        target['id'] = '26.3-neoforge'
        target['renderer'] = 'renderpearl'
        self.assertFalse(supports_modern_forge(target, ['opengl', 'vulkan']))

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

    def test_only_26_2_neoforge_vulkan_requires_early_window_evidence(self):
        self.inputs.identity['target'] = '26.2-neoforge'
        self.assertEqual(evidence_files(self.inputs, 'vulkan'), ('client.log', 'config/fml.toml'))
        self.assertEqual(evidence_files(self.inputs, 'opengl'), ('client.log',))
        self.inputs.identity['target'] = '26.2-forge'
        self.assertEqual(evidence_files(self.inputs, 'vulkan'), ('client.log',))

    def test_native_window_replays_only_complete_toggle_sequence(self):
        self.inputs.identity['target'] = '26.2-forge'
        self.receipt['identity']['target'] = '26.2-forge'
        log = self.game / 'client.log'
        stages = ('SETTINGS_OK', 'BACKEND OpenGL (NVIDIA)',
                  'WORLD_OK format=RGBA16_FLOAT ditherAdvances=25',
                  'DISABLED_OK format=RGBA8_UNORM ditherAdvances=0',
                  'REENABLED_OK format=RGBA16_FLOAT ditherAdvances=24')
        for count in (5, 4):
            log.write_text(''.join('CBBG_SMOKE_' + marker + '\n' for marker in stages[:count]))
            self.receipt['files'] = {'client.log': digest(log)}
            self.write_receipt()
            if count == 5:
                self.assertEqual(self.verify()['observations']['reenabled_advances'], 24)
            else:
                with self.assertRaisesRegex(ValueError, 'smoke stages'):
                    self.verify()

    def test_renderpearl_cannot_use_log_only_evidence(self):
        self.receipt['files'] = {'client.log': digest(self.game / 'client.log')}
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

import json
import shutil
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

from forge_modern_smoke import (EVIDENCE, READBACKS, evidence_files, matches_smoke_contract,
                                supports_modern_forge, verify_case)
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
        self.inputs = SimpleNamespace(identity={'target': '26.3-forge'}, sodium=None,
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

    def test_early_window_evidence_is_scoped_to_affected_launches(self):
        self.inputs.identity['target'] = '1.21.11-neoforge'
        self.assertEqual(evidence_files(self.inputs, 'opengl', wayland=True), ('client.log', 'config/fml.toml'))
        self.assertEqual(evidence_files(self.inputs, 'opengl', wayland=False), ('client.log',))
        self.inputs.identity['target'] = '1.21.11-forge'
        self.assertEqual(evidence_files(self.inputs, 'opengl', wayland=True), ('client.log',))
        self.inputs.identity['target'] = '26.2-neoforge'
        self.assertEqual(evidence_files(self.inputs, 'vulkan'), ('client.log', 'config/fml.toml'))
        self.assertEqual(evidence_files(self.inputs, 'opengl'), ('client.log',))
        self.inputs.identity['target'] = '26.2-forge'
        self.assertEqual(evidence_files(self.inputs, 'vulkan'), ('client.log',))

    @staticmethod
    def window_stages():
        return ('SETTINGS_OK', 'BACKEND OpenGL (NVIDIA)',
                'WORLD_OK format=RGBA16_FLOAT ditherAdvances=25',
                'DISABLED_OK format=RGBA8_UNORM ditherAdvances=0',
                'REENABLED_OK format=RGBA16_FLOAT ditherAdvances=24')

    def test_wayland_replay_requires_disabled_early_window(self):
        self.inputs.identity['target'] = '1.21.11-neoforge'
        self.receipt['identity']['target'] = '1.21.11-neoforge'
        self.receipt['wayland'] = True
        log = self.game / 'client.log'
        stages = self.window_stages()
        log.write_text(''.join('CBBG_SMOKE_' + marker + '\n' for marker in stages))
        self.receipt['files'] = {'client.log': digest(log)}
        self.write_receipt()
        with self.assertRaisesRegex(ValueError, 'receipt differs'):
            self.verify()
        config = self.game / 'config/fml.toml'
        config.parent.mkdir()
        for value in ('true', 'false'):
            config.write_text('earlyWindowControl = ' + value)
            self.receipt['files']['config/fml.toml'] = digest(config)
            self.write_receipt()
            if value == 'true':
                with self.assertRaisesRegex(ValueError, 'early window'):
                    self.verify()
            else:
                self.assertTrue(self.verify()['observations']['early_window_disabled'])

    def test_native_window_replays_only_complete_toggle_sequence(self):
        self.inputs.identity['target'] = '26.2-forge'
        self.receipt['identity']['target'] = '26.2-forge'
        log = self.game / 'client.log'
        stages = self.window_stages()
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

    def test_neo_sodium_contract_requires_both_backends_and_matching_lock(self):
        locks = Path(__file__).resolve().parents[2] / 'runtime-locks'
        contract = json.loads((locks / '26.2-neoforge-scenarios.json').read_text())
        lock = json.loads((locks / '26.2-neoforge-mods.json').read_text())
        args = contract, '26.2-neoforge', ['opengl', 'vulkan'], lock
        self.assertTrue(matches_smoke_contract(*args))
        contract['profiles']['sodium']['backends'].remove('vulkan')
        self.assertFalse(matches_smoke_contract(*args))
        del contract['profiles']['sodium']
        self.assertFalse(matches_smoke_contract(*args))
        lock['dependencies'].clear()
        self.assertTrue(matches_smoke_contract(*args))

    def test_sodium_profile_requires_its_own_locked_jar_and_loaded_mod(self):
        source = self.results / 'dependency.jar'
        source.write_bytes(b'sodium')
        self.inputs.sodium = {'sha256': digest(source), 'version': 'mc26.2-0.9.2-neoforge'}
        with self.assertRaises(ValueError):
            verify_case(self.inputs, self.results, 'opengl', 'sodium')
        game = self.game.parent / 'sodium'
        shutil.copytree(self.game, game)
        jar = game / 'mods/sodium.jar'
        shutil.copyfile(source, jar)
        self.receipt['identity'].update(profile='sodium', mods={**self.inputs.mods, 'sodium.jar': digest(jar)})
        log = game / 'client.log'
        receipt = game / 'result.json'
        receipt.write_text(json.dumps(self.receipt))
        with self.assertRaisesRegex(ValueError, 'Sodium'):
            verify_case(self.inputs, self.results, 'opengl', 'sodium')
        log.write_text('Sodium 0.9.2+mc26.2 (sodium)\n' + log.read_text())
        self.receipt['files']['client.log'] = digest(log)
        receipt.write_text(json.dumps(self.receipt))
        self.assertEqual(verify_case(self.inputs, self.results, 'opengl', 'sodium')['profile'], 'sodium')
        jar.write_bytes(b'replaced')
        with self.assertRaises(ValueError):
            verify_case(self.inputs, self.results, 'opengl', 'sodium')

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

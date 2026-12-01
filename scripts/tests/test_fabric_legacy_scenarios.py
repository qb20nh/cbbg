import json
from pathlib import Path
import tempfile
import unittest

from fabric_acceptance import ROOT, required_runs
from fabric_legacy_scenarios import LEGACY_CONFIG, LEGACY_EVIDENCE, LEGACY_OPTIONS, legacy_result
from parity_evidence import EvidenceError, read_json
from runtime_catalog import load_catalog, select_targets


class LegacyFabricAcceptanceTests(unittest.TestCase):
    def setUp(self):
        storage = tempfile.TemporaryDirectory()
        self.addCleanup(storage.cleanup)
        self.directory = Path(storage.name)
        self.java = {'versionOutput': 'openjdk version "1.8.0_514"'}
        self.report = {'passed': True, 'renderer': 'Test GPU', 'javaVersion': '1.8.0_514', 'phases': {}}
        for name, fmt, left, right, divider in (
            ('DISABLED', 0x8058, 0, 0, False), ('ENABLED', 0x881A, 210, 214, False),
            ('DEMO', 0x881A, 0, 212, True), ('RELOADED_DEMO', 0x881A, 0, 217, True),
            ('RESTORED', 0x8058, 0, 0, False),
        ):
            self.report['phases'][name] = dict(format=fmt, leftChangedPixels=left,
                                               rightChangedPixels=right, invertedDivider=divider)
        config, options, self.report_name = (self.directory / name for name in LEGACY_EVIDENCE)
        config.write_text(json.dumps(LEGACY_CONFIG))
        options.write_text(LEGACY_OPTIONS)

    def result(self, log='', exit_code=0, expected=('legacy-presentation',)):
        self.report_name.write_text(json.dumps(self.report))
        return legacy_result(self.directory, log, exit_code, self.java, profile='none', expected=expected)

    def test_real_legacy_contracts_select_the_ordinary_opengl_driver(self):
        for minecraft in ('1.12.2', '1.7.10'):
            with self.subTest(minecraft=minecraft):
                target_id = minecraft + '-legacy-fabric'
                target = select_targets(load_catalog(), target_id)[0]
                contract = read_json(ROOT / 'runtime-locks' / (target_id + '-scenarios.json'))
                entrypoints = ['legacy-presentation']
                if minecraft == '1.7.10':
                    entrypoints.append('legacy-pause-menu')
                self.assertEqual(required_runs(target, contract), [
                    dict(suite='ordinary', profile=profile, backend='opengl', restart=False,
                         entrypoints=entrypoints, startupMode=None)
                    for profile in ('none', 'fpsplus')])

    def test_accepts_complete_raw_phases(self):
        scenarios, graphics = self.result()
        self.assertEqual(scenarios, ['legacy-presentation'])
        self.assertEqual(graphics, dict(backend='opengl', renderer='Test GPU', javaVersion='1.8.0_514'))

    def test_pause_menu_requires_success_from_the_installed_driver(self):
        expected = ['legacy-presentation', 'legacy-pause-menu']
        with self.assertRaisesRegex(EvidenceError, 'pause-menu settings'):
            self.result(expected=expected)
        self.report['pauseMenuOpened'] = True
        scenarios, _ = self.result(expected=expected)
        self.assertEqual(scenarios, expected)

    def test_fpsplus_profile_requires_the_active_math_hook(self):
        self.report_name.write_text(json.dumps(self.report))
        loader_log = '\n\t- fpsplus Ver-D-LF\n'
        with self.assertRaisesRegex(EvidenceError, 'FPSPlusLF was not active'):
            legacy_result(self.directory, loader_log, 0, self.java, profile='fpsplus',
                          expected=['legacy-presentation'])
        log = loader_log + '[FPSPlus Ver-D] Rewriting cos & sin with LIBGDX in MathHelper'
        scenarios, _ = legacy_result(self.directory, log, 0, self.java, profile='fpsplus',
                                     expected=['legacy-presentation'])
        self.assertEqual(scenarios, ['legacy-presentation'])

    def test_rejects_incomplete_or_wrong_pixel_results(self):
        phase = self.report['phases'].pop('RESTORED')
        with self.assertRaisesRegex(EvidenceError, 'phases differ'):
            self.result()
        self.report['phases']['RESTORED'] = phase
        self.report['phases']['DEMO']['leftChangedPixels'] = 1
        with self.assertRaisesRegex(EvidenceError, 'differs: DEMO'):
            self.result()

    def test_rejects_a_failed_client_or_changed_workload_and_java(self):
        with self.assertRaisesRegex(EvidenceError, 'draw failed'):
            self.result(log='########## GL ERROR')
        with self.assertRaisesRegex(EvidenceError, 'client or OpenGL draw failed'):
            self.result(exit_code=1)
        self.java['versionOutput'] = 'openjdk version "25"'
        with self.assertRaisesRegex(EvidenceError, 'Java 8'):
            self.result()
        (self.directory / LEGACY_EVIDENCE[1]).write_text('maxFps:60\n')
        with self.assertRaisesRegex(EvidenceError, 'workload differs'):
            self.result()

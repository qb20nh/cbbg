from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from forge_smoke_matrix import audit, required_runs
from runtime_catalog import ROOT, load_catalog


class ForgeSmokeMatrixTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.bundle = Path(temporary.name)
        self.args = SimpleNamespace(bundle=self.bundle, catalog=ROOT / 'targets.json', source_commit='a' * 40,
                                    candidate_sha256='b' * 64, driver_sha256='c' * 64, runner_sha256='d' * 64)

    def test_all_catalog_profiles_and_restart_on_each_loader(self):
        required = required_runs(load_catalog())
        profiles = ('none', 'embeddium', 'immediatelyfast', 'oculus', 'renderscale',
                    'immediatelyfast+oculus', 'immediatelyfast+oculus+renderscale',
                    'forcegl2', 'threatengl')
        self.assertEqual(set(required), {
            (loader, suite, profile) for loader in ('forge', 'early-neoforge')
            for suite, profile in [('smoke', item) for item in profiles]
            + [('restart', 'oculus'), ('reduced-context', 'forcegl2')]
        })
        for loader, suite, profile in required:
            game = self.bundle / loader / suite / profile
            game.mkdir(parents=True)
            names = ['restart-write.json', 'restart-read.json'] if suite == 'restart' else ['smoke.json']
            for name in names:
                (game / name).touch()

        with patch('forge_smoke_matrix.verify', return_value={'receipts': {}}) as verify:
            report = audit(self.args)
        self.assertEqual(verify.call_count, 22)
        self.assertTrue(report['smokeComplete'])
        self.assertFalse(report['releaseAcceptance'])

    def test_writer_without_reader_is_pending(self):
        game = self.bundle / 'early-neoforge/restart/oculus'
        game.mkdir(parents=True)
        (game / 'restart-write.json').touch()
        with patch('forge_smoke_matrix.verify') as verify:
            report = audit(self.args)
        verify.assert_not_called()
        row, = [row for row in report['runs'] if row['directory'] == 'early-neoforge/restart/oculus']
        self.assertEqual(row['status'], 'pending')
        self.assertEqual(row['missing'], ['restart-read.json'])
        self.assertFalse(report['smokeComplete'])

    def test_malformed_receipt_does_not_hide_other_pending_runs(self):
        game = self.bundle / 'forge/smoke/none'
        game.mkdir(parents=True)
        (game / 'smoke.json').write_text('[]\n')
        report = audit(self.args)
        row, = [row for row in report['runs'] if row['directory'] == 'forge/smoke/none']
        self.assertEqual(row['status'], 'invalid')
        self.assertEqual(sum(row['status'] == 'pending' for row in report['runs']), 21)

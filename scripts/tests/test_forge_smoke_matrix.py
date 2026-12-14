from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from forge_smoke_matrix import CANDIDATE_SUITES, SCENARIO_CONTRACT, audit, candidate_runs, required_runs, verify_candidate_matrix
from parity_evidence import digest
from runtime_catalog import ROOT, load_catalog


class ForgeSmokeMatrixTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.bundle = Path(temporary.name)
        self.args = SimpleNamespace(bundle=self.bundle, catalog=ROOT / 'targets.json', source_commit='a' * 40,
                                    candidate_sha256='b' * 64, driver_sha256='c' * 64, runner_sha256='d' * 64)

    def test_java8_forge_profiles_are_version_specific(self):
        self.assertEqual(candidate_runs(load_catalog(), target_id='1.12.2-forge'),
                         [('forge', 'smoke', 'none'), ('forge', 'smoke', 'nothirium')])
        self.assertEqual(candidate_runs(load_catalog(), target_id='1.16.5-forge'),
                         [('forge', 'smoke', 'none'), ('forge', 'smoke', 'embeddium')])
        with self.assertRaisesRegex(ValueError, 'Incomplete or invalid'):
            candidate_runs(load_catalog(), SCENARIO_CONTRACT, '1.16.5-forge')

    def test_legacy_forge_requires_angelica_alongside_plain_smoke(self):
        self.assertEqual(candidate_runs(load_catalog(), target_id='1.7.10-forge'),
                         [('forge', 'smoke', 'none'), ('forge', 'smoke', 'angelica')])

    def test_older_forge_matrix_requires_both_graphics_profiles(self):
        for target in ('1.18.2-forge', '1.19.2-forge'):
            with self.subTest(target=target):
                self.args.target = target
                self.args.candidate_matrix = True
                report = audit(self.args)
                self.assertEqual(report['target'], target)
                self.assertFalse(report['candidateMatrixComplete'])
                expected = {'smoke', *CANDIDATE_SUITES} - {'restart', 'reduced-context'}
                self.assertCountEqual([(r['loader'], r['suite'], r['profile']) for r in report['runs']],
                                      [('forge', suite, profile) for suite in expected
                                       for profile in ('none', 'embeddium')])
                with self.assertRaisesRegex(ValueError, 'Incomplete or invalid'):
                    candidate_runs(load_catalog(), SCENARIO_CONTRACT, target)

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

    def test_candidate_matrix_requires_each_suite_and_profile_on_both_loaders(self):
        self.args.candidate_matrix = True
        required = candidate_runs(load_catalog())
        smoke = required_runs(load_catalog())
        self.assertCountEqual(required, smoke + [
            (loader, suite, profile)
            for loader in ('forge', 'early-neoforge')
            for suite in ('lifecycle', 'pixels', 'shader-recovery', 'allocation-fallback', 'locales', 'commands',
                          'cache-lifecycle', 'notifications-both', 'notifications-chat', 'notifications-toast',
                          'notifications-none')
            for profile in ('none', 'embeddium')
        ])
        report = audit(self.args)
        self.assertEqual(len(report['runs']), 66)
        self.assertFalse(report['candidateMatrixComplete'])
        self.assertFalse(report['releaseAcceptance'])

    def test_candidate_audit_verifies_selected_checks_and_rejects_aliased_cache_evidence(self):
        self.args.candidate_matrix = True
        notifications = self.bundle / 'forge/notifications-chat/embeddium'
        notifications.mkdir(parents=True)
        (notifications / 'notifications.json').touch()
        lifecycle = self.bundle / 'early-neoforge/lifecycle/none'
        lifecycle.mkdir(parents=True)
        (lifecycle / 'lifecycle.json').touch()
        cache = self.bundle / 'early-neoforge/cache-lifecycle/none'
        (cache / 'cache-cold').mkdir(parents=True)
        (cache / 'cache-cold/cache-cold.json').touch()
        with patch('forge_smoke_matrix.verify', return_value={'receipts': {}}) as verify:
            runs = {row['directory']: row for row in audit(self.args)['runs']}
        self.assertEqual(runs['early-neoforge/cache-lifecycle/none']['missing'],
                         ['cache-warm/cache-warm.json', 'cache-damaged/cache-damaged.json'])
        calls = {call.args[0]: call.args[1] for call in verify.call_args_list}
        self.assertEqual(set(calls), {notifications, lifecycle})
        self.assertTrue(calls[notifications].notifications)
        self.assertEqual(calls[notifications].notification_channels, 'chat')
        self.assertTrue(calls[lifecycle].lifecycle)
        self.assertTrue(calls[lifecycle].resource_lifetime)
        self.assertEqual(calls[lifecycle].driver_sha256, self.args.driver_sha256)
        donor = self.bundle / 'warm'
        donor.mkdir()
        (donor / 'cache-warm.json').touch()
        (cache / 'cache-warm').symlink_to(donor, target_is_directory=True)
        (cache / 'cache-damaged').mkdir()
        (cache / 'cache-damaged/cache-damaged.json').touch()
        with patch('forge_smoke_matrix.verify', return_value={'receipts': {}}) as verify:
            runs = {row['directory']: row for row in audit(self.args)['runs']}
        self.assertEqual(runs['early-neoforge/cache-lifecycle/none']['status'], 'invalid')
        self.assertEqual(verify.call_count, 2)

    def test_candidate_contract_cannot_omit_required_suite(self):
        modified = self.bundle / 'scenarios.json'
        modified.write_text(SCENARIO_CONTRACT.read_text().replace('    { "suite": "restart" },\n', ''))
        with (patch('forge_smoke_matrix.SCENARIO_CONTRACT', modified),
              self.assertRaisesRegex(ValueError, 'Incomplete or invalid')):
            candidate_runs(load_catalog())

    def test_candidate_matrix_binds_both_runtime_locks_and_driver(self):
        candidate = self.bundle / 'candidate.json'
        candidate.write_text('{}')
        files = {}
        for name in ('catalog', 'contract', 'forge', 'early-neoforge', 'driver'):
            file = self.bundle / name
            file.write_text(name)
            files[name] = {'path': name, 'sha256': digest(file)}
        tests = {
            'catalog': files['catalog'],
            'contract': files['contract'],
            'runtime_locks': {name: files[name] for name in ('forge', 'early-neoforge')},
            'drivers': {suite: files['driver'] for suite in {'ordinary', *CANDIDATE_SUITES}},
        }
        record = {'artifact': {'sha256': 'b' * 64}, 'client_tests': tests}
        manifest = {'commit': 'a' * 40, 'release': 'v1.5.1'}
        with (patch('forge_smoke_matrix.client_candidate', return_value=(manifest, record, {'loader': 'forge'})),
              patch('forge_smoke_matrix.audit', return_value={'candidateMatrixComplete': False}) as replay):
            report = verify_candidate_matrix(candidate, self.bundle)
            args = replay.call_args.args[0]
            self.assertTrue(args.candidate_matrix)
            self.assertEqual(args.driver_sha256, files['driver']['sha256'])
            self.assertEqual(args.runtime_locks, {name: self.bundle / name for name in ('forge', 'early-neoforge')})
            self.assertEqual(report['manifest_sha256'], digest(candidate))
            self.assertFalse(report['candidateMatrixComplete'])
            (self.bundle / 'early-neoforge').write_text('different lock')
            with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
                verify_candidate_matrix(candidate, self.bundle)
            self.assertEqual(replay.call_count, 1)

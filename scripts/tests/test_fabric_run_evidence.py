import hashlib
import copy
import json
from pathlib import Path
import shutil
import struct
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fabric_classic_scenarios import (CLASSIC_DRIVER, CLASSIC_ENTRYPOINT, CLASSIC_OPTIONS,
                                      classic_config, pixel_cache_files)
from fabric_run_evidence import verify_classic_restart_snapshots, verify_run, verify_restart
from fabric_parity_runtime import restart_state
from fabric_scenario_evidence import graphics_identity, validate_scenarios
from parity_evidence import digest


class ClassicRestartSnapshotsTest(unittest.TestCase):
    def test_restart_requires_untouched_world_settings_and_pack(self):
        before = {'config/cbbg.json': 'demo', 'config/iris.properties': 'on',
                  'shaderpacks/cbbg-parity/shaders/final.fsh': 'pack'}
        after = {**before, 'config/iris.properties': 'off'}
        prepare = {'evidence': {'evidence-prepare/prepared-world.dat': 'world',
                                'evidence-prepare/prepared-options.txt': 'options',
                                'evidence-prepare/final-cbbg.json': 'demo',
                                'evidence-prepare/final-iris.properties': 'on'}}
        verify = {'evidence': {'evidence-verify/initial-world.dat': 'world',
                               'evidence-verify/initial-options.txt': 'options',
                               'evidence-verify/initial-cbbg.json': 'demo',
                               'evidence-verify/initial-iris.properties': 'on',
                               'evidence-verify/final-cbbg.json': 'demo',
                               'evidence-verify/final-iris.properties': 'off'}}
        verify_classic_restart_snapshots(prepare, verify, before, after)
        for key in ('initial-world.dat', 'initial-options.txt', 'initial-iris.properties'):
            changed = copy.deepcopy(verify)
            changed['evidence']['evidence-verify/' + key] = 'changed'
            with self.assertRaisesRegex(ValueError, 'snapshot differs'):
                verify_classic_restart_snapshots(prepare, changed, before, after)
        with self.assertRaisesRegex(ValueError, 'changed a required persisted file'):
            verify_classic_restart_snapshots(prepare, verify, before,
                {**after, 'shaderpacks/cbbg-parity/shaders/final.fsh': 'changed'})

    def test_plain_restart_binds_mode_snapshots_and_allows_no_cache_changes(self):
        before = {'config/cbbg.json': 'disabled', '.cbbg/frame.png': 'cached'}
        after = dict(before)
        after['config/cbbg.json'] = 'enabled'
        prepare = {'evidence': {
            'evidence-prepare/prepared-options.txt': 'options',
            'evidence-prepare/prepared-world.dat': 'world',
            'evidence-prepare/final-cbbg.json': 'disabled'}}
        verified = {'evidence': {
            'evidence-verify/initial-options.txt': 'options',
            'evidence-verify/initial-world.dat': 'world',
            'evidence-verify/initial-cbbg.json': 'disabled',
            'evidence-verify/final-cbbg.json': 'enabled'}}
        verify_classic_restart_snapshots(prepare, verified, before, after, 'mode-restart')
        for path in ('config/cbbg.json', '.cbbg/frame.png'):
            with self.assertRaises(ValueError):
                verify_classic_restart_snapshots(prepare, verified, before, {**after, path: 'different'},
                                                 'mode-restart')


class FabricRunEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.restart = False
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.game = self.root / 'game'
        (self.game / 'mods').mkdir(parents=True)
        (self.game / 'evidence').mkdir()
        self.target = {'id': '26.3-fabric', 'minecraft': '26.3', 'loader': 'fabric',
                       'renderer': 'renderpearl', 'dependencies': {'loader': '0.19.5', 'fabricApi': 'test'},
                       'compatibilityProfiles': {'none': ['opengl']}}
        self.expected = ['Example.first', 'Example.second']
        for name in ('candidate.jar', 'fabricApi.jar', 'fabric-gametest-api.jar'):
            (self.game / 'mods' / name).write_bytes(name.encode())
        with zipfile.ZipFile(self.game / 'mods/driver.jar', 'w') as jar:
            jar.writestr('fabric.mod.json', json.dumps({'id': 'cbbg-renderer-test',
                'entrypoints': {'fabric-client-gametest': self.expected}}))
        self.catalog = self.root / 'catalog.json'
        self.catalog.write_text(json.dumps({'targets': [self.target]}))
        self.runtime = self.root / 'runtime.json'
        self.runtime.write_text('{}')
        self.lock = self.root / 'dependencies.json'
        self.lock.write_text(json.dumps({'schemaVersion': 1, 'target': self.target['id'],
            'dependencies': {'fabricApi': {'pin': 'test', 'sha256': digest(self.game / 'mods/fabricApi.jar')}},
            'gametestApi': {'fabricApiPin': 'test', 'sha256': digest(self.game / 'mods/fabric-gametest-api.jar')}}))
        self.log = 'Readback backend=OPENGL GPU=Test GPU driver=Test driver\n'
        self.trace = ''.join(state + '\t' + name + '\n' for name in self.expected
                             for state in ('started', 'passed'))
        (self.game / 'launch.log').write_text(self.log)
        (self.game / 'evidence/scenarios.tsv').write_text(self.trace)
        context = {'backend': 'opengl', 'profile': 'core'}
        (self.game / 'evidence/graphics-context.json').write_text(json.dumps(context))
        graphics = graphics_identity(self.log, 'opengl')
        graphics.update(context=context, contextProfile='core')
        self.report = {'exitCode': 0, 'sourceDirty': False, 'sourceHead': 'a' * 40,
            'target': self.target['id'], 'renderer': 'renderpearl', 'profile': 'none',
            'backendRequested': 'opengl', 'loaderProfile': 'fabric-loader-0.19.5-26.3',
            'catalogSha256': digest(self.catalog), 'runtimeLockSha256': digest(self.runtime),
            'dependencyLockSha256': digest(self.lock),
            'artifacts': {p.name: digest(p) for p in (self.game / 'mods').iterdir()},
            'scenarioSha256': hashlib.sha256(json.dumps(self.expected, separators=(',', ':')).encode()).hexdigest(),
            'scenarios': validate_scenarios(self.expected, self.trace, self.log, 0, 'opengl'),
            'graphics': graphics, 'evidence': {name: digest(self.game / name) for name in
                ('launch.log', 'evidence/scenarios.tsv', 'evidence/graphics-context.json')}}
        self.receipt = self.game / 'probe.json'
        self.save()

    def save(self):
        self.receipt.write_text(json.dumps(self.report))

    def verify(self):
        verifier = verify_restart if self.restart else verify_run
        extra = {'control_receipt_path': self.control_receipt} if self.restart else {}
        return verifier(self.receipt, self.target, source_commit='a' * 40,
                          candidate_sha256=self.report['artifacts']['candidate.jar'],
                          driver_sha256=self.report['artifacts']['driver.jar'],
                          catalog_path=self.catalog, runtime_lock_path=self.runtime,
                          dependency_lock_path=self.lock, **extra)

    def test_complete_run(self):
        result = self.verify()
        self.assertEqual(self.expected, result['scenarios'])
        self.assertFalse(result['releaseAcceptance'])

    def test_classic_run_does_not_require_a_modern_trace(self):
        self.target['buildProfile'] = 'fabric-classic'
        self.catalog.write_text(json.dumps({'targets': [self.target]}))
        (self.game / 'mods/fabric-gametest-api.jar').unlink()
        with zipfile.ZipFile(self.game / 'mods/driver.jar', 'w') as jar:
            jar.writestr('fabric.mod.json', json.dumps({'id': CLASSIC_DRIVER,
                'entrypoints': {'client': [CLASSIC_ENTRYPOINT]},
                'custom': {'cbbg:scenarios': ['world']}}))
        evidence = self.game / 'evidence'
        (evidence / 'scenarios.tsv').unlink()
        (evidence / 'graphics-context.json').unlink()
        (evidence / 'initial-cbbg.json').write_text(json.dumps(classic_config('opengl')))
        (evidence / 'initial-options.txt').write_text(CLASSIC_OPTIONS)
        template = pixel_cache_files()['stbn_16x16x8_0.png']
        for capture in ('enabled.png', 'disabled.png'):
            (evidence / capture).write_bytes(template[:16] + struct.pack('>II', 800, 600) + template[24:])
        (self.game / 'launch.log').write_text('CBBG_CLASSIC_OPENGL Test GPU / 4.6 sodium=false\n'
                                             'CBBG_CLASSIC_SMOKE_PASS presentations=12\n')
        self.report.update(classicScenario='world', dependencyMinimumTest=False,
            initialConfigSha256=digest(evidence / 'initial-cbbg.json'), catalogSha256=digest(self.catalog),
            scenarioSha256=hashlib.sha256(b'["world"]').hexdigest(),
            artifacts={p.name: digest(p) for p in (self.game / 'mods').iterdir()},
            evidence={p.relative_to(self.game).as_posix(): digest(p)
                      for p in [self.game / 'launch.log', *evidence.iterdir()]},
            scenarios={'completedEntrypoints': 1, 'backend': 'opengl', 'releaseAcceptance': False},
            graphics={'backend': 'opengl', 'provider': 'minecraft', 'gpu': 'Test GPU', 'driver': '4.6'})
        self.save()

        result = self.verify()
        self.assertEqual(['world'], result['scenarios'])
        self.assertEqual('minecraft', result['rendererProvider'])

    def test_shutdown_cleanup_is_rechecked_from_saved_result(self):
        self.expected = ['com.qb20nh.cbbg.gametest.ReleaseShutdownGameTest']
        with zipfile.ZipFile(self.game / 'mods/driver.jar', 'w') as jar:
            jar.writestr('fabric.mod.json', json.dumps({'id': 'cbbg-renderer-test',
                'entrypoints': {'fabric-client-gametest': self.expected}}))
        self.report['artifacts']['driver.jar'] = digest(self.game / 'mods/driver.jar')
        self.report['scenarioSha256'] = hashlib.sha256(
            json.dumps(self.expected, separators=(',', ':')).encode()).hexdigest()
        trace = ''.join(state + '\t' + self.expected[0] + '\n' for state in ('started', 'passed'))
        (self.game / 'evidence/scenarios.tsv').write_text(trace)
        self.report['evidence']['evidence/scenarios.tsv'] = digest(self.game / 'evidence/scenarios.tsv')
        self.report['scenarios'] = validate_scenarios(self.expected, trace, self.log, 0, 'opengl')
        self.save()
        with self.assertRaises(FileNotFoundError):
            self.verify()
        path = self.game / 'evidence/shutdown.json'
        record = dict(kind='idle', workerTerminated=True, resourcesChecked=2,
                      resourcesClosed=True, generationStarted=False, generationCompleted=False)
        path.write_text(json.dumps(record))
        self.report['evidence']['evidence/shutdown.json'] = digest(path)
        self.save()
        self.verify()
        record['workerTerminated'] = False
        path.write_text(json.dumps(record))
        self.report['evidence']['evidence/shutdown.json'] = digest(path)
        self.save()
        with self.assertRaisesRegex(ValueError, 'shutdown checks'):
            self.verify()

    def test_fabric_run_cannot_validate_quilt(self):
        self.target['loader'] = 'quilt'
        with self.assertRaisesRegex(ValueError, 'loader profile differs'):
            self.verify()

    def test_quilt_requires_its_own_profile_and_lock(self):
        self.target.update(loader='quilt', id='26.3-quilt', artifactOf='26.3-fabric')
        self.target['dependencies']['loader'] = '0.30.2'
        self.catalog.write_text(json.dumps({'targets': [self.target]}))
        self.lock.write_text(json.dumps(dict(json.loads(self.lock.read_text()), target=self.target['id'])))
        self.report.update(target=self.target['id'], loaderProfile='quilt-loader-0.30.2-26.3',
                           catalogSha256=digest(self.catalog), dependencyLockSha256=digest(self.lock))
        self.runtime.write_text(json.dumps({'profile': 'fabric-loader-0.19.5-26.3'}))
        self.report['runtimeLockSha256'] = digest(self.runtime)
        self.save()
        with self.assertRaisesRegex(ValueError, 'runtime lock profile differs'):
            self.verify()
        self.runtime.write_text(json.dumps({'profile': self.report['loaderProfile']}))
        self.report['runtimeLockSha256'] = digest(self.runtime)
        self.save()
        self.verify()

    def test_changed_file_rejected(self):
        (self.game / 'launch.log').write_text('changed')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
            self.verify()

    def test_reordered_trace_rejected_even_with_updated_hash(self):
        path = self.game / 'evidence/scenarios.tsv'
        path.write_text(''.join(state + '\t' + name + '\n' for name in reversed(self.expected)
                                for state in ('started', 'passed')))
        self.report['evidence']['evidence/scenarios.tsv'] = digest(path)
        self.save()
        with self.assertRaisesRegex(ValueError, 'reordered'):
            self.verify()

    def test_crash_rejected_even_with_updated_hash(self):
        path = self.game / 'launch.log'
        path.write_text(self.log + 'Game crashed!\n')
        self.report['evidence']['launch.log'] = digest(path)
        self.save()
        with self.assertRaisesRegex(ValueError, 'runtime failure'):
            self.verify()

    def test_wrong_source_rejected(self):
        self.report['sourceHead'] = 'b' * 40
        self.save()
        with self.assertRaisesRegex(ValueError, 'source differs'):
            self.verify()

    def test_extra_mod_rejected(self):
        (self.game / 'mods/extra.jar').write_bytes(b'extra')
        with self.assertRaisesRegex(ValueError, 'inventory differs'):
            self.verify()

    def test_omitted_saved_file_rejected(self):
        (self.game / 'evidence/screenshot.png').write_bytes(b'image')
        with self.assertRaisesRegex(ValueError, 'inventory differs'):
            self.verify()

    def test_changed_summary_rejected(self):
        self.report['graphics']['gpu'] = 'Another GPU'
        self.save()
        with self.assertRaisesRegex(ValueError, 'Graphics summary differs'):
            self.verify()

    def test_restart_requires_separate_validation(self):
        self.report['restartPhase'] = 'verify'
        self.save()
        with self.assertRaisesRegex(ValueError, 'dedicated validator'):
            self.verify()

    def prepare_restart_pair(self):
        self.restart = True
        shader = 'iris'
        backend = 'opengl'
        self.target['compatibilityProfiles'] = {shader: [backend]}
        self.target['dependencies'].update({shader: 'test', 'sodium': 'test'})
        lock = json.loads(self.lock.read_text())
        for mod in (shader, 'sodium'):
            path = self.game / 'mods' / (mod + '.jar')
            path.write_bytes(mod.encode())
            checksum = digest(path)
            self.report['artifacts'][path.name] = checksum
            lock['dependencies'][mod] = {'pin': 'test', 'sha256': checksum}
        self.lock.write_text(json.dumps(lock))
        self.catalog.write_text(json.dumps({'targets': [self.target]}))
        self.report.update(catalogSha256=digest(self.catalog), dependencyLockSha256=digest(self.lock),
                           profile=shader, backendRequested=backend)
        self.log = 'Readback backend=' + backend + ' GPU=Test GPU driver=Test driver\n'
        context = {'backend': backend, 'profile': 'core' if backend == 'opengl' else None}
        self.report['graphics'] = graphics_identity(self.log, backend)
        self.report['graphics'].update(context=context, contextProfile=context['profile'])
        self.expected = ['com.qb20nh.cbbg.gametest.' + shader.capitalize() + 'RestartGameTest']
        with zipfile.ZipFile(self.game / 'mods/driver.jar', 'w') as jar:
            jar.writestr('fabric.mod.json', json.dumps({'id': 'cbbg-renderer-test',
                'entrypoints': {'fabric-client-gametest': self.expected}}))
        self.report['artifacts']['driver.jar'] = digest(self.game / 'mods/driver.jar')
        self.report['scenarioSha256'] = hashlib.sha256(
            json.dumps(self.expected, separators=(',', ':')).encode()).hexdigest()
        trace = ''.join(state + '\t' + self.expected[0] + '\n' for state in ('started', 'passed'))
        self.report['scenarios'] = validate_scenarios(self.expected, trace, self.log, 0, backend)
        self.report['java'] = {'versionOutput': 'test Java'}
        self.report['host'] = {'system': 'test OS'}
        (self.game / 'config').mkdir()
        (self.game / 'config/cbbg.json').write_text('{"mode":"ENABLED"}')
        (self.game / 'config/iris.properties').write_text('enableShaders=true')
        pack = self.game / 'shaderpacks/cbbg-parity/shaders'
        pack.mkdir(parents=True)
        (pack / 'final.fsh').write_text('test shader')
        before = restart_state(self.game)
        for phase in ('prepare', 'verify'):
            report = copy.deepcopy(self.report)
            report['restartPhase'] = phase
            directory = self.game / ('evidence-' + phase)
            directory.mkdir()
            (directory / 'scenarios.tsv').write_text(trace)
            (directory / 'graphics-context.json').write_text(json.dumps(report['graphics']['context']))
            log = self.game / (phase + '-launch.log')
            log.write_text(self.log)
            report['evidence'] = {path.relative_to(self.game).as_posix(): digest(path)
                                  for path in [log, *directory.iterdir()]}
            if phase == 'verify':
                report['inputState'] = before
                report['prepareReceiptSha256'] = digest(self.game / 'prepare-probe.json')
                (self.game / 'config/iris.properties').write_text('enableShaders=false')
            report['persistedState'] = restart_state(self.game)
            path = self.game / (phase + '-probe.json')
            path.write_text(json.dumps(report))
        self.receipt = path
        self.report = report
        control_game = self.root / 'control-game'
        control_game.mkdir()
        shutil.copytree(self.game / 'mods', control_game / 'mods')
        control = copy.deepcopy(json.loads((self.game / 'prepare-probe.json').read_text()))
        control['restartPhase'] = 'control'
        control['evidence'] = {}
        control_log = control_game / 'control-launch.log'
        control_log.write_text(self.log)
        control_evidence = control_game / 'evidence-control'
        control_evidence.mkdir()
        (control_evidence / 'scenarios.tsv').write_text(trace)
        (control_evidence / 'graphics-context.json').write_text(json.dumps(control['graphics']['context']))
        control['evidence'] = {path.relative_to(control_game).as_posix(): digest(path)
                               for path in [control_log, *control_evidence.iterdir()]}
        self.control_receipt = control_game / 'control-probe.json'
        self.control_receipt.write_text(json.dumps(control))

    def test_restart_pair_checks_both_runs(self):
        self.prepare_restart_pair()
        result = self.verify()
        self.assertTrue(result['restart'])
        self.assertEqual(result['evidence_files'], 9)
        self.assertEqual(result['control_receipt_sha256'], digest(self.control_receipt))
        self.assertFalse(result['releaseAcceptance'])

    def test_restart_requires_control_receipt(self):
        self.prepare_restart_pair()
        with self.assertRaises(TypeError):
            # skipcq: PYL-E1125
            verify_restart(self.receipt, self.target, source_commit='a' * 40,
                           candidate_sha256=self.report['artifacts']['candidate.jar'],
                           driver_sha256=self.report['artifacts']['driver.jar'],
                           catalog_path=self.catalog, runtime_lock_path=self.runtime,
                           dependency_lock_path=self.lock)

    def test_restart_rejects_missing_control_receipt(self):
        self.prepare_restart_pair()
        self.control_receipt.unlink()
        with self.assertRaises(FileNotFoundError):
            self.verify()

    def test_restart_rejects_tampered_control_receipt(self):
        self.prepare_restart_pair()
        control = json.loads(self.control_receipt.read_text())
        control['exitCode'] = 2
        self.control_receipt.write_text(json.dumps(control))
        with self.assertRaisesRegex(ValueError, 'Client run failed'):
            self.verify()

    def test_restart_rejects_wrong_control_profile(self):
        self.prepare_restart_pair()
        control = json.loads(self.control_receipt.read_text())
        control['profile'] = 'none'
        self.control_receipt.write_text(json.dumps(control))
        with self.assertRaisesRegex(ValueError, 'profile or backend'):
            self.verify()

    def test_restart_rejects_wrong_control_candidate(self):
        self.prepare_restart_pair()
        control = json.loads(self.control_receipt.read_text())
        control['artifacts']['candidate.jar'] = '0' * 64
        self.control_receipt.write_text(json.dumps(control))
        with self.assertRaisesRegex(ValueError, 'Candidate or test driver differs'):
            self.verify()

    def test_restart_rejects_changed_prepare_receipt(self):
        self.prepare_restart_pair()
        path = self.game / 'prepare-probe.json'
        path.write_text(path.read_text() + '\n')
        with self.assertRaisesRegex(ValueError, 'Prepare receipt changed'):
            self.verify()

    def test_restart_rejects_changed_prepare_log(self):
        self.prepare_restart_pair()
        (self.game / 'prepare-launch.log').write_text('changed')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
            self.verify()

    def test_restart_rejects_wrong_input_state(self):
        self.prepare_restart_pair()
        self.report['inputState']['config/cbbg.json'] = '0' * 64
        self.save()
        with self.assertRaisesRegex(ValueError, 'input state differs'):
            self.verify()

    def test_restart_rejects_changed_final_settings(self):
        self.prepare_restart_pair()
        (self.game / 'config/iris.properties').write_text('enableShaders=true')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
            self.verify()

    def test_restart_rejects_runtime_change(self):
        self.prepare_restart_pair()
        self.report['java']['versionOutput'] = 'different Java'
        self.save()
        with self.assertRaisesRegex(ValueError, 'identity differs: java'):
            self.verify()

    def test_restart_rejects_extra_pack_file(self):
        self.prepare_restart_pair()
        (self.game / 'shaderpacks/cbbg-parity/shaders/extra.fsh').write_text('extra shader')
        with self.assertRaisesRegex(ValueError, 'state inventory differs'):
            self.verify()


if __name__ == '__main__':
    unittest.main()

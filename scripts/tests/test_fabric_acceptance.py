import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from fabric_acceptance import ROOT, required_runs, verify_results, verify_candidate_results
from fabric_dependency_lock import locked_dependencies
from parity_evidence import catalog_digest, digest, read_json
from runtime_catalog import load_catalog, select_targets


class FabricAcceptanceTests(unittest.TestCase):
    def setUp(self):
        self.target = select_targets(load_catalog(), '26.3-fabric')[0]
        self.contract = read_json(ROOT / 'runtime-locks/26.3-fabric-scenarios.json')

    def test_ordinary_runs_cover_every_catalog_configuration(self):
        runs = required_runs(self.target, self.contract)
        actual = {(run['profile'], run['backend']) for run in runs if run['suite'] == 'ordinary'}
        expected = {(profile, backend) for profile, backends in self.target['compatibilityProfiles'].items()
                    for backend in backends}
        self.assertEqual(actual, expected)

    def test_subpass_release_runs(self):
        for runtime in ('26.4-fabric', '26.4.1-fabric'):
            with self.subTest(runtime=runtime):
                self.assert_subpass_runs(runtime)

    def assert_subpass_runs(self, runtime):
        target = select_targets(load_catalog(), runtime)[0]
        contract = read_json(ROOT / 'runtime-locks' / (runtime + '-scenarios.json'))
        runs = required_runs(target, contract)
        ordinary = [run for run in runs if run['suite'] == 'ordinary']
        self.assertEqual({(run['profile'], run['backend']) for run in ordinary},
                         {(profile, backend) for profile in ('none', 'sodium')
                          for backend in ('opengl', 'vulkan')})
        for run in ordinary:
            self.assertIn('com.qb20nh.cbbg.gametest.ReleaseSubpassGameTest', run['entrypoints'])
        self.assertEqual({run['backend'] for run in runs if run.get('externalLibrary')},
                         {'opengl', 'vulkan'})

    def test_fabric_locks_use_downloadable_version_sources(self):
        for spec in select_targets(load_catalog()):
            if spec['loader'] not in ('fabric', 'legacy-fabric', 'quilt') or not spec['implemented']:
                continue
            target = spec['id']
            lock = read_json(ROOT / 'runtime-locks' / (target + '-mods.json'))
            for name, entry in lock['dependencies'].items():
                with self.subTest(target=target, dependency=name):
                    self.assertRegex(entry['source'], r'^https://api\.modrinth\.com/v2/'
                                     r'(version/[A-Za-z0-9]+|version_file/[0-9a-f]{128}\?algorithm=sha512)$')

    def test_quilt_runs_match_shared_driver_for_declared_profiles(self):
        catalog = load_catalog()
        for target in catalog['targets']:
            if target['loader'] != 'quilt' or not target['implemented']:
                continue
            owner, = select_targets(catalog, target['artifactOf'])
            with self.subTest(target=target['id']):
                fabric, = select_targets(catalog, target['minecraft'] + '-fabric')
                locks = ROOT / 'runtime-locks'
                shared = read_json(locks / (fabric['id'] + '-scenarios.json'))
                contract = read_json(locks / (target['id'] + '-scenarios.json'))
                profiles = target['compatibilityProfiles']
                # Quilt can exercise a profile that the Fabric matrix groups into a larger stack.
                combined = dict(fabric, compatibilityProfiles={**profiles, **fabric['compatibilityProfiles']})
                expected = [run for run in required_runs(combined, shared)
                            if run['backend'] in profiles.get(run['profile'], [])]
                self.assertEqual(required_runs(target, contract), expected)
                lock = read_json(locks / (target['id'] + '-mods.json'))
                shared_lock = read_json(locks / (fabric['id'] + '-mods.json'))
                if owner['buildProfile'] != 'fabric-classic':
                    self.assertEqual(lock['gametestApi'], shared_lock['gametestApi'])
                    self.assertEqual(lock['gametestApi']['fabricApiPin'],
                                     target['dependencies']['fabricApi'])
                hashes = {name.lower(): entry['sha256']
                          for name, entry in shared_lock['dependencies'].items()}
                for profile in profiles:
                    entries = locked_dependencies(target, profile, lock)
                    self.assertEqual(entries['fabricApi']['sha256'],
                                     target['dependencies']['fabricApiSha256'])
                    for name, entry in entries.items():
                        self.assertEqual(entry['sha256'], hashes[name.lower()])

    def test_gl2_fabric_driver_covers_every_installed_profile(self):
        target, = select_targets(load_catalog(), '1.16.5-fabric')
        contract = read_json(ROOT / 'runtime-locks/1.16.5-fabric-scenarios.json')
        runs = required_runs(target, contract)
        self.assertCountEqual([(run['suite'], run['profile'], run['backend']) for run in runs],
                              [('ordinary', profile, 'opengl') for profile in ('none', 'sodium', 'modmenu')])

    def test_classic_java17_backports_cover_catalog_profiles_and_rgba16f_scenarios(self):
        for name in ('1.18.2-fabric', '1.19.2-fabric'):
            with self.subTest(target=name):
                target, = select_targets(load_catalog(), name)
                contract = read_json(ROOT / 'runtime-locks' / (name + '-scenarios.json'))
                runs = required_runs(target, contract)
                self.assertEqual({run['backend'] for run in runs}, {'opengl'})
                profiles = set(target['compatibilityProfiles'])
                expected = {('ordinary', profile) for profile in profiles}
                expected.add(('locales', 'modmenu'))
                for suite in ('opengl-lifecycle', 'opengl-pixels', 'opengl-shader-recovery',
                              'cache-cold', 'cache-warm', 'cache-damaged', 'mode-restart'):
                    expected.update((suite, profile) for profile in ('none', 'sodium'))
                for profile in profiles:
                    if 'iris' in profile.split('+'):
                        expected.update({('iris', profile), ('iris-restart', profile)})
                    if 'immediatelyfast' in profile.split('+'):
                        expected.add(('stack', profile))
                self.assertCountEqual(expected, [(run['suite'], run['profile']) for run in runs])
                for run in runs:
                    self.assertEqual(run['restart'], run['suite'] in ('mode-restart', 'iris-restart'))

    def test_classic_opengl_allocation_checks_fallback_in_both_profiles(self):
        target = select_targets(load_catalog(), '1.20.1-fabric')[0]
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        self.assertEqual(
            [('opengl-fallback-eight-bit', profile, 'opengl', ['opengl-fallback-eight-bit'])
             for profile in ('none', 'sodium')],
            [(run['suite'], run['profile'], run['backend'], run['entrypoints'])
             for run in required_runs(target, contract) if run['suite'].startswith('opengl-fallback-')],
        )

    def test_classic_locales_uses_installed_mod_menu(self):
        target, = select_targets(load_catalog(), '1.20.1-fabric')
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        self.assertEqual(
            [('modmenu', 'opengl', ['locales'])],
            [(run['profile'], run['backend'], run['entrypoints'])
             for run in required_runs(target, contract) if run['suite'] == 'locales'],
        )

    def test_classic_opengl_lifecycle_requires_all_gpu_profiles(self):
        target, = select_targets(load_catalog(), '1.20.1-fabric')
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        runs = required_runs(target, contract)
        self.assertEqual(
            [(profile, 'opengl', ['opengl-lifecycle']) for profile in ('none', 'sodium', 'embeddium')],
            [(run['profile'], run['backend'], run['entrypoints'])
             for run in runs if run['suite'] == 'opengl-lifecycle'],
        )

    def test_classic_opengl_pixels_requires_all_gpu_profiles(self):
        target, = select_targets(load_catalog(), '1.20.1-fabric')
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        runs = required_runs(target, contract)
        self.assertEqual(
            [(profile, 'opengl', ['opengl-pixels']) for profile in ('none', 'sodium', 'embeddium')],
            [(run['profile'], run['backend'], run['entrypoints']) for run in runs if run['suite'] == 'opengl-pixels'],
        )

    def test_classic_stack_requires_both_full_renderscale_profiles(self):
        target, = select_targets(load_catalog(), '1.20.1-fabric')
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        base = 'modmenu+sodium+satin+immediatelyfast+chatpatches'
        self.assertEqual(
            [(base + suffix, 'opengl', ['stack'], False) for suffix in ('+renderscale', '+iris+renderscale')],
            [(run['profile'], run['backend'], run['entrypoints'], run['restart'])
             for run in required_runs(target, contract) if run['suite'] == 'stack'],
        )

    def test_classic_mode_restart_requires_both_opengl_profiles(self):
        target, = select_targets(load_catalog(), '1.20.1-fabric')
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        runs = required_runs(target, contract)
        self.assertEqual(
            [(profile, 'opengl', ['mode-restart'], True) for profile in ('none', 'sodium')],
            [(run['profile'], run['backend'], run['entrypoints'], run['restart'])
             for run in runs if run['suite'] == 'mode-restart'],
        )

    def test_classic_cache_runs_require_cold_warm_and_damaged_starts_on_both_profiles(self):
        target, = select_targets(load_catalog(), '1.20.1-fabric')
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        runs = required_runs(target, contract)
        self.assertEqual(
            [(suite, profile, 'opengl', [suite], False)
             for suite in ('cache-cold', 'cache-warm', 'cache-damaged') for profile in ('none', 'sodium')],
            [(run['suite'], run['profile'], run['backend'], run['entrypoints'], run['restart'])
             for run in runs if run['suite'].startswith('cache-')],
        )

    def test_classic_vulkanmod_runs_use_the_packaged_driver_and_real_backend(self):
        target = select_targets(load_catalog(), '1.20.1-fabric')[0]
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        runs = required_runs(target, contract)
        self.assertEqual(
            {(profile, backend) for profile, backends in target['compatibilityProfiles'].items()
             for backend in backends},
            {(run['profile'], run['backend']) for run in runs if run['suite'] == 'ordinary'},
        )
        self.assertEqual(
            [('ordinary', 'vulkanmod', ['world']),
             ('vulkan-lifecycle', 'vulkanmod', ['vulkan-lifecycle']),
             ('vulkan-pixels', 'vulkanmod', ['vulkan-pixels']),
             ('vulkan-settings', 'vulkanmod', ['vulkan-settings']),
             ('vulkan-fallback-eight-bit', 'vulkanmod', ['vulkan-fallback-eight-bit']),
             ('vulkan-vma-depth', 'vulkanmod', ['vulkan-vma-depth']),
             ('vulkan-vma-float', 'vulkanmod', ['vulkan-vma-float']),
             ('vulkan-vma-all', 'vulkanmod', ['vulkan-vma-all']),
             ('vulkan-vma-resize', 'vulkanmod', ['vulkan-vma-resize']),
             ('vulkan-native-view', 'vulkanmod', ['vulkan-native-view']),
             ('vulkan-native-pass', 'vulkanmod', ['vulkan-native-pass']),
             ('vulkan-native-framebuffer', 'vulkanmod', ['vulkan-native-framebuffer']),
             ('vulkan-sampler-scene', 'vulkanmod', ['vulkan-sampler-scene']),
             ('vulkan-sampler-noise', 'vulkanmod', ['vulkan-sampler-noise']),
             ('vulkan-pipeline-shader', 'vulkanmod', ['vulkan-pipeline-shader']),
             ('vulkan-pipeline-native', 'vulkanmod', ['vulkan-pipeline-native']),
             ('vulkan-pipeline-constructor', 'vulkanmod', ['vulkan-pipeline-constructor'])],
            [(run['suite'], run['profile'], run['entrypoints'])
             for run in runs if run['backend'] == 'vulkan'],
        )
        self.assertEqual(
            [('forcegl2', 'opengl', ['forcegl2-mesa-3'])],
            [(run['profile'], run['backend'], run['entrypoints'])
             for run in runs if run['suite'] == 'forcegl2-mesa-3'],
        )
        self.assertEqual(
            {(profile, 'opengl', ('renderscale',)) for profile in target['compatibilityProfiles']
             if 'renderscale' in profile.split('+')},
            {(run['profile'], run['backend'], tuple(run['entrypoints'])) for run in runs
             if run['suite'] == 'renderscale'},
        )
        self.assertEqual(
            {(profile, 'opengl', ('iris',)) for profile in target['compatibilityProfiles']
             if 'iris' in profile.split('+')},
            {(run['profile'], run['backend'], tuple(run['entrypoints'])) for run in runs
             if run['suite'] == 'iris'},
        )
        self.assertEqual(
            {(profile, 'opengl', ('iris',), True) for profile in target['compatibilityProfiles']
             if 'iris' in profile.split('+')},
            {(run['profile'], run['backend'], tuple(run['entrypoints']), run['restart']) for run in runs
             if run['suite'] == 'iris-restart'},
        )

    def test_classic_rejects_undeclared_scenarios_and_gametest_metadata(self):
        target = select_targets(load_catalog(), '1.20.1-fabric')[0]
        contract = read_json(ROOT / 'runtime-locks/1.20.1-fabric-scenarios.json')
        contract['additionalRuns'][0]['entrypoints'] = ['unknown']
        with self.assertRaisesRegex(ValueError, 'one supported scenario'):
            required_runs(target, contract)
        contract['ordinaryMetadata'] = self.contract['ordinaryMetadata']
        with self.assertRaisesRegex(ValueError, 'Unexpected classic test driver metadata'):
            required_runs(target, contract)

    def test_library_consumer_uses_only_its_independent_profile(self):
        catalog = load_catalog()
        for target in catalog['targets']:
            if not target['implemented']:
                continue
            owner, = select_targets(catalog, target.get('artifactOf', target['id']))
            if owner['buildProfile'] not in ('fabric-modern', 'fabric-upstream'):
                continue
            with self.subTest(target=target['id']):
                contract = read_json(ROOT / 'runtime-locks/lib' / (target['id'] + '-scenarios.json'))
                self.assertEqual(target['id'], contract['target'])
                self.assertEqual('lib', contract['product'])
                runs = required_runs(target, contract)
                self.assertEqual({('none', backend) for backend in target['backends']},
                                 {(run['profile'], run['backend']) for run in runs})
                self.assertTrue(all(run['suite'] == 'ordinary' for run in runs))

    def test_sulkan_vulkan_suspension_has_own_profile(self):
        runs = required_runs(self.target, self.contract)
        selected = [run for run in runs if run['suite'] == 'ordinary'
                    and run['profile'] == 'sulkan' and run['backend'] == 'vulkan']
        self.assertEqual(len(selected), 1)
        self.assertIn('com.qb20nh.cbbg.gametest.ReleaseSulkanGameTest', selected[0]['entrypoints'])

    def test_restart_runs_follow_shader_profiles(self):
        runs = required_runs(self.target, self.contract)
        for suite, mod, backend in [('iris-restart', 'iris', 'opengl')]:
            selected = [run for run in runs if run['suite'] == suite]
            self.assertEqual({run['profile'] for run in selected}, {
                profile for profile in self.target['compatibilityProfiles'] if mod in profile.split('+')})
            self.assertTrue(all(run['restart'] and run['backend'] == backend for run in selected))

    def test_rendering_regressions_cover_all_released_runtimes(self):
        catalog = load_catalog()
        for target_id in ('26.1-fabric', '26.1.1-fabric', '26.1.2-fabric',
                          '26.2-fabric', '26.3-fabric'):
            with self.subTest(target=target_id):
                target = select_targets(catalog, target_id)[0]
                contract = read_json(ROOT / ('runtime-locks/' + target_id + '-scenarios.json'))
                runs = required_runs(target, contract)
                for suite, profiles, entrypoint in (
                        ('transparency', ('none', 'sodium'), 'ReleaseTransparencyGameTest'),
                        ('renderscale' if target_id == '26.3-fabric' else 'render-scale',
                         ('renderscale',), 'ReleaseRenderScaleGameTest')):
                    selected = [run for run in runs if run['suite'] == suite]
                    self.assertEqual(
                        {(run['profile'], run['backend']) for run in selected},
                        {(profile, backend) for profile in profiles
                         for backend in target['compatibilityProfiles'][profile]})
                    self.assertTrue(all(
                        run['entrypoints'] == ['com.qb20nh.cbbg.gametest.' + entrypoint]
                        and not run['restart'] for run in selected))

    def test_added_shader_profile_requires_restart_runs(self):
        self.target['compatibilityProfiles']['iris+modmenu'] = ['opengl']
        selected = [run['suite'] for run in required_runs(self.target, self.contract)
                    if run['profile'] == 'iris+modmenu']
        self.assertEqual(set(selected), {'ordinary', 'iris-restart'})

    def test_duplicate_suite_rejected(self):
        self.contract['additionalRuns'].append(copy.deepcopy(self.contract['additionalRuns'][0]))
        with self.assertRaisesRegex(ValueError, 'duplicate suite'):
            required_runs(self.target, self.contract)

    def test_startup_requires_a_cache_mode_and_dedicated_driver(self):
        suite = dict(suite='startup', profiles=['none'], backends=['opengl'],
                     restart=False, entrypoints=['ReleaseEarlyStartupGameTest'])
        self.contract['additionalRuns'].append(suite)
        for mode in (None, 'unknown'):
            suite['startupMode'] = mode
            with self.assertRaisesRegex(ValueError, 'Invalid startup suite'):
                required_runs(self.target, self.contract)
        for mode in ('cold', 'warm', 'damaged', 'seed-mismatch'):
            suite['startupMode'] = mode
            selected = [run for run in required_runs(self.target, self.contract)
                        if run['suite'] == 'startup']
            self.assertEqual([run['startupMode'] for run in selected], [mode])
        suite['restart'] = True
        with self.assertRaisesRegex(ValueError, 'Invalid startup suite'):
            required_runs(self.target, self.contract)

    def test_cache_mode_on_other_driver_rejected(self):
        self.contract['additionalRuns'][0]['startupMode'] = 'cold'
        with self.assertRaisesRegex(ValueError, 'Invalid startup suite'):
            required_runs(self.target, self.contract)

    def test_unknown_profile_rejected(self):
        self.contract['additionalRuns'][0]['profiles'] = ['missing']
        with self.assertRaisesRegex(ValueError, 'Invalid suite selection'):
            required_runs(self.target, self.contract)

    def test_empty_shader_selection_rejected(self):
        row, = (run for run in self.contract['additionalRuns'] if run['suite'] == 'iris-restart')
        row['requiresMod'] = 'missing'
        with self.assertRaisesRegex(ValueError, 'Invalid suite selection'):
            required_runs(self.target, self.contract)


class FabricResultMatrixTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.index = self.root / 'results.json'
        self.contract = ROOT / 'runtime-locks/26.3-fabric-scenarios.json'
        self.target = select_targets(load_catalog(), '26.3-fabric')[0]
        self.runs = required_runs(self.target, read_json(self.contract))
        self.drivers = {run['suite']: 'd' * 64 for run in self.runs}
        self.rows = []
        self.results = {}
        for number, run in enumerate(self.runs):
            path = self.root / (str(number) + '.json')
            path.write_text('{}')
            self.rows.append({key: run[key] for key in ('suite', 'profile', 'backend')})
            self.rows[-1]['receipt'] = {'path': path.name, 'sha256': digest(path)}
            if run['restart']:
                control = self.root / ('control-' + str(number) + '.json')
                control.write_text('{}')
                self.rows[-1]['control_receipt'] = {'path': control.name, 'sha256': digest(control)}
            self.results[path] = {'target': self.target['id'], 'profile': run['profile'],
                                  'startupMode': run.get('startupMode'),
                                  'externalLibrary': run.get('externalLibrary', False),
                                  'backend': run['backend'], 'scenarios': run['entrypoints'],
                                  'releaseAcceptance': False}
        # Run-file checks have their own tests; exercise matrix selection and dispatch here.
        self.ordinary = self.enterContext(patch('fabric_acceptance.verify_run', side_effect=self.check))
        self.restart = self.enterContext(patch('fabric_acceptance.verify_restart', side_effect=self.check))

    def check(self, receipt, target, **inputs):
        self.assertEqual(inputs['source_commit'], 'a' * 40)
        self.assertEqual(inputs['candidate_sha256'], 'c' * 64)
        self.assertEqual(inputs['driver_sha256'], 'd' * 64)
        return self.results[receipt]

    def verify(self):
        self.index.write_text(json.dumps(self.rows))
        return verify_results(self.index, self.target, self.contract, self.drivers,
                              source_commit='a' * 40, candidate_sha256='c' * 64,
                              catalog_path=ROOT / 'targets.json',
                              runtime_lock_path=ROOT / 'runtime-locks/26.3-fabric-linux-x86_64.json',
                              dependency_lock_path=ROOT / 'runtime-locks/26.3-fabric-mods.json')

    def test_complete_matrix_dispatches_to_both_validators(self):
        result = self.verify()
        self.assertEqual(len(result['runs']), len(self.runs))
        self.assertEqual(self.restart.call_count, sum(run['restart'] for run in self.runs))
        self.assertEqual(self.ordinary.call_count, sum(not run['restart'] for run in self.runs))
        self.assertEqual(result['contract_sha256'], digest(self.contract))
        self.assertFalse(result['releaseAcceptance'])

    def test_external_library_installation_required(self):
        number, = (number for number, run in enumerate(self.runs)
                   if run.get('externalLibrary') and run['backend'] == 'opengl')
        self.results[self.root / (str(number) + '.json')]['externalLibrary'] = False
        with self.assertRaisesRegex(ValueError, 'library'):
            self.verify()

    def test_missing_run_rejected_before_validation(self):
        self.rows.pop()
        with self.assertRaisesRegex(ValueError, 'coverage differs'):
            self.verify()
        self.ordinary.assert_not_called()
        self.restart.assert_not_called()

    def test_duplicate_run_rejected(self):
        self.rows.append(copy.deepcopy(self.rows[0]))
        with self.assertRaisesRegex(ValueError, 'Duplicate run result'):
            self.verify()

    def test_reused_receipt_rejected(self):
        self.rows[1]['receipt'] = self.rows[0]['receipt']
        with self.assertRaisesRegex(ValueError, 'Receipt reused'):
            self.verify()

    def test_restart_requires_explicit_control_receipt(self):
        row, = (row for row in self.rows
                if row['suite'] == 'iris-restart' and row['profile'] == 'iris')
        row.pop('control_receipt')
        with self.assertRaisesRegex(ValueError, 'requires an explicit control receipt'):
            self.verify()

    def test_control_receipt_hash_is_checked(self):
        row, = (row for row in self.rows
                if row['suite'] == 'iris-restart' and row['profile'] == 'iris')
        control = self.root / row['control_receipt']['path']
        control.write_text('{"tampered":true}')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
            self.verify()

    def test_ordinary_row_rejects_control_receipt(self):
        row, = (row for row in self.rows
                if (row['suite'], row['profile'], row['backend']) == ('ordinary', 'none', 'opengl'))
        row['control_receipt'] = {'path': row['receipt']['path'],
                                  'sha256': row['receipt']['sha256']}
        with self.assertRaisesRegex(ValueError, 'Ordinary result cannot include'):
            self.verify()

    def test_wrong_backend_rejected(self):
        self.results[self.root / '0.json']['backend'] = 'unexpected'
        with self.assertRaisesRegex(ValueError, 'differs from required configuration'):
            self.verify()

    def test_wrong_startup_mode_rejected(self):
        for number, run in enumerate(self.runs):
            if run['suite'] != 'startup-cold':
                continue
            result = self.results[self.root / (str(number) + '.json')]
            for mode in ('warm', 'damaged', None):
                result['startupMode'] = mode
                with self.subTest(mode=mode), self.assertRaisesRegex(
                        ValueError, 'differs from required configuration'):
                    self.verify()
            result['startupMode'] = 'cold'
            self.verify()
            return
        self.fail('Cold startup suite missing')

    def test_incomplete_scenario_list_rejected(self):
        self.results[self.root / '0.json']['scenarios'] = ['Example.incomplete']
        with self.assertRaisesRegex(ValueError, 'differs from required configuration'):
            self.verify()

    def test_missing_driver_hash_rejected(self):
        self.drivers.pop('ordinary')
        with self.assertRaisesRegex(ValueError, 'hashes must cover'):
            self.verify()

    def test_changed_receipt_rejected(self):
        (self.root / '0.json').write_text('{"changed":true}')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
            self.verify()

    def test_failed_restart_rejected(self):
        self.restart.side_effect = ValueError('Restart run failed')
        with self.assertRaisesRegex(ValueError, 'Restart run failed'):
            self.verify()


class FabricCandidateTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.catalog = load_catalog()
        self.target = '26.3-fabric'
        (self.root / 'catalog.json').write_text(json.dumps(self.catalog))
        (self.root / 'source-inventory.json').write_text('{"schema": 1, "sources": []}')
        for name in ('artifact.jar', 'sources.jar', 'driver.jar'):
            (self.root / name).write_bytes(name.encode())
        for source, name in [
                ('runtime-locks/26.3-fabric-scenarios.json', 'contract.json'),
                ('runtime-locks/26.3-fabric-linux-x86_64.json', 'runtime.json'),
                ('runtime-locks/26.3-fabric-mods.json', 'mods.json'),
                ('renderers/renderpearl/src/processedGametest/resources/fabric.mod.json', 'metadata.json')]:
            (self.root / name).write_bytes((ROOT / source).read_bytes())
        runs = required_runs(select_targets(self.catalog, self.target)[0], read_json(self.root / 'contract.json'))
        inventory = [{'id': self.target, 'artifact': 'artifact.jar', 'sources': 'sources.jar',
                      'source_inventory': 'source-inventory.json',
                      'client_tests': {'catalog': 'catalog.json', 'contract': 'contract.json',
                                       'ordinary_metadata': 'metadata.json', 'runtime_lock': 'runtime.json',
                                       'dependency_lock': 'mods.json',
                                       'drivers': {run['suite']: 'driver.jar' for run in runs}}}]
        def reference(name):
            return {'path': name, 'sha256': digest(self.root / name)}

        record = inventory[0]
        for key in ('artifact', 'sources', 'source_inventory'):
            record[key] = reference(record[key])
        client = record['client_tests']
        for key in ('catalog', 'contract', 'ordinary_metadata', 'runtime_lock', 'dependency_lock'):
            client[key] = reference(client[key])
        client['drivers'] = {suite: reference(name) for suite, name in client['drivers'].items()}
        inventory.append(dict(record, id='26.3-quilt'))
        self.manifest = {'schema': 2, 'release': 'v2.0.0-rc.1', 'commit': 'a' * 40,
                         'catalog_sha256': catalog_digest(self.catalog),
                         'selected_targets': [item['id'] for item in inventory], 'targets': inventory}
        self.path = self.root / 'candidate.json'
        self.path.write_text(json.dumps(self.manifest))
        self.results = self.enterContext(patch('fabric_acceptance.verify_results',
                                              return_value={'releaseAcceptance': False}))

    def verify(self):
        return verify_candidate_results(self.path, self.target, self.root / 'results.json')

    def test_candidate_supplies_expected_artifacts_and_source(self):
        result = self.verify()
        args, kwargs = self.results.call_args
        self.assertEqual(kwargs['source_commit'], 'a' * 40)
        self.assertEqual(kwargs['candidate_sha256'], digest(self.root / 'artifact.jar'))
        self.assertEqual(kwargs['metadata_path'], self.root / 'metadata.json')
        self.assertEqual(set(args[3].values()), {digest(self.root / 'driver.jar')})
        self.assertEqual(result['manifest_sha256'], digest(self.path))
        self.assertEqual(result['release'], 'v2.0.0-rc.1')
        self.assertFalse(result['releaseAcceptance'])

    def test_changed_candidate_artifact_rejected(self):
        (self.root / 'artifact.jar').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
            self.verify()
        self.results.assert_not_called()

    def test_changed_test_driver_rejected(self):
        (self.root / 'driver.jar').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
            self.verify()

    def test_changed_contract_rejected(self):
        (self.root / 'contract.json').write_text('{}')
        with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
            self.verify()

    def test_wrong_catalog_digest_rejected(self):
        self.manifest['catalog_sha256'] = '0' * 64
        self.path.write_text(json.dumps(self.manifest))
        with self.assertRaisesRegex(ValueError, 'catalog or target selection differs'):
            self.verify()

    def test_missing_target_rejected(self):
        with self.assertRaisesRegex(ValueError, 'absent from candidate'):
            verify_candidate_results(self.path, '26.2-fabric', self.root / 'results.json')


if __name__ == '__main__':
    unittest.main()

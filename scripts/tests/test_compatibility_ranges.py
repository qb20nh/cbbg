import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
from unittest.mock import Mock, patch

from compatibility_ranges import (artifact_requirements, declared_ranges, evaluate_pairs, extra_minecraft,
                                  fabric_pairs, loader_pairs, target_artifact)
from compatibility_catalog import Catalogs, download, fabric_metadata
from runtime_catalog import load_catalog, select_targets


def archive(files):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, 'w') as jar:
        for path, value in files.items():
            jar.writestr(path, json.dumps(value) if isinstance(value, (dict, list)) else value)
    return buffer.getvalue()


def target(name):
    return select_targets(load_catalog(), name)[0]


class CompatibilityRangesTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)

    def test_selects_one_release_jar_by_owner_even_for_shared_targets(self):
        quilt = target('26.1.2-quilt')
        expected = self.base / 'cbbg-1.5.1-rc.1+mc26.1-fabric.jar'
        expected.touch()
        (self.base / 'cbbg-1.5.1-rc.1+mc26.1-fabric-sources.jar').touch()
        (self.base / 'cbbg-lib-1.1.0+mc26.1-fabric.jar').touch()
        self.assertEqual(expected, target_artifact(self.base, quilt))
        with self.assertRaisesRegex(ValueError, 'exactly one'):
            target_artifact(self.base, target('26.2-fabric'))
        (self.base / 'cbbg-1.5.1+mc26.1-fabric.jar').touch()
        with self.assertRaisesRegex(ValueError, 'exactly one'):
            target_artifact(self.base, quilt)

    def test_preserves_nested_fabric_requirements_and_rejects_missing_library(self):
        nested = 'META-INF/jars/cbbg-lib.jar'
        files = {'fabric.mod.json': {'id': 'cbbg', 'version': '1.0', 'depends': {
            'minecraft': '1.21.1', 'fabricloader': '>=0.16.0', 'fabric': '*', 'cbbg_lib': '>=1.1.0 <2.0.0'
        }, 'jars': [{'file': nested}]}}
        with self.assertRaisesRegex(ValueError, 'Missing'):
            artifact_requirements(archive(files))
        files[nested] = archive({'fabric.mod.json': {
            'id': 'cbbg_lib', 'version': '1.1.0+mc1.21.1-fabric', 'depends': {'fabricloader': '>=0.17.0'}
        }})
        product = artifact_requirements(archive(files))
        self.assertEqual({'fabricloader': '>=0.17.0'}, product['requirements']['cbbg_lib'])
        self.assertEqual('1.1.0+mc1.21.1-fabric', product['embedded']['cbbg_lib'])
        self.assertEqual('*', product['requirements']['cbbg']['fabric'])

    def test_legacy_forge_has_a_mixin_requirement_without_a_forge_floor(self):
        for mc, mod, version in [('1.7.10', 'unimixins', '0.3.0'), ('1.12.2', 'mixinbooter', '11.17')]:
            dependency = mod + '@[' + version + ',)'
            product = artifact_requirements(archive({'mcmod.info': [{
                'modid': 'cbbg', 'version': '1.5.1', 'mcversion': mc,
                'requiredMods': [dependency], 'dependencies': [dependency]
            }]}))
            self.assertEqual({'minecraft': '[' + mc + ']', mod: '[' + version + ',)'},
                             product['requirements']['cbbg'])

    def test_forge_union_jarjar_and_neoforge_required_default(self):
        descriptor = """modLoader = "javafml"
loaderVersion = "[47,)"
[[mods]]
modId = "cbbg"
version = "1.5.1"
[[dependencies.cbbg]]
modId = "minecraft"
mandatory = true
versionRange = "[1.20.1,1.20.2)"
[[dependencies.cbbg]]
modId = "forge"
mandatory = true
versionRange = "[47.1.106],[47.4.23,)"
[[dependencies.cbbg]]
modId = "optional"
mandatory = false
versionRange = "[1,)"
"""
        jarjar = {'identifier': {'group': 'io.github.llamalad7', 'artifact': 'mixinextras-forge'},
                  'version': {'range': '[0.5.3,)', 'artifactVersion': '0.5.3'}, 'path': 'm.jar'}
        product = artifact_requirements(archive({
            'META-INF/mods.toml': descriptor, 'META-INF/jarjar/metadata.json': {'jars': [jarjar]},
            'm.jar': archive({'test': b''})
        }))
        self.assertEqual({'minecraft': '[1.20.1,1.20.2)', 'forge': '[47.1.106],[47.4.23,)',
                          'language-loader': '[47,)'},
                         product['requirements']['cbbg'])
        self.assertEqual('[0.5.3,)', product['requirements']['jarjar']['mixinextras-forge'])
        self.assertEqual('0.5.3', product['embedded']['mixinextras-forge'])
        descriptor = descriptor.replace('mandatory = true', '').replace('mandatory = false', 'type = "optional"')
        product = artifact_requirements(archive({'META-INF/neoforge.mods.toml': descriptor}))
        self.assertIn('forge', product['requirements']['cbbg'])
        self.assertNotIn('optional', product['requirements']['cbbg'])

    def test_fabric_api_nested_requirements_are_anded_and_arrays_are_ored(self):
        nested = archive({'fabric.mod.json': {'id': 'module', 'version': '1',
                          'depends': {'fabricloader': ['>=0.18.0', '=0.16.0']},
                          'breaks': {'minecraft': '1.20.1'}}})
        api = fabric_metadata(archive({'fabric.mod.json': {
            'id': 'fabric-api', 'version': '0.77.0', 'provides': ['fabric'],
            'depends': {'fabricloader': '>=0.15.0'}, 'jars': [{'file': 'test.jar'}]
        }, 'test.jar': nested}))
        self.assertEqual(['fabric'], api['provides'])
        self.assertCountEqual([['>=0.15.0'], ['>=0.18.0', '=0.16.0']], api['depends']['fabricloader'])
        self.assertEqual([['1.20.1']], api['breaks']['minecraft'])

    def test_catalogs_reject_dtd_even_without_entities(self):
        catalog = Catalogs(self.base, offline=True)
        data = b'<metadata><versioning><versions><version>0.8.7</version></versions></versioning></metadata>'
        with patch.object(catalog, 'read', return_value=b'<!DOCTYPE metadata>' + data), self.assertRaises(ValueError):
            catalog.maven('fabric-api')
        with patch.object(catalog, 'read', return_value=data):
            self.assertEqual({'0.8.7'}, catalog.maven('fabric-api'))

    def test_download_rejects_non_https_sources(self):
        with self.assertRaisesRegex(ValueError, 'HTTPS'):
            download('data:text/plain,catalog')

    def test_download_never_follows_redirects(self):
        from http.client import HTTPSConnection
        with patch.object(HTTPSConnection, 'request') as request, patch.object(HTTPSConnection, 'getresponse') as get:
            get.return_value.status = 302
            with self.assertRaisesRegex(ValueError, '302'):
                download('https://maven.fabricmc.net/test?key=value')
            request.assert_called_once()
            self.assertEqual(('GET', '/test?key=value'), request.call_args.args[:2])
            get.return_value.read.assert_not_called()

    def test_catalog_misses_and_unknown_dependencies_fail_closed(self):
        catalog = Catalogs(self.base, offline=True)
        with self.assertRaisesRegex(ValueError, 'offline'):
            catalog.versions(target('1.21.1-fabric'), 'fabricloader')
        with self.assertRaisesRegex(ValueError, 'unknown-required'):
            catalog.versions(target('1.21.1-fabric'), 'unknown-required')

    def test_quilt_versions_are_not_their_provided_fabric_versions(self):
        class Index:
            @staticmethod
            def quilt():
                return {'0.29.0': {'fabric': '0.16.14'}, '0.29.1': {'fabric': '0.16.14'},
                        '0.30.2': {'fabric': '0.19.5'}}

        self.assertEqual([('0.29.0', '0.16.14'), ('0.29.1', '0.16.14'), ('0.30.2', '0.19.5')],
                         loader_pairs(target('1.18.2-quilt'), Index()))

    def test_nested_bounds_preserve_holes_and_gate_coincidental_versions(self):
        rows = [('cbbg', 'minecraft', '>=26.1 <26.2', {'26.1', '26.1.1', '26.1.2'}),
                ('cbbg_lib', 'minecraft', '>=26.1 <26.2', {'26.1', '26.1.1', '26.1.2'}),
                ('cbbg', 'minecraft', '!=26.1.1', {'26.1', '26.1.1', '26.1.2'})]
        verdicts = {('fabric', spec, v): not (spec == '!=26.1.1' and v == '26.1.1')
                    for _, _, spec, versions in rows for v in versions}
        _, allowed = declared_ranges(rows, 'fabric', verdicts)
        self.assertEqual({'26.1', '26.1.2'}, allowed['minecraft'])
        self.assertEqual([], extra_minecraft(target('26.1-fabric'), load_catalog(), allowed))
        self.assertEqual(['26.1'], extra_minecraft(target('26.1.2-quilt'), load_catalog(), allowed))

    def test_checks_interior_pairs_including_fabric_id_and_transitive_constraints(self):
        class Index:
            @staticmethod
            def versions(_, name):
                return {'0.19.5', '0.20.0', '0.20.1'}

            @staticmethod
            def fabric(name, version):
                if name == 'fabric-loader':
                    return {}
                return {'id': 'fabric', 'provides': [], 'breaks': {'fabricloader': [['0.20.0']]}}

        allowed = {'fabricloader': Index.versions(None, ''), 'fabric': {'0.58.0', '0.58.1'}}
        pairs = list(fabric_pairs(target('1.18.2-fabric'), allowed, Index()))
        evaluate_pairs(pairs, lambda checks: {c: c[1] == c[2] for c in checks})
        self.assertEqual(6, len(pairs))
        self.assertEqual(['0.20.0', '0.20.0'], [p['loader_version'] for p in pairs if p['metadata'] == 'excluded'])
        allowed['fabric-api'] = allowed.pop('fabric')
        pairs = list(fabric_pairs(target('1.18.2-fabric'), allowed, Index()))
        evaluate_pairs(pairs, lambda checks: {c: c[1] == c[2] for c in checks})
        self.assertTrue(all('Missing fabric-api' in p['reason'] for p in pairs))

    def test_old_modrinth_builds_have_a_single_file_with_no_primary_flag(self):
        catalog = Catalogs(self.base, offline=True)
        url = 'https://cdn.modrinth.com/data/P7dR8mSH/versions/abc/fabric-api-0.58.6+1.19.2.jar'
        item = {'url': url, 'primary': False, 'hashes': {'sha512': 'a' * 128}}
        record = {'version_number': '0.58.6+1.19.2', 'files': [item]}
        with patch.object(catalog, 'modrinth', return_value=[record]), patch.object(catalog, 'inspect') as inspect:
            catalog.fabric('fabric-api', record['version_number'])
            inspect.assert_called_once_with(url, 'a' * 128, fabric_metadata)

    def test_api_inventory_spans_whole_shared_family_on_fabric_and_quilt(self):
        catalog = Catalogs(self.base, offline=True)
        available = {'0.145.1+26.1', '0.145.4+26.1.1', '0.155.3+26.1.2'}
        with patch.object(catalog, 'maven', return_value=available | {'0.159.0+26.2'}), \
                patch.object(catalog, 'modrinth', return_value=[]):
            for key in ('26.1-fabric', '26.1.1-fabric', '26.1.2-quilt'):
                self.assertEqual(available, catalog.versions(target(key), 'fabric-api'), key)

    def test_direct_fabric_alternatives_and_nested_intersection_keep_only_actual_matches(self):
        rows = [('cbbg', 'minecraft', ['26.1', '26.1.2'], {'26.1', '26.1.1', '26.1.2'}),
                ('cbbg_lib', 'minecraft', '26.1.2', {'26.1', '26.1.1', '26.1.2'})]
        matches = {('fabric', term, v): term == v for term in ('26.1', '26.1.2') for v in rows[0][3]}
        records, allowed = declared_ranges(rows, 'fabric', matches)
        self.assertEqual(['26.1', '26.1.2'], records[0]['admitted'])
        self.assertEqual({'26.1.2'}, allowed['minecraft'])

    def test_corrupt_catalog_download_is_never_cached_or_parsed(self):
        catalog = Catalogs(self.base)
        with patch('compatibility_catalog.download', return_value=b'wrong') as fetch:
            with self.assertRaisesRegex(ValueError, 'Checksum mismatch'):
                catalog.inspect('https://example.org/library.jar', '0' * 128, fabric_metadata)
            fetch.assert_called_once()
        self.assertEqual([], list(self.base.iterdir()))
        self.assertEqual({}, catalog.sources)

    def test_extra_minecraft_uses_the_api_for_the_game_and_the_original_quilt_loader(self):
        from compatibility_ranges import probe_target
        quilt = target('26.1.2-quilt')
        probe = probe_target(quilt, '26.1', load_catalog())
        self.assertEqual('26.1-quilt', probe['id'])
        self.assertEqual('26.1-fabric', probe['artifactOf'])
        self.assertEqual('0.30.2', probe['dependencies']['loader'])
        self.assertEqual('0.145.1+26.1', probe['dependencies']['fabricApi'])
        self.assertEqual({'none': ['opengl']}, probe['compatibilityProfiles'])
        self.assertFalse(probe['implemented'])
        self.assertEqual('0.155.3+26.1.2', quilt['dependencies']['fabricApi'])

    def test_unexpected_fabric_and_forge_metadata_cannot_count_as_a_complete_scan(self):
        from compatibility_ranges import check_required
        for key, deps in [
                ('1.21.1-quilt', {'minecraft', 'java', 'fabric-api'}),
                ('1.18.2-fabric', {'minecraft', 'java', 'fabricloader'}),
                ('1.12.2-legacy-fabric', {'minecraft', 'java', 'fabricloader', 'fabric-api'}),
                ('1.12.2-forge', {'minecraft'}), ('1.7.10-forge', {'minecraft'}),
                ('1.21.1-neoforge', {'minecraft', 'forge'}), ('26.3-forge', {'minecraft', 'neoforge'})]:
            with self.subTest(target=key), self.assertRaisesRegex(ValueError, 'Missing'):
                check_required(target(key), deps)

    def test_scan_preserves_a_failed_pin_even_if_other_pairs_would_work(self):
        from compatibility_ranges import pinned_issues
        spec = target('26.1.2-quilt')
        pair = dict(loader='quilt', loader_version='0.30.2', metadata='admitted',
                    dependency='fabric-api', version='0.145.1+26.1')
        issues = pinned_issues(spec, {'embedded': {}}, {'minecraft': {'26.1.2'}}, [pair])
        self.assertTrue(any('quilt' in issue for issue in issues))

    def test_probe_catalog_never_promotes_new_versions_to_support(self):
        from compatibility_ranges import probe_catalog
        catalog = load_catalog()
        report = {'26.1.2-quilt': {'extraMinecraft': ['26.1', '26.1.1']},
                  '26.1-fabric': {'extraMinecraft': []}}
        probes = probe_catalog(catalog, report)
        self.assertEqual({'26.1-quilt', '26.1.1-quilt'},
                         {t['id'] for t in probes['targets'] if t.get('probeOf')})
        self.assertEqual(catalog, load_catalog())
        self.assertEqual('26.1.2-quilt', select_targets(probes, '26.1-quilt')[0]['probeOf'])
        self.assertEqual('fabric-modern', select_targets(probes, '26.1-fabric')[0]['buildProfile'])

    def test_fabric_parity_launcher_loads_probe_versions_only_with_explicit_catalog(self):
        import subprocess
        import sys
        from runtime_catalog import ROOT
        base = [sys.executable, ROOT / 'scripts/fabric_parity_runtime.py', '--target', '26.1-quilt', '--help']
        ordinary = subprocess.run(base, check=False, capture_output=True, text=True)
        self.assertNotEqual(0, ordinary.returncode)
        file = self.base / 'probe-targets.json'
        probe = dict(target('26.1.2-quilt'), id='26.1-quilt', minecraft='26.1', implemented=False)
        file.write_text(json.dumps({'schema': 1, 'targets': [target('26.1-fabric'), probe]}))
        subprocess.run([*base[:2], '--probe-catalog', file, *base[2:]], check=True, capture_output=True, text=True)

    def test_storefront_evidence_rejects_unverified_or_overridden_trials(self):
        from coincidental_compatibility import check_trial
        trial = {'dependencyMinimumTest': False, 'profile': 'none', 'backendRequested': 'opengl',
                 'releaseAcceptance': False}
        target_spec = {'id': '26.1-quilt', 'implemented': False, 'probeOf': '26.1.2-quilt',
                       'backends': ['opengl']}
        report = {'pinnedIssues': [], 'admittedPairs': 2, 'sha256': 'a' * 64}
        check_trial(self.base, target_spec, report, trial, 'a' * 64)
        for bad in [{'dependencyMinimumTest': True}, {'dependencyOverridesSha256': 'b' * 64}, {'profile': 'sodium'}]:
            with self.assertRaises(ValueError):
                check_trial(self.base, target_spec, report, dict(trial, **bad), 'a' * 64)
        with self.assertRaises(ValueError):
            check_trial(self.base, target_spec, report, trial, 'c' * 64)
        with self.assertRaises(ValueError):
            check_trial(self.base, target_spec, dict(report, pinnedIssues=['minecraft']), trial, 'a' * 64)
        with self.assertRaises(ValueError):
            check_trial(self.base, dict(target_spec, implemented=True), report, trial, 'a' * 64)
        (self.base / 'config').mkdir()
        (self.base / 'config/fabric_loader_dependencies.json').write_text('{}')
        with self.assertRaises(ValueError):
            check_trial(self.base, target_spec, report, trial, 'a' * 64)

    def test_compatibility_requires_the_main_pixel_suite_for_the_same_backend(self):
        from coincidental_compatibility import compatibility_runs
        for name in ('1.20.1-fabric', '1.20.1-quilt'):
            self.assertEqual(['opengl-pixels'], compatibility_runs(target(name), 'opengl')[1])
        for name in ('1.21.1-fabric', '1.21.1-quilt'):
            self.assertEqual(['com.qb20nh.cbbg.gametest.ReleaseWorldPixelsGameTest'],
                             compatibility_runs(target(name), 'opengl')[1])
        for name in ('1.16.5-fabric', '1.16.5-quilt', '1.12.2-legacy-fabric', '26.3-fabric'):
            self.assertIsNone(compatibility_runs(target(name), 'opengl')[1])
        with self.assertRaisesRegex(ValueError, 'dithering'):
            compatibility_runs(target('26.4-fabric'), 'opengl')

    def test_compatibility_rejects_missing_or_substituted_pixel_runs(self):
        from coincidental_compatibility import verify_pixels
        expected = ['opengl-pixels']
        verify = Mock()
        with self.assertRaisesRegex(ValueError, 'pixel_receipt'):
            verify_pixels({}, expected, 'opengl', verify)
        case = {'pixel_receipt': 'receipt', 'pixel_driver': 'driver'}
        valid = dict(backend='opengl', scenarios=expected,
                     externalLibrary=False, receipt_sha256='a' * 64)
        for change in (dict(backend='vulkan'), dict(scenarios=['world']), dict(externalLibrary=True)):
            verify.return_value = dict(valid, **change)
            with self.assertRaisesRegex(ValueError, 'pixel'):
                verify_pixels(case, expected, 'opengl', verify)
        verify.return_value = valid
        self.assertEqual('a' * 64, verify_pixels(case, expected, 'opengl', verify))

    def test_world_pixel_comparison_requires_visible_changes_and_no_errors_in_both_modes(self):
        from coincidental_compatibility import verify_world_pixels
        for mode in ('enabled', 'demo'):
            path = self.base / 'world-pixels' / mode / 'comparison.json'
            path.parent.mkdir(parents=True)
            path.write_text(json.dumps(dict(changedChannels=10, mismatchedChannels=0)))
        verify_world_pixels(self.base)
        for changed, mismatched in [(0, 0), (10, 1)]:
            path.write_text(json.dumps(dict(changedChannels=changed, mismatchedChannels=mismatched)))
            with self.assertRaisesRegex(ValueError, 'demo'):
                verify_world_pixels(self.base)

    def test_storefront_release_comes_from_the_exact_jar_and_owner(self):
        from coincidental_compatibility import verified_version
        trial = {'artifactOf': '26.1-fabric'}
        version = '1.5.1-rc.1+mc26.1-fabric'
        artifact = self.base / ('cbbg-' + version + '.jar')
        contents = archive({'fabric.mod.json': {
            'id': 'cbbg', 'version': version, 'depends': {'minecraft': '~26.1'}
        }})
        artifact.write_bytes(contents)
        scan = artifact_requirements(contents)
        self.assertEqual('1.5.1-rc.1', verified_version(artifact, trial, scan))
        for edits in [{'version': '../unrelated+mc26.1-fabric'}, {'version': '1.5.1+mc26.1-fabric'},
                      {'sha256': '0' * 64}]:
            with self.assertRaises(ValueError):
                verified_version(artifact, trial, dict(scan, **edits))
        with self.assertRaises(ValueError):
            verified_version(artifact, {'artifactOf': '26.1-quilt'}, scan)
        with self.assertRaises(ValueError):
            verified_version(artifact.rename(self.base / 'cbbg-1.5.1+mc26.1-fabric.jar'), trial, scan)

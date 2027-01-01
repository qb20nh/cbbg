from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from fabric_dependency_lock import locked_dependencies
from parity_evidence import read_json
from quilt_api_smoke import BUNDLES, check_modules, prepare
from runtime_catalog import load_catalog, select_targets


class QuiltApiSmokeTests(unittest.TestCase):
    def test_probe_substitutes_only_the_api_with_its_own_pin(self):
        for name, (_, version, checksum) in BUNDLES.items():
            with self.subTest(name=name), tempfile.TemporaryDirectory() as temp:
                output = Path(temp) / 'probe'
                jar = Path(temp) / 'wrong.jar'
                jar.write_bytes(b'wrong version')
                with self.assertRaisesRegex(ValueError, 'QFAPI bundle'):
                    prepare(name, jar, output)
                with patch('quilt_api_smoke.digest', return_value=checksum):
                    prepare(name, jar, output)
                target, = select_targets(load_catalog(output / 'probe-catalog.json'), name)
                original, = select_targets(load_catalog(), name)
                self.assertNotEqual(original['dependencies']['fabricApi'], version)
                original['dependencies']['fabricApi'] = version
                self.assertEqual(target, original)
                deps = locked_dependencies(target, 'none', read_json(output / 'qfapi-lock.json'))
                self.assertEqual(set(deps), {'fabricApi'})
                self.assertEqual(deps['fabricApi']['sha256'], checksum)

    def test_requires_loader_qsl_and_qfapi(self):
        modules = ['quilt_loader', 'quilt_base', 'quilted_fabric_api']
        rows = [f'| {name}    | 1.0 |' for name in modules]
        check_modules('\n'.join(rows))
        for row in rows:
            with self.assertRaises(ValueError):
                check_modules('\n'.join(r for r in rows if r != row) + '\n| quilted_fabric_api_base |')

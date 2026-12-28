import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

from neoforge_library_smoke import (
    CLIENT_LOG, CONSUMER_JAR, LIBRARY_JAR, case_identity, observe, verify_case,
)
from parity_evidence import digest


SHADER_SHA256 = 'a' * 64
LOG = (
    ' - cbbg_lib (jar(mods/cbbg-lib.jar))\n'
    ' - cbbg_neoforge_library_consumer (jar(mods/cbbg-library-consumer.jar))\n'
    'Using graphics backend OpenGL, using drivers: NVIDIA\n'
    f'CBBG_NEOFORGE_LIBRARY_OK backend=OpenGL algorithm=3 shaderSha256={SHADER_SHA256}\n'
)


class NeoForgeLibrarySmokeTests(unittest.TestCase):
    def test_requires_exact_library_marker_and_backend(self):
        self.assertEqual(observe(LOG, 'opengl', SHADER_SHA256),
                         {'graphics_driver': 'NVIDIA', 'shader_sha256': SHADER_SHA256})
        for log, backend in (
            (LOG, 'vulkan'),
            (LOG.replace(SHADER_SHA256, 'b' * 64), 'opengl'),
            (LOG.replace('algorithm=3', 'algorithm=2'), 'opengl'),
            (LOG + ' - cbbg (jar(mods/cbbg.jar))\n', 'opengl'),
            (LOG.replace('cbbg-lib.jar', 'cbbg.jar > cbbg-lib.jar'), 'opengl'),
            (LOG + LOG.splitlines()[-1], 'opengl'),
        ):
            with self.subTest(backend=backend, log=log), self.assertRaisesRegex(ValueError, 'mismatched'):
                observe(log, backend, SHADER_SHA256)

    def test_replays_exact_installed_pair_and_receipt(self):
        with tempfile.TemporaryDirectory() as temporary:
            results = Path(temporary).resolve()
            game = results / 'opengl' / 'none'
            mods = game / 'mods'
            mods.mkdir(parents=True)
            library, consumer = mods / LIBRARY_JAR, mods / CONSUMER_JAR
            library.write_bytes(b'library')
            consumer.write_bytes(b'consumer')
            inputs = SimpleNamespace(shader_sha256=SHADER_SHA256, identity={
                'manifest_sha256': 'f' * 64, 'candidate_sha256': digest(library), 'driver_sha256': digest(consumer),
            })
            log = game / CLIENT_LOG
            log.write_text(LOG)
            receipt = game / 'result.json'
            row = {'identity': case_identity(inputs, 'opengl'), 'exit_code': 0,
                   'client_log_sha256': digest(log), 'observations': observe(LOG, 'opengl', SHADER_SHA256)}
            receipt.write_text(json.dumps(row))
            self.assertEqual(verify_case(inputs, results, 'opengl')['receipt_sha256'], digest(receipt))

            (mods / 'cbbg.jar').touch()
            with self.assertRaisesRegex(ValueError, 'installed mod set differs'):
                verify_case(inputs, results, 'opengl')
            (mods / 'cbbg.jar').unlink()

            receipt.write_text(json.dumps(dict(row, exit_code=False)))
            with self.assertRaisesRegex(ValueError, 'did not exit cleanly'):
                verify_case(inputs, results, 'opengl')
            receipt.write_text(json.dumps(row))

            log.write_text(LOG + '\n')
            with self.assertRaisesRegex(ValueError, 'Changed evidence file: client.log'):
                verify_case(inputs, results, 'opengl')
            log.write_text(LOG)
            library.write_bytes(b'other library')
            with self.assertRaisesRegex(ValueError, 'Changed evidence file: mods/cbbg-lib.jar'):
                verify_case(inputs, results, 'opengl')

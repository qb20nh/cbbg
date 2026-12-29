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
    f'CBBG_NEOFORGE_LIBRARY_OK backend=OpenGL algorithm=3 gpuCases=33 shaderSha256={SHADER_SHA256}\n'
)


class NeoForgeLibrarySmokeTests(unittest.TestCase):
    def test_requires_exact_library_marker_and_backend(self):
        self.assertEqual(observe(LOG, 'opengl', SHADER_SHA256),
                         {'graphics_driver': 'NVIDIA', 'gpu_cases': 33, 'shader_sha256': SHADER_SHA256})
        for log, backend in (
            (LOG, 'vulkan'),
            (LOG.replace('gpuCases=33 ', ''), 'opengl'),
            (LOG.replace('gpuCases=33', 'gpuCases=32'), 'opengl'),
            (LOG.replace(SHADER_SHA256, 'b' * 64), 'opengl'),
            (LOG.replace('algorithm=3', 'algorithm=2'), 'opengl'),
            (LOG + ' - cbbg (jar(mods/cbbg.jar))\n', 'opengl'),
            (LOG.replace('cbbg-lib.jar', 'cbbg.jar > cbbg-lib.jar'), 'opengl'),
            (LOG + LOG.splitlines()[-1], 'opengl'),
        ):
            with self.subTest(backend=backend, log=log), self.assertRaisesRegex(ValueError, 'mismatched'):
                observe(log, backend, SHADER_SHA256)

    def test_opengl_only_clients_require_live_gl_and_standalone_files(self):
        log = LOG.replace('Using graphics backend OpenGL, using drivers: NVIDIA', 'CBBG_LIBRARY_GL driver=NVIDIA')
        legacy = ''.join(f'Found mod file "{name}" [locator: {{mods folder locator at /game/mods}}]\n'
                         for name in (LIBRARY_JAR, CONSUMER_JAR)) + '\n'.join(log.splitlines()[2:])
        for target, sample in (('1.21.1-neoforge', legacy), ('1.21.11-neoforge', log), ('26.1.2-neoforge', log)):
            with self.subTest(target=target):
                self.assertEqual(observe(sample, 'opengl', SHADER_SHA256, target)['graphics_driver'], 'NVIDIA')
                for invalid in (sample.replace('CBBG_LIBRARY_GL', 'missing'),
                                sample.replace(LIBRARY_JAR, 'nested.jar'), sample + 'CBBG_LIBRARY_GL driver=dup'):
                    with self.assertRaises(ValueError):
                        observe(invalid, 'opengl', SHADER_SHA256, target)
                with self.assertRaises(ValueError):
                    observe(sample, 'vulkan', SHADER_SHA256, target)
        with self.assertRaises(ValueError):
            observe(log, 'opengl', SHADER_SHA256, '26.2-neoforge')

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
                'target': '26.3-neoforge', 'manifest_sha256': 'f' * 64,
                'candidate_sha256': digest(library), 'driver_sha256': digest(consumer),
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

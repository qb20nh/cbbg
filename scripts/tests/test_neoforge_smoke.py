import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import neoforge_library_smoke
import neoforge_smoke

from neoforge_smoke import (
    CACHE_DAMAGE, CACHE_FRAMES, CACHE_MANIFEST, COLD_MANIFEST, CONFIG, DAMAGED_FRAME,
    DEMO_SCREENSHOTS, DEMO_SOURCE, FIXTURE_SCREENSHOTS, FIXTURE_SOURCE, READBACKS, RESTART_LOG,
    SAVED_CONFIG, SHADER_FALLBACK_IMAGE, VIEWPORT, WINDOW_STAGES, WORLD_SCREENSHOTS, WORLD_SOURCE,
    case_dependencies, case_identity, evidence_files,
    observe, observe_cache, observe_restart, verify_case, verify_shader,
)
from parity_evidence import digest


DISABLED = 'CBBG_SMOKE_DISABLED_OK format=RGBA8_UNORM presentations=0\n'
REENABLED = 'CBBG_SMOKE_REENABLED_OK format=RGBA16_FLOAT presentations=26\n'
RESTARTED = 'CBBG_SMOKE_RESTART_OK format=RGBA8_UNORM presentations=0\n'
BUNDLED_LIBRARY = 'cbbg_lib (jar(mods/cbbg.jar > cbbg-lib.jar))\n'
SETTINGS = 'CBBG_SMOKE_SETTINGS_OK\n'
GENERATED = 'STBN Images generated from math fields.\n'
WARM = 'STBN Frames loaded from cache.\n'
RECOVERED = 'CBBG_SMOKE_CACHE_RECOVERY_OK format=RGBA16_FLOAT presentations=27\n'
ALLOCATION = 'CBBG_SMOKE_ALLOCATION_OK requested=RGBA16_FLOAT fallback=RGBA8_UNORM\n'
READBACK = 'CBBG_SMOKE_READBACK_OK format=RGBA16_FLOAT native=2x2 downscaled=1x1\n'
WORLD_SCREENSHOT = 'CBBG_SMOKE_WORLD_SCREENSHOT_OK frame=9 plain=100 double=200 boundaryAdjustments=0\n'
DEMO_SCREENSHOT = 'CBBG_SMOKE_DEMO_SCREENSHOT_OK frame=8 plain=50 double=100 boundaryAdjustments=0\n'
FIXTURE_SCREENSHOT = 'CBBG_SMOKE_FIXTURE_SCREENSHOT_OK frame=10 plain=30 double=60 boundaryAdjustments=0\n'
SHADER_FALLBACK = ('CBBG rendering disabled after a noise or GPU failure\n'
                   'CBBG_SMOKE_SHADER_FALLBACK_OK attempts=1 presentations=0 closed=true\n'
                   'CBBG_SMOKE_SHADER_RECOVERY_OK format=RGBA16_FLOAT presentations=24\n')
NOTIFIED = 'CBBG_SMOKE_GENERATION_NOTIFIED_OK format=RGBA8_UNORM presentations=0\n'
MUTED = 'CBBG_SMOKE_GENERATION_MUTED_OK format=RGBA8_UNORM presentations=0\n'
WINDOW = ''.join(f'CBBG_SMOKE_WINDOW_{stage}_OK size={w}x{h} fullscreen={str(stage == "FULLSCREEN").lower()}'
                 ' format=RGBA16_FLOAT presentations=24 closed=true\n' for stage, (w, h) in WINDOW_STAGES.items())
WORLD_EXIT = 'CBBG_SMOKE_WORLD_EXIT_OK connected=false\n'
WORLD_REENTRY = 'CBBG_SMOKE_WORLD_REENTRY_OK format=RGBA16_FLOAT presentations=28\n'
LOCALES = ('CBBG_SMOKE_LOCALE_OK locale=en_us keys=1\n'
           'CBBG_SMOKE_LOCALE_OK locale=ko_kr keys=1\n'
           'CBBG_SMOKE_LOCALES_RESTORED_OK locale=en_us\n')


def debug(stage):
    mode = 'ENABLED' if stage == 'SHADER_FAILED' else stage
    return f'CBBG_SMOKE_DEBUG_{stage}_OK cbbg: mode={mode} backend=OpenGL\n'


def write_restart(game):
    (game / 'config').mkdir()
    config = '{"mode":"DISABLED","pixelFormat":"RGBA16F"}'
    (game / CONFIG).write_text(config)
    (game / SAVED_CONFIG).write_text(config)
    (game / RESTART_LOG).write_text(
        BUNDLED_LIBRARY + 'Using graphics backend OpenGL, using drivers: GPU\n'
        + SETTINGS + RESTARTED + GENERATED + RECOVERED)


def write_cache(game):
    (game / '.cbbg').mkdir()
    rows = ['# seed 0', '# algorithm test']
    for name in CACHE_FRAMES:
        frame = game / name
        frame.write_bytes(name.encode())
        rows.append(f'{digest(frame)}  {frame.name}')
    manifest = '\n'.join(rows) + '\n'
    (game / CACHE_MANIFEST).write_text(manifest)
    (game / COLD_MANIFEST).write_text(manifest)
    (game / DAMAGED_FRAME).write_bytes(CACHE_DAMAGE)


class NeoForgeSmokeTests(unittest.TestCase):
    def test_selects_requested_candidate_and_preserves_default(self):
        for runner in (neoforge_smoke, neoforge_library_smoke):
            for options, expected in (([], '26.3-neoforge'), (['--target', '26.4-neoforge'], '26.4-neoforge')):
                argv = ['smoke', '--candidate', 'candidate.json', '--results', 'out', *options, 'verify']
                with self.subTest(runner=runner.__name__, target=expected), patch('sys.argv', argv), \
                        patch.object(runner, 'client_candidate', side_effect=StopIteration) as select:
                    with self.assertRaises(StopIteration):
                        runner.main()
                    select.assert_called_once_with(Path('candidate.json'), expected)

    def test_iris_receipt_requires_at_least_one_rendered_frame(self):
        with tempfile.TemporaryDirectory() as temporary:
            game = Path(temporary)
            markers = ('CBBG_SMOKE_IRIS_ACTIVE_OK format=RGBA8_UNORM\n'
                       'CBBG_SMOKE_IRIS_RECOVERY_OK format=RGBA16_FLOAT\n')
            with self.assertRaisesRegex(ValueError, 'needs a rendered shader frame'):
                verify_shader(game, 'CBBG_SMOKE_IRIS_DRAW_READY frames=0\n' + markers)
            with self.assertRaisesRegex(ValueError, 'must follow a rendered frame'):
                verify_shader(game, markers + 'CBBG_SMOKE_IRIS_DRAW_READY frames=1\n')

    def test_replays_installed_bytes_and_rejects_an_altered_driver(self):
        with tempfile.TemporaryDirectory() as temporary:
            results = Path(temporary)
            game = results / 'opengl' / 'none'
            (game / 'mods').mkdir(parents=True)
            candidate = game / 'mods/cbbg.jar'
            driver = game / 'mods/parity-driver.jar'
            with ZipFile(candidate, 'w') as archive:
                archive.writestr('assets/cbbg/lang/en_us.json', '{"cbbg.config.title":"CBBG settings"}')
                archive.writestr('assets/cbbg/lang/ko_kr.json', '{"cbbg.config.title":"CBBG 설정"}')
            driver.write_bytes(b'driver')
            log = game / 'client.log'
            log.write_text(BUNDLED_LIBRARY + 'Using graphics backend OpenGL, using drivers: GPU\n'
                           + SETTINGS + LOCALES + GENERATED + 'CBBG_SMOKE_WORLD_OK format=RGBA16_FLOAT presentations=24\n'
                           + debug('ENABLED') + ALLOCATION + READBACK + debug('DEMO') + DEMO_SCREENSHOT
                           + WORLD_SCREENSHOT + FIXTURE_SCREENSHOT + debug('SHADER_FAILED') + SHADER_FALLBACK + WINDOW
                           + WORLD_EXIT + WORLD_REENTRY
                           + 'CBBG_SMOKE_RELOAD_OK format=RGBA16_FLOAT presentations=25\n'
                           + DISABLED + debug('DISABLED') + WARM + REENABLED + GENERATED + NOTIFIED + GENERATED + MUTED)
            write_restart(game)
            write_cache(game)
            header = b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR'
            for name, (width, height) in READBACKS.items():
                (game / name).write_bytes(header + width.to_bytes(4, 'big') + height.to_bytes(4, 'big') + b'fixture')
            screenshots = WORLD_SCREENSHOTS | DEMO_SCREENSHOTS | FIXTURE_SCREENSHOTS | {SHADER_FALLBACK_IMAGE: VIEWPORT}
            for name, (width, height) in screenshots.items():
                (game / name).write_bytes(header + width.to_bytes(4, 'big') + height.to_bytes(4, 'big') + bytes(1000))
            (game / WORLD_SOURCE).write_bytes(b'source')
            (game / DEMO_SOURCE).write_bytes(b'demo source')
            (game / FIXTURE_SOURCE).write_bytes(b'fixture source')
            inputs = SimpleNamespace(profiles={'none': {'backends': ['opengl'], 'dependencies': []}},
                                     identity={'candidate_sha256': digest(candidate), 'driver_sha256': digest(driver)})
            receipt = {'identity': case_identity(inputs, 'opengl', 'none', {}), 'exit_codes': [0, 0],
                       'observations': observe(game, 'opengl', False), 'restart': observe_restart(game, 'opengl', 'GPU'),
                       'cache': observe_cache(game),
                       'files': {name: digest(game / name) for name in evidence_files(False)}}
            (game / 'result.json').write_text(json.dumps(receipt))
            report = verify_case(inputs, results, 'opengl', 'none')
            observations = report['observations']
            self.assertEqual('DISABLED', report['restart']['mode'])
            self.assertEqual(64, report['cache']['frames'])
            self.assertEqual(27, report['cache']['recovered_presentations'])
            self.assertEqual(24, observations['presentations'])
            self.assertEqual(25, observations['reload_presentations'])
            self.assertEqual(26, observations['reenabled_presentations'])
            self.assertEqual('RGBA8_UNORM', observations['allocation_fallback'])
            self.assertEqual([1, 1], observations['readback_dimensions']['cbbg-readback-2.png'])
            self.assertEqual(200, observations['world_screenshot']['different_from_double'])
            self.assertEqual(100, observations['demo_screenshot']['different_from_double'])
            self.assertEqual(60, observations['gradient_fixture']['different_from_double'])
            self.assertEqual(1, observations['shader_failure']['compiler_attempts'])
            self.assertEqual({'en_us': 1, 'ko_kr': 1}, observations['locales']['translated_keys'])
            self.assertIn('mode=ENABLED', observations['debug']['SHADER_FAILED'])
            self.assertEqual({'viewport': [1024, 576], 'fullscreen': True, 'presentations': 24,
                              'previous_textures_closed': True}, observations['window']['fullscreen'])
            self.assertEqual({'disconnected': True, 'format': 'RGBA16_FLOAT', 'presentations': 28},
                             observations['world_reentry'])
            self.assertEqual({'format': 'RGBA8_UNORM', 'presentations': 0, 'notified': True, 'muted': True},
                             observations['generation'])
            original_log = log.read_text()
            log.write_text(original_log.replace('locale=ko_kr keys=1', 'locale=fr_fr keys=1'))
            with self.assertRaisesRegex(ValueError, 'locale evidence does not cover the packaged languages'):
                observe(game, 'opengl', False)
            log.write_text(original_log.replace(debug('SHADER_FAILED'), ''))
            with self.assertRaisesRegex(ValueError, 'Missing or out-of-order NeoForge debug evidence'):
                observe(game, 'opengl', False)
            log.write_text(original_log.replace(DEMO_SCREENSHOT + WORLD_SCREENSHOT,
                                                WORLD_SCREENSHOT + DEMO_SCREENSHOT))
            with self.assertRaisesRegex(ValueError, 'Missing same-frame NeoForge demo screenshot'):
                observe(game, 'opengl', False)
            log.write_text(original_log.replace(FIXTURE_SCREENSHOT, ''))
            with self.assertRaisesRegex(ValueError, 'Missing same-frame NeoForge fixture screenshot'):
                observe(game, 'opengl', False)
            log.write_text(original_log.replace(SHADER_FALLBACK, SHADER_FALLBACK.replace('attempts=1', 'attempts=0')))
            with self.assertRaisesRegex(ValueError, 'Missing or out-of-order NeoForge shader fallback evidence'):
                observe(game, 'opengl', False)
            log.write_text(original_log.replace(NOTIFIED + GENERATED + MUTED, NOTIFIED + MUTED))
            with self.assertRaisesRegex(ValueError, 'missing NeoForge regeneration before muted'):
                observe(game, 'opengl', False)
            log.write_text(original_log.replace(WINDOW, WINDOW.replace('closed=true', 'closed=false', 1)))
            with self.assertRaisesRegex(ValueError, 'Missing or out-of-order NeoForge resized window evidence'):
                observe(game, 'opengl', False)
            log.write_text(original_log.replace(WORLD_EXIT + WORLD_REENTRY, WORLD_REENTRY + WORLD_EXIT))
            with self.assertRaisesRegex(ValueError, 'Missing or out-of-order NeoForge world re-entry evidence'):
                observe(game, 'opengl', False)
            log.write_text(original_log)
            with self.assertRaisesRegex(ValueError, 'Unsupported'):
                case_dependencies(inputs, 'vulkan', 'none')
            driver.write_bytes(b'changed driver')
            with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
                verify_case(inputs, results, 'opengl', 'none')
            (game / CACHE_FRAMES[-1]).write_bytes(CACHE_DAMAGE)
            with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
                observe_cache(game)

    def test_rejects_out_of_order_stages_and_insufficient_presentations(self):
        with tempfile.TemporaryDirectory() as temporary:
            game = Path(temporary)
            log = game / 'client.log'
            header = ('cbbg_lib (jar(mods/cbbg.jar > cbbg-lib.jar))\n'
                      'Using graphics backend Vulkan, using drivers: GPU\n'
                      'CBBG_SMOKE_SETTINGS_OK\n')
            world = 'CBBG_SMOKE_WORLD_OK format=RGBA16_FLOAT presentations=24\n'
            reload = 'CBBG_SMOKE_RELOAD_OK format=RGBA16_FLOAT presentations=24\n'
            log.write_text(header + reload + world)
            with self.assertRaisesRegex(ValueError, 'must follow'):
                observe(game, 'vulkan', False)
            log.write_text(header + world + reload.replace('24', '23'))
            with self.assertRaisesRegex(ValueError, 'reload presentation evidence'):
                observe(game, 'vulkan', False)
            log.write_text(header + world + reload + REENABLED + DISABLED)
            with self.assertRaisesRegex(ValueError, 'out-of-order'):
                observe(game, 'vulkan', False)
            log.write_text(header + world + reload + DISABLED + REENABLED)
            with self.assertRaisesRegex(ValueError, 'framebuffer allocation evidence'):
                observe(game, 'vulkan', False)
            log.write_text(header + world + ALLOCATION + reload + DISABLED + REENABLED)
            with self.assertRaisesRegex(ValueError, 'screenshot pixel evidence'):
                observe(game, 'vulkan', False)

    def test_restart_rejects_changed_settings_or_graphics_driver(self):
        with tempfile.TemporaryDirectory() as temporary:
            game = Path(temporary)
            write_restart(game)
            with self.assertRaisesRegex(ValueError, 'matching backend'):
                observe_restart(game, 'opengl', 'other GPU')
            (game / CONFIG).write_text('{"mode":"ENABLED"}')
            with self.assertRaisesRegex(ValueError, 'settings changed'):
                observe_restart(game, 'opengl', 'GPU')

import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import forge_parity_runtime as launcher
from forge_parity_runtime import observe, run, selected_artifacts
from forge_run_evidence import check_installed_jars, verify
from forge_smoke_matrix import audit
from parity_evidence import digest


class ForgeLauncherTests(unittest.TestCase):
    def test_older_forge_targets_cannot_select_early_neoforge(self):
        for target in ('1.7.10-forge', '1.12.2-forge', '1.16.5-forge', '1.18.2-forge', '1.19.2-forge'):
            with self.subTest(target=target), self.assertRaisesRegex(ValueError, 'Unsupported loader for ' + target):
                run(SimpleNamespace(target=target, loader='early-neoforge'))

    def test_launchwrapper_profiles_and_required_mixin_dependencies(self):
        for name, dependency in (('1.7.10-forge', 'unimixins'), ('1.12.2-forge', 'mixinBooter')):
            with self.subTest(target=name):
                args = SimpleNamespace(target=name, loader='forge', compat='none')
                target = launcher.selected_target(launcher.load_catalog(), args)
                lock = launcher.read_json(launcher.ROOT / 'runtime-locks' / (name + '-linux-x86_64.json'))
                self.assertEqual(launcher.runtime_profile(target, args.loader), lock['profile'])
                self.assertEqual(launcher.required_dependencies(target, 'none'), {dependency})
                with self.assertRaisesRegex(ValueError, 'plain smoke'):
                    launcher.selected_target(launcher.load_catalog(), SimpleNamespace(
                        target=name, loader='forge', compat='none', gameplay='enabled'))
                result, _ = observe(self.game, self.gl2_log(), None, 'none', target_id=name)
                self.assertEqual(result['divider'], 191)
                jar = self.game / (dependency + '.jar')
                jar.write_bytes(b'mixin fixture')
                target['dependencies'][dependency + 'Sha256'] = digest(jar)
                spec = [f'{dependency}={jar}']
                self.assertEqual(launcher.checked_dependencies(target, {dependency}, spec), {dependency: jar})
                jar.write_bytes(b'other version')
                with self.assertRaisesRegex(ValueError, 'checksum mismatch'):
                    launcher.checked_dependencies(target, {dependency}, spec)
                with self.assertRaisesRegex(ValueError, 'Expected dependencies'):
                    launcher.checked_dependencies(target, {dependency}, [])

    def test_nothirium_requires_both_renderer_mods_and_the_mixin_bootstrap(self):
        name = '1.12.2-forge'
        args = SimpleNamespace(target=name, loader='forge', compat='nothirium')
        target = launcher.selected_target(launcher.load_catalog(), args)
        self.assertEqual(launcher.required_dependencies(target, args.compat),
                         {'mixinBooter', 'nothirium', 'renderLib'})
        with self.assertRaisesRegex(ValueError, 'Nothirium'):
            observe(self.game, self.gl2_log(), None, args.compat, target_id=name)
        log = self.gl2_log() + '\nCBBG_FORGE_PROFILE_PASS nothirium\n'
        result, _ = observe(self.game, log, None, args.compat, target_id=name)
        self.assertEqual(result['divider'], 191)

    def test_angelica_allows_only_an_empty_version_directory(self):
        directory = self.game / 'mods/1.7.10'
        directory.mkdir(parents=True)
        args = SimpleNamespace(compat='angelica', candidate_sha256='a', driver_sha256='b')
        target = {'id': '1.7.10-forge'}
        mods = {}
        for name in ('mod.jar', 'driver.jar'):
            path = directory.parent / name
            path.write_bytes(b'fixture')
            mods[name] = digest(path)
        identity = dict(mods=mods, candidate='mod.jar', driver='driver.jar', dependencies={})
        with patch.object(launcher, 'selected_artifacts', return_value=([], mods)):
            check_installed_jars(self.game, args, target, identity)
            with self.assertRaisesRegex(ValueError, 'inventory'):
                check_installed_jars(self.game, SimpleNamespace(compat='none'), target, identity)
            (directory / 'extra.jar').write_bytes(b'other')
            with self.assertRaisesRegex(ValueError, 'inventory'):
                check_installed_jars(self.game, args, target, identity)
            (directory / 'extra.jar').unlink()
            directory.rmdir()
            directory.symlink_to(self.game, target_is_directory=True)
            with self.assertRaisesRegex(ValueError, 'inventory'):
                check_installed_jars(self.game, args, target, identity)

    def test_angelica_checks_additional_runtime_jars(self):
        directory = self.game / 'falsepattern'
        directory.mkdir()
        library = directory / 'library.jar'
        library.write_bytes(b'library')
        expected = {'falsepattern/library.jar': digest(library)}
        with patch.object(launcher, 'read_json', return_value=expected):
            self.assertEqual(launcher.angelica_libraries(self.game), list(expected))
            extra = directory / 'extra.jar'
            extra.write_bytes(b'other')
            with self.assertRaisesRegex(ValueError, 'Angelica'):
                launcher.angelica_libraries(self.game)
            extra.unlink()
            library.write_bytes(b'changed')
            with self.assertRaisesRegex(ValueError, 'Angelica'):
                launcher.angelica_libraries(self.game)

    @staticmethod
    def gl2_log(*, settings=False):
        prefix = '[13:09:51] [Render thread/INFO] [STDOUT/]: [com.qb20nh.cbbg.parity.ForgeGl2Smoke:tick:44]: '
        return ''.join(prefix + line + '\n' for line in (
            'CBBG_FORGE_FORMAT_PASS enabled.png format=34842 renderer=Hardware GPU',
            'CBBG GL2 demo divider=191 varied=true',
            'CBBG_FORGE_FORMAT_PASS demo.png format=34842 renderer=Hardware GPU',
            'CBBG_FORGE_FORMAT_PASS disabled.png format=32856 renderer=Hardware GPU',
            'CBBG_FORGE_FORMAT_PASS restored.png format=34842 renderer=Hardware GPU',
            *(['CBBG GL2 settings returned'] if settings else []),
            'CBBG GL2 PASS'))

    def test_gl2_receipt_requires_ordered_hardware_captures_and_demo(self):
        log = self.gl2_log()
        result, files = launcher.observe_gl2(self.game, log)
        self.assertEqual(result['divider'], 191)
        self.assertEqual(files, ['enabled.png', 'demo.png', 'disabled.png', 'restored.png'])
        for invalid in (log.replace('191', '200'), log.replace('true', 'false'),
                        log.replace('32856', '34842'), log.replace('Hardware GPU', 'llvmpipe'),
                        log.replace('GL2 PASS', 'GL2 FAIL'), log + log, self.log):
            with self.assertRaises(ValueError):
                launcher.observe_gl2(self.game, invalid)

    def test_gl2_accepts_mojang_console_messages_without_relaxing_the_smoke_checks(self):
        lines = [line.split('[STDOUT/]: ')[1] for line in self.gl2_log().splitlines()]
        lines.insert(0, '[com.qb20nh.cbbg.parity.InstalledSmoke:checkProfile:42]: CBBG_FORGE_PROFILE_PASS nothirium')
        xml = '\n'.join(f'    <log4j:Message><![CDATA[{line}]]></log4j:Message>' for line in lines)
        for target, profile in (('1.7.10-forge', 'none'), ('1.12.2-forge', 'nothirium')):
            with self.subTest(target=target):
                result, _ = observe(self.game, xml, None, profile, target_id=target)
                self.assertEqual(result['renderer'], 'Hardware GPU')
                for bad in (xml.replace('GL2 PASS', 'GL2 FAIL'), xml.replace('34842', '32856'),
                            xml.replace(']]></log4j:Message>', ']]>'), xml + '\n' + xml):
                    with self.assertRaises(ValueError):
                        observe(self.game, bad, None, profile, target_id=target)
        with self.assertRaisesRegex(ValueError, 'Nothirium'):
            observe(self.game, xml.replace('nothirium', 'none'), None, 'nothirium', target_id='1.12.2-forge')

    def test_gl2_embeddium_requires_loader_evidence(self):
        args = SimpleNamespace(target='1.16.5-forge', loader='forge', compat='embeddium')
        target = launcher.selected_target(launcher.load_catalog(), args)
        self.assertEqual(launcher.required_dependencies(target, args.compat), {'embeddium'})
        with self.assertRaisesRegex(ValueError, 'Embeddium'):
            observe(self.game, self.gl2_log(), None, args.compat, target_id=args.target)
        log = '[main/INFO] [Embeddium/]: Loaded configuration file for Embeddium: 36 options available\n'
        original = log + self.gl2_log()
        with self.assertRaisesRegex(ValueError, 'settings'):
            observe(self.game, original, None, args.compat, target_id=args.target)
        checked = log + self.gl2_log(settings=True)
        result, _ = observe(self.game, checked, None, args.compat, target_id=args.target)
        self.assertEqual(result['divider'], 191)

    def test_gl2_embeddium_xml_requires_matching_logger_and_message(self):
        event = ('<log4j:Event logger="Embeddium" timestamp="123" level="INFO" thread="main">\r\n'
                 '  <log4j:Message><![CDATA[Loaded configuration file for Embeddium: 36 options available'
                 ']]></log4j:Message></log4j:Event>')
        observe(self.game, event + '\n' + self.gl2_log(settings=True), None, 'embeddium', target_id='1.16.5-forge')
        with self.assertRaisesRegex(ValueError, 'Embeddium'):
            launcher.verify_gl2_profile(event.replace('logger="Embeddium"', 'logger="Other"'), 'embeddium')
        with self.assertRaisesRegex(ValueError, 'Embeddium'):
            launcher.verify_gl2_profile(event.replace('Loaded configuration', 'Missing configuration'), 'embeddium')

    def test_gl2_rejects_unimplemented_scenarios(self):
        for flag in ('pixels', 'lifecycle', 'notifications', 'commands', 'cache_lifecycle', 'gameplay'):
            with self.subTest(flag=flag), self.assertRaisesRegex(ValueError, 'plain smoke'):
                launcher.selected_target(launcher.load_catalog(), SimpleNamespace(
                    target='1.16.5-forge', loader='forge', compat='none', **{flag: True}))

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.game = Path(self.temp.name)
        self.log = 'CBBG_FORGE_PROFILE_PASS none\nCBBG_FORGE_CONFIG_PASS\nCBBG_FORGE_SMOKE_PASS\n'
        (self.game / 'smoke-pass.txt').write_text('CBBG_FORGE_SMOKE_PASS\n')
        for name, fmt in (('enabled', 34842), ('demo', 34842), ('disabled', 32856), ('restored', 34842)):
            header = (b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR'
                      + (854).to_bytes(4, 'big') + (480).to_bytes(4, 'big'))
            (self.game / (name + '.png')).write_bytes(header + b'\0' * 1024)
            self.log += f'CBBG_FORGE_FORMAT_PASS {name}.png format={fmt} renderer=Hardware GPU\n'

    def test_requires_all_frames_and_hardware_opengl(self):
        observations, files = observe(self.game, self.log, None, 'none')
        self.assertEqual(observations['backend'], 'opengl')
        self.assertIn('demo.png', files)
        for bad_log in (self.log.replace('demo.png', 'enabled.png'),
                        self.log.replace('Hardware GPU', 'llvmpipe'),
                        self.log.replace('CBBG_FORGE_SMOKE_PASS', 'CBBG_FORGE_SMOKE_FAIL')):
            with self.assertRaises(ValueError):
                observe(self.game, bad_log, None, 'none')

    def test_smoke_rejects_shader_fallback_even_with_valid_framebuffers(self):
        warning = 'Could not load the classic CBBG dither shader; using vanilla presentation'
        with self.assertRaisesRegex(ValueError, 'shader'):
            observe(self.game, warning + '\n' + self.log, None, 'none')

    def test_immediatelyfast_requires_a_real_hud_observation(self):
        log = self.log.replace('PROFILE_PASS none', 'PROFILE_PASS immediatelyfast')
        with self.assertRaisesRegex(ValueError, 'atlas or HUD'):
            observe(self.game, log + 'CBBG_FORGE_ATLAS_PASS checks=7 hudFrames=0\n',
                    None, 'immediatelyfast')
        observations, _ = observe(self.game, log + 'CBBG_FORGE_ATLAS_PASS checks=7 hudFrames=10\n',
                                  None, 'immediatelyfast')
        self.assertEqual(observations['hudFrames'], 10)

    def test_each_profile_requires_its_own_mod_and_feature_observations(self):
        with self.assertRaisesRegex(ValueError, 'loaded Forge compatibility profile'):
            observe(self.game, self.log, None, 'embeddium')
        log = self.log.replace('PROFILE_PASS none', 'PROFILE_PASS oculus')
        shaders = ['active format=32856', 'reloaded format=32856', 'restored format=34842']
        with self.assertRaisesRegex(ValueError, 'Oculus shader checks'):
            observe(self.game, log, None, 'oculus')
        for state in ('active', 'reloaded'):
            (self.game / f'shader-{state}.png').write_bytes((self.game / 'demo.png').read_bytes())
        observations, _ = observe(self.game, log + ''.join(f'CBBG_FORGE_SHADER_PASS {row}\n' for row in shaders),
                                  None, 'oculus')
        self.assertEqual(observations['shaders'], shaders)
        log = self.log.replace('PROFILE_PASS none', 'PROFILE_PASS renderscale')
        scales = ['0.5x 427x240 format=34842 filter=9728', '1.0x 854x480 format=34842 filter=9729',
                  '2.0x 1708x960 format=34842 filter=9729']
        with self.assertRaisesRegex(ValueError, 'RenderScale checks'):
            observe(self.game, log, None, 'renderscale')
        observations, _ = observe(self.game, log + ''.join(f'CBBG_FORGE_SCALE_PASS {row}\n' for row in scales),
                                  None, 'renderscale')
        self.assertEqual(observations['scales'], scales)

    def test_forcegl2_reduced_context_requires_actual_gl3_and_the_changer(self):
        log = (self.log.replace('PROFILE_PASS none', 'PROFILE_PASS forcegl2')
               .replace('Hardware GPU', 'llvmpipe (LLVM)')
               + 'CBBG_FORGE_GL_CONTEXT 3.0 Mesa | 1.30 | 0 | true | false\n'
               + 'Overriding GLFW_CONTEXT_VERSION_MAJOR: 3 -> 2\n'
               + 'Overriding GLFW_CONTEXT_VERSION_MINOR: 2 -> 0\n')
        result, _ = observe(self.game, log, None, 'forcegl2', mesa_gl3=True)
        self.assertEqual(result['contextChanger']['changer'], 'forcegl20')
        self.assertEqual(result['contextChanger']['version'], '3.0')
        for changed in (log.replace('3.0 Mesa', '4.6 Mesa').replace('0 | true | false', '204802 | true | true'),
                        log.replace('llvmpipe (LLVM)', 'Hardware GPU'),
                        log.replace('Overriding GLFW_CONTEXT_VERSION_MINOR:', 'Requested minor:')):
            with self.assertRaises(ValueError):
                observe(self.game, changed, None, 'forcegl2', mesa_gl3=True)
        with self.assertRaisesRegex(ValueError, 'requires the ForceGL2 profile'):
            launcher.mesa_gl3_requested(SimpleNamespace(compat='none', mesa_gl3=True))

    def test_lifecycle_requires_all_transitions_rendering_and_context(self):
        log = self.log.replace('FORGE_SMOKE_PASS', 'FORGE_LIFECYCLE_PASS')
        (self.game / 'lifecycle-pass.txt').write_text('CBBG_FORGE_LIFECYCLE_PASS\n')
        for state in ('start', 'finish'):
            (self.game / f'lifecycle-{state}-cbbg.json').write_text('{}\n')
        log += 'CBBG_FORGE_GL_CONTEXT 3.2.0 Test | 1.50 | 204801 | true | true\n'
        frames = [('initial', 854, 480), ('resized', 790, 432), ('fullscreen', 1024, 640),
                  ('windowed', 790, 432), ('reloaded', 854, 480), ('left', 854, 480), ('rejoined', 854, 480)]
        for stage, width, height in frames:
            log += (f'CBBG_CLASSIC_OPENGL_LIFECYCLE stage={stage} size={width}x{height} '
                    f'fullscreen={str(stage == "fullscreen").lower()} world={str(stage != "left").lower()} draws=6\n')
            png = (self.game / 'demo.png').read_bytes()
            data = png[:16] + width.to_bytes(4, 'big') + height.to_bytes(4, 'big') + png[24:]
            (self.game / f'opengl-lifecycle-{stage}.png').write_bytes(data)
        result, files = observe(self.game, log, None, 'none', lifecycle=True)
        self.assertEqual(result['context']['gl'], '3.2.0 Test')
        self.assertEqual(len(result['lifecycle']), 7)
        with self.assertRaisesRegex(ValueError, 'OpenGL invalid operation'):
            observe(self.game, log + 'GL_INVALID_OPERATION\n', None, 'none', lifecycle=True)
        self.assertIn('opengl-lifecycle-rejoined.png', files)
        with self.assertRaisesRegex(ValueError, 'framebuffer, window, world or dither count'):
            observe(self.game, log.replace('draws=6', 'draws=0', 1), None, 'none', lifecycle=True)
        with self.assertRaisesRegex(ValueError, 'context capabilities'):
            observe(self.game, log.replace('GL_CONTEXT', 'BAD_CONTEXT'), None, 'none', lifecycle=True)

        releases = {
            'initial': 'framebuffer=4 color=12 depth=13',
            'resized': 'framebuffer=5 color=14 depth=15',
            'fullscreen': 'framebuffer=6 color=16 depth=17',
            'windowed': 'framebuffer=7 color=18 depth=19',
        }
        lines = []
        for line in log.splitlines(keepends=True):
            lines.append(line)
            for stage, handles in releases.items():
                if line.startswith(f'CBBG_CLASSIC_OPENGL_LIFECYCLE stage={stage} '):
                    lines.append(f'CBBG_FORGE_TARGET_RELEASE {handles}\n')
            if line.startswith('CBBG_CLASSIC_OPENGL_LIFECYCLE stage=windowed '):
                lines.append('CBBG_FORGE_PROGRAM_RELEASE old=2 next=10\n')
        lifetime_log = ''.join(lines)
        report, _ = observe(self.game, lifetime_log, None, 'none', lifecycle=True, resource_lifetime=True)
        self.assertEqual(report['resourceLifetime']['mainTargets']['resized'], [[5, 14, 15]])
        self.assertEqual(report['resourceLifetime']['shaderPrograms'], [[2, 10]])
        with self.assertRaisesRegex(ValueError, 'release was not verified after fullscreen'):
            observe(self.game, lifetime_log.replace('framebuffer=6', 'framebuffer=0'), None, 'none',
                    lifecycle=True, resource_lifetime=True)
        with self.assertRaisesRegex(ValueError, 'shader replacement was not verified'):
            observe(self.game, lifetime_log.replace('old=2 next=10', 'old=2 next=2'), None, 'none',
                    lifecycle=True, resource_lifetime=True)

    def test_pixels_require_the_fixed_noise_and_matching_window_and_screenshot(self):
        log = self.log.replace('FORGE_SMOKE_PASS', 'FORGE_PIXELS_PASS')
        (self.game / 'pixels-pass.txt').write_text('CBBG_FORGE_PIXELS_PASS\n')
        log += 'CBBG_FORGE_GL_CONTEXT 4.6.0 Test | 4.60 | 204801 | true | true\n'
        width, height = launcher.scenario_viewport(True)
        channels = width * height * 3
        for mode, draws in (('demo', 2), ('enabled', 2), ('disabled', 0)):
            log += f'CBBG_CLASSIC_OPENGL_PIXEL_DRAWS mode={mode} draws={draws}\n'
            log += (f'CBBG_CLASSIC_OPENGL_PIXELS mode={mode} channels={channels} screenshotMismatches=0 '
                    f'windowMismatches=0 topOriginMismatches={draws} alphaMismatches=0 changedChannels={draws}\n')
            for view in ('shot', 'window'):
                png = (self.game / 'demo.png').read_bytes()
                (self.game / f'opengl-{view}-{mode}.png').write_bytes(png)
        for path in self.game.glob('*.png'):
            png = path.read_bytes()
            path.write_bytes(png[:16] + width.to_bytes(4, 'big') + height.to_bytes(4, 'big') + png[24:])
        for directory in ('.cbbg', 'pixel-input'):
            (self.game / directory).mkdir()
            for name, contents in launcher.pixel_cache_files().items():
                (self.game / directory / name).write_bytes(contents)
        result, evidence = observe(self.game, log, None, 'none', pixels=True)
        self.assertEqual(len(result['pixels']), 6)
        self.assertIn('opengl-window-demo.png', evidence)
        with self.assertRaisesRegex(ValueError, 'mismatched OpenGL pixel comparisons'):
            observe(self.game, log.replace('windowMismatches=0', 'windowMismatches=1'), None, 'none', pixels=True)
        marker = 'CBBG_FORGE_OPENGL_ALLOCATION_FALLBACK_PASS'
        (self.game / 'opengl-allocation-fallback-pass.txt').write_text(marker + '\n')
        fallback = '\n'.join(line for line in log.splitlines() if not line.startswith('CBBG_FORGE_FORMAT_PASS'))
        fallback = fallback.replace('CBBG_FORGE_PIXELS_PASS', marker) + '\n'
        fallback += ('CBBG_FORGE_ALLOCATION_RENDERER Hardware GPU\n'
                     'CBBG_CLASSIC_OPENGL_ALLOCATION_SKIPPED format=RGBA16F size=803x601\n'
                     'CBBG_CLASSIC_OPENGL_ALLOCATION_THROWN Classic framebuffer allocation failed for RGBA16F (GL 0, stored format 6408)\n')
        fallback += ''.join(f'CBBG_CLASSIC_OPENGL_PIXEL_FORMAT mode={mode} format={fmt}\n'
                       for mode, fmt in (('demo', 34842), ('enabled', 34842), ('disabled', 32856)))
        final = self.game / 'final-cbbg.json'
        config = launcher.initial_config(False, allocation=True)
        final.write_text(json.dumps(dict(config, mode='DISABLED')))
        result, files = observe(self.game, fallback, None, 'none', allocation=True)
        self.assertEqual(result['allocationFailure'], {'rejected': 'RGBA16F', 'exception': 'IllegalStateException'})
        self.assertIn('final-cbbg.json', files)
        with self.assertRaisesRegex(ValueError, 'failure trace'):
            observe(self.game, fallback.replace('ALLOCATION_SKIPPED', 'ALLOCATION_SUCCEEDED'),
                    None, 'none', allocation=True)
        final.write_text(json.dumps(dict(config, mode='DISABLED', pixelFormat='RGBA8')))
        with self.assertRaisesRegex(ValueError, 'stored precision'):
            observe(self.game, fallback, None, 'none', allocation=True)
        (self.game / '.cbbg/stbn_16x16x8_0.png').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'changed its deterministic cache'):
            observe(self.game, log, None, 'none', pixels=True)

    def test_rejects_wrong_mod_bytes_and_candidate_identity(self):
        path = self.game / 'test.jar'
        driver = self.game / 'driver.jar'
        oculus = self.game / 'oculus.jar'
        embeddium = self.game / 'embeddium.jar'
        data = b'mod fixture'
        for file in (path, driver, oculus, embeddium):
            file.write_bytes(data)
        sha256 = hashlib.sha256(data).hexdigest()
        sha512 = hashlib.sha512(data).hexdigest()
        target = {'compatibilityProfiles': {'oculus': ['opengl']},
                  'dependencies': {'oculusSha512': sha512, 'embeddiumSha512': sha512}}
        args = SimpleNamespace(compat='oculus', dependency=[f'oculus={oculus}', f'embeddium={embeddium}'],
                               candidate=path, driver=driver, candidate_sha256=sha256, driver_sha256=sha256)
        self.assertEqual(len(selected_artifacts(target, args)[0]), 4)
        args.candidate_sha256 = '0' * 64
        with self.assertRaisesRegex(ValueError, 'Candidate or smoke driver'):
            selected_artifacts(target, args)
        args.dependency.pop()
        with self.assertRaisesRegex(ValueError, 'Expected dependencies'):
            selected_artifacts(target, args)
        args.dependency.append(f'embeddium={embeddium}')
        oculus.write_bytes(b'wrong')
        with self.assertRaisesRegex(ValueError, 'Dependency checksum mismatch'):
            selected_artifacts(target, args)

    def test_gameplay_observes_all_intervals_and_matching_variant(self):
        (self.game / 'gameplay-pass.txt').write_text('CBBG_FORGE_GAMEPLAY_PASS\n')
        intervals = self.game / 'gameplay-frame-intervals.txt'
        intervals.write_text('30000000\n' * 999 + '45000000\n')
        log = ('CBBG_FORGE_PROFILE_PASS embeddium\n'
               'CBBG_FORGE_GAMEPLAY_VIEW 854 480 1.0 2.0 3.0 4.0 5.0\n'
               'CBBG_FORGE_GAMEPLAY_BACKEND 4.6 | Hardware GPU\n'
               'CBBG_FORGE_GAMEPLAY_PASS variant=absent frames=1000 ditherDraws=0\n'
               'CBBG_FORGE_GAMEPLAY_PASS\n')
        result, files = launcher.observe_gameplay(self.game, log, 'absent', 'embeddium')
        self.assertIn(intervals.name, files)
        self.assertEqual(result['averageNanos'], 30_015_000)
        self.assertEqual(result['slowest1PercentNanos'], 31_500_000)
        self.assertEqual(result['slowestPoint1PercentNanos'], 45_000_000)
        for invalid in (log.replace('ditherDraws=0', 'ditherDraws=1000'),
                        log.replace('frames=1000', 'frames=999'),
                        log.replace('854 480', '640 480'),
                        log.replace('Hardware GPU', 'llvmpipe')):
            with self.assertRaises(ValueError):
                launcher.observe_gameplay(self.game, invalid, 'absent', 'embeddium')

    def test_cache_cases_use_forge_completion_and_retain_the_cache(self):
        generated = ('Starting Async STBN Math Generation (16x16x8)\n'
                     'STBN Math Complete in 1 ms\nSTBN Images generated from math fields.\n')
        loaded = 'STBN Frames loaded from cache.\n'
        for scenario in launcher.CLASSIC_CACHE_SCENARIOS:
            with self.subTest(scenario=scenario):
                game = self.game / scenario
                game.mkdir()
                for path in (*self.game.glob('*.png'), self.game / 'smoke-pass.txt'):
                    (game / path.name).write_bytes(path.read_bytes())
                launcher.prepare_classic_cache(game, game, scenario)
                warm = scenario == 'cache-warm'
                if not warm:
                    cache = game / '.cbbg'
                    cache.mkdir(exist_ok=True)
                    for name, data in launcher.pixel_cache_files(offset=2).items():
                        (cache / name).write_bytes(data)
                launcher.retain_classic_cache(game, game, scenario)
                log = (loaded if warm else generated) + self.log
                result, files = observe(game, log, None, 'none', cache=scenario)
                self.assertEqual(result['cache']['scenario'], scenario)
                self.assertEqual(len(result['cache']['output']), 9)
                self.assertIn('cache-output/stbn_16x16x8.sha256', files)
                with self.assertRaisesRegex(ValueError, 'did not load or regenerate'):
                    observe(game, (generated if warm else loaded) + self.log, None, 'none', cache=scenario)

    def test_shader_recovery_requires_fallback_reload_and_configuration_preservation(self):
        marker = 'CBBG_FORGE_OPENGL_SHADER_RECOVERY_PASS'
        (self.game / 'opengl-shader-recovery-pass.txt').write_text(marker + '\n')
        initial = self.game / 'opengl-shader-recovery-initial/config/cbbg.json'
        initial.parent.mkdir(parents=True)
        initial.write_text('{}')
        final = self.game / 'final-cbbg.json'
        final.write_text('{}')
        for name, content in launcher.OPENGL_BROKEN_SHADER.items():
            file = self.game / 'shader-pack-input' / name
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(content)
        for name in ('before', 'broken', 'restored'):
            (self.game / f'opengl-shader-{name}.png').write_bytes((self.game / 'enabled.png').read_bytes())
        log = ('CBBG_FORGE_PROFILE_PASS none\nCBBG_FORGE_CONFIG_PASS\n'
               'CBBG_FORGE_GL_CONTEXT 4.6 | 4.60 | 204801 | true | true\n'
               'CBBG_FORGE_SHADER_RENDERER Hardware GPU\n'
               'CBBG_CLASSIC_OPENGL_SHADER stage=before draws=9\n'
               'Could not load the classic CBBG dither shader; using vanilla presentation\n'
               'Undefined method cbbgTestBrokenFragment\n'
               'CBBG_CLASSIC_OPENGL_SHADER stage=broken draws=0\nReloading ResourceManager:\n'
               'CBBG_CLASSIC_OPENGL_SHADER stage=restored draws=8\n' + marker + '\n')
        result, files = observe(self.game, log, None, 'none', shader=True)
        self.assertEqual(len(result['shaderRecovery']), 3)
        self.assertIn('shader-pack-input/pack.mcmeta', files)
        with self.assertRaisesRegex(ValueError, 'fallback or reload'):
            observe(self.game, log.replace('stage=broken draws=0', 'stage=broken draws=1'),
                    None, 'none', shader=True)
        final.write_text('{"mode":"disabled"}')
        with self.assertRaisesRegex(ValueError, 'saved configuration'):
            observe(self.game, log, None, 'none', shader=True)

    def test_notifications_require_selected_outputs_and_deterministic_regeneration(self):
        settings = self.game / 'notifications-initial/config/cbbg.json'
        settings.parent.mkdir(parents=True)
        config = launcher.initial_config(False, notifications=True)
        self.assertEqual(config['mode'], 'ENABLED')
        settings.write_text(json.dumps(config, indent=2) + '\n')
        final = self.game / 'final-cbbg.json'
        final.write_text(json.dumps(config))
        for state in ('warm', 'complete'):
            (self.game / f'notifications-{state}.sha256').write_text('noise manifest')
        for state in ('complete', 'world'):
            (self.game / f'notifications-{state}.png').write_bytes((self.game / 'enabled.png').read_bytes())
        marker = 'CBBG_FORGE_NOTIFICATIONS_PASS'
        (self.game / 'notifications-pass.txt').write_text(marker + '\n')
        started = 'Starting Async STBN Math Generation (128x128x16)\n'
        log = ('CBBG_FORGE_PROFILE_PASS none\nCBBG_FORGE_CONFIG_PASS\n'
               'CBBG_FORGE_GL_CONTEXT 4.6 | 4.60 | 204801 | true | true\n'
               'CBBG_FORGE_NOTIFICATIONS_RENDERER Hardware GPU\n' + started
               + 'CBBG_FORGE_NOTIFICATION_CANCEL unchanged\n' + started
               + 'CBBG_FORGE_NOTIFICATION_TOAST rendered=generating\n'
               'CBBG_FORGE_NOTIFICATION_TOAST rendered=complete\n'
               'CBBG_FORGE_NOTIFICATION_RESULT confirmations=2 chat=2 toasts=2\n' + marker + '\n')
        result, evidence = observe(self.game, log, None, 'none', notifications=True)
        self.assertEqual(result['notifications'], {'confirmations': 2, 'chat': 2, 'toasts': 2})
        self.assertIn('notifications-world.png', evidence)
        with self.assertRaisesRegex(ValueError, 'confirmation or notifications'):
            observe(self.game, log.replace('rendered=complete', 'rendered=missing'), None, 'none',
                    notifications=True)
        final.write_text(json.dumps(dict(config, notifyToast=False)))
        with self.assertRaisesRegex(ValueError, 'saved configuration'):
            observe(self.game, log, None, 'none', notifications=True)
        final.write_text(json.dumps(config))
        for channels, chat, toasts in (('chat', 2, 0), ('toast', 0, 2), ('none', 0, 0)):
            with self.subTest(channels=channels):
                channel_config = launcher.initial_config(False, notifications=True, channels=channels)
                self.assertIs(channel_config['notifyChat'], bool(chat))
                self.assertIs(channel_config['notifyToast'], bool(toasts))
                settings.write_text(json.dumps(channel_config))
                final.write_text(json.dumps(channel_config))
                channel_log = log.replace('chat=2 toasts=2', f'chat={chat} toasts={toasts}')
                if not toasts:
                    channel_log = '\n'.join(
                        line for line in channel_log.split('\n') if '_TOAST rendered=' not in line)
                result, _ = observe(self.game, channel_log, None, 'none',
                                    notifications=True, channels=channels)
                self.assertEqual(result['notifications'],
                                 {'confirmations': 2, 'chat': chat, 'toasts': toasts})
                with self.assertRaisesRegex(ValueError, 'confirmation or notifications'):
                    observe(self.game, log, None, 'none', notifications=True, channels=channels)
        settings.write_text(json.dumps(config))
        final.write_text(json.dumps(config))
        (self.game / 'notifications-complete.sha256').write_text('changed')
        with self.assertRaisesRegex(ValueError, 'saved noise manifest'):
            observe(self.game, log, None, 'none', notifications=True)

    def test_notification_channel_options_require_matching_scenarios(self):
        with self.assertRaisesRegex(ValueError, 'require the notifications scenario'):
            launcher.notification_channels(SimpleNamespace(notification_channels='chat'))
        with self.assertRaisesRegex(ValueError, 'requires both notification channels'):
            launcher.notification_channels(SimpleNamespace(notifications=True, measure_generation=True,
                                                           notification_channels='chat'))

    def test_locales_require_all_packaged_languages_and_preserve_settings(self):
        files = {'en_us': 5, 'ko_kr': 5}
        config = launcher.initial_config(False, locales=True)
        initial = self.game / 'locales-initial/config/cbbg.json'
        initial.parent.mkdir(parents=True)
        initial.write_text(json.dumps(config))
        final = self.game / 'final-cbbg.json'
        final.write_text(json.dumps(config, indent=2))
        (self.game / 'locale-files.json').write_text(json.dumps(files))
        (self.game / 'locales-pass.txt').write_text('CBBG_FORGE_LOCALES_PASS\n')
        for locale in files:
            (self.game / f'locale-{locale}.png').write_bytes((self.game / 'enabled.png').read_bytes())
        log = ('CBBG_FORGE_PROFILE_PASS none\nCBBG_FORGE_CONFIG_PASS\n'
               'CBBG_FORGE_GL_CONTEXT 4.6 | 4.60 | 204801 | true | true\n'
               'CBBG_FORGE_LOCALES_RENDERER Hardware GPU\n'
               'CBBG_CLASSIC_LOCALE code=en_us keys=5\nCBBG_CLASSIC_LOCALE code=ko_kr keys=5\n'
               'CBBG_CLASSIC_LOCALES_PASS restored=en_us count=2\nCBBG_FORGE_LOCALES_PASS\n')
        report, evidence = observe(self.game, log, None, 'none', locales=True)
        self.assertEqual(report['locales'], files)
        self.assertIn('locale-ko_kr.png', evidence)
        with self.assertRaisesRegex(ValueError, 'verify every packaged locale'):
            observe(self.game, log.replace('ko_kr keys=5', 'ko_kr keys=4'), None, 'none', locales=True)
        final.write_text(json.dumps(dict(config, strength=2)))
        with self.assertRaisesRegex(ValueError, 'saved configuration'):
            observe(self.game, log, None, 'none', locales=True)

    def test_commands_require_rejections_and_hash_match_generated_noise(self):
        config = launcher.initial_config(False, commands=True)
        initial = self.game / 'commands-initial/config/cbbg.json'
        initial.parent.mkdir(parents=True)
        initial.write_text(json.dumps(config))
        (self.game / 'final-cbbg.json').write_text(json.dumps(
            dict(config, stbnSize=32, stbnDepth=16, stbnSeed=-7, notifyChat=True, notifyToast=True)))
        (self.game / 'commands-pass.txt').write_text('CBBG_FORGE_COMMANDS_PASS\n')
        (self.game / 'commands-world.png').write_bytes((self.game / 'enabled.png').read_bytes())
        cache = self.game / '.cbbg'
        cache.mkdir()
        manifest = ['# seed -7', '# algorithm 3']
        for frame in range(16):
            path = cache / f'stbn_32x32x16_{frame}.png'
            path.write_text(f'test data {frame}')
            manifest.append(f'{digest(path)}  {path.name}')
        (self.game / 'commands-noise.sha256').write_text('\n'.join(manifest) + '\n')
        log = ('CBBG_FORGE_PROFILE_PASS none\nCBBG_FORGE_CONFIG_PASS\n'
               'CBBG_FORGE_GL_CONTEXT 4.6 | 4.60 | 204801 | true | true\n'
               'CBBG_FORGE_FORMAT_PASS commands-world.png format=34842 renderer=Hardware GPU\n'
               'Starting Async STBN Math Generation (32x32x16)\n'
               'CBBG_FORGE_COMMANDS_PASS\n'
               + ''.join(f'CBBG_FORGE_COMMAND result={code} {command}\n'
                         for code, command in launcher.COMMAND_RESULTS))
        report, evidence = observe(self.game, log, None, 'none', commands=True)
        self.assertEqual(report['commands'], {'accepted': 9, 'rejected': 5, 'noiseFrames': 16})
        self.assertIn('.cbbg/stbn_32x32x16_0.png', evidence)
        original = list(range(7, 15))
        replacement = list(range(20, 36))
        lifetime_log = log.replace('CBBG_FORGE_COMMANDS_PASS\n',
                                   f'CBBG_FORGE_NOISE_TEXTURES original={original}\n'
                                   f'CBBG_FORGE_NOISE_TEXTURES replacement={replacement}\n'
                                   'CBBG_FORGE_COMMANDS_PASS\n'
                                   f'CBBG_FORGE_NOISE_TEXTURES shutdown={replacement}\n')
        report, _ = observe(self.game, lifetime_log, None, 'none', commands=True, resource_lifetime=True)
        self.assertEqual(report['noiseTextureLifetime'],
                         {'originalReleased': original, 'shutdownReleased': replacement})
        with self.assertRaisesRegex(ValueError, 'replacement or shutdown observations'):
            observe(self.game, lifetime_log.replace('NOISE_TEXTURES shutdown=', 'BAD_SHUTDOWN='),
                    None, 'none', commands=True, resource_lifetime=True)
        with self.assertRaisesRegex(ValueError, 'texture handles differ'):
            observe(self.game, lifetime_log.replace(f'shutdown={replacement}', f'shutdown={original}'),
                    None, 'none', commands=True, resource_lifetime=True)
        with self.assertRaisesRegex(ValueError, 'incorrect Forge command results'):
            observe(self.game, log.replace('result=0 format set rgba8', 'result=1 format set rgba8'),
                    None, 'none', commands=True)
        (cache / 'stbn_32x32x16_0.png').write_text('changed')
        with self.assertRaisesRegex(ValueError, 'Invalid command-generated noise cache'):
            observe(self.game, log, None, 'none', commands=True)

    def test_generation_timing_requires_ordered_boundaries_and_full_controls(self):
        phases = ('baseline-start', 'baseline-end', 'generation-start', 'generation-end',
                  'settled-start', 'settled-end')
        points = (1_000, 2_000_001_000, 2_100_000_000, 3_000_000_000, 3_100_000_000, 5_200_000_000)
        log = '\n'.join(f'CBBG_FORGE_NOISE_TIMING {phase} nanos={stamp} cpu={10*n} heap=45'
                        for n, (phase, stamp) in enumerate(zip(phases, points)))
        periods = launcher.observe_generation_timing(log)
        self.assertEqual(periods['generation']['wallNanos'], 900_000_000)
        self.assertEqual(periods['generation']['javaCpuNanos'], 10)
        with self.assertRaisesRegex(ValueError, 'boundaries'):
            launcher.observe_generation_timing(log.replace('baseline-end', 'generation-end'))
        with self.assertRaisesRegex(ValueError, 'shorter'):
            launcher.observe_generation_timing(log.replace('2000001000', '1000001000'))

    def run_cache_cases(self, client, parent, args):
        def fake_cache_client(command, cwd, stdout, **_):
            settings = json.loads((cwd / 'config/cbbg.json').read_text())
            self.assertEqual((settings['stbnSize'], settings['stbnDepth'], settings['stbnSeed']), (16, 8, 0))
            cache = cwd / '.cbbg'
            inputs = {p.name: p.read_bytes() for p in cache.iterdir()} if cache.exists() else {}
            self.assertEqual(inputs, launcher.classic_cache_input(cwd.name))
            if cwd.name == 'cache-warm':
                stdout.write('STBN Frames loaded from cache.\n')
            else:
                cache.mkdir(exist_ok=True)
                for name, data in launcher.pixel_cache_files(offset=3 if cwd.parent.name == 'invalid' else 2).items():
                    (cache / name).write_bytes(data)
                stdout.write('Starting Async STBN Math Generation (16x16x8)\n'
                             'STBN Math Complete in 1 ms\nSTBN Images generated from math fields.\n')
            stdout.write(self.log)
            for path in (*self.game.glob('*.png'), self.game / 'smoke-pass.txt'):
                (cwd / path.name).write_bytes(path.read_bytes())
            return subprocess.CompletedProcess(command, 0)

        client.side_effect = fake_cache_client
        cache_group = parent / 'cache'
        invalid = parent / 'invalid'
        for group in (cache_group, invalid):
            group.mkdir()
            scenarios = launcher.CLASSIC_CACHE_SCENARIOS if group == cache_group else ('cache-damaged',)
            for scenario in scenarios:
                run(SimpleNamespace(**(vars(args) | {'game_dir': group / scenario, 'cache_scenario': scenario})))
        warm_receipt = json.loads((cache_group / 'cache-warm/cache-warm.json').read_text())
        self.assertTrue(warm_receipt['passed'])
        self.assertEqual(warm_receipt['cacheInput'], warm_receipt['result']['cache']['output'])
        self.assertIn('cache-output/stbn_16x16x8.sha256', warm_receipt['evidence'])

        return cache_group, invalid

    def check_cache_receipts(self, cache_group, invalid, expected):
        warm_args = SimpleNamespace(**vars(expected), cache_scenario='cache-warm')
        self.assertEqual(len(verify(cache_group / 'cache-warm', warm_args)['receipts']), 1)
        warm_args.runner_sha256 = 'f' * 64
        with self.assertRaisesRegex(ValueError, 'expected run inputs'):
            verify(cache_group / 'cache-warm', warm_args)
        lifecycle_args = SimpleNamespace(**vars(expected), cache_lifecycle=True)
        self.assertEqual(len(verify(cache_group, lifecycle_args)['receipts']), 3)
        (cache_group / 'cache-damaged').rename(cache_group / 'cache-damaged-old')
        with self.assertRaises(OSError):
            verify(cache_group, lifecycle_args)
        (invalid / 'cache-damaged').rename(cache_group / 'cache-damaged')
        with self.assertRaisesRegex(ValueError, 'did not regenerate the cold-start bytes'):
            verify(cache_group, lifecycle_args)

    def check_tampered_evidence(self, game, expected):
        for name in ('smoke-client.log', 'demo.png', 'smoke-initial/config/cbbg.json', 'mods/mod.jar'):
            with self.subTest(name=name):
                file = game / name
                original = file.read_bytes()
                file.write_bytes(original + b'changed')
                with self.assertRaisesRegex(ValueError, 'Changed evidence file'):
                    verify(game, expected)
                file.write_bytes(original)

    def check_older_target_receipts(self, directory, expected):
        for target in (launcher.GL2_TARGET, '1.18.2-forge', '1.19.2-forge'):
            with self.subTest(target=target):
                older = SimpleNamespace(**vars(expected), target=target)
                report = verify(directory / target, older)
                self.assertEqual(report['target'], target)
                with self.assertRaisesRegex(ValueError, 'expected run inputs'):
                    verify(directory / target, expected)

    def smoke_client(self, args, verified_runtime, logging_argument):
        def fake_client(command, cwd, stdout, **_):
            verified_runtime.assert_called_once()
            gl2 = cwd.name == launcher.GL2_TARGET
            expected = ['java', logging_argument, 'test'] if gl2 else ['java', 'test']
            self.assertEqual(command, expected)
            inputs = json.loads((cwd / 'smoke-inputs.json').read_text())
            self.assertEqual(inputs['identity']['mods'][args.candidate.name], args.candidate_sha256)
            stdout.write(self.gl2_log(settings=True) if gl2 else self.log)
            for file in self.game.glob('*.png'):
                (cwd / file.name).write_bytes(file.read_bytes())
            (cwd / 'smoke-pass.txt').write_text('CBBG_FORGE_SMOKE_PASS\n')
            return subprocess.CompletedProcess(command, 0)

        return fake_client

    def test_checks_runtime_and_records_inputs_before_starting_client(self):
        candidate, driver = self.game / 'mod.jar', self.game / 'driver.jar'
        bundle = self.game / 'bundle'
        game = bundle / 'forge/smoke/none'
        game.parent.mkdir(parents=True)
        args = SimpleNamespace(loader='forge', compat='none', restart_phase=None, dependency=[],
                               runtime=self.game / 'runtime', installer=self.game / 'installer.jar',
                               java=Path('java'), game_dir=game, x_display=':99',
                               candidate=candidate, driver=driver)
        for name, path in (('candidate', candidate), ('driver', driver)):
            path.write_bytes(name.encode())
            setattr(args, name + '_sha256', hashlib.sha256(path.read_bytes()).hexdigest())

        config = args.runtime / 'assets/log_configs/client-1.12.xml'
        config.parent.mkdir(parents=True)
        config.write_bytes(b'client config')
        logging_argument = '-Dlog4j.configurationFile=' + str(config)

        read_text = Path.read_text

        def with_enough_memory(path, *positional, **kwargs):
            if path == Path('/proc/meminfo'):
                return 'MemAvailable: 5000000 kB\n'
            return read_text(path, *positional, **kwargs)

        def command_for(profile, runtime, options):
            if options.get('enableLoggingConfig'):
                path = Path(runtime) / 'versions' / profile / (profile + '.json')
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(json.dumps({'inheritsFrom': '1.16.5', 'mainClass': 'test'}))
                return ['java', logging_argument, 'test']
            return ['java', 'test']

        command_source = SimpleNamespace(get_minecraft_command=command_for)
        with (patch.dict('sys.modules', {'minecraft_launcher_lib.command': command_source}),
              patch.dict('fabric_runtime_lock.LEGACY_LOGGING', {'1.16.5': (config.name, digest(config))}),
              patch('forge_parity_runtime.version', return_value='8.0'),
              patch('forge_parity_runtime.java_identity', return_value={
                  'executable': 'java', 'versionOutput': 'openjdk version "17.0.1"'}),
              patch('forge_parity_runtime.verify_runtime') as verified_runtime,
              patch('forge_parity_runtime.subprocess.check_output',
                    side_effect=lambda command, **unused: 'a' * 40 if 'rev-parse' in command else ''),
              patch('forge_parity_runtime.shutil.disk_usage', return_value=SimpleNamespace(free=2 ** 31)),
              patch.object(Path, 'read_text', with_enough_memory),
              patch('forge_parity_runtime.subprocess.run',
                    side_effect=self.smoke_client(args, verified_runtime, logging_argument)) as client):
            verified_runtime.side_effect = ValueError('runtime mismatch')
            with self.assertRaisesRegex(ValueError, 'runtime mismatch'):
                run(args)
            client.assert_not_called()
            self.assertFalse(args.game_dir.exists())
            verified_runtime.reset_mock(side_effect=True)
            run(args)

            for target in ('1.18.2-forge', '1.19.2-forge'):
                verified_runtime.reset_mock()
                run(SimpleNamespace(**(vars(args) | {'target': target, 'game_dir': game.parent / target})))

            verified_runtime.reset_mock()
            with patch('forge_parity_runtime.java_identity', return_value={
                    'executable': 'java', 'versionOutput': 'openjdk version "1.8.0_514"'}) as java8:
                run(SimpleNamespace(**(vars(args) | {'target': launcher.GL2_TARGET,
                                                     'game_dir': game.parent / launcher.GL2_TARGET})))
                java8.assert_called_once_with(args.java, legacy=True)

            def fake_disabled_client(command, cwd, **unused):
                settings = json.loads((cwd / 'config/cbbg.json').read_text())
                self.assertEqual(settings['mode'], 'DISABLED')
                self.assertEqual(settings['pixelFormat'], 'RGBA16F')
                self.assertEqual(digest(cwd / 'mods' / candidate.name), args.candidate_sha256)
                return subprocess.CompletedProcess(command, 0)

            client.side_effect = fake_disabled_client
            disabled = SimpleNamespace(**(vars(args) | {'game_dir': game.parent / 'disabled',
                                                       'gameplay': 'disabled'}))
            with patch('forge_parity_runtime.observe_gameplay', return_value=({}, [])):
                run(disabled)

            cache_group, invalid = self.run_cache_cases(client, game.parent, args)
        receipt = json.loads((args.game_dir / 'smoke.json').read_text())
        self.assertTrue(receipt['passed'])
        self.assertIn('smoke-inputs.json', receipt['evidence'])
        self.assertIn('smoke-client.log', receipt['evidence'])

        expected = SimpleNamespace(loader='forge', compat='none', restart=False, runtime_lock=None,
                                   catalog=launcher.ROOT / 'targets.json', source_commit='a' * 40,
                                   runner_sha256=digest(launcher.__file__),
                                   candidate_sha256=args.candidate_sha256, driver_sha256=args.driver_sha256)
        result = verify(args.game_dir, expected)
        self.assertEqual(result['receipts']['smoke.json'], digest(args.game_dir / 'smoke.json'))
        self.assertFalse(result['releaseAcceptance'])
        self.check_older_target_receipts(game.parent, expected)
        self.check_cache_receipts(cache_group, invalid, expected)
        self.check_tampered_evidence(game, expected)

        matrix_args = SimpleNamespace(bundle=bundle, catalog=expected.catalog, source_commit=expected.source_commit,
                                      runner_sha256=expected.runner_sha256, candidate_sha256=expected.candidate_sha256,
                                      driver_sha256=expected.driver_sha256)
        report = audit(matrix_args)
        verified = [row for row in report['runs'] if row['status'] == 'verified']
        self.assertEqual([row['directory'] for row in verified], ['forge/smoke/none'])
        self.assertFalse(report['smokeComplete'])
        (game / 'demo.png').write_bytes(b'changed')
        report = audit(matrix_args)
        invalid = [row for row in report['runs'] if row['status'] == 'invalid']
        self.assertEqual([row['directory'] for row in invalid], ['forge/smoke/none'])
        self.assertEqual(len([row for row in report['runs'] if row['status'] == 'pending']), 21)

    def test_restart_receipts_replay_after_reader_changes_live_state(self):
        candidate, driver = self.game / 'mod.jar', self.game / 'driver.jar'
        oculus, embeddium = self.game / 'oculus.jar', self.game / 'embeddium.jar'
        for file in (candidate, driver, oculus, embeddium):
            file.write_bytes(file.name.encode())
        catalog = launcher.load_catalog()
        target, = launcher.select_targets(catalog, launcher.TARGET)
        for name, path in (('oculus', oculus), ('embeddium', embeddium)):
            target['dependencies'][name + 'Sha512'] = hashlib.sha512(path.read_bytes()).hexdigest()
        game = self.game / 'restart'
        args = SimpleNamespace(loader='forge', compat='oculus', restart_phase='write',
                               dependency=[f'oculus={oculus}', f'embeddium={embeddium}'],
                               runtime=self.game / 'runtime', installer=self.game / 'installer.jar',
                               java=Path('java'), game_dir=game, x_display=':99', candidate=candidate,
                               driver=driver, candidate_sha256=digest(candidate), driver_sha256=digest(driver))

        def fake_client(command, cwd, stdout, **unused):
            phase = args.restart_phase
            marker = f'CBBG_FORGE_RESTART_{phase.upper()}_PASS'
            (cwd / f'restart-{phase}-pass.txt').write_text(marker + '\n')
            shader = 'active' if phase == 'write' else 'restart-active'
            stdout.write(f'CBBG_FORGE_SHADER_PASS {shader} format=32856\n')
            (cwd / f'shader-{shader}.png').write_bytes((self.game / 'demo.png').read_bytes())
            if phase == 'write':
                stdout.write(self.log.replace('PROFILE_PASS none', 'PROFILE_PASS oculus')
                             .replace('CBBG_FORGE_SMOKE_PASS', marker))
                for path in self.game.glob('*.png'):
                    (cwd / path.name).write_bytes(path.read_bytes())
                for name in launcher.STATE_FILES[3:]:
                    file = cwd / name
                    file.parent.mkdir(parents=True, exist_ok=True)
                    file.write_text('initial saved state')
            else:
                stdout.write('CBBG_FORGE_PROFILE_PASS oculus\nCBBG_FORGE_CONFIG_PASS\n'
                             'CBBG_FORGE_FORMAT_PASS restart-restored.png format=34842 renderer=Hardware GPU\n')
                stdout.write(marker + '\n')
                (cwd / 'restart-restored.png').write_bytes((self.game / 'restored.png').read_bytes())
                (cwd / launcher.STATE_FILES[3]).write_text('updated saved world')
            (cwd / 'config/oculus.properties').write_text(
                f'shaderPack=cbbg-parity\nenableShaders={str(phase == "write").lower()}\n')
            return subprocess.CompletedProcess(command, 0)

        read_text = Path.read_text

        def with_enough_memory(path, *positional, **kwargs):
            if path == Path('/proc/meminfo'):
                return 'MemAvailable: 5000000 kB\n'
            return read_text(path, *positional, **kwargs)

        command_source = SimpleNamespace(get_minecraft_command=lambda *unused: ['java', 'test'])
        with (patch.dict('sys.modules', {'minecraft_launcher_lib.command': command_source}),
              patch('forge_parity_runtime.load_catalog', return_value=catalog),
              patch('forge_run_evidence.load_catalog', return_value=catalog),
              patch('forge_parity_runtime.version', return_value='8.0'),
              patch('forge_parity_runtime.java_identity', return_value={
                  'executable': 'java', 'versionOutput': 'openjdk version "17.0.1"'}),
              patch('forge_parity_runtime.verify_runtime'),
              patch('forge_parity_runtime.subprocess.check_output',
                    side_effect=lambda command, **unused: 'a' * 40 if 'rev-parse' in command else ''),
              patch('forge_parity_runtime.shutil.disk_usage', return_value=SimpleNamespace(free=2 ** 31)),
              patch.object(Path, 'read_text', with_enough_memory),
              patch('forge_parity_runtime.subprocess.run', side_effect=fake_client) as client):
            run(args)
            args.restart_phase = 'read'
            writer_state = game / 'config/oculus.properties'
            saved = writer_state.read_bytes()
            writer_state.write_bytes(saved + b'changed')
            with self.assertRaisesRegex(ValueError, 'Restart inputs differ'):
                run(args)
            self.assertEqual(client.call_count, 1)
            writer_state.write_bytes(saved)
            run(args)
            expected = SimpleNamespace(loader='forge', compat='oculus', restart=True, runtime_lock=None,
                                       catalog=launcher.ROOT / 'targets.json', source_commit='a' * 40,
                                       runner_sha256=digest(launcher.__file__),
                                       candidate_sha256=args.candidate_sha256, driver_sha256=args.driver_sha256)
            result = verify(game, expected)
            self.assertEqual(set(result['receipts']), {'restart-write.json', 'restart-read.json'})
            self.assertIn('enableShaders=false', writer_state.read_text())
            self.assertIn('enableShaders=true', (game / 'restart-write-state/config/oculus.properties').read_text())

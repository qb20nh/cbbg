"""Exercise candidate workflow commands without contacting GitHub."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from workflow_support import ROOT, script

WORKFLOW = ROOT / '.github/workflows/release.yml'


class CandidateWorkflowTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.env = dict(os.environ, GITHUB_REF_TYPE='tag', GITHUB_REF_NAME='v1.4.0',
                        REQUESTED_TARGET='26.3-fabric', GITHUB_OUTPUT=str(self.root / 'output'),
                        GITHUB_RUN_ID='123456', PRODUCT='cbbg')
        locks = self.root / 'runtime-locks'
        locks.mkdir()
        profile = self.root / 'build-config/fabric-modern'
        profile.mkdir(parents=True)
        (profile / 'build.gradle').write_text('')
        (self.root / 'targets.json').write_text(json.dumps({'targets': [
            {'id': '26.3-fabric', 'java': 25, 'minecraft': '26.3', 'loader': 'fabric'},
            {'id': '26.2-fabric', 'java': 8, 'buildJava': 21, 'minecraft': '26.2', 'loader': 'fabric'},
            {'id': '26.3-quilt', 'java': 25, 'minecraft': '26.3', 'loader': 'quilt'},
            {'id': '26.3-neoforge', 'java': 25, 'minecraft': '26.3', 'loader': 'neoforge'},
            {'id': '1.20.1-forge', 'java': 17, 'buildJava': 21, 'minecraft': '1.20.1', 'loader': 'forge',
             'dependencies': {'earlyNeoForge': '47.1.106'}},
            {'id': '26.1-fabric', 'java': 25, 'minecraft': '26.1', 'loader': 'fabric',
             'compatibleMinecraft': ['26.1.1', '26.1.2']},
            {'id': '26.1.1-fabric', 'java': 25, 'minecraft': '26.1.1', 'loader': 'fabric',
             'artifactOf': '26.1-fabric'},
            {'id': '26.1.2-fabric', 'java': 25, 'minecraft': '26.1.2', 'loader': 'fabric',
             'artifactOf': '26.1-fabric'},
        ]}))
        for suffix in ('scenarios', 'mods', 'linux-x86_64'):
            (locks / f'26.3-fabric-{suffix}.json').write_text('{}')
        launcher = self.root / 'gradlew'
        launcher.write_text('#!/usr/bin/env python3\nimport json,os,re,sys\nfrom pathlib import Path\n'
                            'args=sys.argv[1:]\n'
                            'with Path("gradle-arguments.jsonl").open("a") as out: out.write(json.dumps(args)+"\\n")\n'
                            'if args[-1] == "releaseIdentity":\n'
                            '  tag=next(a.split("=",1)[1] for a in args if a.startswith("-Prelease="))\n'
                            '  match=re.fullmatch(r"(lib/)?v([0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z][0-9A-Za-z.-]*\\.[1-9][0-9]*)?)(?:\\+mc[0-9][0-9A-Za-z.-]*-(?:fabric|quilt|forge|neoforge|legacy-fabric))?", tag)\n'
                            '  if not match: sys.exit(1)\n'
                            '  product="lib" if match[1] else "cbbg"; version=match[2]\n'
                            '  output=next(a.split("=",1)[1] for a in args if a.startswith("-Poutput="))\n'
                            '  Path(output).write_text(json.dumps({"product":product,"version":version,"title":("cbbg lib " if product == "lib" else "cbbg ")+version,"prerelease":"-" in version}))\n'
                            'if args[-1] == "targetMatrix":\n'
                            '  target=next(a.split("=",1)[1] for a in args if a.startswith("-Ptarget="))\n'
                            '  targets=target.split(",")\n'
                            '  catalog={row["id"]:row for row in json.loads(Path("targets.json").read_text())["targets"]}\n'
                            '  if len(set(targets)) != len(targets) or any(t not in catalog for t in targets): sys.exit(1)\n'
                            '  profiles={"quilt":"quilt","forge":"forge-classic","neoforge":"neoforge-modern"}\n'
                            '  rows={}\n'
                            '  for target in targets:\n'
                            '    owner=catalog[catalog[target].get("artifactOf",target)]\n'
                            '    key=owner["id"]; loader=owner["loader"]\n'
                            '    row=rows.setdefault(key,{"id":key,"java":owner["java"],"loader":loader,\n'
                            '                            "buildProfile":owner.get("buildProfile",profiles.get(loader,"fabric-modern")),"runtimeTargets":[]})\n'
                            '    row["runtimeTargets"].append(target)\n'
                            '  output=next(a.split("=",1)[1] for a in args if a.startswith("-Poutput="))\n'
                            '  Path(output).write_text(json.dumps({"include":list(rows.values())}))\n'
                            'if args[-1] == "releaseNotes" and os.environ.get("MISSING_RELEASE_NOTES") == "true": sys.exit(2)\n')
        launcher.chmod(0o755)

    def run_step(self, name, cwd=None):
        return subprocess.run(['bash', '-euo', 'pipefail', '-c', script(name, WORKFLOW)],
                              cwd=cwd or self.root, env=self.env, text=True, capture_output=True)

    def release_matrix(self):
        values = dict(line.split('=', 1) for line in (self.root / 'output').read_text().splitlines() if '=' in line)
        self.assertEqual(values['targets'], self.env['REQUESTED_TARGET'])
        self.assertEqual(values['product'], self.env['PRODUCT'])
        identity = json.loads(values['identity'])
        self.assertEqual(identity, json.loads((self.root / 'build/release-identity.json').read_text()))
        return json.loads(values['matrix'])['include']

    def build_and_bundle(self):
        rows = self.release_matrix()
        self.env.update(RELEASE_MATRIX=json.dumps({'include': rows}), GH_REPO='example/mod',
                        RELEASE_IDENTITY=(self.root / 'build/release-identity.json').read_text())
        gh = self.root / 'gh'
        gh.write_text('#!/bin/bash\n'
                      'printf "%s\\n" "$*" >> downloads.txt\n'
                      '[[ "$1 $2 $3" == "run download 123456" ]]\n')
        gh.chmod(0o755)
        self.env['PATH'] = str(self.root) + os.pathsep + self.env['PATH']
        for row in rows:
            self.env.update(TARGET_ID=row['id'], BUILD_PROJECT=row['project'], BUILD_TASK=row['task'],
                            RELEASE_VERSION=json.loads(self.env['RELEASE_IDENTITY'])['version'])
            built = self.run_step('Build candidate owner')
            self.assertEqual(built.returncode, 0, built.stderr)
        received = self.run_step('Download candidate inputs')
        self.assertEqual(received.returncode, 0, received.stderr)
        downloads = (self.root / 'downloads.txt').read_text().splitlines()
        self.assertEqual(len(downloads), len(rows))
        folder = 'libraries' if self.env['PRODUCT'] == 'lib' else 'targets'
        for row, command in zip(rows, downloads):
            self.assertIn('--name release-owner-' + row['id'], command)
            self.assertIn('--dir build/' + folder + '/' + row['id'], command)
        return self.run_step('Bundle candidate')

    def test_selects_catalog_java_and_build_profile(self):
        result = self.run_step('Validate release selection')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.release_matrix(), [
            {'id': '26.3-fabric', 'project': '.', 'task': 'candidateBuildOutputs', 'java': '8.0.512+9\n25'}])
        args = json.loads((self.root / 'gradle-arguments.jsonl').read_text().splitlines()[-1])
        self.assertIn('-PrequireImplemented=true', args)
        self.assertEqual(args[-1], 'targetMatrix')

    def test_registers_java_8_before_running_gradle_tooling_tests(self):
        step = 'Register Java 8 for Gradle toolchain discovery'
        workflow = WORKFLOW.read_text()
        self.assertLess(workflow.index('Set up catalog Java versions'), workflow.index(step))
        self.assertLess(workflow.index(step), workflow.index('Test candidate tooling'))
        self.assertIn('ln -sfnT "$JAVA_HOME_8_X64" "$HOME/.jdks/cbbg-java-8"', script(step, WORKFLOW))

    def test_rejects_branch_invalid_tag_and_unsupported_target(self):
        for key, value in [('GITHUB_REF_TYPE', 'branch'), ('GITHUB_REF_NAME', 'main'),
                           ('GITHUB_REF_NAME', 'v1.4.0+mc26.3'),
                           ('GITHUB_REF_NAME', 'v1.4.0+mc26.3_fabric'),
                           ('REQUESTED_TARGET', '26.3-quilt'), ('REQUESTED_TARGET', 'missing')]:
            with self.subTest(key=key, value=value):
                previous = self.env[key]
                self.env[key] = value
                result = self.run_step('Validate release selection')
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse((self.root / 'output').exists())
                self.env[key] = previous

    def test_accepts_target_metadata_on_stable_and_prerelease_tags(self):
        for tag in ('v1.4.0+mc26.3-fabric', 'v1.4.0-rc.1+mc26.3-fabric'):
            self.env['GITHUB_REF_NAME'] = tag
            result = self.run_step('Validate release selection')
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_selection_errors_explain_the_required_tag_and_missing_files(self):
        self.env['GITHUB_REF_TYPE'] = 'branch'
        result = self.run_step('Validate release selection')
        self.assertIn('::error::', result.stdout)
        self.assertIn('Use workflow from', result.stdout)
        self.assertIn('v1.4.2+mc26.2-fabric', result.stdout)
        self.env['GITHUB_REF_TYPE'] = 'tag'
        profile = self.root / 'build-config/fabric-modern/build.gradle'
        profile.unlink()
        result = self.run_step('Validate release selection')
        self.assertIn('::error::', result.stdout)
        self.assertIn('build-config/fabric-modern/build.gradle', result.stdout)
        self.assertIn('26.3-fabric', result.stdout)
        profile.write_text('')
        (self.root / 'runtime-locks/26.3-fabric-mods.json').unlink()
        result = self.run_step('Validate release selection')
        self.assertIn('::error::', result.stdout)
        self.assertIn('runtime-locks/26.3-fabric-mods.json', result.stdout)
        self.assertIn('commit', result.stdout)

    def test_selection_annotation_escapes_untrusted_ref(self):
        self.env.update(GITHUB_REF_TYPE='branch', GITHUB_REF_NAME='bad%\n$(touch executed)')
        result = self.run_step('Validate release selection')
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout.count('::error::'), 1)
        self.assertIn('bad%25%0A$(touch executed)', result.stdout)
        self.assertFalse((self.root / 'executed').exists())

    def test_build_and_bundle_use_recorded_outputs_without_python(self):
        self.env['TARGETS'] = '26.3-fabric'
        self.env['JAVA_HOME_25_X64'] = self.env.get('JAVA_HOME', '/tmp/java25')
        self.assertEqual(self.run_step('Validate release selection').returncode, 0)
        result = self.build_and_bundle()
        self.assertEqual(result.returncode, 0, result.stderr)
        calls = [json.loads(line) for line in
                 (self.root / 'gradle-arguments.jsonl').read_text().splitlines()[2:]]
        self.assertEqual([args[-1] for args in calls], ['candidateBuildOutputs', 'bundleCandidate'])
        self.assertIn('-Ptargets=26.3-fabric',
                      calls[1])
        self.assertIn(':build-logic:test', calls[0])
        self.assertIn('-Prelease=v1.4.0', calls[1])
        self.assertIn('-Poutput=build/release-candidate', calls[1])

    def test_library_tags_use_the_library_profile_and_contract(self):
        self.env.update(GITHUB_REF_NAME='lib/v1.0.0', PRODUCT='lib', TARGETS='26.3-fabric',
                        JAVA_HOME_25_X64=self.env.get('JAVA_HOME', '/tmp/java25'))
        (self.root / 'libraries/fabric').mkdir(parents=True)
        (self.root / 'libraries/fabric/build.gradle').write_text('')
        (self.root / 'runtime-locks/lib').mkdir()
        (self.root / 'runtime-locks/lib/26.3-fabric-scenarios.json').write_text('{}')
        (self.root / 'runtime-locks/26.3-fabric-scenarios.json').unlink()
        result = self.run_step('Validate release selection')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('product=lib', (self.root / 'output').read_text())
        result = self.build_and_bundle()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        calls = [json.loads(line) for line in (self.root / 'gradle-arguments.jsonl').read_text().splitlines()]
        build = next(args for args in calls if args[-1] == 'candidateBuildOutputs')
        self.assertEqual(build[build.index('-p') + 1], 'libraries/fabric')
        self.assertIn('-Plibrary_version=1.0.0', build)
        self.assertIn('-Prelease=lib/v1.0.0', calls[-1])

    def test_combined_library_build_uses_each_loader_exporter(self):
        targets = '26.3-fabric,26.3-neoforge'
        self.env.update(GITHUB_REF_NAME='lib/v1.0.0-beta.2', PRODUCT='lib', TARGETS=targets,
                        REQUESTED_TARGET=targets, JAVA_HOME_25_X64='/tmp/java25')
        for name in ('libraries/fabric', 'build-config/neoforge-modern'):
            profile = self.root / name
            profile.mkdir(parents=True)
            (profile / 'build.gradle').touch()
        locks = self.root / 'runtime-locks'
        (locks / 'lib').mkdir()
        (locks / 'lib/26.3-fabric-scenarios.json').touch()
        for suffix in ('mods', 'linux-x86_64'):
            (locks / f'26.3-neoforge-{suffix}.json').touch()
        contract = locks / 'lib/26.3-neoforge-scenarios.json'
        blocked = self.run_step('Validate release selection')
        self.assertNotEqual(blocked.returncode, 0)
        self.assertIn('runtime-locks/lib/26.3-neoforge-scenarios.json', blocked.stdout)
        contract.touch()
        self.assertEqual(self.run_step('Validate release selection').returncode, 0)
        result = self.build_and_bundle()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        calls = [json.loads(line) for line in (self.root / 'gradle-arguments.jsonl').read_text().splitlines()]
        fabric, neoforge, bundle = calls[-3:]
        for args, project, target, task in (
                (fabric, 'libraries/fabric', '26.3-fabric', 'candidateBuildOutputs'),
                (neoforge, 'build-config/neoforge-modern', '26.3-neoforge', 'libraryCandidateBuildOutputs')):
            self.assertEqual(args[args.index('-p') + 1], project)
            self.assertIn('-Ptarget=' + target, args)
            self.assertIn('-Plibrary_version=1.0.0-beta.2', args)
            self.assertEqual(args[-1], task)
        self.assertIn('-Ptargets=' + targets, bundle)
        self.assertEqual(bundle[-1], 'bundleCandidate')

    def test_older_forge_targets_require_only_their_own_runtime_lock(self):
        shutil.copyfile(ROOT / 'targets.json', self.root / 'targets.json')
        for profile in ('forge-legacy', 'forge-classic'):
            folder = self.root / 'build-config' / profile
            folder.mkdir()
            (folder / 'build.gradle').touch()
        locks = self.root / 'runtime-locks'
        for version in ('1.7.10', '1.12.2', '1.16.5', '1.18.2', '1.19.2'):
            with self.subTest(version=version):
                target = version + '-forge'
                self.env['REQUESTED_TARGET'] = target
                (locks / f'{target}-scenarios.json').touch()
                runtime = locks / f'{target}-linux-x86_64.json'
                missing = self.run_step('Validate release selection')
                self.assertNotEqual(missing.returncode, 0)
                self.assertIn(runtime.name, missing.stdout)
                runtime.touch()
                ready = self.run_step('Validate release selection')
                self.assertEqual(ready.returncode, 0, ready.stdout + ready.stderr)
                self.assertEqual([row['id'] for row in self.release_matrix()], [target])

    def test_forge_selection_requires_both_runtime_locks(self):
        self.env['REQUESTED_TARGET'] = '26.3-fabric,1.20.1-forge'
        profile = self.root / 'build-config/forge-classic'
        profile.mkdir()
        (profile / 'build.gradle').touch()
        locks = self.root / 'runtime-locks'
        (locks / '1.20.1-forge-scenarios.json').touch()
        for name in ('1.20.1-forge-linux-x86_64.json', '1.20.1-early-neoforge-linux-x86_64.json'):
            result = self.run_step('Validate release selection')
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(name, result.stdout)
            (locks / name).touch()
        ready = self.run_step('Validate release selection')
        self.assertEqual(ready.returncode, 0, ready.stdout + ready.stderr)
        self.assertEqual({row['id']: row['java'] for row in self.release_matrix()}, {
            '26.3-fabric': '8.0.512+9\n25', '1.20.1-forge': '8.0.512+9\n17\n21\n25'})

    def test_collector_rejects_invalid_owners_and_missing_downloads(self):
        gh = self.root / 'gh'
        gh.write_text('#!/bin/sh\ntouch attempted\nexit 42\n')
        gh.chmod(0o755)
        self.env.update(PATH=str(self.root) + os.pathsep + self.env['PATH'], GH_REPO='example/mod',
                        RELEASE_IDENTITY='{}')
        for target in ('../bad', '26.3-fabric'):
            self.env['RELEASE_MATRIX'] = json.dumps({'include': [{'id': target}]})
            result = self.run_step('Download candidate inputs')
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual((self.root / 'attempted').exists(), target == '26.3-fabric')

    def test_selection_checks_alias_runtime_locks_with_a_single_build(self):
        self.env.update(REQUESTED_TARGET='26.1-fabric,26.1.1-fabric', TARGETS='26.1-fabric,26.1.1-fabric',
                        JAVA_HOME_25_X64='/tmp/java25')
        locks = self.root / 'runtime-locks'
        for suffix in ('scenarios', 'mods', 'linux-x86_64'):
            (locks / f'26.1-fabric-{suffix}.json').touch()
        for suffix in ('scenarios', 'linux-x86_64', 'mods'):
            result = self.run_step('Validate release selection')
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('26.1.1-fabric-' + suffix, result.stdout)
            (locks / f'26.1.1-fabric-{suffix}.json').touch()
        self.assertEqual(self.run_step('Validate release selection').returncode, 0)
        result = self.build_and_bundle()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        calls = [json.loads(line) for line in (self.root / 'gradle-arguments.jsonl').read_text().splitlines()]
        outputs = [args for args in calls if args[-1] == 'candidateBuildOutputs']
        self.assertEqual(len(outputs), 1)
        self.assertIn('-Ptarget=26.1-fabric', outputs[0])
        self.assertIn('-Ptargets=26.1-fabric,26.1.1-fabric', calls[-1])

    def test_selects_notes_for_the_release_tag_and_target(self):
        self.env['TARGETS'] = '26.3-fabric'
        result = self.run_step('Select release notes')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.jsonl').read_text().splitlines()[-1])
        self.assertEqual(args[-1], 'releaseNotes')
        self.assertIn('-Prelease=v1.4.0', args)
        self.assertIn('-Ptargets=26.3-fabric', args)
        self.assertIn('-Poutput=build/release-notes.md', args)
        self.env['MISSING_RELEASE_NOTES'] = 'true'
        self.assertNotEqual(self.run_step('Select release notes').returncode, 0)

    def test_multiple_targets_validate_inputs_and_bundle_once(self):
        self.env['REQUESTED_TARGET'] = '26.3-fabric,26.2-fabric'
        self.env['TARGETS'] = self.env['REQUESTED_TARGET']
        self.env['JAVA_HOME_25_X64'] = self.env.get('JAVA_HOME', '/tmp/java25')
        for suffix in ('scenarios', 'mods', 'linux-x86_64'):
            (self.root / f'runtime-locks/26.2-fabric-{suffix}.json').write_text('{}')
        self.assertEqual(self.run_step('Validate release selection').returncode, 0)
        self.assertEqual([row['java'] for row in self.release_matrix()], ['8.0.512+9\n25', '8.0.512+9\n21\n25'])
        self.assertEqual(self.build_and_bundle().returncode, 0)
        calls = [json.loads(line) for line in (self.root / 'gradle-arguments.jsonl').read_text().splitlines()]
        self.assertEqual([args[-1] for args in calls],
                         ['releaseIdentity', 'targetMatrix', 'candidateBuildOutputs', 'candidateBuildOutputs', 'bundleCandidate'])
        self.assertIn('-Ptargets=26.3-fabric,26.2-fabric', calls[-1])
        (self.root / 'runtime-locks/26.2-fabric-mods.json').unlink()
        self.assertNotEqual(self.run_step('Validate release selection').returncode, 0)

    def test_duplicate_targets_are_rejected(self):
        self.env['REQUESTED_TARGET'] = '26.3-fabric,26.3-fabric'
        self.assertNotEqual(self.run_step('Validate release selection').returncode, 0)

    def candidate_fixture(self, targets=('26.3-fabric',)):
        bundle = self.root / 'build/release-candidate'
        bundle.mkdir(parents=True)
        records = []
        for target in targets:
            prefix = f"cbbg-1.4.0+mc{target.removesuffix('-fabric')}-fabric"
            record = {'id': target}
            for kind, name in (('artifact', prefix + '.jar'),
                               ('sources', prefix + '-sources.jar'),
                               ('sbom', prefix + '-sbom.cdx.json'),
                               ('mapping', prefix + '-mapping.txt')):
                payload = f'{target} {kind}'.encode()
                (bundle / name).write_bytes(payload)
                record[kind] = {'path': name, 'sha256': hashlib.sha256(payload).hexdigest()}
            records.append(record)
        (bundle / 'candidate.json').write_text(json.dumps({'targets': records}))
        (bundle / 'test-driver.jar').write_text('private test driver')
        (bundle / 'SHA256SUMS').write_text('private checksums')
        (bundle / 'provenance.jsonl').write_text('{}\n')
        return bundle

    def public_fixture(self, bundle):
        public = self.root / 'build/release-assets'
        public.mkdir()
        record = json.loads((bundle / 'candidate.json').read_text())['targets'][0]
        names = {record[kind]['path'] for kind in ('artifact', 'sources')}
        names.add('provenance.jsonl')
        for name in names:
            shutil.copyfile(bundle / name, public / name)
        (public / 'SHA256SUMS').write_text(''.join(
            f'{hashlib.sha256((public / name).read_bytes()).hexdigest()}  {name}\n'
            for name in sorted(names)))
        return public

    def test_prepares_public_assets_with_gradle(self):
        self.candidate_fixture()
        result = self.run_step('Prepare public release assets')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.jsonl').read_text().splitlines()[-1])
        self.assertEqual(args, ['--no-daemon',
                                '-Pcandidate=build/release-candidate/candidate.json',
                                '-Poutput=build/release-assets', 'preparePublicReleaseAssets'])

    def test_private_candidate_is_uploaded_before_public_release(self):
        workflow = WORKFLOW.read_text()
        self.assertLess(workflow.index('packageReleaseEvidence'),
                        workflow.index('- name: Store private candidate'))
        self.assertLess(workflow.index('- name: Store private candidate'),
                        workflow.index('- name: Create draft release'))
        self.assertIn('uses: actions/upload-artifact@043fb46d1a93c77aae656e7c1c64a875d1fc6a0a # v7.0.1\n'
                      '        with:\n          name: cbbg-candidate\n'
                      '          path: build/release-candidate/\n', workflow)

    def test_main_library_dependencies_are_verified_before_candidate_attestation(self):
        workflow = WORKFLOW.read_text()
        self.assertLess(workflow.index('- name: Verify library candidate dependencies'),
                        workflow.index('- name: Attest candidate files'))
        step = next(step for step in workflow.split('\n      - name: ')
                    if step.startswith('Verify library candidate dependencies'))
        self.assertIn("if: needs.plan.outputs.product == 'cbbg'", step)
        self.env['GH_REPO'] = 'example/cbbg'
        result = self.run_step('Verify library candidate dependencies')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.jsonl').read_text().splitlines()[-1])
        self.assertEqual(args[-1], 'verifyLibraryDependencies')
        self.assertIn('-Pcandidate=build/release-candidate/candidate.json', args)
        self.assertIn('-Prepo=example/cbbg', args)

    def test_verify_provenance_and_package_evidence_with_gradle(self):
        bundle = self.candidate_fixture()
        provenance = self.root / 'attestation.jsonl'
        provenance.write_text('attested\n')
        self.env.update(PROVENANCE_BUNDLE=str(provenance), GH_REPO='example/cbbg')
        result = self.run_step('Verify candidate provenance')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((bundle / 'provenance.jsonl').read_text(), 'attested\n')
        calls = [json.loads(line) for line in
                 (self.root / 'gradle-arguments.jsonl').read_text().splitlines()]
        self.assertEqual([args[-1] for args in calls], ['packageReleaseEvidence'])
        self.assertIn('-Poutput=build/provenance-result.json', calls[0])
        self.assertIn('-Pcandidate=build/release-candidate/candidate.json', calls[0])
        self.assertIn('-Prepo=example/cbbg', calls[0])

    def test_creates_draft_with_existing_tag_and_public_files(self):
        command = self.root / 'gh'
        command.write_text('#!/usr/bin/env python3\nimport json, sys\n'
                           'from pathlib import Path\n'
                           'Path("arguments.json").write_text(json.dumps(sys.argv[1:]))\n')
        command.chmod(0o755)
        self.env['PATH'] = str(self.root) + os.pathsep + self.env['PATH']
        self.env['TARGETS'] = '26.3-fabric'
        public = self.public_fixture(self.candidate_fixture())
        (self.root / 'build/release-notes.md').write_text('Release notes\n')
        cases = [(tag, '26.3-fabric', ' for Minecraft 26.3 Fabric' if '+mc' in tag else '')
                 for tag in ('v1.4.0', 'v1.4.0-rc.1', 'v1.4.0+mc26.3-fabric',
                             'v1.4.0-rc.1+mc26.3-fabric')]
        cases.extend([
            ('v1.4.1+mc26.1-fabric', '26.1-fabric,26.1.1-fabric,26.1.2-fabric',
             ' for Minecraft 26.1.x Fabric'),
            ('v1.4.1+mc26.1-fabric', '26.1.2-fabric,26.1.1-fabric,26.1-fabric',
             ' for Minecraft 26.1.x Fabric'),
            ('v1.4.1+mc26.1-fabric', '26.1-fabric,26.1.1-fabric',
             ' for Minecraft 26.1, 26.1.1 Fabric'),
            ('v1.4.1+mc26.1-fabric', '26.1-fabric,26.1.2-fabric',
             ' for Minecraft 26.1, 26.1.2 Fabric'),
            ('v1.4.1+mc26.1-fabric', '26.1.2-fabric', ' for Minecraft 26.1.2 Fabric'),
            ('v1.4.0+mc26.3-fabric', '26.3-fabric,26.3-quilt',
             ' for Minecraft 26.3 Fabric, Quilt'),
        ])
        cases.append(('lib/v1.0.0', '26.3-fabric', ''))
        for tag, targets, scope in cases:
            with self.subTest(tag=tag, targets=targets):
                self.env['GITHUB_REF_NAME'] = tag
                self.env['TARGETS'] = targets
                lib = tag.startswith('lib/')
                version = tag.removeprefix('lib/')[1:].split('+')[0]
                (self.root / 'build/release-identity.json').write_text(json.dumps({
                    'version': version, 'title': ('cbbg lib ' if lib else 'cbbg ') + version,
                    'prerelease': '-rc.' in tag}))
                result = self.run_step('Create draft release', self.root)
                self.assertEqual(result.returncode, 0, result.stderr)
                arguments = json.loads((self.root / 'arguments.json').read_text())
                self.assertEqual(arguments[:3], ['release', 'create', tag])
                self.assertIn('--draft', arguments)
                self.assertIn('--verify-tag', arguments)
                expected_title = ('cbbg lib ' if lib else 'cbbg ') + version + scope
                self.assertEqual(arguments[arguments.index('--title') + 1], expected_title)
                self.assertEqual(arguments[arguments.index('--notes-file') + 1], 'build/release-notes.md')
                self.assertEqual('--prerelease' in arguments, '-rc.' in tag)
                uploaded = {argument for argument in arguments if argument.startswith('build/release-assets/')}
                self.assertEqual(uploaded, {path.relative_to(self.root).as_posix() for path in public.iterdir()})
                self.assertEqual(len(uploaded), 4)
                self.assertFalse(any(argument.startswith('build/release-candidate/') for argument in arguments))
                self.assertNotIn('candidate.json', ' '.join(arguments))
                self.assertNotIn('test-driver.jar', ' '.join(arguments))
                self.assertIn('<!-- cbbg-candidate-run: 123456 -->',
                              (self.root / 'build/release-notes.md').read_text())


if __name__ == '__main__':
    unittest.main()

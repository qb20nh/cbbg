"""Exercise candidate publishing commands without uploads."""

import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from workflow_support import ROOT, script


class CandidatePublishWorkflowTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.env = dict(os.environ, DRY_RUN='true', TARGET_ID='26.3-fabric',
                        MODRINTH_TOKEN='', PREFLIGHT_DIGEST='a' * 64, RELEASE_TAG='v1.4.0', GH_REPO='example/mod',
                        SERVICES='both', GITHUB_OUTPUT=str(self.root / 'output'),
                        GITHUB_STEP_SUMMARY=str(self.root / 'summary'),
                        RESUME_RUN='', UNATTEMPTED_TARGETS='')
        launcher = self.root / 'gradlew'
        launcher.write_text('#!/usr/bin/env python3\nimport json,sys\n'
                            'from pathlib import Path\n'
                            'Path("gradle-arguments.json").write_text(json.dumps(sys.argv[1:]))\n')
        launcher.chmod(0o755)
        (self.root / 'build').mkdir()
        (self.root / 'build/publication.json').write_text('{}')

    def run_step(self, name):
        return subprocess.run(['bash', '-euo', 'pipefail', '-c', script(name)],
                              cwd=self.root, env=self.env, capture_output=True, text=True)

    def run_tag_check(self, response='published', tag='v1.4.2+mc26.2-fabric'):
        launcher = self.root / 'gh'
        launcher.write_text(
            '#!/usr/bin/env python3\n'
            'import json,os,sys\n'
            'from pathlib import Path\n'
            'args=sys.argv[1:]\n'
            'with open("github-arguments.jsonl", "a") as f: f.write(json.dumps(args)+"\\n")\n'
            'mode=os.environ["GH_RESPONSE"]\n'
            'if args[:2] == ["release", "list"]:\n'
            '    print("v1.4.2+mc26.2-fabric")\n'
            'elif mode == "unavailable":\n'
            '    print("gh: API unavailable (HTTP 503)", file=sys.stderr); sys.exit(1)\n'
            'elif (args[0] == "api" and mode == "missing-tag") or '
            '(args[:2] == ["release", "view"] and mode == "missing-release"):\n'
            '    print("gh: Not Found (HTTP 404)", file=sys.stderr); sys.exit(1)\n'
            'elif args[:2] == ["release", "view"]:\n'
            '    print(json.dumps({"isDraft": mode == "draft"}))\n')
        launcher.chmod(0o755)
        self.env.update(PATH=str(self.root) + os.pathsep + os.environ['PATH'],
                        GH_RESPONSE=response, RELEASE_TAG=tag,
                        RUNNER_TEMP=str(self.root))
        return self.run_step('Validate release tag')

    def read_draft(self, *, digest='sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad',
                   changed=False, draft=True):
        release = dict(id=14, tag_name=self.env['RELEASE_TAG'], draft=draft, prerelease=False,
                       name='Test', body='A title\n<!-- cbbg-candidate-run: 42 -->',
                       assets=[dict(name='test.jar', id=56, digest=digest, state='uploaded', size=3)])
        (self.root / 'pages.json').write_text(json.dumps([[], [release]]))
        if changed:
            release['body'] += ' edit'
        (self.root / 'current.json').write_text(json.dumps(release))
        launcher = self.root / 'gh'
        launcher.write_text(
            '#!/bin/bash\nset -eu\n[[ "$1" = api ]]\n'
            'case "$*" in\n'
            '  *"/releases?per_page=100"*) [[ "$*" == *--paginate* && "$*" == *--slurp* ]]; cat pages.json ;;\n'
            '  *"/releases/assets/56"*) [[ "$*" == *application/octet-stream* ]]; printf abc ;;\n'
            '  *"/releases/14"*) cat current.json ;;\n'
            '  *) exit 1 ;;\nesac\n')
        launcher.chmod(0o755)
        self.env.update(PATH=str(self.root) + os.pathsep + os.environ['PATH'], RUNNER_TEMP=str(self.root))
        return self.run_step('Verify draft assets')

    def test_only_the_isolated_main_dry_run_can_read_the_draft(self):
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        reader, rest = workflow.split('\n  preflight:', 1)
        self.assertIn("inputs.dry_run && github.ref == 'refs/heads/main'", reader)
        self.assertIn('contents: write', reader)
        self.assertNotIn('uses:', reader)
        self.assertNotIn('gradlew', reader)
        workers, confirm = rest.split('\n  confirm-draft:', 1)
        self.assertNotIn('contents: write', workers)
        self.assertIn("inputs.dry_run && github.ref == 'refs/heads/main'", confirm)
        self.assertIn('steps: *draft-steps', confirm)
        self.assertIn('EXPECTED_DRAFT: ${{ needs.draft.outputs.snapshot }}', confirm)
        self.assertIn('needs: [draft, publish]', confirm)
        self.assertIn("needs.preflight.result == 'success'", workers)
        self.assertIn("needs.draft.result == 'skipped'", workers)
        self.assertEqual(rest.count('CBBG_VERIFIED_DRAFT: '), 3)
        result = self.read_draft()
        self.assertEqual(result.returncode, 0, result.stderr)
        output = Path(self.env['GITHUB_OUTPUT']).read_text().splitlines()
        self.assertEqual(len(output), 1)
        draft = json.loads(output[0].removeprefix('snapshot='))
        self.assertEqual(draft['id'], 14)
        self.assertEqual(draft['assets'][0]['name'], 'test.jar')
        self.env['CBBG_VERIFIED_DRAFT'] = json.dumps(draft)
        self.assertEqual(self.run_tag_check('missing-release', 'v1.4.0').returncode, 0)
        self.assertNotEqual(self.run_tag_check('missing-tag', 'v1.4.0').returncode, 0)
        self.env['DRY_RUN'] = 'false'
        self.assertNotEqual(self.run_tag_check('missing-release', 'v1.4.0').returncode, 0)

    def test_draft_reader_rejects_modified_or_missing_digests_and_concurrent_edits(self):
        for kwargs in (dict(digest='sha256:' + '0' * 64), dict(digest=None), dict(changed=True)):
            with self.subTest(kwargs=kwargs):
                self.assertNotEqual(self.read_draft(**kwargs).returncode, 0)
                self.assertFalse(Path(self.env['GITHUB_OUTPUT']).exists())

    def test_draft_must_still_match_after_the_matrix(self):
        result = self.read_draft()
        self.assertEqual(result.returncode, 0, result.stderr)
        snapshot = Path(self.env['GITHUB_OUTPUT']).read_text().strip().removeprefix('snapshot=')
        self.env['EXPECTED_DRAFT'] = snapshot
        self.assertEqual(self.run_step('Verify draft assets').returncode, 0)
        data = json.loads(snapshot)
        data['name'] = 'Different release'
        self.env['EXPECTED_DRAFT'] = json.dumps(data, separators=(',', ':'))
        self.assertNotEqual(self.run_step('Verify draft assets').returncode, 0)
        self.assertNotEqual(self.read_draft(draft=False).returncode, 0)

    def test_published_release_uses_the_regular_preflight(self):
        result = self.read_draft(draft=False)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(Path(self.env['GITHUB_OUTPUT']).exists())

    def test_missing_tag_reports_exact_input_and_available_tags_before_checkout(self):
        result = self.run_tag_check('missing-tag', 'v1.4.2-mc26.2-fabric')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('::error::', result.stdout)
        self.assertIn('Available release tags:', result.stdout)
        self.assertIn("'v1.4.2-mc26.2-fabric'", result.stdout)
        self.assertIn('v1.4.2+mc26.2-fabric', result.stdout)
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        self.assertLess(workflow.index('name: Validate release tag'),
                        workflow.index('name: Checkout release source'))

    def test_tag_check_encodes_tag_for_the_api(self):
        result = self.run_tag_check()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        calls = [json.loads(line) for line in (self.root / 'github-arguments.jsonl').read_text().splitlines()]
        self.assertIn('repos/example/mod/git/ref/tags/v1.4.2%2Bmc26.2-fabric', calls[0])

    def test_api_failure_reports_the_service_error(self):
        result = self.run_tag_check('unavailable')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('HTTP 503', result.stdout)
        self.assertNotIn('Available release tags:', result.stdout)

    def test_tag_input_is_not_executed_and_annotation_text_is_escaped(self):
        tag = 'v1.4.2%\n$(touch executed)'
        result = self.run_tag_check('missing-tag', tag)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.root / 'executed').exists())
        self.assertIn('v1.4.2%25%0A$(touch executed)', result.stdout)
        self.assertEqual(sum(line.startswith('::error::') for line in result.stdout.splitlines()), 1)

    def test_existing_tag_without_release_reports_missing_release(self):
        result = self.run_tag_check('missing-release')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('has no GitHub release', result.stdout)

    def test_draft_is_allowed_only_for_dry_runs(self):
        self.assertEqual(self.run_tag_check('draft').returncode, 0)
        self.env['DRY_RUN'] = 'false'
        result = self.run_tag_check('draft')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('dry_run=true', result.stdout)

    def test_library_publication_is_rejected_before_platform_preflight(self):
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        self.assertLess(workflow.index('name: Require the CBBG publication product'),
                        workflow.index('name: Prepare publication'))
        self.env['RELEASE_TAG'] = 'lib/v1.0.0'
        result = self.run_step('Require the CBBG publication product')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertIn('-PrequireProduct=cbbg', args)
        self.assertIn('-Prelease=lib/v1.0.0', args)
        self.assertEqual(args[-1], 'releaseIdentity')

    def test_preflight_receives_explicit_release_source_and_service(self):
        self.env['SERVICES'] = 'modrinth'
        result = self.run_step('Prepare publication')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertEqual(args[-1], 'preparePublication')
        for argument in ('-Prelease=v1.4.0', '-Prepo=example/mod',
                         '-PsourceRoot=.release-source', '-Passets=release-assets',
                         '-Poutput=build/publication.json',
                         '-PgithubOutput=' + str(self.root / 'output'), '-Pservices=modrinth',
                         '-PdryRun=true'):
            self.assertIn(argument, args)

    def test_preflight_passes_actual_publication_mode_and_dry_run_env(self):
        self.env['DRY_RUN'] = 'false'
        result = self.run_step('Prepare publication')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertIn('-PdryRun=false', args)
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        prepare = next(step for step in workflow.split('\n      - ') if 'id: publication' in step)
        self.assertIn('DRY_RUN: ${{ inputs.dry_run }}', prepare)
        uploads = [step for step in workflow.split('\n      - ')
                   if 'uses: qb20nh/curseforge-upload@' in step]
        identifiers = [next(line.strip()[4:] for line in step.splitlines()
                            if line.strip().startswith('id: ')) for step in uploads]
        self.assertEqual(identifiers, ['curseforge_validation', 'curseforge_main_upload', 'curseforge_upload'])
        validation, main, step = uploads
        self.assertIn("if: inputs.services != 'modrinth'", validation)
        self.assertIn("dry_run: 'true'", validation)
        self.assertIn("manual_release: ${{ steps.curseforge_main_plan.outputs.parent_file_id == '' && steps.curseforge_main_plan.outputs.receipt == '' && 'auto' || steps.curseforge_main_plan.outputs.manual_release }}", validation)
        self.assertIn('minecraft_project_type: mod', validation)
        self.assertIn("project_checks: 'false'", validation)
        self.assertNotIn('curseforge_api_key:', workflow)
        for field in ('file_path', 'additional_files', 'parent_file_id', 'receipt', 'display_name'):
            self.assertIn(field + ': ${{ steps.curseforge_main_plan.outputs.' + field + ' }}', validation)
        self.assertIn("game_versions: ${{ steps.curseforge_main_plan.outputs.parent_file_id == '' && steps.publication.outputs.cf_game_versions || '' }}", validation)
        self.assertLess(workflow.index('Require a successful CurseForge dry run'),
                        workflow.index('Validate or publish to Modrinth'))
        self.assertIn('manual_release: ${{ steps.curseforge_main_plan.outputs.manual_release }}', main)
        self.assertNotIn('additional_files:', main)
        self.assertIn("steps.curseforge_main_plan.outputs.parent_file_id == ''", main)
        self.assertIn("steps.curseforge_main_plan.outputs.receipt == ''", main)
        self.assertIn('additional_files: ${{ steps.curseforge_plan.outputs.additional_files }}', step)
        self.assertIn('parent_file_id: ${{ steps.curseforge_plan.outputs.parent_file_id }}', step)
        self.assertIn('receipt: ${{ steps.curseforge_plan.outputs.receipt }}', step)
        self.assertIn('manual_release: ${{ steps.curseforge_plan.outputs.manual_release }}', step)
        self.assertIn("game_versions: ${{ steps.curseforge_plan.outputs.parent_file_id == '' && steps.publication.outputs.cf_game_versions || '' }}", step)
        for upload in (main, step):
            self.assertIn('!inputs.dry_run', upload)
            self.assertIn('dry_run: ${{ inputs.dry_run }}', upload)
        for invocation in uploads:
            self.assertIn('qb20nh/curseforge-upload@9033131d9a278bcd4bea8297e971231626e6248d', invocation)
        publisher = (ROOT / 'build-config/publishing/build.gradle').read_text()
        self.assertIn('Publication.requireUploadAllowed(CandidateFiles.read(metadataFile))', publisher)

    def test_curseforge_validation_fails_closed_before_upload(self):
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        for field in ('validation_status', 'id', 'receipt'):
            self.assertIn('steps.curseforge_validation.outputs.' + field, workflow)
        for status, file_id, receipt, expected in [('passed', '', '', 0), ('', '', '', 1),
                                                    ('failed', '', '', 1), ('passed', '1', '', 1),
                                                    ('passed', '', 'receipt.json', 1)]:
            with self.subTest(status=status, file_id=file_id, receipt=receipt):
                self.env.update(VALIDATION_STATUS=status, FILE_ID=file_id, RECEIPT=receipt)
                result = self.run_step('Require a successful CurseForge dry run')
                self.assertEqual(result.returncode, expected, result.stderr)

    def test_modrinth_dry_run_uses_isolated_publisher_and_tagged_source(self):
        result = self.run_step('Validate or publish to Modrinth')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertEqual(args[-1], 'planModrinthUpload')
        self.assertEqual(args[args.index('-p') + 1], 'build-config/publishing')
        self.assertIn('-PsourceRoot=' + str(self.root / '.release-source'), args)
        self.assertIn('-Pcandidate=' + str(self.root / 'release-assets/candidate.json'), args)
        self.assertIn('-PpublicationMetadata=' + str(self.root / 'build/publication.json'), args)
        self.assertNotIn('--init-script', args)
        self.assertNotIn('build', args)

        self.env['RELEASE_TAG'] = 'v1.3.0+mc26.2'
        (self.root / 'build/publication.json').write_text('{"legacy": true}')
        result = self.run_step('Validate or publish to Modrinth')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertIn('-PlegacyAssets=' + str(self.root / 'release-assets'), args)
        self.assertFalse(any(arg.startswith('-Pcandidate=') for arg in args))

    def test_target_tag_uses_candidate_publication(self):
        self.env['RELEASE_TAG'] = 'v1.4.0+mc26.3-fabric'
        result = self.run_step('Validate or publish to Modrinth')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertIn('-Pcandidate=' + str(self.root / 'release-assets/candidate.json'), args)
        self.assertFalse(any(arg.startswith('-PlegacyAssets=') for arg in args))

    def test_modrinth_upload_requires_token(self):
        self.env['DRY_RUN'] = 'false'
        result = self.run_step('Validate or publish to Modrinth')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('::error::Missing MODRINTH_TOKEN', result.stdout)
        self.assertIn('build and publish GitHub environment', result.stdout)
        self.assertIn('dry_run=true', result.stdout)
        self.assertFalse((self.root / 'gradle-arguments.json').exists())
        self.env['MODRINTH_TOKEN'] = 'fixture-token'
        result = self.run_step('Validate or publish to Modrinth')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertEqual(args[-1], 'modrinth')
        self.assertNotIn('--init-script', args)
        self.assertNotIn('fixture-token', args)

    def test_curseforge_record_identifies_submitted_artifact_and_metadata(self):
        self.env['CF_FILE_ID'] = '123'
        launcher = self.root / 'gradlew'
        launcher.write_text(launcher.read_text() + 'Path("build/curseforge-result.json").write_text("{}")\n')
        result = self.run_step('Save CurseForge upload record')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertEqual(args[-1], 'recordCurseForgeUpload')
        self.assertIn('-PfileId=123', args)
        self.assertIn('-PpublicationMetadata=build/publication.json', args)
        self.assertIn('-Poutput=build/curseforge-result.json', args)
        self.assertIn('-Ptarget=26.3-fabric', args)
        self.assertTrue((self.root / 'build/curseforge-receipts/current/publication.json').is_file())
        self.assertTrue((self.root / 'build/curseforge-receipts/current/curseforge-result.json').is_file())
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        self.assertLess(workflow.index('name: Save CurseForge upload record'),
                        workflow.index('name: Plan CurseForge attachments'))

    def test_publish_selection_matches_artifact_owners_and_limits_retry_plans(self):
        owners = ['26.4-fabric', '26.2-neoforge', '26.3-forge']
        metadata = {'records': [{'targets': [owner]} for owner in owners]}
        metadata['records'][0]['targets'].append('26.4.1-fabric')
        original = self.root / 'build/publication.json'
        original.write_text(json.dumps(metadata))
        for requested, expected in [('', owners), ('26.2-neoforge', owners[1:2]),
                                    ('26.3-forge, 26.2-neoforge', owners[1:])]:
            self.env['TARGETS'] = requested
            result = self.run_step('Select publication targets')
            self.assertEqual(result.returncode, 0, result.stderr)
            matrix = Path(self.env['GITHUB_OUTPUT']).read_text().splitlines()[-1]
            self.assertEqual(json.loads(matrix.removeprefix('matrix=')), {'target': expected})
            selected = json.loads((self.root / 'build/selected-owners.json').read_text())
            self.assertEqual([record['targets'][0] for record in selected['records']], expected)
            self.assertEqual(json.loads(original.read_text()), metadata)

    def test_invalid_publish_selection_cannot_fall_back_to_all(self):
        (self.root / 'build/publication.json').write_text('{"records":[{"targets":["owner","alias"]}]}')
        for requested in ['alias', 'owner,missing', 'owner,owner', 'owner,', '  ', '$(touch bad)']:
            self.env['TARGETS'] = requested
            self.assertNotEqual(self.run_step('Select publication targets').returncode, 0)
        self.assertFalse(Path(self.env['GITHUB_OUTPUT']).exists())
        self.assertFalse((self.root / 'bad').exists())

    def test_matrix_waits_for_all_preflight_checks_and_selects_owner(self):
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        preflight, publish = workflow.split('\n  publish:', 1)
        self.assertIn('name: Check all Modrinth retry plans', preflight)
        self.assertIn("matrix: ${{ steps.selection.outputs.matrix }}", preflight)
        self.assertIn("-PpublicationMetadata=build/selected-owners.json", preflight)
        self.assertNotIn('uses: qb20nh/curseforge-upload', preflight)
        self.assertIn('needs: preflight', publish)
        self.assertIn('matrix: ${{ fromJSON(needs.preflight.outputs.matrix) }}', publish)
        self.assertIn('fail-fast: false', publish)
        self.assertIn('max-parallel: ${{ inputs.dry_run && 4 || 1 }}', publish)
        self.assertIn("group: publish-${{ inputs.tag }}", preflight)
        self.assertIn("cancel-in-progress: false", preflight)
        self.assertLess(publish.index("name: Upload main file to CurseForge"), publish.index("name: Upload to CurseForge"))
        self.assertIn('name: Recheck publication', publish)
        self.assertIn('name: publication-${{ inputs.tag }}-${{ inputs.services }}-${{ matrix.target }}', publish)
        self.assertEqual(workflow.count('ref: ${{ github.workflow_sha }}'), 2)
        self.assertNotIn('.release-source/gradlew', workflow)
        self.assertIn('PREFLIGHT_DIGEST: ${{ needs.preflight.outputs.digest }}', publish)
        self.assertIn('digest: ${{ steps.publication.outputs.digest }}', preflight)
        self.assertNotIn('selectPublication', publish)
        result = self.run_step('Recheck publication')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertEqual(args[-1], 'preparePublication')
        self.assertIn('-PpublicationTarget=26.3-fabric', args)
        self.assertIn('-PpreflightDigest=' + 'a' * 64, args)
        self.assertIn('-Poutput=build/publication.json', args)
        self.assertIn('-PsourceRoot=.release-source', args)
        self.assertIn('-PdryRun=true', args)

    def test_modrinth_preflight_checks_every_record_before_uploads(self):
        (self.root / 'build/publication.json').write_text(json.dumps({
            'records': [{'targets': ['26.3-fabric']}, {'targets': ['26.2-fabric']}]}))
        launcher = self.root / 'gradlew'
        launcher.write_text('#!/usr/bin/env python3\nimport json,sys\n'
                            'with open("plan-arguments.jsonl", "a") as f: f.write(json.dumps(sys.argv[1:])+"\\n")\n')
        launcher.chmod(0o755)
        result = self.run_step('Check all Modrinth retry plans')
        self.assertEqual(result.returncode, 0, result.stderr)
        calls = [json.loads(line) for line in (self.root / 'plan-arguments.jsonl').read_text().splitlines()]
        self.assertEqual(len(calls), 1)
        self.assertEqual(calls[0][-1], 'planModrinthUploads')
        self.assertIn('-Passets=release-assets', calls[0])
        self.assertIn('-PsourceRoot=.release-source', calls[0])
        self.assertIn('-PpublicationMetadata=build/publication.json', calls[0])
        self.assertFalse(any(arg.startswith('-Ptarget=') for arg in calls[0]))

    def test_curseforge_family_is_planned_before_upload(self):
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        self.assertLess(workflow.index('name: Check all CurseForge retry plans'),
                        workflow.index('name: Upload to CurseForge'))
        result = self.run_step('Plan CurseForge upload family')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertIn('-Ptarget=26.3-fabric', args)
        self.assertIn('-PcurseforgeReceipts=build/curseforge-receipts', args)
        self.assertIn('-Poutput=build/curseforge-main-plan.json', args)
        self.assertEqual(args[-1], 'planCurseForgeUploads')

    def test_attachments_use_the_saved_main_id_and_clear_unattempted_confirmation(self):
        self.env.update(MAIN_FILE_ID='123', RESUME_RUN='456', UNATTEMPTED_TARGETS='26.3-fabric')
        result = self.run_step('Plan CurseForge attachments')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertIn('-PcurseforgeResumeRun=', args)
        self.assertIn('-PcurseforgeUnattemptedTargets=', args)
        self.assertIn('-Poutput=build/curseforge-plan.json', args)
        self.env['MAIN_FILE_ID'] = ''
        result = self.run_step('Plan CurseForge attachments')
        self.assertEqual(result.returncode, 0, result.stderr)
        args = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertIn('-PcurseforgeResumeRun=456', args)
        self.assertIn('-PcurseforgeUnattemptedTargets=26.3-fabric', args)

    def test_summary_describes_the_hold_request_without_claiming_approval(self):
        self.env['RELEASE_MODE'] = 'true'
        result = self.run_step('Summarize CurseForge upload')
        self.assertEqual(result.returncode, 0, result.stderr)
        summary = (self.root / 'summary').read_text()
        self.assertIn('manual release requested', summary)
        self.assertIn('dashboard', summary)
        self.assertNotIn('automatic publication', summary)
        self.assertNotIn('Resumed', summary)

    def test_summary_preserves_the_release_policy_of_earlier_receipts(self):
        self.env['RELEASE_MODE'] = 'false'
        result = self.run_step('Summarize CurseForge upload')
        self.assertEqual(result.returncode, 0, result.stderr)
        summary = (self.root / 'summary').read_text()
        self.assertIn('automatic publication after approval', summary)
        self.assertNotIn('Resumed', summary)
        self.env['RELEASE_MODE'] = 'auto'
        result = self.run_step('Summarize CurseForge upload')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('Previously held files still need dashboard release', (self.root / 'summary').read_text())

    def test_receipt_is_saved_even_after_upload_failure(self):
        receipt = self.root / 'receipt.json'
        receipt.write_text('{"parentID":123}')
        self.env['RECEIPT_PATH'] = str(receipt)
        result = self.run_step('Save CurseForge action receipt')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.root / 'build/curseforge-action-receipt.json').read_text(),
                         receipt.read_text())
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        step = next(step for step in workflow.split('\\n      - ')
                    if 'name: Save CurseForge action receipt' in step)
        self.assertIn('always()', step)
        self.assertIn('build/curseforge-plan.json', workflow)
        self.assertIn('build/curseforge-action-receipt.json', workflow)

    def test_invalid_resume_id_is_rejected_before_download(self):
        self.env['RESUME_RUN'] = '12;touch bad'
        result = self.run_step('Restore CurseForge upload receipts')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('numeric Publish workflow run ID', result.stdout)
        self.assertFalse((self.root / 'bad').exists())

    def test_resume_intent_and_confirmations_reach_both_planning_steps(self):
        for resume, unattempted in [('', ''), ('123', '26.1-fabric')]:
            self.env.update(RESUME_RUN=resume, UNATTEMPTED_TARGETS=unattempted)
            for step in ['Check all CurseForge retry plans', 'Plan CurseForge upload family']:
                result = self.run_step(step)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                arguments = json.loads((self.root / 'gradle-arguments.json').read_text())
                self.assertIn('-PcurseforgeResumeRun=' + resume, arguments)
                self.assertIn('-PcurseforgeUnattemptedTargets=' + unattempted, arguments)
                self.assertIn('-PcurseforgeResumeJobs=build/curseforge-resume-jobs.json', arguments)

    def test_resume_fetches_job_records_from_every_attempt_and_page(self):
        launcher = self.root / 'gh'
        launcher.write_text(
            '#!/usr/bin/env python3\n'
            'import json,sys\n'
            'args=sys.argv[1:]\n'
            'with open("github-arguments.jsonl", "a") as f: f.write(json.dumps(args)+"\\n")\n'
            'if args[0] == "api":\n'
            '    if "/jobs?" in args[-1]:\n'
            '        print(json.dumps([{"jobs": [{"run_id": 123}]}]))\n'
            '    else:\n'
            '        print(json.dumps({"event": "workflow_dispatch", "status": "completed", '
            '"path": ".github/workflows/publish.yml"}))\n')
        launcher.chmod(0o755)
        self.env.update(RESUME_RUN='123', PATH=str(self.root) + os.pathsep + os.environ['PATH'])
        result = self.run_step('Restore CurseForge upload receipts')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        calls = [json.loads(line) for line in (self.root / 'github-arguments.jsonl').read_text().splitlines()]
        self.assertIn(['api', '--paginate', '--slurp',
                       'repos/example/mod/actions/runs/123/jobs?filter=all&per_page=100'], calls)
        self.assertEqual([{'jobs': [{'run_id': 123}]}],
                         json.loads((self.root / 'build/curseforge-resume-jobs.json').read_text()))
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        self.assertEqual(2, workflow.count('gh api --paginate --slurp "repos/$GH_REPO/actions/runs/$RESUME_RUN/jobs?'))

    def test_confirmation_input_is_passed_as_data(self):
        self.env.update(RESUME_RUN='123', UNATTEMPTED_TARGETS='26.1-fabric;touch bad')
        result = self.run_step('Plan CurseForge upload family')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        arguments = json.loads((self.root / 'gradle-arguments.json').read_text())
        self.assertIn('-PcurseforgeUnattemptedTargets=26.1-fabric;touch bad', arguments)
        self.assertFalse((self.root / 'bad').exists())

    def test_curseforge_retry_requires_new_dispatch(self):
        workflow = (ROOT / '.github/workflows/publish.yml').read_text()
        self.assertIn("github.run_attempt != '1'", workflow)
        self.assertIn('Check the CurseForge project files', workflow)
        self.assertEqual(workflow.count('::error::CurseForge uploads require a new dispatch'), 2)


if __name__ == '__main__':
    unittest.main()

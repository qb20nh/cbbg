"""Check CI workflow routing without invoking build or GitHub services."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import yaml

from workflow_support import ROOT, script


WORKFLOW = ROOT / ".github/workflows/gradle.yml"


class CiWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.jobs = yaml.safe_load(WORKFLOW.read_text())["jobs"]

    def step(self, job, name):
        return next(step for step in self.jobs[job]["steps"] if step.get("name") == name)

    def test_only_superseded_pull_requests_are_cancelled(self):
        for name in ("gradle", "codeql", "osv-scanner", "verify-actions-lock"):
            workflow = yaml.safe_load(WORKFLOW.with_name(name + ".yml").read_text())
            self.assertEqual(workflow["concurrency"], {
                "group": "${{ github.workflow }}-${{ github.event.pull_request.number || github.run_id }}",
                "cancel-in-progress": "${{ github.event_name == 'pull_request' }}",
            }, name)

    def test_verifier_only_changes_skip_java_analysis_but_keep_actions_analysis(self):
        jobs = yaml.safe_load(WORKFLOW.with_name("codeql.yml").read_text())["jobs"]
        self.assertEqual(jobs["analyze-targets"]["needs"], "changes")
        self.assertEqual(jobs["analyze-targets"]["if"], "needs.changes.outputs.java == 'true'")
        self.assertNotIn("needs", jobs["analyze"])
        triggers = yaml.safe_load(WORKFLOW.with_name("osv-scanner.yml").read_text())[True]
        for event in ("push", "pull_request"):
            self.assertEqual(triggers[event]["paths-ignore"], [
                ".github/workflows/actions.lock", ".github/workflows/verify-actions-lock.yml",
            ])
        command = jobs["changes"]["steps"][-1]["run"]
        with tempfile.TemporaryDirectory() as directory:
            def commit(path):
                file = Path(directory, path)
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text("test")
                subprocess.run(["git", "add", "."], cwd=directory, check=True)
                subprocess.run(["git", "-c", "user.name=test", "-c", "user.email=test@example.org",
                                "commit", "--no-gpg-sign", "-qm", "test"], cwd=directory, check=True)

            subprocess.run(["git", "init", "-q"], cwd=directory, check=True)
            commit("README.md")
            base = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=directory, text=True).strip()
            output = Path(directory, ".git/output")
            for path, expected in [(".github/workflows/actions.lock", "false"),
                                   (".github/workflows/verify-actions-lock.yml", "false"),
                                   ("src/Example.java", "true")]:
                commit(path)
                subprocess.run(["bash", "-ec", command], cwd=directory, check=True,
                               env=dict(os.environ, BASE_COMMIT=base, GITHUB_OUTPUT=str(output)))
                self.assertEqual(output.read_text().splitlines()[-1], "java=" + expected, path)

    def test_plan_writes_impact_report_and_github_outputs(self):
        command = script("Select catalog targets", WORKFLOW)
        self.assertIn('"-Pbase=$BASE_COMMIT"', command)
        self.assertIn("-Poutput=build/change-impact.json", command)
        self.assertIn('"-PgithubOutput=$GITHUB_OUTPUT"', command)
        self.assertIn("selectChecks", command)

    def test_build_uses_selected_target_without_runtime_launch(self):
        command = script("Compile and check target packages", WORKFLOW)
        self.assertIn('"-Ptarget=$TARGET_ID"', command)
        self.assertIn("ciCheck -x :build-logic:test", command)
        self.assertNotIn("runClient", WORKFLOW.read_text())
        self.assertNotIn("runGameTest", WORKFLOW.read_text())

    def test_ci_installs_mirror_before_gradle(self):
        for name in ("gradle", "osv-scanner", "codeql"):
            jobs = yaml.safe_load(WORKFLOW.with_name(name + ".yml").read_text())["jobs"]
            for job in jobs.values():
                steps = job["steps"]
                for i, step in enumerate(steps):
                    if step.get("uses", "").startswith("gradle/actions/"):
                        prefix = "current/" if name == "osv-scanner" else ""
                        self.assertIn("install -Dm644 " + prefix + "gradle/ci-maven.init.gradle",
                                      steps[i - 1]["run"])

    def test_full_tooling_suite_remains_a_gate(self):
        command = script("Test build and release tooling", WORKFLOW)
        self.assertIn("-p build-logic --no-daemon --build-cache test", command)
        self.assertIn("unittest discover -s scripts/tests", command)
        self.assertIn("unittest discover -s .github/tests", command)

    def test_java_quality_checks_are_required(self):
        self.assertIn("spotlessCheck", script("Check Java formatting", WORKFLOW))
        self.assertIn("-p core --no-daemon --build-cache check",
                      self.step("core", "Check core quality")["run"])
        workflow = WORKFLOW.read_text()
        self.assertIn("if: matrix.java == 25", workflow)
        self.assertIn("core/*/build/reports/", workflow)
        self.assertIn("build/reports/", workflow)

    def test_target_jobs_start_after_selection_without_waiting_for_tooling(self):
        selection = self.jobs["selection"]
        self.assertNotIn("needs", selection)
        self.assertNotIn("Check Java formatting", str(selection["steps"]))
        self.assertNotIn("Test build and release tooling", str(selection["steps"]))
        for name in ("core", "build", "dependency-submission", "tooling"):
            self.assertEqual(self.jobs[name]["needs"], "selection")
            self.assertIn("needs.selection.outputs.", self.jobs[name]["if"])
        for name in ("build", "dependency-submission"):
            self.assertEqual(self.jobs[name]["strategy"]["matrix"],
                             "${{ fromJSON(needs.selection.outputs.matrix) }}")
        self.assertEqual(self.jobs["tooling"]["if"],
                         "needs.selection.outputs.tooling == 'true'")
        self.assertEqual(selection["outputs"]["tooling"],
                         "${{ steps.batch.outputs.tooling || steps.targets.outputs.tooling }}")

    def test_plan_remains_an_always_run_aggregate_gate(self):
        plan = self.jobs["plan"]
        self.assertEqual(plan["needs"], ["selection", "tooling"])
        self.assertEqual(plan["if"], "always()")
        gate = self.step("plan", "Verify selection and tooling")
        self.assertEqual(gate["env"], {
            "SELECTION_RESULT": "${{ needs.selection.result }}",
            "TOOLING_RESULT": "${{ needs.tooling.result }}",
            "TOOLING_REQUIRED": "${{ needs.selection.outputs.tooling }}",
        })
        for selection in ("success", "failure", "cancelled", "skipped"):
            for required in ("true", "false", "", "unexpected"):
                for tooling in ("success", "failure", "cancelled", "skipped"):
                    with self.subTest(selection=selection, required=required, tooling=tooling):
                        result = subprocess.run(
                            ["bash", "-e", "-o", "pipefail", "-c", gate["run"]],
                            env=dict(os.environ, SELECTION_RESULT=selection,
                                     TOOLING_REQUIRED=required, TOOLING_RESULT=tooling),
                            capture_output=True, text=True,
                        )
                        expected = (selection == "success" and required in ("true", "false")
                                    and (tooling == "success"
                                         or (required == "false" and tooling == "skipped")))
                        self.assertEqual(result.returncode == 0, expected, result.stdout + result.stderr)

    def test_core_runs_one_cached_invocation_per_java_with_test_runtime(self):
        runtime = self.step("core", "Test core on selected runtime")
        quality = self.step("core", "Check core quality")
        self.assertEqual(runtime["if"], "matrix.java != 25")
        self.assertEqual(quality["if"], "matrix.java == 25")
        self.assertEqual(self.jobs["core"]["strategy"]["matrix"]["java"], [8, 17, 21, 25])
        with tempfile.TemporaryDirectory() as directory:
            launcher = Path(directory) / "gradlew"
            launcher.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
            launcher.chmod(0o755)
            for java in (8, 17, 21, 25):
                with self.subTest(java=java):
                    step = quality if java == 25 else runtime
                    self.assertEqual(step["env"]["TEST_JAVA"], "${{ matrix.java }}")
                    self.assertEqual(step["env"]["TEST_JAVA_HOME"], "${{ steps.test-java.outputs.path }}")
                    result = subprocess.run(
                        ["bash", "-e", "-c", step["run"]], cwd=directory,
                        env=dict(os.environ, TEST_JAVA=str(java), TEST_JAVA_HOME="/test java"),
                        capture_output=True, text=True, check=True,
                    )
                    arguments = result.stdout.splitlines()
                    self.assertIn("--build-cache", arguments)
                    self.assertIn("-PtestJava=" + str(java), arguments)
                    self.assertIn("-Dorg.gradle.java.installations.paths=/test java", arguments)
                    self.assertIn("check" if java == 25 else "test", arguments)
                    self.assertNotIn("test" if java == 25 else "check", arguments)

    def test_dependency_graph_excludes_minecraft_origins(self):
        workflow = WORKFLOW.read_text().split(
            "- name: Generate and submit target dependency graph", 1
        )[1]
        self.assertIn(
            "--init-script ${{ github.workspace }}/gradle/dependency-sbom.init.gradle",
            workflow,
        )
        self.assertIn(
            "^(minecraft|minecraftClientLibraries|minecraftClientRuntimeLibraries|"
            "minecraftServerLibraries|minecraftServerRuntimeLibraries|minecraftNatives)$",
            workflow,
        )


    def run_batch(self, catalog, matrix):
        import json

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'targets.json').write_text(json.dumps(catalog))
            wrapper = root / 'gradlew'
            wrapper.write_text('#!/bin/sh\nmkdir -p build\nprintf "%s" "$MATRIX" > build/batch-matrix.json\n')
            wrapper.chmod(0o755)
            return subprocess.run(
                ['bash', '-euo', 'pipefail', '-c', script('Select full batch CI', WORKFLOW)],
                cwd=root, env={**os.environ, 'MATRIX': json.dumps(matrix),
                               'GITHUB_OUTPUT': str(root / 'output')},
                text=True, capture_output=True,
            )

    def test_empty_batch_catalog_explains_the_required_selection(self):
        result = self.run_batch({'ciTargets': []}, {'include': []})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('::error::', result.stdout)
        self.assertIn('ciTargets', result.stdout)
        self.assertIn('targets.json', result.stdout)

    def test_empty_batch_matrix_names_the_failed_output(self):
        result = self.run_batch({'ciTargets': ['26.3-fabric']}, {'include': []})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('::error::', result.stdout)
        self.assertIn('build/batch-matrix.json', result.stdout)
        self.assertIn('targetMatrix', result.stdout)

    def test_valid_batch_selection_still_passes(self):
        result = self.run_batch({'ciTargets': ['26.3-fabric']}, {'include': [{'id': '26.3-fabric'}]})
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()

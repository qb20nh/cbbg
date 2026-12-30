"""Check CI workflow routing without invoking build or GitHub services."""

import json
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

    def test_docs_and_verifier_changes_skip_java_analysis_but_keep_actions_analysis(self):
        jobs = yaml.safe_load(WORKFLOW.with_name("codeql.yml").read_text())["jobs"]
        self.assertEqual(jobs["java-batches"]["needs"], "changes")
        self.assertEqual(jobs["java-batches"]["if"], "needs.changes.outputs.java == 'true'")
        self.assertNotIn("needs", jobs["analyze"])
        triggers = yaml.safe_load(WORKFLOW.with_name("osv-scanner.yml").read_text())[True]
        self.assertEqual(triggers["pull_request"], {"branches": ["main"]})
        self.assertEqual(triggers["push"]["paths-ignore"], [
            ".github/workflows/actions.lock", ".github/workflows/verify-actions-lock.yml",
        ])
        command = next(step["run"] for step in jobs["changes"]["steps"] if step.get("id") == "scope")
        with tempfile.TemporaryDirectory() as directory:
            def commit(path):
                file = Path(directory, path)
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text("test")
                subprocess.run(["git", "add", "."], cwd=directory, check=True)
                subprocess.run(["git", "-c", "user.name=test", "-c", "user.email=test@example.org",
                                "commit", "--no-gpg-sign", "-qm", "test"], cwd=directory, check=True)

            subprocess.run(["git", "init", "-q"], cwd=directory, check=True)
            commit("src/Original.java")
            base = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=directory, text=True).strip()
            output = Path(directory, ".git/output")

            def scope(before):
                output.write_text("")
                subprocess.run(["bash", "-ec", command], cwd=directory, check=True,
                               env=dict(os.environ, BASE_COMMIT=before, GITHUB_OUTPUT=str(output)))
                return output.read_text().strip()

            for path in ["README.md", "docs/badges/forge.svg", "docs/guide/setup.md",
                         "CHANGELOG.md", "CONTRIBUTING.md", "SECURITY.md",
                         ".github/workflows/actions.lock", ".github/workflows/verify-actions-lock.yml"]:
                commit(path)
                self.assertEqual(scope(base), "java=false", path)
            self.assertEqual(scope(""), "java=true")  # Scheduled scan
            Path(directory, "src/Original.java").rename(Path(directory, "docs/moved.md"))
            commit("docs/moved.md")
            self.assertEqual(scope(base), "java=true")
            commit("src/Original.java")
            self.assertEqual(scope(base), "java=false")
            commit("docs/Example.java")
            self.assertEqual(scope(base), "java=true")

    def test_plan_writes_impact_report_and_github_outputs(self):
        command = script("Select catalog targets", WORKFLOW)
        self.assertIn('"-Pbase=$BASE_COMMIT"', command)
        self.assertIn("-Poutput=build/change-impact.json", command)
        self.assertIn('"-PgithubOutput=$GITHUB_OUTPUT"', command)
        self.assertIn("selectChecks", command)

    def test_build_uses_selected_target_without_runtime_launch(self):
        build = self.step("build", "Compile and check target packages")
        self.assertEqual(build["env"]["GITHUB_DEPENDENCY_GRAPH_ENABLED"], "false")
        self.assertEqual(build["if"], "${{ !cancelled() && (success() || steps.graph.outcome == 'failure') }}")
        self.assertIn('"-Ptarget=$TARGET_ID"', build["run"])
        self.assertNotIn("runClient", WORKFLOW.read_text())
        self.assertNotIn("runGameTest", WORKFLOW.read_text())

    def test_each_ci_owner_runs_its_profile_once_with_the_catalog_toolchain(self):
        validate = self.step("build", "Validate build owner")
        build = self.step("build", "Compile and check target packages")
        for step in [validate, build]:
            self.assertEqual(step["env"]["TARGET_ID"], "${{ matrix.id }}")
            self.assertEqual(step["env"]["BUILD_PROFILE"], "${{ matrix.buildProfile }}")
        steps = self.jobs["build"]["steps"]
        self.assertLess(steps.index(validate), steps.index(self.step("build", "Generate target dependency graph")))
        self.assertNotIn("if", validate)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for path in ["targets.json", "gradle.properties"]:
                (root / path).write_bytes((ROOT / path).read_bytes())
            for owner in json.loads((root / "targets.json").read_text())["targets"]:
                if not owner["implemented"] or owner.get("artifactOf"):
                    continue
                profile = owner["buildProfile"]
                project = root / "build-config" / profile
                project.mkdir(parents=True, exist_ok=True)
                (project / "build.gradle").touch()
                upstream = profile == "fabric-upstream"
                if upstream:
                    properties = ROOT / "build-config" / profile / "gradle.properties"
                    (project / "gradle.properties").write_bytes(properties.read_bytes())
                wrapper = project / "gradlew" if profile == "forge-classic" else root / "gradlew"
                wrapper.write_text('#!/bin/bash\nprintf "%s\\n" "$0" "$JAVA_HOME" "$@" >> invocation\n')
                wrapper.chmod(0o755)
                env = dict(os.environ, TARGET_ID=owner["id"], BUILD_PROFILE=profile,
                           JAVA_HOME="/java 25", JAVA_HOME_21_X64="/java 21")
                with self.subTest(target=owner["id"]):
                    for step in [validate, build]:
                        subprocess.run(["bash", "-euc", step["run"]], check=True, cwd=root, env=env)
                    invocation = root / "invocation"
                    args = invocation.read_text().splitlines()
                    invocation.unlink()
                    self.assertEqual(root / args[0], wrapper)
                    self.assertEqual(args[1], "/java " + str(owner.get("buildJava", 25)))
                    self.assertEqual(args[2], "-p")
                    self.assertEqual(root / args[3], project)
                    target = [] if upstream else ["-Ptarget=" + owner["id"]]
                    self.assertCountEqual(args[4:], [
                        "ciCheck", "--no-daemon", "--no-watch-fs", "--build-cache",
                        "-Dorg.gradle.jvmargs=-Xmx2G -Dfile.encoding=UTF-8", "--max-workers=1", *target,
                    ])
                    if upstream:
                        (project / "gradle.properties").write_text("upstreamTarget=wrong-owner\n")
                        invalid = subprocess.run(["bash", "-euc", validate["run"]], cwd=root, env=env)
                        self.assertNotEqual(invalid.returncode, 0)

    def test_ci_owner_validation_rejects_unknown_mismatched_and_indirect_owners(self):
        command = script("Validate build owner", WORKFLOW)
        owner = {"id": "26.3-fabric", "buildProfile": "fabric-modern", "implemented": True}
        with tempfile.TemporaryDirectory() as directory:
            project = Path(directory) / "build-config" / "fabric-modern"
            project.mkdir(parents=True)
            (project / "build.gradle").touch()
            for rows in [[], [owner, owner], [dict(owner, implemented=False)],
                         [dict(owner, buildProfile="forge-modern")], [dict(owner, buildJava=21)],
                         [dict(owner, artifactOf="26.1-fabric")], [dict(owner, id="26.4-fabric")]]:
                with self.subTest(rows=rows):
                    Path(directory, "targets.json").write_text(json.dumps({"targets": rows}))
                    env = dict(os.environ, TARGET_ID=owner["id"], BUILD_PROFILE=owner["buildProfile"])
                    result = subprocess.run(["bash", "-euc", command], cwd=directory, capture_output=True, env=env)
                    self.assertNotEqual(result.returncode, 0)

    def test_gradle_caches_do_not_fall_back_to_unrelated_jobs(self):
        for name in ("gradle", "dev", "codeql", "osv-scanner", "publish", "release"):
            jobs = yaml.safe_load(WORKFLOW.with_name(name + ".yml").read_text())["jobs"]
            for job, spec in jobs.items():
                for step in spec["steps"]:
                    if step.get("uses", "").startswith("gradle/actions/") and not step["with"].get("cache-disabled"):
                        self.assertTrue(step.get("with", {}).get("gradle-home-cache-strict-match"), (name, job))

    def test_ci_installs_mirror_before_gradle(self):
        for name in ("gradle", "osv-scanner", "codeql"):
            jobs = yaml.safe_load(WORKFLOW.with_name(name + ".yml").read_text())["jobs"]
            for job in jobs.values():
                steps = job["steps"]
                for i, step in enumerate(steps):
                    if (step.get("uses", "").startswith("gradle/actions/") and
                            step.get("with", {}).get("dependency-graph") != "download-and-submit"):
                        prefix = "current/" if name == "osv-scanner" else ""
                        self.assertIn("install -Dm644 " + prefix + "gradle/ci-maven.init.gradle",
                                      "\n".join(item.get("run", "") for item in steps[:i]))

    def test_full_tooling_suite_remains_a_gate(self):
        command = script("Test build and release tooling", WORKFLOW)
        self.assertIn(":build-logic:check", script("Check Java formatting", WORKFLOW))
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

    def test_required_ci_checks_every_selected_job(self):
        gate = self.jobs["required-ci"]
        self.assertEqual(gate["needs"], ["selection", "plan", "core", "build"])
        self.assertEqual(gate["if"], "always()")
        step, = gate["steps"]
        self.assertEqual(step["env"], {"JOBS": "${{ toJSON(needs) }}"})
        for core, build in [(False, False), (True, False), (False, True), (True, True)]:
            jobs = {name: {"result": "success"} for name in gate["needs"]}
            jobs["selection"]["outputs"] = {"core": str(core).lower(), "build": str(build).lower()}
            for name, selected in [("core", core), ("build", build)]:
                if not selected:
                    jobs[name]["result"] = "skipped"
            for name in gate["needs"]:
                expected = jobs[name]["result"]
                for result in ("success", "failure", "cancelled", "skipped"):
                    jobs[name]["result"] = result
                    run = subprocess.run(["bash", "-eo", "pipefail", "-c", step["run"]],
                                         env=dict(os.environ, JOBS=json.dumps(jobs)), capture_output=True)
                    self.assertEqual(run.returncode == 0, result == expected, jobs)
                jobs[name]["result"] = expected

    def test_target_jobs_start_after_selection_without_waiting_for_tooling(self):
        selection = self.jobs["selection"]
        self.assertNotIn("needs", selection)
        self.assertNotIn("Check Java formatting", str(selection["steps"]))
        self.assertNotIn("Test build and release tooling", str(selection["steps"]))
        for name in ("core", "build"):
            self.assertEqual(self.jobs[name]["needs"], "selection")
            self.assertIn("needs.selection.outputs.", self.jobs[name]["if"])
        self.assertEqual(self.jobs["build"]["strategy"]["matrix"],
                         "${{ fromJSON(needs.selection.outputs.matrix) }}")
        self.assertEqual(selection["outputs"]["tooling"],
                         "${{ steps.batch.outputs.tooling || steps.targets.outputs.tooling }}")

    def test_plan_validates_selection_and_runs_the_required_tooling_itself(self):
        self.assertNotIn("tooling", self.jobs)
        plan = self.jobs["plan"]
        self.assertEqual(plan["needs"], "selection")
        self.assertEqual(plan["if"], "${{ !cancelled() }}")
        gate = self.step("plan", "Verify selection")
        self.assertEqual(plan["steps"][0], gate)
        self.assertEqual(gate["env"], {
            "SELECTION_RESULT": "${{ needs.selection.result }}",
            "TOOLING_REQUIRED": "${{ needs.selection.outputs.tooling }}",
            "CORE": "${{ needs.selection.outputs.core }}",
            "BUILD": "${{ needs.selection.outputs.build }}",
            "MATRIX": "${{ needs.selection.outputs.matrix }}",
        })
        for step in plan["steps"][1:]:
            self.assertEqual(step["if"], "needs.selection.outputs.tooling == 'true'")
            self.assertNotIn("continue-on-error", step)
        for selection in ("success", "failure", "cancelled", "skipped"):
            for required in ("true", "false", "", "unexpected"):
                for build, core, matrix, valid in [
                    ("false", "false", '{"include":[]}', True),
                    ("false", "true", '{"include":[]}', required == "true"),
                    ("true", "false", '{"include":[{"id":"a"}]}', required == "true"),
                    ("true", "true", '{"include":[]}', False),
                    ("true", "false", "", False),
                    ("false", "", '{"include":[]}', False),
                    ("false", "false", '{}', False),
                    ("", "false", '{"include":[]}', False),
                ]:
                    with self.subTest(selection=selection, required=required, build=build, core=core, matrix=matrix):
                        result = subprocess.run(
                            ["bash", "-eo", "pipefail", "-c", gate["run"]],
                            env=dict(os.environ, SELECTION_RESULT=selection,
                                     TOOLING_REQUIRED=required, CORE=core, BUILD=build, MATRIX=matrix),
                            capture_output=True, text=True,
                        )
                        expected = selection == "success" and required in ("true", "false") and valid
                        self.assertEqual(result.returncode == 0, expected, result.stdout + result.stderr)

    def test_dev_checks_shared_tooling_once_and_keeps_child_quality_checks(self):
        dev = yaml.safe_load(WORKFLOW.with_name("dev.yml").read_text())["jobs"]
        self.assertEqual(dev["dev"]["needs"], "plan")
        for jobs, job in [(dev, "dev"), (self.jobs, "build")]:
            shared = [s["run"] for s in jobs["plan"]["steps"] if ":build-logic:check" in s.get("run", "")]
            self.assertEqual(len(shared), 1)
            self.assertIn("spotlessCheck", shared[0])
            child = next(s["run"] for s in jobs[job]["steps"] if "ciCheck" in s.get("run", ""))
            if job == "dev":
                self.assertEqual(child.split(" -x ")[1:], [":spotlessCheck", ":build-logic:test"])
            else:
                self.assertNotIn(" -x ", child)

    def test_stack_limits_parallel_workers_per_layer_without_cancelling_other_prs(self):
        schedule = self.step("selection", "Schedule target builds")
        self.assertEqual(schedule["env"]["PARALLELISM"],
                         "${{ github.event.pull_request.stack.size > 3 && github.event.pull_request.base.ref != 'main' && 2 || 6 }}")
        self.assertEqual(self.jobs["selection"]["outputs"]["parallelism"], "${{ steps.schedule.outputs.parallelism }}")
        self.assertEqual(self.jobs["build"]["strategy"]["max-parallel"],
                         "${{ fromJSON(needs.selection.outputs.parallelism) }}")
        self.assertEqual(self.jobs["core"]["strategy"]["max-parallel"],
                         "${{ github.event.pull_request.stack.size > 3 && github.event.pull_request.base.ref != 'main' && 1 || 4 }}")

    def test_schedule_starts_long_forge_builds_early_without_changing_owner_rows(self):
        schedule = self.step("selection", "Schedule target builds")
        self.assertEqual(self.jobs["selection"]["outputs"]["matrix"], "${{ steps.schedule.outputs.matrix }}")
        fabric = [{"id": str(i), "runtimeTargets": ["one", "two"], "buildProfile": "fabric-modern"}
                  for i in range(8)]
        forge = [{"id": str(i), "buildProfile": "forge-modern"} for i in range(8, 14)]
        for limit, rows, expected in [
                (6, [], []), (6, fabric[:4] + forge[:1], fabric[:4] + forge[:1]),
                (6, fabric + forge[:1], forge[:1] + fabric),
                (2, fabric + forge[:1], fabric + forge[:1]),
                (6, fabric + forge, fabric + forge)]:
            with self.subTest(limit=limit, owners=len(rows)), tempfile.TemporaryDirectory() as directory:
                output = Path(directory, "outputs")
                subprocess.run(["bash", "-euc", schedule["run"]], check=True, cwd=directory,
                               env=dict(os.environ, GITHUB_OUTPUT=str(output), PARALLELISM=str(limit),
                                        MATRIX=json.dumps({"include": rows})))
                values = dict(line.split("=", 1) for line in output.read_text().splitlines())
                self.assertEqual(values["parallelism"], str(limit))
                self.assertEqual(json.dumps(json.loads(values["matrix"])), json.dumps({"include": expected}))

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

    def test_push_reuses_the_read_only_build_for_graph_generation(self):
        build = self.jobs["build"]
        self.assertNotIn("permissions", build)
        generate = self.step("build", "Generate target dependency graph")
        self.assertEqual(generate["if"], "github.event_name == 'push'")
        self.assertEqual(generate["with"]["dependency-graph"], "generate-and-upload")
        self.assertIn("-Ptarget=${{ matrix.id }}", generate["with"]["additional-arguments"])
        self.assertIn("forge-classic", generate["with"]["build-root-directory"])
        self.assertIn("JAVA_HOME_21_X64", generate["env"]["JAVA_HOME"])
        setup, = [step for step in build["steps"]
                  if step.get("uses", "").startswith("gradle/actions/setup-gradle@")]
        self.assertEqual(setup["if"], "github.event_name != 'push'")
        submit = self.jobs["dependency-submission"]
        self.assertEqual(submit["needs"], ["selection", "build"])
        self.assertIn("github.event_name == 'push'", submit["if"])
        # A failed Gradle invocation can still upload an incomplete graph.
        self.assertIn("needs.build.result == 'success'", submit["if"])
        self.assertNotIn("strategy", submit)
        self.assertEqual(submit["permissions"], {"contents": "write"})
        uses = [step for step in submit["steps"] if "uses" in step]
        self.assertEqual([step["uses"] for step in uses], [generate["uses"]])
        self.assertEqual(uses[0]["with"]["dependency-graph"], "download-and-submit")
        self.assertTrue(uses[0]["with"]["cache-disabled"])

    def test_existing_graph_identity_is_preserved_and_missing_graphs_fail(self):
        matrix = {"id": "26.3-forge", "minecraft": "26.3", "loader": "forge", "java": 25,
                  "renderer": "renderpearl", "buildProfile": "forge-modern", "runtimeTargets": ["26.3-forge"]}
        expected = "java_ci_with_gradle-dependency-submission-263-forge-263-forge-25-renderpearl-forge-modern-263-forge"
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory, "env")
            env = dict(os.environ, GITHUB_WORKFLOW="Java CI with Gradle", GITHUB_ENV=str(output),
                       TARGET=json.dumps(matrix), GITHUB_SHA="a" * 40, GITHUB_REF="refs/heads/main")
            subprocess.run(["bash", "-euc", script("Preserve dependency graph identity", WORKFLOW)],
                           cwd=directory, env=env, check=True)
            self.assertEqual(output.read_text().strip(), "GITHUB_DEPENDENCY_GRAPH_JOB_CORRELATOR=" + expected)
            graphs = Path(directory, "dependency-graph-reports")
            graphs.mkdir()
            snapshot = {"sha": env["GITHUB_SHA"], "ref": env["GITHUB_REF"], "job": {"correlator": expected},
                        "manifests": {"build.gradle": {}}}

            def valid(count=1):
                return subprocess.run(["bash", "-euc", script("Check submitted graph coverage", WORKFLOW)],
                                      cwd=directory, env=dict(env, MATRIX=json.dumps({"include": [matrix] * count})),
                                      capture_output=True).returncode == 0

            self.assertFalse(valid())
            graph = graphs / "one.json"
            graph.write_text(json.dumps(snapshot))
            self.assertTrue(valid())
            self.assertFalse(valid(2))
            (graphs / "two.json").write_text(json.dumps(snapshot))
            self.assertFalse(valid(2))
            graph.write_text(json.dumps(dict(snapshot, sha="b" * 40, job={"correlator": "other"})))
            self.assertFalse(valid(2))

    def test_dependency_graph_excludes_minecraft_origins(self):
        workflow = WORKFLOW.read_text().split(
            "- name: Generate target dependency graph", 1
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

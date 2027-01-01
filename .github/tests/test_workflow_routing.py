"""Check that hosted workflows invoke the native Gradle entry points."""

import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import yaml

from workflow_support import ROOT, script


WORKFLOWS = ROOT / ".github/workflows"


class WorkflowRoutingTest(unittest.TestCase):
    def test_ci_and_dev_use_native_target_tasks(self):
        ci = WORKFLOWS / "gradle.yml"
        dev = WORKFLOWS / "dev.yml"
        self.assertIn("selectChecks", script("Select catalog targets", ci))
        self.assertIn("ciCheck", script("Compile and check target packages", ci))
        self.assertIn("targetMatrix", script("Select catalog targets", dev))
        build = script("Check and build development jars", dev)
        self.assertIn("ciCheck", build)
        self.assertIn(" dev", build)
        self.assertIn("matrix.buildProfile == 'fabric-upstream'", dev.read_text())
        self.assertIn("build/libs/*-dev-*.jar", dev.read_text())
        self.assertNotIn("scripts/build_targets.py", ci.read_text() + dev.read_text())

    def test_dev_checks_and_builds_in_one_cached_root_invocation(self):
        command = script("Check and build development jars", WORKFLOWS / "dev.yml")
        with tempfile.TemporaryDirectory() as directory:
            gradlew = Path(directory) / "gradlew"
            gradlew.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
            gradlew.chmod(0o755)
            result = subprocess.run(
                ["bash", "-e", "-c", command], cwd=directory,
                env=dict(os.environ, TARGET_ID="26.3-fabric"),
                capture_output=True, text=True, check=True,
            )
            self.assertEqual(result.stdout.splitlines(), [
                "--no-daemon", "--build-cache", "-Ptarget=26.3-fabric", "ciCheck", "dev",
                "-x", ":spotlessCheck", "-x", ":build-logic:test",
            ])

    def test_dev_selects_only_supported_owners_for_each_product(self):
        dev = WORKFLOWS / "dev.yml"
        command = script("Select catalog targets", dev)
        rows = [
            {"id": profile, "buildProfile": profile, "implemented": True}
            for profile in ("fabric-modern", "fabric-upstream", "forge-modern",
                            "neoforge-modern", "fabric-classic")
        ]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "targets.json").write_text(json.dumps({"targets": rows}))
            (root / "build").mkdir()
            (root / "build/dev-matrix.json").write_text(json.dumps({"include": rows}))
            gradlew = root / "gradlew"
            gradlew.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
            gradlew.chmod(0o755)
            output = root / "output"

            def select(product, targets=""):
                output.write_text("")
                return subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", command], cwd=root,
                    env=dict(os.environ, PRODUCT=product, TARGETS=targets, GITHUB_OUTPUT=str(output)),
                    capture_output=True, text=True,
                )

            for product, third in [("cbbg", "forge-modern"), ("lib", "neoforge-modern")]:
                result = select(product)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                matrix = json.loads(output.read_text().removeprefix("matrix="))
                self.assertEqual([m["id"] for m in matrix["include"]],
                                 ["fabric-modern", "fabric-upstream", third])
                if product == "lib":
                    self.assertIn("-PrequireImplemented=true", result.stdout)
                    self.assertIn("-Ptargets=", result.stdout)
            result = select("lib", ",".join(t["id"] for t in rows))
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("::error::", result.stdout)
            self.assertEqual(output.read_text(), "")

    def test_dev_reuses_gradle_after_target_validation(self):
        dev = WORKFLOWS / "dev.yml"
        steps = yaml.safe_load(dev.read_text())["jobs"]["plan"]["steps"]
        calls = [s["run"] for s in steps if "./gradlew" in s.get("run", "")]
        self.assertEqual(len(calls), 2)
        self.assertIn("targetMatrix", calls[0])
        self.assertIn("spotlessCheck :build-logic:check", calls[1])
        for command in calls:
            self.assertIn("./gradlew --daemon", command)

    def test_dev_routes_standalone_libraries_separately_from_mods(self):
        workflow = yaml.safe_load((WORKFLOWS / "dev.yml").read_text())
        product = workflow[True]["workflow_dispatch"]["inputs"]["product"]
        self.assertEqual(product["default"], "cbbg")
        self.assertEqual(product["options"], ["cbbg", "lib"])
        steps = workflow["jobs"]["dev"]["steps"]
        builds = {s["if"]: s for s in steps if "./gradlew" in s.get("run", "")}
        self.assertIn("ciCheck dev", builds["inputs.product == 'cbbg'"]["run"])
        lib = builds["inputs.product == 'lib'"]
        self.assertIn('"-Ptarget=$TARGET_ID" libraryDev', lib["run"])
        self.assertIn("build-config/neoforge-modern", lib["env"]["BUILD_PROJECT"])
        self.assertIn("libraries/fabric", lib["env"]["BUILD_PROJECT"])
        upload = next(s["with"] for s in steps if s.get("uses", "").startswith("actions/upload-artifact@"))
        self.assertIn("dev-lib", upload["name"])
        self.assertIn("build/libraries/{0}/dev/*.jar", upload["path"])
        self.assertEqual(upload["if-no-files-found"], "error")

    def test_release_initializes_gradle_cache_once_before_validation(self):
        release = yaml.safe_load((WORKFLOWS / "release.yml").read_text())
        steps = release["jobs"]["plan"]["steps"]
        setups = [(index, step) for index, step in enumerate(steps)
                  if step.get("uses", "").startswith("gradle/actions/setup-gradle@")]
        self.assertEqual(len(setups), 1)
        setup_index, setup = setups[0]
        validation_index = next(index for index, step in enumerate(steps)
                                if step.get("name") == "Validate release selection")
        self.assertLess(setup_index, validation_index)
        self.assertEqual(setup["with"], {"cache-read-only": False, "cache-cleanup": "on-success",
                                         "gradle-home-cache-strict-match": True})
        self.assertEqual(steps[validation_index]["run"].count("./gradlew --daemon"), 2)
        versions = [s["with"]["java-version"] for s in steps if s.get("uses", "").startswith("actions/setup-java@")]
        self.assertEqual(versions, ["25"])

    def test_release_tests_tooling_alongside_owners_before_assembly(self):
        jobs = yaml.safe_load((WORKFLOWS / "release.yml").read_text())["jobs"]
        self.assertEqual(jobs["tooling"]["needs"], "plan")
        self.assertEqual(jobs["owner"]["needs"], "plan")
        self.assertEqual(jobs["candidate"]["needs"], ["plan", "tooling", "owner"])
        self.assertNotIn("if", jobs["candidate"])
        tooling = jobs["tooling"]["steps"]
        self.assertEqual(tooling[0]["with"]["ref"], "${{ github.sha }}")
        self.assertFalse(tooling[0]["with"]["persist-credentials"])
        self.assertIn("8.0.512+9", str(tooling))
        checks = [step["run"] for job in jobs.values() for step in job["steps"]
                  if "--build-cache :build-logic:test" in step.get("run", "")]
        self.assertEqual(checks, [tooling[-1]["run"]])
        self.assertIn("unittest discover -s scripts/tests", checks[0])
        self.assertIn("unittest discover -s .github/tests", checks[0])

    def test_dependency_submission_uses_java_25_build_jvm(self):
        job = (WORKFLOWS / "gradle.yml").read_text().split("  build:", 1)[1]
        before, _ = job.split("- name: Generate target dependency graph", 1)
        self.assertIn("java-version: '8.0.512+9'", before)
        self.assertIn("java-version: ${{ matrix.java }}", before)
        self.assertIn("java-version: '25'", before)

    def test_release_keeps_draft_attestation_and_native_bundle(self):
        release = WORKFLOWS / "release.yml"
        text = release.read_text()
        self.assertIn("-PrequireImplemented=true", script("Validate release selection", release))
        self.assertIn("bundleCandidate", script("Bundle candidate", release))
        self.assertIn("packageReleaseEvidence", script("Verify candidate provenance", release))
        workflow = yaml.safe_load(text)
        steps = workflow["jobs"]["attest"]["steps"]
        attestation = next(step for step in steps if step.get("name") == "Attest candidate files")
        self.assertRegex(attestation["uses"], r"^actions/attest-build-provenance@\S+$")
        self.assertEqual(attestation["id"], "provenance")
        self.assertEqual(attestation["with"]["subject-path"], "build/release-candidate/*")
        jobs = workflow["jobs"]
        self.assertEqual(workflow["permissions"], {"contents": "read"})
        self.assertEqual(jobs["owner"]["strategy"]["max-parallel"], 4)
        self.assertEqual(jobs["owner"]["strategy"]["matrix"], "${{ fromJSON(needs.plan.outputs.matrix) }}")
        for key in ("owner", "plan", "tooling"):
            self.assertNotIn("permissions", jobs[key])
        self.assertEqual(jobs["candidate"]["permissions"], {"actions": "read", "contents": "read"})
        self.assertEqual(jobs["attest"]["permissions"], {"contents": "read", "id-token": "write",
                                                         "attestations": "write"})
        self.assertEqual(jobs["verify"]["permissions"], {"contents": "read", "attestations": "read"})
        self.assertEqual(jobs["draft"]["permissions"], {"contents": "write"})
        self.assertEqual(jobs["attest"]["needs"], "candidate")
        self.assertEqual(jobs["verify"]["needs"], ["candidate", "attest"])
        self.assertEqual(jobs["draft"]["needs"], ["plan", "verify"])
        for job in ("attest", "draft"):
            for step in jobs[job]["steps"]:
                self.assertNotIn("checkout", step.get("uses", ""))
                self.assertNotIn("gradle", step.get("uses", "") + step.get("run", ""))
        for job in ("attest", "verify", "draft"):
            downloads = [s["with"] for s in jobs[job]["steps"] if "download-artifact@" in s.get("uses", "")]
            self.assertEqual(len(downloads), 2 if job == "verify" else 1)
            for download in downloads:
                self.assertIn("needs.", download["artifact-ids"])
                self.assertIn("|| 'missing'", download["artifact-ids"])
                self.assertEqual(download["digest-mismatch"], "error")
        build = next(step for step in jobs["owner"]["steps"] if step.get("name") == "Build candidate owner")
        self.assertEqual(build["env"]["ORG_GRADLE_PROJECT_stageCandidate"], "true")
        upload = next(step for step in jobs["owner"]["steps"] if "upload-artifact@" in step.get("uses", ""))
        self.assertEqual(upload["with"]["path"], "build/release-owner/")
        self.assertEqual(upload["with"]["if-no-files-found"], "error")
        self.assertTrue(upload["with"]["overwrite"])
        verification = next(step for step in jobs["verify"]["steps"] if step.get("name") == "Verify candidate provenance")
        self.assertEqual(verification["env"]["PROVENANCE_BUNDLE"],
                         "build/provenance.jsonl")
        self.assertIn("gh release create", script("Create draft release", release))
        self.assertIn("--draft", script("Create draft release", release))

    def test_codeql_batches_builds_before_one_java_upload_job(self):
        workflow = yaml.safe_load((WORKFLOWS / "codeql.yml").read_text())
        jobs = workflow["jobs"]
        self.assertEqual(set(jobs), {"changes", "java-batches", "analyze-targets", "analyze"})
        self.assertNotIn("codeqlBatchLimit", script("Plan all Java batches", WORKFLOWS / "codeql.yml"))
        java = jobs["analyze-targets"]
        self.assertEqual(java["needs"], ["changes", "java-batches"])
        self.assertEqual(java["if"], "${{ !cancelled() && needs.changes.outputs.java != 'false' }}")
        collect = next(step for step in java["steps"] if step.get("name") == "Collect Java reports")
        self.assertEqual(collect["env"]["SCAN_RESULT"], "${{ needs.java-batches.result }}")
        self.assertNotIn("strategy", java)
        batches = jobs["java-batches"]
        self.assertNotIn("security-events", batches.get("permissions", {}))
        self.assertFalse(batches["strategy"]["fail-fast"])
        self.assertEqual(batches["strategy"]["max-parallel"],
                         "${{ github.event.pull_request.stack.size > 3 && github.event.pull_request.base.ref != 'main' && 2 || 4 }}")
        self.assertEqual(batches["strategy"]["matrix"],
                         {"batch": "${{ fromJSON(needs.changes.outputs.batches).*.batch }}"})
        self.assertEqual(collect["env"]["BATCHES"], "${{ needs.changes.outputs.batches }}")
        steps = batches["steps"]
        setup = next(step for step in steps if step.get("id") == "codeql")
        self.assertEqual(setup["name"], "Install CodeQL CLI")
        self.assertNotIn("uses", setup)
        self.assertRegex(setup["env"]["CODEQL_BUNDLE_VERSION"], r"^\d+\.\d+\.\d+$")
        self.assertRegex(setup["env"]["CODEQL_BUNDLE_SHA256"], r"^[0-9a-f]{64}$")
        install = setup["run"]
        self.assertIn('gh release download "codeql-bundle-v$CODEQL_BUNDLE_VERSION"', install)
        self.assertIn("--repo github/codeql-action", install)
        self.assertLess(install.index("sha256sum --check"), install.index("tar --zstd"))
        self.assertIn('"$install_dir/codeql/codeql" version', install)
        self.assertIn('printf \'codeql-path=%s\\n\'', install)
        self.assertIn('>> "$GITHUB_OUTPUT"', install)
        build = script("Analyze Java artifact builds", WORKFLOWS / "codeql.yml")
        self.assertIn("codeqlScan", build)
        self.assertIn('"-PcodeqlExecutable=$CODEQL_EXECUTABLE"', build)
        self.assertIn("-PcodeqlLegacyTarget=26.2-fabric", build)
        upload = next(step for step in java["steps"] if step.get("name") == "Upload Java analyses")
        self.assertEqual(upload["with"]["sarif_file"], ".gradle/codeql-results/sarif")
        self.assertNotIn("category", upload["with"])
        self.assertNotIn("if", upload)
        self.assertEqual(jobs["analyze"]["strategy"]["matrix"]["language"], ["actions", "python"])

    def test_codeql_splits_single_run_reports_without_losing_categories(self):
        workflow = yaml.safe_load((WORKFLOWS / "codeql.yml").read_text())
        steps = workflow["jobs"]["analyze-targets"]["steps"]
        uploads = [step for step in steps if step.get("uses") == "github/codeql-action/upload-sarif@v4"]
        self.assertEqual(len(uploads), 2)
        self.assertEqual(uploads[1]["if"], "steps.java_reports.outputs.extra == 'true'")
        for upload in uploads:
            self.assertTrue(upload["with"]["wait-for-processing"])
            self.assertNotIn("category", upload["with"])

        batch = next(step for step in steps if step.get("id") == "java_reports")
        for count in (0, 1, 20, 21, 31, 33, 40, 41):
            with self.subTest(count=count), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                first, second = [root / upload["with"]["sarif_file"] for upload in uploads]
                first.mkdir(parents=True)
                output = root / "outputs"
                output.touch()
                reports = {f"{i}.sarif": f"target-{i}" for i in range(count)}
                for name, content in reports.items():
                    (first / name).write_text(content)

                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", batch["run"]], cwd=root,
                    env={**os.environ, "GITHUB_OUTPUT": str(output)},
                    capture_output=True, text=True, check=False,
                )
                if count == 0 or count > 40:
                    self.assertNotEqual(result.returncode, 0)
                    self.assertFalse(second.exists())
                    continue
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(output.read_text().strip(), "extra=true" if count > 20 else "")
                self.assertEqual(second.exists(), count > 20)
                files = []
                for folder in (first, second):
                    chunk = list(folder.glob("*.sarif"))
                    self.assertLessEqual(len(chunk), 20)
                    files.extend(chunk)
                self.assertEqual(len(files), count)
                self.assertEqual({file.name: file.read_text() for file in files}, reports)

    def test_codeql_restores_gradle_dependencies_before_analysis(self):
        workflow = yaml.safe_load((WORKFLOWS / "codeql.yml").read_text())
        steps = workflow["jobs"]["java-batches"]["steps"]
        cache_index = next(
            i for i, step in enumerate(steps)
            if step.get("uses", "").startswith("gradle/actions/setup-gradle@")
        )
        build_index = next(
            i for i, step in enumerate(steps)
            if step.get("name") == "Analyze Java artifact builds"
        )
        self.assertLess(cache_index, build_index)
        cache = steps[cache_index]
        self.assertEqual(cache["name"], "Cache Gradle dependencies")
        self.assertEqual(cache["with"]["cache-read-only"],
                         "${{ github.event_name != 'push' || github.ref != 'refs/heads/main' }}")
        self.assertFalse(cache.get("with", {}).get("cache-disabled", False))

    def test_codeql_passes_cli_path_to_gradle(self):
        scan_script = script("Analyze Java artifact builds", WORKFLOWS / "codeql.yml")
        with tempfile.TemporaryDirectory() as directory:
            gradlew = Path(directory) / "gradlew"
            gradlew.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
            gradlew.chmod(0o755)
            result = subprocess.run(
                ["bash", "-e", "-c", scan_script], cwd=directory,
                env={**os.environ, "CODEQL_EXECUTABLE": "/local/codeql with spaces",
                     "BATCH": "3"},
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.splitlines(), [
                "--no-daemon", "--max-workers=4", "codeqlScan", "-PcodeqlParallel=true", "-PcodeqlExecutable=/local/codeql with spaces",
                "-PcodeqlLegacyTarget=26.2-fabric", "-PcodeqlBatch=3",
            ])

    def test_codeql_checks_all_expected_sarif_files_before_upload(self):
        command = script("Collect Java reports", WORKFLOWS / "codeql.yml")
        batches = [{"batch": 1, "targets": "26.2-fabric,26.3-fabric"}, {"batch": 2, "targets": "26.3-forge"}]
        for status, missing in (("success", ""), ("success", "26.2-fabric-target"),
                                ("success", "26.3-forge"), ("success", "wrong-category"),
                                ("success", "extra"), ("success", "extra-run"), ("success", "swapped"),
                                ("success", "invalid-target"),
                                ("failure", ""), ("cancelled", ""), ("skipped", "")):
            with self.subTest(status=status, missing=missing), tempfile.TemporaryDirectory() as directory:
                cli = Path(directory) / "gh"
                cli.write_text("""#!/bin/bash
set -eu
[[ $1 == run && $2 == download && $3 == 1234 ]]
while (( $# )); do
    case "$1" in
        --name) name="$2"; shift ;;
        --dir) out="$2"; shift ;;
    esac
    shift
done
mkdir -p "$out"
case "$name" in
    codeql-java-1) ids='26.2-fabric 26.2-fabric-target 26.3-fabric' ;;
    codeql-java-2) ids='26.3-forge' ;;
    *) exit 5 ;;
esac
for id in $ids; do
    [[ "$id" != "$MISSING" ]] || continue
    category="/language:java-kotlin/target:${id%-target}/"
    if [[ "$id" == 26.2-fabric ]]; then category="/language:java-kotlin/"; fi
    if [[ "$MISSING" == wrong-category ]]; then category="/wrong/"; fi
    if [[ "$MISSING" == swapped && "$id" == 26.3-fabric ]]; then continue; fi
    jq -n --arg category "$category" --arg error "$MISSING" \
        '{version:"2.1.0",runs:[range(if $error == "extra-run" then 2 else 1 end) | {automationDetails:{id:$category}}]}' > "$out/$id.sarif"
done
if [[ "$MISSING" == extra ]]; then touch "$out/unexpected.txt"; fi
if [[ "$MISSING" == swapped && "$name" == codeql-java-2 ]]; then
    echo '{"version":"2.1.0","runs":[{"automationDetails":{"id":"/language:java-kotlin/target:26.3-fabric/"}}]}' > "$out/26.3-fabric.sarif"
fi
""")
                cli.chmod(0o755)
                plan = json.dumps(batches)
                if missing == "invalid-target":
                    plan = plan.replace("26.3-forge", "invalid/target,26.3-forge")
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", command], cwd=directory, capture_output=True,
                    env=dict(os.environ, PATH=directory + os.pathsep + os.environ["PATH"],
                             GITHUB_RUN_ID="1234", GITHUB_REPOSITORY="owner/repo", RUNNER_TEMP=directory,
                             BATCHES=plan, MISSING=missing, SCAN_RESULT=status), text=True, check=False,
                )
                self.assertEqual(result.returncode == 0, status == "success" and not missing, result.stderr)
                if status != "success":
                    self.assertFalse((Path(directory) / ".gradle").exists())

    def test_publication_never_builds_artifact_and_retains_retry_gate(self):
        publish = WORKFLOWS / "publish.yml"
        text = publish.read_text()
        self.assertIn("preparePublication", script("Prepare publication", publish))
        modrinth = script("Validate or publish to Modrinth", publish)
        self.assertIn("planModrinthUpload", modrinth)
        self.assertIn("-PlegacyAssets=", modrinth)
        self.assertIn("-Pcandidate=", modrinth)
        self.assertIn("recordCurseForgeUpload", script("Save CurseForge upload record", publish))
        self.assertNotIn("candidateBuildOutputs", text)
        self.assertNotIn("bundleCandidate", text)
        self.assertIn("github.run_attempt != '1'", text)


if __name__ == "__main__":
    unittest.main()

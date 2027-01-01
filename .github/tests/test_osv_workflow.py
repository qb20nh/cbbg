"""Exercise dependency inventory and scan-result gates without network access."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import warnings
import zipfile

import yaml

from workflow_support import ROOT, script


WORKFLOW = ROOT / ".github/workflows/osv-worker.yml"


class OsvWorkflowTest(unittest.TestCase):
    def test_loader_cache_is_separate_and_saved_only_after_a_clean_main_push_miss(self):
        steps = yaml.safe_load(WORKFLOW.read_text())["jobs"]["osv-scan"]["steps"]
        setup = next(s for s in steps if s.get("uses", "").startswith("gradle/actions/setup-gradle@"))
        restore = next(s for s in steps if s.get("id") == "loaders")
        save = next(s for s in steps if s.get("uses", "").startswith("actions/cache/save@"))
        pin = "55cc8345863c7cc4c66a329aec7e433d2d1c52a9"
        self.assertEqual(restore["uses"], "actions/cache/restore@" + pin)
        self.assertEqual(save["uses"], "actions/cache/save@" + pin)
        loaders = ["caches/fabric-loom", "caches/forge_gradle",
                   "caches/minecraftforge/forgegradle/mavenizer/caches", "caches/neoformruntime"]
        self.assertEqual(setup["with"]["gradle-home-cache-excludes"].splitlines(), loaders)
        self.assertTrue(setup["with"]["gradle-home-cache-strict-match"])
        self.assertEqual(restore["with"]["path"], "~/.cache/cbbg-osv")
        self.assertEqual(restore["with"]["path"], save["with"]["path"])
        self.assertNotIn("restore-keys", restore["with"])
        suffix = "-${{ runner.os }}-${{ runner.arch }}-${{ steps.loader_inputs.outputs.digest }}"
        self.assertEqual(restore["with"]["key"], "osv-loaders-v3" + suffix)
        legacy = next(s for s in steps if s.get("id") == "legacy_loaders")
        self.assertEqual(legacy["uses"], restore["uses"])
        self.assertEqual(legacy["if"], "env.COMPARE != 'true' && steps.loaders.outputs.cache-hit != 'true'")
        self.assertEqual(legacy["with"]["key"], "osv-loaders-v2" + suffix)
        self.assertNotIn("restore-keys", legacy["with"])
        self.assertEqual(legacy["with"]["path"].splitlines(), ["~/.gradle/" + p for p in loaders if "mavenizer" not in p])
        split = next(s for s in steps if s.get("run") == "python3 current/.github/scripts/osv_cache.py restore")
        self.assertEqual(split["if"], "env.COMPARE != 'true' && steps.loaders.outputs.cache-hit == 'true'")
        self.assertEqual(save["with"]["key"], "${{ steps.loaders.outputs.cache-primary-key }}")
        resolve = next(s for s in steps if s.get("name") == "Resolve Gradle dependencies")
        stop = next(s for s in steps if s.get("id") == "stop_loaders")
        self.assertLess(steps.index(setup), steps.index(restore))
        self.assertLess(steps.index(restore), steps.index(split))
        self.assertLess(steps.index(split), steps.index(resolve))
        self.assertLess(steps.index(restore), steps.index(legacy))
        self.assertLess(steps.index(legacy), steps.index(resolve))
        self.assertEqual(resolve["if"], "env.COMPARE != 'true'")
        report = next(s for s in steps if s.get("name") == "Report vulnerabilities")
        self.assertLess(steps.index(report), steps.index(stop))
        self.assertEqual(steps[-2:], [stop, save])
        self.assertEqual(stop["run"].splitlines(), ["current/gradlew --stop",
                                                    "python3 current/.github/scripts/osv_cache.py stage"])
        self.assertEqual(stop["if"], "success() && github.event_name == 'push' && github.ref == 'refs/heads/main' && "
                         "steps.loaders.outputs.cache-hit != 'true' && steps.loaders.outputs.cache-primary-key != ''")
        self.assertEqual(save["if"], "steps.stop_loaders.outcome == 'success'")

    def test_loader_key_tracks_toolchains_and_selected_owners_without_commit_churn(self):
        command = script("Fingerprint loader inputs", WORKFLOW)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            current = root / "current"
            for path in ["gradle.properties", "gradle/wrapper/gradle-wrapper.properties",
                         "build-config/forge-classic/gradle/wrapper/gradle-wrapper.properties",
                         "build-config/fabric-upstream/gradle.properties",
                         *[f"build-config/{profile}/build.gradle" for profile in
                           ("fabric-classic", "fabric-modern", "forge-classic", "forge-modern", "neoforge-modern")]]:
                (current / path).parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(ROOT / path, current / path)
            catalog = json.loads((ROOT / "targets.json").read_text())
            output = root / "output"

            def digest():
                output.write_text("")
                (current / "targets.json").write_text(json.dumps(catalog))
                subprocess.run(["bash", "-ec", command], cwd=root, check=True,
                               env=dict(os.environ, GITHUB_OUTPUT=str(output)))
                self.assertRegex(output.read_text(), r"^digest=[a-f0-9]{64}\n$")
                return output.read_text()

            baseline = digest()
            catalog["targets"].append({"id": "unused", "buildProfile": "fabric-modern"})
            catalog["ciTargets"].reverse()
            modern = next(t for t in catalog["targets"] if t["id"] == "26.3-forge")
            modern["dependencies"]["forge"] = "changed"
            build = current / "build-config/forge-classic/build.gradle"
            build.write_text(build.read_text() + "\n// unrelated task change\n")
            self.assertEqual(digest(), baseline)
            owner = next(t for t in catalog["targets"] if t["id"] == "1.20.1-forge")
            owner["minecraft"] = "1.20.2"
            self.assertNotEqual(digest(), baseline)
            owner["minecraft"] = "1.20.1"
            owner["dependencies"]["forge"] = "changed"
            upgraded = digest()
            self.assertNotEqual(upgraded, baseline)
            build.write_text(build.read_text().replace("net.minecraftforge.gradle", "net.minecraftforge.updated"))
            self.assertNotEqual(digest(), upgraded)

    def run_gate(self, results, compare=False):
        with tempfile.TemporaryDirectory() as directory:
            for name, value in results.items():
                Path(directory, name).write_text(json.dumps(value))
            return subprocess.run(
                ["bash", "-c", script("Require completed scans", WORKFLOW)],
                cwd=directory,
                env={**os.environ, "COMPARE": str(compare).lower()},
                capture_output=True,
                text=True,
                check=False,
            )

    def test_missing_current_results_fail(self):
        result = self.run_gate({})
        self.assertNotEqual(0, result.returncode)
        self.assertIn('::error::', result.stdout)
        self.assertIn('new-results.json', result.stdout)
        self.assertIn('Scan proposed dependencies', result.stdout)

    def test_missing_base_results_fail(self):
        result = self.run_gate({"new-results.json": {"results": []}}, compare=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn('old-results.json', result.stdout)
        self.assertIn('Scan base dependencies', result.stdout)

    def test_invalid_result_schema_fails(self):
        result = self.run_gate({"new-results.json": {}})
        self.assertNotEqual(0, result.returncode)
        self.assertIn('results array', result.stdout)

    def test_completed_clean_scans_pass(self):
        results = {name: {"results": []} for name in ("new-results.json", "old-results.json")}
        self.assertEqual(0, self.run_gate(results, compare=True).returncode)

    def generate(self, bom, fail_build=False, build_profile='fabric-modern',
                 upstream=None, extra_target=None, parallel=False, worker_failure=""):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            current = root / "current"
            current.mkdir()
            (current / "settings.gradle").touch()
            classic = build_profile == "forge-classic"
            target = "1.20.1-forge" if classic else "26.3-fabric"
            profile = current / "build-config" / (build_profile if "/" not in build_profile else "fabric-modern")
            profile.mkdir(parents=True)
            (profile / "settings.gradle").touch()
            if upstream is not None:
                (profile / "gradle.properties").write_text("upstreamTarget=" + upstream + "\n")
            publishing = current / "build-config/publishing"
            publishing.mkdir()
            (publishing / "settings.gradle").touch()
            catalog = {
                "ciTargets": [target, extra_target] if extra_target else [target],
                "targets": [{"id": target, "buildProfile": build_profile}],
            }
            if parallel:
                forge = current / "build-config/forge-modern"
                forge.mkdir()
                (forge / "settings.gradle").touch()
                catalog["ciTargets"].append("26.3-forge")
                catalog["targets"].append({"id": "26.3-forge", "buildProfile": "forge-modern"})
            (current / "targets.json").write_text(json.dumps(catalog))
            wrapper = current / "gradlew"
            wrapper.write_text(
                "#!/usr/bin/env python3\n"
                "import os, pathlib, sys\n"
                "if sys.argv[1:] == ['--stop']:\n"
                "    print('stop', pathlib.Path(sys.argv[0]).parent.name)\n"
                "    sys.exit(0)\n"
                "owner = pathlib.Path(sys.argv[0]).parent.name\n"
                "expected = '--no-daemon' if owner == 'forge-classic' else '--daemon'\n"
                "assert [a for a in sys.argv if a in ('--daemon', '--no-daemon')] == [expected]\n"
                "if owner == 'forge-classic': assert os.environ['JAVA_HOME'] == os.environ['JAVA_HOME_21_X64']\n"
                "print('resolve', owner)\n"
                "if os.environ['FAIL_BUILD'] == 'true': sys.exit(42)\n"
                "directory = pathlib.Path(sys.argv[sys.argv.index('-p') + 1])\n"
                "assert (directory / 'settings.gradle').is_file()\n"
                "if directory.name == 'fabric-upstream': print('upstream', next((a for a in sys.argv if a.startswith('-Ptarget=')), 'default'))\n"
                "output = next(a.split('=', 1)[1] for a in sys.argv if a.startswith('-PsecuritySbom='))\n"
                "out = pathlib.Path(output)\n"
                "if os.environ['PARALLEL'] and out.name != 'build-config-publishing.cdx.json':\n"
                "    import time\n"
                "    # Rendezvous at the first task in each isolated checkout.\n"
                "    marker = pathlib.Path(sys.argv[0]).parent / 'active'\n"
                "    marker.touch(exist_ok=False)\n"
                "    (out.parent / (out.name + '.ready')).touch()\n"
                "    deadline = time.monotonic() + 3\n"
                "    while len(list(out.parent.glob('*.ready'))) < 3:\n"
                "        assert time.monotonic() < deadline, 'inventories did not overlap'\n"
                "        time.sleep(0.02)\n"
                "if out.name == '26.3-forge.cdx.json' and os.environ['WORKER_FAILURE']:\n"
                "    sys.exit(42 if os.environ['WORKER_FAILURE'] == 'fail' else 0)\n"
                "out.write_text(os.environ['TEST_SBOM'])\n"
            )
            wrapper.chmod(0o755)
            if classic:
                shutil.copy2(wrapper, profile / "gradlew")
            output = root / "outputs"
            result = subprocess.run(
                ["bash", "-c", script("Resolve Gradle dependencies", WORKFLOW)],
                cwd=directory,
                env={**os.environ, "GITHUB_WORKSPACE": directory, "GITHUB_OUTPUT": str(output),
                     "JAVA_HOME": "/jdk25", "JAVA_HOME_21_X64": "/jdk21",
                     "RUNNER_TEMP": directory, "PARALLEL": "1" if parallel else "",
                     "WORKER_FAILURE": worker_failure,
                     "TEST_SBOM": json.dumps(bom), "FAIL_BUILD": str(fail_build).lower()},
                capture_output=True,
                text=True,
                check=False,
            )
            if result.returncode:
                return result, ""
            return result, self.collect(root)

    def test_concurrent_resolutions_have_isolated_projects_and_all_scanner_inputs(self):
        bom = {"bomFormat": "CycloneDX", "components": [{"purl": "pkg:maven/example/library@1.0"}]}
        result, output = self.generate(bom, parallel=True)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertCountEqual([line for line in output.splitlines() if line.startswith("--sbom=")],
                              [f"--sbom=.osv/current/{name}.cdx.json" for name in
                               ("root", "build-config-publishing", "26.3-fabric", "26.3-forge")])

    def test_failed_or_missing_parallel_inventory_blocks_scanning(self):
        bom = {"bomFormat": "CycloneDX", "components": [{"purl": "pkg:maven/example/library@1.0"}]}
        for failure in ("fail", "no-output"):
            with self.subTest(failure=failure):
                result, output = self.generate(bom, parallel=True, worker_failure=failure)
                self.assertNotEqual(0, result.returncode)
                self.assertIn("26.3-forge.cdx.json", result.stdout)
                self.assertNotIn("current-args", output)

    def test_empty_dependency_inventory_fails(self):
        result, _ = self.generate({"bomFormat": "CycloneDX", "components": []})
        self.assertNotEqual(0, result.returncode)
        self.assertIn('::error::', result.stdout)
        self.assertIn('CycloneDX', result.stdout)
        self.assertIn('osv-dependencies', result.stdout)

    def test_failed_build_names_the_dependency_report(self):
        result, _ = self.generate({}, fail_build=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn('::error::', result.stdout)
        self.assertIn('root.cdx.json', result.stdout)
        self.assertIn('Gradle failure above', result.stdout)

    def test_invalid_partial_selection_does_not_silently_drop_or_repeat_an_inventory(self):
        for extra in ("unknown-target", "26.3-fabric"):
            with self.subTest(extra=extra):
                result, _ = self.generate(
                    {"bomFormat": "CycloneDX", "components": [{"purl": "pkg:maven/example/library@1.0"}]},
                    extra_target=extra,
                )
                self.assertNotEqual(0, result.returncode)
                self.assertIn("Could not select OSV targets", result.stdout)

    def test_invalid_profile_has_an_escaped_annotation(self):
        result, _ = self.generate(
            {'bomFormat': 'CycloneDX', 'components': [{'purl': 'pkg:maven/example/library@1.0'}]},
            build_profile='bad%profile/path',
        )
        self.assertNotEqual(0, result.returncode)
        self.assertIn('::error::', result.stdout)
        self.assertIn('bad%25profile/path', result.stdout)
        self.assertIn('26.3-fabric', result.stdout)

    def test_unidentified_components_alone_fail(self):
        result, _ = self.generate({"bomFormat": "CycloneDX", "components": [{"name": "project"}]})
        self.assertNotEqual(0, result.returncode)

    def test_project_component_does_not_hide_resolved_dependencies(self):
        result, _ = self.generate({
            "bomFormat": "CycloneDX",
            "components": [{"name": "project"}, {"purl": "pkg:maven/example/library@1.0"}],
        })
        self.assertEqual(0, result.returncode, result.stderr)

    def test_invalid_inventory_format_fails(self):
        result, _ = self.generate({"components": [{"purl": "pkg:maven/example/library@1.0"}]})
        self.assertNotEqual(0, result.returncode)

    def test_root_and_catalog_target_are_scanned_explicitly(self):
        result, output = self.generate({
            "bomFormat": "CycloneDX", "components": [{"purl": "pkg:maven/example/library@1.0"}],
        })
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("--sbom=.osv/current/root.cdx.json", output)
        self.assertIn("--sbom=.osv/current/26.3-fabric.cdx.json", output)
        self.assertIn("--sbom=.osv/current/build-config-publishing.cdx.json", output)

    def test_upstream_reuses_only_identical_invocations_in_the_same_checkout(self):
        bom = {"bomFormat": "CycloneDX", "components": [{"purl": "pkg:maven/example/library@1.0"}]}
        for upstream, expected in (("26.3-fabric", ["-Ptarget=26.3-fabric"]),
                                   ("26.2-fabric", ["-Ptarget=26.2-fabric", "-Ptarget=26.3-fabric"]),
                                   (None, ["default", "-Ptarget=26.3-fabric"])):
            with self.subTest(upstream=upstream):
                result, output = self.generate(bom, build_profile="fabric-upstream", upstream=upstream)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual([line.split()[1] for line in result.stdout.splitlines()
                                  if line.startswith("upstream ")], expected)
                self.assertIn("--sbom=.osv/current/build-config-fabric-upstream.cdx.json", output)
                self.assertIn("--sbom=.osv/current/26.3-fabric.cdx.json", output)
                self.assertNotIn("--sbom=.osv/baseline/26.3-fabric.cdx.json", output)

    def test_classic_forge_keeps_its_own_wrapper_and_jdk(self):
        result, output = self.generate({
            "bomFormat": "CycloneDX", "components": [{"purl": "pkg:maven/example/library@1.0"}],
        }, build_profile="forge-classic")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("resolve forge-classic", result.stdout)
        self.assertIn("--sbom=.osv/current/1.20.1-forge.cdx.json", output)
        self.assertNotIn("stop current", result.stdout)

    def collect(self, root, compare=False, invalid="", metadata=None):
        gh = root / "gh"
        gh.write_text("""#!/bin/bash
case ${2##*/} in
    zip) cat "${2%/zip}.zip" ;;
    *) cat "$2.json" ;;
esac
""")
        gh.chmod(0o755)
        api = root / "repos/example/repo/actions/artifacts"
        api.mkdir(parents=True)
        for index, side in enumerate(["current", "baseline"] if compare else ["current"], 1):
            archive = api / f"{index}.zip"
            with zipfile.ZipFile(archive, "w") as z:
                for path in (root / ".osv" / side).glob("*.cdx.json"):
                    z.write(path, path.name)
                if invalid and side == "current":
                    with warnings.catch_warnings():
                        warnings.simplefilter("ignore", UserWarning)
                        z.writestr(invalid, "{}")
            meta = {"name": f"osv-{side}-1", "workflow_run": {"id": 42},
                    "digest": "sha256:" + hashlib.sha256(archive.read_bytes()).hexdigest(),
                    "size_in_bytes": archive.stat().st_size}
            if metadata:
                meta.update(metadata)
            (api / f"{index}.json").write_text(json.dumps(meta))
        if compare:
            shutil.rmtree(root / ".osv")
        output = root / "outputs"
        subprocess.run(["bash", "-ec", script("Collect fresh inventories", WORKFLOW)], cwd=root,
                       env={**os.environ, "PATH": str(root) + os.pathsep + os.environ["PATH"],
                            "RUNNER_TEMP": str(root), "GITHUB_REPOSITORY": "example/repo",
                            "CURRENT_ATTEMPT": "1", "BASELINE_ATTEMPT": "1",
                            "CURRENT": "1", "BASELINE": "2", "GITHUB_RUN_ID": "42",
                            "COMPARE": str(compare).lower(), "GITHUB_OUTPUT": str(output)},
                       capture_output=True, text=True, check=True)
        return output.read_text()

    def test_inventory_handoff_requires_exact_files_and_provenance(self):
        for bad in ({"invalid": "../extra"}, {"invalid": "root.cdx.json"},
                    {"metadata": {"digest": "wrong"}}, {"metadata": {"workflow_run": {"id": 41}}},
                    {"metadata": {"name": "osv-baseline-1"}}, {"metadata": {"name": "osv-current-2"}},
                    {"missing": True}, {"symlink": True}, {"changed": True}, {}):
            with self.subTest(bad=bad), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                for side in ("current", "baseline"):
                    (root / side).mkdir()
                    (root / side / "settings.gradle").touch()
                    (root / side / "gradle").mkdir()
                    (root / side / "gradle/ci-maven.init.gradle").touch()
                    (root / side / "gradle/dependency-sbom.init.gradle").write_text(
                        side if "changed" in bad else "same")
                    folder = root / ".osv" / side
                    folder.mkdir(parents=True)
                    if not (side == "baseline" and "missing" in bad):
                        (folder / "root.cdx.json").write_text(json.dumps({
                            "bomFormat": "CycloneDX", "components": [{"purl": "pkg:maven/example/lib@1"}]}))
                if "symlink" in bad:
                    (root / "current/targets.json").symlink_to("../absent")
                if bad and "changed" not in bad:
                    with self.assertRaises(subprocess.CalledProcessError):
                        self.collect(root, True, bad.get("invalid"), bad.get("metadata"))
                else:
                    output = self.collect(root, True)
                    self.assertEqual("same-policy=true" in output, "changed" not in bad)
                    for side in ("current", "baseline"):
                        self.assertIn(f"{side}-args<<SBOM_ARGS\n--sbom=.osv/{side}/root.cdx.json\nSBOM_ARGS", output)

    def test_comparison_requires_successful_independent_resolvers(self):
        caller = WORKFLOW.with_name("osv-scanner.yml")
        workflow = yaml.safe_load(caller.read_text())
        jobs = workflow["jobs"]
        gate = jobs["osv-scan"]
        compare = "github.event_name == 'pull_request' || github.event_name == 'merge_group'"
        self.assertEqual(workflow["permissions"], {"contents": "read"})
        self.assertEqual(gate["needs"], ["resolve-current", "resolve-baseline", "report"])
        self.assertEqual(gate["if"], "always()")
        self.assertEqual(gate["steps"][0]["env"]["COMPARE"], "${{ " + compare + " }}")
        self.assertEqual(jobs["report"]["needs"], ["resolve-current", "resolve-baseline"])
        self.assertEqual(jobs["report"]["permissions"]["security-events"], "write")
        for role in ("current", "baseline", "report"):
            job = jobs["report" if role == "report" else "resolve-" + role]
            self.assertEqual(job["uses"], "./.github/workflows/osv-worker.yml")
            self.assertEqual(job["with"]["role"], role)
            if role != "report":
                self.assertEqual(job["if"], compare)
                self.assertNotIn("needs", job)
                self.assertNotIn("permissions", job)
        worker = yaml.safe_load(WORKFLOW.read_text())["jobs"]["osv-scan"]
        self.assertEqual(worker["env"]["COMPARE"], "${{ inputs.role == 'report' && (" + compare + ") }}")
        steps = {s.get("name"): s for s in worker["steps"]}
        first = worker["steps"].index(steps["Set up dependency resolution JDKs"])
        last = worker["steps"].index(steps["Resolve Gradle dependencies"])
        self.assertLess(first, last)
        for step in worker["steps"][first:last + 1]:
            self.assertTrue(step["if"].startswith("env.COMPARE != 'true'"), step)
        self.assertEqual(worker["env"]["REVISION"],
                         "${{ inputs.role == 'baseline' && (github.event.pull_request.base.sha || "
                         "github.event.merge_group.base_sha) || github.sha }}")
        self.assertEqual(steps["Checkout inventory source"]["with"]["ref"], "${{ env.REVISION }}")
        self.assertEqual(steps["Checkout comparison base"]["with"]["ref"],
                         "${{ github.event.pull_request.base.sha || github.event.merge_group.base_sha }}")
        self.assertEqual(steps["Scan base dependencies"]["if"], "inputs.role == 'report' && env.COMPARE == 'true'")
        self.assertIn("steps.dependencies.outputs.same-policy == 'true' && '--old=old-results.json'",
                      steps["Report vulnerabilities"]["with"]["scan-args"])
        for current, baseline, report, required, ok in (
                ("success", "success", "success", True, True), ("success", "skipped", "success", True, False),
                ("success", "failure", "success", True, False), ("failure", "success", "success", True, False),
                ("success", "success", "cancelled", True, False), ("cancelled", "success", "success", True, False),
                ("success", "success", "skipped", True, False), ("skipped", "skipped", "success", False, True),
                ("skipped", "skipped", "failure", False, False)):
            result = subprocess.run(["bash", "-ec", script("Require successful resolution and reporting", caller)],
                                    env={"CURRENT": current, "BASELINE": baseline, "REPORT": report,
                                         "COMPARE": str(required).lower()})
            self.assertEqual(result.returncode == 0, ok)


if __name__ == "__main__":
    unittest.main()

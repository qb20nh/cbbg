"""Check the small immutable part of the Actions Gradle dependency cache."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

import yaml

from workflow_support import ROOT


SCRIPT = ROOT / ".github/scripts/gradle_modules.py"
PIN = "55cc8345863c7cc4c66a329aec7e433d2d1c52a9"


class GradleModulesTest(unittest.TestCase):
    def setUp(self):
        home = tempfile.TemporaryDirectory()
        self.addCleanup(home.cleanup)
        self.home = Path(home.name)
        self.script = self.home / SCRIPT.name
        shutil.copyfile(SCRIPT, self.script)
        self.pins = self.home / "gradle-shared.sha256"
        self.pins.write_text("")
        self.modules = self.home / ".gradle/caches/modules-2"
        self.live = self.modules / "files-2.1"
        self.archive = self.home / ".cache/cbbg-modules"

    def run_script(self, *args):
        result = subprocess.run(
            [sys.executable, self.script, *args], cwd=ROOT, capture_output=True, text=True,
            env=dict(os.environ, HOME=str(self.home), GRADLE_USER_HOME=str(self.home / ".gradle"),
                     MODULE_KEY=f"cbbg-modules-v1-{args[1]}-" + "a" * 64),
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        return result.stdout + result.stderr

    def artifact(self, group, content=b"test", name="artifact.jar", version="1.2"):
        folder = hashlib.sha1(content, usedforsecurity=False).hexdigest()
        path = self.live / group / "artifact" / version / folder / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)
        return path

    def pin(self, path):
        group, artifact, version, _, name = path.relative_to(self.live).parts
        sha = hashlib.sha256(path.read_bytes()).hexdigest()
        with self.pins.open("a") as stream:
            stream.write(f"{sha}  {group}/{artifact}/{version}/{name}\n")

    def keys(self, mode, targets, root=ROOT, **kwargs):
        env = dict(os.environ, GITHUB_REPOSITORY_ID="123", RUNNER_OS="Linux", RUNNER_ARCH="X64") | kwargs
        result = subprocess.run([sys.executable, self.script, "key", mode, targets], cwd=root, text=True,
                                env=env, check=True, capture_output=True)
        return dict(line.split("=", 1) for line in result.stdout.splitlines())

    def test_keys_respond_to_scoped_inputs_but_not_commit_or_target_order(self):
        a, b = "26.3-forge", "26.2-fabric"
        first = self.keys("tools", a)
        self.assertEqual(first, self.keys("tools", a, GITHUB_SHA="changed"))
        self.assertEqual(first["tools"], self.keys("tools", b)["tools"])
        self.assertNotEqual(first["owner"], self.keys("tools", b)["owner"])
        self.assertNotEqual(first["owner"], self.keys("tools", a, GITHUB_REPOSITORY_ID="456")["owner"])
        self.assertNotEqual(first["tools"], self.keys("tools", a, RUNNER_ARCH="ARM64")["tools"])
        batch = self.keys("java", f"{a},{b}")
        self.assertEqual(batch, self.keys("java", f"{b},{a}"))
        self.assertNotEqual(batch, self.keys("java", a))
        root = self.home / "repo"
        for name in ("gradle/wrapper/gradle-wrapper.properties", "build-logic/build.gradle",
                     "gradle/ci-maven.init.gradle", "gradle.properties", "targets.json",
                     "build-logic/src/main/groovy/cbbg/gradle/QualityPlugin.groovy",
                     "build-config/forge-modern/build.gradle", "build-config/forge-modern/settings.gradle",
                     "build-config/fabric-upstream/build.gradle", "build-config/fabric-upstream/settings.gradle"):
            (root / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / name, root / name)
        self.assertEqual(batch, self.keys("java", f"{a},{b}", root))
        one = self.keys("java", a, root)
        properties = root / "gradle.properties"
        properties.write_text(properties.read_text().replace("loom_version=", "loom_version=updated"))
        self.assertNotEqual(batch, self.keys("java", f"{a},{b}", root))
        self.assertEqual(one, self.keys("java", a, root))
        build = root / "build-config/forge-modern/build.gradle"
        build.write_text(build.read_text().replace("net.minecraftforge.gradle", "updated"))
        updated = self.keys("java", a, root)
        self.assertNotEqual(one, updated)
        # Compile-only coordinates outside the plugins block affect both kinds of build.
        owner = self.keys("owner", a, root)
        build.write_text(build.read_text() + "\ndependencies { compileOnly 'org.example:test:1.1.0' }\n")
        self.assertNotEqual(owner, self.keys("owner", a, root))
        self.assertNotEqual(updated, self.keys("java", a, root))
        updated = self.keys("java", a, root)
        build.write_text(build.read_text() + "\n// Unrelated build comment\n")
        self.assertEqual(updated, self.keys("java", a, root))
        quality = root / "build-logic/src/main/groovy/cbbg/gradle/QualityPlugin.groovy"
        quality.write_text(quality.read_text().replace("ERROR_PRONE_VERSION = '", "ERROR_PRONE_VERSION = 'new-"))
        self.assertNotEqual(updated, self.keys("java", a, root))
        self.assertNotEqual(first["tools"], self.keys("tools", a, root)["tools"])
        updated = self.keys("java", a, root)
        catalog = root / "targets.json"
        data = json.loads(catalog.read_bytes())
        next(row for row in data["targets"] if row["id"] == a)["dependencies"]["forge"] = "changed"
        catalog.write_text(json.dumps(data))
        self.assertNotEqual(updated, self.keys("java", a, root))

    def test_pin_changes_invalidate_the_shared_key_only(self):
        before = self.keys("tools", "26.3-forge")
        batch = self.keys("java", "26.3-forge")
        self.pin(self.artifact("org.yaml"))
        after = self.keys("tools", "26.3-forge")
        self.assertNotEqual(before["tools"], after["tools"])
        self.assertEqual(before["owner"], after["owner"])
        self.assertEqual(batch, self.keys("java", "26.3-forge"))

    def test_repository_pins_are_unique_gradle_libraries(self):
        entries = SCRIPT.with_name("gradle-shared.sha256").read_text().splitlines()
        self.assertTrue(entries)
        for line in entries:
            self.assertRegex(line, r"^[0-9a-f]{64}  (?:[\w+.-]+/){3}[\w+.-]+\.jar$")
        self.assertEqual(len(entries), len({line.split()[1] for line in entries}))

    def test_package_owner_and_common_modules_are_disjoint(self):
        tool = self.artifact("net.sourceforge.pmd")
        owner = self.artifact("net.minecraftforge")
        self.run_script("stage", "owner")
        self.assertTrue(tool.exists())
        self.assertFalse(owner.exists())
        self.run_script("stage", "tools")
        self.run_script("restore", "owner")
        self.assertTrue(owner.exists())
        self.assertFalse(tool.exists())
        self.run_script("restore", "tools")
        self.assertEqual(tool.read_bytes(), owner.read_bytes())
        self.run_script("separate", "owner")
        self.assertTrue(tool.exists())
        self.assertFalse(owner.exists())

    def test_gradle_file_store_uses_unpadded_hex_without_losing_digest_checks(self):
        path = self.artifact("org.example", b"127")
        full = path.parent.name
        self.assertTrue(full.startswith("008"))
        unpadded = path.parent.with_name(full[2:]) / path.name
        path.parent.rename(unpadded.parent)
        invalid = []
        for name in (full[1:], full[3:]):
            other = unpadded.parent.with_name(name) / path.name
            other.parent.mkdir()
            other.write_bytes(b"127")
            invalid.append(other)
        self.assertIn("ready=true", self.run_script("stage", "java"))
        self.assertFalse(unpadded.exists())
        self.assertTrue(all(p.exists() for p in invalid))
        self.run_script("restore", "java")
        self.assertEqual(unpadded.read_bytes(), b"127")

    def test_common_libraries_share_exact_jars_and_keep_target_versions(self):
        common = self.artifact("org.junit.platform")
        self.pin(common)
        self.assertIn("ready=true", self.run_script("stage", "tools"))
        self.run_script("restore", "tools")
        self.assertEqual(common.read_bytes(), b"test")
        extra = self.artifact("org.junit.platform", b"another release", version="1.3")
        self.run_script("separate", "tools")
        self.run_script("stage", "owner")
        files = json.loads((self.home / ".cache/cbbg-owner/index.json").read_bytes())["files"]
        self.assertEqual(list(files), [str(extra.relative_to(self.live))])
        self.run_script("restore", "owner")
        self.assertFalse(common.exists())
        self.assertEqual(extra.read_bytes(), b"another release")

    def test_shared_set_requires_the_pinned_version_filename_and_content(self):
        exact = self.artifact("org.yaml")
        self.pin(exact)
        others = [self.artifact("org.yaml", version="1.3"),
                  self.artifact("org.yaml", name="other.jar"),
                  self.artifact("org.yaml", b"alternative bytes")]
        self.assertIn("ready=true", self.run_script("stage", "tools"))
        self.assertFalse(exact.exists())
        self.assertTrue(all(path.exists() for path in others))
        self.assertIn("ready=true", self.run_script("stage", "owner"))
        self.assertIn("ready=true", self.run_script("restore", "owner"))
        self.assertEqual([path.exists() for path in others], [True, True, True])

    def test_matching_cache_index_cannot_override_a_repository_checksum(self):
        original = self.artifact("org.yaml")
        self.pin(original)
        self.run_script("stage", "tools")
        replacement = self.artifact("org.yaml", b"replacement")
        name = str(replacement.relative_to(self.live))
        target = self.archive / name
        target.parent.mkdir()
        replacement.rename(target)
        index = self.archive / "index.json"
        data = json.loads(index.read_bytes())
        data["files"] = {name: hashlib.sha256(target.read_bytes()).hexdigest()}
        index.write_text(json.dumps(data))
        self.assertNotIn("ready=true", self.run_script("restore", "tools"))
        self.assertFalse(replacement.exists())

    def test_restore_checks_blocked_parent_before_importing_any_jar(self):
        first = self.artifact("org.junit.jupiter")
        second = self.artifact("org.yaml")
        self.pin(first)
        self.pin(second)
        self.run_script("stage", "tools")
        second.parent.rmdir()
        second.parent.write_bytes(b"occupied")
        self.assertNotIn("ready=true", self.run_script("restore", "tools"))
        self.assertFalse(first.exists())
        self.assertEqual(second.parent.read_bytes(), b"occupied")

    def test_hard_linked_index_is_rejected(self):
        path = self.artifact("net.sourceforge.pmd")
        self.run_script("stage", "tools")
        os.link(self.archive / "index.json", self.home / "other-index")
        self.assertNotIn("ready=true", self.run_script("restore", "tools"))
        self.assertFalse(path.exists())

    def test_older_owner_archive_can_overlap_new_shared_libraries(self):
        shared = self.artifact("org.codehaus.plexus")
        self.pin(shared)
        private = self.artifact("net.minecraftforge")
        self.run_script("stage", "owner")
        self.assertFalse(shared.exists())
        self.artifact("org.codehaus.plexus")
        self.run_script("stage", "tools")
        self.assertIn("ready=true", self.run_script("restore", "tools"))
        before = shared.stat().st_ino
        self.assertIn("ready=true", self.run_script("restore", "owner"))
        self.assertEqual(shared.stat().st_ino, before)
        self.assertEqual(shared.read_bytes(), b"test")
        self.assertEqual(private.read_bytes(), b"test")

    def test_shared_import_checks_every_occupied_path_before_moving_any_jar(self):
        new = self.artifact("org.junit.jupiter", b"new")
        self.pin(new)
        existing = self.artifact("org.yaml", b"valid")
        self.pin(existing)
        self.run_script("stage", "tools")
        existing.write_bytes(b"other")
        result = self.run_script("restore", "tools")
        self.assertNotIn("ready=true", result)
        self.assertIn("::warning::", result)
        self.assertFalse(new.exists())
        self.assertEqual(existing.read_bytes(), b"other")

    def test_shared_import_rejects_an_occupied_link_even_if_the_content_matches(self):
        path = self.artifact("org.yaml")
        self.pin(path)
        self.run_script("stage", "tools")
        local = self.home / "unrelated.jar"
        local.write_bytes(b"test")
        path.symlink_to(local)
        self.assertNotIn("ready=true", self.run_script("restore", "tools"))
        self.assertTrue(path.is_symlink())
        self.assertEqual(local.read_bytes(), b"test")

    def test_shared_archive_cannot_supply_a_target_only_coordinate(self):
        path = self.artifact("org.yaml")
        self.pin(path)
        self.run_script("stage", "tools")
        group = self.archive / "org.yaml"
        group.rename(self.archive / "net.minecraftforge")
        index = self.archive / "index.json"
        index.write_text(index.read_text().replace("org.yaml/", "net.minecraftforge/"))
        self.assertNotIn("ready=true", self.run_script("restore", "tools"))
        self.assertFalse(path.exists())
        self.assertFalse((self.live / "net.minecraftforge").exists())

    def test_import_rejects_injected_parent_directory_and_untracked_links(self):
        path = self.artifact("net.sourceforge.pmd")
        self.run_script("stage", "tools")
        index = self.archive / "index.json"
        original = index.read_bytes()
        data = json.loads(original)
        data["files"]["../outside.jar"] = "a" * 64
        index.write_text(json.dumps(data))
        self.assertIn("::warning::", self.run_script("restore", "tools"))
        self.assertFalse(path.exists())
        self.assertFalse((self.archive.parent / "outside.jar").exists())
        index.write_bytes(original)
        os.link(self.archive / path.relative_to(self.live), self.home / "link")
        self.assertIn("::warning::", self.run_script("restore", "tools"))
        self.assertFalse(path.exists())

    def test_oversize_jar_is_left_in_gradle_and_smaller_jar_is_staged(self):
        # A sparse file exercises the size limit without reading or writing a large object.
        large = self.artifact("org.cyclonedx")
        with large.open("wb") as stream:
            stream.truncate(96 * 1024**2 + 1)
        small = self.artifact("net.sourceforge.pmd")
        result = self.run_script("stage", "tools")
        self.assertIn("1/2", result)
        self.assertIn("ready=true", result)
        self.assertTrue(large.is_file())
        self.assertFalse(small.exists())

    def test_package_shares_tools_only_and_keeps_gradle_metadata_local(self):
        tool = self.artifact("net.sourceforge.pmd")
        extra = self.artifact("net.minecraftforge")
        pom = self.artifact("net.sourceforge.pmd", b"xml", "artifact.pom")
        metadata = self.modules / "metadata-2.107/descriptors/cache.bin"
        metadata.parent.mkdir(parents=True)
        metadata.write_bytes(b"local")
        self.run_script("stage", "tools")
        self.assertFalse(tool.exists())
        self.assertEqual([extra.read_bytes(), pom.read_bytes(), metadata.read_bytes()], [b"test", b"xml", b"local"])
        self.run_script("restore", "tools")
        self.assertEqual(tool.read_bytes(), b"test")
        other = self.artifact("net.sourceforge.pmd", b"updated")
        self.run_script("separate", "tools")
        self.assertFalse(tool.exists())
        self.assertEqual(other.read_bytes(), b"updated")

    def test_batch_leaves_deltas_and_changed_files_to_gradle(self):
        first = self.artifact("org.example")
        self.run_script("stage", "java")
        self.assertFalse(first.exists())
        self.run_script("restore", "java")
        first.write_bytes(b"different")
        second = self.artifact("org.example", b"not from this snapshot")
        self.run_script("separate", "java")
        self.assertEqual(first.read_bytes(), b"different")
        self.assertTrue(second.is_file())

    def test_bad_archive_or_mismatched_key_is_ignored_before_any_import(self):
        first = self.artifact("org.example")
        second = self.artifact("org.example", b"second")
        self.run_script("stage", "java")
        self.run_script("restore", "tools")
        self.assertFalse(first.exists())
        (self.archive / second.relative_to(self.live)).write_bytes(b"corrupt")
        self.assertIn("::warning::", self.run_script("restore", "java"))
        self.assertFalse(first.exists())
        self.assertFalse(second.exists())

    def test_rejects_links_and_bad_coordinate_digest(self):
        path = self.artifact("net.sourceforge.pmd")
        linked = self.artifact("org.cyclonedx")
        linked.unlink()
        linked.symlink_to(path)
        path.write_bytes(b"wrong coordinate")
        self.run_script("stage", "tools")
        self.assertTrue(path.is_file())
        self.assertTrue(linked.is_symlink())
        self.assertFalse(any(self.archive.rglob("*.jar")))

    def test_existing_private_artifact_is_not_overwritten(self):
        path = self.artifact("net.sourceforge.pmd")
        self.run_script("stage", "tools")
        path.write_bytes(b"existing")
        self.run_script("restore", "tools")
        self.assertEqual(path.read_bytes(), b"existing")


class GradleModuleWorkflowTest(unittest.TestCase):
    def test_trusted_saves_only_on_exact_misses_after_all_checks(self):
        for workflow, job, mode, final_check in (
            ("gradle", "build", "tools", "Compile and check target packages"),
            ("codeql", "java-batches", "java", "Save Java reports"),
        ):
            with self.subTest(workflow=workflow):
                jobs = yaml.safe_load((ROOT / f".github/workflows/{workflow}.yml").read_text())["jobs"]
                steps = jobs[job]["steps"]
                ids = {s["id"]: s for s in steps if "id" in s}
                restore = ids["modules"]
                self.assertEqual(restore["uses"], "actions/cache/restore@" + PIN)
                self.assertNotIn("restore-keys", restore["with"])
                self.assertEqual(restore["with"]["path"], "~/.cache/cbbg-modules")
                self.assertNotIn("github.sha", restore["with"]["key"])
                import_step = next(s for s in steps if "gradle_modules.py restore" in s.get("run", ""))
                self.assertEqual(import_step["if"], "steps.modules.outputs.cache-hit == 'true'")
                self.assertIn(f"restore {mode}", import_step["run"])
                check = next(s for s in steps if s.get("name") == final_check)
                self.assertLess(steps.index(import_step), steps.index(check))
                stage = ids["stage_modules"]
                self.assertGreater(steps.index(stage), steps.index(check))
                for gate in ("success()", "github.event_name == 'push'", "github.ref == 'refs/heads/main'",
                             "steps.modules.outputs.cache-hit != 'true'", "steps.modules.outputs.cache-primary-key != ''"):
                    self.assertIn(gate, stage["if"])
                save = next(s for s in steps if s.get("with", {}).get("key") ==
                            "${{ steps.modules.outputs.cache-primary-key }}")
                self.assertEqual(save["uses"], "actions/cache/save@" + PIN)
                self.assertEqual(save["if"], "steps.stage_modules.outputs.ready == 'true'")
                self.assertEqual(restore["with"]["path"], save["with"]["path"])
                self.assertGreater(steps.index(save), steps.index(stage))

    def test_owner_cache_has_one_writer_and_dev_only_consumes(self):
        for name, job in (("gradle", "build"), ("dev", "dev")):
            steps = yaml.safe_load((ROOT / f".github/workflows/{name}.yml").read_text())["jobs"][job]["steps"]
            ids = {s["id"]: s for s in steps if "id" in s}
            restore = ids["owner_modules"]
            self.assertEqual(restore["with"], {"key": "${{ steps.module_key.outputs.owner }}",
                                               "path": "~/.cache/cbbg-owner"})
            self.assertEqual(restore["uses"], "actions/cache/restore@" + PIN)
            self.assertEqual(ids["import_owner"]["if"], "steps.owner_modules.outputs.cache-hit == 'true'")
            if name == "dev":
                self.assertFalse(any(s.get("uses", "").startswith("actions/cache/save@") for s in steps))
                self.assertEqual(ids["module_key"]["if"], "inputs.product == 'cbbg'")
                setup = next(s for s in steps if s.get("uses", "").startswith("gradle/actions/setup-gradle@"))
                self.assertIn("strategy.job-total > 1", setup["with"]["cache-read-only"])
                continue
            self.assertLess(steps.index(ids["import_owner"]), steps.index(ids["graph"]))
            self.assertIn("strategy.job-index == 0", ids["stage_modules"]["if"])
            self.assertEqual(ids["stage_owner"]["if"],
                             "success() && github.event_name == 'push' && github.ref == 'refs/heads/main' && "
                             "steps.owner_modules.outputs.cache-hit != 'true' && steps.owner_modules.outputs.cache-primary-key != ''")
            self.assertEqual(steps[-1]["uses"], "actions/cache/save@" + PIN)
            self.assertEqual(steps[-1]["if"], "steps.stage_owner.outputs.ready == 'true'")
            self.assertEqual(steps[-1]["with"], {"key": "${{ steps.owner_modules.outputs.cache-primary-key }}",
                                                 "path": restore["with"]["path"]})

    def test_scheduled_scanners_consume_without_repacking_dependencies(self):
        for name, job in (("osv-scanner", "resolve-current"), ("codeql", "java-batches")):
            steps = yaml.safe_load((ROOT / f".github/workflows/{name}.yml").read_text())["jobs"][job]["steps"]
            setup = next(s for s in steps if s.get("uses", "").startswith("gradle/actions/setup-gradle@"))
            self.assertEqual(setup["with"]["cache-read-only"],
                             "${{ github.event_name != 'push' || github.ref != 'refs/heads/main' }}")

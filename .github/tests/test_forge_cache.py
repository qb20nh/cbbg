"""Exercise the Forge cache used by Actions without launching Gradle."""

import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import unittest

import yaml

from workflow_support import ROOT, script


class ForgeCacheTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.home = Path(work.name)
        self.repo = self.home / "checkout"
        self.java = self.home / "jdk"
        self.java.mkdir()
        (self.java / "release").write_text("JAVA_VERSION=25")
        for name in ("targets.json", "gradle/wrapper/gradle-wrapper.properties",
                     "build-config/forge-modern/build.gradle", "build-config/forge-modern/settings.gradle",
                     "build-config/forge-modern/mavenizer.sha256"):
            (self.repo / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / name, self.repo / name)
        for pattern in ("runtime-locks/*-forge-linux-x86_64.json",
                        "adapters/forge/*/src/main/resources/META-INF/accesstransformer.cfg"):
            for source in ROOT.glob(pattern):
                dest = self.repo / source.relative_to(ROOT)
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, dest)

    def environment(self, **overrides):
        return dict(os.environ, HOME=str(self.home), JAVA_HOME=str(self.java),
                    GRADLE_USER_HOME=str(self.home / ".gradle"), RUNNER_OS="Linux", RUNNER_ARCH="X64") | overrides

    def invoke(self, *args, **env):
        env.setdefault("GITHUB_OUTPUT", str(self.home / "output"))
        return subprocess.run(
            [sys.executable, ROOT / ".github/scripts/forge_cache.py", *args], cwd=self.repo,
            env=self.environment(**env),
            text=True, capture_output=True, check=True,
        ).stdout

    def keys(self, *args, **env):
        return dict(line.split("=", 1) for line in self.invoke("keys", *args, **env).splitlines())

    def test_jobs_share_an_owner_key_independent_of_commit_checkout_and_batch(self):
        first = self.keys("26.3-forge", GITHUB_SHA="aaaa")["key"]
        second = self.keys("26.2-forge")["key"]
        self.assertNotEqual(first, second)
        self.repo = self.repo.rename(self.home / "moved")
        batch = self.keys("1.20.1-forge,1.21.1-fabric,26.2-neoforge,26.3-forge,26.2-forge", GITHUB_SHA="bbbb")
        self.assertEqual(batch, {"key": first, "key2": second})
        self.assertEqual(self.keys(), {"key": first})
        self.assertEqual(self.keys("1.20.1-forge,26.2-fabric"), {})

    def test_only_compatible_patches_are_ignored_in_the_owner_fingerprint(self):
        path = self.repo / "targets.json"
        catalog = json.loads(path.read_text())
        owner = next(t for t in catalog["targets"] if t["id"] == "26.4-forge")
        original = self.keys(owner["id"])["key"]
        del owner["compatibleMinecraft"]
        path.write_text(json.dumps(catalog))
        self.assertEqual(original, self.keys(owner["id"])["key"])
        owner["dependencies"]["mixinExtras"] = "different"
        path.write_text(json.dumps(catalog))
        self.assertNotEqual(original, self.keys(owner["id"])["key"])

    def test_inputs_are_scoped_to_the_matching_loader_and_transformer(self):
        def pair():
            return self.keys("26.3-forge,26.4-forge")

        first = pair()
        self.assertEqual(first, self.keys("26.3-forge,26.4-forge,26.4.1-forge"))
        shared = self.repo / "adapters/forge/26.4/src/main/resources/META-INF/accesstransformer.cfg"
        shared.write_text("different rules")
        second = pair()
        self.assertEqual(first["key"], second["key"])
        self.assertNotEqual(first["key2"], second["key2"])

        tools = self.repo / "build-config/forge-modern/mavenizer.sha256"
        tools.write_text(tools.read_text() + "b" * 64 + "  forge/fake.jar  26.3\n")
        third = pair()
        self.assertNotEqual(second["key"], third["key"])
        self.assertEqual(second["key2"], third["key2"])
        for relative in ("gradle/wrapper/gradle-wrapper.properties", "build-config/forge-modern/build.gradle",
                         "runtime-locks/26.3-forge-linux-x86_64.json", self.java / "release"):
            with self.subTest(input=relative):
                before = pair()["key"]
                with (self.repo / relative).open("a") as changed:
                    changed.write("\n")
                self.assertNotEqual(before, pair()["key"])

    def test_checkout_location_is_independent_but_mavenizer_inputs_are_not(self):
        def key(**overrides):
            return self.keys("26.3-forge", **overrides)["key"]

        first = key()
        self.assertNotEqual(first, key(GRADLE_USER_HOME=str(self.home / "other")))
        self.assertNotEqual(first, key(RUNNER_ARCH="ARM64"))
        catalog = self.repo / "targets.json"
        data = json.loads(catalog.read_text())
        owner = next(t for t in data["targets"] if t["id"] == "26.3-forge")
        owner["dependencies"]["forge"] = "66.1.10"
        catalog.write_text(json.dumps(data))
        self.assertNotEqual(first, key())

    def test_target_toolchain_only_changes_owners_using_it(self):
        jdk = self.home / "jdk21"
        jdk.mkdir()

        def pair(version):
            (jdk / "release").write_text(f"JAVA_VERSION={version}")
            return self.keys("1.21.1-forge,26.3-forge", JAVA_HOME_21_X64=str(jdk))

        old = pair("21.0.9")
        new = pair("21.0.10")
        self.assertNotEqual(old["key"], new["key"])
        self.assertEqual(old["key2"], new["key2"])

    def test_isolated_resolver_uses_its_own_preparation(self):
        output = self.home / "keys"
        root = self.home / "osv"
        current = root / "current"
        base = root / "baseline"
        shutil.copytree(self.repo, current)
        (current / ".github/scripts").mkdir(parents=True)
        shutil.copyfile(ROOT / ".github/scripts/forge_cache.py", current / ".github/scripts/forge_cache.py")

        def selection():
            output.write_text("")
            command = script("Identify matching Forge preparation", ROOT / ".github/workflows/osv-worker.yml")
            subprocess.run(["bash", "-ec", command], cwd=root, check=True, env=self.environment(GITHUB_OUTPUT=str(output)))
            return output.read_text().strip()

        expected = "key=" + self.keys()["key"]
        self.assertEqual(selection(), expected)
        shutil.copytree(self.repo, base)
        self.assertEqual(selection(), expected)
        (base / "build-config/forge-modern/build.gradle").write_text("different plugin")
        self.assertEqual(selection(), expected)
        (current / "build-config/forge-modern/build.gradle").write_text("different plugin")
        self.assertNotEqual(selection(), expected)

    def cold_build(self, payload=None):
        key = self.keys("26.3-forge")["key"]
        cache = self.home / ".gradle/caches/minecraftforge/forgegradle/mavenizer/caches"
        sources = cache / "forge/.global/mcp/26.3-20260918.230105/forge" / ("a" * 40)
        forge = cache / "forge/net/minecraftforge/forge/26.3-66.1.9"
        important = [sources / "decompile/decompile.jar", forge / "official/26.3/recompiled.jar",
                     forge / "metadata.zip.variants"]
        saved = important + [p.with_name(p.name + ".cache") for p in important]
        ignored = [cache / "maven/forge/tool.jar", sources / "decompile/log.txt",
                   sources.parents[2] / "26.3-20260000.000000/forge" / ("b" * 40) / "other.jar", forge / "build.log",
                   forge.parent / "26.2-65.1.3" / "other.jar"]
        for path in saved + ignored:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(path.name)
        if payload:
            for name in ("recompiled.jar", "injected.jar"):
                jar = forge / "official/26.3" / name
                jar.write_bytes(payload + name.encode())
                os.utime(jar, (1234567890, 1234567890))
        self.invoke("stage", key)
        cache.rename(self.home / "cold")
        return key, cache, saved, ignored

    def test_warm_job_imports_only_its_own_preparation_and_sidecars(self):
        key, _, saved, ignored = self.cold_build()
        self.invoke("restore", key)
        self.assertEqual([p.read_text() for p in saved], [p.name for p in saved])
        self.assertEqual([p for p in ignored if p.exists()], [])

    def test_large_similar_jars_share_storage_and_restore_exact_bytes(self):
        payload = os.urandom(3 * 1024 * 1024)
        key, _, saved, _ = self.cold_build(payload)
        archive = self.home / ".cache/cbbg-forge" / key
        self.assertLess(sum(p.stat().st_size for p in archive.rglob("*") if p.is_file()),
                        len(payload) * 1.2)
        self.invoke("restore", key)
        for name in ("recompiled.jar", "injected.jar"):
            jar = saved[1].parent / name
            self.assertEqual(jar.read_bytes(), payload + name.encode())
            self.assertEqual(jar.stat().st_mtime, 1234567890)

    def test_damaged_bundle_and_unsafe_members_never_reach_the_cache(self):
        key, cache, _, _ = self.cold_build(os.urandom(2 * 1024 * 1024))
        archive = self.home / ".cache/cbbg-forge" / key
        bundle = archive / "jars.zst"
        good = subprocess.check_output(["zstd", "-qdc", bundle])
        with tarfile.open(fileobj=io.BytesIO(good)) as stream:
            first = stream.getmembers()[0]
        for name, kind in (("../outside.jar", tarfile.REGTYPE), ("/outside.jar", tarfile.REGTYPE),
                           (first.name, tarfile.REGTYPE),
                           ("extra.jar", tarfile.REGTYPE),
                           ("linked.jar", tarfile.SYMTYPE), ("alias.jar", tarfile.LNKTYPE)):
            with self.subTest(member=name):
                data = io.BytesIO(good)
                with tarfile.open(fileobj=data, mode="a") as stream:
                    info = tarfile.TarInfo(name)
                    info.type = kind
                    info.linkname = "../outside.jar"
                    stream.addfile(info)
                bundle.write_bytes(subprocess.check_output(["zstd", "-qc"], input=data.getvalue()))
                self.assertIn("::warning::", self.invoke("restore", key))
                self.assertFalse(cache.exists())
                self.assertFalse((archive / "outside.jar").exists())
        # A valid zstd frame and intact tar headers still require the original digest.
        offset = first.offset_data
        damaged = good[:offset] + bytes([good[offset] ^ 1]) + good[offset + 1:]
        bundle.write_bytes(subprocess.check_output(["zstd", "-qc"], input=damaged))
        self.assertIn("::warning::", self.invoke("restore", key))
        self.assertFalse(cache.exists())
        bundle.write_bytes(b"truncated")
        self.assertIn("::warning::", self.invoke("restore", key))
        self.assertFalse(cache.exists())

    def test_old_unpacked_entries_still_restore_without_cold_preparation(self):
        key, cache, saved, _ = self.cold_build()
        archive = self.home / ".cache/cbbg-forge" / key
        (archive / "jars.zst").unlink()
        for jar in (self.home / "cold/forge").rglob("*.jar"):
            path = archive / jar.relative_to(self.home / "cold/forge")
            path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(jar, path)
        self.assertIn("Restored 6 files", self.invoke("restore", key))
        self.assertTrue(cache.is_dir())
        self.assertEqual([p.read_text() for p in saved], [p.name for p in saved])

    def test_corrupt_or_missing_files_leave_the_whole_owner_cold(self):
        key, cache, saved, _ = self.cold_build()
        staged = self.home / ".cache/cbbg-forge" / key / saved[-1].relative_to(cache / "forge")
        staged.write_text("wrong checksum")
        for issue in ("corrupt", "missing"):
            with self.subTest(issue=issue):
                self.assertIn("::warning::", self.invoke("restore", key))
                self.assertFalse(cache.exists())
            staged.unlink(missing_ok=True)

    def test_missing_stage_is_never_published_and_one_miss_keeps_its_batch_slot(self):
        keys = self.keys("26.2-forge,26.3-forge")
        output = self.home / "outputs"
        output.touch()
        self.invoke("stage", keys["key"], "", GITHUB_OUTPUT=str(output))
        self.assertEqual(output.read_text(), "")
        self.assertFalse((self.home / ".cache/cbbg-forge" / keys["key"]).exists())
        key, cache, saved, _ = self.cold_build()
        (self.home / "cold").rename(cache)
        shutil.rmtree(self.home / ".cache/cbbg-forge" / key)
        self.invoke("stage", "", key, GITHUB_OUTPUT=str(output))
        self.assertEqual(output.read_text(), f"key2={key}\n")
        shutil.rmtree(self.home / ".cache/cbbg-forge" / key)
        saved[-1].unlink()
        output.write_text("")
        self.invoke("stage", key, GITHUB_OUTPUT=str(output))
        self.assertEqual(output.read_text(), "")


class ForgeWorkflowTest(unittest.TestCase):
    def steps(self, name, job):
        return yaml.safe_load((ROOT / f".github/workflows/{name}.yml").read_text())["jobs"][job]["steps"]

    def test_shared_exact_restore_precedes_mavenizer_in_every_consumer(self):
        for name, job, start in (("gradle", "build", "Generate target dependency graph"),
                                 ("dev", "dev", "Check and build development jars"),
                                 ("codeql", "java-batches", "Analyze Java artifact builds"),
                                 ("osv-worker", "osv-scan", "Resolve Gradle dependencies")):
            with self.subTest(job=job):
                steps = self.steps(name, job)
                by_id = {s["id"]: s for s in steps if "id" in s}
                restore = by_id["forge_one"]
                run = next(s for s in steps if "forge_cache.py restore" in s.get("run", ""))
                self.assertIn("forge_cache.py keys", by_id["forge"]["run"])
                self.assertEqual(restore["uses"], "actions/cache/restore@55cc8345863c7cc4c66a329aec7e433d2d1c52a9")
                self.assertEqual(restore["with"], {"key": "${{ steps.forge.outputs.key }}",
                                                   "path": "~/.cache/cbbg-forge/${{ steps.forge.outputs.key }}"})
                self.assertIn("steps.forge_one.outputs.cache-hit == 'true'", str(run))
                self.assertLess(steps.index(restore), steps.index(run))
                self.assertLess(steps.index(run), next(i for i, s in enumerate(steps) if s.get("name") == start))
                if name != "codeql":
                    self.assertNotIn("stage_forge", by_id)
                for step in steps:
                    if step.get("uses", "").startswith(("gradle/actions/setup-gradle@",
                                                       "gradle/actions/dependency-submission@")):
                        self.assertTrue(step["with"]["gradle-home-cache-strict-match"])
                        self.assertIn("caches/minecraftforge/forgegradle/mavenizer/caches",
                                      step["with"]["gradle-home-cache-excludes"].splitlines())
                if name == "gradle":
                    self.assertEqual(by_id["graph"]["with"]["cache-overwrite-existing"],
                                     "${{ steps.forge_one.outputs.cache-hit == 'true' || steps.modules.outputs.cache-hit == 'true' "
                                     "|| steps.owner_modules.outputs.cache-hit == 'true' }}")

    def test_only_successful_main_batch_can_save_its_missing_owners(self):
        steps = self.steps("codeql", "java-batches")
        by_id = {s["id"]: s for s in steps if "id" in s}
        stage = by_id["stage_forge"]
        self.assertEqual(stage["if"], "success() && github.event_name == 'push' && github.ref == 'refs/heads/main'")
        self.assertLess(next(i for i, s in enumerate(steps) if s.get("name") == "Save Java reports"),
                        steps.index(stage))
        saves = [s for s in steps if s.get("uses", "").startswith("actions/cache/save@")
                 and s["with"]["path"].startswith("~/.cache/cbbg-forge/")]
        self.assertEqual(len(saves), 2)
        for save, restore, key in zip(saves, ("forge_one", "forge_two"), ("key", "key2")):
            self.assertIn(f"steps.{restore}.outputs.cache-hit != 'true'", str(stage["env"]))
            self.assertEqual(save["if"], f"steps.stage_forge.outputs.{key} != ''")
            self.assertEqual(save["uses"], by_id[restore]["uses"].replace("/restore@", "/save@"))
            self.assertEqual(save["with"], {k: v.replace("steps.forge.", "steps.stage_forge.")
                                            for k, v in by_id[restore]["with"].items()})

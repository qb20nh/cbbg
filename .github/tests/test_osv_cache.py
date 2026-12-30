"""Exercise the Linux Actions cache round trip without running Minecraft builds."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from workflow_support import ROOT


class LoaderCacheTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.home = Path(work.name)
        self.cache = self.home / ".gradle/caches"
        self.archive = self.home / ".cache/cbbg-osv"
        self.payload = os.urandom(2 * 1024 * 1024)
        self.first = Path("fabric-loom/26.3/minecraft-client.jar")
        self.second = Path("neoformruntime/artifacts/minecraft_26.3_client.jar")
        self.third = Path("fabric-loom/26.3/merged.jar.backup")
        self.different = Path("forge_gradle/mcp_repo/output.jar")
        self.files = [self.first, self.second, self.third, self.different,
                      Path("fabric-loom/26.3/version.json")]
        for index, name in enumerate(self.files):
            path = self.cache / name
            path.parent.mkdir(exist_ok=True, parents=True)
            if name.suffix == ".json":
                path.write_text("{}")
            else:
                path.write_bytes(self.payload if name != self.different else self.payload[::-1])
            os.utime(path, ns=(1000000000, 1000000000 + index))
        (self.cache / "unrelated").write_text("not loader data")

    def invoke(self, command):
        return subprocess.run([sys.executable, ROOT / ".github/scripts/osv_cache.py", command],
                              env=dict(os.environ, HOME=str(self.home)), check=True, text=True,
                              capture_output=True).stdout

    def round_trip(self):
        self.invoke("stage")
        self.assertEqual((self.cache / self.first).read_bytes(), self.payload)
        self.assertNotEqual((self.cache / self.first).stat().st_ino, (self.cache / self.second).stat().st_ino)
        snapshot = self.home / "snapshot.tar"
        subprocess.run(["tar", "--posix", "-cf", snapshot, "-C", self.archive, "."], check=True)
        self.assertLess(snapshot.stat().st_size, len(self.payload) * 2.1)
        self.archive.rename(self.home / "writer")
        self.cache.rename(self.home / "original")
        self.archive.mkdir()
        subprocess.run(["tar", "-xf", snapshot, "-C", self.archive], check=True)

    def test_exact_duplicates_shrink_on_disk_but_never_alias_after_restore(self):
        self.round_trip()
        self.invoke("restore")
        self.assertFalse((self.cache / "unrelated").exists())
        for name in self.files:
            original = self.home / "original" / name
            restored = self.cache / name
            self.assertEqual(restored.read_bytes(), original.read_bytes())
            self.assertEqual(restored.stat().st_mtime_ns, original.stat().st_mtime_ns)
            self.assertEqual(restored.stat().st_nlink, 1)
        (self.cache / self.second).write_bytes(b"updated")
        self.assertEqual((self.cache / self.first).read_bytes(), self.payload)
        self.assertEqual((self.cache / self.third).read_bytes(), self.payload)

    def test_damaged_shared_content_is_rejected_before_import(self):
        self.round_trip()
        (self.archive / self.first).write_text("damaged")
        self.assertIn("::warning::", self.invoke("restore"))
        self.assertFalse((self.cache / "fabric-loom").exists())

    def test_untracked_links_and_bad_metadata_do_not_replace_a_good_cache(self):
        self.round_trip()
        (self.archive / "duplicates.json").write_text("{}")
        self.assertIn("::warning::", self.invoke("restore"))
        self.assertFalse(self.cache.exists())

    def test_empty_loader_directory_from_setup_does_not_force_a_miss(self):
        self.round_trip()
        (self.cache / "fabric-loom").mkdir(parents=True)
        self.invoke("restore")
        self.assertEqual((self.cache / self.first).read_bytes(), self.payload)

    def test_existing_loader_files_are_left_alone(self):
        self.round_trip()
        current = self.cache / self.different
        current.parent.mkdir(parents=True)
        current.write_text("already present")
        self.assertIn("::warning::", self.invoke("restore"))
        self.assertEqual(current.read_text(), "already present")
        self.assertFalse((self.cache / "fabric-loom").exists())

    def test_unexpected_link_never_reaches_gradle(self):
        self.round_trip()
        (self.archive / "fabric-loom/alias").symlink_to(self.home / "original")
        self.assertIn("::warning::", self.invoke("restore"))
        self.assertFalse((self.cache / "fabric-loom").exists())

    def test_metadata_cannot_point_outside_the_loader_directories(self):
        self.round_trip()
        victim = self.home / "outside.jar"
        victim.write_text("keep")
        marker = self.archive / "duplicates.json"
        metadata = json.loads(marker.read_text())
        metadata["../../outside.jar"] = next(iter(metadata.values()))
        marker.write_text(json.dumps(metadata))
        self.assertIn("::warning::", self.invoke("restore"))
        self.assertEqual(victim.read_text(), "keep")
        self.assertFalse((self.cache / "fabric-loom").exists())

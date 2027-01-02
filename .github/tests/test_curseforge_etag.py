import hashlib
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from workflow_support import ROOT

sys.path.insert(0, str(ROOT / ".github/scripts"))
import curseforge_etag as check


class CurseForgeETagTest(unittest.TestCase):
    def test_size_and_strong_etag(self):
        tag = "a" * 32
        for value, size, expected in [
            (f'"{tag}"', "3", "match"),
            ('"' + "b" * 32 + '"', "3", "mismatch"),
            (f'"{tag}"', "4", "mismatch"),
            (f'W/"{tag}"', "3", "unverified"),
            ('"multipart-2"', "3", "unverified"),
            ("", "3", "unverified"),
            ("", "4", "mismatch"),
            ('"multipart-2"', "4", "mismatch"),
            ('"' + "b" * 32 + '"', "", "mismatch"),
            (f'"{tag}"', "", "unverified"),
        ]:
            with self.subTest(value=value, size=size):
                self.assertEqual(check.compare(tag, 3, value, size), expected)

    @patch.object(check, "HTTPSConnection")
    def test_head_only(self, connect):
        conn = connect.return_value
        response = conn.getresponse.return_value
        response.status = 404
        self.assertEqual(check.headers(1408371, 12)[0], 404)
        conn.request.assert_called_once_with("HEAD", "/api/v1/mods/1408371/files/12/download")

    @patch.object(check, "HTTPSConnection")
    def test_redirect_cannot_leave_cdn(self, connect):
        response = connect.return_value.getresponse.return_value
        response.status = 307
        response.getheader.return_value = "https://edge.forgecdn.net.example.org/file"
        with self.assertRaises(ValueError):
            check.headers(1408371, 12)
        self.assertEqual(connect.call_count, 1)

    @patch.object(check, "headers")
    def test_receipt_covers_parent_and_attachments(self, headers):
        with tempfile.TemporaryDirectory() as root:
            directory = Path(root)
            record = {"curseforge": {"project_id": "1408371"}}
            receipt = {"selectedParentID": 1, "parentID": 1, "projectID": 1408371, "files": []}
            for index, kind in enumerate(("artifact", "sources", "evidence"), 1):
                (directory / kind).write_bytes(b"abc")
                record[kind] = {"path": kind, "sha256": hashlib.sha256(b"abc").hexdigest()}
                if index > 1:
                    receipt["files"].append(dict(record[kind], id=index, state="accepted"))
            plan = {"record": record, "parent_file_id": "1", "release": "v1.5.1"}
            (directory / "curseforge-plan.json").write_text(json.dumps(plan))
            saved = directory / "curseforge-action-receipt.json"
            saved.write_text(json.dumps(receipt))
            headers.return_value = (200, '"900150983cd24fb0d6963f7d28e17f72"', "3")
            self.assertEqual(check.verify(directory, directory), 0)
            self.assertEqual([call.args[1] for call in headers.call_args_list], [1, 2, 3])
            headers.return_value = (404, "", "")
            self.assertEqual(check.verify(directory, directory), 2)
            headers.side_effect = [(404, "", ""), (200, '"' + "0" * 32 + '"', "3"), (404, "", "")]
            self.assertEqual(check.verify(directory, directory), 1)
            receipt["files"].pop()
            saved.write_text(json.dumps(receipt))
            with self.assertRaises(ValueError):
                check.verify(directory, directory)

    @patch.object(check, "check_file", return_value=("match", ""))
    def test_resumed_whole_family_validates_parent(self, check_file):
        with tempfile.TemporaryDirectory() as root:
            directory = Path(root)
            artifact = {"path": "mod.jar", "sha256": "a" * 64}
            sources = {"path": "sources.jar", "sha256": "b" * 64}
            record = {"curseforge": {"project_id": "1408371"}, "artifact": artifact, "sources": sources}
            plan = {"record": record, "parent_file_id": "", "release": "v1.5.1"}
            (directory / "curseforge-plan.json").write_text(json.dumps(plan))
            receipt = {"selectedParentID": None, "parentID": 10, "projectID": 1408371, "files": [
                dict(artifact, id=10, state="accepted"), dict(sources, id=11, state="accepted")
            ]}
            saved = directory / "curseforge-action-receipt.json"
            saved.write_text(json.dumps(receipt))
            self.assertEqual(check.verify(directory, directory), 0)
            self.assertEqual([call.args[1] for call in check_file.call_args_list], [10, 11])
            receipt["parentID"] = 11
            saved.write_text(json.dumps(receipt))
            with self.assertRaises(ValueError):
                check.verify(directory, directory)

# Temporary CI routing check for issue 249.

class RoutingProbe(unittest.TestCase):
    def test_required_ci_blocks_failure(self):
        self.fail("Intentional tooling failure for issue 249")

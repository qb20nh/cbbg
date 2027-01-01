import contextlib
import io
import os
import sys
import unittest
from datetime import date, timedelta
from unittest.mock import patch

from workflow_support import ROOT

sys.path.insert(0, str(ROOT / ".github/scripts"))
import storefront_credentials as checks


class StorefrontCredentialsTest(unittest.TestCase):
    def setUp(self):
        self.today = date(2027, 1, 1)
        env = patch.dict(os.environ, {"MODRINTH_TOKEN": "private-m", "CF_API_TOKEN": "private-c"}, clear=True)
        env.start()
        self.addCleanup(env.stop)
        connection = patch.object(checks, "HTTPSConnection")
        self.client = connection.start().return_value
        self.addCleanup(connection.stop)
        self.response = self.client.getresponse.return_value
        self.response.status = 200
        self.response.read.return_value = b'{"id": "user"}'

    def check(self, service="both", success=True):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            result = checks.check(service, self.today)
        self.assertNotIn("private-", output.getvalue())
        self.assertEqual(result, success, output.getvalue())
        return output.getvalue()

    def test_both_authenticated_reads(self):
        self.response.read.side_effect = [b'{"id":"user"}', b'[{"id":123}]']
        self.check()
        mod, cf = self.client.request.call_args_list
        self.assertEqual(mod.args, ("GET", "/v2/user"))
        self.assertEqual(mod.kwargs["headers"]["Authorization"], "private-m")
        self.assertEqual(cf.args, ("GET", "/api/game/versions"))
        self.assertEqual(cf.kwargs["headers"]["X-Api-Token"], "private-c")

    def test_both_failures_reported_without_response_or_exception_details(self):
        self.response.status = 401
        self.response.read.return_value = b"private-m"
        self.client.request.side_effect = [None, TimeoutError("private-c")]
        output = self.check(success=False)
        self.assertIn("401", output)
        self.assertIn("CurseForge", output)

    def test_redirects_denials_and_invalid_success_fail_closed(self):
        for status in (302, 403, 429, 500, 200):
            self.response.status = status
            self.response.read.return_value = b'<html>private-m</html>'
            self.check("modrinth", False)
        self.assertEqual(self.client.request.call_count, 5)
        self.response.read.return_value = b'[]'
        self.check("curseforge", False)

    def test_only_selected_service_requires_a_token(self):
        del os.environ["CF_API_TOKEN"]
        self.check("modrinth")
        self.check("curseforge", False)
        self.check("invalid", False)
        self.assertEqual(self.client.request.call_count, 1)

    def test_expiry_windows(self):
        self.assertIn("::warning::", self.check("modrinth"))
        for days in (31, 30, 14, 7, 1, 0, -1):
            os.environ["MODRINTH_TOKEN_EXPIRES_ON"] = str(self.today + timedelta(days=days))
            output = self.check("modrinth", days > 0)
            self.assertEqual("::warning::" in output, 0 < days <= 30)
        os.environ["MODRINTH_TOKEN_EXPIRES_ON"] = "invalid"
        self.check("modrinth", False)

    def test_publish_gate_precedes_every_upload(self):
        workflows = ROOT / ".github/workflows"
        publish = (workflows / "publish.yml").read_text()
        preflight, matrix = publish.split("\n  preflight:", 1)[1].split("\n  publish:", 1)
        step = preflight.split("- name: Authenticate storefronts")[1].split("- name:")[0]
        self.assertIn("inputs.services", step)
        self.assertNotIn("dry_run", step)
        self.assertNotIn("continue-on-error", step)
        self.assertIn("needs.preflight.result == 'success'", matrix)
        monitor = (workflows / "storefront-credentials.yml").read_text()
        self.assertIn("schedule:", monitor)
        self.assertNotIn("pull_request", monitor)
        for job in (step, monitor):
            self.assertIn("storefront_credentials.py", job)
            for key in ("MODRINTH_TOKEN", "CF_API_TOKEN"):
                self.assertIn("secrets." + key, job)
                self.assertIn("vars." + key + "_EXPIRES_ON", job)

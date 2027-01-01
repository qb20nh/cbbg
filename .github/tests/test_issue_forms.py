"""Exercise the workflow's form-only shortcut with real Git trees."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

import yaml

from workflow_support import ROOT, script


class IssueFormRoutingTest(unittest.TestCase):
    def test_gradle_shortcut_requires_valid_forms_before_emitting_outputs(self):
        command = script("Select catalog targets", ROOT / ".github/workflows/gradle.yml")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            tests = root / ".github/tests"
            tests.mkdir(parents=True)
            for name in ("test_issue_forms.py", "workflow_support.py"):
                shutil.copy(ROOT / ".github/tests" / name, tests)
            forms = root / ".github/ISSUE_TEMPLATE"
            forms.mkdir()
            config = "blank_issues_enabled: false\n"
            form = """name: Bug
description: Report a bug
labels: [bug]
body:
  - type: dropdown
    id: backend
    attributes:
      label: Backend
      options: [OpenGL, Vulkan]
"""
            output = root / "outputs"
            for case, settings, body in [
                ("valid", config, form),
                ("syntax", config, "name: ["),
                ("duplicate config key", config + config, form),
                ("duplicate nested key", config, form.replace("label:", "label: API\n      label:")),
                ("duplicate choice", config, form.replace("Vulkan", "OpenGL")),
            ]:
                with self.subTest(case=case):
                    (forms / "config.yml").write_text(settings)
                    (forms / "2-bug_report.yml").write_text(body)
                    output.write_text("")
                    run = subprocess.run(["bash", "-eo", "pipefail", "-c", command], cwd=root,
                                         env=dict(os.environ, FORMS_ONLY="true", GITHUB_OUTPUT=str(output)),
                                         capture_output=True, text=True)
                    if case == "valid":
                        self.assertEqual(run.returncode, 0, run.stderr)
                        self.assertEqual(output.read_text().splitlines(), [
                            'matrix={"include":[]}', 'build=false', 'core=false', 'tooling=false',
                        ])
                    else:
                        self.assertNotEqual(run.returncode, 0, case)
                        self.assertEqual(output.read_text(), "")

    def test_only_regular_form_changes_take_the_shortcut(self):
        workflows = ROOT / ".github/workflows"

        def step(workflow, job, step_id):
            steps = yaml.safe_load((workflows / workflow).read_text())["jobs"][job]["steps"]
            return next(s for s in steps if s.get("id") == step_id)

        forms = step("gradle.yml", "selection", "forms")
        self.assertEqual(forms, step("codeql.yml", "changes", "forms"))
        self.assertIn("!startsWith(github.head_ref, 'automation/dependabot-major-batch/')", forms["if"])
        scope = step("codeql.yml", "changes", "scope")
        targets = step("gradle.yml", "selection", "targets")
        for consumer in (scope, targets):
            self.assertEqual(consumer["env"]["FORMS_ONLY"], "${{ steps.forms.outputs.only }}")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)

            def git(*args):
                return subprocess.check_output(["git", "-c", "user.name=test", "-c",
                                                "user.email=test@example.org", *args], cwd=root).strip()

            def commit():
                git("add", ".")
                git("commit", "-qm", "test", "--no-gpg-sign")
                return git("rev-parse", "HEAD").decode()

            def selected(before, command=forms["run"], **env):
                output = root / ".git/output"
                output.write_text("")
                subprocess.run(["bash", "-eo", "pipefail", "-c", command], cwd=root, check=True,
                               env=dict(os.environ, BASE_COMMIT=before, GITHUB_OUTPUT=str(output), **env),
                               capture_output=True)
                return output.read_text().strip()

            git("init", "-q")
            helper = Path(".github/scripts/issue_forms_only.py")
            (root / helper).parent.mkdir(parents=True)
            (root / helper).write_bytes((ROOT / helper).read_bytes())
            source = root / "Source.java"
            source.write_text("original")
            base = commit()
            form = root / ".github/ISSUE_TEMPLATE/2-bug_report.yml"
            form.parent.mkdir()
            form.write_text("new")
            added = commit()
            self.assertEqual(selected(base), "only=true")
            self.assertEqual(selected(base, scope["run"], FORMS_ONLY="true"), "java=false")
            self.assertEqual(selected(base, scope["run"], FORMS_ONLY=""), "java=true")
            for invalid in ("", "0" * 40, added):
                self.assertEqual(selected(invalid), "")
            form.write_text("modified")
            commit()
            self.assertEqual(selected(added), "only=true")
            for path in ["Source.java", ".github/workflows/gradle.yml", "build.gradle",
                         ".github/ISSUE_TEMPLATE/nested/file.yml", ".github/ISSUE_TEMPLATE/unknown.yml",
                         "odd\nname.yml", str(helper)]:
                git("restore", "--source", added, "--staged", "--worktree", ".")
                form.write_text("modified")
                other = root / path
                other.parent.mkdir(parents=True, exist_ok=True)
                other.write_text("print('only=true')")
                commit()
                self.assertEqual(selected(added), "", path)
            git("restore", "--source", added, "--staged", "--worktree", ".")
            source.replace(form)
            commit()
            self.assertEqual(selected(added), "")
            git("restore", "--source", added, "--staged", "--worktree", ".")
            form.chmod(0o755)
            git("update-index", "--chmod=+x", str(form.relative_to(root)))
            commit()
            self.assertEqual(selected(added), "")
            form.unlink()
            commit()
            self.assertEqual(selected(added), "")
            form.symlink_to(source)
            commit()
            self.assertEqual(selected(added), "")


class IssueFormLoader(yaml.SafeLoader):
    def construct_mapping(self, node, deep=False):
        mapping = super().construct_mapping(node, deep=deep)
        if len(mapping) != len(node.value):
            raise yaml.constructor.ConstructorError(None, None, "duplicate YAML key", node.start_mark)
        return mapping


class IssueFormValidationTest(unittest.TestCase):
    def test_issue_forms(self):
        directory = ROOT / ".github/ISSUE_TEMPLATE"
        self.assertFalse(directory.is_symlink())
        self.assertFalse((directory / "config.yml").is_symlink())
        config = yaml.load((directory / "config.yml").read_text(), Loader=IssueFormLoader)
        self.assertIsInstance(config["blank_issues_enabled"], bool)
        for link in config.get("contact_links", []):
            self.assertTrue(link["name"] and link["about"] and link["url"].startswith("https://"))

        names = set()
        for path in sorted(directory.glob("*.yml")):
            if path.name == "config.yml":
                continue
            with self.subTest(form=path.name):
                self.assertFalse(path.is_symlink())
                form = yaml.load(path.read_text(), Loader=IssueFormLoader)
                self.assertTrue(form["name"] and form["description"])
                self.assertNotIn(form["name"], names)
                names.add(form["name"])
                if "type" in form:
                    self.assertIn(form["type"], ["Bug", "Feature", "Task"])
                self.assertIsInstance(form["labels"], list)
                self.assertTrue(form["labels"] and all(isinstance(v, str) and v for v in form["labels"]))
                ids = set()
                for field in form["body"]:
                    attrs = field["attributes"]
                    if field["type"] == "markdown":
                        self.assertTrue(attrs["value"])
                        continue
                    self.assertIn(field["type"], ["input", "textarea", "dropdown", "checkboxes"])
                    self.assertRegex(field["id"], r"^[a-zA-Z0-9_-]+$")
                    self.assertNotIn(field["id"], ids)
                    ids.add(field["id"])
                    self.assertTrue(attrs["label"])
                    if field["type"] in ("dropdown", "checkboxes"):
                        self.assertIsInstance(attrs["options"], list)
                        self.assertTrue(attrs["options"])
                    if field["type"] == "dropdown":
                        self.assertEqual(len(set(attrs["options"])), len(attrs["options"]),
                                         f"Duplicate dropdown choice in {field['id']}")
                self.assertTrue(ids)
        self.assertTrue(names)

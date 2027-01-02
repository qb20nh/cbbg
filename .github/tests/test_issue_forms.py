"""Exercise the lightweight CI selector with real Git trees."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

import yaml

from workflow_support import ROOT, script


class MetadataRoutingTest(unittest.TestCase):
    def test_documents_skip_gradle_without_installing_form_dependencies(self):
        command = script("Select catalog targets", ROOT / ".github/workflows/gradle.yml")
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory, "outputs")
            subprocess.run(["bash", "-ec", command], cwd=directory, check=True,
                           env=dict(os.environ, KIND="metadata", GITHUB_OUTPUT=str(output)))
            self.assertEqual(output.read_text().splitlines(), [
                'matrix={"include":[]}', 'build=false', 'core=false', 'tooling=false',
            ])

    def test_tooling_keeps_the_required_plan_and_only_skips_java_on_prs(self):
        select = script("Select catalog targets", ROOT / ".github/workflows/gradle.yml")
        jobs = yaml.safe_load((ROOT / ".github/workflows/codeql.yml").read_text())["jobs"]
        scope = next(step for step in jobs["changes"]["steps"] if step.get("id") == "scope")
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory, "outputs")
            env = dict(os.environ, KIND="tooling", GITHUB_OUTPUT=str(output))
            subprocess.run(["bash", "-ec", select], cwd=directory, check=True, env=env)
            self.assertEqual(output.read_text().splitlines(), [
                'matrix={"include":[]}', 'build=false', 'core=false', 'tooling=true',
            ])
            for event in ("pull_request", "push", "schedule"):
                output.write_text("")
                subprocess.run(["bash", "-ec", scope["run"]], check=True,
                               env=dict(env, GITHUB_EVENT_NAME=event))
                self.assertEqual(output.read_text().strip(), "java=false" if event == "pull_request" else "java=true")

    def test_missing_base_selects_full_gradle_plan(self):
        command = script("Select catalog targets", ROOT / ".github/workflows/gradle.yml")
        with tempfile.TemporaryDirectory() as directory:
            wrapper = Path(directory, "gradlew")
            wrapper.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
            wrapper.chmod(0o755)
            for base in ("", "f" * 40):
                result = subprocess.run(["bash", "-ec", command], cwd=directory, check=True,
                                        env=dict(os.environ, KIND="", BASE_COMMIT=base, GITHUB_OUTPUT="output"),
                                        text=True, capture_output=True)
                self.assertIn("-Pbase=" + "0" * 40, result.stdout.splitlines())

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
                                         env=dict(os.environ, KIND="forms", GITHUB_OUTPUT=str(output)),
                                         capture_output=True, text=True)
                    if case == "valid":
                        self.assertEqual(run.returncode, 0, run.stderr)
                        self.assertEqual(output.read_text().splitlines(), [
                            'matrix={"include":[]}', 'build=false', 'core=false', 'tooling=false',
                        ])
                    else:
                        self.assertNotEqual(run.returncode, 0, case)
                        self.assertEqual(output.read_text(), "")

    def test_only_regular_known_metadata_takes_the_shortcut(self):
        def step(workflow, job, step_id):
            path = ROOT / ".github/workflows" / workflow
            steps = yaml.safe_load(path.read_text())["jobs"][job]["steps"]
            return next(s for s in steps if s.get("id") == step_id)

        selector = step("gradle.yml", "selection", "metadata")
        self.assertEqual(selector, step("codeql.yml", "changes", "metadata"))
        self.assertIn("!startsWith(github.head_ref, 'automation/dependabot-major-batch/')", selector["if"])
        for consumer in (step("codeql.yml", "changes", "scope"), step("gradle.yml", "selection", "targets")):
            self.assertEqual(consumer["env"]["KIND"], "${{ steps.metadata.outputs.kind }}")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)

            def git(*args):
                return subprocess.check_output(["git", "-c", "user.name=test", "-c",
                                                "user.email=test@example.org", *args], cwd=root).strip()

            def commit():
                git("add", ".")
                git("commit", "-qm", "test", "--no-gpg-sign")
                return git("rev-parse", "HEAD").decode()

            def selected(before):
                output = root / ".git/output"
                output.write_text("")
                subprocess.run(["bash", "-eo", "pipefail", "-c", selector["run"]], cwd=root, check=True,
                               env=dict(os.environ, BASE_COMMIT=before, GITHUB_OUTPUT=str(output)),
                               capture_output=True)
                return output.read_text().splitlines()

            def write(path, text="new"):
                file = root / path
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text(text)
                return file

            git("init", "-q")
            helper = ".github/scripts/ci_metadata.py"
            source = write("Source.java")
            readme = write("README.md")
            funding = write(".github/FUNDING.yml", "github: [qb20nh]\n")
            missing = commit()
            write(helper, (ROOT / helper).read_text())
            base = commit()
            metadata = ["lightweight=true", "kind=metadata"]
            forms = ["lightweight=true", "kind=forms"]
            self.assertEqual(selected(missing), [])
            for invalid in ("", "0" * 40, "f" * 40, base, "HEAD", "--help"):
                self.assertEqual(selected(invalid), [])

            for path in ["CONTRIBUTING.md", "SECURITY.md", "build-config/README.md",
                         "build-config/fabric-modern/README.md", "core/README.md", "libraries/README.md",
                         "runtime-locks/README.md", ".github/DEPENDABOT_BATCH.md",
                         "docs/badges/fabric.svg", "docs/badges/forge.svg", "docs/badges/neoforge.svg",
                         "docs/badges/quilt.svg"]:
                write(path)
            readme.write_text("edited")
            funding.write_text("# Sponsor\ngithub: [qb20nh]\n")
            docs = commit()
            self.assertEqual(selected(base), metadata)
            # Same tree as the valid base, but unrelated to the checkout.
            unrelated = git("-c", "commit.gpgsign=false", "commit-tree", base + "^{tree}", "-m", "other").decode()
            self.assertEqual(selected(unrelated), [])
            form = write(".github/ISSUE_TEMPLATE/2-bug_report.yml")
            added = commit()
            self.assertEqual(selected(docs), forms)
            self.assertEqual(selected(base), forms)
            form.write_text("modified")
            commit()
            self.assertEqual(selected(added), forms)

            def restore():
                git("restore", "--source", added, "--staged", "--worktree", ".")

            for path in ["Source.java", ".github/workflows/gradle.yml", "build.gradle", "LICENSE",
                         ".github/ISSUE_TEMPLATE/nested/file.yml", ".github/ISSUE_TEMPLATE/unknown.yml",
                         "odd\nname.yml", helper, "docs/guide/setup.md", "docs/badges/unknown.svg",
                         "core/src/main/resources/README.md", "libraries/CHANGELOG.md", ".github/dependabot.yml",
                         ".github/tests/test_issue_forms.py", "runtime-locks/target.json", ".gitattributes"]:
                restore()
                form.write_text("modified")
                write(path, "print('metadata')")
                commit()
                self.assertEqual(selected(added), [], path)

            restore()
            for path in ["CHANGELOG.md", ".github/workflows/actions.lock", ".github/workflows/verify-actions-lock.yml"]:
                write(path)
            commit()
            self.assertEqual(selected(added), ["kind=java-exempt"])
            form.write_text("modified")
            commit()
            self.assertEqual(selected(added), [])

            # Replay the development and release tooling PRs from #249.
            workflows = ".github/workflows/"
            tests = ".github/tests/"
            scripts = ".github/scripts/"
            for paths in [
                ["CONTRIBUTING.md", workflows + "publish.yml", workflows + "release.yml"],
                [scripts + "storefront_credentials.py", tests + "test_storefront_credentials.py",
                 workflows + "storefront-credentials.yml", workflows + "publish.yml",
                 workflows + "actions.lock", "CONTRIBUTING.md"],
                [tests + name for name in ("test_ci_workflow.py", "test_forge_cache.py",
                                           "test_gradle_modules.py", "test_osv_workflow.py")] +
                [workflows + name for name in ("actions.lock", "osv-scanner.yml", "osv-worker.yml")],
                [tests + "test_candidate_publish_workflow.py", workflows + "actions.lock",
                 workflows + "publish.yml", "CONTRIBUTING.md",
                 "build-logic/src/test/groovy/cbbg/gradle/ReleasePluginTest.groovy"],
                [".github/DEPENDABOT_BATCH.md", scripts + "dependabot_major_batch.py",
                 tests + "test_dependabot_major_batch.py", tests + "test_workflow_routing.py",
                 workflows + "actions.lock", workflows + "dependabot-major-batch.yml", workflows + "release.yml"],
                [workflows + "actions.lock", workflows + "rebuild.yml", "docs/rebuilding-release-jars.md",
                 "scripts/rebuild_jars.py", "scripts/tests/test_rebuild_jars.py"],
                [scripts + "curseforge_etag.py", tests + "test_curseforge_etag.py",
                 workflows + "publish.yml", "CONTRIBUTING.md"],
            ]:
                restore()
                for path in paths:
                    write(path)
                commit()
                self.assertEqual(selected(added), ["lightweight=true", "kind=tooling"], paths)
                source.write_text("changed")
                commit()
                self.assertEqual(selected(added), [], paths)

            restore()
            tool = write("scripts/rebuild_jars.py")
            before = commit()
            tool.rename(root / "scripts/unknown.py")
            commit()
            self.assertEqual(selected(before), [])
            self.assertEqual(selected(added), [])
            (root / "scripts/unknown.py").unlink()
            commit()
            self.assertEqual(selected(before), [])

            for value in ["github: [another]", "github: [qb20nh]\ngithub: [other]",
                          "# comment\rgithub: [other]\ngithub: [qb20nh]", "custom: [https://example.org]"]:
                restore()
                funding.write_text(value)
                invalid_funding = commit()
                self.assertEqual(selected(added), [], value)
                restore()
                commit()
                self.assertEqual(selected(invalid_funding), [], value)

            for path in (readme, form):
                restore()
                source.replace(path)
                commit()
                self.assertEqual(selected(added), [])
                restore()
                path.replace(source)
                commit()
                self.assertEqual(selected(added), [])
                restore()
                path.chmod(0o755)
                git("update-index", "--chmod=+x", str(path.relative_to(root)))
                commit()
                self.assertEqual(selected(added), [])
                restore()
                path.unlink()
                commit()
                self.assertEqual(selected(added), [])
                path.symlink_to(source)
                commit()
                self.assertEqual(selected(added), [])
                path.unlink()
                write(path / "Example.java")
                commit()
                self.assertEqual(selected(added), [])
            restore()
            readme.unlink()
            git("update-index", "--add", "--cacheinfo", "160000", added, "README.md")
            git("commit", "-qm", "gitlink", "--no-gpg-sign")
            self.assertEqual(selected(added), [])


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

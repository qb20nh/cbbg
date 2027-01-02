"""Classify nonempty diffs of known, regular metadata and tooling files."""

import re
import subprocess
import sys


FORMS = {
    b".github/ISSUE_TEMPLATE/" + name
    for name in (
        b"1-crash_report.yml", b"2-bug_report.yml", b"3-feature_request.yml",
        b"4-compatibility_request.yml", b"5-library_report.yml", b"config.yml",
    )
}

DOCUMENTS = {
    b"README.md", b"CONTRIBUTING.md", b"SECURITY.md",
    b"build-config/README.md", b"build-config/fabric-modern/README.md",
    b"core/README.md", b"libraries/README.md", b"runtime-locks/README.md",
    b".github/DEPENDABOT_BATCH.md",
    b"docs/badges/fabric.svg", b"docs/badges/forge.svg",
    b"docs/badges/neoforge.svg", b"docs/badges/quilt.svg",
}

# Preserve the existing Java-only exceptions without skipping Gradle checks.
JAVA_EXEMPT = {
    b"CHANGELOG.md", b".github/workflows/actions.lock", b".github/workflows/verify-actions-lock.yml",
}
# These files are exercised by the tooling job. Never exempt a directory:
# scripts that prepare game inputs and workflows that run Java still need coverage.
TOOLING = {
    b".github/workflows/" + name + b".yml"
    for name in (b"publish", b"release", b"rebuild", b"storefront-credentials",
                 b"osv-scanner", b"osv-worker", b"dependabot-major-batch")
} | {
    b".github/scripts/" + name + b".py"
    for name in (b"storefront_credentials", b"dependabot_major_batch", b"curseforge_etag")
} | {
    b".github/tests/test_" + name + b".py"
    for name in (b"storefront_credentials", b"ci_workflow", b"forge_cache", b"gradle_modules",
                 b"osv_workflow", b"candidate_publish_workflow", b"dependabot_major_batch",
                 b"workflow_routing", b"curseforge_etag")
} | {
    b"build-logic/src/test/groovy/cbbg/gradle/ReleasePluginTest.groovy",
    b"scripts/rebuild_jars.py", b"scripts/tests/test_rebuild_jars.py", b"docs/rebuilding-release-jars.md",
}
FUNDING = b".github/FUNDING.yml"


def known_funding(revision):
    # Only comments and blank lines around the existing sponsor declaration.
    data = subprocess.check_output(["git", "show", revision + ":.github/FUNDING.yml"])
    if any(not re.fullmatch(rb"[ -~]*", line) for line in data.split(b"\n")):
        return False
    return [line.rstrip() for line in data.split(b"\n") if line.strip() and not line.startswith(b"#")] == [
        b"github: [qb20nh]"
    ]


def classify(base):
    # Raw, NUL-delimited records preserve modes, unusual names and both sides of moves.
    diff = subprocess.check_output([
        "git", "diff", "--raw", "-z", "--no-renames", "--ignore-submodules=none",
        base, "HEAD", "--",
    ])
    parts = diff.split(b"\0")
    if not diff or parts.pop() or len(parts) % 2:
        return "full"
    paths = set()
    for header, path in zip(parts[::2], parts[1::2]):
        old, new, _, _, status = header.split()
        if (old, new, status) not in {
            (b":000000", b"100644", b"A"), (b":100644", b"100644", b"M"),
        }:
            return "full"
        paths.add(path)

    if FUNDING in paths and not (known_funding(base) and known_funding("HEAD")):
        return "full"
    if paths <= DOCUMENTS | FORMS | {FUNDING}:
        return "forms" if paths & FORMS else "metadata"
    if paths <= JAVA_EXEMPT:
        return "java-exempt"
    if paths & TOOLING and paths <= TOOLING | DOCUMENTS | JAVA_EXEMPT:
        return "tooling"
    return "full"


if __name__ == "__main__":
    print(classify(sys.argv[1]))

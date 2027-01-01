"""Exit successfully only for a nonempty diff of known, regular issue forms."""

import subprocess
import sys


FORMS = {
    b".github/ISSUE_TEMPLATE/" + name
    for name in (
        b"1-crash_report.yml", b"2-bug_report.yml", b"3-feature_request.yml",
        b"4-compatibility_request.yml", b"5-library_report.yml", b"config.yml",
    )
}


def forms_only(base):
    # Raw, NUL-delimited records preserve modes, unusual names and both sides of moves.
    diff = subprocess.check_output([
        "git", "diff", "--raw", "-z", "--no-renames", "--ignore-submodules=none",
        base, "HEAD", "--",
    ])
    parts = diff.split(b"\0")
    if not diff or parts.pop() or len(parts) % 2:
        return False
    for header, path in zip(parts[::2], parts[1::2]):
        old, new, _, _, status = header.split()
        if path not in FORMS or (old, new, status) not in {
            (b":000000", b"100644", b"A"), (b":100644", b"100644", b"M"),
        }:
            return False
    return True


if __name__ == "__main__":
    sys.exit(0 if forms_only(sys.argv[1]) else 1)

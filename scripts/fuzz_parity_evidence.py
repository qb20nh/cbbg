"""Fuzz duplicate-key rejection in nested release evidence objects."""

import json
from pathlib import Path
import sys
import tempfile

import atheris

with atheris.instrument_imports(include=["parity_evidence"]):
    from parity_evidence import EvidenceError, read_json


def fuzz(data):
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / "receipt.json"
        path.write_bytes(data)
        try:
            read_json(path)
        except (UnicodeDecodeError, json.JSONDecodeError, EvidenceError):
            pass
        check_keys(path, data.decode("utf-8", errors="replace"))


def check_keys(path, key):
    # Equivalent keys can have different JSON spellings, including Unicode escapes.
    escaped = json.dumps(key)
    literal = json.dumps(key, ensure_ascii=False)
    path.write_text(f'{{"target":{{{escaped}:1,{literal}:2}}}}', encoding="utf-8")
    try:
        read_json(path)
    except EvidenceError:
        pass
    else:
        raise AssertionError("Accepted a duplicate evidence key")

    path.write_text(f'{{"target":{{{escaped}:1}},"other":{{{literal}:2}}}}', encoding="utf-8")
    if read_json(path) != {"target": {key: 1}, "other": {key: 2}}:
        raise AssertionError("Changed independent evidence fields")


if __name__ == "__main__":
    atheris.Setup(sys.argv, fuzz)
    atheris.Fuzz()

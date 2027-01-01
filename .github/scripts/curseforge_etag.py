"""Check public CurseForge headers against previously verified upload inputs."""

import argparse
import hashlib
import json
import re
from http.client import HTTPException, HTTPSConnection
from pathlib import Path
from urllib.parse import urljoin, urlsplit


def headers(project, file_id):
    url = f"https://www.curseforge.com/api/v1/mods/{project}/files/{file_id}/download"
    for _ in range(5):
        parts = urlsplit(url)
        if parts.scheme != "https" or parts.netloc not in {
            "www.curseforge.com", "edge.forgecdn.net", "mediafilez.forgecdn.net",
        }:
            raise ValueError("Unexpected CurseForge redirect")
        connection = HTTPSConnection(parts.netloc, timeout=10)
        try:
            connection.request("HEAD", parts.path + ("?" + parts.query if parts.query else ""))
            response = connection.getresponse()
            if response.status not in (301, 302, 303, 307, 308):
                return response.status, response.getheader("ETag", ""), response.getheader("Content-Length", "")
            url = urljoin(url, response.getheader("Location", ""))
        finally:
            connection.close()
    raise ValueError("Too many CurseForge redirects")


def compare(expected, length, tag, size):
    usable_tag = re.fullmatch(r'"[0-9a-fA-F]{32}"', tag)
    usable_size = size.isdecimal()
    if usable_tag and tag[1:-1].lower() != expected:
        return "mismatch"
    if usable_size and int(size) != length:
        return "mismatch"
    return "match" if usable_tag and usable_size else "unverified"


def check_file(project, file_id, path, sha256):
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != sha256:
        raise ValueError("Local SHA-256 mismatch")
    # The CDN currently emits MD5-shaped ETags. This is only a transfer check.
    digest = hashlib.md5(data, usedforsecurity=False).hexdigest()
    try:
        status, tag, size = headers(project, file_id)
    except (HTTPException, OSError) as error:
        return "unverified", type(error).__name__
    if status != 200:
        return "unavailable", f"HTTP {status}"
    result = compare(digest, len(data), tag, size)
    return result, f'expected "{digest}" ({len(data)} bytes), received {tag!r} ({size!r} bytes)'


def verify(directory, assets):
    plan = json.loads((directory / "curseforge-plan.json").read_text())
    receipt = json.loads((directory / "curseforge-action-receipt.json").read_text())
    record = plan["record"]
    project = int(record["curseforge"]["project_id"])
    selected = int(plan["parent_file_id"]) if plan["parent_file_id"] else None
    if project != receipt["projectID"] or selected != receipt["selectedParentID"]:
        raise ValueError("Receipt does not match the upload plan")
    artifact = record["artifact"]
    files = {}
    if selected is not None:
        files[artifact["path"]] = (selected, artifact["sha256"])
    for item in receipt["files"]:
        name = Path(item["path"]).name
        if item["state"] != "accepted" or name in files:
            raise ValueError("Incomplete or duplicate CurseForge receipt")
        files[name] = (int(item["id"]), item["sha256"])
    if files.get(artifact["path"]) != (receipt["parentID"], artifact["sha256"]):
        raise ValueError("Receipt parent does not match the main file")
    if len({file_id for file_id, _ in files.values()}) != len(files):
        raise ValueError("Duplicate CurseForge file ID")
    expected = [record[key] for key in ("artifact", "sources", "evidence") if key in record]
    if len(files) != len(expected):
        raise ValueError("Unexpected number of CurseForge files")
    results = set()
    for entry in expected:
        name = entry["path"]
        file_id, sha256 = files[name]
        if Path(name).name != name or sha256 != entry["sha256"] or file_id <= 0:
            raise ValueError("File does not match the upload plan")
        result, detail = check_file(project, file_id, assets / name, sha256)
        print(f"CurseForge {plan['release']} {name} ({file_id}): {result} {detail}", flush=True)
        results.add(result)
    if "mismatch" in results:
        return 1
    return 0 if results == {"match"} else 2


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("receipts", type=Path)
    parser.add_argument("assets", type=Path)
    args = parser.parse_args()
    raise SystemExit(verify(args.receipts, args.assets))

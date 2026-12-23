#!/usr/bin/env python3
"""Prepare pinned Sopro LiteRT Android audition assets, never qualify inference."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import sys
import tempfile
import time
from urllib.parse import quote, urlsplit
from urllib.error import HTTPError
from urllib.request import urlopen

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from transient_download import retry_transient

MANIFEST = Path(__file__).with_name("sopro_litert_android_assets.json")
REVISION = "a92f0dda86b17e3976756743af3a60fa81f7acc2"
REPOSITORY = "litert-community/sopro-v2-turbo"
BLOCK_BYTES = 1024 * 1024


def verify(path, entry):
    if path.is_symlink() or not path.is_file():
        raise ValueError("Missing or non-regular asset: " + entry["file"])
    if path.stat().st_size != entry["bytes"]:
        raise ValueError("Asset length mismatch: " + entry["file"])
    with path.open("rb") as stream:
        actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if actual != entry["sha256"]:
        raise ValueError("Asset SHA256 mismatch: " + entry["file"])


def destination(root, name):
    relative = PurePosixPath(name)
    if (relative.is_absolute() or not relative.parts or ".." in relative.parts
            or "\\" in name or ":" in name):
        raise ValueError("Unsafe asset path")
    path = root
    for part in relative.parts:
        path = path / part
        if path.is_symlink():
            raise ValueError("Symbolic link in asset path: " + name)
    return path


def stage(root, entry, download=False, opener=urlopen, sleep=time.sleep):
    path = destination(root, entry["file"])
    if path.exists():
        verify(path, entry)
        return
    if not download:
        raise ValueError("Missing asset: " + entry["file"])
    path.parent.mkdir(parents=True, exist_ok=True)
    # Only the immutable publisher revision is used; never download a voice reference.
    source = entry["source"]
    destination(root, source)
    revision = entry.get("revision", REVISION)
    url = "https://huggingface.co/" + REPOSITORY + "/resolve/" + revision + "/" + quote(source, safe="/")
    try:
        retry_transient(lambda: fetch(path, entry, url, opener), entry["file"], sleep=sleep)
    except HTTPError as error:
        raise ValueError(
            "Asset download HTTP " + str(error.code) + " for " + entry["file"]
            + " at revision " + revision + " (" + str(error.reason) + ")"
        ) from error


def fetch(path, entry, url, opener):
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent, prefix=".sopro-", delete=False) as output:
            temporary = Path(output.name)
            received = 0
            with opener(url, timeout=60) as response:
                while True:
                    block = response.read(BLOCK_BYTES)
                    if not block:
                        break
                    received += len(block)
                    if received > entry["bytes"]:
                        # Diagnostics are optional; a bare binary stream still fails closed.
                        headers = getattr(response, "headers", None) or {}
                        geturl = getattr(response, "geturl", None)
                        host = None
                        if callable(geturl):
                            try:
                                host = urlsplit(geturl()).hostname
                            except (TypeError, ValueError):
                                pass
                        raise ValueError(
                            "Asset exceeds pinned length: " + entry["file"]
                            + " (received=" + str(received)
                            + ", expected=" + str(entry["bytes"])
                            + ", content_length=" + str(headers.get("Content-Length"))
                            + ", content_type=" + str(headers.get("Content-Type"))
                            + ", host=" + str(host)
                            + ")"
                        )
                    output.write(block)
        verify(temporary, entry)
        # A concurrent installation may have won; do not overwrite it.
        try:
            os.link(temporary, path)
        except FileExistsError:
            verify(path, entry)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def validate_manifest(manifest):
    if (manifest.get("schema") != "sopro-litert-android-candidate-v1"
            or manifest.get("revision") != REVISION
            or manifest.get("repository") != REPOSITORY
            or manifest.get("candidate_only") is not True
            or manifest.get("reference_included") is not False):
        raise ValueError("Unexpected Sopro candidate manifest")
    files = manifest["files"]
    if len(files) != 21 or len({entry["file"] for entry in files}) != 21:
        raise ValueError("Incomplete or duplicate asset inventory")
    for entry in files:
        revision = entry.get("revision", REVISION)
        if (not isinstance(revision, str) or len(revision) != 40
                or any(c not in "0123456789abcdef" for c in revision)):
            raise ValueError("Invalid candidate asset revision")
    if any(type(entry["bytes"]) is not int or entry["bytes"] <= 0
           or len(entry["sha256"]) != 64
           or any(c not in "0123456789abcdef" for c in entry["sha256"])
           or entry["file"].lower().endswith(".wav") or entry["source"].lower().endswith(".wav")
           for entry in files):
        raise ValueError("Invalid candidate asset metadata")
    return files


def asset_revisions(files):
    return {entry["file"]: entry.get("revision", REVISION) for entry in files}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--asset-dir", required=True, type=Path)
    parser.add_argument("--download", action="store_true", help="Explicitly download missing pinned assets")
    args = parser.parse_args()
    files = validate_manifest(json.loads(MANIFEST.read_text(encoding="utf-8")))
    root = args.asset_dir.resolve()
    if args.download:
        root.mkdir(parents=True, exist_ok=True)
    for entry in files:
        stage(root, entry, args.download)
    print(json.dumps({
        "schema": "sopro-litert-android-preflight-v1",
        "asset_integrity": "VERIFIED",
        "revision": REVISION,
        "asset_revisions": asset_revisions(files),
        "files": len(files),
        "bytes": sum(entry["bytes"] for entry in files),
        "reference": "NOT_INCLUDED",
        "inference": "NOT_TESTED",
        "android_playback": "NOT_TESTED",
        "accent_quality": "NOT_TESTED",
        "candidate_only": True,
    }, indent=2))


if __name__ == "__main__":
    main()

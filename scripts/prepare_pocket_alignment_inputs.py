#!/usr/bin/env python3
"""Fetch pinned acoustic weights and public references; never replace a digest on failure."""

import argparse
import csv
import hashlib
import io
import json
from pathlib import Path
import tarfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "scripts/testdata/pocket-forced-alignment-inputs.json"
CHUNK = 1024 * 1024


def digest(path):
    value = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(CHUNK), b""):
            value.update(block)
    return value.hexdigest()


def verified(path, expected_bytes, expected_sha256):
    return path.is_file() and path.stat().st_size == expected_bytes and digest(path) == expected_sha256


def fetch(url, destination, expected_bytes, expected_sha256, opener=urllib.request.urlopen):
    if verified(destination, expected_bytes, expected_sha256):
        return
    destination.parent.mkdir(parents=True, exist_ok=True)
    partial = destination.with_name(destination.name + ".part")
    count = 0
    value = hashlib.sha256()
    try:
        with opener(url, timeout=90) as source, partial.open("wb") as output:
            while block := source.read(min(CHUNK, expected_bytes - count + 1)):
                count += len(block)
                if count > expected_bytes:
                    raise ValueError("Pinned download exceeds its byte limit")
                value.update(block)
                output.write(block)
        if count != expected_bytes or value.hexdigest() != expected_sha256:
            raise ValueError("Pinned download failed size or SHA-256 verification")
        partial.replace(destination)
    finally:
        partial.unlink(missing_ok=True)


class BoundedArchive:
    def __init__(self, source, limit):
        self.source = source
        self.remaining = limit

    def read(self, size=-1):
        size = min(CHUNK if size < 0 else size, self.remaining + 1)
        block = self.source.read(size)
        self.remaining -= len(block)
        if self.remaining < 0:
            raise ValueError("Archive exceeds its pinned transfer size")
        return block


def fetch_recordings(language, output, opener=urllib.request.urlopen):
    output.mkdir(parents=True, exist_ok=True)
    expected = {record["archive_member"]: record for record in language["recordings"]}
    for record in expected.values():
        name = record["file"]
        if Path(name).name != name or not name.endswith(".wav"):
            raise ValueError("Fixture destination must be a WAV basename")
    missing = {
        member: record for member, record in expected.items()
        if not verified(output / record["file"], record["bytes"], record["sha256"])
    }
    if not missing:
        return
    # Stream only enough of the immutable archive to obtain the selected members.
    # Each WAV is independently hashed; this does not claim a whole-archive hash.
    with opener(language["archive_url"], timeout=90) as source:
        with tarfile.open(fileobj=BoundedArchive(source, language["archive_bytes"]), mode="r|gz") as archive:
            for member in archive:
                record = missing.get(member.name)
                if record is None:
                    continue
                if not member.isfile() or member.size != record["bytes"]:
                    raise ValueError("Fixture member differs from its pinned type or size")
                data = archive.extractfile(member).read(record["bytes"] + 1)
                if len(data) != record["bytes"] or hashlib.sha256(data).hexdigest() != record["sha256"]:
                    raise ValueError("Fixture member failed SHA-256 verification")
                target = output / record["file"]
                partial = target.with_name(target.name + ".part")
                try:
                    partial.write_bytes(data)
                    partial.replace(target)
                finally:
                    partial.unlink(missing_ok=True)
                del missing[member.name]
                if not missing:
                    break
    if missing:
        raise ValueError("Archive did not contain every pinned fixture")


def verify_transcripts(language, opener=urllib.request.urlopen):
    with opener(language["transcript_url"], timeout=90) as source:
        data = source.read(4 * CHUNK + 1)
    if len(data) > 4 * CHUNK or hashlib.sha256(data).hexdigest() != language["transcript_sha256"]:
        raise ValueError("Publisher transcript failed SHA-256 verification")
    rows = {row[1]: row for row in csv.reader(io.StringIO(data.decode("utf-8")), delimiter="\t", quoting=csv.QUOTE_NONE)}
    for record in language["recordings"]:
        row = rows.get(Path(record["archive_member"]).name)
        if row is None or row[3] != record["text"] or row[2] != record["raw_text"]:
            raise ValueError("Fixture transcript differs from its publisher reference")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", required=True, type=Path)
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--fixtures-only", action="store_true")
    group.add_argument("--models-only", action="store_true")
    args = parser.parse_args()
    spec = json.loads(MANIFEST.read_text())
    if not args.fixtures_only:
        for model in spec["models"]["files"]:
            fetch(spec["models"]["base_url"] + model["name"], args.output_dir / "model" / model["name"], model["bytes"], model["sha256"])
            print("Verified", model["name"], flush=True)
    if not args.models_only:
        for language in spec["dataset"]["languages"]:
            verify_transcripts(language)
            fetch_recordings(language, args.output_dir / "fixtures")
            print("Verified", language["language"], len(language["recordings"]), "publisher recordings", flush=True)
    args.output_dir.mkdir(parents=True, exist_ok=True)
    (args.output_dir / "inputs.json").write_bytes(MANIFEST.read_bytes())


if __name__ == "__main__":
    main()

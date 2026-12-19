#!/usr/bin/env python3
"""Prepare the pinned native ASR archives and audited QNN headers for offline builds."""

import argparse
from datetime import timezone
from email.utils import parsedate_to_datetime
import hashlib
import importlib.util
import json
import math
from pathlib import Path
import tempfile
import time
import urllib.error
import urllib.request

HERE = Path(__file__).resolve().parent
MANIFEST = HERE / "streaming_asr_dependencies.json"

DOWNLOAD_ATTEMPTS = 4
MAX_RETRY_DELAY_SECONDS = 60
RETRYABLE_HTTP_CODES = {408, 429, 500, 502, 503, 504}


def retry_delay(error, attempt):
    """Return a safe wait, or None if the server minimum exceeds our wait budget."""
    retry_after = error.headers.get("Retry-After") if error.headers else None
    if retry_after:
        try:
            header = retry_after.strip()
            if header.isascii() and header.isdecimal():
                digits = header.lstrip("0") or "0"
                # Do not turn a large, valid minimum into a short fallback when
                # integer parsing exceeds Python's digit limit.
                if len(digits) > len(str(MAX_RETRY_DELAY_SECONDS)):
                    return None
                delay = int(digits)
            else:
                retry_at = parsedate_to_datetime(header)
                if retry_at.tzinfo is None:
                    retry_at = retry_at.replace(tzinfo=timezone.utc)
                delay = max(0, math.ceil(retry_at.timestamp() - time.time()))
            return delay if delay <= MAX_RETRY_DELAY_SECONDS else None
        except (OverflowError, TypeError, ValueError):
            pass
    return min(MAX_RETRY_DELAY_SECONDS, 2 ** (attempt + 1))


def digest(path):
    result = hashlib.sha256()
    with path.open("rb") as source:
        for data in iter(lambda: source.read(1024 * 1024), b""):
            result.update(data)
    return result.hexdigest()


def checked_download(record, target):
    if target.is_file() and target.stat().st_size == record["bytes"] and digest(target) == record["sha256"]:
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="asr-dependency-", dir=target.parent) as temporary:
        path = Path(temporary) / "download"
        for attempt in range(DOWNLOAD_ATTEMPTS):
            try:
                with path.open("wb") as output, urllib.request.urlopen(record["url"], timeout=60) as source:
                    received = 0
                    while data := source.read(64 * 1024):
                        received += len(data)
                        if received > record["bytes"]:
                            raise ValueError("Native ASR dependency exceeded its pinned byte count")
                        output.write(data)
                break
            except urllib.error.HTTPError as error:
                if error.code not in RETRYABLE_HTTP_CODES or attempt + 1 == DOWNLOAD_ATTEMPTS:
                    raise
                delay = retry_delay(error, attempt)
                if delay is None:
                    # The bounded preparer must defer instead of retrying before
                    # the server's advertised minimum. Preserve its HTTP error.
                    raise
                error.close()
                time.sleep(delay)
            except urllib.error.URLError:
                if attempt + 1 == DOWNLOAD_ATTEMPTS:
                    raise
                time.sleep(min(MAX_RETRY_DELAY_SECONDS, 2 ** (attempt + 1)))
        if received != record["bytes"] or digest(path) != record["sha256"]:
            raise ValueError("Native ASR dependency differs from the immutable pin")
        # Same-filesystem replacement keeps partial bytes invisible to readers.
        path.replace(target)


def prepare(output, qnn_manifest):
    spec = importlib.util.spec_from_file_location("asr_qnn_headers", HERE / "prepare_asr_qnn_headers.py")
    headers = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(headers)
    # Reject a host-library or mismatched SDK manifest before downloading any
    # archives or trusting an existing header cache.
    version = headers.sdk_manifest(qnn_manifest)["dispatchBuild"]["qairtSdkVersion"]
    records = json.loads(MANIFEST.read_text())["dependencies"]
    for record in records:
        if Path(record["file"]).name != record["file"]:
            raise ValueError("Invalid ASR dependency filename")
        checked_download(record, output / record["file"])
    headers.prepare(qnn_manifest, output / ("asr-qairt-" + version))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--qnn-manifest", required=True, type=Path)
    arguments = parser.parse_args()
    prepare(arguments.output.resolve(), arguments.qnn_manifest.resolve())

#!/usr/bin/env python3
"""Restore only the immutable blob closure consumed by two existing unit suites."""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess


ROOT = Path("/workspace/scratch/4247bb0f2d63/repo")
EVIDENCE = ROOT / "docs/repairs/evidence/ux-enhancements-2026-12-14/history-fixtures"
SOURCES = (
    Path("/workspace/scratch/9177de7961b6/repo"),
    Path("/workspace/scratch/49559c8e4331/repo"),
)
EXPECTED_ORIGIN = "https://github.com/tailscale-signin/GPT_Mobile_AI-improved.git"
PRIOR = "docs/repairs/evidence/diagnostic-intelligence-2026-12-14-1435/history-fixtures/recovery-provenance.json"
ENV = {key: value for key, value in os.environ.items() if not key.startswith(("GIT_", "GITLEAKS_"))}
ENV.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull, GIT_NO_LAZY_FETCH="1")


def git(root: Path, *args: str, data: bytes | None = None) -> bytes:
    result = subprocess.run(["git", *args], cwd=root, env=ENV, input=data, capture_output=True, timeout=20)
    if result.returncode:
        raise RuntimeError("Exact Git object operation failed: " + args[0])
    return result.stdout


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def metadata(root: Path, oid: str):
    result = git(root, "cat-file", "--batch-check=%(objectname) %(objecttype) %(objectsize)", data=(oid + "\n").encode()).decode().strip()
    if result == oid + " missing":
        return None
    identity, kind, size = result.split()
    if identity != oid or kind != "blob":
        raise ValueError("Unexpected fixture object identity/type")
    return int(size)


def identity_snapshot():
    index = Path(git(ROOT, "rev-parse", "--git-path", "index").decode().strip())
    if not index.is_absolute():
        index = ROOT / index
    return {
        "head": git(ROOT, "rev-parse", "HEAD").decode().strip(),
        "refs_sha256": sha(git(ROOT, "for-each-ref", "--format=%(refname) %(objectname)")),
        "index_sha256": sha(index.read_bytes()),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--restore", action="store_true")
    args = parser.parse_args()
    EVIDENCE.mkdir(parents=True, exist_ok=True)
    if git(ROOT, "remote", "get-url", "origin").decode().strip() != EXPECTED_ORIGIN:
        raise ValueError("Target origin does not match the authorized repository")
    sources = []
    for root in SOURCES:
        if not root.is_dir():
            continue
        origin = git(root, "remote", "get-url", "origin").decode().strip()
        if origin != EXPECTED_ORIGIN:
            raise ValueError("Source origin does not match the authorized repository")
        sources.append({"path": str(root), "remote": origin, "head": git(root, "rev-parse", "HEAD").decode().strip()})
    spec = importlib.util.spec_from_file_location("fixture_pins", ROOT / "scripts/test_gitleaks_model_pin.py")
    pins = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(pins)
    registered = pins._recovery_pins.object_limits(ROOT)
    for oid, size in pins.RELEASE_153_OBJECT_SIZES.items():
        if oid in registered and registered[oid] != size:
            raise ValueError("Conflicting immutable registered sizes")
        registered[oid] = size
    prior = {row["oid"]: row for row in json.loads((ROOT / PRIOR).read_text())["objects"]}
    before = identity_snapshot()
    rows = {}
    payloads = {}

    def verified_reader(oid: str, kind: str) -> bytes:
        if kind != "blob" or len(oid) != 40 or any(c not in "0123456789abcdef" for c in oid):
            raise ValueError("Only exact immutable blob identities are accepted")
        if oid in payloads:
            return payloads[oid]
        target_size = metadata(ROOT, oid)
        selected = ROOT if target_size is not None else None
        size = target_size
        if selected is None:
            for source in sources:
                candidate = Path(source["path"])
                size = metadata(candidate, oid)
                if size is not None:
                    selected = candidate
                    break
        if selected is None:
            raise ValueError("Required immutable blob is unavailable: " + oid)
        expected_size = registered.get(oid)
        limit = expected_size if expected_size is not None else 2 * 1024 * 1024
        if size > limit or expected_size is not None and size != expected_size:
            raise ValueError("Fixture blob exceeds its immutable registered bound")
        raw = git(selected, "cat-file", "blob", oid)
        computed = hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest()
        if len(raw) != size or computed != oid:
            raise ValueError("Fixture blob content identity failed")
        if oid in prior and (len(raw) != prior[oid]["bytes"] or sha(raw) != prior[oid]["sha256"]):
            raise ValueError("Fixture blob differs from prior verified provenance")
        rows[oid] = {
            "oid": oid, "type": "blob", "bytes": len(raw), "sha256": sha(raw),
            "registered_size": expected_size, "registered_size_checked": expected_size is not None,
            "prior_provenance_checked": oid in prior, "source_repository": str(selected),
            "missing_before": target_size is None, "restored": False,
        }
        payloads[oid] = raw
        return raw

    # The original closure verifier retains every declaration/checksum check.
    # Its reader is supplied only with verified bytes from matching-origin stores.
    # Tests below are separate fresh processes and use their normal Git reader.
    pins.verified_public_object = verified_reader
    closure = pins.architecture_history_fixture_objects()
    if set(closure) != set(payloads):
        raise ValueError("Discovered closure differs from the reader's exact access set")
    restored = []
    if args.restore:
        for oid in sorted(closure):
            if not rows[oid]["missing_before"]:
                continue
            actual = git(ROOT, "hash-object", "-t", "blob", "-w", "--stdin", data=closure[oid]).decode().strip()
            if actual != oid or metadata(ROOT, oid) != len(closure[oid]):
                raise ValueError("Written object identity differs from verified bytes")
            rows[oid]["restored"] = True
            restored.append(oid)
    after = identity_snapshot()
    paths = [
        "scripts/test_gitleaks_model_pin.py", "scripts/architecture_public_pins.py",
        "scripts/recovery_public_declarations.py", "scripts/tests/test_gitleaks_method_label.py",
        "scripts/tests/test_recovery_public_declarations.py", pins.ARCHITECTURE_PROVENANCE_PATH,
        *pins._recovery_pins.FIXTURE_INPUTS[1:], ".gitleaks.toml", PRIOR,
    ]
    receipt = {
        "operation": "restore" if args.restore else "plan", "target_repository": str(ROOT),
        "target_remote": EXPECTED_ORIGIN, "sources": sources,
        "method": "Original architecture/recovery/release fixture verifier discovers the exact blob closure. Reader verifies object type, exact Git blob SHA-1, registered size where provided and retained provenance SHA-256/size before any writes. Only missing verified bytes are written through git hash-object -t blob -w --stdin. No fetch, refs, index, tests, pins or scanner configuration changes.",
        "fetched_refs": [], "closure_count": len(closure),
        "missing_count": sum(row["missing_before"] for row in rows.values()), "restored_count": len(restored),
        "total_restored_bytes": sum(rows[oid]["bytes"] for oid in restored),
        "objects": [rows[oid] for oid in sorted(rows)],
        "target_state_before": before, "target_state_after": after,
        "target_refs_index_unchanged": before == after,
        "fixture_input_sha256": {path: sha((ROOT / path).read_bytes()) for path in paths},
        "runner_sha256": sha(Path(__file__).read_bytes()),
    }
    (EVIDENCE / ("recovery-provenance.json" if args.restore else "recovery-plan.json")).write_text(json.dumps(receipt, indent=2) + "\n")
    print(json.dumps({key: receipt[key] for key in ("operation", "closure_count", "missing_count", "restored_count", "total_restored_bytes", "target_refs_index_unchanged")}))
    if before != after:
        raise RuntimeError("Concurrent repository ref/index change observed; inspect the receipt")


if __name__ == "__main__":
    main()

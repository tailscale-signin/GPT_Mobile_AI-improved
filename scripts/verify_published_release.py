#!/usr/bin/env python3
"""Read-only reconciliation of a release tag and every required uploaded asset."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

from release_evidence import artifact_inventory, immutable_sha, verify_uploaded_release


MAX_RELEASE_PAGES = 100


def gh_json(*arguments):
    try:
        return json.loads(subprocess.check_output(["gh", *arguments], text=True, stderr=subprocess.PIPE, timeout=90))
    except subprocess.CalledProcessError as error:
        match = re.search(r"\(HTTP ([1-5][0-9]{2})\)\s*$", error.stderr or "")
        status = match.group(1) if match else "unknown"
        resource = "release" if any("/releases" in arg for arg in arguments) else "commit" if any("/commits/" in arg for arg in arguments) else "other"
        print(f"Release verification read failed: resource={resource} http_status={status} exit_code={error.returncode}", file=sys.stderr)
        raise


def is_not_found(error):
    return isinstance(error.stderr, str) and re.search(r"\(HTTP 404\)\s*$", error.stderr) is not None


def release_identity(release, tag, source, expected_id=None):
    if (not isinstance(release, dict) or type(release.get("id")) is not int or release["id"] <= 0
            or (expected_id is not None and release["id"] != expected_id)
            or release.get("tag_name") != tag or type(release.get("draft")) is not bool):
        raise ValueError("Release identity does not match the verified tag")
    if release["draft"] and release.get("target_commitish") != source:
        raise ValueError("Draft release does not target the verified immutable source commit")
    return release["id"]


def resolve_release(root, tag, source, *, release_id=None, published=False):
    """Resolve drafts through the authorized collection; tag lookup is published-only."""
    if release_id is not None:
        if type(release_id) is not int or release_id <= 0:
            raise ValueError("Expected a positive release ID")
        release = gh_json("api", f"{root}/releases/{release_id}")
    else:
        try:
            release = gh_json("api", root + "/releases/tags/" + tag)
        except subprocess.CalledProcessError as error:
            if published or not is_not_found(error):
                raise
            # The tag endpoint cannot find a draft, including after a lost
            # creation acknowledgement. Read every bounded page to rule out
            # duplicate tag identities before selecting a candidate.
            matches = []
            for page in range(1, MAX_RELEASE_PAGES + 1):
                rows = gh_json("api", f"{root}/releases?per_page=100&page={page}")
                if not isinstance(rows, list) or len(rows) > 100 or any(not isinstance(row, dict) for row in rows):
                    raise ValueError("Invalid release collection page")
                matches.extend(row for row in rows if row.get("tag_name") == tag)
                if len(matches) > 1:
                    raise ValueError("Multiple release identities use the verified tag")
                if len(rows) < 100:
                    break
            else:
                raise ValueError("Release lookup is incomplete; reconcile using an explicit release ID")
            if not matches:
                raise ValueError("No accessible release matches the verified tag")
            release_id = release_identity(matches[0], tag, source)
            release = gh_json("api", f"{root}/releases/{release_id}")
    identity = release_identity(release, tag, source, release_id)
    if published:
        if release["draft"] or not release.get("published_at"):
            raise ValueError("The release is not published")
        if release_id is not None:
            tagged = gh_json("api", root + "/releases/tags/" + tag)
            release_identity(tagged, tag, source, identity)
            if tagged["draft"] or not tagged.get("published_at"):
                raise ValueError("The release tag is not published")
    return release


def verify_asset_attestations(directory, assets, repository, source, signer_workflow):
    """Trust the CLI's signature/certificate verifier, pinned to repository, workflow and commit."""
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/\.github/workflows/[A-Za-z0-9_.-]+\.ya?ml", signer_workflow):
        raise ValueError("A complete trusted signer workflow path is required")
    if not signer_workflow.startswith(repository + "/"):
        raise ValueError("Signer workflow must belong to the selected repository")
    version = subprocess.check_output(["gh", "--version"], text=True, stderr=subprocess.PIPE, timeout=30)
    match = re.search(r"gh version ([0-9]+)\.([0-9]+)\.([0-9]+)", version)
    if not match or tuple(map(int, match.groups())) < (2, 102, 0):
        raise ValueError("GitHub CLI 2.102.0 or newer is required for exact signer-workflow verification")
    receipts = []
    for asset in assets:
        name = asset["name"]
        if Path(name).name != name or not re.fullmatch(r"[A-Za-z0-9_.+-]+", name):
            raise ValueError("Unsafe attestation asset name")
        command = ["gh", "attestation", "verify", str(directory / name), "--repo", repository,
                   "--signer-workflow", signer_workflow, "--source-digest", immutable_sha(source),
                   "--signer-digest", immutable_sha(source), "--deny-self-hosted-runners", "--format", "json"]
        try:
            verified = json.loads(subprocess.check_output(command, text=True, stderr=subprocess.PIPE, timeout=180))
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
            raise ValueError("Asset attestation verification failed; publication remains blocked: " + name) from None
        if not isinstance(verified, list) or not verified or any(not isinstance(item.get("verificationResult"), dict) for item in verified if isinstance(item, dict)) or any(not isinstance(item, dict) for item in verified):
            raise ValueError("No verified attestation result for " + name)
        receipts.append({"name": name, "sha256": asset["sha256"], "bytes": asset["bytes"],
                         "sourceSha": source, "signerWorkflow": signer_workflow,
                         "verification": "SIGNATURE_CERTIFICATE_SOURCE_AND_SIGNER_VERIFIED"})
    return receipts


def resolve_tag_commit(root, tag, source, release, *, published):
    """Treat only a confirmed missing draft tag as pending, not a commits/422."""
    full_ref = "refs/tags/" + tag
    ref = root + "/git/ref/tags/" + tag
    try:
        reference = gh_json("api", ref)
    except subprocess.CalledProcessError as error:
        if (published or not is_not_found(error)
                or release.get("draft") is not True or release.get("target_commitish") != source):
            raise
        # GitHub's commits/<tag> endpoint can report HTTP 422 before a draft
        # release materializes the ref. Confirm absence through the Git refs
        # endpoint and separately prove the immutable source commit exists.
        target = gh_json("api", root + "/commits/" + source)
        if not isinstance(target, dict) or immutable_sha(target.get("sha", "")) != source:
            raise ValueError("Draft release source commit cannot be verified")
        return None
    if not isinstance(reference, dict) or reference.get("ref") != full_ref:
        raise ValueError("Tag ref identity differs from the release tag")
    target = reference.get("object")
    if not isinstance(target, dict) or target.get("type") not in ("commit", "tag"):
        raise ValueError("Git tag reference does not identify a commit or annotated tag")
    target_sha = immutable_sha(target.get("sha", ""))
    # The full ref avoids branch-name ambiguity and still peels annotated
    # tags. A failure here must not fall back to a draft's target.
    commit = gh_json("api", root + "/commits/" + full_ref)
    if not isinstance(commit, dict):
        raise ValueError("Invalid release tag commit response")
    resolved = immutable_sha(commit.get("sha", ""))
    if target["type"] == "commit" and resolved != target_sha:
        raise ValueError("Git tag reference changed while resolving its commit")
    return resolved


def required_asset_inventory(release, names):
    rows = release.get("assets", [])
    remote = {row.get("name"): row for row in rows}
    if len(remote) != len(rows):
        raise ValueError("Duplicate release asset names")
    selected = {}
    ids = set()
    for name in names:
        row = remote.get(name, {})
        asset_id, size = row.get("id"), row.get("size")
        if type(size) is not int or size <= 0:
            raise ValueError("Missing or mismatched asset size: " + name)
        if type(asset_id) is not int or asset_id <= 0 or asset_id in ids or row.get("state") != "uploaded":
            raise ValueError("Missing or ambiguous uploaded asset identity: " + name)
        ids.add(asset_id)
        selected[name] = {"id": asset_id, "size": size, "digest": row.get("digest")}
    return selected


def notes_digest(body):
    if not isinstance(body, str) or not body.strip():
        raise ValueError("Release notes are missing")
    normalized = body.replace("\r\n", "\n").rstrip("\n")
    return hashlib.sha256(normalized.encode("utf-8")).hexdigest()


def main(argv=None, *, publication_attempt=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repository", required=True)
    parser.add_argument("--artifacts", type=Path, required=True)
    parser.add_argument("--release-id", type=int, help="Pin a previously verified release identity")
    parser.add_argument("--published", action="store_true")
    parser.add_argument("--signer-workflow", help="Require cryptographically verified asset provenance from this exact workflow")
    parser.add_argument("--expected-notes", type=Path, help="Require the rendered candidate notes on both release reads")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", args.repository):
        parser.error("Expected an owner/repository identity")
    provenance_path = args.artifacts / "provenance.json"
    provenance = json.loads(provenance_path.read_text())
    source = immutable_sha(provenance.get("commit", ""))
    tag = provenance["tag"]
    if not re.fullmatch(r"v[0-9A-Za-z_.+-]{1,100}", tag):
        raise ValueError("Unexpected release tag")
    root = "repos/" + args.repository
    release = resolve_release(root, tag, source, release_id=args.release_id, published=args.published)
    expected_notes = notes_digest(args.expected_notes.read_text(encoding="utf-8")) if args.expected_notes else None
    if expected_notes and notes_digest(release.get("body")) != expected_notes:
        raise ValueError("Release notes differ from the candidate")
    sha = resolve_tag_commit(root, tag, source, release, published=args.published)
    if sha is not None and sha != source:
        raise ValueError("Release tag does not identify the verified source commit")
    names = [item["name"] for item in provenance["assets"]] + ["provenance.json", "SHA256SUMS.txt"]
    if any(Path(name).name != name or not re.fullmatch(r"[A-Za-z0-9_.+-]+", name) for name in names):
        raise ValueError("Unsafe asset filename")
    if len(names) != len(set(names)):
        raise ValueError("Duplicate required asset")
    remote = required_asset_inventory(release, names)
    for name, asset in remote.items():
        local = args.artifacts / name
        if not local.is_file() or asset["size"] != local.stat().st_size:
            raise ValueError("Missing or mismatched asset size: " + name)
    required_space = sum(remote[name]["size"] for name in names)
    if shutil.disk_usage(tempfile.gettempdir()).free < required_space + 64 * 1024 * 1024:
        raise ValueError("Insufficient space to verify release asset bytes")
    with tempfile.TemporaryDirectory(prefix="release-verification-") as folder:
        downloaded = Path(folder)
        for name in names:
            # Stream the exact asset's bytes; do not resolve the mutable tag
            # again or retain whole APK/AAB files in process memory.
            with (downloaded / name).open("wb") as output:
                subprocess.run(["gh", "api", f"{root}/releases/assets/{remote[name]['id']}",
                                "--header", "Accept: application/octet-stream"],
                               stdout=output, check=True, timeout=600)
        for name in ("provenance.json", "SHA256SUMS.txt"):
            if (downloaded / name).read_bytes() != (args.artifacts / name).read_bytes():
                raise ValueError("Published provenance or checksum manifest does not match the verified build")
        assets = artifact_inventory([downloaded / name for name in names[:-2]])
        attested = verify_asset_attestations(downloaded, assets, args.repository, source, args.signer_workflow) if args.signer_workflow else []
        # Downloads and signer checks can take minutes. Read GitHub again before
        # issuing the receipt, ignoring volatile counters such as download_count.
        current = resolve_release(root, tag, source, release_id=release["id"], published=args.published)
        if current["draft"] != release["draft"] or required_asset_inventory(current, names) != remote:
            raise ValueError("Release or required assets changed during verification")
        if expected_notes and notes_digest(current.get("body")) != expected_notes:
            raise ValueError("Release notes changed during verification")
        current_sha = resolve_tag_commit(root, tag, source, current, published=args.published)
        result = verify_uploaded_release(current, provenance, current_sha, assets, published=args.published)
        if expected_notes:
            result["releaseNotesSha256"] = expected_notes
        result["draft"] = current["draft"]
        if attempt := publication_attempt or os.environ.get("PUBLICATION_ATTEMPT"):
            if not re.fullmatch(r"[0-9a-f]{32}", attempt):
                raise ValueError("Invalid release attempt identifier")
            result["publicationAttempt"] = attempt
        result["assetIds"] = {name: row["id"] for name, row in remote.items()}
        result["assetSourceVerified"] = bool(attested) and len(attested) == len(assets)
        result["assetAttestations"] = attested
        result["workflowRun"] = provenance.get("workflowRun")
        result["workflowAttempt"] = provenance.get("workflowAttempt")
        result["verificationScope"] = "DOWNLOADED_BYTES_AND_TRUSTED_BUILD_ATTESTATIONS" if attested else "DOWNLOADED_BYTES_AGAINST_LOCAL_BUILD_MANIFEST"
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + "\n")
    if argv is None:
        print(result["status"] + " for " + provenance["commit"])


if __name__ == "__main__":
    main()

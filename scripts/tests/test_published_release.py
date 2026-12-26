"""Reconcile a real draft identity before publishing its verified assets."""
import contextlib
import copy
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import release_evidence
import verify_published_release as verifier


SHA = "a" * 40
ROOT = "repos/owner/repo"
TAG = "v1.2.3"


def not_found():
    return subprocess.CalledProcessError(1, ["gh", "api"], stderr="gh: Not Found (HTTP 404)")


class PublishedReleaseTest(unittest.TestCase):
    def test_safe_http_diagnostics_do_not_disclose_stderr(self):
        stderr = io.StringIO()
        error = subprocess.CalledProcessError(1, ["gh", "api"], stderr="private credential example (HTTP 403)")
        with patch.object(verifier.subprocess, "check_output", side_effect=error), contextlib.redirect_stderr(stderr):
            with self.assertRaises(subprocess.CalledProcessError):
                verifier.gh_json("api", ROOT + "/commits/" + TAG)
        self.assertIn("http_status=403", stderr.getvalue())
        self.assertNotIn("private credential", stderr.getvalue())

    def test_attestations_pin_exact_source_and_workflow_and_reject_empty_results(self):
        commands = []
        def execute(command, **options):
            commands.append(command)
            return "gh version 2.102.0" if command[1] == "--version" else '[{"verificationResult":{"statement":{}}}]'
        assets = [{"name": "app.apk", "sha256": "b" * 64, "bytes": 10}]
        signer = "owner/repo/.github/workflows/release-build.yml"
        with patch.object(verifier.subprocess, "check_output", execute):
            receipts = verifier.verify_asset_attestations(Path("/tmp"), assets, "owner/repo", SHA, signer)
        self.assertEqual(SHA, receipts[0]["sourceSha"])
        self.assertIn("--deny-self-hosted-runners", commands[1])
        self.assertEqual(SHA, commands[1][commands[1].index("--source-digest") + 1])
        with patch.object(verifier.subprocess, "check_output", side_effect=["gh version 2.102.0", "[]"]):
            with self.assertRaisesRegex(ValueError, "No verified attestation"):
                verifier.verify_asset_attestations(Path("/tmp"), assets, "owner/repo", SHA, signer)
        with patch.object(verifier.subprocess, "check_output", return_value="gh version 2.101.0"):
            with self.assertRaisesRegex(ValueError, "2.102.0"):
                verifier.verify_asset_attestations(Path("/tmp"), assets, "owner/repo", SHA, signer)

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.artifacts = self.root / "artifacts"
        self.artifacts.mkdir()
        (self.artifacts / "app.apk").write_bytes(b"verified signed fixture apk")
        (self.artifacts / "app.aab").write_bytes(b"verified signed fixture bundle")
        self.assets = release_evidence.artifact_inventory([self.artifacts / "app.apk", self.artifacts / "app.aab"])
        provenance = {"commit": SHA, "tag": TAG, "signingCertificateSha256": "b" * 64, "assets": self.assets}
        (self.artifacts / "provenance.json").write_text(json.dumps(provenance))
        (self.artifacts / "SHA256SUMS.txt").write_text("fixture checksums\n")
        names = [item["name"] for item in self.assets] + ["provenance.json", "SHA256SUMS.txt"]
        self.contents = {index: (self.artifacts / name).read_bytes() for index, name in enumerate(names, 101)}
        self.release = {
            "id": 17, "tag_name": TAG, "draft": True, "published_at": None, "target_commitish": SHA,
            "assets": [{"id": index, "name": name, "state": "uploaded", "size": len(self.contents[index])}
                       for index, name in enumerate(names, 101)]
        }
        self.endpoints = {
            ROOT + "/releases/tags/" + TAG: not_found(),
            ROOT + "/releases?per_page=100&page=1": [self.release],
            ROOT + "/releases/17": self.release,
            ROOT + "/git/ref/tags/" + TAG: not_found(),
            ROOT + "/commits/" + SHA: {"sha": SHA},
            # GitHub returns 422 when the commit endpoint cannot resolve
            # a draft tag which has not yet been materialized.
            ROOT + "/commits/" + TAG: subprocess.CalledProcessError(
                1, ["gh", "api"], stderr="gh: No commit found for the ref v1.2.3 (HTTP 422)")
        }
        self.requests = []
        self.downloads = []
        self.output = self.root / "receipt.json"

    def gh_json(self, *arguments):
        self.assertEqual("api", arguments[0])
        self.assertEqual(2, len(arguments))
        endpoint = arguments[1]
        self.requests.append(endpoint)
        response = self.endpoints[endpoint]
        if isinstance(response, Exception):
            raise response
        return copy.deepcopy(response)

    def download(self, command, *, check, timeout, stdout):
        self.assertEqual(["gh", "api"], command[:2])
        self.assertEqual(["--header", "Accept: application/octet-stream"], command[3:])
        self.assertTrue(check)
        self.assertEqual(600, timeout)
        self.assertTrue(command[2].startswith(ROOT + "/releases/assets/"))
        asset_id = int(command[2].rsplit("/", 1)[1])
        self.downloads.append(asset_id)
        stdout.write(self.contents[asset_id])

    def verify(self, *options):
        arguments = ["verify_published_release.py", "--repository", "owner/repo",
                     "--artifacts", str(self.artifacts), "--output", str(self.output), *options]
        with patch.object(sys, "argv", arguments), patch.object(verifier, "gh_json", self.gh_json), \
                patch.object(verifier.subprocess, "run", self.download), contextlib.redirect_stdout(io.StringIO()):
            verifier.main()
        return json.loads(self.output.read_text())

    def test_draft_body_is_bound_before_and_after_asset_download(self):
        notes = self.root / "notes.md"
        notes.write_text("Pinned changes.\nVerified revision.\n")
        self.release["body"] = "Pinned changes.\r\nVerified revision."
        receipt = self.verify("--expected-notes", str(notes))
        self.assertEqual(verifier.notes_digest(notes.read_text()), receipt["releaseNotesSha256"])
        original = self.download
        def change_during_download(*args, **kwargs):
            original(*args, **kwargs)
            self.release["body"] = "Changed after download."
        with patch.object(self, "download", change_during_download), self.assertRaisesRegex(ValueError, "notes changed"):
            self.verify("--expected-notes", str(notes))
        self.release["body"] = "Old draft"
        self.downloads.clear()
        with self.assertRaisesRegex(ValueError, "notes differ"):
            self.verify("--expected-notes", str(notes))
        self.assertEqual([], self.downloads)

    def test_draft_upload_resolves_unpublished_tag_by_paginated_identity(self):
        self.endpoints[ROOT + "/releases?per_page=100&page=1"] = [
            {"id": index + 200, "tag_name": "v0." + str(index)} for index in range(100)
        ]
        self.endpoints[ROOT + "/releases?per_page=100&page=2"] = [self.release]
        receipt = self.verify()
        self.assertEqual("UPLOAD_VERIFIED", receipt["status"])
        self.assertEqual("PENDING_PUBLICATION", receipt["tagState"])
        self.assertEqual(17, receipt["releaseId"])
        self.assertEqual(SHA, receipt["sourceSha"])
        self.assertEqual(list(self.contents), self.downloads)
        self.assertIn(ROOT + "/releases?per_page=100&page=2", self.requests)
        self.assertIn(ROOT + "/releases/17", self.requests)
        self.assertIn(ROOT + "/git/ref/tags/" + TAG, self.requests)
        self.assertNotIn(ROOT + "/commits/" + TAG, self.requests)
        self.assertNotIn(ROOT + "/commits/refs/tags/" + TAG, self.requests)
        self.assertIn(ROOT + "/commits/" + SHA, self.requests)

    def make_published(self):
        self.release.update(draft=False, published_at="2026-11-07T00:00:00Z")
        self.endpoints[ROOT + "/releases/tags/" + TAG] = self.release
        self.endpoints[ROOT + "/git/ref/tags/" + TAG] = {
            "ref": "refs/tags/" + TAG, "object": {"type": "commit", "sha": SHA}
        }
        self.endpoints[ROOT + "/commits/refs/tags/" + TAG] = {"sha": SHA}

    def test_published_receipt_requires_the_same_id_and_actual_tag_commit(self):
        self.make_published()
        receipt = self.verify("--release-id", "17", "--published")
        self.assertEqual("PUBLISHED_VERIFIED", receipt["status"])
        self.assertEqual("VERIFIED", receipt["tagState"])
        self.assertEqual("NOT_MEASURED", receipt["installationQualification"])
        selection = [ROOT + "/releases/17", ROOT + "/releases/tags/" + TAG,
                     ROOT + "/git/ref/tags/" + TAG, ROOT + "/commits/refs/tags/" + TAG]
        self.assertEqual(selection * 2, self.requests)
        self.assertEqual({row["name"]: row["id"] for row in self.release["assets"]}, receipt["assetIds"])

    def test_concurrent_asset_replacement_or_tag_move_withholds_publication_receipt(self):
        self.make_published()
        original = self.download
        for moved in ("asset", "tag"):
            with self.subTest(moved=moved):
                def download(*args, **kwargs):
                    original(*args, **kwargs)
                    if self.downloads[-1] == max(self.contents):
                        if moved == "asset":
                            self.release["assets"][0]["id"] += 100
                        else:
                            self.endpoints[ROOT + "/git/ref/tags/" + TAG]["object"]["sha"] = "e" * 40
                            self.endpoints[ROOT + "/commits/refs/tags/" + TAG] = {"sha": "e" * 40}
                with patch.object(self, "download", download), self.assertRaises(ValueError):
                    self.verify("--release-id", "17", "--published")
                self.assertFalse(self.output.exists())
                self.release["assets"][0]["id"] = min(self.contents)
                self.downloads.clear()

    def test_only_an_explicit_ref_404_permits_a_pending_draft_tag(self):
        endpoint = ROOT + "/git/ref/tags/" + TAG
        for status in (401, 403, 422, 429, 500):
            with self.subTest(status=status):
                self.requests.clear()
                self.endpoints[endpoint] = subprocess.CalledProcessError(
                    1, ["gh", "api"], stderr=f"gh: request failed (HTTP {status})")
                with self.assertRaises(subprocess.CalledProcessError):
                    self.verify()
                self.assertEqual(endpoint, self.requests[-1])
                self.assertEqual([], self.downloads)
        self.make_published()
        self.endpoints[endpoint] = not_found()
        with self.assertRaises(subprocess.CalledProcessError):
            self.verify("--release-id", "17", "--published")
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_existing_tag_peel_errors_do_not_substitute_the_draft_target(self):
        self.endpoints[ROOT + "/git/ref/tags/" + TAG] = {
            "ref": "refs/tags/" + TAG, "object": {"type": "commit", "sha": SHA}
        }
        endpoint = ROOT + "/commits/refs/tags/" + TAG
        for status in (404, 422, 403):
            with self.subTest(status=status):
                self.requests.clear()
                self.endpoints[endpoint] = subprocess.CalledProcessError(
                    1, ["gh", "api"], stderr=f"gh: request failed (HTTP {status})")
                with self.assertRaises(subprocess.CalledProcessError):
                    self.verify()
                self.assertEqual(endpoint, self.requests[-1])
                self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_canonical_ref_identity_and_lightweight_commit_must_agree(self):
        self.endpoints[ROOT + "/commits/refs/tags/" + TAG] = {"sha": SHA}
        candidates = (
            {"ref": "refs/heads/" + TAG, "object": {"type": "commit", "sha": SHA}},
            {"ref": "refs/tags/" + TAG, "object": None},
            {"ref": "refs/tags/" + TAG, "object": {"type": "tree", "sha": SHA}},
            {"ref": "refs/tags/" + TAG, "object": {"type": "commit", "sha": "main"}},
            {"ref": "refs/tags/" + TAG, "object": {"type": "commit", "sha": "c" * 40}},
        )
        for candidate in candidates:
            with self.subTest(candidate=candidate):
                self.endpoints[ROOT + "/git/ref/tags/" + TAG] = candidate
                with self.assertRaises(ValueError):
                    self.verify()
                self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_annotated_tag_is_peeled_using_its_full_ref(self):
        self.endpoints[ROOT + "/git/ref/tags/" + TAG] = {
            "ref": "refs/tags/" + TAG, "object": {"type": "tag", "sha": "c" * 40}
        }
        self.endpoints[ROOT + "/commits/refs/tags/" + TAG] = {"sha": SHA}
        receipt = self.verify()
        self.assertEqual("UPLOAD_VERIFIED", receipt["status"])
        self.assertEqual("VERIFIED", receipt["tagState"])
        self.assertEqual(SHA, receipt["sourceSha"])
        self.assertIn(ROOT + "/commits/refs/tags/" + TAG, self.requests)
        self.assertNotIn(ROOT + "/commits/" + TAG, self.requests)

    def test_published_tag_lookup_does_not_substitute_a_draft(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.verify("--published")
        self.assertEqual([ROOT + "/releases/tags/" + TAG], self.requests)
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_only_an_explicit_404_permits_draft_collection_lookup(self):
        for status in (401, 403, 429, 500):
            with self.subTest(status=status):
                self.requests.clear()
                self.endpoints[ROOT + "/releases/tags/" + TAG] = subprocess.CalledProcessError(
                    1, ["gh", "api"], stderr=f"gh: request failed (HTTP {status})")
                with self.assertRaises(subprocess.CalledProcessError):
                    self.verify()
                self.assertEqual([ROOT + "/releases/tags/" + TAG], self.requests)
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_ambiguous_draft_ids_on_later_pages_fail_before_download(self):
        self.endpoints[ROOT + "/releases?per_page=100&page=1"] = [self.release] + [
            {"id": index + 200, "tag_name": "v0." + str(index)} for index in range(99)
        ]
        self.endpoints[ROOT + "/releases?per_page=100&page=2"] = [{**self.release, "id": 18}]
        with self.assertRaisesRegex(ValueError, "Multiple release identities"):
            self.verify()
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_incomplete_or_malformed_collection_cannot_authorize_publication(self):
        for page in ({"message": "unavailable"}, [None], [{"id": 17, "tag_name": TAG}] * 101):
            with self.subTest(page_type=type(page).__name__):
                self.endpoints[ROOT + "/releases?per_page=100&page=1"] = page
                with self.assertRaisesRegex(ValueError, "Invalid release collection"):
                    self.verify()
        self.endpoints[ROOT + "/releases?per_page=100&page=1"] = [self.release] + [
            {"id": index + 200, "tag_name": "v0." + str(index)} for index in range(99)
        ]
        with patch.object(verifier, "MAX_RELEASE_PAGES", 1), self.assertRaisesRegex(ValueError, "incomplete"):
            self.verify()
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_draft_target_must_be_the_exact_immutable_source(self):
        for target in ("main", "c" * 40):
            with self.subTest(target=target):
                self.release["target_commitish"] = target
                with self.assertRaisesRegex(ValueError, "immutable source"):
                    self.verify()
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_stale_or_invalid_pinned_identity_is_not_replaced_by_a_tag_match(self):
        for change in ({"id": 18}, {"id": True}, {"tag_name": "v2.0.0"}, {"target_commitish": "c" * 40}):
            with self.subTest(change=change):
                self.endpoints[ROOT + "/releases/17"] = {**self.release, **change}
                with self.assertRaises(ValueError):
                    self.verify("--release-id", "17")
        for release_id in ("0", "-1"):
            with self.subTest(release_id=release_id), self.assertRaisesRegex(ValueError, "positive release ID"):
                self.verify("--release-id", release_id)
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_published_tag_cannot_point_to_a_different_release_id(self):
        self.make_published()
        self.endpoints[ROOT + "/releases/tags/" + TAG] = {**self.release, "id": 18}
        with self.assertRaisesRegex(ValueError, "Release identity"):
            self.verify("--release-id", "17", "--published")
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_retargeted_draft_cannot_be_accepted_from_old_collection_data(self):
        self.endpoints[ROOT + "/releases/17"] = {**self.release, "target_commitish": "c" * 40}
        with self.assertRaisesRegex(ValueError, "immutable source"):
            self.verify()
        self.assertIn(ROOT + "/releases/17", self.requests)
        self.assertEqual([], self.downloads)

    def test_missing_and_ambiguous_asset_ids_are_rejected_before_download(self):
        for change in ({"id": None}, {"id": True}, {"id": 0}, {"id": 102}, {"state": "new"}):
            with self.subTest(change=change):
                candidate = copy.deepcopy(self.release)
                candidate["assets"][0].update(change)
                self.endpoints[ROOT + "/releases/17"] = candidate
                with self.assertRaisesRegex(ValueError, "asset identity"):
                    self.verify()
        self.assertEqual([], self.downloads)
        self.assertFalse(self.output.exists())

    def test_downloaded_asset_and_manifest_bytes_still_control_the_receipt(self):
        for asset_id in self.contents:
            with self.subTest(asset_id=asset_id):
                original = self.contents[asset_id]
                self.contents[asset_id] = b"x" * len(original)
                with self.assertRaises(ValueError):
                    self.verify()
                self.contents[asset_id] = original
                self.assertFalse(self.output.exists())


FAKE_GH = '''#!/usr/bin/env python3
import json
import os
from pathlib import Path
import sys

root = Path(os.environ["RELEASE_FIXTURE"])
state_path = root / "state.json"
state = json.loads(state_path.read_text())
args = sys.argv[1:]
state["commands"].append(args)
release = state["release"]
prefix = "repos/owner/repo"

def save():
    state_path.write_text(json.dumps(state))

def missing():
    save()
    print("gh: Not Found (HTTP 404)", file=sys.stderr)
    sys.exit(1)

if args == ["--version"]:
    save()
    print("gh version 2.102.0")
elif args[:2] == ["attestation", "verify"]:
    binary = Path(args[2])
    assert binary.read_bytes() == (root / "remote" / binary.name).read_bytes()
    assert args[3:] == ["--repo", "owner/repo", "--signer-workflow", "owner/repo/.github/workflows/release-build.yml",
                       "--source-digest", "a" * 40, "--signer-digest", "a" * 40,
                       "--deny-self-hosted-runners", "--format", "json"]
    save()
    if state.get("invalid_attestation"):
        sys.exit(1)
    print(json.dumps([{"verificationResult": {"statement": "trusted fixture"}}]))
elif args[:2] == ["release", "create"]:
    assert args[2] == release["tag_name"] and "--draft" in args
    assert args[args.index("--target") + 1] == "a" * 40
    release["prerelease"] = "--prerelease" in args
    state["creates"] += 1
    save()
    if state.get("lost_create"):
        sys.exit(1)
    print("https://github.com/owner/repo/releases/tag/untagged-fixture")
elif args[:3] == ["api", "--method", "PATCH"]:
    assert args[3] == prefix + "/releases/17"
    latest = "false" if release["prerelease"] else "true"
    assert args[4:] == ["--field", "draft=false", "--raw-field", "make_latest=" + latest, "--silent"]
    if latest == "true":
        state["latest"] = release["id"]
    state["publications"] += 1
    release.update(draft=False, published_at="2026-11-07T00:00:00Z")
    save()
    if state.get("lost_publish"):
        sys.exit(1)
elif args[0] == "api":
    endpoint = args[1]
    save()
    if endpoint == prefix + "/releases/latest":
        assert args[2:] == ["--jq", ".id"]
        state["latest_reads"] += 1
        save()
        print(16 if state["latest_reads"] <= state["stale_reads"] else state["latest"])
    elif endpoint == prefix + "/releases/tags/v1.2.3":
        if release["draft"]:
            missing()
        print(json.dumps(release))
    elif endpoint == prefix + "/releases?per_page=100&page=1":
        print(json.dumps([release]))
    elif endpoint == prefix + "/releases/17":
        print(json.dumps(release))
    elif endpoint == prefix + "/commits/" + "a" * 40:
        print(json.dumps({"sha": "a" * 40}))
    elif endpoint == prefix + "/git/ref/tags/v1.2.3":
        if release["draft"]:
            missing()
        print(json.dumps({"ref": "refs/tags/v1.2.3", "object": {"type": "commit", "sha": "a" * 40}}))
    elif endpoint in (prefix + "/commits/v1.2.3", prefix + "/commits/refs/tags/v1.2.3"):
        if release["draft"]:
            print("gh: No commit found for the ref v1.2.3 (HTTP 422)", file=sys.stderr)
            sys.exit(1)
        print(json.dumps({"sha": "a" * 40}))
    elif endpoint.startswith(prefix + "/releases/assets/"):
        assert args[2:] == ["--header", "Accept: application/octet-stream"]
        asset_id = int(endpoint.rsplit("/", 1)[1])
        name = next(item["name"] for item in release["assets"] if item["id"] == asset_id)
        sys.stdout.buffer.write((root / "remote" / name).read_bytes())
    else:
        raise AssertionError(args)
else:
    raise AssertionError(args)
'''


class ReleasePublicationWorkflowTest(unittest.TestCase):
    def run_publication(self, *, lost_create=False, lost_publish=False, wrong_target=False,
                        corrupt_bytes=False, invalid_attestation=False, prerelease=False, stale_reads=0):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            artifacts = root / "release-artifacts"
            artifacts.mkdir()
            (artifacts / "app.apk").write_bytes(b"signed apk")
            (artifacts / "app.aab").write_bytes(b"signed aab")
            assets = release_evidence.artifact_inventory([artifacts / "app.apk", artifacts / "app.aab"])
            (artifacts / "provenance.json").write_text(json.dumps({
                "commit": SHA, "tag": TAG, "signingCertificateSha256": "b" * 64, "assets": assets
            }))
            (artifacts / "SHA256SUMS.txt").write_text("fixture manifest\n")
            names = [item["name"] for item in assets] + ["provenance.json", "SHA256SUMS.txt"]
            release = {
                "id": 17, "tag_name": TAG, "draft": True, "published_at": None,
                "target_commitish": "c" * 40 if wrong_target else SHA,
                "assets": [{"id": index, "name": name, "state": "uploaded", "size": (artifacts / name).stat().st_size}
                           for index, name in enumerate(names, 101)]
            }
            shutil.copytree(artifacts, root / "remote")
            if corrupt_bytes:
                (root / "remote" / "app.apk").write_bytes(b"wrong data")
            (root / "state.json").write_text(json.dumps({
                "release": release, "creates": 0, "publications": 0, "commands": [],
                "latest": 16, "latest_reads": 0, "stale_reads": stale_reads,
                "lost_create": lost_create, "lost_publish": lost_publish, "invalid_attestation": invalid_attestation
            }))
            scripts = root / "scripts"
            scripts.mkdir()
            source = Path(__file__).resolve().parents[1]
            for name in ("verify_published_release.py", "release_evidence.py", "release_journal.py"):
                shutil.copy2(source / name, scripts / name)
            binary = root / "bin"
            binary.mkdir()
            (binary / "gh").write_text(FAKE_GH)
            (binary / "gh").chmod(0o755)
            (binary / "sleep").write_text("#!/bin/sh\nexit 0\n")
            (binary / "sleep").chmod(0o755)
            reports = root / "build/reports"
            reports.mkdir(parents=True)
            # An old receipt must not authorize PATCH after a new verification failure.
            (reports / "release-upload.json").write_text(json.dumps({"releaseId": 99, "sourceSha": "d" * 40}))
            workflow = (source.parent / ".github/workflows/release-build.yml").read_text()
            block = workflow.split("      - name: Publish new immutable release\n", 1)[1]
            block = block.split("        run: |\n", 1)[1].split("\n      - ", 1)[0]
            script = "\n".join(line[10:] for line in block.splitlines())
            environment = {**os.environ, "PATH": str(binary) + os.pathsep + os.environ.get("PATH", ""),
                           "RELEASE_FIXTURE": folder, "GITHUB_REPOSITORY": "owner/repo", "GITHUB_SHA": SHA,
                           "TAG": TAG, "PRERELEASE": str(prerelease).lower(), "GH_TOKEN": "local-fixture-only"}
            result = subprocess.run(["bash", "-c", script], cwd=root, env=environment,
                                    capture_output=True, text=True, timeout=30)
            state = json.loads((root / "state.json").read_text())
            transitions = [json.loads(record.read_text()) for record in sorted(reports.glob("release-transition-*.json"))]
            self.assertEqual(["PREPARED", "CREATE_INTENT"], [row["stage"] for row in transitions[:2]])
            if result.returncode == 0:
                self.assertEqual(["UPLOAD_VERIFIED", "PUBLISH_INTENT", "PUBLISHED_VERIFIED"],
                                 [row["stage"] for row in transitions[2:]])
            publication = reports / "release-publication.json"
            receipt = json.loads(publication.read_text()) if publication.exists() else None
            return result, state, receipt

    def test_lost_create_and_publish_acknowledgements_reconcile_without_replay(self):
        for lost_create, lost_publish in ((False, False), (True, False), (False, True), (True, True)):
            with self.subTest(lost_create=lost_create, lost_publish=lost_publish):
                result, state, receipt = self.run_publication(lost_create=lost_create, lost_publish=lost_publish)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual(1, state["creates"])
                self.assertEqual(1, state["publications"])
                self.assertEqual(17, state["latest"])
                self.assertEqual(1, state["latest_reads"])
                self.assertEqual("PUBLISHED_VERIFIED", receipt["status"])
                self.assertEqual(17, receipt["releaseId"])
                self.assertEqual(SHA, receipt["sourceSha"])
                self.assertTrue(receipt["assetSourceVerified"])
                self.assertEqual(2, len(receipt["assetAttestations"]))
                self.assertNotIn(["api", "repos/owner/repo/commits/v1.2.3"], state["commands"])
                self.assertIn(["api", "repos/owner/repo/git/ref/tags/v1.2.3"], state["commands"])
                self.assertIn(["api", "repos/owner/repo/commits/" + SHA], state["commands"])

    def test_prerelease_leaves_previous_stable_release_as_latest(self):
        result, state, _ = self.run_publication(prerelease=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue(state["release"]["prerelease"])
        self.assertEqual(16, state["latest"])
        self.assertEqual(0, state["latest_reads"])

    def test_latest_readback_can_lag_without_republishing(self):
        result, state, _ = self.run_publication(stale_reads=1)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, state["latest_reads"])
        self.assertEqual(1, state["publications"])

    def test_wrong_latest_release_fails_without_republishing(self):
        result, state, _ = self.run_publication(stale_reads=99)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("did not confirm it as Latest", result.stdout)
        self.assertEqual(1, state["publications"])

    def test_wrong_target_or_asset_bytes_stop_before_publication_despite_old_receipt(self):
        for case in ({"wrong_target": True}, {"corrupt_bytes": True}, {"invalid_attestation": True}):
            with self.subTest(case=case):
                result, state, receipt = self.run_publication(**case)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(1, state["creates"])
                self.assertEqual(0, state["publications"])
                self.assertIsNone(receipt)


if __name__ == "__main__":
    unittest.main()

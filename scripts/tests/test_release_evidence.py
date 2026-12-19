"""Publication must retain actual source, signer and downloaded asset evidence."""
import copy
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import await_release_checks as checks
import release_evidence as evidence


SHA = "a" * 40


class ReleaseEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        root = Path(self.directory.name)
        (root / "app.apk").write_bytes(b"verified signed fixture apk")
        (root / "app.aab").write_bytes(b"verified signed fixture bundle")
        self.assets = evidence.artifact_inventory([root / "app.apk", root / "app.aab"])
        self.provenance = {"commit": SHA, "tag": "v1.2.3", "signingCertificateSha256": "b" * 64,
                           "applicationId": "example.app", "versionCode": 10, "versionName": "1.2.3", "assets": self.assets}
        self.release = {"id": 17, "tag_name": "v1.2.3", "draft": False, "published_at": "2026-11-06T10:00:00Z",
                        "assets": [{"name": item["name"], "state": "uploaded", "size": item["bytes"],
                                    "digest": "sha256:" + item["sha256"]} for item in self.assets]}

    def tearDown(self):
        self.directory.cleanup()

    def test_each_apk_must_have_one_verified_signer_matching_the_release_identity(self):
        expected = 'ab' * 32
        first = f'Signer #1 certificate SHA-256 digest: {expected}\n'
        with patch.object(evidence.subprocess, 'check_output', return_value=first) as run:
            evidence.verify_apk_signer('apksigner', 'release.apk', expected)
            run.return_value = first + first.replace('Signer #1', 'V3.0 Signer:')
            evidence.verify_apk_signer('apksigner', 'release.apk', expected)
            for output in ('', first.replace(expected, 'cc' * 32), first + first.replace('#1', '#2')):
                run.return_value = output
                with self.assertRaises(ValueError):
                    evidence.verify_apk_signer('apksigner', 'release.apk', expected)

    def test_joint_release_waits_for_other_main_ci_without_waiting_for_itself(self):
        def run(name, **fields):
            return dict(dict(name=name, head_sha=SHA, event="push", head_branch="main", status="in_progress"), **fields)
        actual = [run("Android acceptance"), run("Signed release"), run("Preview", conclusion="skipped"),
                  run("Lint", conclusion="failure"), run("Mobile", event="pull_request"), run("Previous", head_sha="b"*40)]
        self.assertEqual(["Android acceptance", "Lint"], checks.observed_main_workflows(actual, SHA, "Signed release"))

    def test_windows_publisher_waits_for_independent_main_push_at_release_sha(self):
        name = "Gateway Windows installer"
        required = [name]
        run = dict(name=name, event="push", head_branch="main", head_sha=SHA,
                   id=1, status="completed", conclusion="success")
        publisher = dict(run, event="workflow_dispatch", id=9, status="in_progress", conclusion=None)
        wrong = [publisher, dict(run, head_branch="feature"), dict(run, head_sha="0" * 40)]
        self.assertEqual(([], required), checks.conclusions(wrong, SHA, required, main_push=required))
        report = checks.evidence_document([run, *wrong], SHA, required, main_push=required)
        self.assertEqual(("PASSED", 1), (report["status"], report["workflows"][0]["runId"]))
        failed = dict(run, id=2, conclusion="failure")
        self.assertEqual((required, []), checks.conclusions([run, failed, *wrong], SHA, required, main_push=required))

    def test_uploaded_bytes_and_tag_are_bound_without_claiming_installation(self):
        result = evidence.verify_uploaded_release(self.release, self.provenance, SHA, self.assets, published=True)
        self.assertEqual("PUBLISHED_VERIFIED", result["status"])
        self.assertEqual("NOT_MEASURED", result["installationQualification"])
        self.assertEqual(SHA, result["sourceSha"])

    def test_stale_commit_missing_asset_and_changed_bytes_cannot_publish(self):
        bad_asset = copy.deepcopy(self.assets)
        bad_asset[0]["sha256"] = "d" * 64
        for sha, assets in [("c" * 40, self.assets), (SHA, self.assets[1:]), (SHA, bad_asset)]:
            with self.subTest(sha=sha, assets=assets), self.assertRaises(ValueError):
                evidence.verify_uploaded_release(self.release, self.provenance, sha, assets, published=True)

    def test_missing_signer_and_remote_digest_contradiction_fail(self):
        for provenance, release in [({**self.provenance, "signingCertificateSha256": ""}, self.release),
                                    (self.provenance, {**self.release, "assets": [{**self.release["assets"][0], "digest": "sha256:" + "0" * 64}, self.release["assets"][1]]})]:
            with self.assertRaises(ValueError):
                evidence.verify_uploaded_release(release, provenance, SHA, self.assets, published=True)

    def test_draft_with_immutable_target_is_upload_only_until_tag_materializes(self):
        draft = {**self.release, "draft": True, "published_at": None, "target_commitish": SHA}
        result = evidence.verify_uploaded_release(draft, self.provenance, None, self.assets, published=False)
        self.assertEqual("UPLOAD_VERIFIED", result["status"])
        self.assertEqual("PENDING_PUBLICATION", result["tagState"])
        for candidate in [draft, {**draft, "target_commitish": "main"}]:
            with self.assertRaises(ValueError):
                evidence.verify_uploaded_release(candidate, self.provenance, None, self.assets, published=True)

    def test_checks_are_bound_to_required_workflow_attempt_and_exact_commit(self):
        run = {"name": "Build", "head_sha": SHA, "id": 7, "run_attempt": 2, "event": "push",
               "status": "completed", "conclusion": "success", "html_url": "https://github.com/o/r/actions/runs/7"}
        document = checks.evidence_document([run], SHA, ["Build"])
        self.assertEqual(2, evidence.exact_check_evidence(document, SHA)[0]["attempt"])
        for altered in [{**document, "sourceSha": "c" * 40}, checks.evidence_document([run], SHA, ["Build", "Lint"]),
                        checks.evidence_document([{**run, "conclusion": "skipped"}], SHA, ["Build"])]:
            with self.assertRaises(ValueError):
                evidence.exact_check_evidence(altered, SHA)


class WorkflowPaginationTest(unittest.TestCase):
    class Response(io.BytesIO):
        def __init__(self, document, link=""):
            super().__init__(json.dumps(document).encode())
            self.headers = {"Link": link}

    def test_saved_continuation_is_read_before_accepting_coverage(self):
        urls = []
        next_url = f"https://api.github.com/repos/o/r/actions/runs?head_sha={SHA}&per_page=100&page=2"
        pages = [self.Response({"total_count": 2, "workflow_runs": [{"id": 1}]}, f'<{next_url}>; rel="next"'),
                 self.Response({"total_count": 2, "workflow_runs": [{"id": 2}]})]
        def open_page(request, timeout):
            urls.append(request.full_url)
            return pages.pop(0)
        self.assertEqual([{"id": 1}, {"id": 2}], checks.fetch_runs("o/r", SHA, "fixture", opener=open_page))
        self.assertEqual(next_url, urls[1])

    def test_missing_or_untrusted_continuation_fails_closed(self):
        for link in ["", '<https://untrusted.invalid/page>; rel="next"']:
            with self.subTest(link=link), self.assertRaises(ValueError):
                checks.fetch_runs("o/r", SHA, "fixture", opener=lambda *a, **k: self.Response({"total_count": 2, "workflow_runs": [{"id": 1}]}, link))

    def test_numeric_continuation_keeps_the_original_repository_and_query(self):
        query = f"head_sha={SHA}&per_page=100"
        numeric = f"https://api.github.com/repositories/1355915242/actions/runs?{query}"
        for suffix in ("&page=2", "&page=3", "&page=2&event=push", "&page=2&head_sha=other"):
            with self.subTest(suffix=suffix):
                urls = []
                pages = [
                    self.Response({"total_count": 2, "workflow_runs": [{"id": 1}]},
                                  f'<{numeric}{suffix}>; rel="next"'),
                    self.Response({"total_count": 2, "workflow_runs": [{"id": 2}]}),
                ]

                def open_page(request, timeout):
                    urls.append(request.full_url)
                    return pages.pop(0)

                if suffix == "&page=2":
                    self.assertEqual([{"id": 1}, {"id": 2}], checks.fetch_runs("o/r", SHA, "fixture", opener=open_page))
                    self.assertEqual(f"https://api.github.com/repos/o/r/actions/runs?{query}&page=2", urls[1])
                else:
                    with self.assertRaisesRegex(ValueError, "Untrusted or incomplete"):
                        checks.fetch_runs("o/r", SHA, "fixture", opener=open_page)
                    self.assertEqual(1, len(urls))

    def test_overlapping_pages_cannot_hide_an_unseen_workflow(self):
        next_url = f"https://api.github.com/repos/o/r/actions/runs?head_sha={SHA}&per_page=100&page=2"
        pages = [self.Response({"total_count": 2, "workflow_runs": [{"id": 1}]}, f'<{next_url}>; rel="next"'),
                 self.Response({"total_count": 2, "workflow_runs": [{"id": 1}]})]
        with self.assertRaisesRegex(ValueError, "duplicate workflow"):
            checks.fetch_runs("o/r", SHA, "fixture", opener=lambda *a, **k: pages.pop(0))

    def test_inventory_count_and_run_id_must_be_observed(self):
        for document in ({"workflow_runs": []}, {"total_count": 0, "workflow_runs": [{"id": 1}]},
                         {"total_count": 1, "workflow_runs": [{"id": True}]}):
            with self.subTest(document=document), self.assertRaises(ValueError):
                checks.fetch_runs("o/r", SHA, "fixture", opener=lambda *a, **k: self.Response(document))

    def test_release_waits_for_a_fresh_inventory_after_pages_shift(self):
        run = dict(id=3, name="Build", head_sha=SHA, event="push", status="completed", conclusion="success")
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder, "release-checks.json")
            snapshots = []
            with patch.object(sys, "argv", ["await_release_checks", "--sha", SHA, "--repository", "o/r", "--output", str(output)]), \
                 patch.dict(checks.os.environ, {"GH_TOKEN": "fixture"}), \
                 patch.object(checks, "required_workflows", return_value=["Build"]), \
                 patch.object(checks, "fetch_runs", side_effect=[checks.IncompleteWorkflowInventory("page shifted"), [run]]), \
                 patch.object(checks.time, "sleep", side_effect=lambda _: snapshots.append(json.loads(output.read_text()))):
                checks.main()
            self.assertEqual(["PENDING"], [state["status"] for state in snapshots])
            self.assertEqual([], snapshots[0]["workflows"])
            self.assertEqual("PASSED", json.loads(output.read_text())["status"])


if __name__ == "__main__":
    unittest.main()

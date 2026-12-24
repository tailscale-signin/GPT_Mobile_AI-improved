"""The batch contract shares the existing durable one-issue delivery boundary."""

import copy
import hashlib
import json
import unittest
from uuid import uuid4

from authentication import test_app as legacy
from authentication.issue_reports import CONTEXT_FIELDS, CONTEXT_FIELDS_V4, GitHubRequestError, IssueReporter, ReportError, issue_from_report, marker


class IssueReportBatchTest(unittest.TestCase):
    setUp = legacy.IssueReportHttpTest.setUp
    create = legacy.IssueReportHttpTest.create
    find = legacy.IssueReportHttpTest.find
    submit = legacy.IssueReportHttpTest.submit
    metadata = legacy.IssueReportHttpTest.metadata

    def batch(self, size=12):
        metadata = self.metadata()
        members = []
        for index in range(size):
            child = {"reportId": str(uuid4()), "source": "debug"}
            child.update({key: metadata[key] for key in ("version", "build", "commit", "android", "sdk", "device")})
            child.update(feature="chat" if index % 2 else "gateway", errorCode="NETWORK_TIMEOUT")
            members.append({"reportId": child["reportId"],
                            "payloadSha256": hashlib.sha256(json.dumps(child, separators=(",", ":")).encode()).hexdigest(),
                            "feature": child["feature"], "errorCode": child["errorCode"],
                            "firstObservedMillis": 1_800_000_000_000 + index, "complete": True})
        return {**metadata, "source": "batch", "batch": {"firstObservedMillis": 1_800_000_000_000,
                "lastObservedMillis": 1_800_000_000_000 + size - 1, "incidents": members}}

    def test_twelve_distinct_incidents_produce_one_issue_and_one_idempotent_receipt(self):
        report = self.batch()
        first = self.submit(report)
        self.assertEqual(200, first.status_code, first.text)
        self.assertEqual(first.json(), self.submit(report).json())
        self.assertEqual(1, len(self.issued))
        self.assertIn("12 incidents", self.issued[0]["title"])
        self.assertEqual(1, self.issued[0]["body"].count("### App and device"))
        self.assertEqual(1, self.issued[0]["body"].count("<!-- gpt-mobile-report:"))
        for member in report["batch"]["incidents"]:
            self.assertIn(member["reportId"], self.issued[0]["body"])
            self.assertIn(member["payloadSha256"], self.issued[0]["body"])

    def test_lost_create_acknowledgement_restarts_with_original_batch_identity(self):
        report = self.batch()
        self.publish_error = GitHubRequestError()
        self.assertEqual("AWAITING_GITHUB_RECEIPT", self.submit(report).json()["error"])
        self.now += 121
        restarted = IssueReporter(self.database, self, lambda: self.now)
        with self.assertRaises(ReportError):
            restarted.submit(report, "client")
        self.now += 121
        self.found = 91
        self.assertEqual(91, restarted.submit(report, "client"))
        self.assertEqual(1, len(self.issued))

    def test_new_incident_cannot_mutate_the_reviewed_batch_on_retry(self):
        report = self.batch(2)
        self.assertEqual(200, self.submit(report).status_code)
        report["batch"]["incidents"][0]["occurrences"] = 2
        response = self.submit(report)
        self.assertEqual(409, response.status_code)
        self.assertEqual("REPORT_ID_CONFLICT", response.json()["error"])
        self.assertEqual(1, len(self.issued))

    def test_duplicate_or_nested_ids_and_false_evidence_are_rejected_before_create(self):
        valid = self.batch(2)
        changes = [
            lambda batch: batch["incidents"].append(copy.deepcopy(batch["incidents"][0])),
            lambda batch: batch["incidents"][0].update(detail={"source": "batch"}),
            lambda batch: batch["incidents"][0].update(detail={"context": {"raw_prompt": "private"}}),
            lambda batch: batch["incidents"][0].update(payloadSha256="a" * 64),
            lambda batch: batch["incidents"][0].update(occurrences=True),
            lambda batch: batch.update(schemaVersion=2),
        ]
        for change in changes:
            report = copy.deepcopy(valid)
            change(report["batch"])
            with self.subTest(report=report):
                self.assertEqual(422, self.submit(report).status_code)
        self.assertEqual([], self.issued)

    def test_compact_manifest_preserves_ids_counts_and_explicit_local_evidence(self):
        report = self.batch(24)
        for member in report["batch"]["incidents"]:
            member["complete"] = False
            member["occurrences"] = 3
        payload = json.dumps(report, separators=(",", ":"))
        self.assertLessEqual(len(payload.encode()), 8192)
        response = self.client.post("/v1/issue-reports", content=payload, headers={"Content-Type": "application/json"})
        self.assertEqual(200, response.status_code, response.text)
        self.assertIn("72 occurrences", self.issued[0]["title"])
        self.assertIn("local batch export", self.issued[0]["body"])

    def test_wire_size_stays_at_8192_and_never_fans_out(self):
        report = self.batch()
        report["batch"]["incidents"][0]["detail"] = {"events": ["x" * 9000]}
        self.assertEqual(413, self.submit(report).status_code)
        self.assertEqual([], self.issued)

    def test_batch_capability_is_bounded_and_does_not_expand_legacy_views(self):
        self.assertEqual(1022, len(self.client.get("/health/ready").content))
        extended = self.client.get("/health/ready?capabilities=extended")
        self.assertLessEqual(len(extended.content), 4096)
        ready = self.client.get("/health/ready?capabilities=incident-batch")
        self.assertLessEqual(len(ready.content), 1024)
        self.assertEqual(["ISSUE_REPORT_BATCH_V1"], ready.json()["reportDiagnosticFeatures"])

    def test_an_outline_names_the_operation_and_stage_of_an_incident_without_its_evidence(self):
        report = self.batch(2)
        facts = [
            (1, CONTEXT_FIELDS, {"stage": "tool_execution", "operation": "web_search", "dispatched": True}),
            (4, CONTEXT_FIELDS_V4, {"stage": "tool_precheck", "operation": "github_pr", "dispatched": False, "reasonCode": "TOOL_ARGUMENT_SCHEMA_REJECTED"}),
        ]
        for member, (version, fields, known) in zip(report["batch"]["incidents"], facts):
            context = {"schemaVersion": version, "occurredAtMillis": member["firstObservedMillis"], "source": "TOOL_RESULT", **known}
            context["unavailableFields"] = sorted(fields - known.keys())
            member.update(complete=False, detail={"context": context})
        body = issue_from_report(report)[1]["body"]
        self.assertEqual(2, body.count("Full redacted evidence is retained"))
        for value in ("web_search", "tool_execution", "github_pr", "tool_precheck", "TOOL_ARGUMENT_SCHEMA_REJECTED"):
            self.assertIn(value, body)

    def test_partial_manifest_cannot_smuggle_manual_text_or_hidden_markers(self):
        report = self.batch(2)
        report["batch"]["incidents"][0].update(complete=False, detail={"description": marker(str(uuid4()))})
        with self.assertRaises(ReportError):
            issue_from_report(report)


if __name__ == "__main__":
    unittest.main()

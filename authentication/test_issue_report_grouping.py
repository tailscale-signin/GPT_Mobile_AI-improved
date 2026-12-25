"""Regression tests for grouped issue publication and lost comment receipts."""

from pathlib import Path
import tempfile
import unittest
from uuid import uuid4

from authentication.issue_reports import (
    GroupTargetUnavailable,
    GitHubRequestError,
    IssueReporter,
    ReportError,
    marker,
    report_group_key,
)


def manual(title="Voice playback stopped", description="Playback stopped when opening Voice Chat."):
    return {"reportId": str(uuid4()), "source": "manual", "title": title, "description": description,
            "version": "1.0", "build": 1, "commit": "abcdef0", "android": "16", "sdk": 36, "device": "Fixture"}


class Publisher:
    def __init__(self):
        self.issues = {}
        self.comments = []
        self.closed = set()
        self.lose_comment_receipt = False

    def create(self, issue):
        number = len(self.issues) + 100
        self.issues[number] = issue
        return number

    def find(self, report_id, created):
        return next((number for number, issue in self.issues.items() if issue["body"].endswith(marker(report_id))), None)

    def append(self, number, issue, owner_id):
        if number in self.closed:
            raise GroupTargetUnavailable()
        assert self.issues[number]["body"].endswith(marker(owner_id))
        self.comments.append((number, issue))
        if self.lose_comment_receipt:
            raise GitHubRequestError()
        return number

    def find_comment(self, report_id, created, number):
        return next((target for target, issue in self.comments if target == number and issue["body"].endswith(marker(report_id))), None)


class IssueReportGroupingTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "reports.sqlite"
        self.publisher = Publisher()
        self.now = 1_800_000_000
        self.reporter = IssueReporter(self.path, self.publisher, lambda: self.now)

    def submit(self, report):
        return self.reporter.submit(report, "fixture-client")

    def test_same_topic_joins_issue_and_preserves_each_approved_report(self):
        first = manual()
        second = manual("The voice playback stops!", "Second reproduction with a different audio device.")
        self.assertEqual(report_group_key(first), report_group_key(second))
        self.assertEqual(100, self.submit(first))
        self.assertEqual(100, self.submit(second))
        self.assertEqual(100, self.submit(second))
        self.assertEqual(1, len(self.publisher.issues))
        self.assertEqual(1, len(self.publisher.comments))
        self.assertIn("Second reproduction", self.publisher.comments[0][1]["body"])
        self.assertTrue(self.publisher.comments[0][1]["body"].endswith(marker(second["reportId"])))

    def test_unrelated_and_generic_reports_are_not_combined(self):
        self.assertEqual(100, self.submit(manual()))
        self.assertEqual(101, self.submit(manual("Gateway connection failed")))
        self.assertEqual(102, self.submit(manual("App bug", "The audio output is silent.")))
        self.assertEqual(103, self.submit(manual("App bug", "Repository selection opens incorrectly.")))
        self.assertEqual([], self.publisher.comments)

    def test_unknown_comment_receipt_reconciles_after_restart_without_reposting(self):
        self.assertEqual(100, self.submit(manual()))
        second = manual("Voice playback stops")
        self.publisher.lose_comment_receipt = True
        with self.assertRaises(ReportError) as pending:
            self.submit(second)
        self.assertEqual("AWAITING_GITHUB_RECEIPT", pending.exception.code)
        self.now += 121
        self.reporter = IssueReporter(self.path, self.publisher, lambda: self.now)
        self.assertEqual(100, self.submit(second))
        self.assertEqual(1, len(self.publisher.issues))
        self.assertEqual(1, len(self.publisher.comments))

    def test_closed_canonical_issue_rotates_without_commenting_on_resolved_issue(self):
        self.assertEqual(100, self.submit(manual()))
        self.publisher.closed.add(100)
        second = manual()
        with self.assertRaises(ReportError) as retry:
            self.submit(second)
        self.assertEqual("RETRY_LATER", retry.exception.code)
        self.now += 2
        self.assertEqual(101, self.submit(second))
        self.assertEqual(101, self.submit(manual()))
        self.assertEqual([101], [number for number, _ in self.publisher.comments])

    def test_debug_identity_does_not_combine_distinct_failure_codes(self):
        def debug(code):
            value = manual()
            value.pop("title")
            value.pop("description")
            return {**value, "source": "debug", "feature": "tools", "errorCode": code}
        self.assertEqual(report_group_key(debug("NETWORK_TIMEOUT")), report_group_key(debug("NETWORK_TIMEOUT")))
        self.assertNotEqual(report_group_key(debug("NETWORK_TIMEOUT")), report_group_key(debug("DNS_RESOLUTION_FAILED")))
        self.assertIsNone(report_group_key(debug("APP_ERROR")))


if __name__ == "__main__":
    unittest.main()

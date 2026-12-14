import json
import unittest
from contextlib import redirect_stdout
from io import StringIO
from unittest.mock import patch

from scripts.check_issue_reporting_configuration import MAX_READINESS_BYTES, REQUIRED_DIAGNOSTIC_FEATURES, check_readiness, main, validate


class IssueReportingConfigurationTest(unittest.TestCase):
    def test_runtime_observations_and_task_source_binding_require_distinct_receiver_capabilities(self):
        for feature in ('GITHUB_RUN_ACTIVITY_V1', 'VOICE_MICROPHONE_OBSERVATION_V1', 'GITHUB_TASK_SOURCE_BINDING_V1'):
            with self.subTest(feature=feature):
                self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
                readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                             "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                             "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
                self.assertIn('REPOSITORY_READ_PROGRESS_V1', readiness['reportDiagnosticFeatures'])
                self.assertIn('VOICE_RECOGNITION_LIFECYCLE_EVIDENCE_V1', readiness['reportDiagnosticFeatures'])
                with self.assertRaisesRegex(ValueError, 'reportDiagnosticFeatures'):
                    check_readiness('https://reports.project.org', lambda _: json.dumps(readiness, separators=(',', ':')).encode())
                readiness['reportDiagnosticFeatures'].append(feature)
                body = json.dumps(readiness, separators=(',', ':')).encode()
                self.assertLessEqual(len(body), MAX_READINESS_BYTES)
                check_readiness('https://reports.project.org', lambda _: body)

    def test_portuguese_voice_requires_distinct_receiver_capability(self):
        feature = "VOICE_PORTUGUESE_EVIDENCE_V1"
        self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())
        readiness["reportDiagnosticFeatures"].append(feature)
        body = json.dumps(readiness, separators=(",", ":")).encode()
        self.assertLessEqual(len(body), MAX_READINESS_BYTES)
        check_readiness("https://reports.project.org", lambda _: body)

    def test_policy_selection_requires_its_own_extended_reporter_capability(self):
        feature = "GITHUB_POLICY_SELECTION_FIELDS_V1"
        self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
        self.assertIn("CHANGED_POLICY_FIELDS_V1", readiness["reportDiagnosticFeatures"])
        self.assertIn("ISSUE_RECOVERY_DETAILS_V1", readiness["reportDiagnosticFeatures"])
        self.assertIn("CATALOG_MISSING_TOOL_IDENTITY_V1", readiness["reportDiagnosticFeatures"])
        body = json.dumps(readiness, separators=(",", ":")).encode()
        self.assertLessEqual(len(body), MAX_READINESS_BYTES)
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: body)
        readiness["reportDiagnosticFeatures"].append(feature)
        body = json.dumps(readiness, separators=(",", ":")).encode()
        self.assertLessEqual(len(body), MAX_READINESS_BYTES)
        check_readiness("https://reports.project.org", lambda _: body)

    def test_crawler_policy_fields_require_more_than_existing_profile_behavior_support(self):
        feature = "CRAWLER_POLICY_FIELDS_V1"
        self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted((REQUIRED_DIAGNOSTIC_FEATURES - {feature}) | {"PROFILE_BEHAVIOR_CHANGE_V1"})}
        self.assertIn("PROFILE_BEHAVIOR_CHANGE_V1", readiness["reportDiagnosticFeatures"])
        body = json.dumps(readiness, separators=(",", ":")).encode()
        self.assertLessEqual(len(body), MAX_READINESS_BYTES)
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: body)
        readiness["reportDiagnosticFeatures"].append(feature)
        body = json.dumps(readiness, separators=(",", ":")).encode()
        self.assertLessEqual(len(body), MAX_READINESS_BYTES)
        check_readiness("https://reports.project.org", lambda _: body)

    def test_catalog_missing_tool_identity_requires_more_than_legacy_recovery_support(self):
        feature = "CATALOG_MISSING_TOOL_IDENTITY_V1"
        self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
        self.assertIn("RECOVERY_REPORT_EVIDENCE_V1", readiness["reportDiagnosticFeatures"])
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())
        readiness["reportDiagnosticFeatures"].append(feature)
        body = json.dumps(readiness, separators=(",", ":")).encode()
        self.assertLessEqual(len(body), MAX_READINESS_BYTES)
        check_readiness("https://reports.project.org", lambda _: body)

    def test_deployment_probe_requires_replay_local_graph_and_provider_limit_evidence(self):
        for feature in ("SAVED_PAGE_REPLAY_EVIDENCE_V1", "GRAPH_LOCAL_CONTEXT_FAILURE_V1", "PROVIDER_LIMIT_CAUSE_EVIDENCE_V1", "PRIVACY_FINAL_REQUEST_EVIDENCE_V1"):
            with self.subTest(feature=feature):
                self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
                readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                             "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                             "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
                body = json.dumps(readiness, separators=(",", ":")).encode()
                self.assertLessEqual(len(body), MAX_READINESS_BYTES)
                with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
                    check_readiness("https://reports.project.org", lambda _: body)
                readiness["reportDiagnosticFeatures"].append(feature)
                check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())

    def test_tls_phase_and_read_revision_probe_require_the_existing_implemented_capabilities(self):
        for feature in ("TLS_TRANSPORT_PHASE_EVIDENCE_V1", "GITHUB_READ_REVISION_EVIDENCE_V1"):
            with self.subTest(feature=feature):
                self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
                readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                             "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                             "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
                with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
                    check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())
                readiness["reportDiagnosticFeatures"].append(feature)
                check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())

    def test_streaming_voice_reporter_probe_rejects_a_legacy_v1_receiver(self):
        feature = "VOICE_STREAMING_BACKEND_EVIDENCE_V1"
        self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
        self.assertIn("VOICE_EXECUTION_EVIDENCE_V1", readiness["reportDiagnosticFeatures"])
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())
        readiness["reportDiagnosticFeatures"].append(feature)
        check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())

    def test_framework_frames_require_the_extended_reporter_contract(self):
        feature = "FRAMEWORK_EXCEPTION_FRAMES_V1"
        self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())
        readiness["reportDiagnosticFeatures"].append(feature)
        check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())

    def test_compiled_pocket_and_its_pack_require_more_than_legacy_streaming_support(self):
        feature = "VOICE_POCKET_COMPILED_EVIDENCE_V1"
        self.assertIn(feature, REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {feature})}
        self.assertIn("VOICE_STREAMING_BACKEND_EVIDENCE_V1", readiness["reportDiagnosticFeatures"])
        self.assertIn("VOICE_STREAMING_INSTALL_EVIDENCE_V1", readiness["reportDiagnosticFeatures"])
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())
        readiness["reportDiagnosticFeatures"].append(feature)
        body = json.dumps(readiness, separators=(",", ":")).encode()
        self.assertLessEqual(len(body), MAX_READINESS_BYTES)
        check_readiness("https://reports.project.org", lambda _: body)

    def test_native_route_supports_builds_without_an_invented_service(self):
        self.assertEqual({"nativeGitHub": True, "reportingService": False}, validate("", "true"))

    def test_repository_progress_reports_require_the_shared_service_vocabulary(self):
        from authentication.repository_operation_report_contract import FEATURE
        self.assertIn(FEATURE, REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {FEATURE})}
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: json.dumps(readiness).encode())
        readiness["reportDiagnosticFeatures"].append(FEATURE)
        check_readiness("https://reports.project.org", lambda _: json.dumps(readiness).encode())

    def test_native_only_probe_does_not_require_a_hosted_service(self):
        output = StringIO()
        with patch("sys.argv", ["check_issue_reporting_configuration.py", "--origin", "", "--github-enabled", "true", "--probe-service"]), \
                patch("scripts.check_issue_reporting_configuration.check_readiness") as probe, redirect_stdout(output):
            main()
        probe.assert_not_called()
        self.assertEqual({"nativeGitHub": True, "reportingService": False}, json.loads(output.getvalue()))

    def test_hosted_recovery_reports_require_conversation_recovery_capability(self):
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {"CONVERSATION_RECOVERY_DIAGNOSTICS_V1"})}
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())

    def test_hosted_extended_readiness_accepts_conversation_recovery_and_future_features(self):
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES | {"CONVERSATION_RECOVERY_DIAGNOSTICS_V1", "FUTURE_OPTIONAL_DIAGNOSTICS_V1"})}
        check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())

    def test_hosted_visible_output_recovery_requires_additive_contract_capability(self):
        self.assertTrue({"EXECUTION_COMPLETION_EVIDENCE_V1", "VISIBLE_OUTPUT_RECOVERY_EVIDENCE_V1"} <= REQUIRED_DIAGNOSTIC_FEATURES)
        readiness = {"service": "gpt-mobile-issue-reporter", "version": 2,
                     "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                     "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {"VISIBLE_OUTPUT_RECOVERY_EVIDENCE_V1"})}
        with self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
            check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())
        readiness["reportDiagnosticFeatures"].append("VISIBLE_OUTPUT_RECOVERY_EVIDENCE_V1")
        check_readiness("https://reports.project.org", lambda _: json.dumps(readiness, separators=(",", ":")).encode())

    def test_disabling_both_routes_fails(self):
        with self.assertRaises(ValueError):
            validate("", "false")

    def test_missing_or_misspelled_native_configuration_is_not_truthy(self):
        for value in ("", "TRUE", "yes", "1"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                validate("", value)

    def test_placeholder_or_credential_redirect_origins_fail(self):
        for origin in ("http://reports.project.org", "https://reports.project.org:8443", "https://user:secret@reports.project.org", "https://reports.project.org/v1", "https://reports.project.org?next=1", "https://issue-report-pr-validation.invalid", "https://reports.example.org"):
            with self.subTest(origin=origin), self.assertRaises(ValueError):
                validate(origin, "true")

    def test_service_can_be_the_only_route(self):
        self.assertEqual({"nativeGitHub": False, "reportingService": True}, validate("https://reports.project.org", "false"))

    def test_readiness_supports_recovery_review_acceptance_and_retained_legacy_context_versions(self):
        observed = []
        def fetch(url):
            observed.append(url)
            return json.dumps({"service": "gpt-mobile-issue-reporter", "version": 2, "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                               "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES)}, separators=(",", ":")).encode()
        check_readiness("https://reports.project.org/", fetch)
        self.assertEqual(["https://reports.project.org/health/ready?capabilities=extended"], observed)
        for value in (
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, 4, 5, 6]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, 4, 5, 6, "7"]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, 4, 5]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, 4, 5, "6"]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, 4]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, 4, "5"]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, 4, True]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, "4"]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, True]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [4]},
            {"service": "other", "reportContextVersions": [1, 2, 3]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [True, 2, 3]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": ["1", "2", "3"]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [2]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [3]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 3]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [2, 3]},
            {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, "3"]},
            {"service": "gpt-mobile-issue-reporter"},
        ):
            with self.subTest(value=value), self.assertRaises(ValueError):
                check_readiness("https://reports.project.org", lambda _: json.dumps({"version": 2, "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES), **value}, separators=(",", ":")).encode())

    def test_current_deployment_requires_strict_protocol_two_and_every_required_feature(self):
        self.assertTrue({"TOOL_REPEAT_ADMISSION_EVIDENCE_V1", "TOOL_EVENT_PERSISTENCE_EVIDENCE_V1",
                         "ACCEPTANCE_OBSERVATION_CAUSES_V1", "ACCEPTANCE_EMPTY_EXPLANATION_V1", "GITHUB_ISSUE_INTAKE_EVIDENCE_V1", "SQLITE_CONSTRAINT_EVIDENCE_V1", "GITHUB_POLICY_RESPONSE_EVIDENCE_V1", "TOOL_REPEAT_HISTORY_EVIDENCE_V1", "GITHUB_CI_SEMANTIC_EVIDENCE_V1", "TOOL_INVENTORY_PAGINATION_EVIDENCE_V1", "GITHUB_SEARCH_VALIDATION_EVIDENCE_V1", "GITHUB_SEARCH_ARGUMENT_EVIDENCE_V1", "GATEWAY_CAPABILITY_EVIDENCE_V1"} <= REQUIRED_DIAGNOSTIC_FEATURES)
        ready = {"service": "gpt-mobile-issue-reporter", "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                 "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES)}
        for version in (None, True, False, "2", 2.0, [], {}, -1, 0, 1):
            # Isolate the protocol check from the independent readiness bound.
            value = {**ready, "reportDiagnosticFeatures": []}
            if version is not None:
                value["version"] = version
            with self.subTest(version=version), self.assertRaisesRegex(ValueError, "protocol version"):
                check_readiness("https://reports.project.org", lambda _: json.dumps(value, separators=(",", ":")).encode())
        for version in (2, 3):
            check_readiness("https://reports.project.org", lambda _: json.dumps({**ready, "version": version}, separators=(",", ":")).encode())
        for missing in REQUIRED_DIAGNOSTIC_FEATURES:
            value = {**ready, "version": 2, "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES - {missing})}
            with self.subTest(missing=missing), self.assertRaisesRegex(ValueError, "reportDiagnosticFeatures"):
                check_readiness("https://reports.project.org", lambda _: json.dumps(value, separators=(",", ":")).encode())

    def test_readiness_does_not_accept_unbounded_or_non_json_responses(self):
        for body in (b"x" * (MAX_READINESS_BYTES + 1), b"not-json", b"[]"):
            with self.subTest(size=len(body)), self.assertRaises(ValueError):
                check_readiness("https://reports.project.org", lambda _: body)

    def test_extended_readiness_enforces_exact_response_boundary(self):
        self.assertEqual(4096, MAX_READINESS_BYTES)
        ready = json.dumps({"service": "gpt-mobile-issue-reporter", "version": 2,
                            "reportContextVersions": [1, 2, 3, 4, 5, 6, 7],
                            "reportDiagnosticFeatures": sorted(REQUIRED_DIAGNOSTIC_FEATURES)},
                           separators=(",", ":")).encode()
        self.assertGreater(len(ready), 1024)
        bounded = ready + b" " * (MAX_READINESS_BYTES - len(ready))
        check_readiness("https://reports.project.org", lambda _: bounded)
        with self.assertRaisesRegex(ValueError, "response bound"):
            check_readiness("https://reports.project.org", lambda _: bounded + b" ")

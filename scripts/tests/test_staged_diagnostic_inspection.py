import copy
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile


SPEC = importlib.util.spec_from_file_location("staged_replay", Path(__file__).parents[1] / "replay_conversation_debug.py")
replay = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(replay)


class StagedDiagnosticInspectionTest(unittest.TestCase):
    def fixture(self):
        body = b'{"line":"recorded tool failure"}\n'
        stage = dict(id="critical_logs", fileName="critical-app-logs.jsonl", status="COMPLETED", critical=True,
                     records=1, evidenceRecords=1, bytes=len(body), sha256=hashlib.sha256(body).hexdigest())
        manifest = dict(schema=replay.STAGED_SCHEMA, stages=[stage], usefulRecords=1, capturedFully=False,
                        captureCompleted=True, criticalEvidenceAvailable=True, emptyCriticalEvidence=False,
                        retryRecommended=False)
        return manifest, body

    def write(self, directory, manifest, body):
        file = Path(directory) / "capture.zip"
        with zipfile.ZipFile(file, "w", zipfile.ZIP_DEFLATED) as archive:
            archive.writestr("critical-app-logs.jsonl", body)
            archive.writestr("manifest.json", json.dumps(manifest))
        return file

    def test_inspects_stages_without_claiming_task_or_reducer_replay(self):
        manifest, body = self.fixture()
        with tempfile.TemporaryDirectory() as directory:
            summary = replay.inspect_snapshot(replay.load_snapshot(self.write(directory, manifest, body)))
        self.assertEqual("retained-stages-verified", summary["result"])
        self.assertEqual("unavailable", summary["reducerReplay"])
        self.assertFalse(summary["capturedFully"])

    def test_suppressed_logs_need_fresh_capture_even_when_collection_finished(self):
        manifest, _ = self.fixture()
        body = b'{"line":"[diagnostic content omitted]"}\n'
        counts = dict(inspectedRecords=1, readableRecords=0, suppressedRecords=1, unreadableRecords=0)
        manifest["stages"][0].update(collectionCompleted=True, readability=counts, bytes=len(body),
                                     sha256=hashlib.sha256(body).hexdigest())
        preflight = dict(
            schema="diagnostics.readability.v1", historyComplete=False, newCaptureRequired=True,
            reasons=["CRITICAL_CONTENT_SUPPRESSED"], totalModelCalls=None,
            criticalLogs=dict(state="CONTENT_SUPPRESSED", counts=dict(counts), retentionWindowLimited=False, truncatedRecords=0),
            recentLogs=dict(state="NOT_INSPECTED"), invocations=dict(state="NOT_INSPECTED"),
            executionTimeRecordingPolicy="UNKNOWN_FROM_EXPORT", counterClock="UNIX_EPOCH_MILLISECONDS",
            scope="Redacted records in this archive part. Chunks and oversized records are unassessed. Recorder drop counters may overlap across sections.",
            invocationBasis="Readability requires observed status and start time. Model calls and network logging cannot be inferred from retained rows.")
        manifest.update(exportPreflight=preflight, needsAttention=True, retryRecommended=True,
                        captureCompletionPercent=100, recoveryAction="NEW_CAPTURE_REQUIRED", resumable=False)
        with tempfile.TemporaryDirectory() as directory:
            summary = replay.inspect_snapshot(replay.load_snapshot(self.write(directory, manifest, body)))
            self.assertEqual("partial", summary["result"])
            self.assertTrue(summary["newCaptureRequired"])
            self.assertEqual(preflight["reasons"], summary["captureReasons"])
            for bad in [dict(needsAttention=False), dict(retryRecommended=False), dict(captureCompletionPercent=99),
                        dict(recoveryAction="NONE"), dict(exportPreflight=dict(preflight, newCaptureRequired=1)),
                        dict(exportPreflight=dict(preflight, reasons=[])),
                        dict(needsAttention=False, retryRecommended=False,
                             exportPreflight=dict(preflight, newCaptureRequired=False, reasons=[]))]:
                with self.subTest(change=bad), self.assertRaises(ValueError):
                    replay.load_snapshot(self.write(directory, dict(manifest, **bad), body))
            preflight["criticalLogs"]["counts"]["suppressedRecords"] = True
            with self.assertRaises(ValueError):
                replay.load_snapshot(self.write(directory, manifest, body))

    def test_reference_and_chunk_gaps_do_not_imply_suppressed_content(self):
        stage = dict(fileName="critical-app-logs.jsonl", collectionCompleted=True, readability=dict(suppressedRecords=2))
        self.assertEqual("REFERENCED", replay._readability_section(dict(stage, sourceReference={}))["state"])
        self.assertEqual("CHECK_EARLIER_PART", replay._readability_section(dict(stage, continuedFrom={}))["state"])
        stage["readability"]["uninspectedChunks"] = 1
        self.assertEqual("INSPECTION_INCOMPLETE", replay._readability_section(stage)["state"])
        stage["readability"]["readableRecords"] = 1
        self.assertEqual("READABLE", replay._readability_section(stage)["state"])
        stage.update(fileName="invocations.jsonl", readability=dict(expectedRetainedRows=0))
        self.assertEqual("NO_RETAINED_INVOCATIONS", replay._readability_section(stage)["state"])

    def test_rejects_wrong_bytes_hash_and_record_count(self):
        manifest, body = self.fixture()
        with tempfile.TemporaryDirectory() as directory:
            for key, invalid in (("bytes", len(body) + 1), ("sha256", "0" * 64), ("records", 2)):
                broken = copy.deepcopy(manifest)
                broken["stages"][0][key] = invalid
                with self.subTest(key=key), self.assertRaises(ValueError):
                    replay.load_snapshot(self.write(directory, broken, body))

    def test_empty_logs_report_absence_even_with_explanation_record(self):
        manifest, _ = self.fixture()
        body = b'{"kind":"metadata","reason":"NO_RETAINED_LOGS"}\n'
        manifest["stages"][0].update(status="EMPTY", evidenceRecords=0, bytes=len(body),
                                     sha256=hashlib.sha256(body).hexdigest(), omissionReason="NO_RETAINED_LOGS")
        manifest.update(usefulRecords=0, criticalEvidenceAvailable=False, emptyCriticalEvidence=True, retryRecommended=True)
        with tempfile.TemporaryDirectory() as directory:
            summary = replay.inspect_snapshot(replay.load_snapshot(self.write(directory, manifest, body)))
        self.assertEqual("partial", summary["result"])
        self.assertFalse(summary["criticalEvidenceAvailable"])
        self.assertEqual(0, summary["usefulRecords"])

    def test_rejects_false_completeness_claim(self):
        manifest, body = self.fixture()
        manifest["capturedFully"] = True
        with tempfile.TemporaryDirectory() as directory, self.assertRaises(ValueError):
            replay.load_snapshot(self.write(directory, manifest, body))

    def source_limit_fixture(self):
        manifest, body = self.fixture()
        manifest.update(captureCompleted=False, needsAttention=True, retryRecommended=False)
        manifest["stages"][0].update(status="PARTIAL", collectionCompleted=True,
                                     omissionReason="RETAINED_SOURCE_OMISSIONS",
                                     omissions={"PROTECTED_PAYLOAD_BYTE_LIMIT": 2})
        return manifest, body

    def test_source_only_review_does_not_recommend_retry_or_claim_capture_is_complete(self):
        manifest, body = self.source_limit_fixture()
        with tempfile.TemporaryDirectory() as directory:
            summary = replay.inspect_snapshot(replay.load_snapshot(self.write(directory, manifest, body)))
        self.assertEqual("partial", summary["result"])
        self.assertTrue(summary["needsAttention"])
        self.assertFalse(summary["retryRecommended"])
        self.assertFalse(summary["captureCompleted"])

    def test_legacy_source_only_retry_flag_remains_readable(self):
        manifest, body = self.source_limit_fixture()
        manifest.pop("needsAttention")
        manifest["retryRecommended"] = True
        with tempfile.TemporaryDirectory() as directory:
            summary = replay.inspect_snapshot(replay.load_snapshot(self.write(directory, manifest, body)))
        self.assertEqual("partial", summary["result"])
        self.assertTrue(summary["needsAttention"])
        self.assertTrue(summary["retryRecommended"])

    def test_source_only_retry_and_attention_claims_require_matching_evidence(self):
        manifest, body = self.source_limit_fixture()
        changes = (
            lambda root: root.update(needsAttention=False),
            lambda root: root.update(needsAttention=1),
            lambda root: root.update(retryRecommended=True),
            lambda root: root["stages"][0].update(collectionCompleted=False),
            lambda root: root["stages"][0].pop("collectionCompleted"),
            lambda root: root["stages"][0].update(omissionReason="COLLECTOR_FAILURE"),
            lambda root: root["stages"][0].update(omissionReason=[]),
            lambda root: root["stages"][0].update(omissions={}),
            lambda root: root["stages"][0].update(omissions={"PROTECTED_PAYLOAD_BYTE_LIMIT": 0}),
            lambda root: root["stages"][0]["omissions"].update(COLLECTOR_FAILURE=1),
        )
        with tempfile.TemporaryDirectory() as directory:
            for index, change in enumerate(changes):
                broken = copy.deepcopy(manifest)
                change(broken)
                with self.subTest(change=index), self.assertRaisesRegex(ValueError, "completeness"):
                    replay.load_snapshot(self.write(directory, broken, body))
            ordinary = copy.deepcopy(manifest)
            ordinary.update(retryRecommended=True)
            ordinary["stages"][0].update(collectionCompleted=False, omissionReason="COLLECTOR_FAILURE")
            summary = replay.inspect_snapshot(replay.load_snapshot(self.write(directory, ordinary, body)))
            self.assertEqual("partial", summary["result"])
            self.assertTrue(summary["retryRecommended"])

    def test_critical_availability_counts_and_source_names_are_verified(self):
        manifest, body = self.fixture()
        manifest["evidenceAvailability"] = dict(
            criticalSectionCount=1, criticalSectionsWithEvidence=1,
            criticalSectionsWithoutEvidence=0, incompleteCriticalSections=0,
            availableCriticalSections=["critical_logs"], emptyCriticalSections=[],
            applicationLogRecords=1,
        )
        with tempfile.TemporaryDirectory() as directory:
            self.assertEqual(manifest, replay.load_snapshot(self.write(directory, manifest, body)))
            for key, invalid in (("criticalSectionsWithoutEvidence", 1), ("availableCriticalSections", []),
                                 ("criticalSectionCount", True), ("applicationLogRecords", 0)):
                broken = copy.deepcopy(manifest)
                broken["evidenceAvailability"][key] = invalid
                with self.subTest(key=key), self.assertRaisesRegex(ValueError, "evidence availability"):
                    replay.load_snapshot(self.write(directory, broken, body))

    def test_rejects_malformed_manifest_or_stage_with_validation_error(self):
        manifest, body = self.fixture()
        invalid_values = [[], dict(manifest, stages=[None])]
        malformed_name = copy.deepcopy(manifest)
        malformed_name["stages"][0]["fileName"] = 42
        invalid_values.append(malformed_name)
        with tempfile.TemporaryDirectory() as directory:
            for invalid in invalid_values:
                with self.subTest(manifest=invalid), self.assertRaises(ValueError):
                    replay.load_snapshot(self.write(directory, invalid, body))

    def test_rejects_ambiguous_manifest_keys_and_nonfinite_values(self):
        manifest, body = self.fixture()
        encoded = json.dumps(manifest)
        malformed = (
            (encoded.replace('"captureCompleted": true', '"captureCompleted": false, "captureCompleted": true'), "Duplicate"),
            (encoded.replace('"records": 1', '"records": 2, "records": 1'), "Duplicate"),
            (encoded[:-1] + ', "extra": NaN}', "Non-finite"),
            (encoded[:-1] + ', "extra": Infinity}', "Non-finite"),
            (encoded[:-1] + ', "extra": -Infinity}', "Non-finite"),
            (encoded[:-1] + ', "extra": 1e999}', "Non-finite"),
            (encoded[:-1] + ', "extra": -1e999}', "Non-finite"),
            (encoded[:-1] + ', "extra": {"nested": [1e309]}}', "Non-finite"),
        )
        with tempfile.TemporaryDirectory() as directory:
            for raw, reason in malformed:
                self.assertNotEqual(encoded, raw)
                path = Path(directory) / "capture.zip"
                with zipfile.ZipFile(path, "w") as archive:
                    archive.writestr("critical-app-logs.jsonl", body)
                    archive.writestr("manifest.json", raw)
                with self.subTest(reason=reason), self.assertRaisesRegex(ValueError, reason):
                    replay.load_snapshot(path)

    def test_stage_claim_types_are_strict_without_rejecting_reference_metadata(self):
        manifest, body = self.fixture()
        noncritical = dict(criticalEvidenceAvailable=False, emptyCriticalEvidence=False)
        empty = dict(usefulRecords=0, criticalEvidenceAvailable=False,
                     emptyCriticalEvidence=True, retryRecommended=True)
        changes = (
            lambda root: root.update(usefulRecords=True),
            lambda root: root.update(usefulRecords=1.0),
            lambda root: (root["stages"][0].update(critical=1), root.update(noncritical)),
            lambda root: (root["stages"][0].pop("critical"), root.update(noncritical)),
            lambda root: root["stages"][0].update(status=[]),
            lambda root: (root["stages"][0].update(status="EMPTY", evidenceRecords=0, omissionReason=1),
                          root.update(empty)),
            lambda root: (root["stages"][0].update(status="EMPTY", evidenceRecords=0, omissionReason=" "),
                          root.update(empty)),
        )
        with tempfile.TemporaryDirectory() as directory:
            for index, change in enumerate(changes):
                broken = copy.deepcopy(manifest)
                change(broken)
                with self.subTest(change=index), self.assertRaises(ValueError):
                    replay.load_snapshot(self.write(directory, broken, body))
            self.assertEqual(manifest, replay.load_snapshot(self.write(directory, manifest, body)))
            optional = copy.deepcopy(manifest)
            optional["stages"][0]["critical"] = False
            optional.update(noncritical)
            self.assertEqual(optional, replay.load_snapshot(self.write(directory, optional, body)))
            reference = copy.deepcopy(manifest)
            reference["stages"][0].update(evidenceRecords=0, sourceReference=dict(stage="critical_logs"))
            reference.update(empty)
            self.assertEqual(reference, replay.load_snapshot(self.write(directory, reference, body)))
            absent = copy.deepcopy(manifest)
            absent["stages"][0].update(status="EMPTY", evidenceRecords=0, omissionReason="NO_RETAINED_LOGS")
            absent.update(empty)
            self.assertEqual(absent, replay.load_snapshot(self.write(directory, absent, body)))

    def test_rejects_incomplete_final_line(self):
        manifest, body = self.fixture()
        body = body.rstrip(b"\n")
        manifest["stages"][0].update(bytes=len(body), records=0, evidenceRecords=0, status="PARTIAL", sha256=hashlib.sha256(body).hexdigest())
        with tempfile.TemporaryDirectory() as directory, self.assertRaises(ValueError):
            replay.load_snapshot(self.write(directory, manifest, body))


class DiagnosticBundleInspectionTest(unittest.TestCase):
    session = "11111111-1111-1111-1111-111111111111"
    first_name = f"partial-diagnostics-{session}-part-1-22222222-2222-2222-2222-222222222222.zip"
    latest_name = f"diagnostics-{session}-part-2-33333333-3333-3333-3333-333333333333.zip"

    def archive_bytes(self, entries):
        output = io.BytesIO()
        with zipfile.ZipFile(output, "w") as archive:
            for name, value in entries.items():
                info = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                archive.writestr(info, value)
        return output.getvalue()

    def descriptor(self, name, body, number):
        return dict(fileName=name, archivePart=number, bytes=len(body), sha256=hashlib.sha256(body).hexdigest())

    def fixture(self, content="private-record-content"):
        body = json.dumps(dict(record=content)).encode() + b"\n"
        first, _ = StagedDiagnosticInspectionTest().fixture()
        first.update(sessionId=self.session, sourceIdentityHash="a" * 64, archivePart=1,
                     previousArchive=None, captureCompleted=False, retryRecommended=True)
        stage = first["stages"][0]
        stage.update(status="PARTIAL", bytes=len(body), sha256=hashlib.sha256(body).hexdigest())
        original = self.archive_bytes({stage["fileName"]: body, "manifest.json": json.dumps(first)})
        descriptor = self.descriptor(self.first_name, original, 1)
        latest = copy.deepcopy(first)
        latest.update(archivePart=2, previousArchive=descriptor, captureCompleted=True, retryRecommended=False)
        latest["stages"][0].update(status="COMPLETED", continuedFrom=dict(
            archive=descriptor, stage=stage["id"],
            **{key: stage[key] for key in ("fileName", "sha256", "records", "bytes")},
        ))
        current = self.archive_bytes({stage["fileName"]: body, "manifest.json": json.dumps(latest)})
        return {self.first_name: original, self.latest_name: current}

    def write(self, directory, parts, *, missing=None, manifest_change=None):
        missing = missing or []
        manifest = dict(
            schema=replay.BUNDLE_SCHEMA, sessionId=self.session, latestArchive=self.latest_name,
            captureCompleted=True, dependencyClosureComplete=not missing, shareComplete=not missing,
            capturedFully=False, missingParts=missing, dependencyListTruncated=False,
            parts=[self.descriptor(name, body, 1 if name == self.first_name else 2) for name, body in parts.items()],
        )
        if manifest_change:
            manifest_change(manifest)
        path = Path(directory) / "bundle.zip"
        path.write_bytes(self.archive_bytes(dict(parts, **{"manifest.json": json.dumps(manifest)})))
        return path

    def changed_part(self, parts, name, change):
        result = dict(parts)
        with zipfile.ZipFile(io.BytesIO(parts[name])) as archive:
            entries = {entry: archive.read(entry) for entry in archive.namelist()}
        manifest = json.loads(entries["manifest.json"])
        change(manifest)
        entries["manifest.json"] = json.dumps(manifest)
        result[name] = self.archive_bytes(entries)
        return result

    def test_inspects_nested_originals_with_verified_dependencies_and_bounded_streaming(self):
        with tempfile.TemporaryDirectory() as directory:
            path = self.write(directory, self.fixture())
            with patch.object(zipfile.ZipFile, "read", side_effect=AssertionError("read complete parts only in test fixtures")):
                summary = replay.inspect_snapshot(replay.load_snapshot(path))
        self.assertEqual(replay.BUNDLE_INSPECTION_SCHEMA, summary["schema"])
        self.assertEqual("retained-bundle-parts-verified", summary["result"])
        self.assertEqual(2, summary["verifiedPartCount"])
        self.assertTrue(summary["dependencyClosureComplete"])
        self.assertFalse(summary["capturedFully"])
        self.assertEqual("not-verified", summary["taskCompletion"])
        self.assertEqual("unavailable", summary["providerDeltaReplay"])
        self.assertEqual("unavailable", summary["reducerReplay"])
        self.assertNotIn("private-record-content", json.dumps(summary))

    def test_missing_dependencies_keep_available_parts_and_actionable_partial_state(self):
        parts = self.fixture()
        parts.pop(self.first_name)
        with tempfile.TemporaryDirectory() as directory:
            path = self.write(directory, parts, missing=[dict(fileName=self.first_name, reason="ARCHIVE_UNAVAILABLE")])
            summary = replay.inspect_snapshot(replay.load_snapshot(path))
        self.assertEqual("partial", summary["result"])
        self.assertTrue(summary["captureCompleted"])
        self.assertFalse(summary["dependencyClosureComplete"])
        self.assertEqual(1, summary["verifiedPartCount"])
        self.assertEqual(self.first_name, summary["unresolvedDependencies"][0]["fileName"])
        self.assertIn("Obtain the missing", summary["recoveryAction"])

    def test_complete_dependency_closure_does_not_hide_source_only_omissions(self):
        def source_limits(root):
            root.update(captureCompleted=False, needsAttention=True, retryRecommended=False)
            root["stages"][0].update(status="PARTIAL", collectionCompleted=True,
                                     omissionReason="PROTECTED_PAYLOAD_BYTE_LIMIT",
                                     omissions={"PROTECTED_PAYLOAD_BYTE_LIMIT": 1})

        parts = self.changed_part(self.fixture(), self.latest_name, source_limits)
        with tempfile.TemporaryDirectory() as directory:
            summary = replay.load_snapshot(self.write(directory, parts,
                manifest_change=lambda root: root.update(captureCompleted=False, shareComplete=False)))
        self.assertTrue(summary["dependencyClosureComplete"])
        self.assertEqual("partial", summary["result"])
        self.assertFalse(summary["captureCompleted"])
        self.assertTrue(summary["needsAttention"])
        self.assertFalse(summary["retryRecommended"])

    def test_unreported_missing_part_cannot_claim_dependency_closure(self):
        parts = self.fixture()
        parts.pop(self.first_name)
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, "complete dependencies"):
            replay.load_snapshot(self.write(directory, parts))

    def test_rejects_outer_digest_size_duplicate_and_false_completion_claims(self):
        changes = [
            lambda root: root["parts"][0].update(sha256="0" * 64),
            lambda root: root["parts"][0].update(bytes=root["parts"][0]["bytes"] + 1),
            lambda root: root["parts"].append(root["parts"][0]),
            lambda root: root.update(capturedFully=True),
            lambda root: root.update(captureCompleted=False, shareComplete=False),
            lambda root: root.update(shareComplete=False),
            lambda root: root.update(latestArchive="missing.zip"),
        ]
        with tempfile.TemporaryDirectory() as directory:
            for index, change in enumerate(changes):
                with self.subTest(change=index), self.assertRaises(ValueError):
                    replay.load_snapshot(self.write(directory, self.fixture(), manifest_change=change))

    def test_rejects_ambiguous_nested_manifest_even_with_updated_outer_digest(self):
        parts = self.fixture()
        with zipfile.ZipFile(io.BytesIO(parts[self.latest_name])) as archive:
            entries = {entry: archive.read(entry) for entry in archive.namelist()}
        raw = entries["manifest.json"]
        entries["manifest.json"] = raw.replace(b'"records": 1', b'"records": 2, "records": 1', 1)
        self.assertNotEqual(raw, entries["manifest.json"])
        parts[self.latest_name] = self.archive_bytes(entries)
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, "Duplicate"):
            replay.load_snapshot(self.write(directory, parts))

    def test_rejects_inner_stage_corruption_even_after_outer_digest_is_updated(self):
        parts = self.changed_part(self.fixture(), self.latest_name, lambda root: root["stages"][0].update(sha256="0" * 64))
        with tempfile.TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, "stage digest"):
            replay.load_snapshot(self.write(directory, parts))

    def test_rejects_cross_session_cross_source_and_recursive_bundle_members(self):
        changes = [
            lambda root: root.update(sessionId="44444444-4444-4444-4444-444444444444"),
            lambda root: root.update(sourceIdentityHash="b" * 64),
            lambda root: root.update(schema=replay.BUNDLE_SCHEMA),
        ]
        with tempfile.TemporaryDirectory() as directory:
            for index, change in enumerate(changes):
                parts = self.changed_part(self.fixture(), self.latest_name, change)
                with self.subTest(change=index), self.assertRaisesRegex(ValueError, "source|schema"):
                    replay.load_snapshot(self.write(directory, parts))

    def test_rejects_traversal_members_cycles_and_wrong_stage_references(self):
        changes = [
            lambda root: root["previousArchive"].update(fileName="../outside.zip"),
            lambda root: root["previousArchive"].update(fileName=self.latest_name, archivePart=2),
            lambda root: root["stages"][0]["continuedFrom"].update(sha256="f" * 64),
        ]
        with tempfile.TemporaryDirectory() as directory:
            for index, change in enumerate(changes):
                parts = self.changed_part(self.fixture(), self.latest_name, change)
                with self.subTest(change=index), self.assertRaisesRegex(ValueError, "complete dependencies"):
                    replay.load_snapshot(self.write(directory, parts))
            with self.assertRaisesRegex(ValueError, "Invalid or duplicate"):
                replay.load_snapshot(self.write(directory, self.fixture(), manifest_change=lambda root: root["parts"][0].update(fileName="../outside.zip")))
            self.assertFalse((Path(directory).parent / "outside.zip").exists())

    def test_stage_dependency_counts_require_exact_json_types(self):
        # Python treats True, 1 and 1.0 as equal; archive evidence must not.
        changes = (
            lambda reference: reference.update(records=True),
            lambda reference: reference.update(records=1.0),
            lambda reference: reference.update(bytes=float(reference["bytes"])),
        )
        with tempfile.TemporaryDirectory() as directory:
            for index, change in enumerate(changes):
                parts = self.changed_part(self.fixture(), self.latest_name,
                                          lambda root: change(root["stages"][0]["continuedFrom"]))
                with self.subTest(change=index), self.assertRaisesRegex(ValueError, "complete dependencies"):
                    replay.load_snapshot(self.write(directory, parts))
                partial = replay.load_snapshot(self.write(directory, parts, missing=[
                    dict(fileName=self.first_name, reason="STAGE_REFERENCE_MISMATCH"),
                ]))
                self.assertFalse(partial["dependencyClosureComplete"])
                self.assertEqual("partial", partial["result"])
                self.assertEqual("STAGE_REFERENCE_MISMATCH", partial["unresolvedDependencies"][0]["reason"])
            self.assertTrue(replay.load_snapshot(self.write(directory, self.fixture()))["dependencyClosureComplete"])

    def test_enforces_cumulative_inflation_and_part_count_limits(self):
        parts = self.fixture(content="a" * 20000)
        expanded = []
        for body in parts.values():
            with zipfile.ZipFile(io.BytesIO(body)) as archive:
                expanded.append(sum(entry.file_size for entry in archive.infolist()))
        limit = max(expanded) + min(expanded) // 2
        self.assertGreater(limit, sum(map(len, parts.values())))
        with tempfile.TemporaryDirectory() as directory:
            path = self.write(directory, parts)
            with patch.object(replay, "MAX_BUNDLE_BYTES", limit), self.assertRaisesRegex(ValueError, "cumulative expanded"):
                replay.load_snapshot(path)
            path = self.write(directory, self.fixture(), manifest_change=lambda root: root.update(parts=[root["parts"][0]] * 65))
            with self.assertRaisesRegex(ValueError, "dependency inventory"):
                replay.load_snapshot(path)

    def test_cli_accepts_final_share_and_reports_only_metadata(self):
        with tempfile.TemporaryDirectory() as directory:
            path = self.write(directory, self.fixture())
            result = subprocess.run([sys.executable, str(Path(__file__).parents[1] / "replay_conversation_debug.py"), str(path)],
                                    check=False, capture_output=True, text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("retained-bundle-parts-verified", json.loads(result.stdout)["result"])
        self.assertNotIn("private-record-content", result.stdout)


if __name__ == "__main__":
    unittest.main()

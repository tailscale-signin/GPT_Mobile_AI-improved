import copy
import hashlib
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import qualify_benchmark_exports as qualification


class BenchmarkExportQualificationTest(unittest.TestCase):
    sha = "a" * 40
    apk = "b" * 64

    def report(self, mode, policy, run_id):
        fixtures = []
        if mode == "STANDARD":
            fixtures.extend({"id": "q" + str(i), "category": "reasoning", "fixtureSetVersion": 5,
                             "intelligenceQuestions": [{"id": f"q{i}-{j}"} for j in range(8)]} for i in range(6))
            for key in ("release-gate", "security-review", "pagination", "copilot-handshake", "unknown-dispatch",
                        "agent-merge", "copilot-default-off"):
                fixtures.append({"id": "github-engineering-v1:" + key, "category": "tools", "workload": "github_engineering_fixture_v1"})
            fixtures.extend({"id": "tool" + str(i), "category": "tools"} for i in range(9))
            fixtures.extend([{"id": "basic1", "category": "text"}, {"id": "basic2", "category": "text"},
                             {"id": "warm", "category": "speed", "warmup": True}, {"id": "speed", "category": "speed"}])
        else:
            fixtures.extend({"id": f"q{i}", "category": "reasoning", "fixtureSetVersion": 5,
                             "intelligenceQuestions": [{"id": f"q{i}"}]} for i in range(48))
            fixtures.extend({"id": f"basic{i}", "category": "text"} for i in range(14))
        for fixture in fixtures:
            fixture.setdefault("workload", "synthetic")
            fixture["validatorVersion"] = "benchmark-validator-v5"
            fixture["contentHash"] = hashlib.sha256(fixture["id"].encode()).hexdigest()
        samples = [{"testId": f["id"], "category": f["category"], "warmup": f.get("warmup", False), "outcome": "PASSED",
                    "workload": f["workload"], "validatorVersion": f["validatorVersion"],
                    "fixtureContentHash": f["contentHash"],
                    "attemptId": run_id + f["id"], "physicalRequestIds": [run_id + f["id"]],
                    "requestDispatched": True, "terminalReceived": True, "dispositionOnly": False,
                    "rounds": [{"reportedModelIds": ["test-model"]}],
                    "settingsReceipt": {"observed": {"fields": {"servingProvider": "test-route"}}}} for f in fixtures]
        for sample, fixture in zip(samples, fixtures):
            if "intelligenceQuestions" in fixture:
                sample["intelligenceSemantics"] = {"status": "GRADED", "fixtureVersion": 5,
                    "answerObservations": {q["id"]: {"semanticValueMatch": True, "reason": None} for q in fixture["intelligenceQuestions"]}}
            if fixture["category"] == "tools":
                sample["toolAssessment"] = dict(firstPassWorkflowCompleted=True, workflowCompleted=True,
                                                attemptedCalls=1, successfulCalls=1)
            if fixture["workload"] == "github_engineering_fixture_v1":
                sample["evidenceScope"] = "OFFLINE_ENGINEERING_SIMULATION"
                sample["validation"] = dict(factualCorrect=True, formatCompliant=True, protocolCompliant=True)
                sample["fixtureCallReceipts"] = [dict(
                    callIdHash="call", ordinal=1, round=0, disposition="EXECUTED_SUCCESS",
                    dispatched=True, schemaValid=True, relevantProgress=True,
                )]
        samples[-1].update(timingEligible=True, firstTextMs=10, lastTextMs=100, chunks=3,
                           referenceDecodeTokens=140, referenceTokens=150)
        run = dict(id=run_id, mode=mode, executionPolicy=policy, appCommit=self.sha, installedApkSetSha256=self.apk,
                   profileUid="p", suiteVersion=17, scoringVersion=6, fixtureSetVersion=5,
                   measurementVersion=2, fixtureExecutionPolicy="fixture-execution-v3",
                   finished=True, local=False, caseManifest=fixtures, samples=samples,
                   setupMode="FULL_QUALIFICATION", fixtureManifestHash="c" * 64,
                   matchedProfileKey="d" * 64, fixtureRotationSeed=5)
        run["readiness"] = dict(startedAt=1, finishedAt=2, executionPolicy=policy,
                                requiredCheckIds=["initialization"],
                                checks=[dict(id="initialization", status="PASSED")],
                                probes=[dict(id="readiness-text", state="TERMINAL", passed=True,
                                             sample=dict(testId="readiness-text", outcome="PASSED",
                                                         attemptId=run_id + "-readiness",
                                                         physicalRequestIds=[run_id + "-readiness"],
                                                         requestDispatched=True, terminalReceived=True))])
        run["readiness"]["checks"][0]["sample"] = run["readiness"]["probes"][0]["sample"]
        if mode == "STANDARD":
            readiness = run["readiness"]
            for key, probe_id in (("tools", "readiness-tools"),
                                  ("workload:engineering-chain", "readiness-engineering-chain"),
                                  ("workload:visible-answer", "readiness-visible-answer-0")):
                sample = dict(testId=probe_id, outcome="PASSED",
                              attemptId=run_id + probe_id, physicalRequestIds=[run_id + probe_id],
                              requestDispatched=True, terminalReceived=True)
                readiness["requiredCheckIds"].append(key)
                readiness["checks"].append(dict(id=key, status="PASSED", sample=sample))
                readiness["probes"].append(dict(id=probe_id, state="TERMINAL", passed=True, sample=sample))
        targets = dict(policy="december-10-benchmark-targets-v1", commit=self.sha, installedApkSetSha256=self.apk,
                       evidenceBound=True, suiteVersion=17, scoringVersion=6, fixtureSetVersion=5,
                       unexpectedUnits=0, visibleBudgetFailures=0)
        for name, limit in qualification.TARGETS.items():
            count = {"firstPassTools": 16, "engineeringStrict": 7, "engineeringDelivered": 7, "relevantSuccessfulCalls": 7}.get(name, 1)
            targets[name] = dict(minimumPercent=limit, count=count, plannedOrObserved=count, met=True)
        targets["strictSuccess"] = dict(minimumPercent=98 if mode == "DIAGNOSTIC" else 95, count=62 if mode == "DIAGNOSTIC" else 25,
                                        plannedOrObserved=62 if mode == "DIAGNOSTIC" else 25, met=True)
        return dict(format="gptmobile.benchmarks.v3", runs=[run], perRunMetrics=[dict(runId=run_id, acceptanceTargets=targets)])

    def setUp(self):
        self.three = [self.report("DIAGNOSTIC", qualification.NATIVE, "d"), self.report("STANDARD", qualification.NATIVE, "n"),
                      self.report("STANDARD", qualification.ASSISTED, "i")]

    def qualify(self, exports):
        return qualification.qualify(exports, self.sha, self.apk, "p")

    def test_acceptance_summary_binds_exact_grading_contract(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for key in ("suiteVersion", "scoringVersion", "fixtureSetVersion"):
            original = self.three[1]["runs"][0][key]
            for value in (None, True, False, original + 1, float(original), str(original), [], {}):
                with self.subTest(key=key, value=value):
                    reports = copy.deepcopy(self.three)
                    reports[1]["perRunMetrics"][0]["acceptanceTargets"][key] = value
                    result = self.qualify(reports)
                    self.assertIsNone(result["runs"]["n"]["checks"]["evidence"])
                    self.assertNotEqual("MET", result["benchmarkTargetStatus"])
            reports = copy.deepcopy(self.three)
            del reports[1]["perRunMetrics"][0]["acceptanceTargets"][key]
            self.assertNotEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
        for key in ("scoringVersion", "fixtureSetVersion", "measurementVersion", "fixtureExecutionPolicy"):
            reports = copy.deepcopy(self.three)
            del reports[1]["runs"][0][key]
            self.assertNotEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_matched_modes_and_repeats_require_same_grading_measurement_contract(self):
        for key, value in (("scoringVersion", 7), ("fixtureSetVersion", 6),
                           ("measurementVersion", 3), ("fixtureExecutionPolicy", "other")):
            with self.subTest(key=key):
                reports = copy.deepcopy(self.three)
                reports[2]["runs"][0][key] = value
                if key in ("scoringVersion", "fixtureSetVersion"):
                    reports[2]["perRunMetrics"][0]["acceptanceTargets"][key] = value
                result = self.qualify(reports)
                self.assertFalse(result["hasMatchedStandardModes"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
                repeat = self.report("STANDARD", qualification.NATIVE, "repeat")
                repeat["runs"][0][key] = value
                if key in ("scoringVersion", "fixtureSetVersion"):
                    repeat["perRunMetrics"][0]["acceptanceTargets"][key] = value
                self.assertEqual([], self.qualify(self.three + [repeat])["matchedRepeatReliability"])
        duplicate = copy.deepcopy(self.three[1])
        duplicate["runs"][0]["measurementVersion"] = 3
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(self.three + [duplicate])

    def test_deduplicates_and_qualifies_only_matched_evidence(self):
        result = self.qualify(self.three + self.three)
        self.assertEqual(("MET", 3), (result["benchmarkTargetStatus"], result["uniqueRuns"]))
        self.three[1]["runs"][0]["fixtureRotationSeed"] += 1
        self.assertEqual("INCOMPLETE", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_malformed_export_inventory_boundaries_fail_closed(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        invalid = (None, False, True, 0, 1, "", {}, "bad", [None], [False], [0], ["bad"], [[]])
        for field in ("runs", "perRunMetrics", "samples", "caseManifest", "checks", "probes"):
            for value in invalid:
                with self.subTest(field=field, value=value):
                    reports = copy.deepcopy(self.three)
                    export = reports[2]
                    run = export["runs"][0]
                    owner = (export if field in ("runs", "perRunMetrics")
                             else run if field in ("samples", "caseManifest")
                             else run["readiness"])
                    owner[field] = value
                    with self.assertRaisesRegex(ValueError, "Malformed benchmark"):
                        self.qualify(reports)
        for field in ("checks", "probes"):
            for value in (False, True, 0, 1, "", [], "bad"):
                with self.subTest(field=field, sample=value):
                    reports = copy.deepcopy(self.three)
                    reports[2]["runs"][0]["readiness"][field][0]["sample"] = value
                    with self.assertRaisesRegex(ValueError, "Malformed benchmark readiness"):
                        self.qualify(reports)
        for value in (False, True, 0, 1, "", [], "bad"):
            with self.subTest(readiness=value):
                reports = copy.deepcopy(self.three)
                reports[2]["runs"][0]["readiness"] = value
                with self.assertRaisesRegex(ValueError, "Malformed benchmark readiness"):
                    self.qualify(reports)
            with self.subTest(targets=value):
                reports = copy.deepcopy(self.three)
                reports[2]["perRunMetrics"][0]["acceptanceTargets"] = value
                with self.assertRaisesRegex(ValueError, "Malformed benchmark acceptanceTargets"):
                    self.qualify(reports)
        reports = copy.deepcopy(self.three)
        reports[2]["runs"][0]["readiness"] = None
        self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])
        # An unrelated revision's malformed evidence must not contaminate this cohort.
        unrelated = copy.deepcopy(self.three[2])
        unrelated["runs"][0]["appCommit"] = "e" * 40
        unrelated["runs"][0]["samples"] = False
        self.assertEqual("MET", self.qualify(self.three + [unrelated])["benchmarkTargetStatus"])
        self.assertEqual("MET", self.qualify(self.three + [{"format": "gptmobile.benchmarks.v3"}])["benchmarkTargetStatus"])


    def test_fixture_partition_requires_typed_warmup_and_nonblank_category(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for field, value, use_warmup in (
                ("warmup", 0, False), ("warmup", 1, True), ("warmup", None, False),
                ("warmup", "", False), ("category", "", False), ("category", None, False)):
            with self.subTest(field=field, value=value, use_warmup=use_warmup):
                reports = copy.deepcopy(self.three)
                for report in reports[1:]:
                    run = report["runs"][0]
                    fixture = next(f for f in run["caseManifest"]
                                   if f.get("warmup", False) is use_warmup
                                   and f["category"] == ("speed" if use_warmup else "text"))
                    sample = next(s for s in run["samples"] if s["testId"] == fixture["id"])
                    fixture[field] = sample[field] = value
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["evidence"])
                self.assertIsNone(result["runs"]["i"]["checks"]["evidence"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        reports = copy.deepcopy(self.three)
        sample = reports[1]["runs"][0]["samples"][0]
        sample["warmup"] = 0
        self.assertIsNone(self.qualify(reports)["runs"]["n"]["checks"]["evidence"])
        sample.pop("warmup")
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])


    def test_fixture_question_inventory_rejects_malformed_or_ambiguous_identities(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        invalid = (None, False, 0, "", {}, "q", [None], ["q"], [{}],
                   [{"id": None}], [{"id": 1}], [{"id": True}], [{"id": []}],
                   [{"id": {}}], [{"id": " "}], [{"id": "q"}, {"id": "q"}])
        for questions in invalid:
            with self.subTest(questions=questions):
                reports = copy.deepcopy(self.three)
                for report in reports[1:]:
                    report["runs"][0]["caseManifest"][0]["intelligenceQuestions"] = questions
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["evidence"])
                self.assertIsNone(result["runs"]["i"]["checks"]["evidence"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        reports = copy.deepcopy(self.three)
        for report in reports[1:]:
            fixtures = report["runs"][0]["caseManifest"]
            fixtures[1]["intelligenceQuestions"][0]["id"] = fixtures[0]["intelligenceQuestions"][0]["id"]
        self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])
        self.assertEqual([], qualification.fixture_question_ids({}))
        self.assertEqual([], qualification.fixture_question_ids({"intelligenceQuestions": []}))
        self.assertEqual("typed-question-inventory-v1", self.qualify(self.three)["fixtureQuestionEvidencePolicy"])


    def test_case_inventory_rejects_nonstring_and_blank_identities(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for collection, field in (("caseManifest", "id"), ("samples", "testId")):
            for identity in (None, False, True, 0, 17.0, [], {}, ["x"], {"x": 1}, "", " ", "\t"):
                with self.subTest(collection=collection, field=field, identity=identity):
                    reports = copy.deepcopy(self.three)
                    row = reports[1]["runs"][0][collection][0]
                    row[field] = identity
                    original = copy.deepcopy(reports)
                    result = self.qualify(reports)
                    self.assertIsNone(result["runs"]["n"]["checks"]["evidence"])
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertEqual(original, reports)
        for field in ("id", "testId"):
            self.assertFalse(qualification.case_identity_valid({}, field))
            self.assertTrue(qualification.case_identity_valid({field: "1"}, field))
        self.assertEqual("typed-case-identity-v1", self.qualify(self.three)["caseIdentityEvidencePolicy"])

    def test_speed_target_requires_actual_streaming_evidence_and_immutable_measurements(self):
        baseline = self.qualify(self.three)
        self.assertEqual("MET", baseline["benchmarkTargetStatus"])
        self.assertEqual("retained-stream-measurement-v6", baseline["speedEvidencePolicy"])
        self.assertEqual("retained-output-cutoff-observation-v4", baseline["visibleBudgetEvidencePolicy"])
        for field, value in (
                ("firstTextMs", None), ("lastTextMs", None), ("firstTextMs", -1),
                ("lastTextMs", 10), ("chunks", 1), ("referenceDecodeTokens", 0),
                ("firstTextMs", True), ("referenceDecodeTokens", 151),
                ("lastTextMs", 2**63), ("chunks", 2**31),
                ("validation", {"gradePassed": False}), ("throughputExclusion", "excluded"),
                ("terminalReceived", False), ("dispositionOnly", True)):
            with self.subTest(field=field, value=value):
                reports = copy.deepcopy(self.three)
                reports[1]["runs"][0]["samples"][-1][field] = value
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["qualifiedSpeed"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
        changed = copy.deepcopy(self.three[1])
        changed["runs"][0]["samples"][-1]["lastTextMs"] += 1
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(self.three + [changed])

    def test_android_timing_exclusion_blocks_speed_and_repeat_evidence(self):
        reports = copy.deepcopy(self.three) + [
            self.report("STANDARD", qualification.NATIVE, "r2"),
            self.report("STANDARD", qualification.NATIVE, "r3"),
        ]
        for value in ("excluded", "", False, 0, [], {}):
            with self.subTest(value=value):
                candidate = copy.deepcopy(reports)
                sample = candidate[-1]["runs"][0]["samples"][-1]
                sample["timingExclusionReason"] = value
                before = copy.deepcopy(candidate)
                result = self.qualify(candidate)
                self.assertIsNone(result["runs"]["r3"]["checks"]["qualifiedSpeed"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
                cohort, = result["matchedRepeatReliability"]
                for field in ("firstTextMs", "streamDecodeDurationMs"):
                    self.assertEqual(dict(plannedRepeats=3, sampleCount=2, medianMs=None, p95Ms=None),
                                     cohort["caseRepeatTimings"]["speed"][field])
                self.assertEqual(before, candidate)
        first = copy.deepcopy(self.three)
        first[1]["runs"][0]["samples"][-1]["timingExclusionReason"] = "excluded-a"
        second = copy.deepcopy(first[1])
        second["runs"][0]["samples"][-1]["timingExclusionReason"] = "excluded-b"
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(first + [second])
        positive = copy.deepcopy(self.three)
        positive[1]["runs"][0]["samples"][-1]["timingExclusionReason"] = None
        self.assertEqual("MET", self.qualify(positive)["benchmarkTargetStatus"])

    def test_native_cohort_rejects_assistance_and_contradictory_policy_receipts(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for key, value in (
                ("settingsReceipt", {"executionPolicy": qualification.ASSISTED,
                                     "observed": {"fields": {"servingProvider": "test-route"}}}),
                ("assistedOutcome", {"correctedFormat": True}),
                ("assistedOutcome", {"repair": {"requestDispatched": False}}),
                ("assistedOutcome", {"correctedFormat": 1}),
                ("assistedOutcome", {"repair": False}),
                ("assistedOutcome", [])):
            with self.subTest(key=key, value=value):
                reports = copy.deepcopy(self.three)
                sample = reports[1]["runs"][0]["samples"][0]
                sample[key] = value
                original = copy.deepcopy(sample)
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["executionPolicyEvidence"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
                self.assertEqual(original, sample)
        reports = copy.deepcopy(self.three)
        sample = reports[1]["runs"][0]["samples"][0]
        sample["assistedOutcome"] = {"deliveredAnswerMatches": True, "correctedFormat": False}
        sample["settingsReceipt"]["executionPolicy"] = qualification.NATIVE
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
        reports[2]["runs"][0]["samples"][0]["assistedOutcome"] = {"correctedFormat": True}
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_assistance_lineage_requires_explicit_policy(self):
        legacy = dict(deliveredAnswerMatches=True, correctedFormat=False, verifiedWorkflow=True)
        digest = "a" * 64
        for policy in (None, "benchmark-assisted-delivery-v1", "other"):
            for key, value in (("deliverySource", "AUTHORIZED_PUBLIC_TOOL_RESULT"),
                               ("publicField", "CODE"), ("sourceReceiptIds", ["receipt"]),
                               ("sourceReceiptIds", None), ("sourceReceiptIds", False),
                               ("failureCode", "PUBLIC_SCALAR_MISSING"),
                               ("correctedAnswerDigest", digest)):
                with self.subTest(policy=policy, key=key, value=value):
                    receipt = dict(legacy, policy=policy, **{key: value})
                    for index, lane in ((1, qualification.NATIVE), (2, qualification.ASSISTED)):
                        reports = copy.deepcopy(self.three)
                        sample = reports[index]["runs"][0]["samples"][0]
                        sample["assistedOutcome"] = receipt
                        original = copy.deepcopy(reports)
                        self.assertFalse(qualification.sample_policy_consistent(sample, lane))
                        result = self.qualify(reports)
                        self.assertIsNone(result["runs"]["n" if index == 1 else "i"]["checks"]["executionPolicyEvidence"])
                        self.assertNotEqual("MET", result["benchmarkTargetStatus"])
                        self.assertEqual(original, reports)
        for receipt in (legacy, dict(legacy, sourceReceiptIds=[], deliverySource=None,
                                     publicField=None, failureCode=None)):
            self.assertTrue(qualification.sample_policy_consistent(
                {"assistedOutcome": receipt}, qualification.NATIVE))
        public = dict(legacy, policy="benchmark-assisted-public-scalar-v2",
                      taskValidationPassed=True, correctedAnswerDigest=digest,
                      deliverySource="AUTHORIZED_PUBLIC_TOOL_RESULT",
                      publicField="CODE", sourceReceiptIds=["receipt"])
        self.assertFalse(qualification.sample_policy_consistent(
            {"assistedOutcome": public}, qualification.NATIVE))
        self.assertTrue(qualification.sample_policy_consistent(
            {"assistedOutcome": public}, qualification.ASSISTED))
        correction = dict(legacy, correctedFormat=True, correctedAnswerDigest=digest)
        self.assertTrue(qualification.sample_policy_consistent(
            {"assistedOutcome": correction}, qualification.ASSISTED))

    def test_current_assistance_receipts_bind_original_and_corrected_delivery(self):
        digest = "a" * 64
        public = dict(policy="benchmark-assisted-public-scalar-v2", verifiedWorkflow=True,
                      deliveredAnswerMatches=True, correctedFormat=True, taskValidationPassed=True,
                      correctedAnswerDigest=digest, deliverySource="AUTHORIZED_PUBLIC_TOOL_RESULT",
                      publicField="FIXTURE_CODE", sourceReceiptIds=["receipt"])
        repair = dict(verifiedWorkflow=True, deliveredAnswerMatches=True, correctedFormat=True,
                      taskValidationPassed=True, correctedAnswerDigest=digest,
                      repair=dict(kind="FORMAT", outcome="PASSED", terminalReceived=True,
                                  requestDispatched=True, answerHash=digest))
        for good in (public, repair):
            self.assertTrue(qualification.sample_policy_consistent({"assistedOutcome": good}, qualification.ASSISTED))
            self.assertFalse(qualification.sample_policy_consistent({"assistedOutcome": good}, qualification.NATIVE))
            for field, value in (("deliveredAnswerMatches", 1), ("verifiedWorkflow", 1),
                                 ("taskValidationPassed", 1), ("deliveredAnswerMatches", False),
                                 ("correctedAnswerDigest", "bad")):
                with self.subTest(field=field, value=value):
                    self.assertFalse(qualification.assistance_receipt_consistent(dict(good, **{field: value})))
        for field, value in (("sourceReceiptIds", []), ("sourceReceiptIds", ["receipt", "receipt"]),
                             ("sourceReceiptIds", [{}]), ("publicField", " "), ("deliverySource", "other"),
                             ("verifiedWorkflow", False), ("failureCode", "bad")):
            self.assertFalse(qualification.assistance_receipt_consistent(dict(public, **{field: value})))
        for field, value in (("terminalReceived", 1), ("requestDispatched", False),
                             ("finishReason", "length"), ("finishReason", {}), ("answerHash", "b" * 64),
                             ("kind", []), ("outcome", "CANCELED")):
            bad = dict(repair, repair=dict(repair["repair"], **{field: value}))
            self.assertFalse(qualification.assistance_receipt_consistent(bad))
        failed = dict(repair, deliveredAnswerMatches=False, correctedFormat=False,
                      taskValidationPassed=False, correctedAnswerDigest=None,
                      repair=dict(kind="LENGTH", outcome="TIMED_OUT"))
        self.assertTrue(qualification.assistance_receipt_consistent(failed))
        reports = copy.deepcopy(self.three)
        sample = reports[2]["runs"][0]["samples"][0]
        sample["assistedOutcome"] = public
        original = copy.deepcopy(sample)
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
        self.assertEqual(original, sample)
        changed = copy.deepcopy(reports[2])
        changed["runs"][0]["samples"][0]["assistedOutcome"]["sourceReceiptIds"] = ["different"]
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])
        changed["runs"][0]["samples"][0]["assistedOutcome"]["sourceReceiptIds"] = []
        result = self.qualify(reports[:2] + [changed])
        self.assertIsNone(result["runs"]["i"]["checks"]["executionPolicyEvidence"])
        self.assertNotEqual("MET", result["benchmarkTargetStatus"])

    def test_positive_repair_cannot_contradict_finish_grade_or_failure_evidence(self):
        digest = "a" * 64
        repair = dict(kind="FORMAT", outcome="PASSED", terminalReceived=True,
                      requestDispatched=True, answerHash=digest,
                      finishReason="stop", validation={"gradePassed": True})
        assisted = dict(verifiedWorkflow=True, deliveredAnswerMatches=True, correctedFormat=True,
                        taskValidationPassed=True, correctedAnswerDigest=digest, repair=repair)
        self.assertTrue(qualification.assistance_receipt_consistent(assisted))
        rejected_reasons = ("", " ", " LENGTH ", "content_filter", " REFUSAL ", "blocked", "safety",
                            "error", "failed", "incomplete", "canceled", "cancelled",
                            "tool_calls", "function_call", "tool_use")
        for field, value in ([("finishReason", reason) for reason in rejected_reasons] +
                             [("validation", {"gradePassed": False}),
                             ("validation", {"gradePassed": 1}), ("validation", []),
                              ("failureCode", "NO_PROGRESS_UNCHANGED_ANSWER"), ("failureCode", "")]):
            with self.subTest(field=field, value=value):
                invalid = dict(assisted, repair=dict(repair, **{field: value}))
                self.assertFalse(qualification.assistance_receipt_consistent(invalid))
                reports = copy.deepcopy(self.three)
                sample = reports[2]["runs"][0]["samples"][0]
                sample["assistedOutcome"] = invalid
                original = copy.deepcopy(reports)
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["i"]["checks"]["executionPolicyEvidence"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
                self.assertEqual(original, reports)
        # Historical absence is not contradictory evidence.
        for validation in (None, {}, {"gradePassed": None}, {"gradePassed": True}):
            self.assertTrue(qualification.assistance_receipt_consistent(
                dict(assisted, repair=dict(repair, validation=validation))))
        reports = copy.deepcopy(self.three)
        reports[2]["runs"][0]["samples"][0]["assistedOutcome"] = assisted
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
        changed = copy.deepcopy(reports[2])
        changed["runs"][0]["samples"][0]["assistedOutcome"]["repair"]["validation"] = None
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])

    def test_policy_conflicts_bind_completed_exports_and_withhold_repeat_cohorts(self):
        reports = self.three + [self.report("STANDARD", qualification.NATIVE, "r2")]
        self.assertEqual(1, len(self.qualify(reports)["matchedRepeatReliability"]))
        changed = copy.deepcopy(reports[-1])
        changed["runs"][0]["samples"][0]["assistedOutcome"] = {"correctedFormat": True}
        result = self.qualify(self.three + [changed])
        self.assertEqual([], result["matchedRepeatReliability"])
        self.assertEqual(["r2"], result["incompleteRepeatCohorts"][0]["incompleteEvidenceRunIds"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])
        changed = copy.deepcopy(reports[-1])
        changed["runs"][0]["readiness"]["probes"][0]["sample"]["settingsReceipt"] = {
            "executionPolicy": qualification.ASSISTED}
        result = self.qualify(self.three + [changed])
        self.assertIsNone(result["runs"]["r2"]["checks"]["executionPolicyEvidence"])

    def test_strict_pass_requires_consistent_optional_grade_without_rewriting_original_outcomes(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for receipt in ({"gradePassed": False}, {"gradePassed": 1}, {"gradePassed": "true"},
                        [], [True], False, True, "malformed"):
            with self.subTest(receipt=receipt):
                reports = copy.deepcopy(self.three)
                sample = reports[2]["runs"][0]["samples"][0]
                sample["validation"] = receipt
                original = copy.deepcopy(sample)
                result = self.qualify(reports)
                self.assertEqual("retained-strict-grade-consistency-v2", result["strictOutcomeEvidencePolicy"])
                self.assertIsNone(result["runs"]["i"]["checks"]["strictOutcomeEvidence"])
                self.assertIsNone(result["runs"]["i"]["checks"]["strictSuccess"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertEqual(original, sample)
        for receipt in (None, {}, {"gradePassed": None}, {"gradePassed": True}, {"factualCorrect": False}):
            with self.subTest(compatible_receipt=receipt):
                reports = copy.deepcopy(self.three)
                reports[2]["runs"][0]["samples"][0]["validation"] = receipt
                self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
        # A validator can pass even when a separate execution failure occurs.
        self.assertTrue(qualification.strict_grade_consistent(
            {"outcome": "FAILED", "validation": {"gradePassed": True}}))

    def test_unknown_outcomes_cannot_qualify_strict_metrics_or_crash_workflows(self):
        for outcome in (None, [], {}, True, 1, "", "UNKNOWN", "SKIPPED", "CANCELED"):
            with self.subTest(outcome=outcome):
                reports = copy.deepcopy(self.three)
                diagnostic = reports[0]
                diagnostic["runs"][0]["samples"][-1]["outcome"] = outcome
                diagnostic["perRunMetrics"][0]["acceptanceTargets"]["strictSuccess"].update(count=61, met=True)
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["d"]["checks"]["strictSuccess"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertFalse(qualification.strict_grade_consistent({"outcome": outcome}))
                reports = copy.deepcopy(self.three)
                sample = next(s for s in reports[1]["runs"][0]["samples"]
                              if s["workload"] == "github_engineering_fixture_v1")
                sample["outcome"] = outcome
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["strictOutcomeEvidence"])
                self.assertIsNone(result["runs"]["n"]["checks"]["engineeringDelivered"])
                self.assertIsNone(result["runs"]["n"]["repeatObservation"])
        for outcome in ("FAILED", "PARTIAL", "ERROR"):
            with self.subTest(valid_failure=outcome):
                reports = copy.deepcopy(self.three)
                diagnostic = reports[0]
                diagnostic["runs"][0]["samples"][-1]["outcome"] = outcome
                diagnostic["perRunMetrics"][0]["acceptanceTargets"]["strictSuccess"].update(count=61, met=True)
                self.assertTrue(self.qualify(reports)["runs"]["d"]["checks"]["strictSuccess"])

    def test_inconsistent_strict_grade_blocks_engineering_speed_and_repeat_qualification(self):
        reports = self.three + [self.report("STANDARD", qualification.NATIVE, "r2")]
        baseline = self.qualify(reports)
        self.assertEqual(1, len(baseline["matchedRepeatReliability"]))
        run = reports[-1]["runs"][0]
        engineering = next(sample for sample in run["samples"]
                           if sample["workload"] == "github_engineering_fixture_v1")
        engineering["validation"]["gradePassed"] = False
        result = self.qualify(reports)
        self.assertIsNone(result["runs"]["r2"]["checks"]["engineeringStrict"])
        self.assertTrue(result["runs"]["r2"]["checks"]["engineeringDelivered"])
        self.assertEqual([], result["matchedRepeatReliability"])
        self.assertEqual(["r2"], result["incompleteRepeatCohorts"][0]["incompleteEvidenceRunIds"])
        self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        engineering["validation"]["gradePassed"] = True
        for malformed in ([], [True], False, "invalid"):
            with self.subTest(malformed_speed_validation=malformed):
                run["samples"][-1]["validation"] = malformed
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["r2"]["checks"]["qualifiedSpeed"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])

    def test_malformed_strict_target_summary_withholds_qualification(self):
        for malformed in (True, 1, ["summary"], "summary"):
            with self.subTest(malformed=malformed):
                reports = copy.deepcopy(self.three)
                reports[2]["perRunMetrics"][0]["acceptanceTargets"]["strictSuccess"] = malformed
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["i"]["checks"]["strictSuccess"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])

    def test_provider_cache_observation_distinguishes_unknown_mixed_and_conflicting_receipts(self):
        def receipt(count, invocation="a", phase="FINAL"):
            return dict(cachedPromptTokens=count, invocationIdHash=invocation, phase=phase)

        def sample(*receipts, **fields):
            return dict(rounds=[dict(cacheObservations=list(receipts))], **fields)

        for evidence, expected in (
                ({}, "unknown"), ({"cacheRegime": "provider_reported_uncached"}, "unknown"),
                ({"reportedCachedPromptTokens": 0}, "uncached"),
                ({"reportedCachedPromptTokens": 9}, "cached"),
                ({"reportedCachedPromptTokens": True}, "contradictory"),
                ({"reportedCachedPromptTokens": -1}, "contradictory"),
                ({"reportedCachedPromptTokens": 2**31}, "contradictory"),
                (sample(receipt(0, phase="PARTIAL")), "unknown"),
                (sample(receipt(0)), "uncached"), (sample(receipt(1)), "cached"),
                (sample(receipt(0), receipt(1, "b")), "mixed"),
                (sample(receipt(1), receipt(2)), "contradictory"),
                (sample(receipt(1), receipt(1)), "cached"),
                (sample(receipt(0, phase="PARTIAL"), receipt(1)), "cached"),
                (sample(receipt(-1, phase="PARTIAL")), "contradictory"),
                (sample(None), "contradictory"),
                (sample(receipt(1, invocation=1)), "contradictory"),
                (sample(receipt(1, phase=None)), "contradictory"),
                ({"rounds": [{"cacheObservations": {}}]}, "contradictory"),
                (sample(receipt(1), reportedCachedPromptTokens=0), "mixed")):
            with self.subTest(evidence=evidence):
                self.assertEqual(expected, qualification.provider_cache_observation(evidence))

    def test_cache_phase_ownership(self):
        def receipt(count, phase="FINAL", invocation="a"):
            return dict(cachedPromptTokens=count, phase=phase, invocationIdHash=invocation)

        def sample(*receipts, **fields):
            return dict(rounds=[dict(cacheObservations=list(receipts))], **fields)

        cases = [
            ({}, "unknown"), ({"reportedCachedPromptTokens": 0}, "uncached"),
            ({"reportedCachedPromptTokens": 9}, "cached"),
            (sample(receipt(0, "INITIAL"), reportedCachedPromptTokens=0), "unknown"),
            (sample(receipt(1, "INTERIM"), reportedCachedPromptTokens=1), "unknown"),
            (sample(receipt(0, "PARTIAL"), receipt(1), reportedCachedPromptTokens=0), "cached"),
            (sample(receipt(0, "INTERIM", "b"), receipt(1), reportedCachedPromptTokens=0), "unknown"),
            (sample(receipt(0, "INTERIM", None), receipt(1, invocation=None)), "unknown"),
            (sample(receipt(0, "INTERIM"), receipt(0), receipt(2, invocation="b")), "mixed"),
            (sample(receipt(0), receipt(1)), "contradictory"),
            (sample(receipt(0, "INTERIM"), receipt(0), receipt(1)), "contradictory"),
            (sample(receipt(0, "FINAL ")), "contradictory"),
            (sample(receipt(0, "UNKNOWN")), "contradictory"),
            (sample(receipt(0, invocation=" ")), "contradictory"),
            (sample(receipt(0, invocation=" a")), "contradictory"),
            (sample(receipt(0, "INTERIM"), reportedCachedPromptTokens=-1), "contradictory"),
            (sample(receipt(1), reportedCachedPromptTokens=0), "mixed"),
            ({"rounds": {}, "reportedCachedPromptTokens": 0}, "contradictory"),
            ({"rounds": "", "reportedCachedPromptTokens": 0}, "contradictory"),
            ({"rounds": False, "reportedCachedPromptTokens": 0}, "contradictory"),
            ({"rounds": 0, "reportedCachedPromptTokens": 0}, "contradictory"),
            (sample(receipt(0), receipt(0)), "uncached"),
            (sample(receipt(0, "INTERIM"), receipt(0)), "uncached"),
            (sample(receipt(0, "INTERIM"), receipt(1)), "cached"),
        ]
        for evidence, expected in cases:
            with self.subTest(evidence=evidence):
                self.assertEqual(expected, qualification.provider_cache_observation(evidence))

    def test_interim_cache_cannot_establish_matched_cache_regime(self):
        reports = copy.deepcopy(self.three) + [self.report("STANDARD", qualification.NATIVE, "r2")]
        first = reports[1]["runs"][0]["samples"][-1]
        second = reports[-1]["runs"][0]["samples"][-1]
        first.update(endToEndDurationMs=100, reportedCachedPromptTokens=0)
        second.update(endToEndDurationMs=200, reportedCachedPromptTokens=0)
        second["rounds"][0]["cacheObservations"] = [
            dict(invocationIdHash="interim-cache", cachedPromptTokens=0, phase="INTERIM")]
        cohort, = self.qualify(reports)["matchedRepeatReliability"]
        self.assertEqual("unknown", cohort["caseProviderCache"]["speed"]["observations"]["r2"])
        self.assertFalse(cohort["caseProviderCache"]["speed"]["sameObservedRegime"])
        self.assertEqual(150, cohort["caseRepeatTimings"]["speed"]["endToEndDurationMs"]["medianMs"])
        second["rounds"][0]["cacheObservations"].append(
            dict(invocationIdHash="interim-cache", cachedPromptTokens=0, phase="FINAL"))
        cohort, = self.qualify(reports)["matchedRepeatReliability"]
        self.assertTrue(cohort["caseProviderCache"]["speed"]["sameObservedRegime"])

    def test_completed_export_binds_provider_cache_and_rejects_conflicting_final_receipts(self):
        reports = copy.deepcopy(self.three)
        sample = reports[1]["runs"][0]["samples"][-1]
        sample["rounds"][0]["cacheObservations"] = [
            dict(invocationIdHash="cache-invocation", cachedPromptTokens=0, phase="FINAL")]
        self.assertEqual("MET", self.qualify(reports + reports)["benchmarkTargetStatus"])
        changed = copy.deepcopy(reports[1])
        changed_sample = changed["runs"][0]["samples"][-1]
        changed_sample["rounds"][0]["cacheObservations"][0]["storageRef"] = "local"
        self.assertEqual("MET", self.qualify(reports + [changed])["benchmarkTargetStatus"])
        changed_sample["rounds"][0]["cacheObservations"][0]["cachedPromptTokens"] = 1
        self.assertEqual("MET", self.qualify([reports[0], changed, reports[2]])["benchmarkTargetStatus"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])
        changed_sample["rounds"][0]["cacheObservations"].append(
            dict(invocationIdHash="cache-invocation", cachedPromptTokens=0, phase="FINAL"))
        result = self.qualify([reports[0], changed, reports[2]])
        self.assertIsNone(result["runs"]["n"]["checks"]["providerCacheEvidence"])
        self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])

    def test_repeat_provider_cache_observations_do_not_infer_comparable_cache_from_missing_counts(self):
        reports = self.three + [self.report("STANDARD", qualification.NATIVE, "r2")]
        first = reports[1]["runs"][0]["samples"][-1]
        second = reports[-1]["runs"][0]["samples"][-1]
        first.update(endToEndDurationMs=100, reportedCachedPromptTokens=0)
        second.update(endToEndDurationMs=200)
        cohort, = self.qualify(reports)["matchedRepeatReliability"]
        self.assertEqual(dict(observations={"n": "uncached", "r2": "unknown"}, sameObservedRegime=False),
                         cohort["caseProviderCache"]["speed"])
        self.assertEqual(150, cohort["caseRepeatTimings"]["speed"]["endToEndDurationMs"]["medianMs"])
        second["reportedCachedPromptTokens"] = 0
        cohort, = self.qualify(reports)["matchedRepeatReliability"]
        self.assertTrue(cohort["caseProviderCache"]["speed"]["sameObservedRegime"])
        second["reportedCachedPromptTokens"] = 3
        cohort, = self.qualify(reports)["matchedRepeatReliability"]
        self.assertFalse(cohort["caseProviderCache"]["speed"]["sameObservedRegime"])
        second["reportedCachedPromptTokens"] = -1
        cohort, = self.qualify(reports)["matchedRepeatReliability"]
        self.assertEqual("contradictory", cohort["caseProviderCache"]["speed"]["observations"]["r2"])
        self.assertIsNone(cohort["caseRepeatTimings"]["speed"]["endToEndDurationMs"]["medianMs"])


    def test_suite19_qualifies_its_explicit_fixture_without_regrading_legacy_runs(self):
        current = copy.deepcopy(self.three)
        for report in current:
            run = report['runs'][0]
            run['suiteVersion'] = 19
            run['fixtureSetVersion'] = 6
            report['perRunMetrics'][0]['acceptanceTargets'].update(suiteVersion=19, fixtureSetVersion=6)
            for fixture, sample in zip(run['caseManifest'], run['samples']):
                fixture['validatorVersion'] = sample['validatorVersion'] = 'benchmark-validator-v6'
                if 'fixtureSetVersion' in fixture:
                    fixture['fixtureSetVersion'] = 6
                    sample['intelligenceSemantics']['fixtureVersion'] = 6
        result = qualification.qualify(self.three + current, self.sha, self.apk, 'p', suite_version=19)
        self.assertEqual(('MET', 19, 3), (result['benchmarkTargetStatus'], result['suiteVersion'], result['uniqueRuns']))
        self.assertEqual('MET', self.qualify(self.three)['benchmarkTargetStatus'])
        self.assertEqual('INCOMPLETE', self.qualify(current)['benchmarkTargetStatus'])
        with self.assertRaisesRegex(ValueError, 'supported grading cohort'):
            qualification.qualify(current, self.sha, self.apk, 'p', suite_version=20)

    def test_reliability_requires_independent_identical_rotations_and_validator_cohorts(self):
        repeat = self.report("STANDARD", qualification.NATIVE, "repeat")
        repeat["runs"][0]["samples"][0]["outcome"] = "FAILED"
        reports = self.three + [repeat, repeat]
        cohort, = self.qualify(reports)["matchedRepeatReliability"]
        self.assertEqual(["n", "repeat"], cohort["runIds"])
        self.assertEqual((25, 24, ["q0"], 24 / 25),
                         tuple(cohort[key] for key in ("caseCount", "alwaysPassedCount", "unstableCases", "strictRepeatPassRate")))
        repeat["runs"][0]["fixtureRotationSeed"] += 1
        self.assertEqual([], self.qualify(reports)["matchedRepeatReliability"])
        repeat["runs"][0]["suiteVersion"] = 18
        result = qualification.qualify(reports, self.sha, self.apk, "p", suite_version=18)
        self.assertEqual(["repeat"], list(result["runs"]))
        self.assertEqual([], result["matchedRepeatReliability"])

    def test_repeated_timing_keeps_cases_and_lanes_separate_and_requires_complete_evidence(self):
        reports = self.three + [self.report("STANDARD", qualification.NATIVE, "r2"),
                                self.report("STANDARD", qualification.NATIVE, "r3")]
        for report, duration, wait in zip((reports[1], reports[3], reports[4]), (100, 300, 200), (0, 3, 2)):
            samples = report["runs"][0]["samples"]
            samples[0].update(endToEndDurationMs=duration, admissionWaitMs=wait)
            samples[-1].update(endToEndDurationMs=duration * 10, admissionWaitMs=wait)
        reports[2]["runs"][0]["samples"][0].update(endToEndDurationMs=99999, admissionWaitMs=999)
        cohort, = self.qualify(reports + reports)["matchedRepeatReliability"]
        self.assertEqual(["n", "r2", "r3"], cohort["runIds"])
        timings = cohort["caseRepeatTimings"]
        self.assertEqual(dict(plannedRepeats=3, sampleCount=3, medianMs=200, p95Ms=300),
                         timings["q0"]["endToEndDurationMs"])
        self.assertEqual(dict(plannedRepeats=3, sampleCount=3, medianMs=2, p95Ms=3),
                         timings["q0"]["admissionWaitMs"])
        self.assertEqual(2000, timings["speed"]["endToEndDurationMs"]["medianMs"])
        two, = self.qualify(reports[:-1])["matchedRepeatReliability"]
        self.assertEqual(200, two["caseRepeatTimings"]["q0"]["endToEndDurationMs"]["medianMs"])
        self.assertIsNone(two["caseRepeatTimings"]["q0"]["endToEndDurationMs"]["p95Ms"])
        for value in (None, True, -1):
            reports[4]["runs"][0]["samples"][0]["admissionWaitMs"] = value
            incomplete, = self.qualify(reports)["matchedRepeatReliability"]
            self.assertEqual(dict(plannedRepeats=3, sampleCount=2, medianMs=None, p95Ms=None),
                             incomplete["caseRepeatTimings"]["q0"]["admissionWaitMs"])
        reports[4]["runs"][0]["samples"][0]["outcome"] = "FAILED"
        reports[4]["runs"][0]["samples"][-1]["timingEligible"] = False
        incomplete, = self.qualify(reports)["matchedRepeatReliability"]
        for case in ("q0", "speed"):
            self.assertEqual(dict(plannedRepeats=3, sampleCount=2, medianMs=None, p95Ms=None),
                             incomplete["caseRepeatTimings"][case]["endToEndDurationMs"])

    def test_repeated_non_speed_timing_requires_consistent_final_termination(self):
        run = copy.deepcopy(self.three[1]["runs"][0])
        sample = run["samples"][0]
        sample.update(endToEndDurationMs=100, admissionWaitMs=5)
        for marker in ("content_filter", "refusal", "blocked", "safety", "error", "failed",
                       "incomplete", "canceled", "cancelled", "tool_calls", "function_call",
                       "tool_use", " TOOL_CALLS ", False, [], {}, " ", None, "stop",
                       "response.completed"):
            for category, workload in (("intelligence", None), ("tools", None),
                                       ("tools", "github_engineering_fixture_v1")):
                with self.subTest(marker=marker, category=category, workload=workload):
                    sample.update(category=category, workload=workload, finishReason=marker)
                    original = copy.deepcopy(run)
                    observed = qualification.repeat_observation(run)
                    valid = marker in (None, "stop", "response.completed") or (
                        category == "tools" and workload is None
                        and marker in ("tool_calls", "function_call", "tool_use", " TOOL_CALLS "))
                    timings = observed["caseTimings"][sample["testId"]]
                    self.assertEqual(100 if valid else None, timings["endToEndDurationMs"])
                    self.assertEqual(5 if valid else None, timings["admissionWaitMs"])
                    self.assertEqual("PASSED", observed["outcomes"][sample["testId"]])
                    self.assertEqual(original, run)
        # A missing qualified repeat remains in the planned denominator.
        self.assertEqual(
            dict(plannedRepeats=3, sampleCount=2, medianMs=None, p95Ms=None),
            qualification.repeated_case_timing(
                {str(i): {"caseTimings": {"q": {"endToEndDurationMs": value}}}
                 for i, value in enumerate((100, 200, None))}, "q", "endToEndDurationMs"))

    def test_repeat_timing_rejects_out_of_range_android_long_durations(self):
        reports = copy.deepcopy(self.three) + [
            self.report("STANDARD", qualification.NATIVE, "r2"),
            self.report("STANDARD", qualification.NATIVE, "r3"),
        ]
        for field in ("endToEndDurationMs", "admissionWaitMs"):
            for value in (2**63, 10**400, True, -1, 1.0):
                with self.subTest(field=field, value=value):
                    candidate = copy.deepcopy(reports)
                    for report in (candidate[1], candidate[3], candidate[4]):
                        for sample in report["runs"][0]["samples"]:
                            sample[field] = 100
                    candidate[4]["runs"][0]["samples"][0][field] = value
                    original = copy.deepcopy(candidate)
                    result = self.qualify(candidate)
                    cohort, = result["matchedRepeatReliability"]
                    self.assertEqual(
                        dict(plannedRepeats=3, sampleCount=2, medianMs=None, p95Ms=None),
                        cohort["caseRepeatTimings"]["q0"][field],
                    )
                    median_field = ("medianEndToEndMs" if field == "endToEndDurationMs"
                                    else "medianAdmissionWaitMs")
                    self.assertIsNone(result["runs"]["r3"]["repeatObservation"][median_field])
                    self.assertEqual(original, candidate)
                    self.assertEqual("retained-long-duration-terminal-v2", result["repeatTimingEvidencePolicy"])
        self.assertTrue(qualification.retained_duration_ms(0))
        self.assertTrue(qualification.retained_duration_ms(2**63 - 1))

    def test_repeated_stream_phases_require_complete_qualified_speed_evidence(self):
        reports = copy.deepcopy(self.three) + [
            self.report("STANDARD", qualification.NATIVE, "r2"),
            self.report("STANDARD", qualification.NATIVE, "r3"),
        ]
        for index, first, last in ((1, 10, 100), (3, 30, 150), (4, 20, 130)):
            reports[index]["runs"][0]["samples"][-1].update(firstTextMs=first, lastTextMs=last)
        reports[2]["runs"][0]["samples"][-1].update(firstTextMs=1000, lastTextMs=4000)
        cohort, = self.qualify(reports + reports)["matchedRepeatReliability"]
        self.assertEqual(["n", "r2", "r3"], cohort["runIds"])
        phases = cohort["caseRepeatTimings"]["speed"]
        self.assertEqual(dict(plannedRepeats=3, sampleCount=3, medianMs=20, p95Ms=30),
                         phases["firstTextMs"])
        self.assertEqual(dict(plannedRepeats=3, sampleCount=3, medianMs=110, p95Ms=120),
                         phases["streamDecodeDurationMs"])
        self.assertEqual(dict(plannedRepeats=3, sampleCount=0, medianMs=None, p95Ms=None),
                         cohort["caseRepeatTimings"]["q0"]["firstTextMs"])
        for updates in (dict(lastTextMs=None), dict(firstTextMs=True),
                        dict(lastTextMs=2**63), dict(firstTextMs=130),
                        dict(outcome="FAILED"), dict(timingEligible=False),
                        dict(finishReason="length"), dict(reportedCachedPromptTokens=-1)):
            with self.subTest(updates=updates):
                candidate = copy.deepcopy(reports)
                candidate[4]["runs"][0]["samples"][-1].update(updates)
                original = copy.deepcopy(candidate)
                result = self.qualify(candidate)
                cohort, = result["matchedRepeatReliability"]
                for field in ("firstTextMs", "streamDecodeDurationMs"):
                    self.assertEqual(dict(plannedRepeats=3, sampleCount=2, medianMs=None, p95Ms=None),
                                     cohort["caseRepeatTimings"]["speed"][field])
                self.assertEqual(original, candidate)
                self.assertEqual("qualified-stream-phases-v1", result["repeatStreamPhaseEvidencePolicy"])

    def test_invalid_repeat_cannot_disappear_from_its_cohort(self):
        for defect in ("summary", "terminal", "replayed", "missing-subject"):
            with self.subTest(defect=defect):
                reports = copy.deepcopy(self.three) + [
                    self.report("STANDARD", qualification.NATIVE, "r2"),
                    self.report("STANDARD", qualification.NATIVE, "r3"),
                    self.report("STANDARD", qualification.ASSISTED, "assisted-repeat"),
                ]
                for report in reports:
                    report["runs"][0]["samples"][0]["endToEndDurationMs"] = 100
                candidate = reports[4]["runs"][0]
                sample = candidate["samples"][0]
                if defect == "summary":
                    reports[4]["perRunMetrics"][0]["acceptanceTargets"]["evidenceBound"] = False
                elif defect == "terminal":
                    sample["terminalReceived"] = False
                elif defect == "replayed":
                    sample["physicalRequestIds"] = reports[3]["runs"][0]["samples"][0]["physicalRequestIds"]
                else:
                    sample["settingsReceipt"]["observed"]["fields"] = {}
                result = self.qualify(reports)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                cohort, = result["matchedRepeatReliability"]
                self.assertEqual(qualification.ASSISTED, cohort["policy"])
                self.assertEqual(["assisted-repeat", "i"], cohort["runIds"])
                blocked, = result["incompleteRepeatCohorts"]
                self.assertEqual(["n", "r2", "r3"], blocked["runIds"])
                self.assertEqual(qualification.NATIVE, blocked["policy"])
                self.assertIn("r3", blocked["unboundSubjectRunIds"] + blocked["incompleteEvidenceRunIds"])

    def test_all_unbound_repeats_report_exclusion_without_inferred_subject(self):
        reports = copy.deepcopy(self.three) + [
            self.report("STANDARD", qualification.NATIVE, "r2"),
            self.report("STANDARD", qualification.ASSISTED, "assisted-repeat"),
            self.report("STANDARD", qualification.NATIVE, "other"),
        ]
        for index in (1, 3, 5):
            reports[index]["runs"][0]["samples"][0]["settingsReceipt"]["observed"]["fields"] = {}
        reports[5]["runs"][0]["fixtureRotationSeed"] += 1
        result = self.qualify(reports)
        self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        cohort, = result["matchedRepeatReliability"]
        self.assertEqual(["assisted-repeat", "i"], cohort["runIds"])
        self.assertEqual(qualification.ASSISTED, cohort["policy"])
        blocked, = result["incompleteRepeatCohorts"]
        self.assertEqual(dict(runIds=["n", "r2"], policy=qualification.NATIVE,
                              unboundSubjectRunIds=["n", "r2"], incompleteEvidenceRunIds=[]), blocked)

    def test_unbound_repeat_does_not_poison_different_fixture_rotation(self):
        reports = copy.deepcopy(self.three) + [
            self.report("STANDARD", qualification.NATIVE, "r2"),
            self.report("STANDARD", qualification.NATIVE, "other"),
        ]
        other = reports[-1]["runs"][0]
        other["fixtureRotationSeed"] += 1
        other["samples"][0]["settingsReceipt"]["observed"]["fields"] = {}
        result = self.qualify(reports)
        cohort, = result["matchedRepeatReliability"]
        self.assertEqual(["n", "r2"], cohort["runIds"])
        self.assertEqual([], result["incompleteRepeatCohorts"])

    def test_one_matched_pair_cannot_qualify_an_unpaired_standard_cohort(self):
        for field, value in (("fixtureRotationSeed", 97), ("fixtureRotationSeed", None),
                             ("matchedProfileKey", "e" * 64), ("matchedProfileKey", None),
                             ("fixtureManifestHash", "f" * 64)):
            with self.subTest(field=field, value=value):
                extra = self.report("STANDARD", qualification.NATIVE, "extra")
                extra["runs"][0][field] = value
                result = self.qualify(self.three + [extra])
                self.assertTrue(result["hasMatchedStandardModes"])
                self.assertFalse(result["allStandardModesMatched"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])

    def test_independent_repeats_and_separately_matched_cohorts_remain_eligible(self):
        repeat = self.report("STANDARD", qualification.NATIVE, "repeat")
        self.assertEqual("MET", self.qualify(self.three + [repeat])["benchmarkTargetStatus"])
        extra = [self.report("STANDARD", policy, suffix) for policy, suffix in
                 ((qualification.NATIVE, "extra-native"), (qualification.ASSISTED, "extra-assisted"))]
        for report in extra:
            report["runs"][0]["fixtureRotationSeed"] = 97
        result = self.qualify(self.three + extra)
        self.assertTrue(result["allStandardModesMatched"])
        self.assertEqual("MET", result["benchmarkTargetStatus"])

    def test_unpaired_cohort_does_not_hide_a_measured_target_failure(self):
        extra = self.report("STANDARD", qualification.ASSISTED, "extra")
        extra["runs"][0]["fixtureRotationSeed"] = 97
        extra["runs"][0]["samples"][-1].update(outcome="PARTIAL", failureCategory="OUTPUT_BUDGET_EXHAUSTED")
        targets = extra["perRunMetrics"][0]["acceptanceTargets"]
        targets["visibleBudgetFailures"] = 1
        targets["strictSuccess"].update(count=24, met=True)
        targets["qualifiedSpeed"].update(count=0, met=False)
        result = self.qualify(self.three + [extra])
        self.assertFalse(result["allStandardModesMatched"])
        self.assertEqual("MISSED", result["benchmarkTargetStatus"])

    def test_matched_modes_require_actual_ordered_manifest_not_just_declared_hash(self):
        for change in ("order", "validator", "question", "tool_order"):
            with self.subTest(change=change):
                changed = copy.deepcopy(self.three)
                run = changed[2]["runs"][0]
                manifest = run["caseManifest"]
                if change == "order":
                    manifest[0], manifest[1] = manifest[1], manifest[0]
                elif change == "validator":
                    manifest[0]["validatorVersion"] = "other"
                    run["samples"][0]["validatorVersion"] = "other"
                elif change == "question":
                    manifest[0]["intelligenceQuestions"][0]["description"] = "different"
                else:
                    manifest[6]["toolOrder"] = ["different"]
                result = self.qualify(changed)
                self.assertFalse(result["hasMatchedStandardModes"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        reordered = copy.deepcopy(self.three)
        manifest = reordered[2]["runs"][0]["caseManifest"]
        manifest[0] = dict(reversed(list(manifest[0].items())))
        self.assertEqual("MET", self.qualify(reordered)["benchmarkTargetStatus"])

    def test_single_profile_requires_same_observed_serving_subject(self):
        for field in ("route", "model", "unknown", "diagnostic"):
            with self.subTest(field=field):
                changed = copy.deepcopy(self.three)
                run = changed[0 if field == "diagnostic" else 2]["runs"][0]
                for sample in run["samples"]:
                    if field in ("route", "diagnostic"):
                        sample["settingsReceipt"]["observed"]["fields"]["servingProvider"] = "other-route"
                    elif field == "model":
                        sample["rounds"][0]["reportedModelIds"] = ["other-model"]
                    else:
                        sample.pop("settingsReceipt")
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertFalse(result["hasConsistentObservedSubject"])
                self.assertEqual(field == "diagnostic", result["hasMatchedStandardModes"])
        self.assertTrue(self.qualify(self.three)["hasConsistentObservedSubject"])

    def test_single_profile_rejects_malformed_observed_subject(self):
        for field, value in (("reportedModelIds", [" "]), ("reportedModelIds", [123]),
                             ("reportedModelIds", "m"), ("reportedModelIds", [True]),
                             ("servingProvider", " "), ("servingProvider", 123),
                             ("servingProvider", True), ("servingProvider", []), ("servingProvider", {})):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(self.three)
                for sample in changed[2]["runs"][0]["samples"]:
                    if field == "reportedModelIds":
                        sample["rounds"][0][field] = value
                    else:
                        sample["settingsReceipt"]["observed"]["fields"][field] = value
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertFalse(result["hasConsistentObservedSubject"])
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_every_remote_round_requires_consistent_observed_model(self):
        for invalid in ({}, {"reportedModelIds": None}, {"reportedModelIds": []},
                        {"reportedModelIds": [" "]}, {"reportedModelIds": ["test-model", " "]},
                        {"reportedModelIds": ["other-model"]}, {"reportedModelIds": [True]},
                        {"reportedModelIds": "test-model"}, {"reportedModelIds": {}},
                        {"reportedModelIds": ["test-model", 1]}):
            for before in (False, True):
                with self.subTest(invalid=invalid, before=before):
                    reports = copy.deepcopy(self.three)
                    sample = reports[2]["runs"][0]["samples"][0]
                    sample["rounds"].insert(0 if before else 1, invalid)
                    result = self.qualify(reports)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertIsNone(result["runs"]["i"]["checks"]["observedSubject"])
        reports = copy.deepcopy(self.three)
        sample = reports[2]["runs"][0]["samples"][0]
        sample["rounds"].append({"reportedModelIds": ["test-model", "test-model"]})
        result = self.qualify(reports)
        self.assertEqual("MET", result["benchmarkTargetStatus"])
        self.assertEqual("retained-route-runtime-observation-v8", result["observedSubjectEvidencePolicy"])
        changed = copy.deepcopy(reports[2])
        changed["runs"][0]["samples"][0]["rounds"][1]["reportedModelIds"] = ["test-model"]
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])

    def test_route_aliases_cannot_hide_malformed_or_conflicting_observations(self):
        for value in ("", " ", 0, True, [], {}, "another-route", " test-route "):
            with self.subTest(value=value):
                reports = copy.deepcopy(self.three)
                sample = reports[2]["runs"][0]["samples"][0]
                sample["settingsReceipt"]["observed"]["fields"]["providerRouteId"] = value
                result = self.qualify(reports)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["i"]["checks"]["observedSubject"])
        reports = copy.deepcopy(self.three)
        fields = reports[2]["runs"][0]["samples"][0]["settingsReceipt"]["observed"]["fields"]
        fields["providerRouteId"] = "test-route"
        fields["observedProviderRoute"] = None
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(self.three + [reports[2]])

    def test_typed_route_ownership_cannot_be_replaced_by_independent_id_sets(self):
        source = "openrouter.chat.response.provider.v1"
        provider = "Example Provider"
        identity = source + ":" + provider
        fields = dict(servingRouteEvidence="OBSERVED", servingRouteSource=source,
                      servingProvider=provider, observedProviderRoute=identity)
        def sha(value):
            return hashlib.sha256(value.encode()).hexdigest()
        def receipt(p, i, r):
            return dict(physicalAttemptIdHash=sha(p), invocationIdHash=sha(i),
                        generationIdHash=sha(r), httpStatus=200,
                        servingRoute=dict(source=source, status="OBSERVED", servingProvider=provider,
                                          responseIdHash=sha(r)))
        first, second = receipt("p1", "i1", "r1"), receipt("p2", "i2", "r2")
        sample = dict(physicalRequestIds=["p1", "p2"], invocationIds=["i1", "i2"],
                      rounds=[dict(providerTimingObservations=[first, second])])
        self.assertEqual(identity, qualification.observed_provider_route(fields, sample))
        for p, i, r in (("p1", "i2", None), ("p2", "i1", None),
                        ("p1", "i2", "r1"), ("p2", "i1", "r2")):
            with self.subTest(p=p, i=i, r=r):
                changed = copy.deepcopy(sample)
                pending = dict(physicalAttemptIdHash=sha(p), invocationIdHash=sha(i), httpStatus=200)
                if r is not None:
                    pending["generationIdHash"] = sha(r)
                changed["rounds"][0]["providerTimingObservations"].insert(0, pending)
                self.assertIsNone(qualification.observed_provider_route(fields, changed))
        for p, i, r in (("p1", "i1", None), ("p2", "i2", "r2")):
            with self.subTest(p=p, i=i, r=r):
                changed = copy.deepcopy(sample)
                pending = dict(physicalAttemptIdHash=sha(p), invocationIdHash=sha(i), httpStatus=200)
                if r is not None:
                    pending["generationIdHash"] = sha(r)
                changed["rounds"][0]["providerTimingObservations"].insert(0, pending)
                self.assertEqual(identity, qualification.observed_provider_route(fields, changed))

    def test_typed_route_rejects_shared_generation_across_distinct_owners(self):
        source = "openrouter.chat.response.provider.v1"
        provider = "Example Provider"
        identity = source + ":" + provider
        fields = dict(servingRouteEvidence="OBSERVED", servingRouteSource=source,
                      servingProvider=provider, observedProviderRoute=identity)
        def sha(value):
            return hashlib.sha256(value.encode()).hexdigest()
        def receipt(p, i, request, generation):
            return dict(physicalAttemptIdHash=sha(p), invocationIdHash=sha(i),
                        requestIdHash=sha(request), generationIdHash=sha(generation), httpStatus=200,
                        servingRoute=dict(source=source, status="OBSERVED", servingProvider=provider,
                                          responseIdHash=sha(generation)))
        first = receipt("p1", "i1", "r1", "g1")
        for separate in (False, True):
            for generation in ("g1", "g2"):
                second = receipt("p2", "i2", "r2", generation)
                rounds = [dict(providerTimingObservations=[first, first, second])]
                if separate:
                    rounds = [dict(providerTimingObservations=[first, first]),
                              dict(providerTimingObservations=[second])]
                sample = dict(physicalRequestIds=["p1", "p2"], invocationIds=["i1", "i2"], rounds=rounds)
                with self.subTest(separate=separate, generation=generation):
                    self.assertEqual(identity if generation == "g2" else None,
                                     qualification.observed_provider_route(fields, sample))

    def test_typed_route_requires_generation_coverage_even_with_shared_request(self):
        source = "openrouter.chat.response.provider.v1"
        provider = "Example Provider"
        identity = source + ":" + provider
        fields = dict(servingRouteEvidence="OBSERVED", servingRouteSource=source,
                      servingProvider=provider, observedProviderRoute=identity)

        def sha(value):
            return hashlib.sha256(value.encode()).hexdigest()

        first = dict(physicalAttemptIdHash=sha("p1"), invocationIdHash=sha("i1"),
                     requestIdHash=sha("r"), generationIdHash=sha("g1"), httpStatus=200,
                     servingRoute=dict(source=source, status="OBSERVED", servingProvider=provider,
                                       responseIdHash=sha("g1")))
        for generation in (None, "g1", "g2"):
            for response in (None, "g1", "g2"):
                pending = dict(physicalAttemptIdHash=sha("p1"), invocationIdHash=sha("i1"),
                               requestIdHash=sha("r"), httpStatus=200)
                if generation is not None:
                    pending["generationIdHash"] = sha(generation)
                if response is not None:
                    pending["servingRoute"] = dict(source=source, status="UNKNOWN",
                                                   responseIdHash=sha(response))
                sample = dict(physicalRequestIds=["p1"], invocationIds=["i1"],
                              rounds=[dict(providerTimingObservations=[first, pending])])
                with self.subTest(generation=generation, response=response):
                    expected = identity if "g2" not in (generation, response) else None
                    self.assertEqual(expected, qualification.observed_provider_route(fields, sample))

    def test_malformed_typed_route_cannot_fall_back_to_legacy_alias(self):
        fields = dict(servingProvider="legacy")
        for malformed in ({}, [], "", False, 0, {"responseIdHash": "bad"}):
            with self.subTest(malformed=malformed):
                sample = dict(rounds=[dict(providerTimingObservations=[dict(servingRoute=malformed)])])
                self.assertIsNone(qualification.observed_provider_route(fields, sample))
        for historical in ({}, {"providerTimingObservations": [{}]},
                           {"providerTimingObservations": [{"servingRoute": None}]}):
            with self.subTest(historical=historical):
                self.assertEqual("legacy", qualification.observed_provider_route(fields, dict(rounds=[historical])))

    def test_transport_owned_openrouter_route_requires_complete_receipts(self):
        source = "openrouter.chat.response.provider.v1"
        provider = "Example Provider"
        identity = source + ":" + provider
        fields = dict(servingRouteEvidence="OBSERVED", servingRouteSource=source,
                      servingProvider=provider, observedProviderRoute=identity)
        def sha(value):
            return hashlib.sha256(value.encode()).hexdigest()
        receipt = dict(physicalAttemptIdHash=sha("p"), invocationIdHash=sha("i"),
                       generationIdHash=sha("r"), httpStatus=200,
                       servingRoute=dict(source=source, status="OBSERVED", servingProvider=provider,
                                         responseIdHash=sha("r")))
        sample = dict(physicalRequestIds=["p"], invocationIds=["i"],
                      rounds=[dict(providerTimingObservations=[receipt])])
        self.assertEqual(identity, qualification.observed_provider_route(fields, sample))
        for change in (dict(httpStatus=429), dict(httpStatus=True),
                       dict(invocationIdHash=sha("wrong")), dict(physicalAttemptIdHash=sha("wrong")),
                       dict(generationIdHash=sha("other")), dict(servingRoute=None)):
            with self.subTest(change=change):
                changed = copy.deepcopy(sample)
                changed["rounds"][0]["providerTimingObservations"][0].update(change)
                self.assertIsNone(qualification.observed_provider_route(fields, changed))
        for change in (dict(status="CONFLICTING"), dict(status="UNKNOWN"), dict(source="other"),
                       dict(servingProvider="Other Provider"), dict(responseIdHash="bad")):
            with self.subTest(change=change):
                changed = copy.deepcopy(sample)
                changed["rounds"][0]["providerTimingObservations"][0]["servingRoute"].update(change)
                self.assertIsNone(qualification.observed_provider_route(fields, changed))
        for key in ("physicalRequestIds", "invocationIds"):
            for value in ([], ["other"], ["p", "p"]):
                with self.subTest(key=key, value=value):
                    changed = copy.deepcopy(sample)
                    changed[key] = value
                    self.assertIsNone(qualification.observed_provider_route(fields, changed))
        for extra in ({}, {"providerTimingTruncated": True}, {"providerTimingObservations": []}):
            changed = copy.deepcopy(sample)
            changed["rounds"].append(extra)
            self.assertIsNone(qualification.observed_provider_route(fields, changed))
        for key in fields:
            changed = dict(fields)
            del changed[key]
            self.assertIsNone(qualification.observed_provider_route(changed, sample))
        self.assertIsNone(qualification.observed_provider_route(dict(servingProvider=provider), sample))
        changed = copy.deepcopy(sample)
        changed["rounds"][0]["providerTimingObservations"].insert(
            0, dict(physicalAttemptIdHash=sha("p"), invocationIdHash=sha("i"), httpStatus=200))
        self.assertEqual(identity, qualification.observed_provider_route(fields, changed))
        self.assertEqual("legacy", qualification.observed_provider_route(
            dict(servingProvider="legacy"), dict(rounds=[{}])))
        self.assertIsNone(qualification.observed_provider_route(
            dict(servingProvider=" legacy "), dict(rounds=[{}])))
        self.assertIsNone(qualification.observed_provider_route(
            dict(servingProvider="legacy", providerRouteId="other"), dict(rounds=[{}])))

    def test_typed_route_evidence_binds_completed_export(self):
        run = copy.deepcopy(self.three[2]["runs"][0])
        sample = run["samples"][0]
        sample["rounds"][0]["providerTimingObservations"] = [
            dict(servingRoute=dict(status="OBSERVED", source="openrouter.chat.response.provider.v1",
                                   servingProvider="Example Provider", responseIdHash="a" * 64))]
        before = qualification.observed_qualification_digest(run)
        sample["rounds"][0]["providerTimingObservations"][0]["servingRoute"]["status"] = "CONFLICTING"
        self.assertNotEqual(before, qualification.observed_qualification_digest(run))
        before = qualification.observed_qualification_digest(run)
        sample["settingsReceipt"]["observed"]["fields"]["servingRouteEvidence"] = "UNKNOWN_OR_INCOMPLETE"
        self.assertNotEqual(before, qualification.observed_qualification_digest(run))

    def test_native_entry_receipts_must_not_hide_unknown_or_mixed_execution_subjects(self):
        for receipt in ({}, {"nativeEntered": None}, {"nativeEntered": 1},
                        {"nativeEntered": False, "nativeReturned": True},
                        {"nativeEntered": False, "nativeReturned": 0},
                        {"nativeEntered": True, "nativeReturned": True}):
            with self.subTest(remote_receipt=receipt):
                reports = copy.deepcopy(self.three)
                reports[2]["runs"][0]["samples"][0]["runtimeExecutions"] = [receipt]
                result = self.qualify(reports)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["i"]["checks"]["observedSubject"])
        reports = self.matrix_exports()[3:]
        for receipt in ({}, {"nativeEntered": 1}, {"nativeEntered": False, "nativeReturned": True},
                        {"nativeEntered": True, "nativeReturned": False}):
            with self.subTest(local_receipt=receipt):
                changed = copy.deepcopy(reports)
                changed[2]["runs"][0]["samples"][0]["runtimeExecutions"].append(receipt)
                result = qualification.qualify(changed, self.sha, self.apk, "local")
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        # An explicitly rejected pre-entry attempt is not a native generation.
        changed = copy.deepcopy(reports)
        changed[2]["runs"][0]["samples"][0]["runtimeExecutions"].append(
            {"nativeEntered": False, "nativeReturned": False})
        self.assertEqual("MET", qualification.qualify(changed, self.sha, self.apk, "local")["benchmarkTargetStatus"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            qualification.qualify(reports + [changed[2]], self.sha, self.apk, "local")

    def test_single_local_profile_rejects_malformed_observed_subject(self):
        reports = self.matrix_exports()[3:]
        for field, value in (("artifactDigest", True), ("artifactDigest", " "),
                             ("runtimeRevision", " "), ("runtimeRevision", 1),
                             ("actualBackend", " "), ("actualBackend", True)):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(reports)
                for sample in changed[2]["runs"][0]["samples"]:
                    sample["runtimeExecutions"][0]["engineLoad"][field] = value
                result = qualification.qualify(changed, self.sha, self.apk, "local")
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertFalse(result["hasConsistentObservedSubject"])
        self.assertEqual("MET", qualification.qualify(reports, self.sha, self.apk, "local")["benchmarkTargetStatus"])

    def test_malformed_execution_collections_withhold_qualification_and_keep_known_aliases(self):
        for field in ("rounds", "runtimeExecutions", "physicalRequestIds", "invocationIds"):
            for value in ({}, "", False, 0, [None], ["id", None]):
                with self.subTest(field=field, value=value):
                    changed = copy.deepcopy(self.three)
                    changed[2]["runs"][0]["samples"][0][field] = value
                    result = self.qualify(changed)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertIn("independentExecution", result["runs"][changed[2]["runs"][0]["id"]]["checks"])
        for field in ("providerTimingObservations", "reasoningControls", "cacheObservations"):
            for value in ({}, "", False, 0, [None]):
                with self.subTest(field=field, value=value):
                    changed = copy.deepcopy(self.three)
                    changed[2]["runs"][0]["samples"][0]["rounds"][0][field] = value
                    result = self.qualify(changed)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        sample = {"rounds": [None, {"providerTimingObservations": [None, {"invocationIdHash": "shared"}]}]}
        self.assertFalse(qualification.execution_receipt_shape_valid(sample))
        self.assertIn(("invocationIdHash", "shared"), qualification.sample_execution_identities(sample))
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_malformed_scalar_execution_identities_withhold_independent_qualification(self):
        invalid = (False, True, 0, 1.0, [], {}, "", " \t")
        for field in ("attemptId", "logicalRequestId", "providerRequestIdHash"):
            for value in invalid:
                with self.subTest(field=field, value=value):
                    changed = copy.deepcopy(self.three)
                    sample = changed[2]["runs"][0]["samples"][0]
                    sample[field] = value
                    result = self.qualify(changed)
                    self.assertIsNone(result["runs"]["i"]["checks"]["independentExecution"])
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        for group in ("providerTimingObservations", "reasoningControls", "cacheObservations"):
            fields = ("invocationIdHash",) if group == "cacheObservations" else (
                "requestIdHash", "generationIdHash", "invocationIdHash", "physicalAttemptIdHash")
            for field in fields:
                for value in invalid:
                    with self.subTest(group=group, field=field, value=value):
                        changed = copy.deepcopy(self.three)
                        sample = changed[2]["runs"][0]["samples"][0]
                        sample["rounds"][0][group] = [{field: value}]
                        result = self.qualify(changed)
                        self.assertIsNone(result["runs"]["i"]["checks"]["independentExecution"])
                        self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        for value in invalid:
            self.assertFalse(qualification.execution_receipt_shape_valid(
                {"runtimeExecutions": [{"physicalAttemptId": value}]}))
        sample = {"attemptId": "known", "logicalRequestId": None,
                  "rounds": [{"providerTimingObservations": [
                      {"requestIdHash": False, "invocationIdHash": "known-invocation"}]}]}
        self.assertFalse(qualification.execution_receipt_shape_valid(sample))
        self.assertIn(("invocationIdHash", "known-invocation"),
                      qualification.sample_execution_identities(sample))
        self.assertTrue(qualification.execution_receipt_shape_valid(
            {"attemptId": "known", "logicalRequestId": None, "providerRequestIdHash": "observed"}))
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])


    def test_serving_response_aliases_bind_independent_generation_ownership(self):
        digest = "a" * 64
        for source in ("timing", "reasoning", "route"):
            with self.subTest(source=source):
                changed = copy.deepcopy(self.three)
                first = changed[1]["runs"][0]["samples"][0]["rounds"][0]
                second = changed[2]["runs"][0]["samples"][0]["rounds"][0]
                group = "reasoningControls" if source == "reasoning" else "providerTimingObservations"
                first[group] = [dict(servingRoute=dict(responseIdHash=digest)) if source == "route"
                                else dict(generationIdHash=digest)]
                second["providerTimingObservations"] = [dict(servingRoute=dict(responseIdHash=digest))]
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                for run_id in ("n", "i"):
                    self.assertIsNone(result["runs"][run_id]["checks"]["independentExecution"])
        for value in (False, [], {}, 1, "", "A" * 64, "a" * 63):
            with self.subTest(value=value):
                changed = copy.deepcopy(self.three)
                row = changed[2]["runs"][0]["samples"][0]["rounds"][0]
                row["providerTimingObservations"] = [
                    dict(servingRoute=dict(responseIdHash=value), generationIdHash=digest)]
                self.assertIsNone(self.qualify(changed)["runs"]["i"]["checks"]["independentExecution"])
                self.assertIn(("generationIdHash", digest), qualification.sample_execution_identities(
                    changed[2]["runs"][0]["samples"][0]))
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_visible_generation_and_completed_digest_bind_serving_response_identity(self):
        digest = "a" * 64
        sample = dict(physicalRequestIds=["p"], providerHttpStatus=200, rounds=[
            dict(round=0, terminalReceived=True, providerTimingObservations=[
                dict(httpStatus=200, servingRoute=dict(responseIdHash=digest))],
                reasoningControls=[dict(generationIdHash=digest)])])
        self.assertTrue(qualification.visible_single_generation_consistent(sample))
        changed = copy.deepcopy(sample)
        changed["rounds"][0]["reasoningControls"][0]["generationIdHash"] = "b" * 64
        self.assertFalse(qualification.visible_single_generation_consistent(changed))
        changed = copy.deepcopy(sample)
        changed["rounds"][0]["providerTimingObservations"][0]["servingRoute"]["responseIdHash"] = False
        self.assertFalse(qualification.visible_single_generation_consistent(changed))
        run = copy.deepcopy(self.three[1]["runs"][0])
        run["samples"][0]["rounds"][0]["providerTimingObservations"] = [
            dict(servingRoute=dict(responseIdHash=digest))]
        original = qualification.observed_qualification_digest(run)
        run["samples"][0]["rounds"][0]["providerTimingObservations"][0]["servingRoute"]["responseIdHash"] = "b" * 64
        self.assertNotEqual(original, qualification.observed_qualification_digest(run))

    def test_malformed_nested_subject_receipts_withhold_qualification(self):
        for value in (True, [], "invalid", 0):
            for field in ("settingsReceipt", "observed", "fields"):
                with self.subTest(field=field, value=value):
                    changed = copy.deepcopy(self.three)
                    sample = changed[2]["runs"][0]["samples"][0]
                    if field == "settingsReceipt":
                        sample[field] = value
                    elif field == "observed":
                        sample["settingsReceipt"][field] = value
                    else:
                        sample["settingsReceipt"]["observed"][field] = value
                    self.assertEqual("INCOMPLETE", self.qualify(changed)["benchmarkTargetStatus"])
            reports = self.matrix_exports()[3:]
            reports[2]["runs"][0]["samples"][0]["runtimeExecutions"][0]["engineLoad"] = value
            self.assertEqual("INCOMPLETE", qualification.qualify(reports, self.sha, self.apk, "local")["benchmarkTargetStatus"])

    def test_single_profile_rejects_conflicting_completed_subject(self):
        changed = copy.deepcopy(self.three[1])
        for sample in changed["runs"][0]["samples"]:
            sample["settingsReceipt"]["observed"]["fields"]["servingProvider"] = "other-route"
        with self.assertRaises(ValueError):
            self.qualify(self.three + [changed])

    def test_single_local_profile_requires_same_observed_runtime(self):
        reports = self.matrix_exports()[3:]
        def qualify(items):
            return qualification.qualify(items, self.sha, self.apk, "local")
        self.assertEqual("MET", qualify(reports)["benchmarkTargetStatus"])
        for field, value in (("runtimeRevision", "other-build"), ("actualBackend", "gpu"),
                             ("artifactDigest", "f" * 64)):
            with self.subTest(field=field):
                changed = copy.deepcopy(reports)
                for sample in changed[2]["runs"][0]["samples"]:
                    sample["runtimeExecutions"][0]["engineLoad"][field] = value
                result = qualify(changed)
                self.assertFalse(result["hasMatchedStandardModes"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])

    def test_zero_unexpected_units_requires_consistent_terminal_semantic_receipts(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for changes in (
                dict(semanticValueMatch=False, reason=None),
                dict(semanticValueMatch=False, reason="UNEXPECTED_UNIT"),
                dict(semanticValueMatch=True, reason="UNKNOWN_REASON"),
                dict(semanticValueMatch=True, reason=[]),
                dict(semanticValueMatch=True, reason=None, originalValueGrade=False),
                dict(semanticValueMatch=True, reason=None, originalValueGrade=1),
                dict(semanticValueMatch=True, reason="UNEXPECTED_UNIT", originalValueGrade=True)):
            with self.subTest(changes=changes):
                reports = copy.deepcopy(self.three)
                sample = reports[1]["runs"][0]["samples"][0]
                answer = next(iter(sample["intelligenceSemantics"]["answerObservations"].values()))
                answer.update(changes)
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["unexpectedUnits"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
        for field, value in (("answerTruncated", True), ("terminalReceived", False),
                             ("intelligenceSemantics", []), ("intelligenceSemantics", "malformed")):
            with self.subTest(field=field, value=value):
                reports = copy.deepcopy(self.three)
                reports[1]["runs"][0]["samples"][0][field] = value
                self.assertIsNone(self.qualify(reports)["runs"]["n"]["checks"]["unexpectedUnits"])
        for malformed in ([], "malformed", {"q0-0": 42}):
            reports = copy.deepcopy(self.three)
            reports[1]["runs"][0]["samples"][0]["intelligenceSemantics"]["answerObservations"] = malformed
            self.assertIsNone(self.qualify(reports)["runs"]["n"]["checks"]["unexpectedUnits"])
        reports = copy.deepcopy(self.three)
        answer = next(iter(reports[1]["runs"][0]["samples"][0]["intelligenceSemantics"]["answerObservations"].values()))
        answer.update(semanticValueMatch=True, reason="UNEXPECTED_UNIT", originalValueGrade=False)
        self.assertIsNone(self.qualify(reports)["runs"]["n"]["checks"]["unexpectedUnits"])
        reports[1]["perRunMetrics"][0]["acceptanceTargets"]["unexpectedUnits"] = 1
        result = self.qualify(reports)
        self.assertIs(result["runs"]["n"]["checks"]["unexpectedUnits"], False)
        self.assertEqual("MISSED", result["benchmarkTargetStatus"])

    def test_speed_and_unit_evidence_require_final_answer_termination(self):
        run = self.three[1]["runs"][0]
        fixture, semantic = run["caseManifest"][0], run["samples"][0]
        speed = run["samples"][-1]
        for marker in ("content_filter", "refusal", "blocked", "safety", "error", "failed",
                       "incomplete", "canceled", "cancelled", "tool_calls", "function_call", "tool_use",
                       " TOOL_CALLS ", False, [], {}):
            with self.subTest(marker=marker):
                measured = dict(speed, finishReason=marker)
                self.assertFalse(qualification.qualified_speed_evidence(measured))
                self.assertEqual("PASSED", measured["outcome"])
                for outcome in ("PASSED", "FAILED"):
                    observed = dict(semantic, finishReason=marker, outcome=outcome)
                    self.assertIsNone(qualification.unexpected_unit_observations(fixture, observed))
                    self.assertEqual(outcome, observed["outcome"])
        for marker in (None, "stop", "response.completed"):
            with self.subTest(marker=marker):
                self.assertTrue(qualification.qualified_speed_evidence(dict(speed, finishReason=marker)))
                self.assertEqual(0, qualification.unexpected_unit_observations(
                    fixture, dict(semantic, finishReason=marker)))

    def test_unit_qualification_requires_consistent_terminal_generation(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for fields, valid in (
                ({}, True),
                ({"providerHttpStatus": 200}, True),
                ({"providerHttpStatus": 299, "finishReason": "stop"}, True),
                ({"providerHttpStatus": 401}, False),
                ({"providerHttpStatus": 429}, False),
                ({"providerHttpStatus": 503}, False),
                ({"providerHttpStatus": True}, False),
                ({"providerHttpStatus": 200.0}, False),
                ({"providerHttpStatus": "200"}, False),
                ({"finishReason": "length"}, False),
                ({"finishReason": " "}, False),
                ({"rounds": [{"reportedModelIds": ["test-model"], "finishReason": "length"},
                             {"reportedModelIds": ["test-model"], "finishReason": "stop"}]}, False),
                ({"rounds": [{"reportedModelIds": ["test-model"], "finishReason": False}]}, False),
                ({"failure": {"code": "OUTPUT_BUDGET_EXHAUSTED"}}, False),
                ({"assistedOutcome": {"repair": {"finishReason": "max_tokens"}}}, False)):
            with self.subTest(fields=fields):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                fixture, sample = run["caseManifest"][0], run["samples"][0]
                sample.update(fields)
                original = copy.deepcopy(reports)
                self.assertEqual(0 if valid else None,
                                 qualification.unexpected_unit_observations(fixture, sample))
                if not valid:
                    self.assertIsNone(self.qualify(reports)["runs"]["n"]["checks"]["unexpectedUnits"])
                self.assertEqual(original, reports)
        # A genuinely incorrect answer on a completed generation is still
        # eligible for independent unit observations, without rewriting its grade.
        run = copy.deepcopy(self.three[1]["runs"][0])
        fixture, sample = run["caseManifest"][0], run["samples"][0]
        sample.update(outcome="FAILED", providerHttpStatus=200)
        answer = next(iter(sample["intelligenceSemantics"]["answerObservations"].values()))
        answer.update(semanticValueMatch=True, reason="UNEXPECTED_UNIT", originalValueGrade=False)
        self.assertEqual(1, qualification.unexpected_unit_observations(fixture, sample))
        self.assertEqual("FAILED", sample["outcome"])

    def test_semantic_observation_requires_exact_positive_fixture_version(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for manifest_version, receipt_version in (
                (5, 5), (6, 6), (1, 1), (2**31 - 1, 2**31 - 1),
                (5, 5.0), (5.0, 5), (True, 1), (1, True), (True, True),
                (False, False), (0, 0), (-1, -1), (2**31, 2**31),
                (None, None), ("5", "5"), ([], []), ({}, {}), (5, 6)):
            with self.subTest(manifest=manifest_version, receipt=receipt_version):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                fixture, sample = run["caseManifest"][0], run["samples"][0]
                fixture["fixtureSetVersion"] = manifest_version
                sample["intelligenceSemantics"]["fixtureVersion"] = receipt_version
                original = copy.deepcopy(reports)
                valid = (type(manifest_version) is int and type(receipt_version) is int
                         and manifest_version == receipt_version and 0 < manifest_version <= 2**31 - 1)
                self.assertEqual(0 if valid else None, qualification.unexpected_unit_observations(fixture, sample))
                if not valid:
                    result = self.qualify(reports)
                    self.assertIsNone(result["runs"]["n"]["checks"]["unexpectedUnits"])
                    self.assertNotEqual("MET", result["benchmarkTargetStatus"])
                self.assertEqual(original, reports)
        reports = copy.deepcopy(self.three)
        run = reports[1]["runs"][0]
        fixture, sample = run["caseManifest"][0], run["samples"][0]
        del fixture["fixtureSetVersion"]
        del sample["intelligenceSemantics"]["fixtureVersion"]
        self.assertIsNone(qualification.unexpected_unit_observations(fixture, sample))
        self.assertIsNone(self.qualify(reports)["runs"]["n"]["checks"]["unexpectedUnits"])
        self.assertEqual("retained-semantic-observation-v5", self.qualify(self.three)["unitEvidencePolicy"])

    def test_completed_export_binds_optional_original_semantic_grade(self):
        reports = copy.deepcopy(self.three)
        changed = copy.deepcopy(reports[1])
        answer = next(iter(changed["runs"][0]["samples"][0]["intelligenceSemantics"]["answerObservations"].values()))
        answer["originalValueGrade"] = True
        self.assertEqual("MET", self.qualify([reports[0], changed, reports[2]])["benchmarkTargetStatus"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])

    def test_completed_export_cannot_change_per_case_semantic_observations(self):
        changed = copy.deepcopy(self.three[1])
        sample = changed["runs"][0]["samples"][0]
        answer = next(iter(sample["intelligenceSemantics"]["answerObservations"].values()))
        answer.update(semanticValueMatch=False, reason="INCORRECT_VALUE")
        # The unchanged aggregate thresholds do not disclose this changed observation.
        self.assertEqual("MET", self.qualify([self.three[0], changed, self.three[2]])["benchmarkTargetStatus"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(self.three + [changed])

    def test_completed_export_cannot_reassign_call_relevance_at_equal_totals(self):
        reports = copy.deepcopy(self.three)
        report = reports[1]
        samples = [s for s in report["runs"][0]["samples"]
                   if s["workload"] == "github_engineering_fixture_v1"]
        samples[0]["fixtureCallReceipts"][0]["relevantProgress"] = False
        report["perRunMetrics"][0]["acceptanceTargets"]["relevantSuccessfulCalls"].update(count=6, met=False)
        changed = copy.deepcopy(report)
        calls = [s["fixtureCallReceipts"][0] for s in changed["runs"][0]["samples"]
                 if s["workload"] == "github_engineering_fixture_v1"]
        calls[0]["relevantProgress"], calls[1]["relevantProgress"] = True, False
        self.assertEqual("MISSED", self.qualify(reports)["benchmarkTargetStatus"])
        self.assertEqual("MISSED", self.qualify([reports[0], changed, reports[2]])["benchmarkTargetStatus"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])

    def test_completed_export_ignores_unrelated_storage_metadata(self):
        changed = copy.deepcopy(self.three[1])
        changed["runs"][0]["samples"][0]["storageReference"] = "different-local-reference"
        self.assertEqual("MET", self.qualify(self.three + [changed])["benchmarkTargetStatus"])

    def test_duplicate_completed_export_cannot_change_manifest(self):
        changed = copy.deepcopy(self.three[1])
        changed["runs"][0]["caseManifest"][0]["description"] = "changed"
        with self.assertRaises(ValueError):
            self.qualify(self.three + [changed])

    def test_matrix_requires_actual_manifest_across_profiles(self):
        reports = self.matrix_exports()
        for report in reports[-2:]:
            report["runs"][0]["caseManifest"][0]["description"] = "different"
        result = qualification.qualify_matrix(reports, self.sha, self.apk, ["remote", "local"])
        self.assertTrue(all(row["hasMatchedStandardModes"] for row in result["profiles"].values()))
        self.assertFalse(result["hasSharedMatchedFixtures"])
        self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])

    def test_bad_identity_inconsistent_grades_and_unknown_receipts(self):
        self.assertEqual("INCOMPLETE", self.qualify(self.three[:1])["benchmarkTargetStatus"])
        for key, value in (("appCommit", "0" * 40), ("installedApkSetSha256", "0" * 64)):
            changed = copy.deepcopy(self.three)
            changed[2]["runs"][0][key] = value
            self.assertEqual("INCOMPLETE", self.qualify(changed)["benchmarkTargetStatus"])
        changed = copy.deepcopy(self.three)
        changed[2]["runs"][0]["samples"][0]["intelligenceSemantics"] = {}
        self.assertEqual("INCOMPLETE", self.qualify(changed)["benchmarkTargetStatus"])
        with self.assertRaises(ValueError):
            self.qualify(self.three + [changed[2]])
        changed = copy.deepcopy(self.three)
        changed[2]["runs"][0]["samples"][-1]["physicalRequestIds"] = ["nspeed"]
        self.assertEqual("INCOMPLETE", self.qualify(changed)["benchmarkTargetStatus"])

    def test_actual_failed_generation_stays_failed(self):
        report = self.three[-1]
        report["runs"][0]["samples"][-1].update(outcome="PARTIAL", failureCategory="OUTPUT_BUDGET_EXHAUSTED")
        targets = report["perRunMetrics"][0]["acceptanceTargets"]
        targets.update(visibleBudgetFailures=1)
        targets["strictSuccess"].update(count=24, met=True)
        targets["qualifiedSpeed"].update(count=0, met=False)
        self.assertEqual("MISSED", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_stale_acceptance_summary_cannot_replace_readiness_or_terminal_evidence(self):
        for field, value in (("readiness", None), ("readiness", {}), ("readiness", {"ready": False}),
                             ("terminalReceived", None), ("terminalReceived", False), ("dispositionOnly", True)):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(self.three)
                run = changed[1]["runs"][0]
                if field == "readiness":
                    run[field] = value
                else:
                    run["samples"][0][field] = value
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_full_readiness_is_recomputed_from_serialized_checks_and_probe_receipts(self):
        # Computed Kotlin properties need not be present in a serialized receipt.
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for field, value in (
            ("ready", False), ("finishedAt", None), ("requiredCheckIds", []),
            ("checks", []), ("checks", [dict(id="initialization", status="FAILED")]),
            ("checks", [dict(id="initialization", status="PASSED")] * 2),
            ("probes", []), ("reuse", {}), ("executionPolicy", "other"),
            ("policy", "benchmark-readiness-quick-retest-v1"),
        ):
            with self.subTest(field=field, value=value):
                reports = copy.deepcopy(self.three)
                reports[1]["runs"][0]["readiness"][field] = value
                result = self.qualify(reports)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
        for field, value in (("state", "RUNNING"), ("passed", False), ("sample", None)):
            with self.subTest(field=field, value=value):
                reports = copy.deepcopy(self.three)
                reports[1]["runs"][0]["readiness"]["probes"][0][field] = value
                self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])
        for field, value in (("outcome", "FAILED"), ("terminalReceived", False),
                             ("requestDispatched", False), ("answerTruncated", True),
                             ("attemptId", None), ("physicalRequestIds", [])):
            with self.subTest(field=field, value=value):
                reports = copy.deepcopy(self.three)
                reports[1]["runs"][0]["readiness"]["probes"][0]["sample"][field] = value
                self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])
        reports = copy.deepcopy(self.three)
        reports[1]["runs"][0]["readiness"] = {"ready": True}
        self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])

    def test_full_readiness_requires_typed_unblocked_scope_and_long_timestamps(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for field, value in (
                *[("scopedBlockedCheckIds", value) for value in
                  (False, True, 0, 1, "", "blocked", {}, {"blocked": True}, None, ["tools"], [None])],
                *[(field, value) for field in ("startedAt", "finishedAt")
                  for value in (-1, 2**63, 10**100, False, True, 1.0, None, "1", [], {})],
                ("startedAt", 3), ("finishedAt", 0)):
            with self.subTest(field=field, value=value):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                run["readiness"][field] = value
                self.assertFalse(qualification.readiness_terminal_evidence(run))
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        for started, finished in ((0, 0), (1, 2), (2**63 - 1, 2**63 - 1)):
            reports = copy.deepcopy(self.three)
            run = reports[1]["runs"][0]
            run["readiness"].update(startedAt=started, finishedAt=finished, scopedBlockedCheckIds=[])
            self.assertTrue(qualification.readiness_terminal_evidence(run))
            self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_readiness_interval_must_fit_recorded_run_bounds(self):
        for field, value in (
                ("startedAt", 2), ("startedAt", -1), ("startedAt", True),
                ("startedAt", None), ("startedAt", 1.0), ("startedAt", "1"),
                ("endedAt", 1), ("endedAt", -1), ("endedAt", True),
                ("endedAt", 2.0), ("endedAt", "2"), ("endedAt", 2**63)):
            with self.subTest(field=field, value=value):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                original = qualification.observed_qualification_digest(run)
                run[field] = value
                self.assertFalse(qualification.readiness_terminal_evidence(run))
                self.assertNotEqual(original, qualification.observed_qualification_digest(run))
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        for bounds in ({}, {"startedAt": 0}, {"endedAt": None},
                       {"startedAt": 1, "endedAt": 2}, {"startedAt": 0, "endedAt": 3}):
            reports = copy.deepcopy(self.three)
            run = reports[1]["runs"][0]
            run.update(bounds)
            self.assertTrue(qualification.readiness_terminal_evidence(run))
            self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_readiness_rejects_contradictory_passing_probe_grades_and_truncation(self):
        for index in range(4):
            for field, value in (
                    ("validation", {"gradePassed": False}), ("validation", {"gradePassed": 1}),
                    ("validation", []), ("answerTruncated", 0), ("answerTruncated", "false"),
                    ("answerTruncated", True)):
                with self.subTest(index=index, field=field, value=value):
                    reports = copy.deepcopy(self.three)
                    run = reports[1]["runs"][0]
                    run["readiness"]["probes"][index]["sample"][field] = value
                    # Keep the bound check and probe in agreement; the grade or
                    # flag itself must disqualify readiness, not a stale check.
                    run["readiness"]["checks"][index]["sample"][field] = value
                    self.assertFalse(qualification.readiness_terminal_evidence(run))
                    result = self.qualify(reports)
                    self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        for value in (None, False):
            reports = copy.deepcopy(self.three)
            readiness = reports[1]["runs"][0]["readiness"]
            readiness["probes"][0]["sample"].update(answerTruncated=value, validation={"gradePassed": True})
            readiness["checks"][0]["sample"].update(answerTruncated=value, validation={"gradePassed": True})
            self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_passing_readiness_rejects_retained_terminal_failure(self):
        for index in range(4):
            for field, value in (
                    ("failure", {"code": "NETWORK_ERROR", "owner": "provider"}),
                    ("failure", {}), ("failureCategory", "MODEL_QUALITY"),
                    ("failureCategory", "NETWORK_ERROR"), ("failureCategory", "")):
                with self.subTest(index=index, field=field, value=value):
                    reports = copy.deepcopy(self.three)
                    run = reports[1]["runs"][0]
                    readiness = run["readiness"]
                    readiness["probes"][index]["sample"][field] = value
                    readiness["checks"][index]["sample"][field] = value
                    self.assertFalse(qualification.readiness_terminal_evidence(run))
                    result = self.qualify(reports)
                    self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertEqual("PASSED", readiness["probes"][index]["sample"]["outcome"])
        reports = copy.deepcopy(self.three)
        readiness = reports[1]["runs"][0]["readiness"]
        for receipt in (readiness["probes"][0], readiness["checks"][0]):
            receipt["sample"].update(failure=None, failureCategory=None)
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_scored_success_cannot_contradict_final_http_status(self):
        for status in (None, 200, 201, 204, 299, 100, 199, 300, 401, 429, 503, 600,
                       0, -1, True, False, "200", 200.0, [], {}):
            with self.subTest(status=status):
                valid = status is None or type(status) is int and 200 <= status <= 299
                reports = copy.deepcopy(self.three)
                native = reports[1]["runs"][0]
                speed = native["samples"][-1]
                engineering = next(s for s in native["samples"] if s.get("workload") == "github_engineering_fixture_v1")
                speed["providerHttpStatus"] = status
                engineering["providerHttpStatus"] = status
                before = copy.deepcopy(reports)
                self.assertEqual(valid, qualification.strict_grade_consistent(speed))
                self.assertEqual(valid, qualification.qualified_speed_evidence(speed))
                self.assertEqual(True if valid else None, qualification.terminal_workflow_delivery(engineering))
                self.assertEqual(True if valid else None, qualification.first_pass_workflow_evidence(engineering))
                result = self.qualify(reports)
                self.assertEqual(valid, result["benchmarkTargetStatus"] == "MET")
                self.assertEqual(before, reports)
                # An actual failed generation retains its historical strict grade.
                speed["outcome"] = "FAILED"
                self.assertTrue(qualification.strict_grade_consistent(speed))

    def test_passing_readiness_requires_consistent_final_http_status(self):
        for index in range(4):
            for status in (0, 199, 300, 401, 429, 503, True, False, "200", 200.0, {}, []):
                with self.subTest(index=index, status=status):
                    reports = copy.deepcopy(self.three)
                    run = reports[1]["runs"][0]
                    readiness = run["readiness"]
                    # Both receipts agree; the explicit final status itself is invalid.
                    readiness["probes"][index]["sample"]["providerHttpStatus"] = status
                    readiness["checks"][index]["sample"]["providerHttpStatus"] = status
                    self.assertFalse(qualification.readiness_terminal_evidence(run))
                    result = self.qualify(reports)
                    self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        for status in (None, 200, 201, 204, 299):
            with self.subTest(status=status):
                reports = copy.deepcopy(self.three)
                readiness = reports[1]["runs"][0]["readiness"]
                readiness["probes"][0]["sample"]["providerHttpStatus"] = status
                readiness["checks"][0]["sample"]["providerHttpStatus"] = status
                self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_passing_readiness_rejects_explicit_final_no_answer_termination(self):
        for index in range(4):
            for reason in ("content_filter", "refusal", "blocked", "safety", "error", "failed",
                           "incomplete", "canceled", "cancelled"):
                with self.subTest(index=index, reason=reason):
                    reports = copy.deepcopy(self.three)
                    run = reports[1]["runs"][0]
                    readiness = run["readiness"]
                    readiness["probes"][index]["sample"]["finishReason"] = reason
                    readiness["checks"][index]["sample"]["finishReason"] = reason
                    self.assertFalse(qualification.readiness_terminal_evidence(run))
                    self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])
        for probe_id in ("readiness-text", "readiness-visible-answer-0",
                         "readiness-json-0123456789ab-native_json_safe_v1-0",
                         "readiness-tools", "readiness-engineering-chain"):
            for reason in (None, "stop", "response.completed", "tool_calls", "function_call", "tool_use"):
                with self.subTest(probe_id=probe_id, reason=reason):
                    sample = dict(testId=probe_id, outcome="PASSED", finishReason=reason)
                    expected = reason in (None, "stop", "response.completed") or probe_id in (
                        "readiness-tools", "readiness-engineering-chain")
                    self.assertEqual(expected, qualification.readiness_probe_pass_consistent(sample))

    def test_passing_readiness_cannot_conceal_retained_cutoffs(self):
        invalid = (
            {"finishReason": "length"}, {"finishReason": " MAX_TOKENS "},
            {"finishReason": 1}, {"rounds": [{"finishReason": "output_limit"}]},
            {"rounds": [False]}, {"rounds": {}},
            {"failure": {"code": "OUTPUT_BUDGET_EXHAUSTED"}},
            {"failureCategory": "OUTPUT_BUDGET_EXHAUSTED"}, {"failure": False},
            {"assistedOutcome": {"repair": {"finishReason": "length"}}},
            {"assistedOutcome": {"repair": False}}, {"assistedOutcome": []},
        )
        for index in range(4):
            for patch in invalid:
                with self.subTest(index=index, patch=patch):
                    reports = copy.deepcopy(self.three)
                    run = reports[1]["runs"][0]
                    readiness = run["readiness"]
                    readiness["probes"][index]["sample"].update(patch)
                    readiness["checks"][index]["sample"].update(patch)
                    self.assertFalse(qualification.readiness_terminal_evidence(run))
                    result = self.qualify(reports)
                    self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        for patch in ({}, {"finishReason": "stop"},
                      {"rounds": [{"finishReason": "tool_calls"}, {"finishReason": "stop"}]}):
            reports = copy.deepcopy(self.three)
            readiness = reports[1]["runs"][0]["readiness"]
            readiness["probes"][0]["sample"].update(patch)
            readiness["checks"][0]["sample"].update(patch)
            self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_readiness_requires_type_exact_check_receipts_and_binds_check_observations(self):
        for index in range(4):
            with self.subTest(index=index):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                original = qualification.observed_qualification_digest(run)
                readiness = run["readiness"]
                check = readiness["checks"][index]
                check["sample"] = copy.deepcopy(check["sample"])
                check["sample"]["terminalReceived"] = 1
                # Python dict equality alone incorrectly treats 1 as True.
                self.assertEqual(check["sample"], readiness["probes"][index]["sample"])
                self.assertFalse(qualification.readiness_terminal_evidence(run))
                self.assertNotEqual(original, qualification.observed_qualification_digest(run))
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                self.assertEqual("retained-readiness-receipts-v9", result["readinessReceiptEvidencePolicy"])
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        # Export-local storage references are still excluded from the digest.
        run = copy.deepcopy(self.three[1]["runs"][0])
        original = qualification.observed_qualification_digest(run)
        check = run["readiness"]["checks"][0]
        check["sample"] = dict(check["sample"], storageRef="another-local-ref")
        self.assertEqual(original, qualification.observed_qualification_digest(run))
        check["sample"]["attemptId"] = "foreign-check-attempt"
        self.assertNotEqual(original, qualification.observed_qualification_digest(run))

    def test_initialization_requires_unique_text_canary_and_remote_check_sample(self):
        for defect in ("missing-check-sample", "stale-check", "duplicate-pass",
                       "duplicate-failed", "duplicate-running", "local-duplicate"):
            with self.subTest(defect=defect):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                readiness = run["readiness"]
                check = readiness["checks"][0]
                probe = readiness["probes"][0]
                if defect == "missing-check-sample":
                    check.pop("sample")
                elif defect == "stale-check":
                    check["sample"] = dict(probe["sample"], attemptId="stale")
                else:
                    duplicate = copy.deepcopy(probe)
                    duplicate["sample"].update(attemptId="other", physicalRequestIds=["other"])
                    if defect != "duplicate-pass":
                        duplicate["passed"] = False
                        duplicate["sample"]["outcome"] = "FAILED"
                    if defect == "duplicate-running":
                        duplicate["state"] = "RUNNING"
                    if defect == "local-duplicate":
                        run["local"] = True
                    readiness["probes"].append(duplicate)
                self.assertFalse(qualification.readiness_terminal_evidence(run))
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
        # A later native generation can refresh the metadata initialization
        # check; it does not constitute a second text canary.
        run = copy.deepcopy(self.three[1]["runs"][0])
        run["local"] = True
        readiness = run["readiness"]
        readiness["checks"][0]["sample"] = copy.deepcopy(readiness["probes"][1]["sample"])
        self.assertTrue(qualification.readiness_terminal_evidence(run))

    def test_manifest_required_checks_cannot_be_omitted_from_receipt(self):
        for key, probe_id in (("initialization", "readiness-text"),
                              ("tools", "readiness-tools"),
                              ("workload:engineering-chain", "readiness-engineering-chain"),
                              ("workload:visible-answer", "readiness-visible-answer-0")):
            with self.subTest(key=key):
                reports = copy.deepcopy(self.three)
                readiness = reports[1]["runs"][0]["readiness"]
                readiness["requiredCheckIds"].remove(key)
                readiness["checks"] = [c for c in readiness["checks"] if c["id"] != key]
                readiness["probes"] = [p for p in readiness["probes"] if p["id"] != probe_id]
                self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])
        run = copy.deepcopy(self.three[0]["runs"][0])
        schema = '{"type":"object","description":"é"}'
        run["caseManifest"][0]["responseSchemaJson"] = schema
        key = "json:" + hashlib.sha256(schema.encode("utf-8")).hexdigest()
        self.assertEqual({key}, qualification.manifest_readiness_checks(run))
        self.assertFalse(qualification.readiness_terminal_evidence(run))
        run["readiness"]["policy"] = "benchmark-readiness-scoped-v1"
        self.assertEqual({key, "initialization"}, qualification.manifest_readiness_checks(run))
        run["caseManifest"][0]["responseSchemaJson"] = True
        self.assertIsNone(qualification.manifest_readiness_checks(run))
        self.assertFalse(qualification.readiness_terminal_evidence(run))

    def test_required_workload_readiness_cannot_borrow_an_unrelated_probe(self):
        for key, probe_id in (("tools", "readiness-tools"),
                              ("workload:engineering-chain", "readiness-engineering-chain"),
                              ("workload:visible-answer", "readiness-visible-answer-0")):
            with self.subTest(key=key):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                readiness = run["readiness"]
                readiness["probes"] = [p for p in readiness["probes"] if p["id"] != probe_id]
                result = self.qualify(reports)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])
                probe = copy.deepcopy(readiness["probes"][0])
                probe["id"] = probe_id
                probe["sample"].update(testId=probe_id, attemptId=probe_id + "-attempt",
                                       physicalRequestIds=[probe_id + "-physical"])
                readiness["probes"].append(probe)
                check = next(c for c in readiness["checks"] if c["id"] == key)
                check["sample"] = copy.deepcopy(probe["sample"])
                self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
                probe["passed"] = False
                self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])

    def test_single_workload_readiness_binds_the_unique_terminal_probe(self):
        for key, probe_id in (("tools", "readiness-tools"),
                              ("workload:engineering-chain", "readiness-engineering-chain")):
            for defect in ("missing-sample", "unrelated-sample", "stale-attempt",
                           "duplicate-pass", "duplicate-failure"):
                with self.subTest(key=key, defect=defect):
                    reports = copy.deepcopy(self.three)
                    run = reports[1]["runs"][0]
                    readiness = run["readiness"]
                    check = next(c for c in readiness["checks"] if c["id"] == key)
                    probe = next(p for p in readiness["probes"] if p["id"] == probe_id)
                    self.assertTrue(qualification.readiness_terminal_evidence(run))
                    if defect == "missing-sample":
                        check.pop("sample")
                    elif defect == "unrelated-sample":
                        check["sample"] = copy.deepcopy(readiness["probes"][0]["sample"])
                    elif defect == "stale-attempt":
                        check["sample"] = dict(probe["sample"], attemptId="stale-attempt")
                    else:
                        duplicate = copy.deepcopy(probe)
                        duplicate["sample"].update(attemptId="new-attempt",
                                                   physicalRequestIds=["new-physical"])
                        if defect == "duplicate-failure":
                            duplicate["passed"] = False
                            duplicate["sample"]["outcome"] = "FAILED"
                        readiness["probes"].append(duplicate)
                    self.assertFalse(qualification.readiness_terminal_evidence(run))
                    result = self.qualify(reports)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertIsNone(result["runs"]["n"]["checks"]["terminalEvidence"])

    def test_visible_readiness_requires_final_contiguous_terminal_stage(self):
        for indices, failed, running, bound, expected in (
            ([0], set(), set(), -1, True),
            ([0, 1], {0}, set(), -1, True),
            ([0, 1], set(), set(), -1, True),
            ([0, 1], {1}, set(), -1, False),
            ([0, 1], {1}, {1}, -1, False),
            ([0, 2], set(), set(), -1, False),
            ([1], set(), set(), -1, False),
            ([0, 0], set(), set(), -1, False),
            ([0, 1, 2, 3, 4], set(), set(), -1, False),
            ([0, 1], set(), set(), 0, False),
            ([0], set(), set(), None, False),
            ([0], {0}, set(), -1, False),
        ):
            with self.subTest(indices=indices, failed=failed, running=running, bound=bound):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                readiness = run["readiness"]
                key = "workload:visible-answer"
                check = next(c for c in readiness["checks"] if c["id"] == key)
                check.pop("sample")
                readiness["probes"] = [p for p in readiness["probes"] if not p["id"].startswith("readiness-visible-answer-")]
                stages = []
                for ordinal, index in enumerate(indices):
                    probe = copy.deepcopy(readiness["probes"][0])
                    probe_id = f"readiness-visible-answer-{index}"
                    probe.update(id=probe_id, passed=index not in failed,
                                 state="RUNNING" if index in running else "TERMINAL")
                    probe["sample"].update(testId=probe_id,
                                           attemptId=f"visible-attempt-{ordinal}",
                                           physicalRequestIds=[f"visible-physical-{ordinal}"],
                                           outcome="FAILED" if index in failed else "PASSED")
                    stages.append(probe)
                readiness["probes"].extend(stages)
                if bound is not None:
                    check["sample"] = copy.deepcopy(stages[bound]["sample"])
                self.assertEqual(expected, qualification.readiness_terminal_evidence(run))
                self.assertEqual("MET" if expected else "INCOMPLETE",
                                 self.qualify(reports)["benchmarkTargetStatus"])

    def test_failed_visible_calibration_requires_owned_terminal_execution(self):
        for changes, expected in (
            ({}, True),
            (None, False),
            ({"testId": "other"}, False),
            ({"requestDispatched": False}, False),
            ({"terminalReceived": False}, False),
            ({"requestAdmitted": False}, False),
            ({"dispositionOnly": True}, False),
            ({"attemptId": None}, False),
            ({"physicalRequestIds": []}, False),
            ({"outcome": "PASSED"}, False),
            ({"outcome": "CANCELED"}, False),
            ({"outcome": "PARTIAL"}, True),
            ({"outcome": "ERROR"}, True),
        ):
            with self.subTest(changes=changes):
                run = copy.deepcopy(self.three[1]["runs"][0])
                receipt = run["readiness"]
                final = next(p for p in receipt["probes"] if p["id"] == "readiness-visible-answer-0")
                earlier = copy.deepcopy(final)
                earlier["passed"] = False
                earlier["sample"].update(outcome="FAILED", attemptId="failed-stage-attempt",
                                         physicalRequestIds=["failed-stage-physical"])
                final["id"] = "readiness-visible-answer-1"
                final["sample"]["testId"] = final["id"]
                next(c for c in receipt["checks"] if c["id"] == "workload:visible-answer")["sample"] = copy.deepcopy(final["sample"])
                receipt["probes"].insert(receipt["probes"].index(final), earlier)
                if changes is None:
                    earlier.pop("sample")
                else:
                    earlier["sample"].update(changes)
                self.assertEqual(expected, qualification.readiness_terminal_evidence(run))

    def test_declared_remote_visible_budget_rejects_conflicting_final_evidence(self):
        run = copy.deepcopy(self.three[1]["runs"][0])
        readiness = run["readiness"]
        policy = "benchmark-visible-answer-v2"
        run["outputBudgetPolicy"] = readiness["outputBudgetPolicy"] = policy
        readiness["outputBudgets"] = {"speed": dict(
            policy=policy, category="speed", outputTokens=2640,
            visibleAnswerReserveTokens=880, reasoningReserveTokens=1760, ceilingTokens=4096)}
        probe = next(p for p in readiness["probes"] if p["id"] == "readiness-visible-answer-0")
        check = next(c for c in readiness["checks"] if c["id"] == "workload:visible-answer")
        probe["sample"].update(outputBudgetPolicy=policy, effectiveRequestOutputTokens=2640,
                               outputTokens=2500, outputTokenConfidence="final_reported",
                               reasoningTokens=1600, reasoningTokenConfidence="final_reported")
        check["sample"] = copy.deepcopy(probe["sample"])
        self.assertTrue(qualification.readiness_terminal_evidence(run))
        for field, value in (("effectiveRequestOutputTokens", 4096), ("reasoningTokens", 1800),
                             ("outputTokens", 3000), ("outputTokens", 1600),
                             ("rounds", [dict(round=0, terminalReceived=True, outputTokens=2499, outputTokenConfidence="final_reported")])):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(run)
                receipt = changed["readiness"]
                sample = next(p["sample"] for p in receipt["probes"] if p["id"] == probe["id"])
                sample[field] = value
                next(c for c in receipt["checks"] if c["id"] == check["id"])["sample"] = copy.deepcopy(sample)
                self.assertFalse(qualification.readiness_terminal_evidence(changed))
        for field, value in (("reasoningReserveTokens", True), ("ceilingTokens", 2000),
                             ("sourceProbeId", "unrelated"), ("category", "tools")):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(run)
                changed["readiness"]["outputBudgets"]["speed"][field] = value
                self.assertFalse(qualification.readiness_terminal_evidence(changed))
        changed = copy.deepcopy(run)
        changed["readiness"].pop("outputBudgets")
        self.assertFalse(qualification.readiness_terminal_evidence(changed))

    def test_current_speed_qualification_requires_bound_effective_envelope(self):
        policy = "benchmark-visible-answer-v2"
        report = copy.deepcopy(self.three[1])
        run = report["runs"][0]
        targets = report["perRunMetrics"][0]["acceptanceTargets"]
        receipt = run["readiness"]
        run["outputBudgetPolicy"] = receipt["outputBudgetPolicy"] = policy
        receipt["workloadQualificationPolicy"] = "benchmark-workload-readiness-v5"
        receipt["outputBudgets"] = {"speed": dict(
            policy=policy, category="speed", outputTokens=2640, ceilingTokens=4096,
            visibleAnswerReserveTokens=880, reasoningReserveTokens=1760)}
        check = next(c for c in receipt["checks"] if c["id"] == "workload:visible-answer")
        probe = next(p for p in receipt["probes"] if p["id"] == "readiness-visible-answer-0")
        probe["sample"].update(outputBudgetPolicy=policy, effectiveRequestOutputTokens=2640)
        check["sample"] = copy.deepcopy(probe["sample"])
        speed = next(s for s in run["samples"] if s["category"] == "speed" and not s.get("warmup"))
        speed.update(outputBudgetPolicy=policy, effectiveRequestOutputTokens=2640, endToEndDurationMs=150)
        self.assertTrue(qualification.scored_visible_envelope_evidence(run, [speed]))
        self.assertNotIn("visibleEnvelopeEvidence", qualification.inspect_run(run, targets))
        self.assertEqual(150, qualification.repeat_observation(run)["caseTimings"][speed["testId"]]["endToEndDurationMs"])
        for key, value in (("effectiveRequestOutputTokens", None),
                           ("effectiveRequestOutputTokens", True),
                           ("effectiveRequestOutputTokens", 4096),
                           ("effectiveRequestOutputTokens", 1000),
                           ("outputBudgetPolicy", None),
                           ("outputBudgetPolicy", "other")):
            for owner in ("check", "speed"):
                with self.subTest(key=key, value=value, owner=owner):
                    changed = copy.deepcopy(run)
                    changed_speed = next(s for s in changed["samples"] if s["testId"] == speed["testId"])
                    changed_check = next(c for c in changed["readiness"]["checks"] if c["id"] == check["id"])
                    sample = changed_speed if owner == "speed" else changed_check["sample"]
                    sample[key] = value
                    sample["requestedOutputTokens"] = 2640
                    self.assertFalse(qualification.scored_visible_envelope_evidence(changed, [changed_speed]))
                    self.assertIsNone(qualification.inspect_run(changed, targets)["visibleEnvelopeEvidence"])
                    self.assertIsNone(qualification.repeat_observation(changed)["caseTimings"][speed["testId"]]["endToEndDurationMs"])
        invalid = copy.deepcopy(run)
        invalid["readiness"]["outputBudgets"]["speed"]["ceilingTokens"] = 2639
        self.assertFalse(qualification.scored_visible_envelope_evidence(invalid, [speed]))
        self.assertFalse(qualification.scored_visible_envelope_evidence(run, []))
        self.assertFalse(qualification.scored_visible_envelope_evidence(run, [speed, dict(speed, effectiveRequestOutputTokens=4096)]))
        historical = copy.deepcopy(run)
        historical["readiness"].pop("workloadQualificationPolicy")
        self.assertTrue(qualification.scored_visible_envelope_evidence(historical, [{}]))
        self.assertTrue(qualification.scored_visible_envelope_evidence(dict(run, local=True), [{}]))

    def test_current_visible_workload_requires_declared_remote_budget(self):
        policy = "benchmark-visible-answer-v2"
        version = "benchmark-workload-readiness-v5"
        for run_fields, receipt_fields, budget_fields, expected in (
            ({}, {}, {}, True),
            ({"outputBudgetPolicy": None}, {"outputBudgetPolicy": None, "outputBudgets": None}, {}, False),
            ({"outputBudgetPolicy": None}, {}, {}, False),
            ({}, {"outputBudgetPolicy": None}, {}, False),
            ({}, {"outputBudgets": {}}, {}, False),
            ({"outputBudgetPolicy": None}, {"outputBudgetPolicy": None, "outputBudgets": None,
                                            "workloadQualificationPolicy": None}, {}, True),
            ({"local": True, "outputBudgetPolicy": None},
             {"outputBudgetPolicy": None, "outputBudgets": None}, {}, True),
            ({}, {}, {"reasoningMandatory": "true"}, False),
            ({}, {}, {"reasoningMandatory": 1}, False),
            ({}, {}, {"reasoningMandatory": None}, True),
            ({}, {}, {"reasoningMandatory": True}, True),
            ({}, {}, {"reasoningMandatory": False}, True),
            ({}, {}, {"ceilingTokens": 2**31}, False),
            ({}, {}, {"ceilingTokens": 2**31 - 1}, True),
            ({"outputBudgetPolicy": "other"}, {}, {}, False),
            ({}, {"workloadQualificationPolicy": None}, {}, True),
        ):
            with self.subTest(run=run_fields, receipt=receipt_fields, budget=budget_fields):
                run = copy.deepcopy(self.three[1]["runs"][0])
                readiness = run["readiness"]
                run["outputBudgetPolicy"] = readiness["outputBudgetPolicy"] = policy
                readiness["workloadQualificationPolicy"] = version
                readiness["outputBudgets"] = {"speed": dict(
                    policy=policy, category="speed", outputTokens=2640,
                    visibleAnswerReserveTokens=880, reasoningReserveTokens=1760, ceilingTokens=4096)}
                readiness["outputBudgets"]["speed"].update(budget_fields)
                probe = next(p for p in readiness["probes"] if p["id"] == "readiness-visible-answer-0")
                probe["sample"].update(outputBudgetPolicy=policy, effectiveRequestOutputTokens=2640,
                                       outputTokens=2500, outputTokenConfidence="final_reported",
                                       reasoningTokens=1600, reasoningTokenConfidence="final_reported")
                next(c for c in readiness["checks"] if c["id"] == "workload:visible-answer")["sample"] = copy.deepcopy(probe["sample"])
                run.update(run_fields)
                readiness.update(receipt_fields)
                self.assertEqual(expected, qualification.readiness_terminal_evidence(run))

    def test_declared_visible_budget_requires_increasing_observed_stage_allowances(self):
        policy = "benchmark-visible-answer-v2"
        for index, changes, expected in (
            (0, {}, True),
            (0, {"effectiveRequestOutputTokens": 2640}, False),
            (0, {"effectiveRequestOutputTokens": 4097}, False),
            (0, {"effectiveRequestOutputTokens": 879}, False),
            (0, {"effectiveRequestOutputTokens": True}, False),
            (0, {"outputBudgetPolicy": "other"}, False),
            (1, {"effectiveRequestOutputTokens": 1200}, False),
            (1, {"effectiveRequestOutputTokens": None}, True),
            (2, {"effectiveRequestOutputTokens": None}, True),
            (1, {"effectiveRequestOutputTokens": None, "requestedOutputTokens": 1100}, False),
            (0, {"effectiveRequestOutputTokens": None, "requestedOutputTokens": 1200}, True),
            (3, {"effectiveRequestOutputTokens": 4095}, False),
        ):
            with self.subTest(index=index, changes=changes):
                run = copy.deepcopy(self.three[1]["runs"][0])
                receipt = run["readiness"]
                run["outputBudgetPolicy"] = receipt["outputBudgetPolicy"] = policy
                receipt["outputBudgets"] = {"speed": dict(
                    policy=policy, category="speed", outputTokens=4096,
                    visibleAnswerReserveTokens=880, reasoningReserveTokens=1760,
                    ceilingTokens=4096, previousOutputTokens=2640,
                    sourceProbeId="visible-stage-2")}
                original = next(p for p in receipt["probes"] if p["id"] == "readiness-visible-answer-0")
                stages = []
                for ordinal, cap in enumerate((1200, 1760, 2640, 4096)):
                    probe = copy.deepcopy(original)
                    probe["id"] = f"readiness-visible-answer-{ordinal}"
                    probe["sample"].update(
                        testId=probe["id"], attemptId=f"visible-stage-{ordinal}",
                        physicalRequestIds=[f"visible-physical-{ordinal}"],
                        outputBudgetPolicy=policy, effectiveRequestOutputTokens=cap)
                    stages.append(probe)
                stages[index]["sample"].update(changes)
                pos = receipt["probes"].index(original)
                receipt["probes"][pos:pos + 1] = stages
                next(c for c in receipt["checks"] if c["id"] == "workload:visible-answer")["sample"] = copy.deepcopy(stages[-1]["sample"])
                self.assertEqual(expected, qualification.readiness_terminal_evidence(run))

    def test_current_visible_calibration_recomputes_every_debt_adjustment(self):
        policy = "benchmark-visible-answer-v2"
        scenarios = (
            ((880, 1760, 2640, 4096), (880, 1760, 2640), (False, False, False), 2640, 880, 2640),
            ((1200, 1680, 2080, 4096), (400, 600, 1000), (True, True, True), 2200, 400, 1000),
            ((880, 1760, 2640, 4096), (880, 600, 2640), (False, True, False), 2640, 600, 2640),
            ((1200, 1680), (400,), (True,), 800, 400, 400),
        )
        for caps, debts, passed, reserve, low, peak in scenarios:
            with self.subTest(caps=caps, debts=debts):
                run = copy.deepcopy(self.three[1]["runs"][0])
                receipt = run["readiness"]
                run["outputBudgetPolicy"] = receipt["outputBudgetPolicy"] = policy
                receipt["workloadQualificationPolicy"] = "benchmark-workload-readiness-v5"
                budget = dict(policy=policy, category="speed", outputTokens=caps[-1],
                              visibleAnswerReserveTokens=880, reasoningReserveTokens=reserve,
                              ceilingTokens=4096, previousOutputTokens=caps[-2],
                              sourceProbeId=f"calibration-attempt-{len(caps) - 2}",
                              minimumObservedReasoning=low, maximumObservedReasoning=peak,
                              source=("successful-probe-reasoning-plus-visible-envelope" if passed[-1]
                                      else "reported-reasoning-plus-visible-envelope"))
                receipt["outputBudgets"] = {"speed": budget}
                original = next(p for p in receipt["probes"] if p["id"] == "readiness-visible-answer-0")
                stages = []
                for index, cap in enumerate(caps):
                    probe = copy.deepcopy(original)
                    probe["id"] = f"readiness-visible-answer-{index}"
                    probe["passed"] = passed[index] if index < len(debts) else True
                    debt = debts[index] if index < len(debts) else 100
                    probe["sample"].update(
                        testId=probe["id"], attemptId=f"calibration-attempt-{index}",
                        physicalRequestIds=[f"calibration-physical-{index}"],
                        outcome="PASSED" if probe["passed"] else "FAILED",
                        finishReason="stop" if probe["passed"] else "length",
                        outputBudgetPolicy=policy, effectiveRequestOutputTokens=cap,
                        outputTokens=debt + (1 if probe["passed"] else 0),
                        outputTokenConfidence="final_reported",
                        reasoningTokens=debt, reasoningTokenConfidence="final_reported", rounds=[])
                    if probe["passed"]:
                        probe["sample"].update(category="speed", workload="visible_answer_canary_v1",
                                               requestAdmitted=True, providerHttpStatus=200, outputCharacters=1,
                                               rounds=[dict(round=0, terminalReceived=True, finishReason="stop",
                                                            outputTokens=debt + 1, outputTokenConfidence="final_reported",
                                                            reasoningTokens=debt, reasoningTokenConfidence="final_reported")])
                    else:
                        probe["sample"].update(category="speed", workload="visible_answer_canary_v1",
                                               requestAdmitted=True, requestDispatched=True, terminalReceived=True,
                                               providerHttpStatus=200, cleanupReceipt="not_required",
                                               failureCategory="OUTPUT_BUDGET_EXHAUSTED", failure=None)
                    stages.append(probe)
                pos = receipt["probes"].index(original)
                receipt["probes"][pos:pos + 1] = stages
                next(c for c in receipt["checks"] if c["id"] == "workload:visible-answer")["sample"] = copy.deepcopy(stages[-1]["sample"])
                self.assertTrue(qualification.visible_calibration_debt_evidence(stages, budget))
                self.assertTrue(qualification.visible_budget_evidence(run, stages))
                for key, value in (("minimumObservedReasoning", None),
                                   ("maximumObservedReasoning", peak + 1),
                                   ("reasoningReserveTokens", reserve - 1),
                                   ("source", "unrelated")):
                    with self.subTest(key=key):
                        invalid = copy.deepcopy(budget)
                        invalid[key] = value
                        receipt["outputBudgets"]["speed"] = invalid
                        self.assertFalse(qualification.visible_budget_evidence(run, stages))
                receipt["outputBudgets"]["speed"] = budget
                for key, value in (("reasoningTokens", 0),
                                   ("reasoningTokenConfidence", "unknown"),
                                   ("effectiveRequestOutputTokens", None)):
                    with self.subTest(key=key):
                        invalid_stages = copy.deepcopy(stages)
                        invalid_stages[0]["sample"][key] = value
                        invalid_stages[0]["sample"].pop("requestedOutputTokens", None)
                        self.assertFalse(qualification.visible_budget_evidence(run, invalid_stages))
                for index, stage in enumerate(stages[:-1]):
                    if not stage["passed"]:
                        for key, value in (("failureCategory", "AUTHENTICATION"),
                                           ("failure", {"code": "OUTPUT_LIMIT", "owner": "user"}),
                                           ("failure", {"code": "OUTPUT_LIMIT", "providerFailureDetails": {"remote_acceptance": "UNKNOWN"}}),
                                           ("failure", {"code": "OUTPUT_LIMIT", "providerFailureDetails": {"requires_reconciliation": True}}),
                                           ("cleanupReceipt", None), ("providerHttpStatus", None),
                                           ("runtimeCleanup", {}), ("gatewayJobIdHash", "job"),
                                           ("toolCalls", 1), ("reconnectAttempts", 1),
                                           ("outputTokens", None), ("outputTokens", debts[index] - 1),
                                           ("rounds", [dict(round=0, terminalReceived=True, finishReason="stop")])):
                            with self.subTest(stage=index, failed_key=key):
                                invalid_stages = copy.deepcopy(stages)
                                invalid_stages[index]["sample"][key] = value
                                self.assertFalse(qualification.visible_budget_evidence(run, invalid_stages))
                        continue
                    for key, value in (("rounds", []), ("providerHttpStatus", 429),
                                       ("providerHttpStatus", None), ("requestAdmitted", None),
                                       ("finishReason", "length"), ("outputCharacters", 0),
                                       ("estimatedTokens", True), ("toolCalls", 1),
                                       ("reconnectAttempts", 1), ("assistedOutcome", {}),
                                       ("failure", {}), ("runtimeCleanup", {})):
                        with self.subTest(stage=index, key=key):
                            invalid_stages = copy.deepcopy(stages)
                            invalid_stages[index]["sample"][key] = value
                            self.assertFalse(qualification.visible_budget_evidence(run, invalid_stages))
                    for key, value in (("reasoningTokens", 0), ("outputTokens", debts[index] + 2),
                                       ("estimatedOutput", True), ("finishReason", "length"),
                                       ("terminalReceived", False)):
                        with self.subTest(stage=index, round_key=key):
                            invalid_stages = copy.deepcopy(stages)
                            invalid_stages[index]["sample"]["rounds"][0][key] = value
                            self.assertFalse(qualification.visible_budget_evidence(run, invalid_stages))
                if len(caps) == 4:
                    invalid_stages = copy.deepcopy(stages)
                    invalid_stages[1]["sample"]["effectiveRequestOutputTokens"] -= 1
                    self.assertFalse(qualification.visible_budget_evidence(run, invalid_stages))

    def test_declared_visible_budget_rejects_contradictory_earlier_usage(self):
        policy = "benchmark-visible-answer-v2"
        for changes, expected in (
            ({}, True),
            ({"reasoningTokens": 1761}, False),
            ({"outputTokens": 1761}, False),
            ({"reasoningTokens": True}, False),
            ({"outputTokens": -1}, False),
            ({"reasoningTokens": -1}, False),
            ({"outputTokens": 1700}, False),
            ({"outcome": "PASSED"}, False),
            ({"outcome": "PASSED", "reasoningTokens": 1600}, True),
            ({"rounds": [dict(round=0, terminalReceived=True, reasoningTokenConfidence="final_reported", reasoningTokens=1759)]}, False),
            ({"rounds": [dict(round=0, terminalReceived=True, outputTokenConfidence="final_reported", outputTokens=1759)]}, False),
            ({"rounds": {}}, False),
            ({"rounds": [None]}, False),
            ({"reasoningTokenConfidence": "unknown", "reasoningTokens": 9999}, True),
            ({"outputTokenConfidence": "unknown", "outputTokens": 0}, True),
            ({"reasoningTokens": None, "outputTokens": None}, True),
            ({"rounds": [dict(round=0, terminalReceived=True, reasoningTokenConfidence="final_reported", reasoningTokens=1760,
                              outputTokenConfidence="final_reported", outputTokens=1760)]}, True),
        ):
            with self.subTest(changes=changes):
                run = copy.deepcopy(self.three[1]["runs"][0])
                receipt = run["readiness"]
                run["outputBudgetPolicy"] = receipt["outputBudgetPolicy"] = policy
                receipt["outputBudgets"] = {"speed": dict(
                    policy=policy, category="speed", outputTokens=2640,
                    visibleAnswerReserveTokens=880, reasoningReserveTokens=1760,
                    ceilingTokens=4096, previousOutputTokens=1760,
                    sourceProbeId="earlier-visible-attempt")}
                final = next(p for p in receipt["probes"] if p["id"] == "readiness-visible-answer-0")
                earlier = copy.deepcopy(final)
                earlier["sample"].update(
                    outcome="FAILED", attemptId="earlier-visible-attempt",
                    physicalRequestIds=["earlier-visible-physical"],
                    outputBudgetPolicy=policy, effectiveRequestOutputTokens=1760,
                    outputTokens=1760, outputTokenConfidence="final_reported",
                    reasoningTokens=1760, reasoningTokenConfidence="final_reported", rounds=[])
                earlier["sample"].update(changes)
                earlier["passed"] = earlier["sample"]["outcome"] == "PASSED"
                final["id"] = "readiness-visible-answer-1"
                final["sample"].update(testId=final["id"], outputBudgetPolicy=policy,
                                       effectiveRequestOutputTokens=2640)
                receipt["probes"].insert(receipt["probes"].index(final), earlier)
                next(c for c in receipt["checks"] if c["id"] == "workload:visible-answer")["sample"] = copy.deepcopy(final["sample"])
                self.assertEqual(expected, qualification.readiness_terminal_evidence(run))

    def test_declared_visible_budget_rejects_ambiguous_generation_transport_at_every_stage(self):
        policy = "benchmark-visible-answer-v2"
        row = dict(round=0, terminalReceived=True, providerTimingObservations=[dict(httpStatus=200)])
        for stage in (0, 1):
            for changes, expected in (
                ({}, True),
                ({"rounds": None}, True),
                ({"rounds": []}, True),
                ({"rounds": [row]}, True),
                ({"rounds": {}}, False),
                ({"rounds": False}, False),
                ({"rounds": [row, row]}, False),
                ({"rounds": [None]}, False),
                ({"rounds": [dict(row, terminalReceived=False)]}, False),
                ({"rounds": [dict(row, terminalReceived=1)]}, False),
                ({"rounds": [dict(row, round=-1)]}, False),
                ({"rounds": [dict(row, round=True)]}, False),
                ({"rounds": [dict(row, providerTimingTruncated=True)]}, False),
                ({"rounds": [dict(row, reasoningControlsTruncated=True)]}, False),
                ({"rounds": [dict(row, providerTimingObservations={})]}, False),
                ({"rounds": [dict(row, providerTimingObservations=[None])]}, False),
                ({"rounds": [dict(row, providerTimingObservations=[dict(httpStatus=201)])]}, False),
                ({"rounds": [dict(row, providerTimingObservations=[dict(httpStatus=503)])]}, False),
                ({"providerHttpStatus": 503}, False),
                ({"providerHttpStatus": "200"}, False),
                ({"physicalRequestIds": ["p", "q"]}, False),
                ({"physicalRequestIds": ["p", "p"]}, True),
                ({"providerHttpStatus": None, "rounds": [row]}, True),
                ({"providerHttpStatus": None, "rounds": [dict(row, providerTimingObservations=[])]}, True),
            ):
                with self.subTest(stage=stage, changes=changes):
                    run = copy.deepcopy(self.three[1]["runs"][0])
                    receipt = run["readiness"]
                    run["outputBudgetPolicy"] = receipt["outputBudgetPolicy"] = policy
                    receipt["outputBudgets"] = {"speed": dict(
                        policy=policy, category="speed", outputTokens=2640,
                        visibleAnswerReserveTokens=880, reasoningReserveTokens=1760,
                        ceilingTokens=4096, previousOutputTokens=1760, sourceProbeId="prior-attempt")}
                    final = next(p for p in receipt["probes"] if p["id"] == "readiness-visible-answer-0")
                    earlier = copy.deepcopy(final)
                    earlier["passed"] = False
                    earlier["sample"].update(outcome="FAILED", attemptId="prior-attempt",
                                             physicalRequestIds=["prior-physical"],
                                             effectiveRequestOutputTokens=1760, providerHttpStatus=200)
                    final["id"] = "readiness-visible-answer-1"
                    final["sample"].update(testId=final["id"], effectiveRequestOutputTokens=2640,
                                           providerHttpStatus=200)
                    receipt["probes"].insert(receipt["probes"].index(final), earlier)
                    check = next(c for c in receipt["checks"] if c["id"] == "workload:visible-answer")
                    check["sample"] = copy.deepcopy(final["sample"])
                    original = qualification.observed_qualification_digest(run)
                    (earlier, final)[stage]["sample"].update(copy.deepcopy(changes))
                    check["sample"] = copy.deepcopy(final["sample"])
                    self.assertEqual(expected, qualification.readiness_terminal_evidence(run))
                    if not expected and "physicalRequestIds" not in changes:
                        self.assertNotEqual(original, qualification.observed_qualification_digest(run))

    def test_full_schema_readiness_requires_three_matching_fresh_probes(self):
        digest = "a" * 64
        mode = "NATIVE_JSON_SAFE_V1"
        reports = copy.deepcopy(self.three)
        run = reports[1]["runs"][0]
        run["local"] = False
        readiness = run["readiness"]
        readiness["requiredCheckIds"].append("json:" + digest)
        readiness["checks"].append(dict(id="json:" + digest, status="PASSED"))
        readiness["schemaModes"] = {digest: mode}
        self.assertFalse(qualification.readiness_terminal_evidence(run))
        for index in range(3):
            probe_id = f"readiness-json-{digest[:12]}-{mode.lower()}-{index}"
            probe = copy.deepcopy(readiness["probes"][0])
            probe.update(id=probe_id, schemaDigest=digest, structuredOutputMode=mode)
            probe["sample"].update(
                testId=probe_id, attemptId=probe_id + "-attempt",
                physicalRequestIds=[probe_id + "-physical"],
                adapterRequestSettings=dict(
                    responseSchemaDigest=digest, responseFormatMode="JSON_SCHEMA_STRICT",
                    responseSchemaContract="CHAT_COMPLETIONS", responseFormatDigest="b" * 64))
            readiness["probes"].append(probe)
            self.assertEqual(index == 2, qualification.readiness_terminal_evidence(run))
        for field, value in (("responseSchemaDigest", "c" * 64),
                             ("responseFormatDigest", "c" * 64),
                             ("responseFormatMode", "JSON_OBJECT"),
                             ("responseSchemaContract", "OPENAI_RESPONSES")):
            with self.subTest(field=field):
                changed = copy.deepcopy(run)
                changed["readiness"]["probes"][-1]["sample"]["adapterRequestSettings"][field] = value
                self.assertFalse(qualification.readiness_terminal_evidence(changed))
        # A fresh successful selected sequence cannot hide another receipt
        # for the same stage, even when that receipt is failed or mismatched.
        for changes in ({"passed": False}, {"passed": False, "state": "RUNNING"},
                        {"schemaDigest": "c" * 64}):
            with self.subTest(duplicate=changes):
                changed = copy.deepcopy(run)
                duplicate = copy.deepcopy(changed["readiness"]["probes"][-1])
                duplicate.update(changes)
                duplicate["sample"].update(attemptId="other-attempt",
                                           physicalRequestIds=["other-physical"])
                if not duplicate["passed"]:
                    duplicate["sample"]["outcome"] = "FAILED"
                changed["readiness"]["probes"].append(duplicate)
                self.assertFalse(qualification.readiness_terminal_evidence(changed))
        changed = copy.deepcopy(run)
        probes = changed["readiness"]["probes"]
        probes[-3], probes[-2] = probes[-2], probes[-3]
        self.assertFalse(qualification.readiness_terminal_evidence(changed))
        changed = copy.deepcopy(run)
        changed["readiness"]["probes"][-1] = copy.deepcopy(changed["readiness"]["probes"][-2])
        self.assertFalse(qualification.readiness_terminal_evidence(changed))
        run["local"] = True
        for probe in readiness["probes"][-3:]:
            probe["compatibilityKey"] = "loaded-configuration"
        self.assertTrue(qualification.readiness_terminal_evidence(run))
        readiness["probes"][-1]["compatibilityKey"] = "different-configuration"
        self.assertFalse(qualification.readiness_terminal_evidence(run))

    def test_terminal_flag_and_allocated_identity_cannot_replace_dispatch(self):
        for field, value in (("requestDispatched", False), ("requestDispatched", None),
                             ("requestAdmitted", False)):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(self.three)
                sample = next(s for s in changed[1]["runs"][0]["samples"]
                              if s["workload"] == "github_engineering_fixture_v1")
                sample[field] = value
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                checks = result["runs"]["n"]["checks"]
                self.assertIsNone(checks["terminalEvidence"])
                self.assertIsNone(checks["engineeringDelivered"])
                self.assertIsNone(checks["visibleBudgetFailures"])
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_malformed_optional_dispatch_flags_cannot_qualify(self):
        for field in ("requestAdmitted", "dispositionOnly"):
            for value in (0, 1, "false", "true", [], {}, -1):
                with self.subTest(field=field, value=value):
                    changed = copy.deepcopy(self.three)
                    sample = next(s for s in changed[1]["runs"][0]["samples"]
                                  if s["workload"] == "github_engineering_fixture_v1")
                    sample[field] = value
                    self.assertFalse(qualification.terminal_dispatch_evidence(sample))
                    result = self.qualify(changed)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    checks = result["runs"]["n"]["checks"]
                    self.assertIsNone(checks["terminalEvidence"])
                    self.assertIsNone(checks["engineeringDelivered"])
                    self.assertIsNone(checks["visibleBudgetFailures"])
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_zero_budget_failures_requires_terminal_dispatch_for_entire_population(self):
        for field, value in (("requestDispatched", False), ("terminalReceived", False),
                             ("dispositionOnly", True)):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(self.three)
                sample = next(s for s in changed[1]["runs"][0]["samples"] if s["warmup"])
                sample.update(outcome="FAILED")
                sample[field] = value
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["n"]["checks"]["visibleBudgetFailures"])
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_zero_budget_failure_target_cannot_hide_exhaustion_or_truncated_evidence(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for fields in (
                {"failure": {"code": "OTHER"}, "failureCategory": "OUTPUT_BUDGET_EXHAUSTED"},
                {"failure": {"code": None}, "failureCategory": "OUTPUT_BUDGET_EXHAUSTED"},
                {"failure": {"code": "OUTPUT_BUDGET_EXHAUSTED"}, "failureCategory": "OTHER"},
                {"failure": {"code": "OUTPUT_BUDGET_EXHAUSTED"}, "failureCategory": "OUTPUT_BUDGET_EXHAUSTED"}):
            with self.subTest(fields=fields):
                reports = copy.deepcopy(self.three)
                report = reports[1]
                sample = next(s for s in report["runs"][0]["samples"] if s["warmup"])
                sample.update(fields)
                sample["outcome"] = "FAILED"
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["visibleBudgetFailures"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
                report["perRunMetrics"][0]["acceptanceTargets"]["visibleBudgetFailures"] = 1
                result = self.qualify(reports)
                self.assertIs(result["runs"]["n"]["checks"]["visibleBudgetFailures"], False)
                self.assertEqual("MISSED", result["benchmarkTargetStatus"])
        for fields in ({"answerTruncated": True}, {"answerTruncated": 0},
                       {"failure": []}, {"failure": {"code": 1}}, {"failureCategory": 1},
                       {"outcome": "SKIPPED"}):
            with self.subTest(fields=fields):
                reports = copy.deepcopy(self.three)
                sample = next(s for s in reports[1]["runs"][0]["samples"] if s["warmup"])
                sample.update(fields)
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["visibleBudgetFailures"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
        reports = copy.deepcopy(self.three)
        sample = next(s for s in reports[1]["runs"][0]["samples"] if s["warmup"])
        sample["answerTruncated"] = False
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_blank_finish_and_malformed_failure_codes_withhold_cutoff_qualification(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        invalid = []
        for value in ("", " ", "\t\n", "\u00a0"):
            invalid.extend((
                {"finishReason": value},
                {"rounds": [{"finishReason": value}]},
                {"assistedOutcome": {"repair": {"finishReason": value}}},
                {"failure": {"code": value}},
                {"failureCategory": value},
            ))
        for value in (" OUTPUT_BUDGET_EXHAUSTED", "OUTPUT_BUDGET_EXHAUSTED ", " OTHER "):
            invalid.extend(({"failure": {"code": value}}, {"failureCategory": value}))
        for patch in invalid:
            with self.subTest(patch=patch):
                reports = copy.deepcopy(self.three)
                run = reports[1]["runs"][0]
                warmup = next(s for s in run["samples"] if s["warmup"])
                warmup.update(patch)
                self.assertIsNone(qualification.output_cutoff_observation(warmup))
                self.assertIsNone(qualification.visible_budget_failure_count([warmup]))
                self.assertIsNone(self.qualify(reports)["runs"]["n"]["checks"]["visibleBudgetFailures"])
                self.assertFalse(qualification.readiness_probe_pass_consistent(warmup))
                speed = run["samples"][-1]
                speed.update(patch)
                self.assertFalse(qualification.qualified_speed_evidence(speed))
        for reason, expected in ((None, False), ("stop", False), (" response.completed ", False),
                                 ("length", True), (" MAX_TOKENS ", True)):
            self.assertIs(expected, qualification.output_cutoff_observation({"finishReason": reason}))
        self.assertIs(True, qualification.output_cutoff_observation({
            "finishReason": "", "rounds": [{"finishReason": "length"}]}))

    def test_retained_cutoff_reasons_disqualify_speed_and_repeat_timing_without_regrading(self):
        for fields, expected in (
                ({"finishReason": "length"}, True),
                ({"finishReason": " MAX_TOKENS "}, True),
                ({"finishReason": "stop", "rounds": [{"finishReason": "output_limit"},
                                                       {"finishReason": "stop"}]}, True),
                ({"failure": {"code": "OUTPUT_BUDGET_EXHAUSTED"}, "finishReason": "length",
                  "rounds": [{"finishReason": "length"}]}, True),
                ({"rounds": [None, {"finishReason": "length"}]}, True),
                ({"answerTruncated": True}, None),
                ({"finishReason": False}, None),
                ({"rounds": False}, None),
                ({"rounds": [{"finishReason": 3}]}, None),
                ({"finishReason": "stop", "rounds": [{"finishReason": "stop"}]}, False)):
            with self.subTest(fields=fields):
                run = copy.deepcopy(self.three[1]["runs"][0])
                speed = next(s for s in run["samples"] if s["category"] == "speed" and not s.get("warmup"))
                speed.update(endToEndDurationMs=150, **fields)
                original = copy.deepcopy(speed)
                self.assertIs(expected, qualification.output_cutoff_observation(speed))
                self.assertEqual(None if expected is None else int(expected),
                                 qualification.visible_budget_failure_count([speed]))
                self.assertIs(expected is False, qualification.qualified_speed_evidence(speed))
                if qualification.execution_receipt_shape_valid(speed):
                    observed = qualification.repeat_observation(run)
                    self.assertIsNotNone(observed)
                    self.assertEqual(150 if expected is False else None,
                                     observed["caseTimings"][speed["testId"]]["endToEndDurationMs"])
                self.assertEqual(original, speed)

    def test_completed_export_cannot_hide_retained_round_cutoff(self):
        reports = copy.deepcopy(self.three)
        run = reports[1]["runs"][0]
        speed = next(s for s in run["samples"] if s["category"] == "speed" and not s.get("warmup"))
        speed["finishReason"] = "stop"
        speed["rounds"] = [{"finishReason": "length"}, {"finishReason": "stop"}]
        self.assertEqual(1, qualification.visible_budget_failure_count(run["samples"]))
        result = self.qualify(reports)
        self.assertNotEqual("MET", result["benchmarkTargetStatus"])
        self.assertIsNone(result["runs"]["n"]["checks"]["visibleBudgetFailures"])
        changed = copy.deepcopy(reports[1])
        changed_speed = next(s for s in changed["runs"][0]["samples"] if s["testId"] == speed["testId"])
        changed_speed["rounds"][0]["finishReason"] = "stop"
        self.assertNotEqual(qualification.observed_qualification_digest(run),
                            qualification.observed_qualification_digest(changed["runs"][0]))

    def test_summary_cannot_replace_workload_or_validator_binding(self):
        for field in ("workload", "validatorVersion"):
            for owner in ("samples", "caseManifest"):
                for value in (None, "", "unrelated", 5):
                    with self.subTest(field=field, owner=owner, value=value):
                        changed = copy.deepcopy(self.three)
                        changed[1]["runs"][0][owner][0][field] = value
                        result = self.qualify(changed)
                        self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                        self.assertIsNone(result["runs"]["n"]["checks"]["evidence"])
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_sample_requires_matching_fixture_content_identity(self):
        for owner, field in (("caseManifest", "contentHash"), ("samples", "fixtureContentHash")):
            for value in (None, "", " ", True, 123, "g" * 64, "a" * 63, "f" * 64):
                with self.subTest(owner=owner, value=value):
                    changed = copy.deepcopy(self.three)
                    changed[1]["runs"][0][owner][0][field] = value
                    result = self.qualify(changed)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertIsNone(result["runs"]["n"]["checks"]["evidence"])
        changed = copy.deepcopy(self.three)
        run = changed[1]["runs"][0]
        run["caseManifest"][0].pop("contentHash")
        run["samples"][0].pop("fixtureContentHash")
        self.assertEqual("INCOMPLETE", self.qualify(changed)["benchmarkTargetStatus"])
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_completed_export_cannot_change_sample_fixture_identity(self):
        changed = copy.deepcopy(self.three[1])
        changed["runs"][0]["samples"][0]["fixtureContentHash"] = "f" * 64
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(self.three + [changed])

    def test_engineering_targets_require_sample_evidence(self):
        changes = (
            ("engineeringDelivered", "validation", "factualCorrect", False),
            ("engineeringDelivered", "toolAssessment", "workflowCompleted", False),
            ("firstPassTools", "toolAssessment", "firstPassWorkflowCompleted", False),
            ("relevantSuccessfulCalls", "fixtureCallReceipts", "relevantProgress", False),
            ("relevantSuccessfulCalls", "fixtureCallReceipts", "ordinal", 2),
            ("relevantSuccessfulCalls", "fixtureCallReceipts", "schemaValid", None),
        )
        for target, group, field, value in changes:
            with self.subTest(target=target, field=field):
                changed = copy.deepcopy(self.three)
                sample = next(sample for sample in changed[1]["runs"][0]["samples"]
                              if sample["workload"] == "github_engineering_fixture_v1")
                receipt = sample[group][0] if group == "fixtureCallReceipts" else sample[group]
                receipt[field] = value
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["n"]["checks"][target])

    def test_engineering_delivery_requires_possible_typed_call_totals(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for attempted, successful in (
                (0, 0), (1, 2), (-1, 0), (1, -1), (True, 1), (1, True),
                (1.0, 1), (1, 1.0), (None, 1), (1, None), (2147483648, 1),
                ([], 1), (1, {})):
            with self.subTest(attempted=attempted, successful=successful):
                reports = copy.deepcopy(self.three)
                sample = next(s for s in reports[1]["runs"][0]["samples"]
                              if s["workload"] == "github_engineering_fixture_v1")
                sample["toolAssessment"].update(attemptedCalls=attempted, successfulCalls=successful)
                self.assertIsNone(qualification.terminal_workflow_delivery(sample))
                checks = self.qualify(reports)["runs"]["n"]["checks"]
                self.assertIsNone(checks["engineeringDelivered"])
                self.assertIsNone(checks["firstPassTools"])
                # Strict grading is independent of incomplete delivery evidence.
                self.assertIs(checks["engineeringStrict"], True)
        sample = copy.deepcopy(next(s for s in self.three[1]["runs"][0]["samples"]
                                    if s["workload"] == "github_engineering_fixture_v1"))
        sample["toolAssessment"].update(attemptedCalls=1, successfulCalls=0)
        self.assertIs(qualification.terminal_workflow_delivery(sample), True)
        sample["toolAssessment"].update(attemptedCalls=0, workflowCompleted=False,
                                        firstPassWorkflowCompleted=False)
        self.assertIs(qualification.terminal_workflow_delivery(sample), False)
        sample["toolAssessment"]["successfulCalls"] = 1
        self.assertIsNone(qualification.terminal_workflow_delivery(sample))

    def test_first_pass_call_counters_bind_completed_workflow(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for attempted, successful in (
                (0, 0), (1, 2), (-1, 0), (1, -1), (True, 1), (1, True),
                (1.0, 1), (1, 1.0), (None, 1), (1, None), (2147483648, 1),
                ([], 1), (1, {})):
            with self.subTest(attempted=attempted, successful=successful):
                reports = copy.deepcopy(self.three)
                sample = next(s for s in reports[1]["runs"][0]["samples"] if s["testId"] == "tool0")
                sample["toolAssessment"].update(attemptedCalls=attempted, successfulCalls=successful)
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["firstPassTools"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
        reports = copy.deepcopy(self.three)
        sample = next(s for s in reports[1]["runs"][0]["samples"] if s["testId"] == "tool0")
        # An expected-error workflow can complete without a successful call.
        sample["toolAssessment"].update(attemptedCalls=1, successfulCalls=0)
        self.assertIs(self.qualify(reports)["runs"]["n"]["checks"]["firstPassTools"], True)
        sample["toolAssessment"].update(attemptedCalls=0, workflowCompleted=False, firstPassWorkflowCompleted=False)
        reports[1]["perRunMetrics"][0]["acceptanceTargets"]["firstPassTools"].update(count=15, met=False)
        self.assertIs(self.qualify(reports)["runs"]["n"]["checks"]["firstPassTools"], False)

    def test_first_pass_requires_consistent_terminal_workflow_evidence(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for group, field, value in (
                ("toolAssessment", "workflowCompleted", False),
                ("toolAssessment", "workflowCompleted", None),
                ("toolAssessment", "workflowCompleted", 1),
                ("toolAssessment", "firstPassWorkflowCompleted", 1),
                (None, "requestDispatched", False),
                (None, "requestAdmitted", False),
                (None, "terminalReceived", False),
                (None, "dispositionOnly", True),
                (None, "outcome", "SKIPPED")):
            with self.subTest(group=group, field=field, value=value):
                reports = copy.deepcopy(self.three)
                sample = next(s for s in reports[1]["runs"][0]["samples"] if s["testId"] == "tool0")
                (sample[group] if group else sample)[field] = value
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["firstPassTools"])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
        for completed in (True, False):
            reports = copy.deepcopy(self.three)
            sample = next(s for s in reports[1]["runs"][0]["samples"] if s["testId"] == "tool0")
            sample["toolAssessment"].update(firstPassWorkflowCompleted=False, workflowCompleted=completed)
            reports[1]["perRunMetrics"][0]["acceptanceTargets"]["firstPassTools"].update(count=15, met=False)
            result = self.qualify(reports)
            self.assertIs(result["runs"]["n"]["checks"]["firstPassTools"], False)
            self.assertEqual("MISSED", result["benchmarkTargetStatus"])

    def test_recovered_workflow_cannot_claim_first_pass_or_incomplete_delivery(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for completed, first, recovered in (
                (True, True, True), (False, False, True), (False, True, False),
                (True, True, 1), (True, True, "true"), (True, True, [])):
            with self.subTest(completed=completed, first=first, recovered=recovered):
                reports = copy.deepcopy(self.three)
                sample = next(s for s in reports[1]["runs"][0]["samples"]
                              if s["workload"] == "github_engineering_fixture_v1")
                sample["toolAssessment"].update(workflowCompleted=completed,
                                                firstPassWorkflowCompleted=first,
                                                recoveredWorkflowCompleted=recovered)
                self.assertIsNone(qualification.terminal_workflow_delivery(sample))
                self.assertIsNone(qualification.first_pass_workflow_evidence(sample))
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"]["engineeringDelivered"])
                self.assertIsNone(result["runs"]["n"]["checks"]["firstPassTools"])
                self.assertIs(result["runs"]["n"]["checks"]["engineeringStrict"], True)
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])
        sample = copy.deepcopy(next(s for s in self.three[1]["runs"][0]["samples"]
                                    if s["workload"] == "github_engineering_fixture_v1"))
        for recovered in (None, False):
            sample["toolAssessment"]["recoveredWorkflowCompleted"] = recovered
            self.assertIs(qualification.terminal_workflow_delivery(sample), True)
            self.assertIs(qualification.first_pass_workflow_evidence(sample), True)
        sample["toolAssessment"].update(firstPassWorkflowCompleted=False, recoveredWorkflowCompleted=True)
        self.assertIs(qualification.terminal_workflow_delivery(sample), True)
        self.assertIs(qualification.first_pass_workflow_evidence(sample), False)
        duplicate = copy.deepcopy(self.three[1])
        sample = next(s for s in duplicate["runs"][0]["samples"]
                      if s["workload"] == "github_engineering_fixture_v1")
        sample["toolAssessment"]["recoveredWorkflowCompleted"] = False
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify([*self.three, duplicate])

    def test_original_workflow_delivery_requires_no_retained_cutoff(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for fields in (
                {"finishReason": "length"}, {"finishReason": " "},
                {"answerTruncated": True}, {"failureCategory": "OUTPUT_BUDGET_EXHAUSTED"},
                {"failureCategory": " "}, {"rounds": {}},
                {"rounds": [{"finishReason": "max_tokens"}, {"finishReason": "stop"}]},
                {"rounds": [{"finishReason": " "}]},
                {"assistedOutcome": {"repair": {"finishReason": "output_limit"}}}):
            with self.subTest(fields=fields):
                sample = copy.deepcopy(next(s for s in self.three[1]["runs"][0]["samples"]
                                            if s["workload"] == "github_engineering_fixture_v1"))
                original_outcome = sample["outcome"]
                sample.update(fields)
                self.assertIsNone(qualification.terminal_workflow_delivery(sample))
                self.assertEqual(original_outcome, sample["outcome"])
                sample["toolAssessment"].update(workflowCompleted=False,
                                                firstPassWorkflowCompleted=False,
                                                recoveredWorkflowCompleted=False)
                self.assertIs(qualification.terminal_workflow_delivery(sample), False)
        reports = copy.deepcopy(self.three)
        sample = next(s for s in reports[1]["runs"][0]["samples"]
                      if s["workload"] == "github_engineering_fixture_v1")
        sample["finishReason"] = "length"
        self.assertIs(qualification.first_pass_workflow_evidence(sample), True)
        result = self.qualify(reports)
        self.assertIsNone(result["runs"]["n"]["checks"]["engineeringDelivered"])
        self.assertIsNone(result["runs"]["n"]["checks"]["relevantSuccessfulCalls"])
        self.assertIs(result["runs"]["n"]["checks"]["engineeringStrict"], True)
        self.assertNotEqual("MET", result["benchmarkTargetStatus"])

    def test_original_workflow_delivery_rejects_explicit_final_failure(self):
        for finish in ("blocked", "REFUSAL", " content_filter ", "error", "failed", "incomplete",
                       "canceled", "cancelled", "tool_calls", "function_call", "tool_use", "safety"):
            with self.subTest(finish=finish):
                reports = copy.deepcopy(self.three)
                sample = next(s for s in reports[1]["runs"][0]["samples"]
                              if s["workload"] == "github_engineering_fixture_v1")
                original_outcome = sample["outcome"]
                sample["finishReason"] = finish
                self.assertIsNone(qualification.terminal_workflow_delivery(sample))
                self.assertIs(qualification.first_pass_workflow_evidence(sample), True)
                self.assertEqual(original_outcome, sample["outcome"])
        sample["finishReason"] = "stop"
        sample["rounds"] = [{"finishReason": "tool_calls"}, {"finishReason": "stop"}]
        self.assertIs(qualification.terminal_workflow_delivery(sample), True)

    def test_malformed_workflow_receipts_withhold_qualification_without_crashing(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for field, value, check in (
                ("fixtureCallReceipts", None, "relevantSuccessfulCalls"),
                ("fixtureCallReceipts", {}, "relevantSuccessfulCalls"),
                ("fixtureCallReceipts", "bad", "relevantSuccessfulCalls"),
                ("fixtureCallReceipts", [None], "relevantSuccessfulCalls"),
                ("fixtureCallReceipts", [3], "relevantSuccessfulCalls"),
                ("toolAssessment", "bad", "engineeringDelivered"),
                ("toolAssessment", [], "engineeringDelivered"),
                ("validation", True, "engineeringDelivered"),
                ("validation", [None], "engineeringDelivered")):
            with self.subTest(field=field, value=value):
                reports = copy.deepcopy(self.three)
                sample = next(s for s in reports[1]["runs"][0]["samples"]
                              if s["workload"] == "github_engineering_fixture_v1")
                sample[field] = value
                result = self.qualify(reports)
                self.assertIsNone(result["runs"]["n"]["checks"][check])
                self.assertNotEqual("MET", result["benchmarkTargetStatus"])

    def test_completed_export_binds_complete_call_receipts(self):
        reports = copy.deepcopy(self.three)
        duplicate = copy.deepcopy(reports[1])
        sample = next(s for s in duplicate["runs"][0]["samples"]
                      if s["workload"] == "github_engineering_fixture_v1")
        sample["fixtureCallReceipts"][0]["resultDigest"] = "changed"
        self.assertEqual("MET", self.qualify([*reports, copy.deepcopy(reports[1])])["benchmarkTargetStatus"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify([*reports, duplicate])

    def test_observed_non_progress_can_miss_the_call_relevance_target(self):
        report = self.three[1]
        sample = next(sample for sample in report["runs"][0]["samples"]
                      if sample["workload"] == "github_engineering_fixture_v1")
        call = sample["fixtureCallReceipts"][0]
        sample["fixtureCallReceipts"].append(dict(call, callIdHash="distractor", ordinal=2, relevantProgress=False))
        sample["toolAssessment"].update(attemptedCalls=2, successfulCalls=2)
        report["perRunMetrics"][0]["acceptanceTargets"]["relevantSuccessfulCalls"].update(
            count=7, plannedOrObserved=8, met=False
        )
        self.assertEqual("MISSED", self.qualify(self.three)["benchmarkTargetStatus"])

    def test_dispatched_failures_and_readiness_require_execution_ownership(self):
        for case in ("diagnostic", "warmup", "readiness"):
            for field, value in (("attemptId", None), ("physicalRequestIds", []),
                                 ("physicalRequestIds", [" "])):
                with self.subTest(case=case, field=field, value=value):
                    reports = copy.deepcopy(self.three)
                    if case == "diagnostic":
                        report = reports[0]
                        sample = report["runs"][0]["samples"][-1]
                        report["perRunMetrics"][0]["acceptanceTargets"]["strictSuccess"].update(count=61, met=True)
                    elif case == "warmup":
                        report = reports[1]
                        sample = next(s for s in report["runs"][0]["samples"] if s["warmup"])
                    else:
                        report = reports[1]
                        sample = dict(attemptId="probe-attempt", physicalRequestIds=["probe-physical"],
                                      requestDispatched=True, terminalReceived=True)
                        report["runs"][0]["readiness"]["probes"].append(
                            dict(id="failed-probe", state="TERMINAL", passed=False, sample=sample))
                    sample["outcome"] = "FAILED"
                    self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
                    sample[field] = value
                    result = self.qualify(reports)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertIsNone(result["runs"][report["runs"][0]["id"]]["checks"]["independentExecution"])

    def test_completed_export_cannot_redistribute_timing_or_change_probe_outcome(self):
        reports = copy.deepcopy(self.three)
        run = reports[1]["runs"][0]
        for index, sample in enumerate(run["samples"]):
            sample.update(endToEndDurationMs=100 + index, admissionWaitMs=index)
        self.assertEqual("MET", self.qualify(reports + reports)["benchmarkTargetStatus"])
        for field in ("endToEndDurationMs", "admissionWaitMs"):
            changed = copy.deepcopy(reports[1])
            first, second = changed["runs"][0]["samples"][:2]
            first[field], second[field] = second[field], first[field]
            self.assertEqual("MET", self.qualify([reports[0], changed, reports[2]])["benchmarkTargetStatus"])
            with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
                self.qualify(reports + [changed])
        changed = copy.deepcopy(reports[1])
        changed["runs"][0]["readiness"]["probes"][0]["sample"]["outcome"] = "FAILED"
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])

    def test_completed_export_binds_readiness_qualification_inputs(self):
        reports = copy.deepcopy(self.three)
        changed = copy.deepcopy(reports[1])
        run = changed["runs"][0]
        run["readiness"]["startedAt"] = 0
        # Both snapshots qualify in isolation; their readiness evidence differs.
        self.assertEqual("MET", self.qualify([reports[0], changed, reports[2]])["benchmarkTargetStatus"])
        for history in (reports + [changed], [changed] + reports):
            with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
                self.qualify(history)

        run = reports[1]["runs"][0]
        original = qualification.observed_qualification_digest(run)
        for path, value in (
                (("requiredCheckIds",), ["other"]),
                (("checks", 0, "status"), "FAILED"),
                (("probes", 0, "passed"), False),
                (("probes", 0, "schemaDigest"), "c" * 64),
                (("probes", 0, "compatibilityKey"), "changed-load"),
                (("probes", 0, "sample", "answerTruncated"), True),
                (("probes", 0, "sample", "adapterRequestSettings"), {"responseFormatDigest": "b" * 64})):
            with self.subTest(path=path):
                different = copy.deepcopy(run)
                target = different["readiness"]
                for key in path[:-1]:
                    target = target[key]
                target[path[-1]] = value
                self.assertNotEqual(original, qualification.observed_qualification_digest(different))
        same = copy.deepcopy(run)
        same["readiness"]["probes"][0]["sample"]["storageRef"] = "export-local-reference"
        self.assertEqual(original, qualification.observed_qualification_digest(same))

    def test_completed_export_binds_failed_debt_receipt_inputs(self):
        run = copy.deepcopy(self.three[1]["runs"][0])
        sample = run["readiness"]["probes"][0]["sample"]
        sample["failure"] = dict(code="OUTPUT_LIMIT", owner="request", providerFailureDetails={})
        original = qualification.observed_qualification_digest(run)
        for key, value in (("cleanupReceipt", "not_required"), ("outputTokenSource", "unknown"),
                           ("gatewayJobIdHash", "job"), ("failure", dict(code="OUTPUT_LIMIT", owner="user")),
                           ("failure", dict(code="OUTPUT_LIMIT", owner="request",
                                            providerFailureDetails={"requires_reconciliation": True})),
                           ("failure", dict(code="OUTPUT_LIMIT", owner="request",
                                            providerFailureDetails={"remote_acceptance": "UNKNOWN"}))):
            with self.subTest(key=key):
                changed = copy.deepcopy(run)
                changed["readiness"]["probes"][0]["sample"][key] = value
                self.assertNotEqual(original, qualification.observed_qualification_digest(changed))

    def test_completed_export_binds_successful_debt_receipt_inputs(self):
        run = copy.deepcopy(self.three[1]["runs"][0])
        sample = run["readiness"]["probes"][0]["sample"]
        sample["rounds"] = [dict(round=0, finishReason="stop", estimatedOutput=False)]
        original = qualification.observed_qualification_digest(run)
        for key, value in (("finishReason", "length"), ("estimatedTokens", True),
                           ("outputCharacters", 4), ("toolCalls", 1), ("reconnectAttempts", 1),
                           ("failure", {}), ("assistedOutcome", {}), ("runtimeCleanup", {}),
                           ("runtimeExecutions", [{}])):
            with self.subTest(key=key):
                changed = copy.deepcopy(run)
                changed["readiness"]["probes"][0]["sample"][key] = value
                self.assertNotEqual(original, qualification.observed_qualification_digest(changed))
        for key, value in (("finishReason", "length"), ("estimatedOutput", True)):
            changed = copy.deepcopy(run)
            changed["readiness"]["probes"][0]["sample"]["rounds"][0][key] = value
            self.assertNotEqual(original, qualification.observed_qualification_digest(changed))
        same = copy.deepcopy(run)
        same["readiness"]["probes"][0]["sample"]["rounds"][0]["storageRef"] = "local"
        self.assertEqual(original, qualification.observed_qualification_digest(same))

    def test_completed_export_binds_budget_and_usage_evidence(self):
        reports = copy.deepcopy(self.three)
        run = reports[1]["runs"][0]
        readiness = run["readiness"]
        policy = "benchmark-visible-answer-v2"
        run["outputBudgetPolicy"] = readiness["outputBudgetPolicy"] = policy
        readiness["workloadQualificationPolicy"] = "benchmark-workload-readiness-v5"
        readiness["outputBudgets"] = {"speed": dict(
            policy=policy, category="speed", outputTokens=2640,
            visibleAnswerReserveTokens=880, reasoningReserveTokens=1760,
            ceilingTokens=4096, binding="route-A")}
        probe = next(p for p in readiness["probes"] if p["id"] == "readiness-visible-answer-0")
        check = next(c for c in readiness["checks"] if c["id"] == "workload:visible-answer")
        probe["sample"].update(
            outputBudgetPolicy=policy, requestedOutputTokens=2640,
            effectiveRequestOutputTokens=2640, outputTokens=2500,
            outputTokenConfidence="final_reported", reasoningTokens=1600,
            reasoningTokenConfidence="final_reported",
            rounds=[dict(round=0, terminalReceived=True, outputTokens=2500, outputTokenConfidence="final_reported",
                         reasoningTokens=1600, reasoningTokenConfidence="final_reported")])
        check["sample"] = copy.deepcopy(probe["sample"])
        speed = next(s for s in run["samples"] if s["category"] == "speed" and not s.get("warmup"))
        speed.update(outputBudgetPolicy=policy, requestedOutputTokens=2640)
        requested_only = self.qualify(reports + reports)
        self.assertEqual("INCOMPLETE", requested_only["benchmarkTargetStatus"])
        self.assertIsNone(requested_only["runs"]["n"]["checks"]["visibleEnvelopeEvidence"])
        speed["effectiveRequestOutputTokens"] = 2640
        original = qualification.observed_qualification_digest(run)
        self.assertEqual("MET", self.qualify(reports + reports)["benchmarkTargetStatus"])
        for field, value in (("ceilingTokens", 4000), ("binding", "route-B"),
                             ("reasoningReserveTokens", 1759)):
            with self.subTest(field=field):
                changed = copy.deepcopy(reports[1])
                changed_run = changed["runs"][0]
                changed_run["readiness"]["outputBudgets"]["speed"][field] = value
                self.assertNotEqual(original, qualification.observed_qualification_digest(changed_run))
                self.assertEqual("MET", self.qualify([reports[0], changed, reports[2]])["benchmarkTargetStatus"])
                for history in (reports + [changed], [changed] + reports):
                    with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
                        self.qualify(history)
        changed = copy.deepcopy(reports[1])
        changed_run = changed["runs"][0]
        changed_readiness = changed_run["readiness"]
        sample = next(p["sample"] for p in changed_readiness["probes"] if p["id"] == probe["id"])
        sample["reasoningTokens"] = sample["rounds"][0]["reasoningTokens"] = 1599
        next(c for c in changed_readiness["checks"] if c["id"] == check["id"])["sample"] = copy.deepcopy(sample)
        self.assertEqual("MET", self.qualify([reports[0], changed, reports[2]])["benchmarkTargetStatus"])
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(reports + [changed])
        for path, value in (
                (("outputBudgetPolicy",), "different-policy"),
                (("readiness", "workloadQualificationPolicy"), "different-policy"),
                (("readiness", "outputBudgets", "speed", "sourceProbeId"), "other-attempt")):
            with self.subTest(path=path):
                changed_run = copy.deepcopy(run)
                target = changed_run
                for key in path[:-1]:
                    target = target[key]
                target[path[-1]] = value
                self.assertNotEqual(original, qualification.observed_qualification_digest(changed_run))
        same = copy.deepcopy(run)
        next(p["sample"] for p in same["readiness"]["probes"] if p["id"] == probe["id"])["rounds"][0]["storageRef"] = "local"
        self.assertEqual(original, qualification.observed_qualification_digest(same))

    def test_single_profile_requires_independent_sample_ownership(self):
        for field in ("attemptId", "physicalRequestIds"):
            with self.subTest(field=field):
                changed = copy.deepcopy(self.three)
                samples = changed[1]["runs"][0]["samples"]
                samples[1][field] = copy.deepcopy(samples[0][field])
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["n"]["checks"]["independentExecution"])
        for field, value in (("attemptId", ""), ("attemptId", None), ("physicalRequestIds", []),
                             ("physicalRequestIds", [" "]), ("physicalRequestIds", [None]), ("physicalRequestIds", "x")):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(self.three)
                changed[1]["runs"][0]["samples"][0][field] = value
                self.assertEqual("INCOMPLETE", self.qualify(changed)["benchmarkTargetStatus"])
        changed = copy.deepcopy(self.three)
        sample = changed[1]["runs"][0]["samples"][0]
        sample["physicalRequestIds"] *= 2
        self.assertEqual("MET", self.qualify(changed)["benchmarkTargetStatus"])

    def test_single_profile_rejects_nested_execution_aliases(self):
        for kind in ("logical", "physical-hash", "invocation-hash", "provider-request", "generation", "readiness"):
            with self.subTest(kind=kind):
                changed = copy.deepcopy(self.three)
                first = changed[1]["runs"][0]["samples"][0]
                second = changed[2]["runs"][0]["samples"][0]
                if kind == "logical":
                    first["logicalRequestId"] = second["logicalRequestId"] = "shared-logical"
                elif kind == "physical-hash":
                    hashed = hashlib.sha256(first["physicalRequestIds"][0].encode()).hexdigest()
                    second["rounds"] = [{"reasoningControls": [{"physicalAttemptIdHash": hashed}]}]
                elif kind == "invocation-hash":
                    first["invocationIds"] = ["shared-invocation"]
                    hashed = hashlib.sha256(b"shared-invocation").hexdigest()
                    second["rounds"] = [{"providerTimingObservations": [{"invocationIdHash": hashed}]}]
                elif kind == "provider-request":
                    first["providerRequestIdHash"] = "e" * 64
                    second["rounds"] = [{"providerTimingObservations": [{"requestIdHash": "e" * 64}]}]
                elif kind == "generation":
                    receipt = {"generationIdHash": "f" * 64}
                    first["rounds"] = [{"providerTimingObservations": [receipt]}]
                    second["rounds"] = [{"reasoningControls": [receipt]}]
                else:
                    changed[1]["runs"][0]["readiness"] = {"probes": [{"sample": copy.deepcopy(second)}]}
                result = self.qualify(changed)
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                self.assertIsNone(result["runs"]["n"]["checks"]["independentExecution"])
                self.assertIsNone(result["runs"]["i"]["checks"]["independentExecution"])

    def test_cache_invocation_receipts_cannot_belong_to_multiple_samples(self):
        for source in ("raw", "timing", "reasoning", "cache", "readiness"):
            for phase in ("FINAL", "INTERMEDIATE"):
                with self.subTest(source=source, phase=phase):
                    changed = copy.deepcopy(self.three)
                    first = changed[1]["runs"][0]["samples"][0]
                    second = changed[2]["runs"][0]["samples"][0]
                    invocation = "shared-cache-invocation"
                    digest = hashlib.sha256(invocation.encode()).hexdigest()
                    receipt = dict(invocationIdHash=digest, cachedPromptTokens=5, phase=phase)
                    second["rounds"][0]["cacheObservations"] = [receipt]
                    if source == "raw":
                        first["invocationIds"] = [invocation]
                    elif source == "timing":
                        first["rounds"][0]["providerTimingObservations"] = [dict(invocationIdHash=digest)]
                    elif source == "reasoning":
                        first["rounds"][0]["reasoningControls"] = [dict(invocationIdHash=digest)]
                    elif source == "cache":
                        first["rounds"][0]["cacheObservations"] = [copy.deepcopy(receipt)]
                    else:
                        probe = changed[1]["runs"][0]["readiness"]["probes"][0]["sample"]
                        probe["rounds"] = [dict(cacheObservations=[copy.deepcopy(receipt)])]
                    result = self.qualify(changed)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertIsNone(result["runs"]["n"]["checks"]["independentExecution"])
                    self.assertIsNone(result["runs"]["i"]["checks"]["independentExecution"])

        changed = copy.deepcopy(self.three)
        for index, name in ((1, "native-cache"), (2, "assisted-cache")):
            sample = changed[index]["runs"][0]["samples"][0]
            digest = hashlib.sha256(name.encode()).hexdigest()
            receipt = dict(invocationIdHash=digest, cachedPromptTokens=5, phase="FINAL")
            sample["invocationIds"] = [name]
            sample["rounds"][0]["cacheObservations"] = [receipt, copy.deepcopy(receipt)]
            sample["rounds"][0]["providerTimingObservations"] = [dict(invocationIdHash=digest)]
        self.assertEqual("MET", self.qualify(changed + changed)["benchmarkTargetStatus"])

    def test_cache_invocation_aliases_are_shared_across_matrix_profiles(self):
        reports = self.matrix_exports()
        remote = reports[0]["runs"][0]["samples"][0]
        local = reports[-1]["runs"][0]["samples"][0]
        local["invocationIds"] = ["matrix-invocation"]
        digest = hashlib.sha256(b"matrix-invocation").hexdigest()
        remote["rounds"][0]["cacheObservations"] = [
            dict(invocationIdHash=digest, cachedPromptTokens=1, phase="FINAL")]
        result = qualification.qualify_matrix(reports, self.sha, self.apk, ["remote", "local"])
        self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        self.assertGreater(result["overlappingExecutionIdentities"], 0)

    def test_single_profile_accepts_same_sample_projections_but_not_changed_export(self):
        changed = copy.deepcopy(self.three)
        sample = changed[1]["runs"][0]["samples"][0]
        hashed = hashlib.sha256(sample["physicalRequestIds"][0].encode()).hexdigest()
        sample["rounds"][0].update(reasoningControls=[{"physicalAttemptIdHash": hashed}],
                                   providerTimingObservations=[{"physicalAttemptIdHash": hashed}])
        self.assertEqual("MET", self.qualify(changed + changed)["benchmarkTargetStatus"])
        conflicting = copy.deepcopy(changed[1])
        conflicting["runs"][0]["samples"][0]["logicalRequestId"] = "changed-logical"
        with self.assertRaises(ValueError):
            self.qualify(changed + [conflicting])

    def matrix_exports(self):
        matrix = []
        for uid in ["remote","local"]:
            for mode, policy, suffix in (("DIAGNOSTIC", qualification.NATIVE, "d"), ("STANDARD", qualification.NATIVE, "n"),
                                         ("STANDARD", qualification.ASSISTED, "i")):
                export = self.report(mode, policy, uid + suffix)
                run = export["runs"][0]
                run.update(profileUid=uid, local=uid == "local")
                for sample in run["samples"]:
                    sample["terminalReceived"] = True
                    if uid == "local":
                        sample.pop("rounds")
                        sample.pop("settingsReceipt")
                        sample["runtimeExecutions"] = [dict(nativeEntered=True, nativeReturned=True, physicalAttemptId=sample["attemptId"],
                            engineLoad=dict(artifactDigest="e" * 64, actualBackend="cpu", runtimeRevision="gguf-test"))]
                    else:
                        sample["rounds"] = [dict(reportedModelIds=["test-model"])]
                        sample["settingsReceipt"] = dict(observed=dict(fields=dict(servingProvider="test-route")))
                matrix.append(export)
        return matrix

    def test_native_runtime_context_cannot_pool_driver_or_registry_changes(self):
        reports = self.matrix_exports()
        for export in reports[3:]:
            for sample in export["runs"][0]["samples"]:
                sample["runtimeExecutions"][0]["engineLoad"].update(
                    backendRegistry="registry-v1", driverIdentity="driver-v1")
        def status(items):
            return qualification.qualify_matrix(items, self.sha, self.apk, ["remote", "local"])["benchmarkTargetStatus"]
        self.assertEqual("MET", status(reports))
        self.assertEqual("MET", status(reports + copy.deepcopy(reports)))
        for field in ("backendRegistry", "driverIdentity"):
            for value in ("changed", None, "", " ", False, 1, [], {}):
                with self.subTest(field=field, value=value):
                    changed = copy.deepcopy(reports)
                    changed[-1]["runs"][0]["samples"][0]["runtimeExecutions"][0]["engineLoad"][field] = value
                    self.assertEqual("INCOMPLETE", status(changed))
            # Individually homogeneous runs with different driver/registry
            # contexts must not pool into one matched native/assisted subject.
            changed = copy.deepcopy(reports)
            for sample in changed[-1]["runs"][0]["samples"]:
                sample["runtimeExecutions"][0]["engineLoad"][field] = "changed"
            self.assertEqual("INCOMPLETE", status(changed))
            with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
                qualification.qualify(reports[3:] + [changed[-1]], self.sha, self.apk, "local")
        # Historical optional fields remain representable, without pooling
        # their unknown context into an explicitly observed context.
        self.assertEqual("MET", status(self.matrix_exports()))

    def test_matrix_requires_independent_matched_local_and_remote_execution(self):
        reports = self.matrix_exports()
        def status(items):
            return qualification.qualify_matrix(items, self.sha, self.apk, ["remote", "local"])["benchmarkTargetStatus"]
        self.assertEqual("MET", status(reports + reports))
        self.assertEqual("INCOMPLETE", status(reports[:3]))
        changed = copy.deepcopy(reports)
        for item in changed[3:]:
            item["runs"][0]["fixtureRotationSeed"] = 97
        self.assertEqual("INCOMPLETE", status(changed))
        changed = copy.deepcopy(reports)
        changed[0]["runs"][0]["samples"][0].pop("settingsReceipt")
        self.assertEqual("INCOMPLETE", status(changed))
        changed = copy.deepcopy(reports)
        changed[-1]["runs"][0]["samples"][0]["runtimeExecutions"][0]["nativeReturned"] = False
        self.assertEqual("INCOMPLETE", status(changed))
        original_id = reports[-1]["runs"][0]["samples"][0]["runtimeExecutions"][0]["physicalAttemptId"]
        changed = copy.deepcopy(reports)
        changed[0]["runs"][0]["samples"][0]["rounds"][0]["reasoningControls"] = [
            dict(physicalAttemptIdHash=hashlib.sha256(original_id.encode()).hexdigest())]
        self.assertEqual("INCOMPLETE", status(changed))

    def matrix_extra_cohort(self, profiles):
        extra = []
        for report in self.matrix_exports():
            run = report["runs"][0]
            if run["profileUid"] not in profiles or run["mode"] != "STANDARD":
                continue
            run["id"] += "-extra"
            run["fixtureRotationSeed"] = 97
            report["perRunMetrics"][0]["runId"] = run["id"]
            for probe in run["readiness"]["probes"]:
                sample = probe["sample"]
                sample["attemptId"] += "-extra"
                sample["physicalRequestIds"] = [value + "-extra" for value in sample["physicalRequestIds"]]
            for sample in run["samples"]:
                sample["attemptId"] += "-extra"
                sample["physicalRequestIds"] = [value + "-extra" for value in sample["physicalRequestIds"]]
                for receipt in sample.get("runtimeExecutions", []):
                    receipt["physicalAttemptId"] += "-extra"
            extra.append(report)
        return extra

    def test_matrix_requires_all_shared_matched_fixture_cohorts(self):
        baseline = self.matrix_exports()
        for profiles in (["remote"], ["local"]):
            with self.subTest(profiles=profiles):
                result = qualification.qualify_matrix(
                    baseline + self.matrix_extra_cohort(profiles), self.sha, self.apk, ["remote", "local"])
                self.assertTrue(result["hasSharedMatchedFixtures"])
                self.assertFalse(result["allMatchedFixturesShared"])
                self.assertTrue(all(row["benchmarkTargetStatus"] == "MET" for row in result["profiles"].values()))
                self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])

    def test_matrix_accepts_multiple_fully_shared_fixture_cohorts(self):
        baseline = self.matrix_exports()
        for reports in (baseline, baseline + self.matrix_extra_cohort(["remote", "local"])):
            result = qualification.qualify_matrix(reports, self.sha, self.apk, ["remote", "local"])
            self.assertTrue(result["hasSharedMatchedFixtures"])
            self.assertTrue(result["allMatchedFixturesShared"])
            self.assertEqual("MET", result["benchmarkTargetStatus"])

    def test_matrix_unshared_cohort_preserves_measured_target_failure(self):
        extra = self.matrix_extra_cohort(["remote"])
        report = next(report for report in extra if report["runs"][0]["executionPolicy"] == qualification.ASSISTED)
        report["runs"][0]["samples"][-1].update(outcome="PARTIAL", failureCategory="OUTPUT_BUDGET_EXHAUSTED")
        targets = report["perRunMetrics"][0]["acceptanceTargets"]
        targets["visibleBudgetFailures"] = 1
        targets["strictSuccess"].update(count=24, met=True)
        targets["qualifiedSpeed"].update(count=0, met=False)
        result = qualification.qualify_matrix(
            self.matrix_exports() + extra, self.sha, self.apk, ["remote", "local"])
        self.assertFalse(result["allMatchedFixturesShared"])
        self.assertEqual("MISSED", result["benchmarkTargetStatus"])

    def test_apk_set_hash_matches_android_order(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = [Path(tmp) / str(i) for i in range(3)]
            for i, path in enumerate(paths):
                path.write_bytes(bytes([i]))
            hashes = [hashlib.sha256(p.read_bytes()).hexdigest() for p in paths]
            expected = hashlib.sha256(("installed-apk-set-v1\nbase:" + hashes[0] + "\n" +
                                      "\n".join("split:" + h for h in sorted(hashes[1:]))).encode()).hexdigest()
            self.assertEqual(expected, qualification.apk_set_digest(paths[0], paths[:0:-1]))

    def test_typed_duplicate_call_receipts_cannot_hide_malformed_observations(self):
        reports = copy.deepcopy(self.three)
        sample = next(s for s in reports[2]["runs"][0]["samples"] if "fixtureCallReceipts" in s)
        call = sample["fixtureCallReceipts"][0]
        sample["fixtureCallReceipts"] = [call, dict(reversed(list(call.items())))]
        self.assertEqual((1, 1), qualification.engineering_call_counts(sample))
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
        for field in ("dispatched", "schemaValid", "relevantProgress"):
            for value in (1, 1.0, False, "true", None):
                malformed = dict(call, **{field: value})
                for pair in ([call, malformed], [malformed, call]):
                    with self.subTest(field=field, value=value, pair=pair):
                        sample["fixtureCallReceipts"] = pair
                        self.assertIsNone(qualification.engineering_call_counts(sample))
        sample["fixtureCallReceipts"] = [dict(call, detail={"observed": True}),
                                         dict(call, detail={"observed": 1})]
        self.assertIsNone(qualification.engineering_call_counts(sample))
        self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])
        sample["fixtureCallReceipts"] = [call, dict(call, ordinal=2)]
        self.assertIsNone(qualification.engineering_call_counts(sample))
        sample["fixtureCallReceipts"] = [call, dict(call, callIdHash="other", ordinal=2,
                                                    relevantProgress=False)]
        sample["toolAssessment"].update(attemptedCalls=2, successfulCalls=2)
        self.assertEqual((1, 2), qualification.engineering_call_counts(sample))

    def test_completed_summary_comparison_preserves_json_types(self):
        original = self.three[2]
        duplicate = copy.deepcopy(original)
        targets = duplicate["perRunMetrics"][0]["acceptanceTargets"]
        targets["strictSuccess"] = dict(reversed(list(targets["strictSuccess"].items())))
        self.assertEqual("MET", self.qualify(self.three + [duplicate])["benchmarkTargetStatus"])
        targets["strictSuccess"]["minimumPercent"] = 95.0
        with self.assertRaisesRegex(ValueError, "Conflicting completed observations"):
            self.qualify(self.three + [duplicate])

    def test_targeted_run_scope_rejects_type_aliases_and_invalid_identities(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for field, values in (
            ("suiteVersion", (17.0, True, None, "17", [])),
            ("finished", (1, "true", None, [])),
            ("mode", (None, [])),
            ("executionPolicy", (None, {})),
            ("id", ("", " ", None, 1, [], {})),
        ):
            for value in values:
                with self.subTest(field=field, value=value):
                    reports = copy.deepcopy(self.three)
                    reports[2]["runs"][0][field] = value
                    with self.assertRaisesRegex(ValueError, "Malformed"):
                        self.qualify(reports)
        for value in ("", " ", None, 1, [], {}):
            with self.subTest(metrics_identity=value):
                reports = copy.deepcopy(self.three)
                reports[2]["perRunMetrics"][0]["runId"] = value
                with self.assertRaisesRegex(ValueError, "Malformed benchmark metrics"):
                    self.qualify(reports)
        for change in (dict(suiteVersion=18), dict(finished=False),
                       dict(setupMode="QUICK_RETEST"), dict(targetedRetestOfRunId="old"),
                       dict(profileUid="other", suiteVersion=None), dict(mode="SPEED")):
            with self.subTest(excluded=change):
                reports = copy.deepcopy(self.three)
                reports[2]["runs"][0].update(change)
                self.assertEqual("INCOMPLETE", self.qualify(reports)["benchmarkTargetStatus"])

    def test_completed_run_disposition_cannot_coerce_invalid_values(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for field, values in (
            ("canceled", (True, 0, 0.0, None, "", [], {}, "false")),
            ("resumedFromCheckpoint", (True, 0, 0.0, None, "", [], {}, "false")),
            ("stoppedReason", ("", " ", False, 0, [], {}, "stopped")),
        ):
            for value in values:
                with self.subTest(field=field, value=value):
                    reports = copy.deepcopy(self.three)
                    reports[2]["runs"][0][field] = value
                    result = self.qualify(reports)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertIsNone(result["runs"]["i"]["checks"]["evidence"])
        for value in ("", " ", False, 0, 0.0, [], {}):
            with self.subTest(retest=value):
                reports = copy.deepcopy(self.three)
                reports[2]["runs"][0]["targetedRetestOfRunId"] = value
                with self.assertRaisesRegex(ValueError, "Malformed targeted retest"):
                    self.qualify(reports)
        reports = copy.deepcopy(self.three)
        reports[2]["runs"][0].update(canceled=False, resumedFromCheckpoint=False,
                                      stoppedReason=None, targetedRetestOfRunId=None)
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_release_target_percent_must_be_typed_integer(self):
        self.assertEqual("MET", self.qualify(self.three)["benchmarkTargetStatus"])
        for field, minimum in (("strictSuccess", 95), ("engineeringStrict", 100),
                               ("firstPassTools", 95), ("qualifiedSpeed", 100)):
            for value in (float(minimum), str(minimum), True, None, [], {}):
                with self.subTest(field=field, value=value):
                    reports = copy.deepcopy(self.three)
                    reports[2]["perRunMetrics"][0]["acceptanceTargets"][field]["minimumPercent"] = value
                    result = self.qualify(reports)
                    self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
                    self.assertIsNone(result["runs"]["i"]["checks"][field])

    def test_call_rounds_follow_ordinal(self):
        first = dict(callIdHash="first", ordinal=1, round=0, disposition="EXECUTED_SUCCESS",
                     dispatched=True, schemaValid=True, relevantProgress=True)
        second = dict(first, callIdHash="second", ordinal=2, round=2)
        sample = dict(toolAssessment=dict(attemptedCalls=2, successfulCalls=2))
        for calls in ([first, second], [second, first], [first, dict(first), second],
                      [first, dict(second, round=0)], [first, dict(second, round=2**31 - 1)]):
            with self.subTest(calls=calls):
                sample["fixtureCallReceipts"] = calls
                self.assertEqual((2, 2), qualification.engineering_call_counts(sample))
        for calls in ([dict(first, round=3), second], [second, dict(first, round=3)],
                      [first, dict(second, round=2**31)], [first, dict(second, ordinal=2**31)],
                      [first, dict(second, round=True)], [first, dict(second, round=-1)]):
            with self.subTest(calls=calls):
                sample["fixtureCallReceipts"] = calls
                self.assertIsNone(qualification.engineering_call_counts(sample))
        reports = copy.deepcopy(self.three)
        sample = next(s for s in reports[2]["runs"][0]["samples"] if "fixtureCallReceipts" in s)
        sample["fixtureCallReceipts"] = [dict(first, round=3), second]
        sample["toolAssessment"].update(attemptedCalls=2, successfulCalls=2)
        self.assertNotEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])

    def test_engineering_relevance_requires_settled_call_dispositions(self):
        success = dict(callIdHash="first", ordinal=1, round=0, disposition="EXECUTED_SUCCESS",
                       dispatched=True, schemaValid=True, relevantProgress=True)
        sample = dict(toolAssessment=dict(attemptedCalls=2, successfulCalls=1))
        for disposition, dispatched in (("EXECUTED_EXPECTED_ERROR", True), ("EXECUTED_ERROR", True),
                                         ("REJECTED_BUDGET", False), ("REJECTED_BEFORE_DISPATCH", False)):
            other = dict(callIdHash="second", ordinal=2, round=1, disposition=disposition, dispatched=dispatched)
            sample["fixtureCallReceipts"] = [success, other]
            self.assertEqual((1, 1), qualification.engineering_call_counts(sample))
            for invalid in (not dispatched, int(dispatched), None, "true", [], {}):
                with self.subTest(disposition=disposition, invalid=invalid):
                    sample["fixtureCallReceipts"] = [success, dict(other, dispatched=invalid)]
                    self.assertIsNone(qualification.engineering_call_counts(sample))
        for disposition in ("REQUESTED", "RESULT_OBSERVED_DISPATCH_UNCONFIRMED", "UNKNOWN", "", None, True, 1, [], {}):
            with self.subTest(disposition=disposition):
                sample["fixtureCallReceipts"] = [success, dict(callIdHash="second", ordinal=2, round=1,
                    disposition=disposition, dispatched=True)]
                self.assertIsNone(qualification.engineering_call_counts(sample))
        sample["fixtureCallReceipts"] = [success, dict(success, callIdHash="second", ordinal=2)]
        sample["toolAssessment"]["successfulCalls"] = 2
        self.assertEqual((2, 2), qualification.engineering_call_counts(sample))
        sample["fixtureCallReceipts"][1]["dispatched"] = 1
        self.assertIsNone(qualification.engineering_call_counts(sample))

    def test_unsettled_nonsuccessful_call_withholds_release_relevance(self):
        reports = copy.deepcopy(self.three)
        self.assertEqual("MET", self.qualify(reports)["benchmarkTargetStatus"])
        run = next(export["runs"][0] for export in reports if export["runs"][0]["mode"] == "STANDARD")
        sample = next(s for s in run["samples"] if s.get("workload") == "github_engineering_fixture_v1")
        sample["toolAssessment"]["attemptedCalls"] += 1
        sample["fixtureCallReceipts"].append(dict(callIdHash="extra", ordinal=2, round=1,
                                                  disposition="EXECUTED_ERROR", dispatched=True))
        # A known unsuccessful call does not alter successful-call relevance.
        self.assertTrue(self.qualify(reports)["runs"][run["id"]]["checks"]["relevantSuccessfulCalls"])
        sample["fixtureCallReceipts"][-1]["disposition"] = "RESULT_OBSERVED_DISPATCH_UNCONFIRMED"
        result = self.qualify(reports)
        self.assertEqual("INCOMPLETE", result["benchmarkTargetStatus"])
        self.assertIsNone(result["runs"][run["id"]]["checks"]["relevantSuccessfulCalls"])

    def test_retained_assisted_repair_cutoffs_withhold_zero_budget_target(self):
        for reason in ("length", " MAX_TOKENS ", "output_limit", "stop", None, False, []):
            with self.subTest(reason=reason):
                reports = copy.deepcopy(self.three)
                report = reports[2]
                sample = next(s for s in report["runs"][0]["samples"] if s.get("warmup"))
                sample["finishReason"] = "stop"
                sample["assistedOutcome"] = dict(deliveredAnswerMatches=False, correctedFormat=False,
                    taskValidationPassed=False, repair=dict(kind="FORMAT", outcome="FAILED",
                    requestDispatched=True, terminalReceived=True, finishReason=reason))
                expected = (True if isinstance(reason, str) and reason.strip().lower() in
                            ("length", "max_tokens", "output_limit") else
                            False if reason in ("stop", None) else None)
                original = copy.deepcopy(sample)
                self.assertIs(expected, qualification.output_cutoff_observation(sample))
                result = self.qualify(reports)
                self.assertIs(result["runs"]["i"]["checks"]["visibleBudgetFailures"],
                              True if expected is False else None)
                if expected is True:
                    report["perRunMetrics"][0]["acceptanceTargets"]["visibleBudgetFailures"] = 1
                    self.assertEqual("MISSED", self.qualify(reports)["benchmarkTargetStatus"])
                    sample["rounds"][0]["finishReason"] = "length"
                    self.assertEqual(1, qualification.visible_budget_failure_count([sample]))
                    sample["rounds"][0].pop("finishReason")
                self.assertEqual(original, sample)
        for repair in (False, 0, [], "malformed"):
            self.assertIsNone(qualification.output_cutoff_observation({"assistedOutcome": {"repair": repair}}))

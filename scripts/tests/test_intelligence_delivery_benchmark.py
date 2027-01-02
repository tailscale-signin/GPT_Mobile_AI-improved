import unittest
from scripts.benchmark_intelligence_delivery import summarize, summarize_instant_replay


class DeliveryBenchmarkTest(unittest.TestCase):
    def trial(self, run, mode, revision="a", **extra):
        return {"run_id": run, "mode": mode, "case_id": "case", "source_revision": revision,
                "provider_route": "route", "prompt_digest": "digest",
                "receipt": {"generationCompleted": True, "verificationStatus": "UNRESOLVED"}, **extra}

    def test_separates_revisions_and_preserves_unknowns(self):
        groups = summarize([self.trial("1", "INSTANT"), self.trial("2", "PRO", "b")])
        self.assertEqual(len(groups), 2)
        result = groups[0]["modes"]["INSTANT"]
        self.assertEqual(result["first_answer_ms"]["observed"], 0)
        self.assertIsNone(result["first_answer_ms"]["median"])
        self.assertEqual(result["model_check_only"], 0)
        self.assertIn("PRO", groups[0]["missing_modes"])

    def test_independent_rubric_distinguishes_missing_checks_from_failures_and_model_review(self):
        plan = {"id": "frozen-v1", "expected": {
            "research_depth": ["source", "conflict"],
            "overall": ["task"],
        }}
        def grade(run, checks):
            return {"run_id": run, "rubric_id": "frozen-v1", "source": "independent_review", "checks": checks}
        rows = [
            self.trial("a", "PRO", rubric_plan=plan, rubric_observation=grade(
                "a", {"research_depth": {"source": True, "conflict": False}, "overall": {"task": True}})),
            self.trial("b", "PRO", rubric_plan=plan, receipt={
                "generationCompleted": True, "verificationStatus": "MODEL_CHECK_ONLY"}),
            self.trial("c", "PRO"),
        ]
        result = summarize(rows)[0]["modes"]["PRO"]
        rubric = result["independent_rubric"]
        self.assertEqual(rubric["planned_runs"], 2)
        self.assertEqual(rubric["unplanned_runs"], 1)
        self.assertEqual(rubric["dimensions"]["research_depth"], {
            "expected": 4, "observed": 2, "passed": 1, "failed": 1, "unmeasured": 2,
            "observed_pass_percent": 50, "pass_percent_of_expected": 25,
            "measurement_coverage_percent": 50,
        })
        self.assertEqual(rubric["dimensions"]["overall"]["passed"], 1)
        self.assertEqual(result["model_check_only"], 1)
        self.assertNotIn("token_efficiency", rubric["dimensions"])
        missing = summarize([self.trial("missing", "ULTRA", rubric_plan=plan)])[0]["modes"]["ULTRA"]["independent_rubric"]
        self.assertIsNone(missing["dimensions"]["overall"]["observed_pass_percent"])
        self.assertEqual(missing["dimensions"]["overall"]["unmeasured"], 1)

    def test_rubric_rejects_mixed_plans_and_unbound_or_unplanned_grades(self):
        plan = {"id": "v1", "expected": {"overall": ["task"]}}
        grade = {"run_id": "a", "rubric_id": "v1", "source": "independent_review",
                 "checks": {"overall": {"task": True}}}
        for wrong in (
            {**grade, "run_id": "other"},
            {**grade, "rubric_id": "other"},
            {**grade, "source": "model_check"},
            {**grade, "checks": {"overall": {"extra": True}}},
            {**grade, "checks": {"overall": {"task": 1}}},
        ):
            with self.assertRaises(ValueError):
                summarize([self.trial("a", "ULTRA", rubric_plan=plan, rubric_observation=wrong)])
        with self.assertRaises(ValueError):
            summarize([self.trial("a", "PRO", rubric_observation=grade)])
        with self.assertRaises(ValueError):
            summarize([self.trial("a", "PRO", rubric_plan=plan),
                       self.trial("b", "ULTRA", rubric_plan={"id": "v1", "expected": {"overall": ["different"]}})])

    def test_targets_require_complete_rubric_coverage_and_do_not_average_overall(self):
        plan = {"id": "v1", "expected": {
            "research_depth": ["fact"], "overall": ["answer"], "final_answer_review": ["correction"]}}
        grade = {"run_id": "a", "rubric_id": "v1", "source": "independent_review",
                 "checks": {"research_depth": {"fact": True}, "overall": {"answer": False}}}
        a = self.trial("a", "PRO", rubric_plan=plan, rubric_observation=grade)
        def targets(rows):
            return summarize(rows)[0]["modes"]["PRO"]["acceptance_targets"]
        complete = targets([a])
        self.assertEqual(complete["research_depth"]["status"], "MEETS_TARGET_IN_SAMPLE")
        self.assertEqual(complete["overall"]["status"], "BELOW_TARGET_IN_SAMPLE")
        self.assertEqual(complete["final_answer_review"]["status"], "NOT_MEASURED")
        self.assertEqual(complete["token_efficiency"]["status"], "NOT_MEASURED")
        incomplete = targets([a, self.trial("b", "PRO", rubric_plan=plan)])
        self.assertEqual(incomplete["research_depth"]["status"], "INCOMPLETE_COVERAGE")
        self.assertEqual(incomplete["research_depth"]["percent_of_expected"], 50)
        unplanned = targets([a, self.trial("b", "PRO")])
        self.assertEqual(unplanned["research_depth"]["status"], "INCOMPLETE_COVERAGE")
        self.assertEqual(unplanned["research_depth"]["runs_without_plan"], 1)

    def test_visual_target_requires_expected_inventory_and_exact_qualified_capture(self):
        key = "abcdefgh1234"
        render = "12345678-0000-0000-0000-000000000000"
        events = [f"PREVIEW_{stage} · surface=editorial_hero · preview={key} · attempt=0 · render={render} · run=a"
                  for stage in ("DECODED", "PLACED", "DRAWN", "DRAWN_IN_VIEWPORT")]
        captures = {render: {"preview": key, "pixels": True, "credit": True, "run_id": "a"}}
        def targets(rows):
            return summarize(rows)[0]["modes"]["ULTRA"]["acceptance_targets"]["visual_delivery_verification"]
        complete = self.trial("a", "ULTRA", expected_heroes=[key], photo_ui=events, hero_checks=captures)
        self.assertEqual(targets([complete])["status"], "MEETS_TARGET_IN_SAMPLE")
        self.assertEqual(targets([complete, self.trial("b", "ULTRA")])["status"], "INCOMPLETE_COVERAGE")
        self.assertEqual(targets([{**complete, "hero_checks": {}}])["status"], "BELOW_TARGET_IN_SAMPLE")
        self.assertEqual(targets([self.trial("a", "ULTRA", expected_heroes=[])])["status"], "NOT_MEASURED")

    def test_duplicate_runs_rejected(self):
        with self.assertRaises(ValueError):
            summarize([self.trial("1", "PRO"), self.trial("1", "INSTANT")])

    def test_measured_median(self):
        rows = [self.trial(str(n), "PRO", receipt={"firstAnswerMillis": n}) for n in (10, 20, 30)]
        self.assertEqual(summarize(rows)[0]["modes"]["PRO"]["first_answer_ms"]["median"], 20)

    def test_ultra_uses_paired_token_counts_only(self):
        rows = [self.trial("a", "ULTRA", input_tokens=10, output_tokens=20),
                self.trial("b", "ULTRA", input_tokens=1000)]
        result = summarize(rows)[0]["modes"]["ULTRA"]
        self.assertEqual(result["total_tokens"], {"median": 30, "observed": 1})
        self.assertIsNone(result["heroes"]["qualified_percent"])

    def test_hero_needs_same_render_and_capture(self):
        key = "abcdefgh1234"
        render = "12345678-0000-0000-0000-000000000000"
        events = [f"PREVIEW_{stage} · surface=editorial_hero · preview={key} · attempt=0 · render={render}"
                  for stage in ("DECODED", "PLACED", "DRAWN", "DRAWN_IN_VIEWPORT")]
        checks = {render: {"preview": key, "pixels": True, "credit": True}}

        def report(messages, verified=checks):
            trial = self.trial("x", "ULTRA", expected_heroes=[key], photo_ui=messages, hero_checks=verified)
            return summarize([trial])[0]["modes"]["ULTRA"]["heroes"]

        self.assertEqual(report(events + events)["qualified_percent"], 100)
        self.assertEqual(report(events, {})["in_viewport"], 1)
        self.assertEqual(report(events, {})["qualified"], 0)
        self.assertEqual(report(events[:-1])["in_viewport"], 0)
        for replacement in ("thumbnail", "viewer", "inline"):
            self.assertEqual(report([e.replace("editorial_hero", replacement) for e in events])["decoded"], 0)
        for old, new in (("attempt=0", "attempt=1"), ("12345678-", "87654321-")):
            self.assertEqual(report(events[:-1] + [events[-1].replace(old, new)])["in_viewport"], 0)
        checks[render]["credit"] = False
        self.assertEqual(report(events)["qualified"], 0)

    def test_run_bound_hero_events_cannot_cross_trial_or_mix_with_legacy(self):
        key = "abcdefgh1234"
        render = "12345678-0000-0000-0000-000000000000"
        legacy = [f"PREVIEW_{stage} · surface=editorial_hero · preview={key} · attempt=0 · render={render}"
                  for stage in ("DECODED", "PLACED", "DRAWN", "DRAWN_IN_VIEWPORT")]
        scoped = [event + " · run=run-a" for event in legacy]
        checks = {render: {"preview": key, "pixels": True, "credit": True, "run_id": "run-a"}}

        def report(events, run="run-a", captures=checks):
            trial = self.trial(run, "ULTRA", expected_heroes=[key], photo_ui=events, hero_checks=captures)
            return summarize([trial])[0]["modes"]["ULTRA"]["heroes"]

        self.assertEqual(report(scoped)["qualified"], 1)
        self.assertEqual(report(scoped, run="run-b")["decoded"], 0)
        self.assertEqual(report(legacy[:2] + scoped[2:])["in_viewport"], 0)
        self.assertEqual(report(scoped[:3] + [scoped[-1].replace("run-a", "run-b")])["in_viewport"], 0)
        self.assertEqual(report(scoped, captures={render: {**checks[render], "run_id": "run-b"}})["qualified"], 0)
        unbound = {render: {"preview": key, "pixels": True, "credit": True}}
        self.assertEqual(report(scoped, captures=unbound)["qualified"], 0)
        self.assertEqual(report(legacy, captures=checks)["qualified"], 0)
        self.assertEqual(report(legacy, captures=unbound)["qualified"], 1)

    def test_hero_delivery_gap_counts_do_not_invent_missing_measurements(self):
        keys = ["abcdefgh1234", "abcdefgh1235", "abcdefgh1236", "abcdefgh1237"]
        events, captures = [], {}
        for i, stages in enumerate([
            ("DECODED", "PLACED", "DRAWN", "DRAWN_IN_VIEWPORT"),
            ("DECODED", "PLACED", "DRAWN", "DRAWN_IN_VIEWPORT"),
            ("DECODED",),
        ]):
            render = f"12345678-0000-0000-0000-{i:012d}"
            events.extend(f"PREVIEW_{stage} · surface=editorial_hero · preview={keys[i]} · attempt=0 · render={render} · run=a" for stage in stages)
            if i == 0:
                captures[render] = {"preview": keys[i], "pixels": True, "credit": True, "run_id": "a"}
        trial = self.trial("a", "ULTRA", expected_heroes=keys, photo_ui=events, hero_checks=captures)
        result = summarize([trial, self.trial("b", "ULTRA")])[0]["modes"]["ULTRA"]["heroes"]
        for field in ("missing_decode", "decoded_without_viewport", "viewport_without_qualified_capture", "unmeasured_runs", "qualified"):
            self.assertEqual(result[field], 1, field)
        self.assertEqual(result["qualified_percent"], 25)


    def test_instant_comparison_keeps_controls_separate_and_matches_run(self):
        rows = [
            self.trial("a", "INSTANT", instant_variant="single", input_tokens=100, output_tokens=10,
                       receipt={"firstAnswerMillis": 3000}),
            self.trial("b", "INSTANT", instant_variant="dual", input_tokens=180, output_tokens=20,
                       receipt={"firstAnswerMillis": 1800}, instant_race=[
                           "run=b dualModelOutcome=READER_STARTED",
                           "run=b dualModelOutcome=READER_FIRST_COMPLETE elapsedMs=900",
                           "run=b dualModelOutcome=READER_FIRST_COMPLETE elapsedMs=900",
                           "run=a dualModelOutcome=WRITER_FIRST elapsedMs=100",
                       ]),
            self.trial("c", "INSTANT", instant_variant="dual", instant_race=[
                "run=c dualModelOutcome=WRITER_FIRST elapsedMs=500",
                "run=c dualModelOutcome=READER_RECOVERED_WRITER elapsedMs=600",
            ]),
            self.trial("d", "INSTANT"),
        ]
        result = summarize(rows)[0]["modes"]["INSTANT"]["instant_comparison"]
        self.assertEqual(result["unclassified_runs"], 1)
        single = result["variants"]["single"]
        dual = result["variants"]["dual"]
        self.assertEqual(single["first_answer_ms"], {"median": 3000, "observed": 1})
        self.assertEqual(dual["first_answer_ms"], {"median": 1800, "observed": 1})
        self.assertEqual(dual["total_tokens"], {"median": 200, "observed": 1})
        self.assertEqual(dual["reader_started_runs"], 1)
        self.assertEqual(dual["race_outcomes"], {"READER_FIRST_COMPLETE": 1})
        self.assertEqual(dual["race_decision_ms"], {"median": 900, "observed": 1})
        self.assertEqual(dual["ambiguous_race_runs"], 1)
        self.assertEqual(single["race_observed_runs"], 0)

    def test_instant_unknown_variant_rejected(self):
        with self.assertRaises(ValueError):
            summarize([self.trial("x", "INSTANT", instant_variant="winner")])

    def test_invocation_inventory_does_not_turn_missing_canceled_usage_into_zero(self):
        def record(identity, run, kind, status, **extra):
            return {"id": identity, "parentRunId": run, "kind": kind, "status": status, **extra}

        def measured(identity, run, kind, status, n):
            return record(identity, run, kind, status, inputTokenSource="provider_reported",
                          outputTokenSource="provider_reported", observedInputTokens=n,
                          observedOutputTokens=10)

        rows = [
            self.trial("a", "INSTANT", instant_variant="dual", invocations_complete=True,
                       invocations=[measured("1", "a", "primary", "COMPLETED", 100),
                                    record("2", "a", "instant-reader", "CANCELED",
                                           inputTokens=200, outputTokens=192)]),
            self.trial("b", "INSTANT", instant_variant="dual", invocations_complete=True,
                       invocations=[measured("3", "b", "primary", "CANCELED", 30),
                                    measured("4", "b", "instant-reader", "COMPLETED", 70)]),
            self.trial("c", "INSTANT", instant_variant="single", invocations_complete=True,
                       invocations=[record("5", "c", "primary", "NOT_DISPATCHED",
                                           inputTokens=0, outputTokens=0,
                                           inputTokenSource="not_dispatched", outputTokenSource="not_dispatched")]),
        ]
        modes = summarize(rows)[0]["modes"]["INSTANT"]
        usage = modes["instant_comparison"]["variants"]["dual"]["invocation_usage"]
        self.assertEqual(usage["canceled_invocations"], 2)
        self.assertEqual(usage["reader_invocations"], 2)
        self.assertEqual(usage["unmeasured_invocations"], 1)
        self.assertEqual(usage["complete_invocation_total_tokens"], {"median": 120, "observed": 1})
        self.assertEqual(usage["complete_canceled_total_tokens"], {"median": 40, "observed": 1})
        single = modes["instant_comparison"]["variants"]["single"]["invocation_usage"]
        self.assertEqual(single["not_dispatched_invocations"], 1)
        self.assertEqual(single["complete_invocation_total_tokens"], {"median": 0, "observed": 1})

    def test_incomplete_and_partial_invocation_evidence_stays_incomplete(self):
        record = {"id": "1", "parentRunId": "a", "kind": "primary", "status": "COMPLETED",
                  "inputTokenSource": "provider_reported", "outputTokenSource": "provider_reported",
                  "observedInputTokens": 100, "observedOutputTokens": 20,
                  "usageEvidenceJson": '{"invocation_id":"1","recovery_usage_complete":false}'}
        trial = self.trial("a", "PRO", invocations=[record], invocations_complete=True)
        usage = summarize([trial])[0]["modes"]["PRO"]["invocation_usage"]
        self.assertEqual(usage["unmeasured_invocations"], 1)
        self.assertEqual(usage["complete_invocation_total_tokens"]["observed"], 0)
        trial["invocations"] = [{**record, "usageEvidenceJson": None}]
        trial["invocations_complete"] = False
        usage = summarize([trial])[0]["modes"]["PRO"]["invocation_usage"]
        self.assertEqual(usage["measured_invocation_subtotal_tokens"]["median"], 120)
        self.assertEqual(usage["complete_invocation_total_tokens"]["observed"], 0)
        trial["invocations"].append({**record, "parentRunId": "other"})
        with self.assertRaises(ValueError):
            summarize([trial])

    def test_latency_tails_have_explicit_sample_thresholds(self):
        rows = [self.trial(str(n), "PRO", receipt={"firstAnswerMillis": n * 100})
                for n in range(1, 21)]
        def observed(trials):
            return summarize(trials)[0]["modes"]["PRO"]["latency"]["workflow_first_answer_ms"]
        self.assertEqual(observed(rows), {"observed": 20, "median": 1050,
                                          "p90": 1800, "p95": 1900, "max": 2000})
        self.assertEqual(observed(rows[:10])["p90"], 900)
        self.assertIsNone(observed(rows[:10])["p95"])
        self.assertIsNone(observed(rows[:9])["p90"])
        self.assertEqual(observed([self.trial("missing", "PRO")])["observed"], 0)

    def test_search_clocks_and_workflow_stages_remain_separate(self):
        rows = [
            self.trial("a", "INSTANT", instant_variant="dual",
                       receipt={"firstAnswerMillis": 1000,
                                "stageWallMillis": {"primary": 1200, "intelligence-review": 400}},
                       search_timing=[
                           "ANSWER_PREPARATION · run=a · stage=evidence_ready · stageMs=600 · elapsedMs=800",
                           "ANSWER_PREPARATION · run=a · stage=first_answer_chunk · stageMs=900 · elapsedMs=1800",
                           "SEARCH_TO_ANSWER · run=a · stage=first_answer_chunk · stageMs=900 · elapsedMs=1000",
                           "APP_SEARCH_OUTCOME · run=a · dispatched=true · reused=false · durationMs=600 · sources=2 · task=EVIDENCE_ACQUIRED",
                           "ANSWER_PREPARATION · run=b · stage=evidence_ready · stageMs=5 · elapsedMs=5",
                       ]),
            self.trial("b", "INSTANT", instant_variant="dual", search_timing=[
                "APP_SEARCH_OUTCOME · run=b · dispatched=false · reused=true · durationMs=20 · sources=2 · task=EVIDENCE_ACQUIRED",
                "ANSWER_PREPARATION · run=b · stage=evidence_ready · stageMs=20 · elapsedMs=30",
                "ANSWER_PREPARATION · run=b · stage=evidence_ready · stageMs=25 · elapsedMs=55",
            ]),
        ]
        latency = summarize(rows)[0]["modes"]["INSTANT"]["latency"]
        self.assertEqual(latency["workflow_first_answer_ms"]["median"], 1000)
        self.assertEqual(latency["workflow_stage_ms"]["primary"]["median"], 1200)
        self.assertEqual(latency["workflow_stage_ms"]["intelligence-review"]["median"], 400)
        self.assertIsNone(latency["workflow_stage_ms"]["intelligence-plan"]["median"])
        clocks = latency["search_clocks"]
        self.assertEqual(clocks["preparation_to_evidence_ms"]["median"], 800)
        self.assertEqual(clocks["preparation_to_first_answer_ms"]["median"], 1800)
        self.assertEqual(clocks["evidence_to_first_answer_ms"]["median"], 1000)
        self.assertEqual(clocks["dispatched_search_acquisition_ms"]["median"], 600)
        self.assertEqual(clocks["reused_or_non_dispatched_acquisition_ms"]["median"], 20)
        self.assertEqual(latency["ambiguous_search_timing_runs"], 1)
        self.assertEqual(latency["search_timing_observed_runs"], 2)

    def test_invalid_stage_duration_is_rejected(self):
        with self.assertRaises(ValueError):
            summarize([self.trial("bad", "ULTRA", receipt={"stageWallMillis": {"primary": -1}})])

    def instant_replay_export(self):
        def sample(run, repeat, arm, first, outcome="COMPLETED", grade=True):
            return dict(runId=run, repeatIndex=repeat, variant=arm, fixtureDigest="fixture",
                        firstVisibleModelTextMs=first, elapsedMs=3000, outcome=outcome,
                        invocationIds=[run + "-i"], physicalRequestIds=[run + "-p"],
                        fixtureMarkerAndCitationMatched=grade)
        return dict(format="gptmobile.instant-replay.v1", evidenceScope="FIXTURE_REPLAY",
                    campaignId="campaign", appCommit="revision", provider="OPENROUTER",
                    model="selected-model", profileDigest="profile", plannedTrials=4, complete=True,
                    samples=[sample("a", 0, "SINGLE", 2000), sample("b", 0, "DUAL", 1000),
                             sample("c", 1, "DUAL", 200, "INTERRUPTED", False),
                             sample("d", 1, "SINGLE", 2500)])

    def test_instant_replay_speed_comparison_uses_only_qualified_pairs(self):
        result = summarize_instant_replay(self.instant_replay_export())
        self.assertEqual(result["both_arms_observed_pairs"], 2)
        self.assertEqual(result["qualified_pairs"], 1)
        self.assertEqual(result["paired_first_visible_model_text_ms"]["single"]["median"], 2000)
        self.assertEqual(result["paired_first_visible_model_text_ms"]["single_minus_dual"]["median"], 1000)
        self.assertEqual(result["variants"]["DUAL"]["interrupted_trials"], 1)
        self.assertEqual(result["variants"]["DUAL"]["observed_physical_requests"], 2)

    def test_partial_replay_does_not_impute_missing_arm(self):
        report = self.instant_replay_export()
        report["samples"] = report["samples"][:1]
        report["complete"] = False
        result = summarize_instant_replay(report)
        self.assertEqual(result["qualified_pairs"], 0)
        self.assertIsNone(result["paired_first_visible_model_text_ms"]["single_minus_dual"]["median"])

    def test_replay_rejects_mixed_evidence_and_reused_requests(self):
        for field, value in (("fixtureDigest", "other"), ("physicalRequestIds", ["a-p"]),
                             ("invocationIds", ["a-i"]), ("variant", "SINGLE")):
            report = self.instant_replay_export()
            report["samples"][1][field] = value
            with self.assertRaises(ValueError):
                summarize_instant_replay(report)

    def test_replay_token_comparison_requires_complete_qualified_pairs(self):
        report = self.instant_replay_export()
        def usage(total, subtotal, missing=0, canceled=None):
            return dict(retainedInvocations=1, inventoryComplete=True, unmeasuredInvocations=missing,
                        measuredSubtotalTokens=subtotal, totalTokens=total,
                        canceledInvocations=0 if canceled == 0 else 1, canceledTotalTokens=canceled)
        report["samples"][0]["usage"] = usage(100, 100, canceled=0)
        report["samples"][1]["usage"] = usage(160, 160, canceled=20)
        report["samples"][2]["usage"] = usage(None, 35, missing=1)
        report["samples"][3]["usage"] = usage(110, 110, canceled=0)
        result = summarize_instant_replay(report)
        self.assertEqual(result["paired_token_usage"]["qualified_measured_pairs"], 1)
        self.assertEqual(result["paired_token_usage"]["dual_minus_single"]["median"], 60)
        self.assertEqual(result["variants"]["DUAL"]["complete_token_trials"], 1)
        self.assertEqual(result["variants"]["DUAL"]["ledger_observed_trials"], 2)
        report["samples"][1]["usage"] = usage(None, 80, missing=1)
        self.assertEqual(summarize_instant_replay(report)["paired_token_usage"]["qualified_measured_pairs"], 0)

    def test_replay_rejects_unqualified_complete_token_totals(self):
        report = self.instant_replay_export()
        report["samples"][0]["usage"] = dict(retainedInvocations=1, inventoryComplete=False,
            unmeasuredInvocations=0, measuredSubtotalTokens=20, totalTokens=20,
            canceledInvocations=0, canceledTotalTokens=None)
        with self.assertRaises(ValueError):
            summarize_instant_replay(report)

    def test_replay_distinguishes_reader_start_from_visible_answer_and_missing_trace(self):
        report = self.instant_replay_export()
        report["samples"][0]["raceEvents"] = []
        report["samples"][1]["raceEvents"] = [
            "READER_STARTED", "READER_FIRST_COMPLETE elapsedMs=700",
            "FIRST_ANSWER_DELTA role=reader elapsedMs=701",
            "ANSWER_ROUND_COMPLETED role=reader elapsedMs=701 hasAnswer=true"]
        race = summarize_instant_replay(report)["dual_race"]
        self.assertEqual(race["observed_trials"], 1)
        self.assertEqual(race["missing_trace_trials"], 1)
        self.assertEqual(race["reader_started_trials"], 1)
        self.assertEqual(race["reader_visible_answer_trials"], 1)
        report["samples"][2]["raceEvents"] = [
            "READER_STARTED", "READER_NO_SPARE_CAPACITY", "READER_UNAVAILABLE",
            "WRITER_ONLY_AFTER_READER elapsedMs=100"]
        race = summarize_instant_replay(report)["dual_race"]
        self.assertEqual(race["reader_started_trials"], 2)
        self.assertEqual(race["no_spare_capacity_trials"], 1)
        self.assertEqual(race["reader_visible_answer_trials"], 1)
        self.assertEqual(race["writer_visible_answer_trials"], 0)

    def test_replay_rejects_unknown_race_events_and_marks_conflicting_decisions(self):
        report = self.instant_replay_export()
        report["samples"][1]["raceEvents"] = [
            "READER_STARTED", "WRITER_FIRST elapsedMs=50",
            "READER_FIRST_COMPLETE elapsedMs=60", "FIRST_ANSWER_DELTA role=reader elapsedMs=60"]
        race = summarize_instant_replay(report)["dual_race"]
        self.assertEqual(race["ambiguous_trials"], 1)
        self.assertEqual(race["reader_visible_answer_trials"], 0)
        report["samples"][1]["raceEvents"] = ["unrecognized content"]
        with self.assertRaises(ValueError):
            summarize_instant_replay(report)
        report["samples"][1]["raceEvents"] = []
        report["samples"][0]["raceEvents"] = ["READER_STARTED"]
        with self.assertRaises(ValueError):
            summarize_instant_replay(report)

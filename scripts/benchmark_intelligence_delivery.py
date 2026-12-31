#!/usr/bin/env python3
"""Summarize measured intelligence receipts from matched, content-free trial records."""
import argparse
import json
import re
import statistics
from collections import defaultdict
from pathlib import Path

MODES = ("INSTANT", "FAST", "BALANCED", "DEEP", "PRO", "ULTRA")


HERO = re.compile(
    r"(PREVIEW_[A-Z_]+) · surface=editorial_hero · preview=([A-Za-z0-9_-]{12})"
    r" · attempt=([012]) · render=([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})"
    r"(?: · run=([^\r\n]+))?"
)
STAGES = ("PREVIEW_DECODED", "PREVIEW_PLACED", "PREVIEW_DRAWN", "PREVIEW_DRAWN_IN_VIEWPORT")


def hero_counts(trials):
    """Match renderer events within one run and attempt; never infer pixel checks.

    Legacy unscoped events are accepted only within their supplied trial and
    cannot be combined with explicitly run-bound observations or captures.
    """
    measured = expected = decoded = visible = qualified = 0
    for trial in trials:
        keys = trial.get("expected_heroes")
        if keys is None:
            continue
        if not isinstance(keys, list) or not all(
            isinstance(k, str) and re.fullmatch(r"[A-Za-z0-9_-]{12}", k) for k in keys
        ) or len(set(keys)) != len(keys):
            raise ValueError("Invalid expected hero identities")
        measured += 1
        expected += len(keys)
        checks = trial.get("hero_checks", {})
        events = trial.get("photo_ui", [])
        if not isinstance(checks, dict) or not isinstance(events, list):
            raise ValueError("Invalid hero observations")
        stages = defaultdict(set)
        drawn, loaded, checked = set(), set(), set()
        for event in events:
            match = HERO.fullmatch(event) if isinstance(event, str) else None
            if not match or match[2] not in keys:
                continue
            stage, key, attempt, render, event_run = match.groups()
            if event_run is not None and event_run != trial["run_id"]:
                continue
            seen = stages[key, attempt, render, event_run]
            if stage == "PREVIEW_UNAVAILABLE":
                seen.clear()
            elif stage == STAGES[0]:
                loaded.add(key)
                seen.clear()
                seen.add(stage)
            elif STAGES[0] in seen and stage in STAGES[1:3]:
                seen.add(stage)
            elif stage == STAGES[3] and seen.issuperset(STAGES[:3]):
                drawn.add(key)
                check = checks.get(render)
                if (isinstance(check, dict) and check.get("preview") == key
                        and check.get("pixels") is True and check.get("credit") is True
                        and ((event_run is None and "run_id" not in check)
                             or (event_run is not None and check.get("run_id") == event_run))):
                    checked.add(key)
        decoded += len(loaded)
        visible += len(drawn)
        qualified += len(checked)
    return {"observed_runs": measured, "expected": expected, "decoded": decoded,
            "in_viewport": visible, "qualified": qualified,
            "missing_decode": expected - decoded,
            "decoded_without_viewport": decoded - visible,
            "viewport_without_qualified_capture": visible - qualified,
            "unmeasured_runs": len(trials) - measured,
            "qualified_percent": 100 * qualified / expected if expected else None}



# These observations describe the race, not a paid provider dispatch. A reader
# can start locally but fail admission; only invocation receipts measure cost.
RACE = re.compile(
    r"run=(\S+) dualModelOutcome=(READER_STARTED|READER_UNAVAILABLE|WRITER_FIRST|"
    r"WRITER_ONLY_AFTER_READER|READER_FIRST_COMPLETE|READER_RECOVERED_WRITER)"
    r"(?: elapsedMs=([0-9]+))?"
)
RACE_WINNERS = {"WRITER_FIRST", "WRITER_ONLY_AFTER_READER",
                "READER_FIRST_COMPLETE", "READER_RECOVERED_WRITER"}



# Only final reported usage counts as measured. Reservations and partial
# observations are not actual totals, including when a race loser is canceled.
FINAL_USAGE_SOURCES = {"provider_reported", "runtime_reported", "gateway_reported"}


def invocation_usage(trials):
    """Summarize run-bound ledger rows, keeping incomplete coverage explicit.

    An exporter may supply invocations and assert invocations_complete only
    when it has the entire inventory. Missing records never imply zero cost.
    """
    observed_runs = complete_runs = fully_measured_runs = 0
    counts = defaultdict(int)
    measured_subtotals = []
    complete_totals = []
    canceled_subtotals = []
    canceled_complete_totals = []
    for trial in trials:
        rows = trial.get("invocations")
        if rows is None:
            continue
        if not isinstance(rows, list):
            raise ValueError("Invalid invocation inventory")
        observed_runs += 1
        complete = trial.get("invocations_complete") is True and bool(rows)
        complete_runs += complete
        seen = set()
        measured = canceled_measured = 0
        measured_count = canceled_count = canceled_unknown = unknown = 0
        for row in rows:
            if not isinstance(row, dict) or row.get("parentRunId") != trial["run_id"]:
                raise ValueError("Invocation does not belong to trial")
            identity = row.get("id")
            if not isinstance(identity, str) or not identity or identity in seen:
                raise ValueError("Missing or duplicate invocation identity")
            seen.add(identity)
            status = row.get("status")
            canceled = status == "CANCELED"
            counts["invocations"] += 1
            counts["reader_invocations"] += row.get("kind") == "instant-reader"
            counts["canceled_invocations"] += canceled
            evidence = row.get("usageEvidenceJson")
            if isinstance(evidence, str):
                try:
                    evidence = json.loads(evidence)
                except ValueError:
                    evidence = None
            if not isinstance(evidence, dict) or evidence.get("invocation_id") != identity:
                evidence = {}
            def source(dimension):
                recorded = evidence.get(dimension)
                if isinstance(recorded, dict) and "source" in recorded:
                    return recorded["source"]
                return row.get(dimension + "TokenSource")
            def nonnegative(value):
                return type(value) is int and value >= 0
            no_dispatch = (status == "NOT_DISPATCHED" and
                           all(row.get(d + "TokenSource") == "not_dispatched"
                               and type(row.get(d + "Tokens")) is int
                               and row[d + "Tokens"] == 0
                               and row.get("observed" + d.title() + "Tokens") in (None, 0)
                               for d in ("input", "output")))
            values = [row.get("observed" + d.title() + "Tokens") for d in ("input", "output")]
            final = (status not in (None, "RUNNING", "NOT_DISPATCHED") and
                     evidence.get("recovery_usage_complete") is not False and
                     all(nonnegative(v) and isinstance(source(d), str)
                         and source(d) in FINAL_USAGE_SOURCES
                         for d, v in zip(("input", "output"), values)))
            if no_dispatch:
                counts["not_dispatched_invocations"] += 1
                total = 0
            elif final:
                counts["measured_invocations"] += 1
                total = sum(values)
            else:
                counts["unmeasured_invocations"] += 1
                unknown += 1
                canceled_unknown += canceled
                continue
            measured += total
            measured_count += 1
            if canceled:
                canceled_measured += total
                canceled_count += 1
        if measured_count:
            measured_subtotals.append(measured)
        if complete and not unknown:
            fully_measured_runs += 1
            complete_totals.append(measured)
        if canceled_count:
            canceled_subtotals.append(canceled_measured)
        if complete and not canceled_unknown:
            canceled_complete_totals.append(canceled_measured)
    def summary(values):
        return {"median": statistics.median(values) if values else None, "observed": len(values)}
    return {
        "inventory_observed_runs": observed_runs,
        "inventory_complete_runs": complete_runs,
        "fully_measured_runs": fully_measured_runs,
        **{key: counts[key] for key in (
            "invocations", "reader_invocations", "canceled_invocations",
            "not_dispatched_invocations", "measured_invocations", "unmeasured_invocations")},
        "measured_invocation_subtotal_tokens": summary(measured_subtotals),
        "complete_invocation_total_tokens": summary(complete_totals),
        "measured_canceled_subtotal_tokens": summary(canceled_subtotals),
        "complete_canceled_total_tokens": summary(canceled_complete_totals),
    }



# Workflow-stage durations and search preparation clocks have different
# origins. They may overlap; do not sum them into an end-to-end duration.
PREPARATION = re.compile(
    r"(ANSWER_PREPARATION|SEARCH_TO_ANSWER) · run=(\S+) · stage=([a-z_]+)"
    r" · stageMs=([0-9]+) · elapsedMs=([0-9]+)"
)
ACQUISITION = re.compile(
    r"APP_SEARCH_OUTCOME · run=(\S+) · dispatched=(true|false) · reused=(true|false)"
    r" · durationMs=([0-9]+) · sources=[0-9]+ · task=(?:UNAVAILABLE|EVIDENCE_ACQUIRED)"
)
WORKFLOW_ROLES = ("primary", "intelligence-plan", "intelligence-review", "intelligence-repair")


def latency_distribution(values):
    """Nearest-rank tails; suppress P90/P95 until 10/20 observed samples."""
    known = sorted(value for value in values if value is not None)
    count = len(known)
    def percentile(percent, minimum):
        return known[(count * percent + 99) // 100 - 1] if count >= minimum else None
    return {"observed": count, "median": statistics.median(known) if count else None,
            "p90": percentile(90, 10), "p95": percentile(95, 20),
            "max": known[-1] if count else None}


def latency_breakdown(trials):
    workflow = defaultdict(list)
    search = defaultdict(list)
    search_observed = ambiguous = 0
    for trial in trials:
        stages = trial["receipt"].get("stageWallMillis")
        if stages is not None:
            if not isinstance(stages, dict):
                raise ValueError("Invalid workflow-stage timings")
            for role in WORKFLOW_ROLES:
                value = stages.get(role)
                if value is None:
                    continue
                if type(value) is not int or value < 0:
                    raise ValueError("Invalid workflow-stage duration")
                workflow[role].append(value)
        events = trial.get("search_timing")
        if events is None:
            continue
        if not isinstance(events, list):
            raise ValueError("Invalid search timing observations")
        search_observed += 1
        measurements = defaultdict(set)
        for event in events:
            if not isinstance(event, str):
                continue
            match = PREPARATION.fullmatch(event)
            if match and match[2] == trial["run_id"]:
                kind, _, stage, _, elapsed = match.groups()
                key = {
                    ("ANSWER_PREPARATION", "evidence_ready"): "preparation_to_evidence_ms",
                    ("ANSWER_PREPARATION", "first_answer_chunk"): "preparation_to_first_answer_ms",
                    ("SEARCH_TO_ANSWER", "first_answer_chunk"): "evidence_to_first_answer_ms",
                }.get((kind, stage))
                if key:
                    measurements[key].add(int(elapsed))
            acquisition = ACQUISITION.fullmatch(event)
            if acquisition and acquisition[1] == trial["run_id"]:
                _, dispatched, reused, duration = acquisition.groups()
                # Separate reused/non-dispatched acquisition from network work.
                key = ("dispatched_search_acquisition_ms" if dispatched == "true" and reused == "false"
                       else "reused_or_non_dispatched_acquisition_ms")
                measurements[key].add(int(duration))
        if any(len(values) > 1 for values in measurements.values()):
            ambiguous += 1
        for key, values in measurements.items():
            # Multiple different observations are not a single known duration.
            if len(values) == 1:
                search[key].append(next(iter(values)))
    return {
        "workflow_first_answer_ms": latency_distribution(
            t["receipt"].get("firstAnswerMillis") for t in trials),
        "workflow_stage_ms": {role: latency_distribution(workflow[role]) for role in WORKFLOW_ROLES},
        "search_timing_observed_runs": search_observed,
        "ambiguous_search_timing_runs": ambiguous,
        "search_clocks": {key: latency_distribution(search[key]) for key in (
            "preparation_to_evidence_ms", "preparation_to_first_answer_ms",
            "evidence_to_first_answer_ms", "dispatched_search_acquisition_ms",
            "reused_or_non_dispatched_acquisition_ms")},
    }


def instant_comparison(trials):
    """Keep explicit single/dual controls separate; never infer control from a loss."""
    variants = defaultdict(list)
    unknown = 0
    for trial in trials:
        variant = trial.get("instant_variant")
        if variant is None:
            unknown += 1
            continue
        if variant not in ("single", "dual"):
            raise ValueError("Invalid Instant comparison variant")
        variants[variant].append(trial)

    def measurements(values):
        known = [value for value in values if value is not None]
        return {"median": statistics.median(known) if known else None,
                "observed": len(known)}

    result = {"unclassified_runs": unknown, "variants": {}}
    for variant, rows in sorted(variants.items()):
        observed = started = unavailable = ambiguous = 0
        winners = defaultdict(int)
        times = []
        for row in rows:
            events = row.get("instant_race")
            if events is None:
                continue
            if not isinstance(events, list):
                raise ValueError("Invalid Instant race observations")
            observed += 1
            matched = set()
            for event in events:
                match = RACE.fullmatch(event) if isinstance(event, str) else None
                if match and match[1] == row["run_id"]:
                    matched.add((match[2], match[3]))
            outcomes = {outcome for outcome, _ in matched}
            started += "READER_STARTED" in outcomes
            unavailable += "READER_UNAVAILABLE" in outcomes
            terminal = [(outcome, millis) for outcome, millis in matched
                        if outcome in RACE_WINNERS and millis is not None]
            if len(terminal) > 1:
                ambiguous += 1
            elif terminal:
                outcome, millis = terminal[0]
                winners[outcome] += 1
                times.append(int(millis))
        result["variants"][variant] = {
            "runs": len(rows),
            "first_answer_ms": measurements(r["receipt"].get("firstAnswerMillis") for r in rows),
            "total_tokens": measurements(r["input_tokens"] + r["output_tokens"]
                                         if r.get("input_tokens") is not None and r.get("output_tokens") is not None
                                         else None for r in rows),
            "generation_completed": sum(r["receipt"].get("generationCompleted") is True for r in rows),
            "race_observed_runs": observed,
            "reader_started_runs": started,
            "reader_unavailable_runs": unavailable,
            "ambiguous_race_runs": ambiguous,
            "race_outcomes": dict(sorted(winners.items())),
            "race_decision_ms": measurements(times),
            "invocation_usage": invocation_usage(rows),
            "latency": latency_breakdown(rows),
            "race_latency_ms": latency_distribution(times),
        }
    return result


# Independent reviewer observations are separate from provider and model checks.
# Overall task acceptance is graded directly, never averaged from other dimensions.
RUBRIC_DIMENSIONS = ("research_depth", "token_efficiency", "editorial_presentation",
                     "final_answer_review", "overall")


def rubric_record(trial):
    """Validate a predeclared plan and an optional run-bound external observation."""
    plan = trial.get("rubric_plan")
    observation = trial.get("rubric_observation")
    if plan is None:
        if observation is not None:
            raise ValueError("Rubric observation has no predeclared plan")
        return None
    if not isinstance(plan, dict) or not isinstance(plan.get("id"), str) or not plan["id"]:
        raise ValueError("Invalid rubric identity")
    expected = plan.get("expected")
    if not isinstance(expected, dict) or not expected or not set(expected).issubset(RUBRIC_DIMENSIONS):
        raise ValueError("Invalid rubric dimensions")
    normalized = {}
    for dimension, checks in expected.items():
        if (not isinstance(checks, list) or not checks
                or any(not isinstance(check, str) or not check for check in checks)
                or len(set(checks)) != len(checks)):
            raise ValueError("Invalid expected rubric checks")
        normalized[dimension] = tuple(sorted(checks))
    results = {}
    if observation is not None:
        if (not isinstance(observation, dict)
                or observation.get("run_id") != trial["run_id"]
                or observation.get("rubric_id") != plan["id"]
                or observation.get("source") != "independent_review"):
            raise ValueError("Rubric observation identity or source mismatch")
        results = observation.get("checks")
        if not isinstance(results, dict) or not set(results).issubset(normalized):
            raise ValueError("Unplanned rubric dimension")
        for dimension, checks in results.items():
            if (not isinstance(checks, dict)
                    or not set(checks).issubset(normalized[dimension])
                    or any(type(value) is not bool for value in checks.values())):
                raise ValueError("Invalid or unplanned rubric observation")
    return plan["id"], normalized, results


def rubric_summary(trials):
    records = [record for trial in trials if (record := rubric_record(trial)) is not None]
    dimensions = {}
    for dimension in RUBRIC_DIMENSIONS:
        planned = observed = passed = 0
        for _, expected, results in records:
            planned += len(expected.get(dimension, ()))
            checks = results.get(dimension, {})
            observed += len(checks)
            passed += sum(checks.values())
        if planned:
            dimensions[dimension] = {
                "expected": planned,
                "observed": observed,
                "passed": passed,
                "failed": observed - passed,
                "unmeasured": planned - observed,
                "observed_pass_percent": 100 * passed / observed if observed else None,
                "pass_percent_of_expected": 100 * passed / planned,
                "measurement_coverage_percent": 100 * observed / planned,
            }
    return {"rubric_id": records[0][0] if records else None,
            "planned_runs": len(records), "unplanned_runs": len(trials) - len(records),
            "dimensions": dimensions}


# Proposed acceptance objectives, not inferred grades or release authority.
ACCEPTANCE_TARGETS = {
    "research_depth": 95,
    "token_efficiency": 90,
    "editorial_presentation": 95,
    "visual_delivery_verification": 98,
    "final_answer_review": 98,
    "overall": 95,
}


def assess_targets(rubric, heroes):
    """Assess only supplied observations; incomplete coverage cannot meet a target."""
    assessments = {}
    for dimension, target in ACCEPTANCE_TARGETS.items():
        if dimension == "visual_delivery_verification":
            expected = heroes["expected"]
            observed = heroes["qualified"]  # Missing proof is not independent qualification.
            unplanned = heroes["unmeasured_runs"]
            passed = observed
            # The expected image inventory is the denominator. Missing captures
            # count against qualification, not as an inferred successful draw.
            complete = not unplanned and expected > 0
            measured = heroes["observed_runs"] > 0 and expected > 0
        else:
            detail = rubric["dimensions"].get(dimension, {})
            expected = detail.get("expected", 0)
            observed = detail.get("observed", 0)
            passed = detail.get("passed", 0)
            unplanned = rubric["unplanned_runs"]
            complete = not unplanned and expected > 0 and observed == expected
            measured = observed > 0
        if not expected or not measured:
            status = "NOT_MEASURED"
        elif not complete:
            status = "INCOMPLETE_COVERAGE"
        elif 100 * passed >= target * expected:
            status = "MEETS_TARGET_IN_SAMPLE"
        else:
            status = "BELOW_TARGET_IN_SAMPLE"
        assessments[dimension] = {
            "target_percent": target,
            "expected_checks": expected,
            "passed_checks": passed,
            "runs_without_plan": unplanned,
            "percent_of_expected": 100 * passed / expected if expected else None,
            "status": status,
        }
    return assessments


def summarize(rows):
    groups = defaultdict(lambda: defaultdict(list))
    rubric_plans = {}
    seen = set()
    for row in rows:
        mode = row["mode"]
        if mode not in MODES:
            raise ValueError("Unknown intelligence mode")
        run = row["run_id"]
        if run in seen:
            raise ValueError("Duplicate run identity")
        seen.add(run)
        cohort = tuple(row[key] for key in ("case_id", "source_revision", "provider_route", "prompt_digest"))
        if not all(isinstance(value, str) and value for value in cohort):
            raise ValueError("Missing comparison identity")
        receipt = row["receipt"]
        for value in (receipt.get("firstAnswerMillis"), row.get("input_tokens"), row.get("output_tokens")):
            if value is not None and (type(value) is not int or value < 0):
                raise ValueError("Invalid observed measurement")
        grade = rubric_record(row)
        if grade is not None:
            identity = grade[:2]
            if cohort in rubric_plans and rubric_plans[cohort] != identity:
                raise ValueError("Comparison cohort mixes rubric plans")
            rubric_plans[cohort] = identity
        groups[cohort][mode].append(row)
    output = []
    for cohort, modes in sorted(groups.items()):
        results = {}
        for mode in MODES:
            trials = modes.get(mode, [])
            if not trials:
                continue
            def median(values):
                known = [value for value in values if value is not None]
                return {"median": statistics.median(known) if known else None, "observed": len(known)}
            heroes = hero_counts(trials)
            rubric = rubric_summary(trials)
            results[mode] = {
                "runs": len(trials),
                "heroes": heroes,
                "independent_rubric": rubric,
                "acceptance_targets": assess_targets(rubric, heroes),
                "invocation_usage": invocation_usage(trials),
                "latency": latency_breakdown(trials),
                "total_tokens": median(t["input_tokens"] + t["output_tokens"]
                                       if t.get("input_tokens") is not None and t.get("output_tokens") is not None
                                       else None for t in trials),
                "generation_completed": sum(t["receipt"].get("generationCompleted") is True for t in trials),
                "model_check_only": sum(t["receipt"].get("verificationStatus") == "MODEL_CHECK_ONLY" for t in trials),
                "first_answer_ms": median(t["receipt"].get("firstAnswerMillis") for t in trials),
                "input_tokens": median(t.get("input_tokens") for t in trials),
                "output_tokens": median(t.get("output_tokens") for t in trials),
            }
            if mode == "INSTANT":
                results[mode]["instant_comparison"] = instant_comparison(trials)
        output.append({"cohort": dict(zip(("case_id", "source_revision", "provider_route", "prompt_digest"), cohort)),
                       "missing_modes": [mode for mode in MODES if mode not in modes], "modes": results})
    return output


def replay_usage(row):
    """Validate the content-free persisted ledger projection; legacy exports have no usage."""
    usage = row.get("usage")
    if usage is None:
        return None
    if not isinstance(usage, dict) or type(usage.get("inventoryComplete")) is not bool:
        raise ValueError("Invalid replay usage inventory")
    for key in ("retainedInvocations", "unmeasuredInvocations", "canceledInvocations"):
        if type(usage.get(key)) is not int or usage[key] < 0:
            raise ValueError("Invalid replay invocation count")
    for key in ("measuredSubtotalTokens", "totalTokens", "canceledTotalTokens"):
        value = usage.get(key)
        if value is not None and (type(value) is not int or value < 0):
            raise ValueError("Invalid replay token measurement")
    complete = usage["inventoryComplete"]
    total, subtotal, canceled = (usage.get(k) for k in
                                ("totalTokens", "measuredSubtotalTokens", "canceledTotalTokens"))
    if usage["canceledInvocations"] > usage["retainedInvocations"]:
        raise ValueError("Canceled invocation count exceeds retained inventory")
    if complete and (not row["invocationIds"] or usage["retainedInvocations"] != len(row["invocationIds"])):
        raise ValueError("Complete usage inventory disagrees with trial receipts")
    if total is not None and (not complete or usage["unmeasuredInvocations"] or subtotal != total):
        raise ValueError("Unqualified total token measurement")
    if canceled is not None and (not complete or
            (usage["canceledInvocations"] == 0 and canceled != 0) or
            (total is not None and canceled > total)):
        raise ValueError("Unqualified canceled token measurement")
    return usage


REPLAY_RACE_EVENT = re.compile(
    r"(?:READER_STARTED|READER_UNAVAILABLE|READER_NO_SPARE_CAPACITY|READER_FAILED|"
    r"(?:WRITER_FIRST|WRITER_ONLY_AFTER_READER|READER_FIRST_COMPLETE|READER_RECOVERED_WRITER) elapsedMs=[0-9]+|"
    r"FIRST_ANSWER_DELTA role=(?:writer|reader) elapsedMs=[0-9]+|"
    r"ANSWER_ROUND_COMPLETED role=(?:writer|reader) elapsedMs=[0-9]+ hasAnswer=(?:true|false))"
)


def replay_race(row):
    events = row.get("raceEvents")
    if events is None:
        return None
    if not isinstance(events, list) or len(events) > 16 or any(
            not isinstance(event, str) or len(event) > 128 or not REPLAY_RACE_EVENT.fullmatch(event)
            for event in events):
        raise ValueError("Invalid replay race observations")
    if len(set(events)) != len(events) or (row["variant"] == "SINGLE" and events):
        raise ValueError("Inconsistent replay race observations")
    decisions = [event.split(" ", 1)[0] for event in events if event.split(" ", 1)[0] in RACE_WINNERS]
    answer_roles = {event.split()[1].split("=")[1] for event in events
                    if event.startswith("FIRST_ANSWER_DELTA ")}
    started = "READER_STARTED" in events
    ambiguous = (len(decisions) > 1 or len(answer_roles) > 1 or
                 (any(d.startswith("READER_") for d in decisions) and not started) or
                 ("reader" in answer_roles and not started) or
                 (bool(decisions) and bool(answer_roles) and
                  (decisions[0].startswith("READER_") != ("reader" in answer_roles))))
    return {
        "reader_started": started,
        "reader_unavailable": "READER_UNAVAILABLE" in events,
        "reader_no_spare_capacity": "READER_NO_SPARE_CAPACITY" in events,
        "reader_failed": "READER_FAILED" in events,
        "ambiguous": ambiguous,
        "decision": decisions[0] if len(decisions) == 1 and not ambiguous else None,
        "visible_role": next(iter(answer_roles)) if len(answer_roles) == 1 and not ambiguous else None,
    }


def summarize_instant_replay(report):
    """Analyze a single app-exported fixture campaign; never pool mismatched arms."""
    if report.get("format") != "gptmobile.instant-replay.v1" or report.get("evidenceScope") != "FIXTURE_REPLAY":
        raise ValueError("Unsupported Instant replay export")
    identity = ("campaignId", "appCommit", "provider", "model", "profileDigest")
    if any(not isinstance(report.get(key), str) or not report[key] for key in identity):
        raise ValueError("Missing campaign identity")
    planned = report.get("plannedTrials")
    rows = report.get("samples")
    if type(planned) is not int or planned not in range(2, 21, 2) or not isinstance(rows, list) or len(rows) > planned:
        raise ValueError("Invalid campaign inventory")
    if report.get("complete") is not (len(rows) == planned):
        raise ValueError("Inconsistent campaign coverage")
    variants = ("SINGLE", "DUAL")
    outcomes = {"COMPLETED", "UNVERIFIED_DISPATCH", "FAILED", "TIMEOUT", "CANCELED_PROVIDER", "INTERRUPTED"}
    by_repeat = defaultdict(dict)
    by_variant = defaultdict(list)
    runs, invocations, requests, fixtures = set(), set(), set(), set()
    for row in rows:
        if not isinstance(row, dict):
            raise ValueError("Invalid sample")
        run, variant, repeat = row.get("runId"), row.get("variant"), row.get("repeatIndex")
        fixture = row.get("fixtureDigest")
        if not isinstance(run, str) or not run or run in runs:
            raise ValueError("Duplicate or missing run identity")
        if variant not in variants or type(repeat) is not int or not 0 <= repeat < planned // 2:
            raise ValueError("Invalid trial identity")
        if variant in by_repeat[repeat]:
            raise ValueError("Duplicate trial arm")
        if not isinstance(fixture, str) or not fixture:
            raise ValueError("Missing fixture digest")
        fixtures.add(fixture)
        runs.add(run)
        for key, seen in (("invocationIds", invocations), ("physicalRequestIds", requests)):
            ids = row.get(key)
            if not isinstance(ids, list) or any(not isinstance(item, str) or not item for item in ids):
                raise ValueError("Invalid request inventory")
            if len(set(ids)) != len(ids) or seen.intersection(ids):
                raise ValueError("Request identity reused")
            seen.update(ids)
        first, elapsed = row.get("firstVisibleModelTextMs"), row.get("elapsedMs")
        if type(elapsed) is not int or elapsed < 0 or (first is not None and
                (type(first) is not int or not 0 <= first <= elapsed)):
            raise ValueError("Invalid model-stage timing")
        outcome, grade = row.get("outcome"), row.get("fixtureMarkerAndCitationMatched")
        if outcome not in outcomes or (grade is not None and type(grade) is not bool):
            raise ValueError("Invalid completion or fixture grade")
        if outcome == "COMPLETED" and (first is None or not row["invocationIds"] or not row["physicalRequestIds"]):
            raise ValueError("Completion lacks dispatch or answer evidence")
        if grade is True and outcome != "COMPLETED":
            raise ValueError("Fixture passed without completed execution")
        replay_usage(row)
        replay_race(row)
        by_repeat[repeat][variant] = row
        by_variant[variant].append(row)
    if len(fixtures) > 1:
        raise ValueError("Campaign mixes fixture digests")

    def qualified(row):
        return row["outcome"] == "COMPLETED" and row.get("fixtureMarkerAndCitationMatched") is True

    paired = []
    complete_pairs = 0
    for repeat, arms in sorted(by_repeat.items()):
        if set(arms) != set(variants):
            continue
        complete_pairs += 1
        single, dual = arms["SINGLE"], arms["DUAL"]
        if qualified(single) and qualified(dual):
            paired.append((single, dual))
    metered_pairs = [(single, dual) for single, dual in paired
                     if all((row.get("usage") or {}).get("totalTokens") is not None for row in (single, dual))]
    summaries = {}
    dual_traces = [replay_race(row) for row in by_variant["DUAL"]]
    observed_traces = [trace for trace in dual_traces if trace is not None]
    for variant in variants:
        samples = by_variant[variant]
        summaries[variant] = {
            "observed_trials": len(samples),
            "completed_trials": sum(row["outcome"] == "COMPLETED" for row in samples),
            "fixture_checked_trials": sum(row.get("fixtureMarkerAndCitationMatched") is not None for row in samples),
            "fixture_passed_trials": sum(qualified(row) for row in samples),
            "interrupted_trials": sum(row["outcome"] == "INTERRUPTED" for row in samples),
            "observed_physical_requests": sum(len(row["physicalRequestIds"]) for row in samples),
            "ledger_observed_trials": sum(row.get("usage") is not None for row in samples),
            "complete_token_trials": sum((row.get("usage") or {}).get("totalTokens") is not None for row in samples),
            "measured_token_subtotals": latency_distribution(
                (row.get("usage") or {}).get("measuredSubtotalTokens") for row in samples),
            "complete_total_tokens": latency_distribution(
                (row.get("usage") or {}).get("totalTokens") for row in samples),
            "complete_canceled_tokens": latency_distribution(
                (row.get("usage") or {}).get("canceledTotalTokens") for row in samples),
            "qualified_first_visible_model_text_ms": latency_distribution(
                row["firstVisibleModelTextMs"] for row in samples if qualified(row)),
        }
    return {
        "format": "gptmobile.instant-replay-analysis.v1",
        "identity": {key: report[key] for key in identity},
        "scope": "Model-stage fictional fixture replay; serving route, live retrieval, UI delivery and monetary cost are not established. Token totals require complete measured ledger evidence.",
        "planned_pairs": planned // 2,
        "observed_trials": len(rows),
        "both_arms_observed_pairs": complete_pairs,
        "qualified_pairs": len(paired),
        "variants": summaries,
        "dual_race": {
            "observed_trials": len(observed_traces),
            "missing_trace_trials": len(dual_traces) - len(observed_traces),
            "reader_started_trials": sum(trace["reader_started"] for trace in observed_traces),
            "reader_unavailable_trials": sum(trace["reader_unavailable"] for trace in observed_traces),
            "no_spare_capacity_trials": sum(trace["reader_no_spare_capacity"] for trace in observed_traces),
            "reader_failed_trials": sum(trace["reader_failed"] for trace in observed_traces),
            "ambiguous_trials": sum(trace["ambiguous"] for trace in observed_traces),
            "reader_visible_answer_trials": sum(trace["visible_role"] == "reader" for trace in observed_traces),
            "writer_visible_answer_trials": sum(trace["visible_role"] == "writer" for trace in observed_traces),
            "decision_counts": {decision: sum(trace["decision"] == decision for trace in observed_traces)
                                for decision in sorted(RACE_WINNERS)},
            "scope": "Local orchestration only; starting a reader does not prove provider dispatch.",
        },
        "paired_token_usage": {
            "qualified_measured_pairs": len(metered_pairs),
            "single": latency_distribution(single["usage"]["totalTokens"] for single, _ in metered_pairs),
            "dual": latency_distribution(dual["usage"]["totalTokens"] for _, dual in metered_pairs),
            "dual_minus_single": latency_distribution(
                dual["usage"]["totalTokens"] - single["usage"]["totalTokens"] for single, dual in metered_pairs),
        },
        "paired_first_visible_model_text_ms": {
            "single": latency_distribution(single["firstVisibleModelTextMs"] for single, _ in paired),
            "dual": latency_distribution(dual["firstVisibleModelTextMs"] for _, dual in paired),
            "single_minus_dual": latency_distribution(
                single["firstVisibleModelTextMs"] - dual["firstVisibleModelTextMs"] for single, dual in paired),
            "dual_faster_pairs": sum(dual["firstVisibleModelTextMs"] < single["firstVisibleModelTextMs"] for single, dual in paired),
        },
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trials", type=Path, help="JSONL trial records or an Instant replay JSON export")
    parser.add_argument("--instant-replay", action="store_true", help="Analyze an app-exported Instant replay campaign")
    args = parser.parse_args()
    with args.trials.open(encoding="utf-8") as source:
        result = summarize_instant_replay(json.load(source)) if args.instant_replay else summarize(
            json.loads(line) for line in source if line.strip())
        print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()

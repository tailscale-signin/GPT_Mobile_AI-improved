"""Evaluate reported December benchmark targets for one installed APK set and source revision."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
from statistics import median
import re
import sys

from release_evidence import immutable_sha
from benchmark_generation_ownership import generation_ownership_consistent, generation_route_coverage_consistent


NATIVE = "DETERMINISTIC_CAPABILITY_V1"
ASSISTED = "INTELLIGENT_EXECUTION_V1"
SUPPORTED_SUITE_VERSIONS = (17, 18, 19)
TARGETS = {"engineeringStrict": 100, "engineeringDelivered": 100, "relevantSuccessfulCalls": 95,
           "firstPassTools": 95, "qualifiedSpeed": 100}


def apk_set_digest(base: Path, splits: list[Path]) -> str:
    def digest(path):
        with path.open("rb") as stream:
            return hashlib.file_digest(stream, "sha256").hexdigest()
    payload = "installed-apk-set-v1\nbase:" + digest(base) + "\n"
    payload += "\n".join("split:" + value for value in sorted(map(digest, splits)))
    return hashlib.sha256(payload.encode()).hexdigest()


def observed_manifest_digest(run):
    """Compare actual ordered case definitions, independently of their declared hash."""
    manifest = run.get("caseManifest")
    if not isinstance(manifest, list) or not manifest or not all(isinstance(case, dict) for case in manifest):
        return None
    encoded = json.dumps(manifest, sort_keys=True, separators=(",", ":"), ensure_ascii=True, allow_nan=False)
    return hashlib.sha256(encoded.encode("ascii")).hexdigest()


def retained_grading_contract(run):
    """Bind actual grading and measurement versions, not only a declared fixture hash."""
    suite, scoring, fixture, measurement, policy = (run.get(key) for key in
        ("suiteVersion", "scoringVersion", "fixtureSetVersion", "measurementVersion", "fixtureExecutionPolicy"))
    if (not all(type(v) is int and 0 < v <= 2**31 - 1 for v in (suite, scoring, measurement))
            or (fixture is not None and (type(fixture) is not int or not 0 < fixture <= 2**31 - 1))
            or (policy is not None and (not isinstance(policy, str) or not policy.strip()))
            or any(key not in run for key in ("fixtureSetVersion", "fixtureExecutionPolicy"))):
        return None
    return hashlib.sha256(json.dumps([suite, scoring, fixture, measurement, policy], separators=(",", ":")).encode()).hexdigest()


def acceptance_summary_contract_bound(run, targets):
    if retained_grading_contract(run) is None:
        return False
    return all(key in targets and type(targets[key]) is type(run[key]) and targets[key] == run[key]
               for key in ("suiteVersion", "scoringVersion", "fixtureSetVersion"))


def matched_standard_key(row):
    settings, fixture, observed, seed, contract = (row.get(k) for k in
                                         ("profileSettings", "fixture", "observedManifest", "seed", "gradingContract"))
    if (row.get("mode") == "STANDARD" and type(seed) is int
            and all(isinstance(value, str) and re.fullmatch("[a-f0-9]{64}", value)
                    for value in (settings, fixture, observed, contract))):
        return settings, fixture, observed, seed, contract
    return None


def standard_pair_coverage(rows):
    """Every included Standard run needs a matched opposite-policy cohort."""
    standard = [row for row in rows if row["mode"] == "STANDARD"]
    keys = [(matched_standard_key(row), row["observedSubject"]) for row in standard]
    paired = {}
    for row, key in zip(standard, keys):
        if all(value is not None for value in key):
            paired.setdefault(key, set()).add(row["policy"])
    matched = {key for key, policies in paired.items() if policies == {NATIVE, ASSISTED}}
    return bool(matched), bool(standard) and all(key in matched for key in keys)


def ratio_met(row, minimum):
    if not isinstance(row, dict):
        return None
    count, denominator = row.get("count"), row.get("plannedOrObserved")
    if type(count) is not int or type(denominator) is not int or not 0 <= count <= denominator or denominator < 1:
        return None
    computed = 100 * count >= minimum * denominator
    if type(row.get("minimumPercent")) is not int or row["minimumPercent"] != minimum or row.get("met") is not computed:
        return None
    return computed



def terminal_dispatch_evidence(sample):
    """An allocated request identity or terminal flag alone is not execution evidence."""
    return (sample.get("requestDispatched") is True
            and (sample.get("requestAdmitted") is None or sample.get("requestAdmitted") is True)
            and sample.get("terminalReceived") is True
            and (sample.get("dispositionOnly") is None or sample.get("dispositionOnly") is False))


def output_cutoff_observation(sample):
    """Detect retained output cutoffs even if the final answer or failure wrapper changed."""
    failure = sample.get("failure")
    code = failure.get("code") if isinstance(failure, dict) else None
    category = sample.get("failureCategory")
    observed = "OUTPUT_BUDGET_EXHAUSTED" in (code, category)
    uncertain = (failure is not None and not isinstance(failure, dict)
                 or any(value is not None and (not isinstance(value, str) or not value.strip()
                                               or value != value.strip()) for value in (code, category))
                 or sample.get("answerTruncated") is not None and sample.get("answerTruncated") is not False)
    rounds = sample.get("rounds")
    if rounds is None:
        rounds = []
    if not isinstance(rounds, list):
        uncertain = True
        rounds = []
    assisted = sample.get("assistedOutcome")
    repair = assisted.get("repair") if isinstance(assisted, dict) else None
    if assisted is not None and not isinstance(assisted, dict):
        uncertain = True
    receipts = [sample, *rounds]
    if repair is not None:
        receipts.append(repair)
    for receipt in receipts:
        if not isinstance(receipt, dict):
            uncertain = True
            continue
        reason = receipt.get("finishReason")
        if isinstance(reason, str):
            uncertain |= not reason.strip()
            observed |= reason.strip().lower() in {"length", "max_tokens", "output_limit"}
        elif reason is not None:
            uncertain = True
    return True if observed else None if uncertain else False


def visible_budget_failure_count(samples):
    """Do not let a later answer or failure field hide a retained output cutoff."""
    count = 0
    uncertain = False
    for sample in samples:
        cutoff = output_cutoff_observation(sample)
        if cutoff is True:
            count += 1
        elif (cutoff is None or not terminal_dispatch_evidence(sample)
              or sample.get("outcome") not in ("PASSED", "FAILED", "PARTIAL", "ERROR")):
            uncertain = True
    return None if uncertain and count == 0 else count


REJECTED_REPAIR_FINISHES = frozenset({
    "length", "max_tokens", "output_limit", "content_filter", "refusal", "blocked", "safety",
    "error", "failed", "incomplete", "canceled", "cancelled", "tool_calls", "function_call", "tool_use",
})


def repair_finish_allowed(reason):
    """An explicit rejected generation cannot certify successful no-tools repair."""
    return reason is None or (isinstance(reason, str) and bool(reason.strip())
                              and reason.strip().lower() not in REJECTED_REPAIR_FINISHES)


def assistance_receipt_consistent(assisted):
    if not isinstance(assisted, dict):
        return False
    corrected = assisted.get("correctedFormat", False)
    delivered = assisted.get("deliveredAnswerMatches")
    verified = assisted.get("verifiedWorkflow")
    validated = assisted.get("taskValidationPassed")
    if type(corrected) is not bool or any(
            key in assisted and type(assisted[key]) is not bool
            for key in ("deliveredAnswerMatches", "verifiedWorkflow")):
        return False
    if validated is not None and (type(validated) is not bool or validated is not delivered):
        return False
    if corrected and delivered is False:
        return False
    repair = assisted.get("repair")
    policy = assisted.get("policy")
    if policy is not None and not isinstance(policy, str):
        return False
    digest = assisted.get("correctedAnswerDigest")
    if digest is not None and (not isinstance(digest, str) or not re.fullmatch("[a-f0-9]{64}", digest)):
        return False
    # Public-scalar lineage belongs only to its explicit delivery policy. A
    # missing or changed policy must not disguise an assisted observation.
    if policy != "benchmark-assisted-public-scalar-v2" and (
            assisted.get("deliverySource") is not None or assisted.get("publicField") is not None
            or assisted.get("sourceReceiptIds", []) != [] or assisted.get("failureCode") is not None):
        return False
    if repair is None and policy != "benchmark-assisted-public-scalar-v2" and digest is not None and not corrected:
        return False
    if repair is not None:
        if not isinstance(repair, dict) or policy == "benchmark-assisted-public-scalar-v2":
            return False
        kind, outcome = repair.get("kind"), repair.get("outcome")
        if kind not in ("FORMAT", "LENGTH") or outcome not in ("PASSED", "FAILED", "TIMED_OUT", "CANCELED"):
            return False
        passed = outcome == "PASSED"
        if delivered is not passed or validated is not passed or corrected is not (passed and kind == "FORMAT"):
            return False
        if passed:
            reason = repair.get("finishReason")
            validation = repair.get("validation")
            grade = validation.get("gradePassed") if isinstance(validation, dict) else None
            return (repair.get("terminalReceived") is True and repair.get("requestDispatched") is True
                    and repair_finish_allowed(reason)
                    and repair.get("failureCode") is None
                    and (validation is None or isinstance(validation, dict) and (grade is None or grade is True))
                    and digest is not None and digest == repair.get("answerHash"))
        return digest is None
    if policy == "benchmark-assisted-public-scalar-v2":
        ids = assisted.get("sourceReceiptIds", [])
        field = assisted.get("publicField")
        if (type(delivered) is not bool or type(verified) is not bool or validated is not delivered
                or assisted.get("deliverySource") != "AUTHORIZED_PUBLIC_TOOL_RESULT"
                or not isinstance(field, str) or not field.strip()
                or not isinstance(ids, list)
                or not all(isinstance(i, str) and i.strip() for i in ids)
                or len(set(ids)) != len(ids)):
            return False
        return (verified is True and bool(ids) and digest is not None and assisted.get("failureCode") is None
                if delivered else not corrected and digest is None)
    return True


def sample_policy_consistent(sample, policy):
    """Reject contradictory policy receipts and assistance in the native cohort."""
    settings = sample.get("settingsReceipt")
    if settings is not None:
        if not isinstance(settings, dict):
            return False
        if "executionPolicy" in settings and settings["executionPolicy"] != policy:
            return False
    assisted = sample.get("assistedOutcome")
    if assisted is None:
        return True
    if not assistance_receipt_consistent(assisted):
        return False
    return policy != NATIVE or (not assisted.get("correctedFormat", False)
                                and assisted.get("repair") is None
                                and assisted.get("policy") != "benchmark-assisted-public-scalar-v2")


def successful_transport_status_consistent(sample):
    """A positive generation claim cannot contradict an observed final HTTP status."""
    status = sample.get("providerHttpStatus")
    return status is None or type(status) is int and 200 <= status <= 299


def strict_grade_consistent(sample):
    """Keep original strict grades separate from derived delivery observations."""
    if sample.get("outcome") == "PASSED" and not successful_transport_status_consistent(sample):
        return False
    if sample.get("outcome") not in ("PASSED", "FAILED", "PARTIAL", "ERROR"):
        return False
    validation = sample.get("validation")
    if validation is None:
        return True  # Older exports did not retain the optional grade receipt.
    if not isinstance(validation, dict):
        return False
    grade = validation.get("gradePassed")
    if grade is None:
        return True
    if type(grade) is not bool:
        return False
    # A passing answer cannot have an explicit failed strict grade. A positive
    # validator grade alone need not imply successful transport or execution.
    return sample.get("outcome") != "PASSED" or grade


def readiness_finish_consistent(sample):
    """A tool canary may end on a tool request; answer canaries may not."""
    reason = sample.get("finishReason")
    return repair_finish_allowed(reason) or (
        sample.get("testId") in ("readiness-tools", "readiness-engineering-chain")
        and isinstance(reason, str)
        and reason.strip().lower() in {"tool_calls", "function_call", "tool_use"})


def readiness_probe_pass_consistent(sample):
    """A passing canary cannot conceal terminal failure metadata or rejected generation."""
    return (sample.get("outcome") == "PASSED" and strict_grade_consistent(sample)
            and sample.get("failure") is None and sample.get("failureCategory") is None
            and output_cutoff_observation(sample) is False
            and readiness_finish_consistent(sample))


def readiness_sample_matches(check_sample, probe_sample):
    """Bind the exact typed receipt: Python equality aliases booleans and numbers."""
    if not isinstance(check_sample, dict) or not isinstance(probe_sample, dict):
        return False
    try:
        return (json.dumps(check_sample, sort_keys=True, separators=(",", ":"), allow_nan=False)
                == json.dumps(probe_sample, sort_keys=True, separators=(",", ":"), allow_nan=False))
    except (TypeError, ValueError):
        return False


def qualified_speed_evidence(sample):
    """Recheck the retained streaming measurement, not just its eligibility flag."""
    first, last, chunks, units = (sample.get(key) for key in
                                  ("firstTextMs", "lastTextMs", "chunks", "referenceDecodeTokens"))
    total = sample.get("referenceTokens")
    return (sample.get("outcome") == "PASSED" and sample.get("timingEligible") is True
            and terminal_dispatch_evidence(sample) and strict_grade_consistent(sample)
            and output_cutoff_observation(sample) is False
            and repair_finish_allowed(sample.get("finishReason"))
            and sample.get("throughputExclusion") is None
            and sample.get("timingExclusionReason") is None
            and all(type(value) is int for value in (first, last, chunks, units))
            and 0 <= first < last <= 2**63 - 1 and 1 < chunks <= 2**31 - 1 and 0 < units <= 2**31 - 1
            and (total is None or type(total) is int and units <= total <= 2**31 - 1)
            and (not re.match(r"speed-(short|medium|long)-", sample.get("testId") or "")
                 or total is None or total >= 128))


def execution_identity_bound(sample):
    attempt, physical = sample.get("attemptId"), sample.get("physicalRequestIds")
    return (isinstance(attempt, str) and bool(attempt.strip())
            and isinstance(physical, list) and bool(physical)
            and all(isinstance(value, str) and bool(value.strip()) for value in physical))


def single_workload_readiness_evidence(probes, passed, checks, check_id, probe_id):
    """Bind a single-shot workload check to its unique terminal probe."""
    matching = [probe for probe in probes if probe.get("id") == probe_id]
    if len(matching) != 1 or matching[0] not in passed:
        return False
    check = next(check for check in checks if check["id"] == check_id)
    return readiness_sample_matches(check.get("sample"), matching[0]["sample"])


def earlier_visible_usage_consistent(sample, allowance):
    """Reject contradictory reported usage without inventing historical counts."""
    rounds = sample.get("rounds")
    if rounds is None:
        rounds = []
    if not isinstance(rounds, list) or any(not isinstance(row, dict) for row in rounds):
        return False
    projections = [sample] + (rounds if len(rounds) == 1 else [])
    outputs, debts = [], []
    for projection in projections:
        for confidence, field, values in (("outputTokenConfidence", "outputTokens", outputs),
                                          ("reasoningTokenConfidence", "reasoningTokens", debts)):
            if projection.get(confidence) == "final_reported" and projection.get(field) is not None:
                value = projection[field]
                if type(value) is not int or not 0 <= value <= allowance:
                    return False
                values.append(value)
    return (len(set(outputs)) <= 1 and len(set(debts)) <= 1
            and not (outputs and debts and debts[0] > outputs[0])
            and not (sample.get("outcome") == "PASSED" and outputs and debts and debts[0] == outputs[0]))


def visible_single_generation_consistent(sample):
    """Mirror the remote canary's single-generation transport boundary."""
    physical = sample.get("physicalRequestIds")
    if (not isinstance(physical, list) or not physical
            or any(not isinstance(value, str) or not value.strip() for value in physical)
            or len(set(physical)) != 1):
        return False
    rounds = sample.get("rounds")
    if rounds is None:
        rounds = []
    if not isinstance(rounds, list) or len(rounds) > 1:
        return False
    statuses = [sample.get("providerHttpStatus")]
    for row in rounds:
        if (not isinstance(row, dict) or type(row.get("round")) is not int or row["round"] < 0
                or row.get("terminalReceived") is not True
                or any(row.get(flag) is not None and row.get(flag) is not False
                       for flag in ("providerTimingTruncated", "reasoningControlsTruncated"))):
            return False
        timings = row.get("providerTimingObservations")
        if timings is None:
            timings = []
        if not isinstance(timings, list) or any(not isinstance(item, dict) for item in timings):
            return False
        statuses.extend(item.get("httpStatus") for item in timings)
    known = [status for status in statuses if status is not None]
    if not execution_receipt_shape_valid(sample):
        return False
    identities = sample_execution_identities(sample)
    single_namespaces = ("physical", "physicalAttemptIdHash", "invocation",
                         "invocationIdHash", "requestIdHash", "generationIdHash")
    return (all(type(status) is int and 200 <= status <= 299 for status in known)
            and len(set(known)) <= 1
            and all(sum(kind == namespace for kind, _ in identities) <= 1
                    for namespace in single_namespaces))


def visible_successful_debt_evidence(sample, allowance, debt):
    """Require corroborated final usage for a successful current calibration stage."""
    complete = ("stop", "eos", "end_turn", "response.completed", "completed")
    rounds = sample.get("rounds")
    if (sample.get("outcome") != "PASSED" or sample.get("category") != "speed"
            or sample.get("workload") != "visible_answer_canary_v1"
            or sample.get("requestAdmitted") is not True
            or sample.get("requestDispatched") is not True or sample.get("terminalReceived") is not True
            or type(sample.get("providerHttpStatus")) is not int or not 200 <= sample["providerHttpStatus"] <= 299
            or type(sample.get("outputCharacters")) is not int or sample["outputCharacters"] <= 0
            or any(sample.get(key) is not None for key in ("failure", "failureCategory", "assistedOutcome", "runtimeCleanup"))
            or any(sample.get(key) is not None and sample.get(key) is not False
                   for key in ("estimatedTokens", "answerTruncated", "dispositionOnly"))
            or any(type(sample.get(key, 0)) is not int or sample.get(key, 0) != 0
                   for key in ("toolCalls", "reconnectAttempts"))
            or sample.get("runtimeExecutions") not in (None, [])
            or not isinstance(rounds, list) or len(rounds) != 1 or not isinstance(rounds[0], dict)):
        return False
    round_receipt = rounds[0]
    for receipt in (sample, round_receipt):
        reason = receipt.get("finishReason")
        if (not isinstance(reason, str) or reason.lower() not in complete
                or receipt.get("outputTokenConfidence") != "final_reported"
                or receipt.get("reasoningTokenConfidence") != "final_reported"
                or type(receipt.get("reasoningTokens")) is not int or receipt["reasoningTokens"] != debt
                or type(receipt.get("outputTokens")) is not int or not debt < receipt["outputTokens"] <= allowance):
            return False
    return (round_receipt.get("terminalReceived") is True
            and (round_receipt.get("estimatedOutput") is None or round_receipt.get("estimatedOutput") is False)
            and sample["outputTokens"] == round_receipt["outputTokens"])


def visible_failed_debt_evidence(sample, allowance, debt):
    """Match the retired cutoff boundary before using a failed probe's debt."""
    cutoff = ("length", "max_tokens", "output_limit")
    failure = sample.get("failure")
    if failure is not None and not isinstance(failure, dict):
        return False
    failure = failure or {}
    details = failure.get("providerFailureDetails")
    if details is not None and not isinstance(details, dict):
        return False
    details = details or {}
    code = failure.get("code")
    if code is None:
        code = sample.get("failureCategory")
    reason = sample.get("finishReason")
    if (sample.get("outcome") not in ("PARTIAL", "ERROR", "FAILED")
            or sample.get("category") != "speed"
            or sample.get("workload") != "visible_answer_canary_v1"
            or failure.get("owner") == "user"
            or code not in ("OUTPUT_BUDGET_EXHAUSTED", "NO_VISIBLE_ANSWER", "OUTPUT_LIMIT", "MODEL_QUALITY")
            or not isinstance(reason, str) or reason.lower() not in cutoff
            or sample.get("terminalReceived") is not True or sample.get("requestDispatched") is not True
            or (sample.get("requestAdmitted") is not None and sample.get("requestAdmitted") is not True)
            or type(sample.get("providerHttpStatus")) is not int or not 200 <= sample["providerHttpStatus"] <= 299
            or sample.get("cleanupReceipt") != "not_required"
            or sample.get("runtimeCleanup") is not None or sample.get("runtimeExecutions") not in (None, [])
            or sample.get("gatewayJobIdHash") is not None
            or any(type(sample.get(key, 0)) is not int or sample.get(key, 0) != 0
                   for key in ("toolCalls", "reconnectAttempts"))
            or details.get("requires_reconciliation") is True or details.get("remote_acceptance") == "UNKNOWN"):
        return False
    output = sample.get("outputTokens")
    missing = (type(output) is int and output == 0 and sample.get("estimatedTokens") is True
               and sample.get("outputTokenConfidence") == "unknown" and sample.get("outputTokenSource") == "unknown")
    if not missing and (type(output) is not int or not debt <= output <= allowance):
        return False
    rounds = sample.get("rounds")
    if rounds is None:
        rounds = []
    if not isinstance(rounds, list) or len(rounds) > 1 or any(not isinstance(row, dict) for row in rounds):
        return False
    if rounds:
        row = rounds[0]
        if row.get("terminalReceived") is not True:
            return False
        finish = row.get("finishReason")
        if finish is not None and (not isinstance(finish, str) or finish.lower() not in cutoff):
            return False
        if row.get("reasoningTokenConfidence") == "final_reported" and (
                type(row.get("reasoningTokens")) is not int or row["reasoningTokens"] != debt):
            return False
        if row.get("outputTokenConfidence") == "final_reported":
            measured = row.get("outputTokens")
            if (type(measured) is not int or not debt <= measured <= allowance
                    or sample.get("outputTokenConfidence") == "final_reported" and measured != output):
                return False
    return True


def visible_calibration_debt_evidence(stages, budget):
    """Recompute current calibration allowances from independently reported stage debt."""
    if not 2 <= len(stages) <= 4:
        return False
    visible, ceiling = budget["visibleAnswerReserveTokens"], budget["ceilingTokens"]
    low = peak = None
    for index, stage in enumerate(stages[:-1]):
        sample = stage["sample"]
        cap = sample.get("effectiveRequestOutputTokens")
        if cap is None:
            cap = sample.get("requestedOutputTokens")
        next_sample = stages[index + 1]["sample"]
        next_cap = next_sample.get("effectiveRequestOutputTokens")
        if next_cap is None:
            next_cap = next_sample.get("requestedOutputTokens")
        debt = sample.get("reasoningTokens")
        if (type(cap) is not int or type(next_cap) is not int or type(debt) is not int
                or not visible <= cap < next_cap <= ceiling or not 0 < debt <= cap
                or sample.get("reasoningTokenConfidence") != "final_reported"):
            return False
        low = debt if low is None else min(low, debt)
        peak = debt if peak is None else max(peak, debt)
        if stage.get("passed") is True:
            # Match benchmarkCalibratedReasoningReserve: the successful probe
            # reserves both peak reasoning and observed variability.
            if not visible_successful_debt_evidence(sample, cap, debt) or peak > ceiling - visible:
                return False
            reserve = min(ceiling - visible, peak + max(peak, 2 * (peak - low)))
            source = "successful-probe-reasoning-plus-visible-envelope"
        elif stage.get("passed") is False:
            if not visible_failed_debt_evidence(sample, cap, debt):
                return False
            reserve = debt
            source = "reported-reasoning-plus-visible-envelope"
        else:
            return False
        required = visible + reserve
        if not cap < required <= ceiling:
            return False
        # The third and final adjustment uses the remaining configured cap.
        if next_cap != (ceiling if index == 2 else required):
            return False
    return (type(budget.get("minimumObservedReasoning")) is int
            and type(budget.get("maximumObservedReasoning")) is int
            and budget["minimumObservedReasoning"] == low
            and budget["maximumObservedReasoning"] == peak
            and budget["reasoningReserveTokens"] == reserve
            and budget.get("source") == source)


def visible_budget_evidence(run, stages):
    """Reject a declared remote envelope that contradicts its final probe."""
    if run.get("local") is True:
        return True
    readiness = run["readiness"]
    policy = "benchmark-visible-answer-v2"
    budgets = readiness.get("outputBudgets")
    declared = (run.get("outputBudgetPolicy"), readiness.get("outputBudgetPolicy"))
    # The v5 workload runner always declares the policy in both the run and
    # readiness receipt, and non-profile-settings speed runs carry a plan.
    # Keep historical compatibility without letting a current receipt omit it.
    if readiness.get("workloadQualificationPolicy") == "benchmark-workload-readiness-v5" and declared != (policy, policy):
        return False
    if policy not in declared and not budgets:
        return True  # Historical exports did not declare this envelope.
    if any(value not in (None, policy) for value in declared):
        return False
    budget = budgets.get("speed") if isinstance(budgets, dict) else None
    if not isinstance(budget, dict) or budget.get("policy") != policy or budget.get("category") != "speed":
        return False
    allowance, visible, reasoning, ceiling = (budget.get(key) for key in
        ("outputTokens", "visibleAnswerReserveTokens", "reasoningReserveTokens", "ceilingTokens"))
    mandatory = budget.get("reasoningMandatory")
    if (mandatory is not None and type(mandatory) is not bool
            or any(type(value) is not int for value in (allowance, visible, reasoning, ceiling))
            or not (0 < visible and 0 <= reasoning and visible + reasoning <= allowance <= ceiling <= 2**31 - 1)
            or budget.get("reasoningMandatory") is True and reasoning == 0):
        return False
    # Every admitted remote calibration stage must describe one retired
    # generation. A valid final sample cannot hide an ambiguous earlier probe.
    if any(not visible_single_generation_consistent(stage["sample"]) for stage in stages):
        return False
    # Current adjusted plans require the complete reported-debt arithmetic.
    # Historical unmarked envelopes remain readable without inventing measurements.
    if (readiness.get("workloadQualificationPolicy") == "benchmark-workload-readiness-v5"
            and len(stages) > 1 and not visible_calibration_debt_evidence(stages, budget)):
        return False
    sample = stages[-1]["sample"]
    previous, source = budget.get("previousOutputTokens"), budget.get("sourceProbeId")
    if len(stages) == 1:
        if previous is not None or source is not None:
            return False
    else:
        prior = stages[-2].get("sample")
        if (not isinstance(prior, dict) or not execution_identity_bound(prior)
                or source != prior.get("attemptId") or type(previous) is not int
                or not visible <= previous < allowance):
            return False
        prior_cap = prior.get("effectiveRequestOutputTokens")
        if prior_cap is None:
            prior_cap = prior.get("requestedOutputTokens")
        if prior_cap is not None and (type(prior_cap) is not int or prior_cap != previous):
            return False
    # Every observed earlier allowance must agree with the same policy and
    # strictly increasing calibration sequence. Unknown historical allowances
    # remain unknown; the final decision still binds the penultimate allowance.
    last_known = None
    for index, stage in enumerate(stages[:-1]):
        earlier = stage.get("sample")
        if not isinstance(earlier, dict) or earlier.get("outputBudgetPolicy") not in (None, policy):
            return False
        observed = earlier.get("effectiveRequestOutputTokens")
        if observed is None:
            observed = earlier.get("requestedOutputTokens")
        if index == len(stages) - 2 and observed is None:
            observed = previous
        if observed is None:
            continue
        if (type(observed) is not int or not visible <= observed < allowance
                or last_known is not None and observed <= last_known):
            return False
        if not earlier_visible_usage_consistent(earlier, observed):
            return False
        last_known = observed
    if sample.get("outputBudgetPolicy") not in (None, policy):
        return False
    cap = sample.get("effectiveRequestOutputTokens")
    if cap is None:
        cap = sample.get("requestedOutputTokens")
    if cap is not None and (type(cap) is not int or cap != allowance):
        return False
    # Mirror the app's final usage contradiction checks. Missing/estimated
    # counts are not provider confirmation and are not treated as measured zero.
    rounds = sample.get("rounds") or []
    if not isinstance(rounds, list) or any(not isinstance(row, dict) for row in rounds):
        return False
    projections = [sample] + (rounds if len(rounds) == 1 else [])
    outputs, debts = [], []
    for projection in projections:
        for confidence, field, values in (("outputTokenConfidence", "outputTokens", outputs),
                                          ("reasoningTokenConfidence", "reasoningTokens", debts)):
            if projection.get(confidence) == "final_reported" and projection.get(field) is not None:
                value = projection[field]
                if type(value) is not int:
                    return False
                values.append(value)
    return (len(set(outputs)) <= 1 and len(set(debts)) <= 1
            and all(0 < value <= allowance for value in outputs)
            and all(0 <= value < allowance and value <= allowance - visible for value in debts)
            and not (outputs and debts and debts[0] >= outputs[0]))


def visible_readiness_terminal_evidence(run, probes, passed, checks):
    """Only the final admitted calibration stage can qualify the workload."""
    stages = [probe for probe in probes
              if isinstance(probe.get("id"), str) and probe["id"].startswith("readiness-visible-answer-")]
    if not 1 <= len(stages) <= 4:
        return False
    if [probe["id"] for probe in stages] != [f"readiness-visible-answer-{index}" for index in range(len(stages))]:
        return False
    if any(probe.get("state") != "TERMINAL" for probe in stages) or stages[-1] not in passed:
        return False
    # A failed calibration is still a physical execution. A stage label or
    # TERMINAL flag alone cannot establish that a previous request was retired.
    for probe in stages:
        sample = probe.get("sample")
        if (not isinstance(sample, dict) or sample.get("testId") != probe["id"]
                or not terminal_dispatch_evidence(sample) or not execution_identity_bound(sample)
                or (probe["passed"] and sample.get("outcome") != "PASSED")
                or (not probe["passed"] and sample.get("outcome") not in ("PARTIAL", "ERROR", "FAILED"))):
            return False
    check = next(check for check in checks if check["id"] == "workload:visible-answer")
    return (readiness_sample_matches(check.get("sample"), stages[-1]["sample"])
            and visible_budget_evidence(run, stages))


def manifest_readiness_checks(run):
    """Derive mandatory workload and schema checks from the frozen case population."""
    manifest = run.get("caseManifest")
    version = run.get("suiteVersion")
    if not isinstance(manifest, list) or not manifest or type(version) is not int:
        return None
    required = set()
    schemas = set()
    tools = speed = engineering = False
    for case in manifest:
        if not isinstance(case, dict) or not isinstance(case.get("category"), str) or not case["category"]:
            return None
        schema = case.get("responseSchemaJson")
        if schema is not None:
            if not isinstance(schema, str) or not schema.strip():
                return None
            schemas.add("json:" + hashlib.sha256(schema.encode("utf-8")).hexdigest())
        tools |= case["category"] == "tools"
        speed |= case["category"] == "speed"
        engineering |= case.get("workload") == "github_engineering_fixture_v1"
    required.update(schemas)
    if not schemas or run.get("readiness", {}).get("policy") == "benchmark-readiness-scoped-v1":
        required.add("initialization")
    # A target-qualified run cannot omit the tool prerequisite on the basis of
    # unsupported capability: its planned tool fixtures must actually qualify.
    if tools:
        required.add("tools")
    if version >= 16:
        if speed:
            required.add("workload:visible-answer")
        if engineering:
            required.update(("tools", "workload:engineering-chain"))
    return required


def readiness_scope_and_time_valid(readiness):
    """Full readiness requires an unblocked typed scope and Android Long timestamps."""
    blocked = readiness.get("scopedBlockedCheckIds", [])
    started, finished = readiness.get("startedAt"), readiness.get("finishedAt")
    return (isinstance(blocked, list) and not blocked
            and type(started) is int and type(finished) is int
            and 0 <= started <= finished <= 2**63 - 1)


def readiness_run_time_valid(run, readiness):
    """Known run bounds must contain the complete readiness interval."""
    started, finished = readiness["startedAt"], readiness["finishedAt"]
    if "startedAt" in run:
        bound = run["startedAt"]
        if type(bound) is not int or not 0 <= bound <= started:
            return False
    bound = run.get("endedAt")
    return bound is None or type(bound) is int and finished <= bound <= 2**63 - 1


def readiness_terminal_evidence(run):
    """Recompute full readiness from serialized checks and fresh probe receipts."""
    readiness = run.get("readiness")
    if not isinstance(readiness, dict):
        return False
    # Kotlin's computed ready property has no serialized backing field.
    if ("ready" in readiness and readiness["ready"] is not True
            or readiness.get("reuse") is not None
            or readiness.get("policy") == "benchmark-readiness-quick-retest-v1"
            or readiness.get("executionPolicy") != run.get("executionPolicy")
            or readiness.get("rootFailure") is not None
            or not readiness_scope_and_time_valid(readiness)
            or not readiness_run_time_valid(run, readiness)):
        return False
    required, checks = readiness.get("requiredCheckIds"), readiness.get("checks")
    if (not isinstance(required, list) or not required
            or any(not isinstance(key, str) or not key.strip() for key in required)
            or len(set(required)) != len(required) or not isinstance(checks, list)
            or any(not isinstance(check, dict) or not isinstance(check.get("id"), str) for check in checks)):
        return False
    manifest_required = manifest_readiness_checks(run)
    if manifest_required is None or not manifest_required.issubset(required):
        return False
    for key in required:
        matching = [check for check in checks if check["id"] == key]
        if len(matching) != 1 or matching[0].get("status") != "PASSED":
            return False
    probes = readiness.get("probes")
    if not isinstance(probes, list) or not probes:
        return False
    passed = []
    for probe in probes:
        if not isinstance(probe, dict) or type(probe.get("passed")) is not bool:
            return False
        if not probe["passed"]:
            continue  # Retain failed calibration attempts; they cannot qualify readiness.
        sample = probe.get("sample")
        if (probe.get("state") != "TERMINAL" or not isinstance(sample, dict)
                or not isinstance(probe.get("id"), str) or not probe["id"].strip()
                or sample.get("testId") != probe["id"] or not readiness_probe_pass_consistent(sample)
                or not terminal_dispatch_evidence(sample) or not execution_identity_bound(sample)):
            return False
        passed.append(probe)
    if "initialization" in manifest_required:
        # The full text canary runs once. A second receipt cannot be hidden
        # by filtering to successful probes. Remote initialization is bound
        # to that exact sample; local native probes can refresh the metadata
        # check with a later native-generation sample.
        text_probes = [probe for probe in probes if probe.get("id") == "readiness-text"]
        if len(text_probes) != 1 or text_probes[0] not in passed:
            return False
        if run.get("local") is False and not single_workload_readiness_evidence(
                probes, passed, checks, "initialization", "readiness-text"):
            return False
    # Workload checks are not interchangeable: an initialization probe cannot
    # establish tool, engineering-chain or visible-answer readiness.
    for check_id, probe_id in (("tools", "readiness-tools"),
                               ("workload:engineering-chain", "readiness-engineering-chain")):
        if (check_id in required
                and not single_workload_readiness_evidence(probes, passed, checks, check_id, probe_id)):
            return False
    if ("workload:visible-answer" in required
            and not visible_readiness_terminal_evidence(run, probes, passed, checks)):
        return False
    # Full schema readiness requires three fresh observations of one exact
    # schema and one loaded configuration (local) or wire format (remote).
    for check_id in required:
        if not check_id.startswith("json:"):
            continue
        digest = check_id[5:]
        if re.fullmatch("[a-f0-9]{64}", digest) is None:
            return False
        modes = readiness.get("schemaModes")
        mode = modes.get(digest) if isinstance(modes, dict) else None
        local = run.get("local")
        if local is True and mode in ("NATIVE_JSON_SAFE_V1", "PROMPT_JSON_VERIFIED_V1"):
            requested_mode = mode
        elif local is False and mode in ("NATIVE_JSON_SAFE_V1", "PROVIDER_JSON_OBJECT_V1", "PROMPT_JSON_REMOTE_VERIFIED_V1"):
            requested_mode = "NATIVE_JSON_SAFE_V1"
        else:
            return False
        expected_ids = [f"readiness-json-{digest[:12]}-{requested_mode.lower()}-{index}" for index in range(3)]
        # The selected mode has exactly three sequential probes. Do not hide
        # contradictory failed, running or wrong-schema receipts by filtering
        # them out before checking the selected sequence.
        matching = [probe for probe in probes if probe.get("id") in expected_ids]
        if ([probe["id"] for probe in matching] != expected_ids
                or any(probe not in passed or probe.get("schemaDigest") != digest
                       or probe.get("structuredOutputMode") != mode for probe in matching)):
            return False
        if local:
            keys = [probe.get("compatibilityKey") for probe in matching]
            if not all(isinstance(key, str) and key.strip() and key == keys[0] for key in keys):
                return False
        else:
            formats = []
            for probe in matching:
                fields = probe["sample"].get("adapterRequestSettings")
                if not isinstance(fields, dict) or fields.get("responseSchemaDigest") != digest:
                    return False
                wire, contract, fmt = (fields.get(key) for key in ("responseFormatMode", "responseSchemaContract", "responseFormatDigest"))
                allowed = {"NATIVE_JSON_SAFE_V1": ("JSON_SCHEMA_STRICT", "JSON_SCHEMA"),
                           "PROVIDER_JSON_OBJECT_V1": ("JSON_OBJECT",),
                           "PROMPT_JSON_REMOTE_VERIFIED_V1": ("PROMPT_ONLY",)}
                if wire not in allowed[mode] or contract not in ("CHAT_COMPLETIONS", "OPENAI_RESPONSES", "ANTHROPIC_MESSAGES", "GOOGLE_CONTENT"):
                    return False
                if (wire == "PROMPT_ONLY" and fmt is not None or wire != "PROMPT_ONLY"
                        and (not isinstance(fmt, str) or re.fullmatch("[a-f0-9]{64}", fmt) is None)):
                    return False
                formats.append((wire, contract, fmt))
            if any(value != formats[0] for value in formats):
                return False
    return bool(passed)


def missing_execution_identity(sample):
    """A dispatched terminal failure or warmup needs ownership just like a pass."""
    return (sample.get("outcome") == "PASSED" or terminal_dispatch_evidence(sample)) and not execution_identity_bound(sample)


def workflow_call_counters_bound(assessment, completed):
    """Bind independent workflow observations to possible typed call totals."""
    attempted, successful = assessment.get("attemptedCalls"), assessment.get("successfulCalls")
    return (type(attempted) is int and type(successful) is int
            and 0 <= successful <= attempted <= 2147483647
            and (not completed or attempted > 0))


def workflow_recovery_consistent(assessment, completed):
    """A recovered workflow cannot also be first-pass or unfinished."""
    first_pass = assessment.get("firstPassWorkflowCompleted")
    recovered = assessment.get("recoveredWorkflowCompleted")
    if any(value is not None and type(value) is not bool for value in (first_pass, recovered)):
        return False
    if first_pass is True and not completed:
        return False
    return recovered is not True or (completed and first_pass is not True)


def terminal_workflow_delivery(sample):
    if (sample.get("evidenceScope") != "OFFLINE_ENGINEERING_SIMULATION"
            or not terminal_dispatch_evidence(sample)
            or sample.get("outcome") not in ("PASSED", "FAILED")):
        return None
    assessment = sample.get("toolAssessment")
    validation = sample.get("validation")
    if not isinstance(assessment, dict):
        return None
    completed = assessment.get("workflowCompleted")
    if (type(completed) is not bool or not workflow_call_counters_bound(assessment, completed)
            or not workflow_recovery_consistent(assessment, completed)):
        return None
    if completed is False:
        return False
    if (not successful_transport_status_consistent(sample) or output_cutoff_observation(sample) is not False
            or not repair_finish_allowed(sample.get("finishReason"))):
        return None
    if not isinstance(validation, dict):
        return None
    checks = [validation.get(key) for key in ("factualCorrect", "formatCompliant", "protocolCompliant")]
    if any(check is False for check in checks):
        return False
    return True if all(check is True for check in checks) else None


def first_pass_workflow_evidence(sample):
    """A first-pass claim must belong to a settled, consistent tool workflow."""
    if not terminal_dispatch_evidence(sample) or sample.get("outcome") not in ("PASSED", "FAILED"):
        return None
    assessment = sample.get("toolAssessment")
    if not isinstance(assessment, dict):
        return None
    first_pass = assessment.get("firstPassWorkflowCompleted")
    completed = assessment.get("workflowCompleted")
    if type(first_pass) is not bool or type(completed) is not bool or (first_pass and not completed):
        return None
    if (not workflow_call_counters_bound(assessment, completed)
            or not workflow_recovery_consistent(assessment, completed)):
        return None
    if first_pass and not successful_transport_status_consistent(sample):
        return None
    return first_pass


def engineering_call_disposition_bound(call):
    """A complete inventory requires settled, dispatch-consistent call dispositions."""
    disposition = call.get("disposition")
    if disposition in ("EXECUTED_SUCCESS", "EXECUTED_EXPECTED_ERROR", "EXECUTED_ERROR"):
        return call.get("dispatched") is True
    if disposition in ("REJECTED_BUDGET", "REJECTED_BEFORE_DISPATCH"):
        return call.get("dispatched") is False
    # REQUESTED, unconfirmed dispatch and unknown values cannot establish a
    # complete terminal inventory, even when the successful-call totals match.
    return False


def engineering_call_counts(sample):
    """Require the complete, unambiguous call inventory for a verified delivery."""
    receipts = {}
    ordinals = set()
    inventory = sample.get("fixtureCallReceipts")
    if not isinstance(inventory, list):
        return None
    for call in inventory:
        if not isinstance(call, dict) or not engineering_call_disposition_bound(call):
            return None
        call_id, ordinal, round_index = call.get("callIdHash"), call.get("ordinal"), call.get("round")
        if not isinstance(call_id, str) or not call_id.strip() or type(ordinal) is not int or not 1 <= ordinal <= 2**31 - 1:
            return None
        if type(round_index) is not int or not 0 <= round_index <= 2**31 - 1:
            return None
        if call_id in receipts:
            if not readiness_sample_matches(receipts[call_id], call):
                return None
            continue
        if ordinal in ordinals:
            return None
        ordinals.add(ordinal)
        receipts[call_id] = call
    assessment = sample.get("toolAssessment")
    if not isinstance(assessment, dict):
        return None
    if (not receipts or type(assessment.get("attemptedCalls")) is not int
            or assessment["attemptedCalls"] != len(receipts) or ordinals != set(range(1, len(receipts) + 1))):
        return None
    # Storage order is not execution order. The global ordinal must not move
    # backward through model rounds, even when all call totals reconcile.
    ordered = sorted(receipts.values(), key=lambda call: call["ordinal"])
    if any(left["round"] > right["round"] for left, right in zip(ordered, ordered[1:])):
        return None
    successful = [call for call in receipts.values() if call.get("disposition") == "EXECUTED_SUCCESS"]
    if (type(assessment.get("successfulCalls")) is not int or assessment["successfulCalls"] != len(successful)
            or any(call.get("dispatched") is not True or call.get("schemaValid") is not True
                   or type(call.get("relevantProgress")) is not bool for call in successful)):
        return None
    return sum(call["relevantProgress"] for call in successful), len(successful)


def verify_observed_ratio(target, threshold, count, denominator):
    if not isinstance(target, dict) or (target.get("count"), target.get("plannedOrObserved")) != (count, denominator):
        return None
    return ratio_met(target, threshold)


def fixture_content_bound(fixture, sample):
    """Require the actual sample's fixture identity, not just its workload label."""
    digest = fixture.get("contentHash")
    return (isinstance(digest, str) and re.fullmatch("[a-f0-9]{64}", digest) is not None
            and sample.get("fixtureContentHash") == digest)


def fixture_question_ids(fixture):
    """Require a typed, unambiguous question inventory before counting evidence."""
    questions = fixture.get("intelligenceQuestions", [])
    if not isinstance(questions, list):
        return None
    ids = []
    for question in questions:
        if not isinstance(question, dict):
            return None
        identity = question.get("id")
        if not isinstance(identity, str) or not identity.strip():
            return None
        ids.append(identity)
    return ids if len(ids) == len(set(ids)) else None


def unexpected_unit_observations(fixture, sample):
    """Count only settled, consistent observations from the owned diagnostic vocabulary."""
    if (not terminal_dispatch_evidence(sample) or sample.get("outcome") not in ("PASSED", "FAILED")
            or output_cutoff_observation(sample) is not False
            or not successful_transport_status_consistent(sample)
            or not repair_finish_allowed(sample.get("finishReason"))):
        return None
    evidence = sample.get("intelligenceSemantics")
    version = fixture.get("fixtureSetVersion")
    if (not isinstance(evidence, dict) or evidence.get("status") != "GRADED"
            or type(version) is not int or not 0 < version <= 2**31 - 1
            or type(evidence.get("fixtureVersion")) is not int or evidence["fixtureVersion"] != version):
        return None
    answers = evidence.get("answerObservations")
    question_ids = fixture_question_ids(fixture)
    if question_ids is None or not isinstance(answers, dict) or set(answers) != set(question_ids):
        return None
    matching_reasons = (None, "UNEXPECTED_JSON_TYPE", "BOX_LABEL_REPRESENTATION_MISMATCH",
                        "NUMERIC_REPRESENTATION_MISMATCH", "UNEXPECTED_UNIT",
                        "FRACTION_REPRESENTATION_MISMATCH", "QUANTITY_REPRESENTATION_MISMATCH")
    nonmatching_reasons = ("INCORRECT_OR_AMBIGUOUS_BOX_LABEL", "INCORRECT_VALUE", "INCORRECT_UNIT",
                           "VALUE_OR_FORMAT_MISMATCH", "INVALID_FRACTION")
    for answer in answers.values():
        if not isinstance(answer, dict):
            return None
        match, reason = answer.get("semanticValueMatch"), answer.get("reason")
        if type(match) is not bool or reason not in (matching_reasons if match else nonmatching_reasons):
            return None
        if "originalValueGrade" in answer and answer["originalValueGrade"] is not (reason in (None, "UNEXPECTED_JSON_TYPE")):
            return None
    return sum(answer.get("reason") == "UNEXPECTED_UNIT" for answer in answers.values())


def semantic_qualification_projection(evidence):
    """Retain malformed observations too; never collapse them into missing evidence."""
    if not isinstance(evidence, dict):
        return evidence
    answers = evidence.get("answerObservations")
    return {
        "status": evidence.get("status"), "fixtureVersion": evidence.get("fixtureVersion"),
        "answerObservations": {
            key: {field: value[field] for field in ("semanticValueMatch", "reason", "originalValueGrade") if field in value}
            if isinstance(value, dict) else value for key, value in answers.items()
        } if isinstance(answers, dict) else answers,
    }


def provider_cache_projection(sample):
    """Bind provider cache measurements, not configured cache policy or storage IDs."""
    rounds = sample.get("rounds")
    if rounds is None:
        rounds = []
    def project(receipts):
        if not isinstance(receipts, list):
            return receipts
        return [{key: row.get(key) for key in ("invocationIdHash", "cachedPromptTokens", "phase")}
                if isinstance(row, dict) else row for row in receipts]
    return {"reportedCachedPromptTokens": sample.get("reportedCachedPromptTokens"),
            "cacheRegime": sample.get("cacheRegime"),
            "roundCacheObservations": [project(row.get("cacheObservations")) if isinstance(row, dict) else row
                                       for row in rounds] if isinstance(rounds, list) else rounds}


def provider_cache_observation(sample):
    """Unknown is not uncached; interim receipts cannot establish a final cache regime."""
    projection = provider_cache_projection(sample)
    counts, finals, pending = [], {}, set()
    summary = projection["reportedCachedPromptTokens"]
    if summary is not None and (type(summary) is not int or not 0 <= summary <= 2**31 - 1):
        return "contradictory"
    rounds = projection["roundCacheObservations"]
    if not isinstance(rounds, list):
        return "contradictory"
    saw_nonfinal = False
    for receipts in rounds:
        if receipts is None:
            continue
        if not isinstance(receipts, list):
            return "contradictory"
        for receipt in receipts:
            if not isinstance(receipt, dict):
                return "contradictory"
            count, phase, invocation = (receipt.get(key) for key in
                                        ("cachedPromptTokens", "phase", "invocationIdHash"))
            if (type(count) is not int or not 0 <= count <= 2**31 - 1
                    or phase not in ("INITIAL", "INTERIM", "PARTIAL", "FINAL")
                    or invocation is not None and (not isinstance(invocation, str) or not invocation.strip()
                                                   or invocation != invocation.strip())):
                return "contradictory"
            if phase == "FINAL":
                counts.append(count)
                if invocation is not None and finals.setdefault(invocation, count) != count:
                    return "contradictory"
            else:
                saw_nonfinal = True
                pending.add(invocation)
    # The legacy scalar is updated by non-final usage events, too. Without a
    # matching final invocation it cannot resolve an incomplete observation.
    if pending.difference(finals):
        return "unknown"
    if summary is not None and not saw_nonfinal:
        counts.append(summary)
    states = {"cached" if count else "uncached" for count in counts}
    return "mixed" if len(states) > 1 else next(iter(states), "unknown")


def scored_visible_envelope_evidence(run, samples):
    """Bind current remote speed measurements to their qualified effective cap.

    A historical or local run has no new remote envelope requirement. A planned
    or requested cap alone is not an observation of the effective request.
    """
    readiness = run.get("readiness")
    if run.get("local") is True or not isinstance(readiness, dict) or readiness.get("workloadQualificationPolicy") != "benchmark-workload-readiness-v5":
        return True
    policy = "benchmark-visible-answer-v2"
    budgets = readiness.get("outputBudgets")
    budget = budgets.get("speed") if isinstance(budgets, dict) else None
    if not isinstance(budget, dict) or budget.get("policy") != policy or budget.get("category") != "speed":
        return False
    cap, ceiling, visible, reserve = (budget.get(key) for key in
        ("outputTokens", "ceilingTokens", "visibleAnswerReserveTokens", "reasoningReserveTokens"))
    if (not all(type(value) is int for value in (cap, ceiling, visible, reserve))
            or not 0 < visible or not 0 <= reserve or not visible + reserve <= cap <= ceiling <= 2**31 - 1
            or run.get("outputBudgetPolicy") != policy or readiness.get("outputBudgetPolicy") != policy):
        return False
    checks = readiness.get("checks")
    if not isinstance(checks, list) or any(not isinstance(check, dict) for check in checks):
        return False
    final = [check for check in checks if check.get("id") == "workload:visible-answer"]
    if len(final) != 1 or final[0].get("status") != "PASSED" or not samples:
        return False
    return all(isinstance(sample, dict) and terminal_dispatch_evidence(sample)
               and sample.get("outputBudgetPolicy") == policy
               and type(sample.get("effectiveRequestOutputTokens")) is int
               and sample["effectiveRequestOutputTokens"] == cap
               for sample in [final[0].get("sample"), *samples])


def fixture_partition_bound(fixture, sample):
    """A measured/warmup partition is evidence, not a truthiness convention."""
    warmup, sample_warmup = fixture.get("warmup", False), sample.get("warmup", False)
    category = fixture.get("category")
    return (type(warmup) is bool and type(sample_warmup) is bool
            and warmup is sample_warmup
            and isinstance(category, str) and bool(category.strip())
            and sample.get("category") == category)


def case_identity_valid(row, field):
    identity = row.get(field)
    return isinstance(identity, str) and bool(identity.strip())


def completed_run_disposition_valid(run):
    """Mirror the typed app's completed, uninterrupted full-run disposition."""
    return (run.get("canceled", False) is False
            and run.get("resumedFromCheckpoint", False) is False
            and run.get("stoppedReason") is None
            and run.get("targetedRetestOfRunId") is None)


def inspect_run(run, targets):
    checks = {}
    mode, policy = run.get("mode"), run.get("executionPolicy")
    samples, fixtures = run.get("samples") or [], run.get("caseManifest") or []
    # Validate identity types before constructing hash-based inventories. A
    # malformed retained identity is unknown evidence, not a new case.
    if (not all(case_identity_valid(s, "testId") for s in samples)
            or not all(case_identity_valid(f, "id") for f in fixtures)):
        return {"evidence": None}
    by_id = {s.get("testId"): s for s in samples}
    fixture_ids = [f.get("id") for f in fixtures]
    measured = [f for f in fixtures if not f.get("warmup")]
    question_inventory = [fixture_question_ids(fixture) for fixture in fixtures]
    if any(ids is None for ids in question_inventory):
        return {"evidence": None}
    questions = [identity for fixture, ids in zip(fixtures, question_inventory)
                 if not fixture.get("warmup") for identity in ids]
    engineering_ids = {f.get("id") for f in measured if f.get("workload") == "github_engineering_fixture_v1"}
    expected_engineering = {"github-engineering-v1:" + key for key in
                            ("release-gate", "security-review", "pagination", "copilot-handshake",
                             "unknown-dispatch", "agent-merge", "copilot-default-off")}
    population = (len(measured) == 62 if mode == "DIAGNOSTIC" else
                  len(measured) == 25 and len(fixtures) == 26 and engineering_ids == expected_engineering)
    valid = (population and len(questions) == len(set(questions)) == 48 and targets.get("policy") == "december-10-benchmark-targets-v1"
             and acceptance_summary_contract_bound(run, targets)
             and targets.get("commit") == run["appCommit"]
             and targets.get("installedApkSetSha256") == run["installedApkSetSha256"]
             and targets.get("evidenceBound") is True and run.get("finished") is True
             and completed_run_disposition_valid(run)
             and run.get("setupMode") == "FULL_QUALIFICATION" and bool(measured)
             and len(set(fixture_ids)) == len(fixture_ids) == len(samples) == len(by_id)
             and set(fixture_ids) == set(by_id) and all(isinstance(i, str) and i for i in fixture_ids)
             and all(fixture_partition_bound(f, by_id[f["id"]]) for f in fixtures))
    # A retained summary cannot bind a sample scored for a different workload or
    # validator. These are the same explicit identity fields checked by the app.
    valid = valid and all(
        fixture_content_bound(f, by_id[f["id"]]) and
        all(isinstance(f.get(field), str) and f[field].strip() and
            by_id[f["id"]].get(field) == f[field] for field in ("workload", "validatorVersion"))
        for f in fixtures)
    if not valid:
        return {"evidence": None}
    if run.get("local") is False and any(
            provider_cache_observation(by_id[f["id"]]) == "contradictory" for f in measured):
        checks["providerCacheEvidence"] = None
    strict_consistent = all(strict_grade_consistent(by_id[f["id"]]) for f in measured)
    if not strict_consistent:
        checks["strictOutcomeEvidence"] = None
    if mode == "DIAGNOSTIC" or policy == ASSISTED:
        passed = sum(by_id[f["id"]].get("outcome") == "PASSED" for f in measured)
        checks["strictSuccess"] = (
            verify_observed_ratio(targets.get("strictSuccess"), 98 if mode == "DIAGNOSTIC" else 95,
                                  passed, len(measured)) if strict_consistent else None)
    if mode == "STANDARD":
        speed = [by_id[f["id"]] for f in measured if f.get("category") == "speed"]
        if not scored_visible_envelope_evidence(run, speed):
            checks["visibleEnvelopeEvidence"] = None
        checks["qualifiedSpeed"] = verify_observed_ratio(
            targets.get("qualifiedSpeed"), TARGETS["qualifiedSpeed"],
            sum(qualified_speed_evidence(sample) for sample in speed),
            len(speed),
        )
        engineering = [by_id[f["id"]] for f in measured if f.get("workload") == "github_engineering_fixture_v1"]
        checks["engineeringStrict"] = (
            verify_observed_ratio(targets.get("engineeringStrict"), TARGETS["engineeringStrict"],
                                  sum(sample.get("outcome") == "PASSED" for sample in engineering), len(engineering))
            if all(strict_grade_consistent(sample) for sample in engineering) else None
        )
        delivered = [terminal_workflow_delivery(sample) for sample in engineering]
        checks["engineeringDelivered"] = (
            verify_observed_ratio(targets.get("engineeringDelivered"), TARGETS["engineeringDelivered"],
                                  delivered.count(True), len(engineering))
            if all(result is not None for result in delivered) else None
        )
        counts = [engineering_call_counts(sample) if result is True else None
                  for sample, result in zip(engineering, delivered)]
        checks["relevantSuccessfulCalls"] = (
            verify_observed_ratio(targets.get("relevantSuccessfulCalls"), TARGETS["relevantSuccessfulCalls"],
                                  sum(count[0] for count in counts), sum(count[1] for count in counts))
            if all(count is not None for count in counts) else None
        )
        first_pass = [first_pass_workflow_evidence(by_id[f["id"]])
                      for f in measured if f.get("category") == "tools"]
        checks["firstPassTools"] = (
            verify_observed_ratio(targets.get("firstPassTools"), TARGETS["firstPassTools"],
                                  first_pass.count(True), len(first_pass))
            if all(type(result) is bool for result in first_pass) else None
        )
    for field in ("visibleBudgetFailures", "unexpectedUnits"):
        count = targets.get(field)
        checks[field] = count == 0 if type(count) is int and count >= 0 else None
    observed = visible_budget_failure_count(samples)
    if observed is None or targets.get("visibleBudgetFailures") != observed:
        checks["visibleBudgetFailures"] = None
    observations = [unexpected_unit_observations(fixture, by_id[fixture["id"]])
                    for fixture in measured if fixture.get("intelligenceQuestions")]
    if not observations or any(value is None for value in observations) or sum(observations) != targets.get("unexpectedUnits"):
        checks["unexpectedUnits"] = None
    return checks


def retained_objects(value):
    return [row for row in value if isinstance(row, dict)] if isinstance(value, list) else []


def receipt_list_valid(value):
    return value is None or isinstance(value, list) and all(isinstance(row, dict) for row in value)


def optional_execution_ids_valid(row, fields):
    return all(row.get(field) is None or isinstance(row[field], str) and bool(row[field].strip())
               for field in fields)


def serving_response_identity_valid(receipt):
    route = receipt.get("servingRoute")
    if route is None:
        return True
    if not isinstance(route, dict):
        return False
    value = route.get("responseIdHash")
    return value is None or isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def execution_receipt_shape_valid(sample):
    """Malformed optional identities or collections cannot establish independent execution."""
    if not optional_execution_ids_valid(sample, ("attemptId", "logicalRequestId", "providerRequestIdHash")):
        return False
    for field in ("physicalRequestIds", "invocationIds"):
        values = sample.get(field)
        if values is not None and (not isinstance(values, list) or
                                   any(not isinstance(value, str) or not value.strip() for value in values)):
            return False
    for field in ("runtimeExecutions", "rounds"):
        if not receipt_list_valid(sample.get(field)):
            return False
    if not all(optional_execution_ids_valid(row, ("physicalAttemptId",))
               for row in retained_objects(sample.get("runtimeExecutions"))):
        return False
    for row in retained_objects(sample.get("rounds")):
        for field in ("providerTimingObservations", "reasoningControls", "cacheObservations"):
            if not receipt_list_valid(row.get(field)):
                return False
            fields = ("invocationIdHash",) if field == "cacheObservations" else (
                "requestIdHash", "generationIdHash", "invocationIdHash", "physicalAttemptIdHash")
            if not all(optional_execution_ids_valid(receipt, fields) for receipt in retained_objects(row.get(field))):
                return False
        if not all(serving_response_identity_valid(receipt)
                   for receipt in retained_objects(row.get("providerTimingObservations"))):
            return False
    return True


def sample_execution_identities(sample):
    """Join raw execution IDs and their hash projections without assuming a serving route."""
    named = set()

    def add(kind, value):
        if isinstance(value, str) and value.strip():
            named.add((kind, value))

    physical = sample.get("physicalRequestIds")
    physical = list(physical) if isinstance(physical, list) else []
    physical.extend(r.get("physicalAttemptId") for r in retained_objects(sample.get("runtimeExecutions"))
                    if r.get("nativeEntered") is True)
    for raw_kind, hash_kind, values in (
            ("physical", "physicalAttemptIdHash", physical),
            ("invocation", "invocationIdHash", sample.get("invocationIds") or [])):
        if not isinstance(values, list):
            continue
        for value in values:
            add(raw_kind, value)
            if isinstance(value, str) and value.strip() and len(value) <= 256:
                add(hash_kind, hashlib.sha256(value.encode()).hexdigest())
    for key in ("attemptId", "logicalRequestId"):
        add(key, sample.get(key))
    for row in retained_objects(sample.get("rounds")):
        for receipt in retained_objects(row.get("providerTimingObservations")) + retained_objects(row.get("reasoningControls")):
            for key in ("requestIdHash", "generationIdHash", "invocationIdHash", "physicalAttemptIdHash"):
                add(key, receipt.get(key))
        # Serving-route response identity describes the same generation, not a
        # separate receipt namespace. Keep valid aliases even in malformed samples.
        for receipt in retained_objects(row.get("providerTimingObservations")):
            route = receipt.get("servingRoute")
            if isinstance(route, dict) and serving_response_identity_valid(receipt):
                add("generationIdHash", route.get("responseIdHash"))
        # Cache observations carry the same invocation hash namespace as
        # provider timing and reasoning receipts, including intermediate frames.
        cache = row.get("cacheObservations")
        if isinstance(cache, list):
            for receipt in cache:
                if isinstance(receipt, dict):
                    add("invocationIdHash", receipt.get("invocationIdHash"))
    add("requestIdHash", sample.get("providerRequestIdHash"))
    return frozenset(named)


def run_execution_identities(run):
    probes = [p["sample"] for p in (run.get("readiness") or {}).get("probes", []) if p.get("sample")]
    return tuple(sample_execution_identities(sample) for sample in [*run.get("samples", []), *probes])


def sample_qualification_projection(sample):
    """Bind per-case observations, not just the aggregate threshold outcomes.

    Exclude export-local storage references and unrelated presentation data.
    """
    fields = ("testId", "workload", "validatorVersion", "fixtureContentHash", "category", "warmup", "outcome",
              "evidenceScope", "requestDispatched", "requestAdmitted", "terminalReceived",
              "dispositionOnly", "timingEligible", "failureCategory",
              "endToEndDurationMs", "admissionWaitMs", "firstTextMs", "lastTextMs", "chunks",
              "referenceDecodeTokens", "referenceTokens", "throughputExclusion", "timingExclusionReason",
              "answerTruncated", "finishReason", "estimatedTokens", "outputCharacters", "toolCalls", "reconnectAttempts",
              "outputBudgetPolicy", "effectiveRequestOutputTokens", "requestedOutputTokens",
              "outputTokens", "outputTokenConfidence", "outputTokenSource", "reasoningTokens", "reasoningTokenConfidence",
              "cleanupReceipt")
    projection = {field: sample.get(field) for field in fields}
    usage_fields = ("outputTokens", "outputTokenConfidence", "reasoningTokens", "reasoningTokenConfidence",
                    "round", "terminalReceived", "finishReason", "estimatedOutput",
                    "providerTimingTruncated", "reasoningControlsTruncated", "reportedModelIds")
    rounds = sample.get("rounds")
    if rounds is None:
        rounds = []
    def project_round(row):
        if not isinstance(row, dict):
            return row
        projected = {field: row.get(field) for field in usage_fields}
        timings = row.get("providerTimingObservations")
        projected["httpStatuses"] = ([item.get("httpStatus") if isinstance(item, dict) else item
                                      for item in timings] if isinstance(timings, list) else timings)
        def project_identity(receipt):
            if not isinstance(receipt, dict):
                return receipt
            identity = {key: receipt.get(key) for key in
                        ("requestIdHash", "generationIdHash", "invocationIdHash", "physicalAttemptIdHash")}
            route = receipt.get("servingRoute")
            identity["responseIdHash"] = (route.get("responseIdHash") if isinstance(route, dict) else route)
            identity["servingRoute"] = route
            return identity
        for key in ("providerTimingObservations", "reasoningControls"):
            receipts = row.get(key)
            projected[key] = ([project_identity(receipt) for receipt in receipts]
                              if isinstance(receipts, list) else receipts)
        return projected
    projection["roundUsage"] = ([project_round(row) for row in rounds]
                                 if isinstance(rounds, list) else rounds)
    projection["providerHttpStatus"] = sample.get("providerHttpStatus")
    projection["successfulDebtDisqualifiers"] = {
        "failurePresent": sample.get("failure") is not None,
        "assistedOutcomePresent": sample.get("assistedOutcome") is not None,
        "runtimeCleanupPresent": sample.get("runtimeCleanup") is not None,
        "unexpectedRuntimeExecutions": sample.get("runtimeExecutions") not in (None, []),
    }
    failure = sample.get("failure")
    projection["failureCode"] = failure.get("code") if isinstance(failure, dict) else failure
    details = failure.get("providerFailureDetails") if isinstance(failure, dict) else None
    projection["failedDebtDisqualifiers"] = {
        "failureOwner": failure.get("owner") if isinstance(failure, dict) else None,
        "failureDetails": ({key: details.get(key) for key in ("requires_reconciliation", "remote_acceptance")}
                           if isinstance(details, dict) else details),
        "gatewayJobPresent": sample.get("gatewayJobIdHash") is not None,
    }
    for group, keys in (
            ("validation", ("factualCorrect", "formatCompliant", "protocolCompliant", "gradePassed")),
            ("toolAssessment", ("firstPassWorkflowCompleted", "workflowCompleted",
                                "recoveredWorkflowCompleted", "attemptedCalls", "successfulCalls"))):
        receipt = sample.get(group)
        projection[group] = ({key: receipt.get(key) for key in keys}
                             if isinstance(receipt, dict) else receipt)
    settings = sample.get("settingsReceipt")
    observed = settings.get("observed") if isinstance(settings, dict) else None
    fields = observed.get("fields") if isinstance(observed, dict) else None
    projection["observedRouteAliases"] = (
        {key: fields.get(key) for key in ("observedProviderRoute", "servingProvider", "providerRouteId",
                                          "servingRouteEvidence", "servingRouteSource")}
        if isinstance(fields, dict) else fields)
    runtime = sample.get("runtimeExecutions")
    def project_native(receipt):
        if not isinstance(receipt, dict):
            return receipt
        load = receipt.get("engineLoad")
        return {**{key: receipt.get(key) for key in ("nativeEntered", "nativeReturned", "physicalAttemptId")},
                "engineLoad": ({key: load.get(key) for key in ("artifactDigest", "runtimeRevision", "actualBackend",
                                                              "backendRegistry", "driverIdentity")}
                               if isinstance(load, dict) else load)}
    projection["nativeSubjectReceipts"] = (
        [project_native(receipt) for receipt in runtime] if isinstance(runtime, list) else runtime)
    assisted = sample.get("assistedOutcome")
    projection["executionPolicyReceipt"] = (
        {key: settings[key] for key in ("executionPolicy",) if key in settings}
        if isinstance(settings, dict) else settings)
    projection["assistanceReceipt"] = (
        {**{key: assisted[key] for key in ("policy", "verifiedWorkflow", "deliveredAnswerMatches",
                                          "taskValidationPassed", "correctedAnswerDigest", "deliverySource",
                                          "publicField", "sourceReceiptIds", "failureCode") if key in assisted},
         "correctedFormat": assisted.get("correctedFormat", False),
         "repair": ({key: assisted["repair"].get(key) for key in
                     ("kind", "outcome", "terminalReceived", "requestDispatched", "finishReason", "answerHash",
                      "failureCode", "validation")}
                    if isinstance(assisted.get("repair"), dict) else assisted.get("repair"))}
        if isinstance(assisted, dict) else assisted)
    projection["intelligenceSemantics"] = semantic_qualification_projection(sample.get("intelligenceSemantics"))
    projection["providerCache"] = provider_cache_projection(sample)
    # Inventory deduplication compares complete retained receipts. Bind that same
    # evidence, including malformed members, rather than a lossy field subset.
    projection["calls"] = sample.get("fixtureCallReceipts")
    return projection


def readiness_sample_projection(sample):
    """Retain the qualification inputs of both the check and probe receipts."""
    if not isinstance(sample, dict):
        return sample
    evidence = sample_qualification_projection(sample)
    for field in ("attemptId", "logicalRequestId", "physicalRequestIds", "invocationIds"):
        evidence[field] = sample.get(field)
    settings = sample.get("adapterRequestSettings")
    evidence["schemaWire"] = {field: settings.get(field) for field in
                              ("responseSchemaDigest", "responseFormatMode", "responseSchemaContract",
                               "responseFormatDigest")} if isinstance(settings, dict) else settings
    return evidence


def observed_qualification_digest(run):
    readiness = run.get("readiness") or {}
    # Bind the actual readiness qualification inputs, not just the resulting
    # boolean or the sample grades. Storage-local references are not identities.
    readiness_fields = ("ready", "policy", "executionPolicy", "reuse", "rootFailure",
                        "scopedBlockedCheckIds", "startedAt", "finishedAt", "requiredCheckIds", "schemaModes",
                        "outputBudgetPolicy", "outputBudgets", "workloadQualificationPolicy")
    evidence = {field: readiness.get(field) for field in readiness_fields}
    evidence["checks"] = [
        {"id": check.get("id"), "status": check.get("status"),
         "sample": readiness_sample_projection(check.get("sample"))}
        if isinstance(check, dict) else check for check in readiness.get("checks") or []]
    evidence["probes"] = []
    for probe in readiness.get("probes") or []:
        if not isinstance(probe, dict):
            evidence["probes"].append(probe)
            continue
        entry = {field: probe.get(field) for field in
                 ("id", "state", "passed", "schemaDigest", "structuredOutputMode", "compatibilityKey")}
        entry["sample"] = readiness_sample_projection(probe.get("sample"))
        evidence["probes"].append(entry)
    projection = {
        "samples": [sample_qualification_projection(sample) for sample in run.get("samples", [])],
        "readiness": evidence,
        "runTimeBounds": {field: run[field] for field in ("startedAt", "endedAt") if field in run},
        "outputBudgetPolicy": run.get("outputBudgetPolicy"),
    }
    encoded = json.dumps(projection, sort_keys=True, separators=(",", ":"), ensure_ascii=True, allow_nan=False)
    return hashlib.sha256(encoded.encode("ascii")).hexdigest()


REPEAT_TIMING_FIELDS = ("endToEndDurationMs", "admissionWaitMs", "firstTextMs", "streamDecodeDurationMs")


def retained_duration_ms(value):
    """A serialized Android Long duration must be nonnegative and representable."""
    return type(value) is int and 0 <= value <= 2**63 - 1


def repeat_observation(run):
    samples = [sample for sample in run["samples"] if not sample.get("warmup")]
    if not samples or any(sample.get("outcome") not in ("PASSED", "FAILED") or not terminal_dispatch_evidence(sample)
                          or not strict_grade_consistent(sample)
                          or not isinstance(sample.get("attemptId"), str) or not sample["attemptId"].strip()
                          or not isinstance(sample.get("physicalRequestIds"), list) or not sample["physicalRequestIds"]
                          or any(not isinstance(i, str) or not i.strip() for i in sample["physicalRequestIds"])
                          for sample in samples):
        return None
    def measured_median(field):
        values = [sample.get(field) for sample in samples]
        return median(values) if all(retained_duration_ms(value) for value in values) else None
    def cache_observation(sample):
        if run.get("local") is True:
            return "not_applicable"
        if run.get("local") is not False:
            return "unknown"
        return provider_cache_observation(sample)

    def qualified_timing(sample, field):
        if (sample.get("outcome") != "PASSED" or cache_observation(sample) == "contradictory"
                or output_cutoff_observation(sample) is not False
                or sample.get("category") == "speed" and (
                    not qualified_speed_evidence(sample) or not scored_visible_envelope_evidence(run, [sample]))):
            return None
        # Do not credit a rejected final generation as a successful repeat.
        # Tool-only fixtures may intentionally finish on a tool request;
        # engineering delivery requires a completed answer.
        finish = sample.get("finishReason")
        if not repair_finish_allowed(finish) and not (
                sample.get("category") == "tools"
                and sample.get("workload") != "github_engineering_fixture_v1"
                and isinstance(finish, str)
                and finish.strip().lower() in {"tool_calls", "function_call", "tool_use"}):
            return None
        # These are retained stream phase observations, not provider-only or
        # tool-dispatch latency. Require the same qualified speed envelope.
        if field in ("firstTextMs", "streamDecodeDurationMs"):
            if sample.get("category") != "speed":
                return None
            return (sample["firstTextMs"] if field == "firstTextMs"
                    else sample["lastTextMs"] - sample["firstTextMs"])
        value = sample.get(field)
        return value if retained_duration_ms(value) else None

    return {"outcomes": {sample["testId"]: sample["outcome"] for sample in samples},
            "medianEndToEndMs": measured_median("endToEndDurationMs"),
            "medianAdmissionWaitMs": measured_median("admissionWaitMs"),
            "caseProviderCache": {sample["testId"]: cache_observation(sample) for sample in samples},
            "caseTimings": {sample["testId"]: {
                field: qualified_timing(sample, field)
                for field in REPEAT_TIMING_FIELDS} for sample in samples}}


def repeated_case_timing(members, case, field):
    """Only summarize complete, independent passing observations of the same case.

    Match the app's descriptive nearest-rank p95 minimum of three observations;
    missing or failed runs are never dropped to improve a distribution.
    """
    values = [member["caseTimings"][case][field] for member in members.values()]
    known = sorted(value for value in values if retained_duration_ms(value))
    complete = len(known) == len(values) and len(values) >= 2
    return {"plannedRepeats": len(values), "sampleCount": len(known),
            "medianMs": median(known) if complete else None,
            "p95Ms": known[(95 * len(known) + 99) // 100 - 1] if complete and len(known) >= 3 else None}


def repeated_provider_cache(members, case):
    """Describe retained provider observations separately from descriptive timing."""
    observations = {run_id: member["caseProviderCache"][case] for run_id, member in members.items()}
    states = set(observations.values())
    return {"observations": observations,
            "sameObservedRegime": len(states) == 1 and states <= {"cached", "uncached"}}


def matched_reliability(rows, exclusions=None):
    """Do not silently shrink a repeated cohort when an included run loses evidence."""
    cohorts, unbound = {}, {}
    for run_id, row in rows.items():
        key = matched_standard_key(row)
        if key is None:
            continue
        base = (key, row["policy"])
        if row["observedSubject"] is None:
            unbound.setdefault(base, set()).add(run_id)
        else:
            cohorts.setdefault((*base, row["observedSubject"]), {})[run_id] = row
    result = []
    for (key, policy, _), candidates in sorted(cohorts.items()):
        unknown = unbound.get((key, policy), set())
        run_ids = sorted(set(candidates) | unknown)
        if len(run_ids) < 2:
            continue
        invalid = sorted(run_id for run_id, row in candidates.items()
                         if row["repeatObservation"] is None
                         or any(name in row["checks"] for name in ("evidence", "independentExecution", "terminalEvidence",
                                                      "executionPolicyEvidence")))
        if unknown or invalid:
            if exclusions is not None:
                exclusions.append({"runIds": run_ids, "policy": policy,
                                   "unboundSubjectRunIds": sorted(unknown),
                                   "incompleteEvidenceRunIds": invalid})
            continue
        members = {run_id: row["repeatObservation"] for run_id, row in candidates.items()}
        first = next(iter(members.values()))["outcomes"]
        stable_pass = sorted(case for case in first if all(m["outcomes"][case] == "PASSED" for m in members.values()))
        unstable = sorted(case for case in first if len({m["outcomes"][case] for m in members.values()}) > 1)
        result.append({"runIds": sorted(members), "policy": policy, "caseCount": len(first),
                       "alwaysPassedCount": len(stable_pass), "unstableCases": unstable,
                       "strictRepeatPassRate": len(stable_pass) / len(first),
                       "caseProviderCache": {case: repeated_provider_cache(members, case) for case in sorted(first)},
                       "caseRepeatTimings": {case: {
                           field: repeated_case_timing(members, case, field)
                           for field in REPEAT_TIMING_FIELDS} for case in sorted(first)}})
    if exclusions is not None:
        bound_bases = {(key, policy) for key, policy, _ in cohorts}
        for (key, policy), unknown in sorted(unbound.items()):
            if (key, policy) not in bound_bases and len(unknown) >= 2:
                exclusions.append({"runIds": sorted(unknown), "policy": policy,
                                   "unboundSubjectRunIds": sorted(unknown),
                                   "incompleteEvidenceRunIds": []})
    return result


def target_run_selected(run, revision, apk, profile, suite_version):
    """Select a completed run only within the exact typed release scope."""
    if (run.get('appCommit'), run.get('installedApkSetSha256'), run.get('profileUid')) != (revision, apk, profile):
        return False
    suite = run.get('suiteVersion')
    if type(suite) is not int:
        raise ValueError('Malformed suite version in targeted benchmark run')
    if suite != suite_version:
        return False
    mode, policy = run.get('mode'), run.get('executionPolicy')
    if not isinstance(mode, str) or not isinstance(policy, str):
        raise ValueError('Malformed mode or policy in targeted benchmark run')
    if mode not in ('STANDARD', 'DIAGNOSTIC') or policy not in (NATIVE, ASSISTED):
        return False
    if type(run.get('finished')) is not bool:
        raise ValueError('Malformed completion flag in targeted benchmark run')
    retest = run.get('targetedRetestOfRunId')
    if retest is not None and not case_identity_valid(run, 'targetedRetestOfRunId'):
        raise ValueError('Malformed targeted retest identity in benchmark run')
    if not run['finished'] or retest is not None or run.get('setupMode') == 'QUICK_RETEST':
        return False
    if not case_identity_valid(run, 'id'):
        raise ValueError('Malformed completed benchmark run identity')
    return True


def require_object_list(value, label):
    """Reject corrupt inventory boundaries rather than silently dropping records."""
    if not isinstance(value, list) or any(not isinstance(row, dict) for row in value):
        raise ValueError(f"Malformed benchmark {label}: expected an object list")


def validate_target_collections(run):
    # Keep missing historical collections readable as incomplete evidence, but
    # never coerce an explicitly malformed collection into an empty inventory.
    for field in ("samples", "caseManifest"):
        require_object_list(run.get(field, []), field)
    readiness = run.get("readiness")
    if readiness is None:
        return
    if not isinstance(readiness, dict):
        raise ValueError("Malformed benchmark readiness: expected an object")
    for field in ("checks", "probes"):
        require_object_list(readiness.get(field, []), f"readiness.{field}")
        for row in readiness.get(field, []):
            sample = row.get("sample")
            if sample is not None and not isinstance(sample, dict):
                raise ValueError(f"Malformed benchmark readiness.{field} sample: expected an object")


def qualify(exports, revision, apk, profile, suite_version=17):
    immutable_sha(revision)
    if type(suite_version) is not int or suite_version not in SUPPORTED_SUITE_VERSIONS:
        raise ValueError('Select an explicitly supported grading cohort')
    if not re.fullmatch("[a-f0-9]{64}", apk) or not profile:
        raise ValueError("An installed APK set digest and profile UID are required")
    rows, immutable = {}, {}
    for export in exports:
        if not isinstance(export, dict) or export.get("format") != "gptmobile.benchmarks.v3":
            raise ValueError("Expected a GPT Mobile benchmark export")
        require_object_list(export.get("runs", []), "runs")
        require_object_list(export.get("perRunMetrics", []), "perRunMetrics")
        metrics = {}
        for item in export.get("perRunMetrics", []):
            if not isinstance(item, dict) or not case_identity_valid(item, "runId"):
                raise ValueError("Malformed benchmark metrics run identity")
            key = item["runId"]
            if key in metrics:
                raise ValueError(f"Duplicate metrics for {key}")
            targets = item.get("acceptanceTargets")
            if targets is not None and not isinstance(targets, dict):
                raise ValueError("Malformed benchmark acceptanceTargets: expected an object")
            metrics[key] = targets if targets is not None else {}
        for run in export.get("runs", []):
            if not target_run_selected(run, revision, apk, profile, suite_version):
                continue
            validate_target_collections(run)
            mode, policy = run["mode"], run["executionPolicy"]
            key = run["id"]
            checks = inspect_run(run, metrics.get(key, {}))
            # The app's evidenceBound flag requires successful readiness and actual
            # terminal, non-disposition passing samples. Recheck those exported
            # facts here instead of accepting a stale summary as qualification.
            if (not readiness_terminal_evidence(run)
                    or any(sample.get("outcome") == "PASSED" and
                           not terminal_dispatch_evidence(sample)
                           for sample in run.get("samples", []))):
                checks["terminalEvidence"] = None
            probes = [probe["sample"] for probe in (run.get("readiness") or {}).get("probes", [])
                      if probe.get("sample")]
            if any(not sample_policy_consistent(sample, policy)
                   for sample in [*run.get("samples", []), *probes]):
                checks["executionPolicyEvidence"] = None
            if any(missing_execution_identity(sample) or not execution_receipt_shape_valid(sample)
               for sample in [*run.get("samples", []), *probes]):
                checks["independentExecution"] = None
            settings = run.get("matchedProfileKey")
            fixture = run.get("fixtureManifestHash")
            seed = run.get("fixtureRotationSeed")
            subject, _ = matrix_sample_evidence(run)
            if subject is None:
                checks["observedSubject"] = None
            row = {"mode": mode, "policy": policy, "checks": checks, "profileSettings": settings,
                   "fixture": fixture, "observedManifest": observed_manifest_digest(run), "seed": seed,
                   "gradingContract": retained_grading_contract(run),
                   "observedSubject": subject, "repeatObservation": repeat_observation(run) if "evidence" not in checks else None}
            # Normalized exports can assign different storage references to identical evidence.
            signature = [(s.get("testId"), s.get("attemptId"), s.get("outcome"), s.get("answerHash"),
                          tuple(s["physicalRequestIds"]) if isinstance(s.get("physicalRequestIds"), list) else ())
                         for s in run.get("samples", [])]
            signature = (signature, json.dumps(metrics.get(key, {}), sort_keys=True,
                                               separators=(",", ":"), allow_nan=False), run_execution_identities(run),
                         observed_qualification_digest(run))
            if key in rows and (rows[key] != row or immutable[key] != signature):
                raise ValueError(f"Conflicting completed observations for {key}")
            rows[key], immutable[key] = row, signature
    owners = {}
    for key, (_, _, identities, _) in immutable.items():
        for index, named in enumerate(identities):
            owner = (key, index)
            for identity in named:
                previous = owners.setdefault(identity, owner)
                if previous != owner:
                    rows[previous[0]]["checks"]["independentExecution"] = None
                    rows[key]["checks"]["independentExecution"] = None
    matched, all_standard_matched = standard_pair_coverage(rows.values())
    diagnostic = any(r["mode"] == "DIAGNOSTIC" for r in rows.values())
    subjects = {row["observedSubject"] for row in rows.values()}
    consistent_subject = len(subjects) == 1 and None not in subjects
    dispositions = [value for row in rows.values() for value in row["checks"].values()]
    status = ("MISSED" if False in dispositions else
              "INCOMPLETE" if not (matched and all_standard_matched and diagnostic and consistent_subject and dispositions)
              or None in dispositions else "MET")
    repeat_exclusions = []
    reliability = matched_reliability(rows, repeat_exclusions)
    return {"suiteVersion": suite_version, "sourceRevision": revision, "installedApkSetSha256": apk, "profileUid": profile,
            "benchmarkTargetStatus": status, "speedEvidencePolicy": "retained-stream-measurement-v6",
            "visibleBudgetEvidencePolicy": "retained-output-cutoff-observation-v4",
            "strictOutcomeEvidencePolicy": "retained-strict-grade-consistency-v2",
            "cohortPolicyEvidence": "retained-execution-policy-consistency-v5",
            "unitEvidencePolicy": "retained-semantic-observation-v5",
            "workflowEvidencePolicy": "retained-workflow-inventory-v7",
            "completedSummaryEvidencePolicy": "typed-completed-summary-v2",
            "gradingContractEvidencePolicy": "retained-grading-measurement-contract-v1",
            "fixturePartitionEvidencePolicy": "typed-fixture-partition-v1",
            "fixtureQuestionEvidencePolicy": "typed-question-inventory-v1",
            "caseIdentityEvidencePolicy": "typed-case-identity-v1",
            "inventoryBoundaryEvidencePolicy": "typed-export-inventory-v1",
            "runScopeEvidencePolicy": "typed-release-run-scope-v2",
            "providerCacheEvidencePolicy": "retained-provider-cache-observation-v2",
            "executionOwnershipPolicy": "retained-execution-identities-v5",
            "observedSubjectEvidencePolicy": "retained-route-runtime-observation-v8",
            "readinessReceiptEvidencePolicy": "retained-readiness-receipts-v9",
            "successfulReadinessDebtEvidencePolicy": "retained-corroborated-successful-debt-v1",
            "scoredVisibleEnvelopeEvidencePolicy": "retained-effective-speed-envelope-v1",
            "hasMatchedStandardModes": matched, "allStandardModesMatched": all_standard_matched,
            "repeatTimingEvidencePolicy": "retained-long-duration-terminal-v2",
            "repeatStreamPhaseEvidencePolicy": "qualified-stream-phases-v1",
            "hasDiagnostic": diagnostic, "matchedRepeatReliability": reliability,
            "incompleteRepeatCohorts": repeat_exclusions,
            "hasConsistentObservedSubject": consistent_subject, "uniqueRuns": len(rows), "runs": rows, "scope": "exported device benchmark targets",
            "liveAuthorizationAndReleaseEvidence": "SEPARATE_QUALIFICATION_REQUIRED"}


def observed_round_model(rounds):
    """Every retained remote generation round must report the same serving model."""
    if not rounds:
        return None
    models = set()
    for row in rounds:
        values = row.get("reportedModelIds")
        if (not isinstance(values, list) or not values
                or any(not isinstance(value, str) or not value.strip() for value in values)):
            return None
        models.update(values)
    return next(iter(models)) if len(models) == 1 else None


def observed_provider_route(fields, sample):
    """Validate transport-owned route receipts; retain legacy flat aliases separately."""
    source = "openrouter.chat.response.provider.v1"
    aliases = ("observedProviderRoute", "servingProvider", "providerRouteId")
    rounds = sample.get("rounds")
    if not isinstance(rounds, list) or any(not isinstance(row, dict) for row in rounds):
        return None
    if any(row.get("providerTimingObservations") is not None and
           (not isinstance(row["providerTimingObservations"], list) or
            any(not isinstance(item, dict) for item in row["providerTimingObservations"]))
           for row in rounds):
        return None
    typed = (any(key in fields for key in ("servingRouteSource", "servingRouteEvidence")) or
             any(item.get("servingRoute") is not None
                 for row in rounds for item in row.get("providerTimingObservations") or []))
    if not typed:
        values = [fields[key] for key in aliases if fields.get(key) is not None]
        if not values or any(not isinstance(value, str) or not value.strip() or value != value.strip()
                             for value in values):
            return None
        return values[0] if all(value == values[0] for value in values) else None
    if not generation_ownership_consistent(rounds):
        return None
    if fields.get("servingRouteEvidence") != "OBSERVED" or fields.get("servingRouteSource") != source:
        return None
    provider = fields.get("servingProvider")
    if (not isinstance(provider, str) or not 1 <= len(provider) <= 128 or provider != provider.strip()
            or not any(c.isalnum() for c in provider)
            or not all(c.isalnum() or c in " ._:/()+-" for c in provider)):
        return None
    identity = source + ":" + provider
    if (fields.get("observedProviderRoute") != identity or
            fields.get("providerRouteId") not in (None, identity)):
        return None

    def hashes(values):
        if (not isinstance(values, list) or not values or
                any(not isinstance(value, str) or not value.strip() or len(value) > 256 for value in values)):
            return set()
        result = {hashlib.sha256(value.encode()).hexdigest() for value in values}
        return result if len(result) == len(values) else set()

    def bound_hash(value):
        return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None

    physical = hashes(sample.get("physicalRequestIds"))
    invocations = hashes(sample.get("invocationIds"))
    if not rounds or not physical or not invocations:
        return None
    seen_physical, seen_invocations = set(), set()
    for row in rounds:
        if row.get("providerTimingTruncated", False) is not False:
            return None
        positive, expected = set(), set()
        round_owners, positive_owners = set(), set()
        round_physical, round_invocations = set(), set()
        positive_physical, positive_invocations = set(), set()
        for item in row.get("providerTimingObservations") or []:
            p, i = item.get("physicalAttemptIdHash"), item.get("invocationIdHash")
            http = item.get("httpStatus")
            if (not bound_hash(p) or p not in physical or not bound_hash(i) or i not in invocations
                    or (http is not None and (type(http) is not int or not 200 <= http <= 299))):
                return None
            round_owners.add((p, i))
            round_physical.add(p)
            round_invocations.add(i)
            route = item.get("servingRoute")
            if route is not None and (not isinstance(route, dict) or route.get("source") != source
                                      or route.get("status") not in ("UNKNOWN", "OBSERVED")):
                return None
            response = route.get("responseIdHash") if route else None
            request, generation = item.get("requestIdHash"), item.get("generationIdHash")
            if any(value is not None and not bound_hash(value) for value in (request, generation, response)):
                return None
            attempt = (p, i, request or generation or response)
            if attempt[2] is not None:
                expected.add(attempt)
            if route and route.get("status") == "OBSERVED":
                if (route.get("servingProvider") != provider or not bound_hash(response)
                        or generation not in (None, response)):
                    return None
                if type(http) is int and 200 <= http <= 299:
                    positive.add(attempt)
                    positive_owners.add((p, i))
                    positive_physical.add(p)
                    positive_invocations.add(i)
        if (not positive or not expected <= positive or round_owners != positive_owners
                or not generation_route_coverage_consistent(row.get("providerTimingObservations") or [])
                or round_physical != positive_physical
                or round_invocations != positive_invocations):
            return None
        seen_physical.update(positive_physical)
        seen_invocations.update(positive_invocations)
    return identity if seen_physical == physical and seen_invocations == invocations else None


def observed_native_entry(receipt):
    """Distinguish observed pre-entry rejection from unknown or contradictory native entry."""
    entered, returned = receipt.get("nativeEntered"), receipt.get("nativeReturned")
    if (type(entered) is not bool or (returned is not None and type(returned) is not bool)
            or (returned is True and entered is False)):
        return None
    return entered


def observed_native_subject(load):
    """Bind the native runtime subject without pooling known driver/registry differences."""
    if not isinstance(load, dict):
        return None
    subject = tuple(load.get(key) for key in ("artifactDigest", "runtimeRevision", "actualBackend"))
    if not all(isinstance(value, str) and value.strip() for value in subject):
        return None
    context = tuple(load.get(key) for key in ("backendRegistry", "driverIdentity"))
    if any(value is not None and (not isinstance(value, str) or not value.strip()) for value in context):
        return None
    if all(value is None for value in context):
        return ("local", *subject)
    context_digest = hashlib.sha256(json.dumps(context, ensure_ascii=True, separators=(",", ":")).encode()).hexdigest()
    return ("local", *subject, context_digest)


def matrix_sample_evidence(run):
    """Bind the observed execution subject and collect identities shared by nested exports."""
    local = run.get("local")
    subjects, owners = set(), {}
    complete = type(local) is bool
    probes = [p["sample"] for p in (run.get("readiness") or {}).get("probes", []) if p.get("sample")]
    for index, sample in enumerate([*run.get("samples", []), *probes]):
        identity = (run["profileUid"], run["id"], index)
        rounds = retained_objects(sample.get("rounds"))
        runtime_receipts = retained_objects(sample.get("runtimeExecutions"))
        entries = [observed_native_entry(receipt) for receipt in runtime_receipts]
        receipts = [receipt for receipt, entry in zip(runtime_receipts, entries) if entry is True]
        named = sample_execution_identities(sample)
        if not execution_receipt_shape_valid(sample):
            complete = False
        for key in named:
            if key[1] and owners.setdefault(key, identity) != identity:
                complete = False
        if index >= len(run.get("samples", [])) or sample.get("warmup"):
            continue
        if not any(kind == "physical" for kind, _ in named) or not terminal_dispatch_evidence(sample):
            complete = False
        if local is True:
            if not receipts or None in entries:
                complete = False
            for receipt in receipts:
                subject = observed_native_subject(receipt.get("engineLoad"))
                if (subject is not None and receipt.get("nativeReturned") is True
                        and isinstance(receipt.get("physicalAttemptId"), str) and receipt["physicalAttemptId"].strip()):
                    subjects.add(subject)
                else:
                    complete = False
        else:
            # Remote generation cannot be qualified by a mixture of observed
            # remote and native executions, or ambiguous native entry receipts.
            if any(entry is not False for entry in entries):
                complete = False
            model = observed_round_model(rounds)
            if model is None:
                complete = False
                continue
            settings = sample.get("settingsReceipt")
            observed = settings.get("observed") if isinstance(settings, dict) else None
            fields = observed.get("fields") if isinstance(observed, dict) else None
            if not isinstance(fields, dict):
                complete = False
                continue
            route = observed_provider_route(fields, sample)
            if route is not None:
                subjects.add(("remote", model, hashlib.sha256(route.encode()).hexdigest()))
            else:
                complete = False
    return (next(iter(subjects)) if complete and len(subjects) == 1 else None), owners


def shared_matched_fixture_coverage(paired_fixtures):
    """Require every matched fixture cohort to be shared by all selected profiles."""
    if not paired_fixtures:
        return False, False
    shared = set.intersection(*paired_fixtures)
    return bool(shared), bool(shared) and all(fixtures == shared for fixtures in paired_fixtures)


def qualify_matrix(exports, revision, apk, profiles, suite_version=17):
    if len(set(profiles)) != len(profiles):
        raise ValueError("Each regression profile UID must be distinct")
    results = {uid: qualify(exports, revision, apk, uid, suite_version) for uid in profiles}
    observed = {uid: {} for uid in profiles}
    owners, run_owners, duplicates = {}, {}, set()
    for export in exports:
        for run in export.get("runs", []):
            uid, key = run.get("profileUid"), run.get("id")
            if not isinstance(uid, str) or uid not in results:
                continue
            if not target_run_selected(run, revision, apk, uid, suite_version) or key not in results[uid]["runs"]:
                continue
            subject, identities = matrix_sample_evidence(run)
            if run_owners.setdefault(key, uid) != uid:
                raise ValueError(f"Run {key} is assigned to multiple profiles")
            observation = subject, frozenset(identities.items())
            if observed[uid].setdefault(key, observation) != observation:
                raise ValueError(f"Conflicting execution subject or ownership for {key}")
            for physical, owner in identities.items():
                if owners.setdefault(physical, owner) != owner:
                    duplicates.add(physical)
    paired_fixtures = []
    lanes = set()
    subjects = {}
    for uid, result in results.items():
        bindings = {v[0] for v in observed[uid].values()}
        subject = next(iter(bindings)) if len(bindings) == 1 and None not in bindings else None
        if subject:
            lanes.add(subject[0])
        subjects[uid] = subject
        pairs = {}
        for row in result["runs"].values():
            key = matched_standard_key(row)
            if key is not None:
                pairs.setdefault(key, set()).add(row["policy"])
        paired_fixtures.append({(fixture, observed, seed, contract) for (_, fixture, observed, seed, contract), policies in pairs.items()
                                if policies == {NATIVE, ASSISTED}})
    matched, all_shared = shared_matched_fixture_coverage(paired_fixtures)
    complete = (matched and all_shared and lanes == {"local", "remote"} and all(subjects.values())
                and len(set(subjects.values())) == len(profiles) and not duplicates)
    states = [value["benchmarkTargetStatus"] for value in results.values()]
    status = "MISSED" if "MISSED" in states else "MET" if complete and all(s == "MET" for s in states) else "INCOMPLETE"
    return {"suiteVersion": suite_version, "benchmarkTargetStatus": status, "sourceRevision": revision, "installedApkSetSha256": apk,
            "hasSharedMatchedFixtures": matched, "allMatchedFixturesShared": all_shared,
            "overlappingExecutionIdentities": len(duplicates),
            "observedSubjects": subjects, "profiles": results, "scope": "cross-profile benchmark target qualification"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite-version", type=int, choices=SUPPORTED_SUITE_VERSIONS, default=17, help="Qualify one grading cohort per comparison")
    parser.add_argument("--source-sha", required=True)
    parser.add_argument("--base-apk", type=Path, required=True)
    parser.add_argument("--split-apk", type=Path, action="append", default=[])
    parser.add_argument("--profile-uid", required=True, action="append", help="Repeat for a matched remote and local regression matrix")
    parser.add_argument("exports", type=Path, nargs="+")
    args = parser.parse_args()
    try:
        exports = [json.loads(path.read_text(encoding="utf-8")) for path in args.exports]
        apk = apk_set_digest(args.base_apk, args.split_apk)
        result = (qualify(exports, args.source_sha, apk, args.profile_uid[0], args.suite_version) if len(args.profile_uid) == 1
                  else qualify_matrix(exports, args.source_sha, apk, args.profile_uid, args.suite_version))
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
        parser.exit(2, f"Could not reconcile benchmark evidence: {error}\n")
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0 if result["benchmarkTargetStatus"] == "MET" else 1


if __name__ == "__main__":
    sys.exit(main())

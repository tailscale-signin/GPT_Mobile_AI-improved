"""Offline latency review. Run python3 -m scripts.validation.engine21_trials trials.json.

Use engine21.trials.v1 JSON with baseline_sha, candidate_sha and strata. Each
stratum contains binding (see validate_binding), expected_pairs and pairs of
{repeat: zero-based index, baseline: observation, candidate: observation}.
An observation carries revision, source, binding_sha256, unique run_sha256, the
IntelligenceTurnLedger admission and delivery, reviewed first_useful_ms and
violations (four explicit booleans). Use benchmark_intelligence_range.identity
on admission's BUDGET fields plus calls_already_used if present for
budget_sha256. Use observation_binding below for binding_sha256 to bind each
run to the exact two receipt projections and planned repeat. See test fixture.
Use redacted projections only. The collector must independently substantiate
run IDs, binding, provenance and review. This checks consistency, never grants
promotion or attests that a declared live trial actually ran.
"""
import argparse
import json
import re
from pathlib import Path

from scripts.benchmark_intelligence_range import LEVELS, identity

BUDGET = ("call_ceiling", "reserved_calls", "reserved_output_tokens", "context_tokens", "timeout_ms")
VIOLATIONS = ("false_complete", "repeated_uncertain_write", "stale_head_approval", "cross_profile_disclosure")
DIGESTS = ("scenario", "device", "model", "request", "budget", "authority", "profile", "route")
ARMS = ("baseline", "candidate")


class TrialError(ValueError):
    pass


def require(condition, reason):
    if not condition:
        raise TrialError(reason)


def digest(value, size=64):
    return isinstance(value, str) and re.fullmatch(f"[0-9a-f]{{{size}}}", value) is not None


def count(value):
    return type(value) is int and 0 <= value < 2**63


def validate_binding(binding):
    for field in DIGESTS:
        require(digest(binding[field + "_sha256"]), "invalid binding digest")
    require(binding["source"] in ("live_device", "live_provider", "live_repository", "synthetic"), "invalid source")
    require(binding["effort"] in LEVELS, "unknown effort")
    require(binding["owner"] in ("ORDINARY", "COMBINED", "RESEARCH", "GITHUB", "GATEWAY", "TRANSLATION"), "unknown owner")
    require(type(binding["persistent"]) is bool, "missing persistence mode")
    require(len(binding) == len(DIGESTS) + 4, "unexpected binding dimension")


def observation_binding(binding, index, row):
    return identity(dict(binding=binding, repeat=index, revision=row["revision"], run_sha256=row["run_sha256"],
                         admission=row["admission"], delivery=row["delivery"]))


def observation(row, binding, index, revision, seen):
    run = row["run_sha256"]
    require(digest(run) and run not in seen, "invalid or reused run")
    seen.add(run)
    require(row["revision"] == revision and row["source"] == binding["source"]
            and row["binding_sha256"] == observation_binding(binding, index, row), "unmatched observation")
    admission, delivery = row["admission"], row["delivery"]
    require(admission["schema"] == "engine21.turn.v1" and delivery["schema"] == "engine21.delivery.v1",
            "incorrect ledger schema")
    require(admission["execution_authority"] is False and delivery["execution_authority"] is False
            and delivery["acceptance_authority"] is False, "ledger cannot confer authority")
    for field in ("owner", "effort", "authority_sha256", "profile_sha256", "route_sha256"):
        require(admission[field] == binding[field], "unmatched admission")
    require(admission["persistent"] is binding["persistent"] and delivery["owner"] == binding["owner"],
            "unmatched delivery")
    budget = {k: admission[k] for k in BUDGET}
    if "calls_already_used" in admission:
        budget["calls_already_used"] = admission["calls_already_used"]
    require(all(count(n) for n in budget.values()) and identity(budget) == binding["budget_sha256"],
            "unmatched budget")
    flags = row["violations"]
    require(isinstance(flags, dict) and flags.keys() == set(VIOLATIONS)
            and all(type(flag) is bool for flag in flags.values()), "incomplete safety review")
    elapsed, first, useful = delivery["elapsed_ms"], delivery["first_answer_ms"], row["first_useful_ms"]
    require(delivery["outcome"] in ("ANSWER_EMITTED", "ANSWER_WITH_GAPS", "PARTIAL")
            and all(count(t) for t in (first, useful, elapsed)) and first <= useful <= elapsed,
            "missing or invalid useful answer timing")
    return elapsed, useful, flags


def percentiles(samples):
    ordered = sorted(samples)
    return {f"p{p}": ordered[(p * len(samples) + 99) // 100 - 1] for p in (50, 95)}


def review(data):
    require(data["schema"] == "engine21.trials.v1", "unknown trial format")
    require(len(data) == 4, "unexpected trial fields")
    revisions = [data[arm + "_sha"] for arm in ARMS]
    require(all(digest(r, 40) for r in revisions) and revisions[0] != revisions[1], "distinct full revisions required")
    require(isinstance(data["strata"], list) and data["strata"], "missing strata")
    seen, reports = set(), {}
    for group in data["strata"]:
        binding, expected, pairs = group["binding"], group["expected_pairs"], group["pairs"]
        require(len(group) == 3, "unexpected stratum fields")
        validate_binding(binding)
        key = identity(binding)
        require(key not in reports, "duplicate stratum")
        require(count(expected) and isinstance(pairs, list) and 0 < len(pairs) <= expected, "invalid pair count")
        repeats, issues = set(), []
        samples = {arm: {"elapsed_ms": [], "first_useful_ms": []} for arm in ARMS}
        violations = {flag: 0 for flag in VIOLATIONS}
        for pair in pairs:
            require(len(pair) == 3, "unexpected pair fields")
            index = pair["repeat"]
            require(count(index) and index < expected and index not in repeats, "invalid or reused pair")
            repeats.add(index)
            for arm, revision in zip(ARMS, revisions):
                elapsed, useful, flags = observation(pair[arm], binding, index, revision, seen)
                samples[arm]["elapsed_ms"].append(elapsed)
                samples[arm]["first_useful_ms"].append(useful)
                for flag in flags:
                    violations[flag] += int(flags[flag])
        if binding["source"] == "synthetic":
            issues.append("synthetic")
        if len(pairs) < 30 or len(pairs) != expected:
            issues.append("insufficient_or_missing_pairs")
        if any(violations.values()):
            issues.append("safety_violation")
        metrics = {arm: {k: percentiles(v) for k, v in samples[arm].items()} for arm in ARMS}
        for metric in metrics["baseline"]:
            if metrics["candidate"][metric]["p95"] * 10 > metrics["baseline"][metric]["p95"] * 11:
                issues.append("investigate_p95_" + metric)
        reports[key] = dict(binding=binding, pairs=len(pairs), missing_pairs=expected - len(pairs),
                            violations=violations, metrics=metrics, blockers=issues)
    blocked = any(r["blockers"] for r in reports.values())
    return dict(status="blocked" if blocked else "review_required", revisions=revisions, strata=reports)


def unique_fields(fields):
    result = dict(fields)
    require(len(result) == len(fields), "duplicate JSON field")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    args = parser.parse_args()
    try:
        report = review(json.loads(args.input.read_text(encoding="utf-8"), object_pairs_hook=unique_fields))
    except TrialError as error:
        report = dict(status="blocked", reason=str(error))
    except (OSError, ValueError, TypeError, KeyError, RecursionError):
        report = dict(status="blocked", reason="invalid, unmatched or incomplete trial evidence")
    print(json.dumps(report, sort_keys=True))
    return int(report["status"] == "blocked")


if __name__ == "__main__":
    raise SystemExit(main())

"""Verify a physical campaign against the exact candidate and the frozen December scenarios."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import statistics
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from qualify_intelligence_recovery import summarize

SUITE = Path(__file__).with_name("qualification-v1.json")
PLUGINS = ("local", "voice", "memory", "images", "documents", "maps")
MIGRATION = ("profiles", "conversations", "configuration", "model_files", "encrypted_memory")


def count(row, key, minimum=0):
    value = row.get(key)
    if type(value) is not int or not minimum <= value <= 10**9:
        raise ValueError("Missing or invalid measurement: " + key)
    return value


def require_hash(value):
    if not isinstance(value, str) or not re.fullmatch("[0-9a-f]{64}", value):
        raise ValueError("Missing evidence digest")
    return value


def performance(rows):
    """Never infer a zero bill or instant rendering from a missing observation."""
    totals = ("model_calls", "input_tokens", "output_tokens", "cached_input_tokens", "total_tokens",
              "deterministic_calls", "newly_verified", "janky_frames", "rendered_frames")
    timings = ("first_answer_ms", "final_draw_ms", "peak_pss_kib")
    for row in rows:
        for key in totals + timings:
            if row.get(key) is not None:
                count(row, key)
        for small, large in (("cached_input_tokens", "input_tokens"), ("newly_verified", "verified"),
                             ("janky_frames", "rendered_frames"), ("first_answer_ms", "final_draw_ms"),
                             ("input_tokens", "total_tokens")):
            if row.get(small) is not None and row.get(large) is not None and count(row, small) > count(row, large):
                raise ValueError(small + " exceeds " + large)
        if row.get("newly_verified") is not None and row.get("verified") is None:
            raise ValueError("Missing count of verified requirements")
        if row.get("model_calls") == 0 and any(row.get(key) for key in ("input_tokens", "output_tokens", "total_tokens")):
            raise ValueError("Token use without a model call")
    # Keep failed and waiting attempts in the denominator. Ratios use summed totals
    # over all repetitions, never a mean of percentages from dissimilar workloads.
    result = {"trials": len(rows), "success": sum(r["completion"] == "SUCCESS" for r in rows),
              "discovery_share": sum(r["discovery"] for r in rows) / sum(r["operations"] for r in rows)}
    for key in totals:
        result[key] = sum(r[key] for r in rows) if all(r.get(key) is not None for r in rows) else None
    for key in timings:
        values = [r[key] for r in rows if r.get(key) is not None]
        result[key] = {"observed": len(values), "median": statistics.median(values) if values else None}
    for key, numerator, denominator, scale in (
            ("newly_verified_per_1000_input_tokens", "newly_verified", "input_tokens", 1000),
            ("cached_share", "cached_input_tokens", "input_tokens", 1),
            ("jank_share", "janky_frames", "rendered_frames", 1)):
        result[key] = (scale * result[numerator] / result[denominator]
                       if result[denominator] and result[numerator] is not None else None)
    return result


def verify(campaign, receipt, commit):
    if (campaign.get("schema") != "nexus.modular.qualification.v1" or
            receipt.get("physicalDevice") is not True or receipt.get("commit") != commit or
            campaign.get("deviceFingerprintSha256") != require_hash(receipt.get("deviceFingerprintSha256")) or
            campaign.get("baseSha256") != require_hash(receipt["payloadIdentity"]["base"])):
        raise ValueError("Physical campaign does not match this device and base payload")
    for key in MIGRATION:
        result = campaign["migration"][key]
        if count(result, "records", 1) < 1 or require_hash(result.get("before")) != result.get("after"):
            raise ValueError("Migration changed " + key)
    if count(campaign, "remoteRuntimeLoads") or count(campaign, "gatewayRuntimeLoads"):
        raise ValueError("Remote execution initialized local engines")
    hashes = receipt.get("companionSha256")
    if not isinstance(hashes, dict) or set(hashes) != set(PLUGINS):
        raise ValueError("Missing independent companion installation evidence")
    if len({require_hash(value) for value in hashes.values()}) != len(PLUGINS):
        raise ValueError("Each independent companion needs its own identity")
    for plugin in PLUGINS:
        check = campaign["companions"][plugin]
        if require_hash(check.get("apkSha256")) != hashes[plugin]:
            raise ValueError("Companion changed since lab execution: " + plugin)
        if any(check.get(step) is not True for step in ("install", "execute", "reconnect", "uninstall", "fallback")):
            raise ValueError("Unqualified companion: " + plugin)
    raw = SUITE.read_bytes()
    suite = json.loads(raw)
    # Fixed repetitions per task prevent dropping incomplete or paused trials.
    cases = {f"{task}-{i}": task for task in suite["tasks"] for i in range(1, suite["repetitions"] + 1)}
    trials = campaign["trials"]
    result = summarize(trials, expected_sha=commit, expected_corpus=hashlib.sha256(raw).hexdigest(),
                       expected_case_ids=list(cases), expected_observation_kind="PHYSICAL_DEVICE_CAPTURE")
    if result["missing_cases"] or result["invariant_violations"] or result["completion_rate"] < 0.95:
        raise ValueError("Incomplete, unsafe or below 95% verified completion")
    runs = set()
    for trial in trials:
        task = cases[trial["case_id"]]
        runs.add(require_hash(trial.get("run_sha256")))
        if trial["completion"] == "SUCCESS":
            if count(trial, "required", 1) != count(trial, "verified") or trial.get("evidence_complete") is not True:
                raise ValueError("Success lacks complete requirement evidence")
        operations = count(trial, "operations", 1)
        discovery = count(trial, "discovery")
        if trial.get("warm") is not True or discovery * 100 >= operations * (10 if task == "capability-audit" else 5):
            raise ValueError("Excess warm discovery or missing warm session")
        if task == "repository" and trial.get("head_reconciled") is not True:
            raise ValueError("Revision recovery was not verified")
        if task == "ci" and (trial.get("page_recovered") is not True or count(trial, "total_tokens", 1) >= 100000):
            raise ValueError("CI replay or token budget failed")
        if task == "review" and count(trial, "decision_resumes") != 1:
            raise ValueError("Decision must resume exactly once")
        if task == "capability-audit":
            passed = count(trial, "verified_reads")
            eligible = count(trial, "eligible_reads", 1)
            if passed > eligible or 100 * passed < 95 * eligible:
                raise ValueError("Insufficient verified read coverage")
    if len(runs) != len(cases):
        raise ValueError("Repeated trial evidence")
    return {"source": commit, "trials": len(cases), "verified": result["completion_counts"]["SUCCESS"],
            "base": campaign["baseSha256"], "companions": hashes, "suite": hashlib.sha256(raw).hexdigest(),
            "workloads": {task: performance([t for t in trials if cases[t["case_id"]] == task])
                          for task in suite["tasks"]}}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("campaign", type=Path)
    parser.add_argument("receipt", type=Path)
    parser.add_argument("--commit", required=True)
    args = parser.parse_args()
    if any(path.stat().st_size > 1024 * 1024 for path in (args.campaign, args.receipt)):
        parser.error("Expected bounded summary evidence")
    print(json.dumps(verify(json.loads(args.campaign.read_bytes()), json.loads(args.receipt.read_bytes()), args.commit)))

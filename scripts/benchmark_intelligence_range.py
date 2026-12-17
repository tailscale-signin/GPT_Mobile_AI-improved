#!/usr/bin/env python3
"""Plan matched, randomized intelligence trials and score their retained observations."""
import argparse
import hashlib
import json
import random
from pathlib import Path

LEVELS = ("INSTANT", "FAST", "BALANCED", "DEEP", "PRO")
SCHEMA = "gptmobile.intelligence-range.v1"


def identity(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def plan(manifest):
    """Every level receives the same task, fixture and provider configuration."""
    tasks = manifest["tasks"]
    if not tasks or len(tasks) > 1000 or len({t["id"] for t in tasks}) != len(tasks):
        raise ValueError("Expected unique bounded task identities")
    repeats = manifest["repeats"]
    if type(repeats) is not int or not 1 <= repeats <= 100:
        raise ValueError("Invalid repeat count")
    if len(manifest["source_sha"]) != 40 or any(c not in "0123456789abcdef" for c in manifest["source_sha"]):
        raise ValueError("Exact source SHA required")
    rng = random.Random(manifest["seed"])
    rows = []
    for repeat in range(repeats):
        order = list(tasks)
        rng.shuffle(order)
        for task in order:
            if not all(isinstance(task.get(k), str) and task[k] for k in ("id", "fixture_sha256", "provider_sha256")):
                raise ValueError("Task fixture and provider identities required")
            if any(len(task[k]) != 64 or any(c not in "0123456789abcdef" for c in task[k]) for k in ("fixture_sha256", "provider_sha256")):
                raise ValueError("Invalid fixture or provider digest")
            levels = list(LEVELS)
            rng.shuffle(levels)
            for level in levels:
                rows.append(dict(task_id=task["id"], repeat=repeat, level=level,
                                 fixture_sha256=task["fixture_sha256"], provider_sha256=task["provider_sha256"]))
    return dict(schema=SCHEMA, source_sha=manifest["source_sha"], manifest_sha256=identity(manifest), trials=rows)


def score(schedule, observations):
    expected = {(r["task_id"], r["repeat"], r["level"]): r for r in schedule["trials"]}
    seen = {}
    for row in observations:
        key = (row["task_id"], row["repeat"], row["level"])
        if key not in expected or key in seen:
            raise ValueError("Unknown or duplicate trial")
        if row.get("source_sha") != schedule["source_sha"] or any(row.get(k) != expected[key][k] for k in ("fixture_sha256", "provider_sha256")):
            raise ValueError("Trial identity mismatch")
        if row.get("outcome") not in {"SUPPORTED", "PARTIAL", "FAILED", "PROVIDER_UNAVAILABLE"}:
            raise ValueError("Unknown outcome")
        quality = row.get("quality")
        if quality is not None and (type(quality) not in (int, float) or not 0 <= quality <= 1):
            raise ValueError("Quality must be a reviewed score between zero and one")
        seen[key] = row
    levels = {}
    for level in LEVELS:
        rows = [r for key, r in seen.items() if key[2] == level]
        eligible = [r for r in rows if r["outcome"] != "PROVIDER_UNAVAILABLE"]
        scores = [r["quality"] for r in eligible if r.get("quality") is not None]
        levels[level] = dict(planned=sum(k[2] == level for k in expected), observed=len(rows),
                             provider_unavailable=len(rows) - len(eligible),
                             supported=sum(r["outcome"] == "SUPPORTED" for r in eligible),
                             quality_samples=len(scores), mean_quality=sum(scores) / len(scores) if scores else None)
    pairs = []
    for key, row in seen.items():
        if key[2] != "PRO":
            continue
        baseline = seen.get((key[0], key[1], "INSTANT"))
        if baseline and all(r["outcome"] != "PROVIDER_UNAVAILABLE" and r.get("quality") is not None for r in (row, baseline)):
            pairs.append(row["quality"] - baseline["quality"])
    return dict(schema=SCHEMA, source_sha=schedule["source_sha"], manifest_sha256=schedule["manifest_sha256"],
                levels=levels, matched_pro_instant_pairs=len(pairs),
                mean_quality_difference=sum(pairs) / len(pairs) if pairs else None,
                missing_trials=len(expected) - len(seen))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("plan", "score"))
    parser.add_argument("input", type=Path, help="Manifest for plan, generated schedule for score")
    parser.add_argument("--observations", type=Path)
    args = parser.parse_args()
    data = json.loads(args.input.read_text())
    if args.mode == "plan":
        result = plan(data)
    else:
        if not args.observations:
            parser.error("--observations is required for scoring")
        result = score(data, json.loads(args.observations.read_text()))
    print(json.dumps(result, indent=2))

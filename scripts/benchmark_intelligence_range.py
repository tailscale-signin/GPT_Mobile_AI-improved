#!/usr/bin/env python3
"""Plan matched, randomized intelligence trials and score their retained observations."""
import argparse
import hashlib
import json
import random
from pathlib import Path

LEGACY_LEVELS = ("INSTANT", "FAST", "BALANCED", "DEEP", "PRO")
LEVELS = (*LEGACY_LEVELS, "ULTRA")
LEGACY_SCHEMA = "gptmobile.intelligence-range.v1"
SCHEMA = "gptmobile.intelligence-range.v2"
FULL_LEVELS = LEGACY_LEVELS[:-1] + ("EXTRA_HIGH", "PRO", "ULTRA")
CEILINGS = dict(zip(FULL_LEVELS, (0, 4000, 16000, 32000, 64000, 256000, 1000000)))
FULL_SCHEMA = "gptmobile.intelligence-range.v3"
QUALITY_WEIGHTS = {
    "factual_accuracy": 25,
    "question_resolution": 20,
    "unique_relevant_context": 20,
    "evidence_quality": 10,
    "response_efficiency": 10,
    "completeness": 5,
    "presentation_quality": 5,
    "recovery_reliability": 5,
}


def reviewed_quality(row):
    """Normalize reviewed 0–100 dimension scores to the existing 0–1 scale."""
    dimensions = row.get("quality_dimensions")
    if dimensions is None:
        quality = row.get("quality")
        if quality is not None and (type(quality) not in (int, float) or not 0 <= quality <= 1):
            raise ValueError("Quality must be a reviewed score between zero and one")
        return quality
    if row.get("quality") is not None:
        raise ValueError("Supply dimensions or a legacy quality score")
    if not isinstance(dimensions, dict) or dimensions.keys() != QUALITY_WEIGHTS.keys():
        raise ValueError("Expected all eight reviewed quality dimensions")
    if any(type(value) not in (int, float) or not 0 <= value <= 100 for value in dimensions.values()):
        raise ValueError("Quality dimensions must be scores between zero and 100")
    return sum(dimensions[key] * weight for key, weight in QUALITY_WEIGHTS.items()) / 10_000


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
    schema = manifest.get("schema", SCHEMA)
    if schema not in (LEGACY_SCHEMA, SCHEMA, FULL_SCHEMA):
        raise ValueError("Unknown schedule schema")
    full = schema == FULL_SCHEMA
    selected_levels = FULL_LEVELS if full else LEGACY_LEVELS if schema == LEGACY_SCHEMA else LEVELS
    if full and len(tasks) < 20:
        raise ValueError("Seven-mode trials require at least 20 scenarios")
    rng = random.Random(manifest["seed"])
    rows = []
    for repeat in range(repeats):
        order = list(tasks)
        rng.shuffle(order)
        for index, task in enumerate(order):
            if not all(isinstance(task.get(k), str) and task[k] for k in ("id", "fixture_sha256", "provider_sha256")):
                raise ValueError("Task fixture and provider identities required")
            if any(len(task[k]) != 64 or any(c not in "0123456789abcdef" for c in task[k]) for k in ("fixture_sha256", "provider_sha256")):
                raise ValueError("Invalid fixture or provider digest")
            levels = list(FULL_LEVELS[:-2] if full else selected_levels)
            rng.shuffle(levels)
            if full:
                # Alternate the high modes as a randomized block before/after lower modes.
                upper = ["PRO", "ULTRA"]
                rng.shuffle(upper)
                levels = levels + upper if (index + repeat) % 2 else upper + levels
            for level in levels:
                rows.append(dict(task_id=task["id"], repeat=repeat, level=level,
                                 fixture_sha256=task["fixture_sha256"], provider_sha256=task["provider_sha256"]))
                if full:
                    rows[-1]["conversation_key"] = identity([manifest["source_sha"], task["id"], repeat, level])
    return dict(schema=schema, source_sha=manifest["source_sha"], manifest_sha256=identity(manifest), levels=list(selected_levels), trials=rows)


def schedule_levels(schedule):
    """A legacy five-level schedule is never retroactively called incomplete."""
    schema = schedule.get("schema")
    if schema == LEGACY_SCHEMA:
        return LEGACY_LEVELS
    if schema == FULL_SCHEMA and schedule.get("levels") == list(FULL_LEVELS):
        return FULL_LEVELS
    if schema != SCHEMA or schedule.get("levels") != list(LEVELS):
        raise ValueError("Unknown benchmark range schema or level inventory")
    return LEVELS


def score(schedule, observations):
    selected_levels = schedule_levels(schedule)
    expected = {(r["task_id"], r["repeat"], r["level"]): r for r in schedule["trials"]}
    if len(expected) != len(schedule["trials"]):
        raise ValueError("Duplicate planned trial")
    if any(key[2] not in selected_levels for key in expected):
        raise ValueError("Unknown planned intelligence level")
    trial_groups = {(key[0], key[1]) for key in expected}
    if not trial_groups or any((task, repeat, level) not in expected for task, repeat in trial_groups for level in selected_levels):
        raise ValueError("Incomplete planned level inventory")
    full = schedule["schema"] == FULL_SCHEMA
    if full and len({task for task, _ in trial_groups}) < 20:
        raise ValueError("Incomplete seven-mode schedule")
    chats = set()
    seen = {}
    for row in observations:
        key = (row["task_id"], row["repeat"], row["level"])
        if key not in expected or key in seen:
            raise ValueError("Unknown or duplicate trial")
        if row.get("source_sha") != schedule["source_sha"] or any(row.get(k) != expected[key][k] for k in ("fixture_sha256", "provider_sha256")):
            raise ValueError("Trial identity mismatch")
        if row.get("outcome") not in {"SUPPORTED", "PARTIAL", "FAILED", "PROVIDER_UNAVAILABLE"}:
            raise ValueError("Unknown outcome")
        if full:
            chat = row.get("conversation_id")
            if (not isinstance(chat, str) or not chat.strip() or chat in chats
                    or row.get("conversation_key") != expected[key]["conversation_key"]):
                raise ValueError("Expected an isolated conversation per trial")
            chats.add(chat)
        seen[key] = dict(row, quality=reviewed_quality(row))
    levels = {}
    for level in selected_levels:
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
    ultra_pairs = []
    for key, row in seen.items():
        if key[2] == "ULTRA":
            baseline = seen.get((key[0], key[1], "PRO"))
            if baseline and all(r["outcome"] != "PROVIDER_UNAVAILABLE" and r.get("quality") is not None for r in (row, baseline)):
                ultra_pairs.append(row["quality"] - baseline["quality"])
    return dict(schema=schedule["schema"], source_sha=schedule["source_sha"], manifest_sha256=schedule["manifest_sha256"],
                levels=levels, matched_pro_instant_pairs=len(pairs),
                matched_ultra_pro_pairs=len(ultra_pairs),
                mean_ultra_pro_quality_difference=sum(ultra_pairs) / len(ultra_pairs) if ultra_pairs else None,
                mean_quality_difference=sum(pairs) / len(pairs) if pairs else None,
                missing_trials=len(expected) - len(seen))


def qualify(schedule, observations, previous_schedule, previous):
    """Compare reviewed runs with canonical claim IDs for paraphrases and translations."""
    from math import ceil

    def collect(plan, rows):
        if score(plan, rows)["missing_trials"] or not rows or len(rows) != len(plan["trials"]):
            raise ValueError("Incomplete matched benchmark")
        samples = {}
        trial_groups = {}
        for r in rows:
            if r.get("cohort") not in ("direct", "lookup", "research"):
                raise ValueError("Missing cohort")
            if any(type(r.get(k)) is not bool for k in ("warm", "cache_hit", "correct", "provider_failed")):
                raise ValueError("Missing reviewed flags")
            group = (r["task_id"], r["repeat"])
            condition = (r["cohort"], r["warm"])
            if trial_groups.setdefault(group, condition) != condition:
                raise ValueError("Mismatched cohort or warm state within matched trial")
            if any(type(r.get(k)) is not int or r[k] < 0 for k in
                   ("elapsed_ms", "first_ms", "words", "optional_tokens", "unnecessary_words")):
                raise ValueError("Invalid measurement")
            if plan.get("schema") == FULL_SCHEMA:
                for field in ("reasoning_tokens", "tool_attempts", "tool_successes", "total_tokens"):
                    if type(r.get(field)) is not int or r[field] < 0:
                        raise ValueError(f"Missing or invalid {field}")
                if r["reasoning_tokens"] > min(r["total_tokens"], CEILINGS[r["level"]]):
                    raise ValueError("Cumulative reasoning exceeded the selected mode or measured total")
                if r["tool_successes"] > r["tool_attempts"]:
                    raise ValueError("More tool successes than attempts")
            if r["first_ms"] > r["elapsed_ms"] or r["unnecessary_words"] > r["words"]:
                raise ValueError("Impossible measurement")
            if r["outcome"] == "SUPPORTED" and not r["words"]:
                raise ValueError("Missing answer")
            for k in ("claims", "supported", "cited"):
                if not isinstance(r.get(k), list) or any(not isinstance(v, str) or not v.strip() for v in r[k]):
                    raise ValueError("Missing curated claim judgments")
            claims = set(r["claims"])
            useful = claims.intersection(r["supported"], r["cited"])
            retrieved = r.get("retrieved_findings")
            if retrieved is not None and (
                not isinstance(retrieved, list) or any(not isinstance(v, str) or not v.strip() for v in retrieved)
            ):
                raise ValueError("Invalid reviewed retrieved findings")
            retrieved = None if retrieved is None else set(retrieved)
            if retrieved is not None and r["cohort"] != "direct" and not useful <= retrieved:
                raise ValueError("Used finding is missing from the reviewed retrieval inventory")
            key = tuple(r[k] for k in ("task_id", "repeat", "level", "provider_sha256", "fixture_sha256", "cohort", "warm"))
            samples[key] = dict(r, useful=useful, retrieved=retrieved, duplicates=len(r["claims"]) - len(claims),
                                unsupported=len(claims.difference(r["supported"])),
                                incorrect_citations=len(claims.difference(r["cited"])),
                                complete=r["outcome"] == "SUPPORTED",
                                failed=r["provider_failed"] or r["outcome"] == "PROVIDER_UNAVAILABLE")
        return samples

    def summary(rows):
        def percentiles(field):
            values = sorted(r[field] for r in rows)
            return {f"p{n}": values[ceil(len(rows)*n/100)-1] for n in (50, 90, 95)}
        result = {k: sum(r[k] for r in rows) for k in ("duplicates", "unsupported", "incorrect_citations",
                  "complete", "failed", "cache_hit", "words", "optional_tokens", "unnecessary_words")}
        if schedule.get("schema") == FULL_SCHEMA:
            for field in ("reasoning_tokens", "tool_attempts", "tool_successes", "total_tokens"):
                result[field] = sum(r[field] for r in rows)
            attempts = result["tool_attempts"]
            result["tool_success_rate"] = result["tool_successes"] / attempts if attempts else None
        result["findings"] = sum(len(r["useful"]) for r in rows)
        measured = [r for r in rows if r["retrieved"] is not None]
        retrieved = sum(len(r["retrieved"]) for r in measured)
        used = sum(len(r["retrieved"] & r["useful"]) for r in measured)
        return dict(result, runs=len(rows), latency=percentiles("elapsed_ms"), first=percentiles("first_ms"),
                    evidence_utilization_samples=len(measured), evidence_retrieved=retrieved,
                    evidence_utilization=used / retrieved if retrieved else None,
                    density=100*result["findings"]/max(1, result["words"]),
                    accuracy=sum(r["correct"] and r["complete"] for r in rows)/len(rows))

    selected_levels = schedule_levels(schedule)
    if schedule_levels(previous_schedule) != selected_levels:
        raise ValueError("Benchmark level inventories differ; run matched schedules")
    old, new = collect(previous_schedule, previous), collect(schedule, observations)
    if old.keys() != new.keys() or schedule["source_sha"] == previous_schedule["source_sha"]:
        raise ValueError("Expected paired trials from different revisions")
    groups = {}
    for key, row in new.items():
        base = old[key]
        if (row["unsupported"] or row["incorrect_citations"] or not row["useful"] >= base["useful"]
                or row["correct"] < base["correct"] or row["complete"] < base["complete"]
                or row["failed"] > base["failed"] or row["duplicates"] > base["duplicates"]):
            raise ValueError(f"Quality regression in {key[:3]}")
        groups.setdefault((row["level"], row["cohort"], row["warm"]), []).append(key)
    if not {"direct", "lookup", "research"} <= {k[1] for k in groups}:
        raise ValueError("All three cohorts required")
    for cohort, warm in {(k[1], k[2]) for k in groups}:
        if any((level, cohort, warm) not in groups for level in selected_levels):
            raise ValueError("Missing intelligence level")
    report = {}
    for (level, cohort, warm), keys in groups.items():
        a, b = (summary([data[k] for k in keys]) for data in (old, new))
        label = f"{level}/{cohort}/{'warm' if warm else 'cold'}"
        if b["accuracy"] < .98:
            raise ValueError(f"Accuracy gate failed for {label}")
        if (level == "PRO" or level == "ULTRA" and schedule.get("schema") == FULL_SCHEMA) and cohort == "research":
            if b["findings"] <= a["findings"] or b["density"] < a["density"]:
                raise ValueError(f"No discovery gain for {label}")
        if level == "ULTRA" and cohort == "research":
            if b["findings"] < a["findings"] or b["density"] < a["density"]:
                raise ValueError(f"Ultra evidence regression for {label}")
        if level == "INSTANT" and cohort != "research":
            if (b["latency"]["p50"] >= a["latency"]["p50"]
                    or any(b[m][p] > a[m][p] for m in ("latency", "first") for p in a[m])
                    or b["unnecessary_words"] > a["unnecessary_words"] or b["optional_tokens"] > a["optional_tokens"]):
                raise ValueError(f"Instant regression for {label}")
        report[label] = dict(before=a, after=b)
    return report


def dashboard(report):
    lines = ["# Matched intelligence trials", "",
             "Each row shows baseline → candidate. Latencies are in milliseconds. Density counts distinct supported findings with correct citations per 100 words.",
             "", "| Group | Runs | p50 | p90 | p95 | First p50 | Accuracy | Complete | Hits | Failures | Findings | Density | Optional tokens | Unnecessary words |",
             "|---|" + "---:|" * 13]
    for label, pair in sorted(report.items()):
        def cells(run):
            return [*run["latency"].values(), run["first"]["p50"], f'{run["accuracy"]:.1%}',
                    run["complete"], run["cache_hit"], run["failed"], run["findings"],
                    f'{run["density"]:.2f}', run["optional_tokens"], run["unnecessary_words"]]
        changes = [f"{a} → {b}" for a, b in zip(cells(pair["before"]), cells(pair["after"]))]
        lines.append("| " + " | ".join([label, str(pair["after"]["runs"]), *changes]) + " |")
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("plan", "score", "qualify"))
    parser.add_argument("input", type=Path, help="Manifest for plan, generated schedule for score")
    parser.add_argument("--observations", type=Path)
    parser.add_argument("--previous-schedule", type=Path)
    parser.add_argument("--previous-observations", type=Path)
    parser.add_argument("--dashboard", type=Path, help="Markdown report for a successful qualification")
    args = parser.parse_args()
    if args.dashboard and args.mode != "qualify":
        parser.error("--dashboard requires qualify")
    data = json.loads(args.input.read_text())
    if args.mode == "plan":
        result = plan(data)
    else:
        if not args.observations:
            parser.error("--observations is required for scoring")
        rows = json.loads(args.observations.read_text())
        if args.mode == "qualify":
            if not args.previous_schedule or not args.previous_observations:
                parser.error("qualification requires both previous files")
            result = qualify(data, rows, json.loads(args.previous_schedule.read_text()),
                             json.loads(args.previous_observations.read_text()))
            if args.dashboard:
                args.dashboard.write_text(dashboard(result), encoding="utf-8")
        else:
            result = score(data, rows)
    print(json.dumps(result, indent=2))

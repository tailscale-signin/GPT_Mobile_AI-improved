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
    cannot be combined with explicitly run-bound observations.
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
                        and ("run_id" not in check or check["run_id"] == trial["run_id"])):
                    checked.add(key)
        decoded += len(loaded)
        visible += len(drawn)
        qualified += len(checked)
    return {"observed_runs": measured, "expected": expected, "decoded": decoded,
            "in_viewport": visible, "qualified": qualified,
            "qualified_percent": 100 * qualified / expected if expected else None}


def summarize(rows):
    groups = defaultdict(lambda: defaultdict(list))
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
            results[mode] = {
                "runs": len(trials),
                "heroes": hero_counts(trials),
                "total_tokens": median(t["input_tokens"] + t["output_tokens"]
                                       if t.get("input_tokens") is not None and t.get("output_tokens") is not None
                                       else None for t in trials),
                "generation_completed": sum(t["receipt"].get("generationCompleted") is True for t in trials),
                "model_check_only": sum(t["receipt"].get("verificationStatus") == "MODEL_CHECK_ONLY" for t in trials),
                "first_answer_ms": median(t["receipt"].get("firstAnswerMillis") for t in trials),
                "input_tokens": median(t.get("input_tokens") for t in trials),
                "output_tokens": median(t.get("output_tokens") for t in trials),
            }
        output.append({"cohort": dict(zip(("case_id", "source_revision", "provider_route", "prompt_digest"), cohort)),
                       "missing_modes": [mode for mode in MODES if mode not in modes], "modes": results})
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trials", type=Path, help="JSONL trial records")
    args = parser.parse_args()
    with args.trials.open(encoding="utf-8") as source:
        print(json.dumps(summarize(json.loads(line) for line in source if line.strip()), indent=2))


if __name__ == "__main__":
    main()

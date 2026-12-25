#!/usr/bin/env python3
"""Summarize measured intelligence receipts from matched, content-free trial records."""
import argparse
import json
import statistics
from collections import defaultdict
from pathlib import Path

MODES = ("INSTANT", "FAST", "BALANCED", "DEEP", "PRO")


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

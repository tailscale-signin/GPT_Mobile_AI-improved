# Adaptive intelligence qualification

Use the existing randomized range planner for both revisions. Keep the task IDs, seed, repeat counts, fixture and provider hashes identical. Include direct, lookup and research tasks, and run all five levels under the same warm or cold conditions per repeat. Record failures as trials. Never substitute a zero-duration success for a timeout.

Run the paired check after collecting both sets of observations.

```sh
python3 scripts/benchmark_intelligence_range.py qualify candidate-plan.json \
  --observations candidate.json --previous-schedule baseline-plan.json \
  --previous-observations baseline.json --dashboard comparison.md
```

The command exits nonzero on missing trials or a regression. It writes a Markdown comparison on success. Use a fresh output path for each comparison. Keep the JSON output with the exact tested revisions. This command requires reviewed observations and does not collect provider traffic.

Each observation retains the scheduled fields, source_sha and outcome from the existing score command. Add the following fields.

| Fields | Meaning |
| --- | --- |
| cohort | direct, lookup or research |
| warm, cache_hit, provider_failed, correct | Boolean observations. Include recovered failures. |
| elapsed_ms, first_ms | Nonnegative integers from submission to completion and first visible answer. For an absent answer use the terminal failure time and a failure outcome. |
| words, unnecessary_words, optional_tokens | Nonnegative counts. Exclude required policy and user instructions from optional overhead. |
| claims | Ordered list of canonical finding IDs, including repeats. Assign one ID to equivalent translations and paraphrases. |
| supported, cited | Lists of IDs adjudicated against the fixture and the cited passages. For claims requiring no citation, mark the citation criterion satisfied only after checking the result. |

Qualification checks each paired trial for lost findings, new provider failures, incomplete answers, incorrect citations, unsupported assertions and increased duplication. It also checks accuracy, Instant latency distributions and PRO discovery density per cohort. A passing comparison is evidence about that sample only. Report trial counts and hardware alongside results. The proposed 1–3 second median and 2–4× discovery targets require separate measurement.

The runtime graph estimates lexical overlap and possible disagreements. It cannot certify semantic equivalence or source independence. Preliminary status notices are transient. The reviewed response remains authoritative.

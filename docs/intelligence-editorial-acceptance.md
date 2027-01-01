# Research and editorial acceptance

These are proposed goals. The supplied baseline is a prior assessment. No score can be inferred from code coverage, a successful download, a completed model call or a green build.

| Dimension | Prior assessment | Goal | Proposed measurement |
| --- | ---: | ---: | --- |
| Research depth | 48 | 95 | Percentage of required facts supported by distinct, relevant passages, with conflicts identified |
| Token efficiency | 35 | 90 | Percentage of paired runs that preserve required evidence and answer quality within the predeclared total token budget |
| Editorial presentation | 40 | 95 | Percentage of applicable layout, attribution, readability and navigation checks passed |
| Visual delivery verification | 15 | 98 | Percentage of expected hero displays with matching viewport draw, captured content and credit |
| Final-answer review | 35 | 98 | Percentage of seeded defects corrected without introducing an unsupported claim or citation |
| Overall | 58 | 95 | Independent end-to-end task rubric, scored against the original request |

## Run design

Freeze the build, provider, profile, token limits, prompts, source snapshots and expected outcomes before the comparison. Repeat with the same inputs across Instant through Ultra and report by mode. Keep raw counts alongside percentages. Include failed and timed-out runs. Mark missing measurements unavailable. Do not average the five targets into the overall score.

- Use a dated correction, syndicated copies, a conflicting report and a community account. The timeline specialist shares the community review budget. Community evidence takes priority when present. Only approved missing topics may trigger retrieval.
- Compare the complete token ledger including previews, specialist calls, corrections and failed calls. Verify the writer still has its reserved capacity. Check that a compact packet keeps cited IDs and disputed evidence.
- In the unknown-price case, confirm the authorized journal saves pages, inference stays blocked and a new writing attempt rechecks current prices. Confirm an old attempt cannot authorize another one.
- On Android, run EditorialPhotoInstrumentedTest and inspect portrait, landscape, unavailable image and retry on narrow and wide screens with large text. Capture the hero and attribution after each swipe. A thumbnail, decode, offscreen draw or renderer log alone cannot pass.
- Replay a GitHub denial with and without explicit permission evidence, an ambiguous operation, a missing draft and an interrupted partial response. Preserve completed receipts and unresolved outcomes. No replay of a write or false verification is allowed.

Record the exact commit, device, Android version and run count with every result. Keep the five issue reproductions separate from aggregate quality metrics.

## Delivery benchmark

Run `python3 scripts/benchmark_intelligence_delivery.py trials.jsonl` with the trial fields in [the delivery guide](repairs/instant-pro-evidence-recovery.md). Include all agents and retries in each run's token totals. Missing token pairs are excluded from the total median and reduce its observed count.

For photo trials, supply `expected_heroes` as a list of distinct 12-character preview keys planned for that run, including missing renders. Supply `photo_ui` as the ordered PHOTO_UI message strings from that run only, without log prefixes. Supply `hero_checks` keyed by the render UUID, each containing the matching `preview` key and boolean `pixels` and `credit` results from an independent screen check. For run-bound renderer events, the independent capture must supply the same `run_id`. Legacy unscoped events and captures must not be mixed with scoped evidence. The report counts missing decodes, decoded heroes without viewport delivery, and viewport deliveries without a qualified capture separately. Never infer these booleans from log events. Use only content-free trial records. A missing expected list leaves the run unmeasured. Missing observations for an expected hero count against qualification. The percentage covers only measured hero trials.

### Independent acceptance rubric

For independently scored trials, supply a frozen `rubric_plan` with an `id` and an `expected` mapping from dimension to distinct, opaque check IDs. Supported dimensions are `research_depth`, `token_efficiency`, `editorial_presentation`, `final_answer_review`, and `overall`. Photo qualification remains a separate renderer/capture measurement. Every planned trial in a matched cohort must use the same plan (including check identities).

After independent review, supply an optional `rubric_observation` with the exact trial `run_id`, matching `rubric_id`, `source: "independent_review"`, and a `checks` mapping from dimension to check-ID/boolean pairs. Only record a boolean when a reviewer has measured the check; omit unknown results. Do not create observations from generation completion, model agreement or provider usage alone. For example:

```json
{
  "rubric_plan": {"id": "frozen-v1", "expected": {"research_depth": ["source", "conflict"], "overall": ["task"]}},
  "rubric_observation": {"run_id": "trial-1", "rubric_id": "frozen-v1", "source": "independent_review", "checks": {"research_depth": {"source": true, "conflict": false}}}
}
```

The report gives expected, observed, passed, failed and unmeasured checks, pass rate among observed checks, pass rate relative to all expected checks, and measurement coverage. Runs without plans are counted separately, not silently scored. Compare the target against expected-check coverage, and require complete planned-run and check coverage before declaring qualification. The overall dimension is an independent task-level rubric, not an average of other dimensions. This format records supplied reviewer observations; it does not authenticate the reviewer or generate a grade automatically.

### Target assessment

The benchmark includes `acceptance_targets` per mode and matched cohort. A dimension reports `NOT_MEASURED`, `INCOMPLETE_COVERAGE`, `BELOW_TARGET_IN_SAMPLE` or `MEETS_TARGET_IN_SAMPLE`. Independent rubric dimensions require a plan for every included run and a measurement for every planned check before meeting a target. Visual delivery requires an explicit expected image inventory for every run; an empty inventory means no images are expected for that run, not successful visual qualification. Missing independent image captures count against the planned image denominator. Sample-level target results are descriptive, not release approval, a statistical guarantee or proof of performance on a different device or revision.

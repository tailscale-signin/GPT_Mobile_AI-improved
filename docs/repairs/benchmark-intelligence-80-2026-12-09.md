# December 9 benchmark and intelligence repair acceptance ledger

Origin: complete benchmark export, run `f3f8d22b-eac2-4f93-9ab0-98f57ba357da`, app commit `dbcd5fd3912d2d29386ad833df89e32d0af2275a`, suite 16, fixture execution v3. User requested all 80 audit recommendations in the live draft PR #2651 and publication only after exact-head green. Use the current PR head, not this document's creation revision, for every write. Preserve concurrent workers with fast-forward, expected-head updates. No benchmark answer leakage, fabricated provider settings, relaxed strict grade, unconditional mutation replay, or release-gate bypass.

## Current code deliveries (not release acceptance)

- `71af3d9e`: independent factual/workflow/correction/non-progress outcome evidence and UI/regression test.
- `36d3b80f`: separate typed numeric value diagnostics for evaluator-qualified v4 unit families; strict historical grades retained.
- `289a5f42`: Responses transport timing and explicit completed event instrumentation with tests.
- This commit: independent exported diagnostic metrics and explicit historical strict quality labels.

Replayed original JSON through the intended evidence predicates: 25 terminal scored cases; 17 recorded factual matches, 1 ungraded among the 18 diagnostic cases; 16 verified matching original tool workflow deliveries; 12 successful non-progress calls. This is a source/data check, not an Android or live provider test. Existing code already supports multiple execution policies, linked case sets, recovery guards, and versioned receipts; do not duplicate or claim full acceptance merely because symbols exist.

## Follow-up: workload-level outcome evidence

Added a serialized, optional workload/category/evidence-scope breakdown of unique terminal cases with retained strict grades, independent factual observations and matching original-answer workflow outcomes. Expanded capability details display the same counts. Conflicting call-ID receipts are excluded from successful non-progress counts and cannot establish an entirely non-progress round. Regression methods in BenchmarkOutcomePresentationTest cover ambiguous cases, distinct evidence scopes and conflicting/identical receipts. This advances 11–14, 18, 54 and 79 only partially; no live engineering or planner adaptation is inferred. Historical strict grades and existing cohort identity are unchanged. Tests require exact-head CI; no execution is claimed here.

## Follow-up: completion-qualified workflow efficiency

Per workload and evidence scope, export and display measured end-to-end median/p95, recorded terminal-round median and relevant successful call counts for verified original workflow deliveries only. Missing durations and missing or contradictory call evidence stay outside their denominators; failed delivery never gets efficiency credit. Historical strict grades and cohort identity remain unchanged. This advances 39 and 76, and partially 4 and 69. Regression source covers strict-failed but independently verified deliveries, unknown timing, contradictory receipts and failed delivery. No exact-head test execution claimed.

## Follow-up: complete call-inventory evidence

Reject blank, contradictory and ordinal-colliding call receipts from independent efficiency/progress diagnostics. Count a wholly non-progress round only when the case has a complete, contiguous call inventory reconciled to its attempted and successful call totals; retained individual valid observations remain useful even when the full inventory is unknown. This is a partial repair of 2, 18, 54, 69 and 76, not planner adaptation or exact-head acceptance. Regression source covers missing, contradictory, malformed and valid inventories. Historical strict grades are unchanged.

## Follow-up: reconstructed timing integrity

Legacy task efficiency now uses checked nonnegative addition of primary and assisted repair duration instead of allowing a negative repair duration to reduce the recorded elapsed time. Overflow or malformed component timing stays unknown; explicit end-to-end timing remains authoritative when nonnegative. Added regression coverage in BenchmarkAssistedEfficiencyTest for valid reconstruction, negative repair duration, overflow and explicit timing. This partially advances 39, 69 and 76, without changing strict grades, task cohorts or authorization. Corrected the exact-head argument wrapping lint failure in BenchmarkPerformanceEvidenceTest. Source parent: `751eb53cabab98975dcbe96215a50e56e80878df`. Actual JVM and hosted CI execution still required.

## Follow-up: wall-clock bound integrity

Reject malformed negative or reversed wall-clock bounds before subtracting run, readiness or paired-experiment timestamps; imported extreme values cannot overflow into a negative measured duration. Finished-run all-in timing remains unknown when invalid. Added regression source covering normal, missing, unfinished, reversed and extreme timestamps in BenchmarkAssistedEfficiencyTest. Partial progress on 39, 69 and 76; no strict grade, cohort or authorization change. Source parent: `b2b18bcb26013bbd8b799f99b3956c7519e65239`. Exact-commit execution remains required.

## Follow-up: readiness usage integrity

A retired readiness probe cannot increase the visible-answer budget if its identity is blank or its reported total output contradicts the final reasoning usage or exceeds the admitted output envelope. Unknown total output remains distinct from contradictory usage. Regression source covers valid and missing usage, negative and undersized totals, excess totals and blank attempt IDs. This partially advances 25, 37 and 74; live provider qualification remains outstanding. Corrected prior-head Kotlin lint diagnostics in BenchmarkOutputBudgetTest and RequestConstraints when still present. Source parent: `65d8755198e12cba316e5f127bd037f05d22c715`. No exact-commit test pass is claimed.

## Follow-up: assisted delivery attribution

The six additional defects include completed original workflows being counted as assisted deliveries. The versioned outcome summary now counts unique executed terminal cases only when a verified format correction or a dispatched terminal successful final repair with a positive task-validation observation is present; a contradictory repair grade is rejected. A native original-answer match no longer qualifies merely because the outcome wrapper exists. Updated presentation and regression sources cover native, corrected, failed, incomplete, duplicated and contradictory receipts. Historical strict grades and raw receipts remain untouched; the derived summary policy is v2 (old serialized summaries keep their legacy default). Partial progress on 11–14, 20, 59, 69, 76 and 79. Exact JVM/Android execution and full six-defect acceptance remain pending. Six wrapping diagnostics in CompiledToolContract addressed without logic change; concurrent readiness changes already addressed the other four prior lint diagnostics and were preserved. Source parent: `2ff7e56dcc7a9cd5586e6f591c1d4b74803eb47f`.

## Follow-up: all-in effort receipt identity

Do not collapse repeated legacy fixtures by test ID when execution identity is absent. Coalesce only identical receipts with an explicit attempt, logical request, or physical request identity; conflicting identities and overlapping physical requests make all-in usage and cost unknown rather than silently choosing one receipt. Preserve raw strict grades and native/assisted cohorts. Regression source in BenchmarkAssistedEfficiencyTest covers repeated legacy fixtures, exact identified copies, conflicting usage and overlapping physical requests. Partial progress on 18, 38, 39, 46, 69 and 76; source parent: `9ab5827898dd251413e5a6d731cc1828101b2bd6`. Exact JVM/Android execution remains required. Prior wrapping lint diagnostics were addressed where still present; no claim of lint success.

## Follow-up: scored effort receipt identity

Apply the same exact identified-receipt deduplication and ambiguity guard to the scored task effort population (not only the all-in token/cost population). Conflicting or overlapping scored receipts now keep aggregate duration, retry duration, cost and per-success efficiency unknown and mark the projection provisional; the original sample outcomes are retained. Legacy repeated fixtures without execution identity remain separate. Version the new derived efficiency policy as v2 while retaining the legacy serialized default. Regression source in BenchmarkTaskEfficiencyTest covers identical identified receipts, repeated legacy fixtures, conflicting time, outcome and overlapping physical requests. Partial progress on 18, 39, 46, 69 and 76; no exact-commit test execution claimed. Source parent: `66577c4bac3dc769c84c6811cbe39373f3a0ad46`.

## Follow-up: native performance measurement integrity

Native prefill/decode performance observations now reject contradictory explicit count or duration measurements rather than falling back to a reported rate. Checked accumulation prevents imported extreme durations from wrapping into a plausible positive aggregate rate. Raw segment measurements are retained, and absent duration/count evidence remains distinct from contradictory evidence. Added regression source for valid aggregate throughput, negative/zero duration, negative processed counts and overflowing sums. Partial progress on 38, 39, 69 and 76; no strict grade, cohort or authorization changes. Corrected two prior-head Kotlin condition-wrapping diagnostics in BenchmarkQuickRetest. Source parent: `2ffedc87d647341ad0d6aebd81ca6c0f1f0bab0b`. Exact-commit CI and live qualification remain outstanding.

## Follow-up: contradictory cache evidence

Suite-16 comparison binding now distinguishes negative imported cached-token counts and conflicting final counts for the same identified invocation from legitimate mixed cache observations across separate requests. Contradictory scored-run cache evidence disqualifies verified timing; identical receipts and valid historical cohort bindings remain unchanged. Regression source in BenchmarkComparisonAnchorTest covers negative summary and per-invocation counts, conflicting final receipts, legitimate mixed requests, and duplicate identical receipts. Partial progress on 38, 44, 60 and 76; no changes to strict grades or execution authority. Exact source parent: `251a27cf4cf1ac2105dec1fb3959e2b2b9a0ba8a`. Hosted compilation/test execution remains required. The locked dependency scan passed on the parent but its separate research companion overlay digest compatibility test failed; do not accept that workflow as green.

## Follow-up: cross-attempt logical request overlap

Aggregate task and all-in effort now check every nonblank attempt and logical request identity independently, in addition to physical request overlaps. Different attempt IDs (or a missing attempt ID on one receipt) cannot conceal a shared logical request and inflate usage, cost or duration. Exact identified copies still deduplicate; independent requests and raw historical grades remain unchanged. Added BenchmarkTaskEfficiencyTest coverage for disjoint physical IDs, mixed identity availability, independent requests, exact replay and warmup/scored overlap. Partial progress on 18, 39, 46, 69 and 76; exact-commit regression execution remains pending. Source parent: `4b7625103bc8660d5b8c25857cf6c997ae519566`. The locked dependency audit separately fails research overlay compatibility; do not bypass its integrity check.

## Requirement status

`CODE_PENDING` means some concrete code or documentation exists, but the entire requirement is not necessarily implemented or verified. `EXISTING_REVIEW` means relevant production code exists; inspect exact current revision, close gaps, and verify. `OPEN` means a remaining implementation/qualification task. No item is marked VERIFIED by this initial ledger. Add code references, tests, observed results, and exact commit identity when advancing a row. Verify on new commits, not just the earlier build.

| ID | Requirement | Status | Acceptance |
|---:|---|---|---|
| 1 | Objective-aware tool ranking | OPEN | Generic production routing improves matched task selection without answer leakage. |
| 2 | Unhelpful successful calls | CODE_PENDING | Independent successful non-progress counters; connect to production planner and test no-progress recovery. |
| 3 | Workflow-state awareness | EXISTING_REVIEW | Verify objective-linked dependency and receipt state on live engineering workflows. |
| 4 | Excess calls | OPEN | Reserve mandatory execution/verification; paired trials show fewer detours without skipped requirements. |
| 5 | Inefficient recovery | OPEN | Target unresolved requirement after detour; retain original receipts and strict failures. |
| 6 | Discovery overhead | EXISTING_REVIEW | Prove local catalog choice and bounded expansion on realistic tasks. |
| 7 | Repeated ineffective exploration | EXISTING_REVIEW | Bound repeats, protect legitimate expected retries and state transitions. |
| 8 | Action relevance assessment | OPEN | Evaluate intent/state relevance before optional dispatch; never grant authority. |
| 9 | Selection versus argument failures | EXISTING_REVIEW | Keep distinct failure classes and per-call evidence; regress both. |
| 10 | Deterministic mechanical execution | OPEN | Only execute exact authorized read/continuation; retain receipt and reject ambiguity. |
| 11 | All-or-nothing engineering scores | CODE_PENDING | Separate strict grade and verified workflow/answer metric; per-category presentation remains to finish. |
| 12 | Coding score context | CODE_PENDING | Show simulated verified coding workflow separately from strict score; add real execution proof. |
| 13 | Repository score context | CODE_PENDING | Show verified simulated pagination independent of strict call efficiency. |
| 14 | Autonomy score context | CODE_PENDING | Separate autonomous completion, authorization, recovery and efficiency. |
| 15 | Instruction scoring | CODE_PENDING | Retain raw JSON compliance and per-question typed diagnostics; complete typed schema upgrade. |
| 16 | Research score clarity | OPEN | Separate factual knowledge, grounded answers and live source research. |
| 17 | Expected tool errors | EXISTING_REVIEW | Expected retry/permanent errors remain positive contract evidence; expose unexpected failures separately. |
| 18 | Category case deduplication | EXISTING_REVIEW | Current linkedSetOf prevents per-question duplicate case counts; regress duplicate/ambiguous receipts. |
| 19 | Conditional quality label | CODE_PENDING | Preserve old answer_correctness ID and score while exposing independent diagnostic metrics and accurate labels. |
| 20 | Historical compatibility | CODE_PENDING | New diagnostic policies separate from v6 strict scoring; test serialization and comparison cohorts. |
| 21 | Reasoning-disable wire control | OPEN | Qualify exact route capability; serialize supported Off only; unsupported remains disclosed. |
| 22 | Reasoning confirmation | EXISTING_REVIEW | Requested/admitted/acknowledged/observed independently attributed per physical attempt. |
| 23 | Adaptive effort benchmark | OPEN | All five accepted levels captured in benchmark request and comparison identity. |
| 24 | Explicit Off precedence | EXISTING_REVIEW | Off overrides soft effort; unsupported Off never falsely claimed. |
| 25 | Visible-answer reserve | OPEN | Qualify route reasoning debt; preserve hard cap and reject infeasible envelope. |
| 26 | Configured vs observed model alias | EXISTING_REVIEW | Bind configured and reported model with explicit unknown route and cache. |
| 27 | Workload-aware reasoning | EXISTING_REVIEW | Low mechanical effort only under exact verified next action; deep planning as needed. |
| 28 | Effort effectiveness | OPEN | Matched per-effort correctness, duration, reasoning tokens and completion. |
| 29 | Semantic vs format errors | CODE_PENDING | Separate numeric equivalence and original grade; preserve prior results. |
| 30 | Numeric-only instructions | OPEN | Versioned per-question required/allowed/prohibited units in new fixtures. |
| 31 | Typed JSON schema | OPEN | New typed fixture set; old strings and hashes immutable. |
| 32 | Per-question reasons | CODE_PENDING | Retain explicit unit/type/value reason; expand all answer families. |
| 33 | Bounded normalization | CODE_PENDING | Only versioned evaluator-approved units/numeric grammar; no arbitrary text stripping. |
| 34 | Fixture diversity | OPEN | Expand held-out task families; no reuse of rotations as independent tasks. |
| 35 | Context consumption | EXISTING_REVIEW | Measure bounded projections preserving sources, tool pairs, dependencies and verification debt. |
| 36 | Recovery latency | OPEN | Replan from first non-progress observation and measure matched runs. |
| 37 | Readiness overhead | EXISTING_REVIEW | Validate compatible quick retest only after fresh canaries; ranking requires full qualification. |
| 38 | Speed repetitions | OPEN | Repeated independent measurements with median/p95 and cold/warm/route qualifications. |
| 39 | Efficiency score | OPEN | Multi-axis task time, model rounds and relevant call efficiency independent of strict result. |
| 40 | Bookkeeping overhead | EXISTING_REVIEW | Profile presentation/persistence and bound retained histories without weakening durable state. |
| 41 | Missing finish reasons | CODE_PENDING | Responses completed status retained as response.completed, not fabricated stop; test complete/incomplete/failure. |
| 42 | Parsed event/payload timing | CODE_PENDING | Actual Responses transport records first recognized frame and actual assistant payload; metadata alone excluded. |
| 43 | Unknown route | EXISTING_REVIEW | Expose missing route; qualify comparisons and never invent serving revision. |
| 44 | Unknown cache | EXISTING_REVIEW | Record explicit cache counts only; qualify comparisons. |
| 45 | Remote native metrics | OPEN | Show not applicable for remote-native receipts and preserve null evidence. |
| 46 | Cost measurement | EXISTING_REVIEW | Route-bound final usage/prices with unknown total if any required observation missing. |
| 47 | Real coding tasks | OPEN | Isolated actual patch plus build/test receipt; never call synthetic result SWE-bench. |
| 48 | Live GitHub tests | OPEN | Authorized isolated live pagination, CI, reconciliation, release checks. |
| 49 | Divergent APK provenance | EXISTING_REVIEW | Compare source trees; merge-only divergence is not automatically missing code. |
| 50 | Exact build verification | OPEN | App/build/SHA/policy binding and exact-head CI before publish. |
| 51 | Objective-aware ranking | OPEN | Shared production ranking with mandatory tools preserved. |
| 52 | Prerequisite graph | EXISTING_REVIEW | No action before its required evidence; reject stale/unknown dependency. |
| 53 | Current-state preference | EXISTING_REVIEW | Prefer current pinned revision over archive except explicit historical request. |
| 54 | Non-progress detection | CODE_PENDING | Capture successful calls without progress and exclusively non-progress rounds; production adaptation remains. |
| 55 | Dynamic reprioritization | OPEN | Re-rank on newly verified state; preserve mandatory/recovery schemas. |
| 56 | Argument provenance | EXISTING_REVIEW | Exact source and selector lineage; no fabricated argument authority. |
| 57 | Adaptive discovery | EXISTING_REVIEW | Expand authorized catalog only as needed; no repeated identical discovery. |
| 58 | Model-native benchmark | EXISTING_REVIEW | Validate deterministic/native lane, no hidden assistance or fixture changes. |
| 59 | Enhanced benchmark | OPEN | Versioned engine-assisted lane uses production policy; do not remove distractors or change strict grades. |
| 60 | Matched comparisons | OPEN | Same fixture/version/route/effort; compare independent lanes with explicit cohort. |
| 61 | Tool-order randomization | OPEN | Seeded versioned permutations; strict answer remains unchanged. |
| 62 | Adversarial distractors | EXISTING_REVIEW | Keep raw lane distractors, add held-out variants and verify no overfitting. |
| 63 | Action-specific schemas | EXISTING_REVIEW | Project only selected authorized action; original schema and argument validation retained. |
| 64 | Deterministic pagination | EXISTING_REVIEW | Exact cursor continuation with state and cycle protections; no arbitrary auto-mutation. |
| 65 | CI revision verification | EXISTING_REVIEW | Read exact head checks and reconcile changes; no older green acceptance. |
| 66 | Evidence freshness | EXISTING_REVIEW | Invalidate affected observations on revision change. |
| 67 | Duplicate mutations | EXISTING_REVIEW | Read back uncertain mutation outcome before any retry; no replay by assumption. |
| 68 | Automatic continuation | EXISTING_REVIEW | Persist verified steps and resume unresolved requirements; no invented continuation. |
| 69 | Recovery attribution | CODE_PENDING | Directly count non-progress observations; distinguish necessary following work; measured token/time attribution remains. |
| 70 | Benchmark replay | OPEN | Reproduce original fixture and retained receipt sequence; no provider replay of writes. |
| 71 | Semantic answer typing | CODE_PENDING | Versioned numeric observation and approved unit types; expand fraction/enum/quantity contracts. |
| 72 | Diagnostic explanations | CODE_PENDING | Reason codes for numeric errors, units and types; expand coverage. |
| 73 | Reasoning capability registry | OPEN | Capability tied to route/model/revision, explicit unknown states. |
| 74 | Provider canaries | EXISTING_REVIEW | Fresh controlled nonmutating probes before relying on support. |
| 75 | Adaptive calibration | OPEN | Measured effort budgets by workload; preserve user constraints. |
| 76 | Completion-aware efficiency | EXISTING_REVIEW | Failed/partial output cannot receive verified speed credit; expand efficiency dimensions. |
| 77 | Cross-profile regression | OPEN | Cloud, local and Gateway-backed profile matrix with exact evidence. |
| 78 | Benchmark integrity | EXISTING_REVIEW | No expected answers in model prompt or production ranker; immutable historic fixtures. |
| 79 | Unified classification | CODE_PENDING | Distinct original strict grade, typed answer observation, workflow, non-progress and terminal telemetry; broader taxonomy remains. |
| 80 | Release acceptance ledger | CODE_PENDING | This ledger records all 80 IDs. Mark verified only after exact implementation and test evidence; do not release early. |

## Release gate

1. Confirm all 80 rows have positive, scoped acceptance evidence, or explicitly blocked items remain unresolved and the PR stays draft. Coordinate with other December 7/9 benchmark, adaptive effort and IE8 work; reconcile their ledgers and never close incomplete work.
2. Keep original benchmark grades unchanged. Test the new diagnostic fields, legacy deserialization, same-population denominators, model-native versus assisted cohort identity, no fabricated provider settings, held-out distractors, and exact-source provenance.
3. Run full hosted Android and applicable Gateway/Windows/voice/security and release validation against the actual latest PR head. All required checks must be green; distinguish skipped/optional jobs and do not treat pending or canceled required checks as success. Require the actual new benchmark/integration evidence; synthetic success is not proof of live repository execution.
4. Recheck head, base, mergeability and concurrent changes immediately before merging. Merge only when all requirements and required checks are accepted.
5. Verify exact main commit CI, release authorization/version, build identity, signature continuity and signed installable artifacts. Publish through the repository's approved release workflow. Read back public non-draft release and assets. Report actual blockers and do not assert publication without verified release evidence.

## Follow-up: recovery aggregate integrity

Recovery-effort projection now includes token-only and duration-only observations; missing component measurements remain unknown. Checked nonnegative accumulation rejects negative and overflowing round/token/time totals; conflicting duplicate case receipts invalidate recovery totals instead of selecting the first. Exact duplicates retain one case, and the historical strict projection stays unchanged. New derived outcome policy v3; old serialized defaults retained. Added BenchmarkMetricsReplayTest regression for complete, partial, duplicate, conflicting, negative and overflowing observations. Partial progress on 18, 39, 69, 76 and 79. Source parent: `3934ea6f528430db0aba6b68a980e930036c762e`. Exact-commit execution remains required; no acceptance row promoted. Dependency compatibility remains blocked by the separate reviewed Airbnb overlay digest check.

## Follow-up: consistent independent repair qualification

Independent successful-final-repair counts now require the same dispatched, terminal, passed, task-validation-consistent receipt predicate as assisted delivery, plus a positive detailed validation observation. Legacy assisted receipts with missing detailed validation retain their prior assisted count but cannot establish independent repair success. Independent diagnostic policy v2; historical serialized default and strict grades unchanged. Regression source in BenchmarkMetricsReplayTest covers positive, contradictory, absent, failed and legacy evidence. Partial progress on 11–14, 20, 59, 69, 76 and 79; exact-commit tests remain required. Also addressed the recovery condition-wrapping lint error reported on source parent `46c0869bbc547d3046391537bc9fb724d29b704d`. Locked research companion compatibility remains red; no integrity bypass.

## Follow-up: progress and round measurement validity

Negative public-progress timestamps no longer establish a public-progress observation, and malformed negative round indices cannot qualify recorded-round workflow efficiency. Zero elapsed progress remains valid; missing or nonterminal evidence remains unqualified. Workflow answer observations and strict grades are unaffected. New independent evidence v4 and verified-workflow efficiency v2 retain historical serialized defaults. Regression source in BenchmarkOutcomePresentationTest covers negative, missing, zero and valid observations plus nonterminal rounds; also reconciles its outdated outcome-axes policy assertion with the existing v3 recovery projection. Partial progress on 39, 54, 69 and 76; no planner or live-provider qualification claimed. Source parent: `453730645ac4401d16ec4833b06034d1efef38f7`. Exact-commit execution and overlapping acceptance remain required.

## Follow-up: performance repeat attribution

Native performance qualification now detects shared logical request IDs and physical attempts across sample-level and runtime receipts, including collisions with other observed cases. Warmup and disposition-only performance rows remain raw but cannot establish ranked repeats. Native minimum-token admission uses Long accumulation. Derived performance policy v2 preserves the historical serialized default and strict grades. Added BenchmarkPerformanceEvidenceTest regression for alias collisions, warmup, disposition-only rows and valid independent repeats. Partial progress on 18, 38, 46 and 76; no acceptance row promoted. Also corrected three preceding-head DiagnosticMemoryWait condition-wrapping lint errors. Source parent: `a9d620d0fb8e197cce1e6f8ed633e62f041f10ed`. Exact JVM/Android execution remains required; locked dependency and Marketplace contracts both fail the reviewed Airbnb overlay digest gate, which remains unchanged.

## Follow-up: engineering metric trial and timing integrity

Engineering lane metrics now reject duplicate run IDs, duplicate profile/repeat/context slots, duplicate case rows and manifests or source/profile/policy bindings that do not match the frozen plan. The paired comparison also rejects repeated run IDs across trial slots. Warmup and disposition-only rows cannot establish a scored engineering outcome or measured task effort; negative durations are separately excluded and zero is retained. Derived engineering metric policy v2, raw evidence and historical strict grades unchanged. Regression source in BenchmarkEngineeringComparisonTest covers ambiguous identities, mismatched source/config/manifest, valid independent repeats, invalid timing and non-execution. Partial progress on 12–14, 18, 39, 60, 69 and 76; no exact-commit test execution or acceptance promotion claimed. Source parent: `50b9052fa91746d3640149fb3fdda7112a462c5b`.

## Follow-up: large paired sign-test stability and prepared trial-integrity repair

Reapply the previously prepared engineering-trial receipt repair from `5603a8168ca504cd9ff00f0afa8781178e8a3114` only after confirming every affected file still matched its original parent at source `aa56e8a835b8505d2175c4d1ae4646affd117409`. The exact sign gate now computes the lower tail relative to its largest probability mass in log space, avoiding false significance when 2^-n underflows for large near-tied independent-family populations. New comparison policy v3 preserves historical serialized defaults; strict grades and cohort definitions remain unchanged. Added large balanced, near-tied, reversed and clearly separated sign-test regression cases. Partial progress on 18, 38, 60, 76 and 79; hosted exact-commit test execution and overlapping release acceptance are required. No acceptance row promoted.

## Follow-up: qualified comparison presentation

Comparison deltas now require verified timing for composite rating, rate, latency and consistency; provisional raw observations remain visible without a comparative timing claim. Explicit execution policy must also match even if imported cohort text agrees. Nonfinite numeric values and impossible negative latency or nonpositive rate are omitted from comparison projections; overflowing differences stay unknown. Strict grades, original source receipts and cohort identity are unchanged. Added DynamicScoreEngineTest regression for provisional timing, policy mismatch, invalid values and overflow. Partial progress on 38, 39, 60 and 76; no acceptance row promoted. Source parent: `b2a5cb5951ce0bc015b6c8f60159d02914bb17e9`. Exact-commit CI remains required.

## Follow-up: cross-projection readiness identity

Visible-answer readiness adjustments now reject reused logical requests, invocation identities and provider request/generation hashes as well as physical attempts. Raw physical and invocation IDs are hashed using the existing receipt identity function so a later control-only projection cannot conceal an already observed admission. Existing retirement, hard output cap and explicit reasoning authorization remain unchanged. Regression source in BenchmarkOutputBudgetTest covers logical reuse, raw-to-hashed admission and invocation collisions, and independent controls. Partial progress on 25, 37, 69 and 74; no acceptance row promoted. Source parent: `28ba8bc6b52917fe0841133ce3a71eda2ea235f0`. Exact-commit compilation and execution remain required.

## Follow-up: dynamic requirement route focus

The production progressive catalog now keys its requirement-focus cache by the complete planner-selected focus (criterion, stage, query, operations and action projections), not just the criterion digest. A stable issue phase can lose its write routes when acquisition is restricted to verification evidence; the catalog must prioritize the surviving read route rather than reuse its earlier mutation-focused ordering. Returning to a normal admitted budget can restore the original focus. Explicit selection, authorization and context admission remain independent; this does not grant execution authority or modify frozen benchmark fixtures. Added GitHubRequirementToolFocusTest regression for normal, verification-only, repeated and restored focus at the same criterion identity. Partial progress on 1, 3, 8, 51, 52 and 55; exact-commit CI and live qualification remain necessary. Corrected the six previously reported wrapping errors in BenchmarkOutputBudgetTest by extracting the nested readiness control. Source parent: `80f035a630cda2c600d793d7ea11dde39da3d2ea`. No acceptance row promoted.

## Follow-up: projected CI supersession and typed workflow outcomes

The production engineering acceptance verifier now invalidates earlier green job receipts when a newer attempt survives only in the canonical planning inventory of a truncated result. The projected metadata cannot itself certify passing jobs; that still requires the existing complete job evidence and exact scope. Selected run and attempt identities must be positive numeric GitHub identifiers, and completed non-test jobs must report an explicit recognized conclusion rather than silently qualifying missing or unknown outcomes. Existing explicit neutral/skipped non-test dispositions remain distinct from passing tests and the external release gate still requires all mandatory checks green. Regression sources in GitHubVerificationReserveTest cover canonical projection, foreign scope, malformed selectors, missing/unknown conclusions, success, neutral/skipped non-test outcomes and failure. Partial progress on 50, 65, 66 and 76; no changes to historical benchmark strict grades, execution authority or publication gates. Corrected the preceding verification-reserve indentation error. Source parent: `a731c72bb7e3a5866ed4107f5e73ed0a456db15c`. Exact-commit CI and full cross-ledger qualification remain outstanding; no acceptance row promoted.

## Follow-up: page-specific non-progress attribution

Successful checklist traversal and incomplete-page recovery now require the receipt's current page to be a newly observed page of that traversal before increasing acquisition progress. A replayed page cannot borrow a larger aggregate from another observation and reset production stall detection; the genuinely new page can still advance its own frontier. Reject duplicate page entries, malformed explicit page selectors, and conflicting checklist dispatch resource page identity. Regression sources in GitHubChecklistReadProgressTest and GitHubPartialReadProgressTest cover replayed aggregate growth, genuine progress, malformed selectors and conflicting resource coverage. Partial progress on 2, 5, 7, 36, 54, 64 and 69; no claim of paired efficiency or live-provider qualification. Source parent: `4adacda3dcdb174515eb19f551b1e16ec6a350af`. No acceptance row promoted; exact-commit execution remains required. The preceding strict release-scope gate reports concurrent changed paths outside its approved manifest; do not broaden or bypass the gate without individually reviewing those changes.

## Follow-up: CI log progress and reuse scope

Production CI progress now rejects undispatched, mismatched-call and error-coded observations. Log coverage and immutable completed-attempt reuse require returned run/job/attempt and revision to agree with every explicit selector, including conflicting revision aliases on either the original or candidate log request. Valid pinned log reuse and newly covered intervals remain available; historical strict grades and execution authorization are unchanged. Regression source in GitHubCiReadProgressTest covers each mismatch, undispatched/error-coded evidence, conflicting aliases, valid coverage, repeat suppression and legitimate reuse. Partial progress on 2, 5, 7, 10, 53, 54, 56, 65 and 66. Exact-commit tests and live qualification remain required. Source parent: `91c05a6e5b93a023828f152162efcbcf1977e71d`. No acceptance row promoted.

## Follow-up: repository graph frontier evidence

Production graph progress now distinguishes absent/null frontier counters from malformed, negative or overflowing counters and rejects malformed completion flags or empty frontier observations. A contradictory error-coded response cannot establish progress. Nested graph status supplies expected-file and tree-completion observations when the outer envelope does not, retaining legitimate cached phone progress without requiring a remote dispatch. Added GitHubGraphReadProgressTest regressions for malformed/empty evidence, valid zero counts, nested status, repeat suppression and real advancement. Partial progress on 2, 5, 7, 36, 54 and 69; source parent: `f622a89a21b1bb0cf67e53a2e173eaf22243c24a`. No historical grade, benchmark fixture, authorization or release-gate changes. No acceptance row promoted; exact-commit hosted tests and live qualification remain outstanding.

## Follow-up: saved-page delivery and continuation integrity

The production saved-read continuation tracker now applies the same incomplete-projection guard as the replay consumption ledger before recording delivered intervals. An exactly delivered compact/projection-only or original-available-via-recovery wrapper cannot acknowledge the original unread interval. A contradictory error-coded response or ambiguous duplicate issuer call ID cannot advance the saved cursor either. Existing valid delivered pages, bounded continuation selection, explicit rereads and independent execution authorization remain intact. Regression source in GitHubSavedReadProgressTest covers all three previously unrecognized projection markers, contradictory errors, ambiguous issuers and recovery with the original delivered page. Partial progress on 5, 7, 10, 35, 54, 56, 64, 68 and 69; no strict grade or fixture changes. Source parent: `327e408c74533dc5596f7d44afacd9904310d39b`. No exact-commit execution or acceptance promotion claimed.

## Follow-up: successful visible-answer readiness calibration

The December 10 exported intelligent run passed a visible-answer canary using 286 of 542 reported output tokens for reasoning, but retained the 880-token visible-only allowance; the later warmup exhausted all 880 on reasoning. Full remote qualification now independently admits a fresh canary when a successful, strictly completed and identity-bound observation warrants a larger output envelope. It reserves up to twice the observed debt within the original ceiling (a conservative planning heuristic, not provider behavior confirmation); the existing three-adjustment bound, cutoff recovery, historical strict grades, explicit Off/authorization and native/assisted separation are preserved. No scored answer is replayed. Workload readiness policy v4 distinguishes this qualification from historical v3. Regression source in BenchmarkReadinessRunnerTest covers the observed 286/542 case, fresh requalification and rejected missing, contradictory, reused or out-of-envelope evidence. Partial progress on 25, 37, 74 and 75; exact-commit JVM/Android and live-route qualification remain outstanding. Source parent: `6fe30d2f7d4ec907e6040744aeea395db9429416`. No acceptance row promoted.

## December 10 benchmark follow-up

| December 10 requirements | Implementation and qualification |
| --- | --- |
| 1–12 | The Responses adapter resolves disable support against endpoint and model. Benchmark requests carry the selected effort, preserve saved Off, track measured output pressure and use independent readiness observations. Other providers require separate route qualification. |
| 13–24 | Progressive production discovery and assisted fixture selection share objective-aware ranking. Catalog ordering uses public descriptions and observed actions. Existing dispatch reconciliation, verification reserve and repository evidence policies remain the execution authorities. Full workflow and restart qualification is outstanding. |
| 25–36 | Suite 17 uses typed answer contracts, explicit field instructions, version 5 semantic diagnostics and schema-derived synthetic readiness payloads. Assisted chat has bounded checks for explicit numeric requests. Earlier suites retain their original fixtures and grades. |
| 37–48 | Matched reruns use fresh execution identities and full qualification. Recovery and useful-work attribution use the existing independent outcome summary. Matched latency and on-device overhead require measurements. |
| 49–60 | Matched modes share fixture seed, manifest and tool order. The installed APK set digest joins the result identity. Per-run target reporting distinguishes delivery, strict success and relevant calls. Real repository, Gateway, cross-profile and release qualification require separate execution evidence. |

The December 10 device exports predate these changes. No acceptance target or December 9 ledger row is promoted by this follow-up.

The targeted retest now accepts a terminal speed-warmup cutoff only when the original scored dependency was never dispatched. It starts a separate full qualification and seeds a new canary from the measured debt only if the APK, source revision, configuration, request policy and ceiling match. The shared catalog ranks declared dependencies after each model round while preserving the admitted tool list and pinned operations. The provider dispatcher applies the profile's saved reasoning preference before selecting an adapter and retains the dedicated llama.cpp preference. Native OpenAI Responses, Gemini and DeepSeek request receipts use their adapters' endpoint and model support declarations. These changes extend requirements 1–4, 8–11, 13–18, 23, 27, 44 and 45.

Standard exports also group matching deterministic and intelligent trials by the original profile settings, APK, fixture and environment. Repeated timing summaries require independent request ownership, qualified speed cases and matching observed serving conditions or local runtime evidence. Each mode retains its own samples. Median and p95 require at least three eligible trials in that mode. A missing route, different fixture or shared execution identity cannot establish a paired performance improvement.

Run `python3 scripts/qualify_benchmark_exports.py --source-sha <commit> --base-apk <installed-base.apk> --profile-uid <uid> <export.json> ...` on completed device exports. Repeat `--split-apk` for installed splits. The command hashes the supplied APKs, reconciles overlapping snapshots, checks the diagnostic and both matched Standard populations, verifies supported counts against original samples and reports incomplete evidence with a nonzero exit. Live integration, authorization review, release signing and publication retain their separate gates.

Assisted suite 17 planning now records the public observation and preferred action in each model-round receipt. A reserved Copilot session continues polling until the exact session receives a worker-ready start event from the expected producer. An issued continuation cursor favors another page, a final page favors verification, and an uncertain job submission favors reconciliation. The planner consumes only advertised actions and dispatched public exchanges. It keeps every operation and distractor available, leaves transition enforcement with the host and cannot dispatch or retry a write on its own.

For cross-profile regression qualification (requirement 59), repeat `--profile-uid` in the export qualification command. Every selected profile needs its own full diagnostic and both Standard modes on the same APK and revision. The matrix checks for a common fixture and seed across profiles, compares on-device runtime receipts with remotely observed model and route receipts, and rejects shared execution identities. It reports the benchmark thresholds for each profile separately. This command qualifies supplied measurements and does not launch model requests.

## Follow-up: transport-bound readiness evidence

The shared readiness identity inventory now joins the sample-level provider request hash and per-round transport invocation, provider request and generation hashes with existing reasoning-control and physical-attempt identities. Replayed provider receipts cannot qualify another budget adjustment merely by changing local attempt IDs or omitting reasoning-control observations. Repeated timing frames within one request collapse by identity; missing transport evidence retains existing handling. Added BenchmarkOutputBudgetTest.transportReceiptAliasesCannotQualifyAnotherReadinessStage for each alias, duplicate frames and independent requests. Partial progress on 25, 37, 69, 74 and 75; no historical grade, cap, explicit Off, authorization or publication changes. Source parent: `7aad676f1afa8e29a11fb54100f25d915d3d0b3b`. Actual exact-commit regression execution remains required; no acceptance row promoted.

## Follow-up: single-generation readiness transport integrity

Budget calibration now rejects distinct invocation, provider request or generation identities within one readiness sample, including contradictions between its summary, transport and reasoning projections, and rejects truncated transport inventory. Identical timing frames and absent optional transport fields remain distinguishable from conflicting evidence. The remote workload qualification gate also refuses a nominally passing visible-answer canary with ambiguous transport evidence rather than admitting scored work from it. Raw probe outcomes, retirement semantics, caps, explicit Off and historical grades remain unchanged. Added BenchmarkOutputBudgetTest.conflictingTransportWithinOneRoundCannotCalibrateReasoningDebt and BenchmarkReadinessRunnerTest.successfulCanaryWithAmbiguousTransportDoesNotQualifyWorkload, plus successful-probe controls. Partial progress on 25, 37, 69, 74 and 75; exact-commit JVM/Android and provider qualification still required. Source parent: `3fe9d52d71ee4aab8e66d2e2908efd32a42a534b`. No acceptance row promoted.

## Follow-up: final readiness replay fence

The production visible-answer readiness gate now independently rejects reuse of an earlier readiness attempt or physical, logical, invocation, provider-request or generation identity, even if the final canary passes its answer validator and reports no usable reasoning debt. Previously the budget-adjustment predicate could decline reused evidence while the final qualification still admitted scored work. This also rejects reuse of the retained budget's source probe identity. Existing independent probes and missing optional usage remain supported; raw outcomes, hard caps, explicit Off, native/assisted separation and authorization remain unchanged. Added BenchmarkReadinessRunnerTest.replayedPassingCanaryCannotQualifyAnEnlargedBudgetEvenWithoutReasoningUsage for six replay aliases and an independent control through the production runner. Partial progress on 25, 37, 69, 74 and 75; actual exact-commit JVM/Android and live-provider qualification remain required. Source parent: `fd4e6b766a3ae21fe568fdc88650a6370a35f5e3`. No acceptance row promoted.

## Follow-up: final readiness envelope consistency

The final production remote visible-answer readiness gate now rejects a nominally passing canary with an explicitly different output policy or effective allowance (or a mismatched requested allowance when effective evidence is absent), explicitly denied dispatch/admission, or an infeasible retained budget. Previously the calibration predicate could reject the observation while the final workload gate still admitted scored work. Missing optional settings remain unknown rather than fabricated confirmation, and native/profile-settings lanes, raw grades, hard ceilings, explicit Off and execution authority remain unchanged. Added BenchmarkReadinessRunnerTest.passingCanaryWithContradictoryEnvelopeCannotQualifyScoredWork with six negative and two positive scenarios. Partial progress on 25, 37, 69, 74 and 75; exact-commit regression and provider qualification remain required. Source parent: `55ccf1c346412e547c4f1964dac466f81bebde58`. No acceptance row promoted.

## Follow-up: final readiness usage consistency

The production remote visible-answer gate now rejects a nominally passing canary with contradictory final-reported output or reasoning usage, including disagreement between sample and single-round receipts, negative reasoning, zero output, output beyond the admitted envelope, and output entirely consumed by reasoning despite visible text. Missing or estimated usage is not promoted to measured evidence; raw canary grades, explicit Off, native/assisted separation and hard limits are unchanged. Added BenchmarkReadinessRunnerTest.passingCanaryWithContradictoryFinalUsageCannotQualifyScoredWork with six invalid and two valid/unknown cases. Partial progress on 25, 37, 69, 74 and 75; no exact-commit test execution or acceptance promotion claimed. Source parent: `a11fb622836170f2dc3812afc9306158683c8f4b`.

## Follow-up: readiness single-generation admission consistency

The shared visible-answer readiness transport predicate now also rejects multiple or unfinished model rounds, truncated reasoning-control observations, invalid raw physical IDs and contradictory raw-to-hashed physical admissions. Both calibration and the final workload gate use this predicate; matching or absent optional identity evidence remains distinct from conflicting evidence. Added BenchmarkOutputBudgetTest.contradictoryAdmissionProjectionCannotCalibrateAReadinessBudget and BenchmarkReadinessRunnerTest.passingVisibleCanaryRequiresUnambiguousRetiredGenerationEvidence, and corrected the existing positive cross-projection test to use the matching physical hash. Partial progress on 25, 37, 69, 74 and 75; no historical grade, reasoning authority, hard cap, cohort or release change. Source parent: `137a011eeeab607791ca11ba176c7eff8c43b1ed`. Regression source only; exact-commit JVM/Android and live-provider qualification remain pending. No acceptance row promoted.

## Follow-up: partial final reasoning reserve disproof

The production visible-answer readiness gate now independently treats final-reported reasoning usage in either the sample or the single-round projection as sufficient to disprove the admitted visible-answer reserve. Previously the stricter successful calibration predicate could decline adjustment for missing paired usage or identity and still allow scored timing under a known inadequate envelope. Partial evidence never authorizes a budget increase; independent workloads continue only if the insufficient canary has positive remote retirement evidence and no other contradictory evidence. Added BenchmarkReadinessRunnerTest.partialFinalReasoningEvidenceCanDisproveVisibleReserveWithoutAuthorizingAdjustment for sample-only, round-only, agreeing, unretired, boundary, estimated and unknown evidence. Partial progress on 25, 37, 69, 74 and 75; exact-commit integrated and live-provider qualification remain outstanding. Historical grades, explicit Off, hard caps and authorization are unchanged. Source parent: `bad43b58f2839f67e81355d70f5604224f09606c`. No acceptance row promoted.

## Follow-up: cross-run quick-canary replay fence

Quick Retest now carries the original Full qualification's observed execution identities in the in-memory reuse contract, including scored samples. Fresh canaries reject any replayed attempt, logical, physical, invocation or provider identity from the retained source, not only duplicates inside the current readiness run. The source contract carries identities, not prior answers. Added BenchmarkQuickRetestTest.quickCanaryCannotReplayExecutionFromOriginalQualificationOrScoredWork for ten replay variants and independent controls. Partial progress on 18, 37, 69 and 74; no historical grades, authorization, native/assisted separation or ranking changes. Source parent: `b6cd4709b3030cadf93336587d3414ecada5217a`. Exact-commit integrated regression execution remains required; no acceptance row promoted.

## Follow-up: intervening Quick Retest execution replay fence

The production setup reuse selector now rejects a Full qualification whose scored execution reuses a readiness-probe identity and carries observed identities from intervening compatible runs into fresh canary qualification, including their readiness and scored attempts. Different readiness bindings do not supply replay evidence. Added BenchmarkQuickRetestTest.scoredReplayOfFullQualificationProbeCannotSupplySetupProof and interveningCompatibleRetestCannotSupplyReplayedCanaryEvidence for source overlap, intervening canary and scored replay, independent and foreign-binding controls. Partial progress on 18, 37, 69 and 74. No historical grades, caps, explicit Off, cohort or publication changes. Source parent: `3ab9f03866961a6619cb0c3de636c82db9da40ea`. Exact-commit integrated regression execution remains required; no acceptance row promoted.

## Follow-up: scored and intervening execution identity conflicts

Quick Retest now rejects overlapping execution identities across all source qualification probes and scored samples, and across intervening compatible runs, rather than merely retaining a set that can silently coalesce replayed executions. A finished Standard run with internal replay also revokes its own retained setup evidence. Independent execution and separate bindings remain supported. Added BenchmarkQuickRetestTest duplicate-scored and cross-run replay controls. Partial progress on 18, 37, 69 and 74. Corrected two exact-parent Kotlin lint trailing commas in IntelligenceLatencyHistoryTest. Historical grades, explicit Off, authorization, cohort separation and release gates remain unchanged. Source parent: `0c54cd46e857a89631846f964c68914dbded0671`. Exact-commit integrated regression execution remains required; no acceptance row promoted.

## Follow-up: exported terminal dispatch qualification

The actual device-export qualification script no longer treats a terminal flag and allocated execution IDs as sufficient proof of a dispatched workload. Passing samples and verified engineering deliveries require an explicit dispatch, terminal evidence, no explicit admission denial and no disposition-only result. A zero visible-budget-failure count requires the entire measured and warmup population to have terminal dispatch evidence; observed failures remain failures. Cross-profile subject qualification uses the same guard. Added two regression methods in scripts/tests/test_benchmark_export_qualification.py covering missing/denied dispatch, explicit denial of admission, undispatched warmup and positive controls. Test fixture receipts explicitly declare their synthetic dispatch observations; no real historical grades or settings are altered. Partial progress on 25, 50, 60, 69, 76, 77 and 80; exact-commit hosted execution and live/device qualification remain required. Source parent: `2460a4b28106f62596ba2ef52adbfd097fdc1c80`. No acceptance row promoted.

## Follow-up: observed manifest binding for matched export qualification

The device-export qualification now joins the declared fixture hash and seed with a separate canonical digest of the actual ordered exported case manifest. A matching declared hash cannot conceal changed case order, validator, question definition or tool-order metadata. The same binding is required across profile pairs; conflicting completed snapshots no longer coalesce if the case definition changed. Object-key order alone does not affect the observed digest. Added three regression methods in scripts/tests/test_benchmark_export_qualification.py for changed manifests, equivalent key ordering, conflicting snapshots and cross-profile mismatch. Partial progress on 20, 50, 60, 61, 69, 77 and 78. No fixture, historical grade, authorization or release gate changed. Exact-commit integrated execution and device qualification remain required; no acceptance row promoted. Source parent: `6f04e72f47e0c62ed8e41b0ffca4a19d2b523fdc`.

## Follow-up: single-profile observed serving subject binding

The single-profile device-export qualification now uses the same observed runtime/model/route evidence predicate as the cross-profile matrix. A configured profile and matching fixture do not prove that native and assisted trials ran on the same actual subject. Require a known matching subject for the Standard pair and consistent subject across the included Diagnostic and Standard runs. Distinct completed observations for one run cannot silently change that subject. Missing subject evidence is incomplete; observed target misses retain precedence. Added three regression methods in scripts/tests/test_benchmark_export_qualification.py for changed route/model, missing route, diagnostic mismatch, conflicting completed export and differing local artifact/runtime/backend. Synthetic test receipts explicitly declare mock observed subjects; no historical evidence, grades, fixture, explicit Off or authorization changed. Partial progress on 26, 43, 50, 60, 69, 77 and 78. Exact-commit integrated tests and device/live qualification remain required; no acceptance row promoted. Source parent: `23f5b545097fddcb6b85244d040eddfc8abe6aa7`.

## Follow-up: per-case completed export reconciliation

Completed exports with the same run ID now bind a canonical projection of per-case qualification observations (semantic value and reason, workflow and validation flags, dispatch/terminal evidence, failure classification, and call receipt attribution). Equal aggregate target counts cannot conceal contradictory per-case evidence. Export-local storage references and unrelated presentation metadata remain outside this projection. Added three regression methods in scripts/tests/test_benchmark_export_qualification.py for changed semantic observations, reassigned call relevance at equal totals and unchanged evidence with different storage metadata. Partial progress on 18, 20, 50, 69, 77, 78 and 79; exact-commit execution remains required. Source parent: `146d28500581a53dbf26ef1aa78405c7ff0148ec`. No historical grades, fixtures, explicit Off, authorization, native/assisted lanes or release gate changed. No acceptance row promoted.

## Follow-up: sample-to-fixture content binding

The device-export qualifier now enforces the same sample-to-manifest content-hash identity required by the Android acceptance target producer. A matching workload, validator, declared manifest hash and aggregate grade cannot qualify an execution recorded for different fixture content; missing or malformed content identities remain unqualified. The completed-export reconciliation projection also binds each sample's fixture content hash. Added regression methods for mismatched, missing and malformed hashes and conflicting completed snapshots, with matching synthetic receipt controls. Partial progress on 18, 20, 50, 60, 69, 77 and 78; no historical grades, real fixture definitions, authorization, cohorts or release gates changed. Source parent: `e66633a49bbbccfa50bbe6373653659c004bf7b3`. Exact-commit integrated tests and device qualification remain required; no acceptance row promoted.

## Follow-up: complete matched Standard cohort coverage

The external device-export qualifier no longer allows one valid native/assisted pair to qualify other included Standard runs with no opposite-policy counterpart for their actual fixture, seed, settings and observed execution subject. The report retains the existing any-pair indicator and adds allStandardModesMatched; independent repeats within a matched cohort and independently matched additional cohorts remain eligible. Observed target failure retains precedence over incomplete matching. Added three integrated regression methods in scripts/tests/test_benchmark_export_qualification.py for unpaired/unknown cohorts, independent repeats, multiple matched cohorts and observed failure precedence. Eleven focused Python assertions exercised the candidate coverage helper with synthetic rows, not the integrated export suite. Partial progress on 18, 20, 50, 60, 69, 77 and 78. No historical grades, fixtures, explicit Off, authorization, lane separation or release gate changed. Exact-commit hosted and device qualification remain required; no acceptance row promoted. Source parent: `2135c0089d847af8510b8f2fe41f0fe41db9ece8`.

# Benchmark intelligence implementation — December 13, 2026

## Scope and source

This implements the actionable code changes from the 26-item audit of the retained
five-effort benchmark export in `tailscale-signin/GPT_Mobile_AI-improved`, on the
existing `feature/windows-native-benchmark-kit` branch and draft PR #2651.
Concurrent commits are retained through **78f7046f10d9f315688fad5f6e8eab85b81bdb86**. The implementation and
validation receipts identify the tested source bytes; the private export, original
answers, and account credentials are not included in this repository.

The implementation improves checking, experiment design, outcome reporting, and
cost evidence. Passing scoped tests or replaying retained fixtures does not establish
perfect reasoning, a new model-quality result, or an installed-device performance gain.

## Structured answer verification

`StructuredTaskVerification` binds explicit, unique question labels to the requested
JSON fields and optional schema. The labels can be arbitrary. The binding retains
the full accepted source, SHA-256 digests, and UTF-16 offsets, including correct CRLF
handling. Neither benchmark names nor expected-answer keys enter the verifier.

`BoundedTaskReasoning` checks fully consumed, bounded grammars for exact arithmetic,
cost adjustments, constant rates, percentage changes, linear equations, possession
events, partial ordering, dependency schedules, terminal-action counts, and finite
label constraints. Numbers and names are variable. Complete output-format sentences
are parsed and validated as constraints, including whole-number and requested-text
requirements. The full original question remains the bound source.

These are consequences of the accepted premises. The verifier does not establish
that an external claim is true, interpret unrestricted prose, or silently drop an
extra premise to produce an answer. Inconsistent premises, a second indefinite
object, uncertain scheduling semantics, conflicting types, unknown syntax, and
out-of-bound input remain explicitly ambiguous or unsupported. Exact arithmetic
does not silently round a nonterminating result into the requested answer.

Each field retains `CHECKED`, `UNSUPPORTED`, or `AMBIGUOUS` coverage. Output-shape
validation applies to every mapped field, even when its meaning is unsupported.
Nested or top-level duplicate JSON keys, escaped aliases, missing/extra fields,
conflicting key counts, conditional mappings, and incompatible schemas cannot
produce a verified correction. A proper name such as `true` cannot be converted to
a Boolean merely because the output schema asks for one. Oversized answers are
declined as unverified, without inventing a JSON-format defect.

Ordinary chat applies a correction only after the provider has completed an
eligible answer. It buffers the structured draft and publishes locally derived
output with application lineage. Unsupported values are retained, and the user sees
how many fields were checked. The protected receipt contains hashes, source offsets,
coverage, operations, and bounded codes; diagnostic receipts omit raw questions,
premises, field names, and expected values. Private conversation receipts remain
within the existing transient privacy path.

Cancellation, a rejected revision fence, unavailable receipt storage, and provider
filtering/refusal/blocked finishes cannot become a completed corrected answer. The
applied-correction notice follows successful publication and saving. The merged
answer-only synthesis path remains ineligible for constrained JSON requests, so it
cannot bypass structured checking.

## Separate benchmark companion

Benchmark grading first evaluates and retains the original answer. Only afterward
does the same generic verifier produce a separately versioned companion projection.
The companion reports coverage, correction count, local duration, zero provider
requests, and any separately graded projected result. It does not overwrite the
canonical answer, original outcome, individual question grades, or historical score.
Adding a diagnostic companion does not by itself split otherwise compatible raw
score cohorts.

### Replay of the supplied evidence

The replay uses two isolated stages. The verifier receives only the full prompt,
original answer, schema, and arbitrary record identity. A separate grading process
receives the retained expected answers and executes the production
`IntelligenceBenchmark.evaluateBatch` with fixture version 6. Every original
per-field grade was reproduced before projected answers were evaluated.

| Observation | Result |
|---|---:|
| Retained batches / individual answers | 30 / 240 |
| Explicit mappings accepted | 30 |
| Source-derived fields checked | 50 |
| Fields remaining semantically unverified | 190 |
| Original answers graded correct | 211 / 240 |
| Originally wrong fields corrected | 29 |
| Previously correct fields made wrong | 0 |
| Batches receiving a separate projection | 25 |
| Combined projected answers graded correct | 240 / 240 |
| Projected batches satisfying their JSON schema | 30 / 30 |
| Provider requests made for this replay | 0 |

The repaired fields comprise 13 math, 9 reading, 5 planning, and 2 logic errors.
The 240/240 figure is an offline projection over known retained fixtures, combining
checked corrections with retained original answers. It is not 240 independently
verified facts, a fresh model run, or a replacement for the original 211/240 result.
The source digest confirms the original export was unchanged.

## Explicit paired effort experiments

The comparison card now offers **Saved profile setting** and **Follow slider for
this experiment**. The first preserves a saved OFF preference. The second explicitly
accepts automatic effort selection for this campaign while leaving the saved
profile unchanged. Before enrollment, the ViewModel rechecks both the selected
profile and the saved preference shown to the user.

The accepted plan freezes the saved/effective reasoning preference, choice identity,
profile, corpus, seeds, order, and queue membership. It supports one to three paired
repeats, displaying 5, 10, or 15 full runs and their normal provider charges before
start. Every effort within a repeat uses the same corpus. Further repeats select
different available fixture rotations and rotate the starting effort. Store
checkpoints reject changes to the accepted plan. A generic subset retry cannot
replace one arm of an accepted comparison; the normal durable continuation remains
available, and a new comparison obtains fresh identities.

Results expose weighted score, strict planned-case success, original question
accuracy, original workflow-answer delivery, workflow completion, recovery,
assistance, time, and physical request counts together, with each denominator
identified. Same-factor repeated runs can pool without pooling different efforts.
Descriptive variation uses completed runs and reports its observed sample count.
Three repeats do not balance all five order positions, and related fixture forms
remain correlated; the interface discloses those limits.

Setup time and requests remain included in total cost/time. First visible text is
distinguished from provider decode speed. Requested, transmitted, and acknowledged
reasoning controls remain separate, and missing provider acknowledgement remains
unknown. Native diagnostics are not applicable to a remote provider run unless
separate device evidence exists.

## Provider-reported charge evidence

The OpenRouter response already exposed `usage.cost`, but benchmark invocation
records did not retain it. The adapter now forwards that evidence with the observed
physical attempt, generation, serving provider, model, source, and finality.
Amounts remain exact decimal strings, including sub-micro-dollar values. Parsing
and normalization are bounded; a reported zero is distinct from a missing amount.

The observer resets authority at a new physical attempt, declines missing identity,
retains source/route contradictions, and never promotes an earlier interim amount
because a later finish-only frame arrived. Cost-only final frames remain recordable.
`upstream_inference_cost` is retained as a separate component and is never added
to `usage.cost`.

The benchmark reducer deduplicates identical receipts, rejects generation replay
across attempts, and checks restored charges against available response evidence.
Complete totals require final supported evidence for every recorded physical request,
including setup, private planning/review, retries, and repair. Otherwise the result
shows a clearly labeled observed subtotal or an unknown value. Token-price estimates
remain separate; a descriptive difference is available only for complete evidence
and a valid estimate in the same currency. Invoice evidence remains unobserved.

The source semantics were checked against the official [OpenRouter usage-accounting
documentation](https://openrouter.ai/docs/cookbook/administration/usage-accounting)
and [request-cost accounting example](https://openrouter.ai/blog/tutorials/llm-cost-per-customer/).
No extra provider request, billing lookup, rate change, or invented historical cost
was introduced. The original export still lacks the new charge receipts.


## Review, output delivery, and progress repairs

The initial seven repairs are retained. Effort cohorts now include reasoning
preference and policy; new derived scores use `benchmark-score-v7`. Advisory review
receives the accepted output contract, actual operation arguments, execution
receipts, tool scope, and explicit omissions within a complete bounded packet.
An advisory `REVISE` cannot introduce a new deterministic output defect when no
native evidence gap was retained. Insufficient-evidence verdicts and actual gaps
still allow honest limitation output. A format-valid retained answer is never
promoted to factual proof.

Whole literal-copy requests skip optional planning/review while substantive work
keeps its checks. Failed intelligence batches now retain domain mismatch or JSON
parse/format reasons. Explicit order violations take precedence over secondary
schema symptoms without erasing the original strict failure after recovery.

Benchmark progress now forwards bounded, sanitized planning/checking notices to
the existing progress display. Notices are deduplicated and throttled; they do not
become answer text, first-text timing, completed work, or execution proof. The
179/180/220/221-word regression exercises the production counter and output
contract, verifies inclusive bounds, and confirms that one bounded repair retains
the original grade separately.

## Disposition of all 26 audit items

| ID | Implementation or retained capability | Qualification still required |
|---|---|---|
| B01 | Effort/preference/policy cohorts; same-factor repeat pooling. | Full Android score integration gate. |
| B02 | Scope-aware advisory review with real arguments and bounded evidence. | Fresh live-provider review behavior. |
| B03 | Deterministic rewrite guard with honest insufficient-evidence fallback. | Fresh provider answer-delivery trial. |
| B04 | Saved reasoning preview plus explicit experiment-only Follow slider. | Device UI/lifecycle confirmation. |
| B05 | Whole literal-copy short path; substantive task checks retained. | Measured latency benefit. |
| B06 | Source-derived arithmetic/rate/percentage/linear subtask checking. | Broader unseen language and live-provider trials. |
| B07 | Bounded possession/event ordering and partial-order checking. | Unrestricted reading remains outside the deterministic grammar. |
| B08 | Bounded dependency, terminal-action, and exact-count checks. | Broader planning language and real execution. |
| B09 | Existing uncertain-dispatch reconciliation and receipt-bound next actions retained. | Current-build provider and real-write qualification. |
| B10 | Existing matching-session/producer readiness gate retained. | Current-build handshake trial. |
| B11 | Original order cause retained ahead of secondary schema error. | Full runtime integration gate. |
| B12 | Per-domain and JSON failure reasons from the original evaluator. | Full export/rendering gate. |
| B13 | Inclusive word bounds and one bounded repair regression added. | Fresh warmup observation; historical failure remains. |
| B14 | Requested/transmitted/acknowledged controls kept distinct and disclosed. | Actual provider acknowledgement where available. |
| B15 | Explicit one-to-three paired repeats and observed variation. | Fresh campaigns; no single-run winner claim. |
| B16 | Distinct corpus rotations, rotated starting effort, cache disclosure. | Residual order/cache effects remain observational limits. |
| B17 | Existing exact-bound Quick retest with fresh canaries retained. | Stable-workload setup profiling; Full qualification keeps probes. |
| B18 | Ephemeral progress now reaches the benchmark UI without affecting grading/timing. | Device display and latency measurement. |
| B19 | Bounded OpenRouter response-charge capture, complete/partial coverage, and separate estimate comparison implemented. | Provider evidence availability and invoice settlement remain separate. |
| B20 | Weighted score, strict success, question accuracy, and delivery axes shown together. | Full Compose/UI gate. |
| B21 | Original, recovered, assisted, and local companion outcomes remain separate. | Fresh delivery effectiveness. |
| B22 | Versioned score, paired-experiment, and companion policies; history preserved. | Full Android snapshot gate. |
| B23 | Existing bounded timing moments, incremental history, and resource instrumentation retained. | Repeated stable-device profiling; no leak claim from peak PSS. |
| B24 | Existing separately bound real engineering/production qualification retained. | Current Android build and authorized live repository receipts. |
| B25 | Explicit unmeasured/not-applicable native evidence remains intact. | Actual CPU/GPU/NPU trials. |
| B26 | Existing installed APK/source identity binding retained. | Execute the matching built artifact on the handset. |

Source owners for retained capabilities include `BenchmarkPublicWorkflowPlan`,
`BenchmarkQuickRetest`, `BenchmarkReadinessRunner`, `BenchmarkTaskEfficiency`,
`BenchmarkBookkeeping`, `BenchmarkResourceRecorder`, `BenchmarkEngineeringPlan`,
`BenchmarkComparisonMatrix`, and `AppAuditEnvironmentCollector`. Their existing
regressions were reviewed for coverage; this report does not claim they were all
rerun locally. Their full application gates remain authoritative.

## Validation and limits

All six source-bound host scopes below passed. Their test populations overlap;
the counts must not be added into a claim of that many independent tests.

| Scope | Result |
|---|---:|
| Runtime, structured verification, publication, recovery, charge observer | 123 passed |
| Output/failure contracts, companion grading, exact word bounds, charge observer | 55 passed |
| Paired effort enrollment, usage ownership, provider-charge reducer/observer | 42 passed |
| Observability, progress, request and route receipts | 32 passed |
| Historical suite/cohort compatibility | 3 passed |
| Physical request observations and lineage compatibility | 6 passed |
| Changed Kotlin formatting | 53 files passed ktlint 1.3.1 |
| Canonical repository fast gate | Passed; 1590 script tests, 10 skipped |

The [validation receipt](evidence/benchmark-intelligence-implementation-2026-12-13-validation.json)
retains exact production/test hashes, commands, ports, test names, source checks,
replay aggregates, and limitations. The physical-request harness was updated for
the new optional charge type and an existing missing task-lineage dependency;
it uses the exact lineage value/receipt owner with an explicitly unused tool-result
shape port. It does not claim to execute tool-attachment policy.


The feature manifest retains its existing 512 KiB ceiling. Forty-one unchanged
auxiliary test-navigation references were moved into its existing exact-hash archive
to make room for the new owners. Production paths, test files, route fixtures,
validation commands, and acceptance gates were retained.

Full Android compilation, the complete application unit suite, Compose rendering,
SQLite/lifecycle integration, handset performance, live provider acceptance, and
invoice settlement are distinct checks. The local environment has no Android SDK;
host JVM ports and callback fixtures do not substitute for those checks. The PR's
hosted Android and required-verification gates must qualify the submitted revision
before a merge or release claim.

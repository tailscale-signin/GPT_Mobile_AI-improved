# Instant–PRO effective execution

Implementation requested on December 12, 2026 (America/Toronto), on draft PR #2651,
`feature/windows-native-benchmark-kit`. The initial inspected head was
`65f6f5a98e7c847a895f1412c69b4119af2dc812`; concurrent branch work is preserved.

## Problem and resulting behavior

The five-position effort control previously changed several nominal budgets without
ensuring that reasoning, source inspection, or ordinary-chat review actually differed.
An older disabled reasoning preference could win at every level. A native page reader
could disappear from the aggregate search list even though app-owned acquisition still
needed it. Focused searches could stop after the same two engines despite unusable
results. Large advertised ceilings did not describe the work actually performed.

The implementation separates permission, accepted effort, effective allowance, observed
work, and final validation. It does not invent model ability or assert that every harder
setting must produce a longer or slower answer. Sufficient evidence can finish early
at all levels. Short general and writing requests remain eligible for Deep/PRO
work; character count alone cannot silently disable their checks.

## Approved changes and implementation owners

| # | Change | Implementation |
|---|---|---|
| 1 | Immutable effective policy | `IntelligenceExecutionPolicy`, `IntelligenceTurnExecution`; stable accepted turn/profile binding, route/task identity checks and retained deadlines. |
| 2 | Permission separate from reasoning intensity | `ProfileReasoningPreference`, profile editor and accepted per-profile snapshots; Follow slider, Always on, Always off and explicit legacy provenance. |
| 3 | Route-specific controls | Dispatcher, native/remote provider adapters and control receipts; requested, serialized and acknowledged values remain distinct. |
| 4 | Explicit page-reading owner | `AppAssistedSearch.prepare(pageReaders=...)` receives authorized native readers separately from provider-visible aggregate tools; no double crawling. |
| 5 | Evidence-driven higher-effort checks | `SearchEvidenceContract` resolves page depth, gaps and corroboration needs from task and returned evidence. |
| 6 | Task-specific planning | Bounded private planning for eligible substantive work, with deliverables/checks and no new authorization. |
| 7 | Evidence-sensitive focused search | Sufficient evidence stops early; inadequate results can reach an authorized healthy engine within the accepted budget. |
| 8 | Ordinary-chat review | `IntelligenceWorkflowSession` checks a candidate against the task and bounded evidence; existing specialized owners retain Combined/research/GitHub execution. |
| 9 | Useful completion and correction | Candidate checking and bounded correction precede publication; existing deterministic final validation and output recovery remain outside the optional workflow. |
| 10 | Actual effective budgets | Original profile/chat tool allowance replaces the hidden ordinary 24-call cap; optional search/check allowances, limits and consumption are recorded separately. |
| 11 | Source depth and provenance | Acquired versus delivered source depth, publisher groups, declared original source, page failures and unresolved support gaps; publisher count does not prove independent reporting. |
| 12 | Search-service recovery | Unavailable engines do not establish adequate coverage or suppress useful permitted alternatives. |
| 13 | Answer detail independent of effort | Concise/Standard/Detailed composer setting; explicit current-turn instructions win; identity-safe persistence, duplicate, adoption, deletion and backup. |
| 14 | Optional quality routing | Measured current comparable profile recommendations in New Chat, with actual candidate details and a separate Use action; selected route stays pinned until chosen. |
| 15 | Meaningful latency | No artificial delay; actual search and invocation timing/cost, bounded optional deadlines, early completion and same-task comparison. |
| 16 | Requested/applied/consumed display | Composer reasoning permission preview, physical request control observations, actual model-check/correction progress and diagnostic receipts. |
| 17 | Accepted-turn continuity | Queued tools contain the accepted reasoning map/detail; ordinary retries restore only intelligence settings from a protected checkpoint, retaining current tool restrictions; temporary/private state stays in memory. |
| 18 | Five-level qualification | Explicit matched benchmark runs through the real queue/session path with the same selected profile, task corpus and fixed test policy; all measured private invocations are included; incomplete usage leaves total cost unknown. |

## Important semantics

An existing saved false reasoning value is preserved as legacy Off. The profile editor
explains that it disables reasoning across the range and offers Follow slider. Changing
that choice affects future accepted turns; it does not silently rewrite queued work.

A selected-model consistency check is reported as such. It is not independent review,
proof that a factual claim is true, or proof that tests or tools succeeded. Actual
execution evidence remains necessary. Existing authorized reviewer workflows keep their
own identity and evidence requirements.

Optional stages reserve their ownership before dispatch and consume the shared
accounting path. Restoring a turn does not issue a fresh optional stage allowance.
An older ordinary run without a verifiable accepted-settings snapshot cannot silently
retry with the current composer settings; it asks for a new turn. A private turn whose
in-memory snapshot was lost follows the same rule.

Ordinary reasoning recovery now qualifies the saved attempt's accepted setting before
retry admission. Changing the profile to Follow slider applies to new requests;
it does not qualify a different setting for a saved retry. The five-level comparison
also rechecks setup-inspection and prepared-audit ownership after asynchronous settings
loading before starting its queue.

Concurrent active-run controls and deferred Research/effort restoration are preserved.
Initial answer buffering keeps the existing fenced revision owner. An explicit active
control round uses its original bounded provider path without starting another optional
planning, checking or correction workflow. Detail-only settings imports retain the
destination's effort and require a matching stable conversation identity. When settings
arrive first, the length preference remains deferred by identity until that conversation
is restored. Deletion removes that deferred preference; unknown future values remain
dormant and round-trippable.

Unavailable storage, exhausted budget, unsupported protocol or incomplete checks retain
an explicit limitation and preserve the original answer path. Private advisory text is
not inserted into the visible answer as a claimed finding.

The same model and short factual prompt can still yield similar final answers at two
levels when the lower setting already has sufficient evidence. The matched benchmark
includes task outcomes, actual invocations, elapsed time, tokens/cost and control
observations so that extra work can be assessed against useful results.

## Verification scope

Production Kotlin owners are compiled with pinned dependencies and executed through
JUnit host runners. The runners disclose Android, transport, persistence, UI or fixture
boundary ports rather than treating those ports as qualified production integrations.
Receipts record source hashes, compiler/test commands and results.

The repository's unchanged full Android build admission requires 8,960 MiB verified
headroom. This environment did not qualify at initial admission. A host test pass is
therefore not a claim that an APK was built or that a physical phone passed a live
five-level quality experiment. Exact final test and CI observations are recorded in
`instant-pro-effective-execution-2026-12-12-task.json` and the adjacent evidence folder.

Delivery target is the existing draft PR. This change does not assert a published APK,
release qualification, or measured live-provider quality improvement.

## Scoped host results

| Suite | Passing JUnit tests | Tested scope |
|---|---:|---|
| Reasoning preference and provider control | 56 | Permission/provenance, dispatcher and serialized controls |
| Search and acquisition | 30 | Aggregate recovery, one native reader owner, depth, provenance and limits |
| Quality recommendations | 7 | Current comparable measured ranking and missing-evidence cases |
| Execution and continuity | 44 | Policy, bounded workflow, publication ordering, retry binding and checkpoint journal |
| Answer preferences | 9 | Length/effort separation, identity-safe lifecycle/backup and accepted control restoration |
| Five-level comparison and usage | 12 | Matched task configuration and per-physical invocation usage lanes |
| Existing benchmark observability | 30 | Recorded benchmark observation contracts |
| Existing intelligence contracts | 30 | Final output and benchmark contract behavior |
| Active-control compatibility | 22 | Original owner and request bounds through the integrated wrappers |
| Deferred preference restoration | 47 | Real portable/lifecycle owners, identity matching, newer settings, dormant future values and deletion |

These are suite executions with the declared boundaries in their receipts. Three new
full-runner/cost-composition integration tests and the complete Android application
remain for hosted Android validation; they are explicitly listed in
`evidence/instant-pro-effective-execution-2026-12-12/benchmark-validation-scope.json`.

## Final repository gates

The canonical `bash scripts/validate-local.sh fast` run completed with exit 0 on the
final integrated source. It ran 1,550 Python tests (1,541 passed and 9 skipped), checked
40 XML files and the reference icons, and reported no Android regex errors. All 98
changed Kotlin files passed formatting checks. The final source audit matched 267
recorded entries across 177 unique source files and eight runner hashes.

The canonical log includes synthetic validation fixtures; their printed APK/model
states do not qualify an Android build or physical-device execution. Full Android
and exact delivered-commit hosted CI remain separate gates.

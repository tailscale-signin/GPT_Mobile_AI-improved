# Adaptive evidence execution

## Scope

This change completes the integration work identified by the large-PR review
incident: the task exhausted its 64-call allowance while retaining only a partial
changed-file inventory and a small number of source observations. The incident's
receipts are historical observations, not a benchmark run of this implementation.

The implementation builds on the existing task planner, accepted-scope ledger,
dependency-aware runner, immutable source cache and independent reviewer. Those
components already exist on PR #2651; a second execution framework would create
different authority and recovery rules. The new work connects bounded source
waves to reasoning, uses retained search and symbol locations, queries older
durable evidence, and produces useful partial reports.

The accepted call ceiling, revision binding, live authorization, unknown-write
reconciliation, verification reserves and publication gates remain authoritative.

## Requested feature coverage

Android paths below are relative to
`app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/`. Corresponding JUnit tests
are under `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/`. Gateway paths
are relative to the repository root.

| # | Requested feature | Production implementation and integration | Verification boundary |
| --- | --- | --- | --- |
| 1 | Task compilation | `github/GitHubAdaptiveSession.kt`, `GitHubAcceptanceContract.kt` and `GitHubOperationPlanner.kt` preserve the accepted objective, semantic criteria, prerequisites and expected proof. Gateway `v14/workspace_task_plan.py` persists a revision-bound dependency plan. | A generated plan is advisory; it cannot add authority or mark a criterion complete. `GitHubAdaptiveSessionTest` and `GitHubAcceptanceContractTest` cover semantic planning. |
| 2 | Adaptive evidence scheduling | `agent/GitHubNextActionPolicy.kt` ranks proof gaps using dependent-criterion gain, observed route reliability, latency and risk. New `github/GitHubReviewWave.kt` alternates bounded source acquisition with evidence synthesis. | Priority is an estimate, not a measured probability of correctness. `GitHubPlanningPolicyTest` and the review-wave tests cover admission and ordering. |
| 3 | Bounded parallel reads | `GitHubReviewComparison.kt` emits up to two independent, schema-validated source reads pinned to the accepted revisions. `AgentRunner.kt` uses the existing `IntelligentToolBatch` dependency graph and adaptive concurrency. | Discovery and saved cursors are barriers. The complete batch must fit the remaining allowance; no write gains parallel authority. |
| 4 | Complete diff inventory and focused hunks | `GitHubReviewInventory.kt` and `GitHubComparisonCoverage.kt` track unique changed paths and exact page continuity. `GitHubReviewSourceQueue.kt` selects changed hunks and preserves base/head semantics for added, removed and renamed files. | A partial manifest cannot claim full branch coverage. Source acquisition and correctness review are separate facts. |
| 5 | Symbol, caller and test context | Existing `GitHubLocalIndex.kt`, `PhoneRepositorySourceIndex.kt`, `PhoneRepositoryGraph.kt`, `GitHubCodeContext.kt` and `GitHubTaskContextBundle.kt` provide scoped symbols and relationships. New `GitHubReviewSourceHints.kt` connects retained search/map locations and related tests to changed-source selection. | Only matching trusted repository, connection, revision and blob evidence supplies hints. Missing hints use a small header probe; the probe does not establish function coverage. |
| 6 | Multidimensional budgets | `GitHubChecklistBudget.kt` reserves verification and cleanup, admits each batch member, and cannot extend the accepted call ceiling. `GitHubContinuationBudget.kt` accounts for actual schemas, replay and final output; the runner retains the deadline and round limits. Source windows shrink with context and saved pages retain their per-view cap. | Remote calls and local saved-page operations still consume the same authorized task ceiling. Separate dispatch accounting and per-view limits do not create independently adjustable remote/local task quotas. |
| 7 | No-progress recovery | `agent/GitHubInvestigationProgress.kt` and `ReadRoundProgress` distinguish new evidence from cursor movement and repeated failures. A completed automatic source wave now invokes synthesis before the next wave. Gateway workspace guidance also uses repeated immutable-read history. | A growing receipt count is not acceptance progress. Replanning stays within the current task, policy and budget. |
| 8 | Indexed persistent evidence retrieval | Native `GitHubEvidenceBook.kt`, `GitHubVerificationCatalog.kt` and retained-source recovery expose hash-verified originals, ranked facts and exact excerpts. New Gateway `v14/workspace_evidence.py` provides bounded queries of the encrypted durable ledger and restores dependency receipts beyond the recent workspace projection. | Owner, job, accepted revision, policy and current proof requirements remain bound. A retrieval result is retained evidence, not a new execution or a completion verdict. |
| 9 | Durable exact continuation | `GitHubTaskContinuity`, `GitHubExecutionJournal`, `GitHubEvidenceBook`, `GitHubExecutionContinuation`, `ToolBatchCheckpoint`, `GitHubPinnedSavedViewStore` and `GitHubSearchFrontier` retain task and cursor identity. The source-wave marker also restores the need for synthesis after exchange compaction. | Unknown mutations require reconciliation. A changed account, revision or invented future cursor cannot resume another scope. |
| 10 | Concurrent revision handling and selective reuse | `GitHubReviewComparison.kt` detects revision movement; `GitHubEvidenceRevisionGuard.kt` checks retained identities. `GitHubRepositorySession.readBlob` and the graph stores reuse unchanged immutable blobs while changed trees, parsers and focus sets invalidate their dependent projections. | Reused bytes never make old tests or old branch status current. Dispatch and publication recheck authority and the expected head. |
| 11 | Hypothesis-driven investigation | `GitHubCiDiagnosis.kt` records evidence-backed diagnostic groups, confidence and a next observation that can weaken each hypothesis. Source-wave synthesis explicitly separates observations, hypotheses and the next criterion read. Gateway progress retains the working hypothesis and its support/refutation references. | Working hypotheses do not become confirmed root causes or acceptance evidence merely by being saved. |
| 12 | Independent correctness review | `GitHubPrimaryPatchReview.kt` and `GitHubVerifiedSession.independentPatchReview` send bounded staged before/after excerpts to a distinct configured reviewer. | Reviewer consent and profile selection remain required. Advice returns to the primary for verification and cannot grant publication or turn sampled excerpts into repository-wide review. |
| 13 | Persistent profile tool registry | `agent/UniversalToolRegistry.kt` persists encrypted, profile/authority-bound tool descriptors and exact schema costs through `GitHubRepositoryStateStore`. Freshly resolved executors still authorize every call. | Cached declarations are navigation and preparation data, never cached grants. `UniversalToolRegistryTest` covers the distinction. |
| 14 | Grounded response composition | `GitHubPartialReport.kt` and `GitHubEvidencePolicy.kt` summarize the actual pinned comparison, incomplete inventory, source scope, checks and recovery action. `GitHubFinalExplanation.kt` prioritizes findings and qualifications, excludes code fences/path inventory, and preserves inference labels. | The full operation and acceptance ledger remains saved. A partial report stays incomplete, and no-tools interpretation cannot become a receipt or alter the verdict. |
| 15 | Task-level performance evidence | Existing native/Gateway intelligence suites retain task, policy, environment, usage and acceptance identities. The new incident fixture exercises production evidence selection/recovery using a fixed 64-call scenario and reports its observed costs and coverage. | Fixture measurements are deterministic regression evidence. They do not establish live-provider precision, latency, restart reliability or general intelligence scores. |

## Source acquisition and synthesis

The planner continues an incomplete comparison with its exact issued cursor.
When a pinned source sample is available, it can inspect that sample before the
entire inventory has been retrieved. The state still records that inventory
coverage is incomplete.

Source selection prefers a compatible retained declaration/search location,
then changed hunks. Related tests participate in the same bounded selection.
Without such evidence, a short initial probe provides navigation; it is not
treated as the implementation of a function deeper in the file. Base and head
reads stay separate so deleted and renamed paths use the revision where they
actually exist.

The planner admits up to two independent source calls. Each call contains one,
two or four ranges according to the available context tier. The runner owns
actual dispatch, dependencies and concurrency. Existing range projection and
provider admission can further reduce or defer the result.

After an automatic wave, the primary must inspect the retained observations and
state the next proof gap. This boundary also applies when a restarted task has
retained receipts but compacted its exchange history. If acquisition allowance
is exhausted, the synthesis round offers no tools and uses the existing read-only
event gate before preparing a partial answer. It cannot silently spend a proof
reserve on more exploratory reads.

```mermaid
flowchart TD
    A["Pinned comparison and exact cursor"] --> B["Hints, hunks and related tests"]
    B --> C["Whole-batch budget admission"]
    C --> D["Bounded independent reads"]
    D --> E["Inspect evidence and choose proof gap"]
    E -->|"More evidence justified"| B
    E -->|"Allowance exhausted or answer ready"| F["Verify claims and publish qualified answer"]
```

Requested windows, captured source bytes, delivered model context and completed
correctness review remain distinct. Failed saved-page reads are retained for
recovery; an identical failed cursor is not automatically retried indefinitely.

## Retained Gateway evidence

The workspace's small recent-receipt projection is useful for model context but
cannot be the complete dependency ledger. A completed prerequisite must not
become pending just because unrelated actions displaced its receipt from that
projection.

The new indexed query reads retained ledger records within the same owner, job
and accepted revision. Queries use a bounded snapshot and continuation rather
than returning the entire private journal. Legacy records are backfilled within
a bounded scan. Completion still revalidates the applicable current check,
source, policy and receipt identity; a matching old identifier alone is not proof.

Hypothesis state is working memory. Support and refutation refer to exact retained
receipts. The state is available in the existing workspace/model projection so
the next observation can test it after a restart. Repeated immutable reads can
produce a deterministic recommendation to reuse evidence or change the next
observation. Neither mechanism changes mutation or completion authority.

## Partial report behavior

A bounded or interrupted review reports the accepted base/head and how many
observed changed files have source observations. If the inventory is incomplete,
the denominator is explicitly described as an observed subset. The summary
shows a few pending source paths and the recorded validation scope, then the
concrete recovery action. Formatter failures retain their specific recovery
reason. The operation inventory and full acceptance ledger remain in the saved
report rather than being repeated as the main answer.

The optional final explanation receives whole, qualified statements from the
frozen rendered report. It omits fenced source code, table scaffolding and path
rows; findings and qualifications survive a long inventory. An explanation
citing an interpretation must retain the `Interpretation:` label. A cited
recommendation must retain `Recommendation (inference):`. Identifier, outcome,
source-reference and completion guards still apply.

## Validation and publication

Targeted tests cover production source selection, stale identities, cursor
failures, context-scaled batch admission, synthesis after restore, no-tools
synthesis, final-explanation grounding, partial coverage and retained Gateway
dependencies. The companion task checkpoint records exact runs and outstanding
hosted checks; this architecture document is not execution evidence.

Canonical validation remains `bash scripts/validate-local.sh fast`, the Gateway
suite and the applicable Android JVM/lint/build checks. The production Android
memory gate must not be reduced to make a local build fit. A host-only compiler
harness qualifies only the exact production declarations and explicit dependency
ports it records, not the whole Android application.

Publication follows the current PR and main checks at their exact commits,
followed by the existing signed Android and validated Windows release pipeline.
Concurrent commits are integrated without force-pushing. Live performance and
device/provider qualification remain separate from passing these regression tests.

# Thirty-item diagnostic intelligence implementation

Implementation checkpoint for PR #2651, `feature/windows-native-benchmark-kit`, dated December 5, 2026.

All thirty accepted recommendations are mapped to production behavior and named regression coverage. The branch already contained several requested mechanisms; those are retained and exercised alongside the new fixes. The complete machine-readable source/test mapping is [the task ledger](intelligence-audit-30-2026-12-05-task.json).

This checkpoint records the implementation, the corrections following two complete hosted unit runs, and the integration of concurrent diagnostic-memory and word-timing changes. The initial candidate was pushed and verified as a draft PR before being made ready for current-head qualification. Hosted checks qualify the exact pushed revision; merge and signed publication must then qualify the exact merged main revision. Their final status belongs to the PR, workflow runs and release provenance, rather than a self-referential claim in this source commit.

## Implementation map

| Item | Priority | Requested behavior | Implementation |
| --- | --- | --- | --- |
| 1 | P0 | [Automatically resize retained evidence pages](#item-1) | Production fix or upgrade |
| 2 | P0 | [Keep continuation state compact and stable across retries](#item-2) | Existing behavior retained |
| 3 | P0 | [Reserve capacity for both tool results and the requested answer](#item-3) | Production fix or upgrade |
| 4 | P1 | [Calibrate token estimates and verify the capacity envelope](#item-4) | Production fix or upgrade |
| 5 | P1 | [Load instructions and tool schemas for the current phase](#item-5) | Existing behavior retained |
| 6 | P1 | [Continue long analyses at verified section boundaries](#item-6) | Production fix or upgrade |
| 7 | P0 | [Make recovery one executable decision shared by planner and UI](#item-7) | Production fix or upgrade |
| 8 | P1 | [Reconcile task ownership, pending prompts, and resumes atomically](#item-8) | Existing behavior retained |
| 9 | P0 | [Commit pagination results and their next action together](#item-9) | Existing behavior retained |
| 10 | P0 | [Distinguish cursor validity from observation freshness](#item-10) | Existing behavior retained |
| 11 | P0 | [Separate remote pagination from local result delivery](#item-11) | Production fix or upgrade |
| 12 | P1 | [Reuse the versioned per-profile tool registry](#item-12) | Existing behavior retained |
| 13 | P1 | [Compile requests into executable work units and proof routes](#item-13) | Existing behavior retained |
| 14 | P1 | [Resolve resource prerequisites before scheduling dependent checks](#item-14) | Existing behavior retained |
| 15 | P1 | [Separate conformance fixtures from exhaustive repository inventory](#item-15) | Existing behavior retained |
| 16 | P1 | [Make retrieval selective and rate-aware](#item-16) | Existing behavior retained |
| 17 | P0 | [Measure useful progress and schedule work fairly](#item-17) | Production fix or upgrade |
| 18 | P1 | [Review changed behavior using diffs and symbols](#item-18) | Production fix or upgrade |
| 19 | P1 | [Build a task-focused repository graph on demand](#item-19) | Production fix or upgrade |
| 20 | P1 | [Keep app, branch, review, and tested revisions distinct](#item-20) | Existing behavior retained |
| 21 | P2 | [Use bounded specialist workers with an independent verifier](#item-21) | Production fix or upgrade |
| 22 | P2 | [Learn version-bound recovery playbooks from verified outcomes](#item-22) | Production fix or upgrade |
| 23 | P1 | [Normalize evidence and status contracts](#item-23) | Production fix or upgrade |
| 24 | P1 | [Qualify Gateway routes per profile and show actual ownership](#item-24) | Production fix or upgrade |
| 25 | P1 | [Export every critical criterion and continuation without monolithic payload loss](#item-25) | Production fix or upgrade |
| 26 | P1 | [Reduce export hydration, decryption, and allocation work](#item-26) | Production fix or upgrade |
| 27 | P1 | [Carry causal identity and output origin through every stage](#item-27) | Production fix or upgrade |
| 28 | P1 | [Render stable report blocks incrementally](#item-28) | Existing behavior retained |
| 29 | P0 | [Repair microphone capture recovery independently of speech inference](#item-29) | Production fix or upgrade |
| 30 | P0 | [Turn these exact failure chains into regression gates](#item-30) | Production fix or upgrade |

## Behavior and evidence

<a id="item-1"></a>
### 1. Automatically resize retained evidence pages

Measure complete call/result replay and use only issued, source-bound smaller page recipes. Persist native ranges and original body identities across restart; consume an admitted child before planning another size. If a resized saved view expires, restore the exact pinned source once and read its recovered cursor once.

Primary production paths: [GitHubReplayRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubReplayRecovery.kt), [GitHubSavedPageRange.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedPageRange.kt), [GitHubResultViews.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt).

Behavior coverage: [GitHubSavedPageResizeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedPageResizeTest.kt), [AgentRunnerSavedPageResizeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerSavedPageResizeTest.kt).

Qualification boundary: Only native-issued local child cursors within the current allowance are selected. Legacy compacted receipts lacking range/body identity remain blocked. Context/output/32-attempt/mutation fences are unchanged; a truly irreducible page can still block.

<a id="item-2"></a>
### 2. Keep continuation state compact and stable across retries

Rebuild continuation from durable task, accepted scope, current evidence and pending protocol. Elide only exact repeated acceptance text, retain original identities and finite allowances, and reuse unchanged replay measurements rather than appending old failure prose.

Primary production paths: [GitHubExecutionContinuation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt), [GitHubContinuationBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubContinuationBudget.kt), [GitHubContinuationMemory.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubContinuationMemory.kt).

Behavior coverage: [GitHubExecutionContinuationFindingTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuationFindingTest.kt), [ToolReplayPreparationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolReplayPreparationTest.kt).

Qualification boundary: Accepted request and irreducible protocol remain verbatim; optional projection is bounded. No context ceiling expansion.

<a id="item-3"></a>
### 3. Reserve capacity for both tool results and the requested answer

ChatRepositoryImpl carries the complete current ContextPlan result reserve through RequestConstraints and all four remote adapter configuration paths. Tool-capable review/research roles retain this budget independently of Gateway job ownership. The final serializer evaluates actual tool contracts, explicit tool closure, protected native prompt-tool provenance and private saved-page reading scope. The same future-result amount reaches output-cap selection, final serialized PromptBudgetReceipt and RequestAdmission; prior replay is already included once in prompt tokens. The final prompt + estimate uncertainty + future result + useful output must fit before an attempt or inclusion receipt is produced. Synthesis, closed tools and private saved-page reading release future headroom. Schema annotation compaction precedes cutting below the useful output minimum. Existing native LiteRT planning and dispatch already reserve its remaining bounded evidence pool and are unchanged. Existing replay/page shrinking and source-issued cursor recovery handle results larger than an available delivery page. Protected prompt-tool availability also supplies the useful-answer floor through the same eligibility decision as future-result reservation; explicit tool closure, disabled tools, advisory scopes and private saved-page reading cannot inherit either capability.

Primary production paths: [ToolResultReservation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ToolResultReservation.kt), [ContextBudgetService.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt), [PreparedContextBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/PreparedContextBudget.kt).

Behavior coverage: [ToolResultReservationPreparationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/ToolResultReservationPreparationTest.kt), [ToolResultReservationDispatchTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/ToolResultReservationDispatchTest.kt), [ProviderAdaptersTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderAdaptersTest.kt).

Qualification boundary: Full Android compilation and actual ModelRequestPreparation/ProviderAdapters wrapper tests require parent CI because the host full-build headroom gate is UNKNOWN; it was not bypassed. Portable compilation uses complete production budget/serializer algorithms and exact serving-token declaration slices; only the SHA256 owner and unrelated route owner are adapted. It is not a live provider or native device run. The new ordinary boundary test validates serialization/inclusion of the next bounded result and attempt counts, not semantic comprehension by a live model. Unknown route capacity retains its existing unverified/declared treatment; the reserve does not manufacture a verified capacity or tokenizer measurement. Finite useful-output and replay/page/attempt limits remain enforced; an irreducible input/result may still be blocked explicitly.

<a id="item-4"></a>
### 4. Calibrate token estimates and verify the capacity envelope

Observed final usage calibrates matching runtime/route/model/template/serializer/request shapes. Six independent requests precede a maximum 25% reduction; at least 25% safety remains. Underestimates raise admission immediately. Bounded, expiring, process-local observations never change capacity ceilings or become measured usage. One frozen estimator serves output planning and final serialization; exact serving tokenizer takes precedence. Mixed/retried/saved/follower/partial observations cannot train.

Primary production paths: [ProviderTokenCalibration.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ProviderTokenCalibration.kt), [RequestAdmission.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestAdmission.kt), [PromptBudgetReceipt.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/PromptBudgetReceipt.kt).

Behavior coverage: [ProviderTokenCalibrationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ProviderTokenCalibrationTest.kt), [CalibratedModelOutputPreparationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/CalibratedModelOutputPreparationTest.kt), [InvocationTokenCalibrationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationTokenCalibrationTest.kt).

Qualification boundary: Empirical estimate, not tokenizer proof. Unknown shapes, cold starts, expiry, ambiguous usage and multimodal requests retain the raw fallback. No live-provider savings claim.

<a id="item-5"></a>
### 5. Load instructions and tool schemas for the current phase

Retain invariant authorization and protocol while projecting phase-specific instructions and the next operation schema. ProgressiveToolCatalog preserves the selected action/contract handoff across retries and invalidates it when authority or schema changes.

Primary production paths: [ChatRepositoryImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt), [GitHubExecutionContinuation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt), [GitHubSamplingPolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSamplingPolicy.kt).

Behavior coverage: [GitHubExecutionContinuationFindingTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuationFindingTest.kt), [PromptBudgetReceiptTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/PromptBudgetReceiptTest.kt).

Qualification boundary: Current execution/resume contracts remove only exact duplicated acceptance text; text-only review/synthesis and selected operation schemas are projected separately. Global scope, authority and pending protocol remain mandatory.

<a id="item-6"></a>
### 6. Continue long analyses at verified section boundaries

Persist extraction batches and output continuation checkpoints. Revalidate and publish completed evidence-qualified claim batches when a later batch fails, deduplicate findings and keep unchecked drafts private. The whole task stays incomplete until the remaining acceptance criteria pass.

Primary production paths: [GitHubOutputContinuationSession.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubOutputContinuationSession.kt), [LongResponseContinuationContext.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/LongResponseContinuationContext.kt), [ChatRepositoryImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt).

Behavior coverage: [GitHubOutputContinuationSessionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubOutputContinuationSessionTest.kt), [GitHubVerifiedSessionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSessionTest.kt), [GitHubEvidencePolicyTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidencePolicyTest.kt).

Qualification boundary: Finite output continuation and schema repair attempt limits remain enforced. Existing durable per-requirement extraction windows supply section identity/next-batch cursor; no raw unfinished draft is published. Whole-task acceptance stays incomplete after a later verification failure.

<a id="item-7"></a>
### 7. Make recovery one executable decision shared by planner and UI

Use one typed recovery decision for current action, owner, precondition, fallback and visible controls. Historical failures/actions remain recorded separately and cannot override current execution, replay or resume permission. Current ledger failures remain primary over older approval presentation; approvals still block continuation and verifier admission. An expired task requests a new time window without granting one. Typed cooldown, uncertain writes, changed authority and verified completion retain their precedence. Interrupted extraction retains its exact inspection action; a named verification stage alone grants no verifier or replay permission.

Primary production paths: [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt), [GitHubExecutionLedger.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLedger.kt).

Behavior coverage: [GitHubRecoveryProjectionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRecoveryProjectionTest.kt).

Qualification boundary: Historical actions retain recorded_recovery_action/recorded_recovery and original_failure. user_action_required distinguishes an explicit review click from user_input_required; neither grants replay or renews authorization.

<a id="item-8"></a>
### 8. Reconcile task ownership, pending prompts, and resumes atomically

Retain stable task identity and transactional pending-prompt ownership. Consumed queue rows fence duplicate resume callbacks across recreation; changed accepted context, typed recovery or late worker ownership cannot silently replace the original continuation.

Primary production paths: [PendingPromptDao.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/PendingPromptDao.kt), [TaskRecoveryAction.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskRecoveryAction.kt), [GitHubNativeContinuation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubNativeContinuation.kt).

Behavior coverage: [PendingPromptContinuationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/queue/PendingPromptContinuationTest.kt), [GitHubCiWatchContinuationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCiWatchContinuationTest.kt).

Qualification boundary: Consumed queue rows are intentional durable idempotency fences. No queue deletion or lease renewal was added.

<a id="item-9"></a>
### 9. Commit pagination results and their next action together

Apply successful page receipts and their successor obligations to the durable traversal. Retire only exact satisfied gaps, reject stale/backward obligations and resume the unread tail after interruption. A reused page does not create new progress.

Primary production paths: [GitHubTestChecklist.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt), [GitHubSavedReadProgress.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedReadProgress.kt).

Behavior coverage: [GitHubChecklistPaginationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChecklistPaginationTest.kt), [GitHubCommitPaginationRecoveryTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCommitPaginationRecoveryTest.kt).

Qualification boundary: Receipt-chain progress retains gaps and only exact later successful transitions retire an obligation; the old archive does not prove these current fixes absent.

<a id="item-10"></a>
### 10. Distinguish cursor validity from observation freshness

Keep pinned source identity separate from mutable observation freshness. Local saved-view expiry triggers scoped source recovery without changing the immutable revision; live observations still require their appropriate refresh and reconciliation.

Primary production paths: [GitHubReadFreshness.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshness.kt), [GitHubTestChecklist.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt), [GitHubResultViews.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt).

Behavior coverage: [GitHubReadFreshnessTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshnessTest.kt), [GitHubObservationFreshnessTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubObservationFreshnessTest.kt), [GitHubSavedPageResizeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedPageResizeTest.kt).

Qualification boundary: Local TTL refresh remains distinct from remote observation freshness; pinned source hash is unchanged by child reads. Expired mutable observations still need scoped re-observation.

<a id="item-11"></a>
### 11. Separate remote pagination from local result delivery

Keep remote traversal, native source capture, provider delivery and analysis coverage distinct. Delivered child intervals can satisfy contiguous source-range obligations without claiming that the original oversized body or call digest was delivered.

Primary production paths: [GitHubReplayRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubReplayRecovery.kt), [GitHubSavedReadProgress.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedReadProgress.kt), [GitHubResultViews.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt).

Behavior coverage: [GitHubSavedPageResizeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedPageResizeTest.kt), [ToolReplayPreparationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolReplayPreparationTest.kt).

Qualification boundary: Native capture, exact provider delivery, contiguous immutable range coverage and remote traversal remain distinct. Covering children do not insert original call ID/body digest into the provider-delivered ledger.

<a id="item-12"></a>
### 12. Reuse the versioned per-profile tool registry

AgentToolResolver -> ProfileToolIntelligence.reconcile validates live profile/source/authority keys. Persistent schemas survive restart; unchanged provider versions avoid listings. ProgressiveToolCatalog retains the exact action/contract until matching real dispatch; unrelated or shared results cannot consume it.

Primary production paths: [ProfileToolRegistry.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ProfileToolRegistry.kt), [ProfileToolInventoryStorage.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ProfileToolInventoryStorage.kt), [ProfileToolIntelligence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ProfileToolIntelligence.kt).

Behavior coverage: [ProfileToolRegistryTest.kt](../../app/src/androidTest/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ProfileToolRegistryTest.kt), [GitHubDiscoveryHandoffTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubDiscoveryHandoffTest.kt), [ProfileInventoryDiscoveryTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ProfileInventoryDiscoveryTest.kt).

Qualification boundary: SQLite/encryption tests require Android instrumentation; no device was used. Schema availability does not grant invocation permission.

<a id="item-13"></a>
### 13. Compile requests into executable work units and proof routes

Accepted wording compiles into stable criterion IDs, source spans, producer/predicate routes and dependencies. Matching acceptance evaluators and next-action selection use those units; retained evidence includes passed prerequisites of actionable criteria.

Primary production paths: [GitHubAcceptanceContract.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceContract.kt), [GitHubAcceptanceWork.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWork.kt), [GitHubCriterionAcceptance.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionAcceptance.kt).

Behavior coverage: [GitHubAcceptanceContractTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceContractTest.kt), [GitHubAcceptanceWorkTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWorkTest.kt).

Qualification boundary: Unknown/ambiguous/conditional clauses intentionally retain REQUEST_SPECIFIC/NEEDS_INTERPRETATION. This is not universal natural-language proof compilation and cannot broaden accepted authority.

<a id="item-14"></a>
### 14. Resolve resource prerequisites before scheduling dependent checks

Typed selected-workspace prerequisites feed PR/issue/run/job/log reads. Exact-revision dependency pages outrank broad history while unrelated executable reads remain possible. Discovery cannot prove resource existence or execution.

Primary production paths: [GitHubSelfTestPrerequisites.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestPrerequisites.kt), [GitHubSelfTestReads.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestReads.kt), [GitHubTestChecklist.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt).

Behavior coverage: [GitHubSelfTestPrerequisitesTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestPrerequisitesTest.kt), [GitHubSelfTestReadsTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestReadsTest.kt), [GitHubChecklistPaginationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChecklistPaginationTest.kt).

Qualification boundary: Absent prerequisites remain concrete blocked/not-observed states; no workflow run or fixture is fabricated.

<a id="item-15"></a>
### 15. Separate conformance fixtures from exhaustive repository inventory

New conformance contracts default to bounded pagination/read-only scope; explicit exhaustive intent and accepted historical contracts survive. READ_ONLY/FIXTURE/MUTATION/PROTECTED_RESOURCE selection never grants authority. Owned fixture lifecycle receipts govern cleanup and exclusions.

Primary production paths: [GitHubIntegrationTestMode.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationTestMode.kt), [GitHubChecklistScope.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChecklistScope.kt), [GitHubPaginationConformance.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPaginationConformance.kt).

Behavior coverage: [GitHubBoundedConformanceTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundedConformanceTest.kt), [GitHubFixtureTestModeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFixtureTestModeTest.kt), [GitHubFixtureCleanupScopeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFixtureCleanupScopeTest.kt).

Qualification boundary: Read-only tests cannot pass mutation/protected capabilities. No live fixture mutation was performed.

<a id="item-16"></a>
### 16. Make retrieval selective and rate-aware

Scheduler bounds two concurrent requests,64 queued,64 joiners and priority bypasses; immutable calls share results, per-resource primary limits differ from account-wide secondary cooldown. Conditional reads and intent/payload-specific page sizes are wired. Inventory checkpoints retain50/100 page sizes and completed prefix pages.

Primary production paths: [GitHubRequestScheduler.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRequestScheduler.kt), [GitHubResponseCache.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubResponseCache.kt), [GitHubReadFreshness.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshness.kt).

Behavior coverage: [GitHubSchedulerAndPaginationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSchedulerAndPaginationTest.kt), [GitHubReadFreshnessTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshnessTest.kt), [GitHubReviewInventoryTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewInventoryTest.kt).

Qualification boundary: Sizing is task/operation-based, not an online statistical optimizer; changing per_page mid-chain would invalidate coverage. No live network performance benchmark ran.

<a id="item-17"></a>
### 17. Measure useful progress and schedule work fairly

Credit changed successful task-relevant evidence, newly delivered ranges, resolved dependencies and accepted sections. Consume useful local delivery before retrying capacity, retain fair ready-work selection and preserve the original finite task/call budget.

Primary production paths: [GitHubReplayRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubReplayRecovery.kt), [GitHubExecutionContinuation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt), [GitHubVerifiedSession.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt).

Behavior coverage: [GitHubSavedPageResizeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedPageResizeTest.kt), [GitHubAuditContinuationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAuditContinuationTest.kt), [GitHubProgressContinuationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressContinuationTest.kt).

Qualification boundary: A fitting admitted child is consumed before another size is planned at the same offset. Existing useful-progress scoring stays tied to changed successful task-relevant operations; no tool budget replenishment.

<a id="item-18"></a>
### 18. Review changed behavior using diffs and symbols

Existing source waves pair pinned before/after hunks with retained declaration locations, known blob identity and related tests. Added deferred ranking for generated/vendored inventories unless explicitly named. Header fallback remains48 lines and cannot retire a later-located incident function.

Primary production paths: [GitHubReviewSourceHints.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewSourceHints.kt), [GitHubReviewSourceQueue.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewSourceQueue.kt), [GitHubReviewComparison.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt).

Behavior coverage: [GitHubReviewSourceHintsTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewSourceHintsTest.kt), [GitHubReviewWaveSessionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewWaveSessionTest.kt).

Qualification boundary: Bounded lexical/diff windows are not complete language-semantic whole-function proof. All changed files stay discoverable; wave completion is not exhaustive review.

<a id="item-19"></a>
### 19. Build a task-focused repository graph on demand

Task filenames/stack paths/pinned PR paths precede general indexing; companions follow. Generated inventory deferral added and priority VERSION bumped6->7 to invalidate old frontier ordering. Immutable shards and blobs survive unaffected head changes.

Primary production paths: [RepositorySourcePriority.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/RepositorySourcePriority.kt), [GitHubRepositorySession.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositorySession.kt), [PhoneRepositoryGraphRepository.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryGraphRepository.kt).

Behavior coverage: [RepositorySourcePriorityTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/RepositorySourcePriorityTest.kt), [PhoneRepositoryPriorityPreparationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryPriorityPreparationTest.kt).

Qualification boundary: Tree membership and parsed source coverage remain separate. Graph is bounded lexical evidence; no universal full-repository indexing was forced.

<a id="item-20"></a>
### 20. Keep app, branch, review, and tested revisions distinct

Receipts distinguish process/app source from selected source and executed test revisions. Interaction review compares installed build/prior PR head only within verified source repository; prior claims stay at old SHA and affected callers are reread at new head.

Primary production paths: [GitHubRuntimeIdentity.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRuntimeIdentity.kt), [GitHubEvidenceBook.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt), [GitHubIntegrationRunContext.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationRunContext.kt).

Behavior coverage: [GitHubInteractionAuditTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubInteractionAuditTest.kt), [GitHubReviewBaselineTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewBaselineTest.kt), [GitHubSchedulerAndPaginationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSchedulerAndPaginationTest.kt).

Qualification boundary: Dependency coverage remains bounded and explicitly unverified for completeness. Device metadata does not prove device execution; missing app source stays unavailable.

<a id="item-21"></a>
### 21. Use bounded specialist workers with an independent verifier

ChatRepositoryImpl installs the actual final-publication callback only when the accepted delegation policy and actual resolved delegate_to_model tool permit it; existing maximum-intelligence team consent and distinct canonical reviewer admission still apply. GitHubSpecialistEvidence selects at most6 exact current trusted receipt observations,500 UTF-8 bytes each, bound to repository/head/epoch/result digest/full accepted-task digest; no conversation history or new source reads are sent. GitHubSpecialistWork schedules disjoint incident/source packages (one approved worker profile) and a separate independently configured verifier after workers settle. Exact source IDs, revision, quote, schema and verdict coverage are validated before advisory synthesis. ResearchRunLedger atomically reserves normal model_invocations/research_operations/worker_calls dimensions for the whole bundle. Later normal delegation and process-restored ledgers consume the same allowance. One shared WorkerRequestBudget bounds physical HTTP requests and runtime; composing PhysicalAttemptBoundary permits one physical generation per package, including native/template repairs, while preserving inherited authority and limits. Current run pause/primary-only/research-stop, source/task revision and team permissions are rechecked before reuse, work and each physical dispatch. Optional helper rejection preserves the primary receipt report. One protected append-only task claim with run ownership fencing prevents restart/retry multiplication. Reusable advice requires exact current case and team consent; unknown outcomes are not retried. Worst-case JSON escaping and UTF-8 verifier envelopes are preflighted before workers or durable task claim; optional final advice cannot displace mandatory source evidence or criteria. GitHubVerifiedSession only inserts advisory packets into the existing exact-receipt claim extractor. The existing evidence policy remains the publication/completion authority; diagnostics explicitly keep execution_authority=false and completion_verified=false.

Primary production paths: [ResearchRunLedger.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ResearchRunLedger.kt), [DelegatedRequestPrompt.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegatedRequestPrompt.kt), [PhysicalAttemptBoundary.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/PhysicalAttemptBoundary.kt).

Behavior coverage: [GitHubSpecialistWorkTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistWorkTest.kt), [GitHubSpecialistAdmissionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistAdmissionTest.kt), [GitHubSpecialistEvidenceTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidenceTest.kt).

Qualification boundary: Baseline comparison is deterministic protocol-fixture coverage:2 supported evidence domains versus1,0 additional source fetches or duplicated worker sources. It does not measure live model quality or latency. Specialists use the already approved worker and distinct reviewer profiles; they do not broaden consent, execute tools or acquire mutation authority. If prerequisites, authority or finite budgets are unavailable, primary receipt verification continues without optional specialist advice. Full local Android guard remains blocked on UNKNOWN verified8960MiB headroom and was not bypassed.

<a id="item-22"></a>
### 22. Learn version-bound recovery playbooks from verified outcomes

128 bounded encrypted cases per approved repository/profile/chat scope; seven-day expiry; route/provider credential policy, repository identity/read permission, API/app/schema/source-shape compatibility. Live native captures remain CAPTURED until exact call/source/scope/cursor/body provider delivery. Failed alternatives remain distinct. Historical advice only reorders currently issued/schema-valid candidates; pending source restoration/reconciliation and finite budgets retain priority. Optional history unavailable/disabled/private mode takes cold deterministic ordering.

Primary production paths: [AgentRunner.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt), [GitHubReplayRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubReplayRecovery.kt), [GitHubSavedPageRecoveryMemory.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedPageRecoveryMemory.kt).

Behavior coverage: [GitHubSavedPageResizeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedPageResizeTest.kt), [GitHubReviewInventoryTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewInventoryTest.kt), [GitHubEngineeringMemoryTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemoryTest.kt).

Qualification boundary: Learning is bounded to issued saved-page sizing and pinned PR inventory deadline recovery; no mutation replay authority is learned. Cross-run reuse is within the existing approved repository/profile/chat memory scope, respects session-only and cloud-sharing/private choices, and uses the configured provider route identity. Missing legacy fields, expired/future observations or incompatible context take deterministic fallback. No live-provider speed or token-saving claim.

<a id="item-23"></a>
### 23. Normalize evidence and status contracts

Canonical COMPLETE/TRUNCATED/UNAVAILABLE drives patch flags/bytes/reasons for compare,PR context,commit detail and UI. Fixes nullable-builder Elvis path producing unavailable reason for present patch. Missing/null/nonstring is unavailable; budget-limited present string truncated; empty valid patch complete. UTF8 prefix preserved.

Primary production paths: [GitHubPatchEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPatchEvidence.kt), [GitHubRepositorySession.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositorySession.kt), [GitHubWorkspaceClient.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt).

Behavior coverage: [GitHubPatchEvidenceTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPatchEvidenceTest.kt), [GitHubCommitDetailTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCommitDetailTest.kt), [GitHubPersistentEvidenceTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPersistentEvidenceTest.kt).

Qualification boundary: Compatibility booleans retained. Patch availability cannot establish task completion; API conformance/source review/executed tests remain separate.

<a id="item-24"></a>
### 24. Qualify Gateway routes per profile and show actual ownership

Existing capability/profile negotiation preserves route policy. A visible route label distinguishes unsupported direct-client routing from outage; Gateway authorship requires accepted job identity plus observed dispatch. Unconfirmed submissions keep reconciliation semantics.

Primary production paths: [GatewayRouteDecision.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayRouteDecision.kt), [ResponseAuthorship.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/entity/ResponseAuthorship.kt), [GatewayChatSubmission.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayChatSubmission.kt).

Behavior coverage: [GatewayRouteDecisionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayRouteDecisionTest.kt), [ResponseAuthorshipTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/database/entity/ResponseAuthorshipTest.kt), [GatewayChatSubmissionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayChatSubmissionTest.kt).

Qualification boundary: No unsupported profile adapter is invented; current explicitly supported Gateway policy remains authoritative. No live Gateway dispatch performed.

<a id="item-25"></a>
### 25. Export every critical criterion and continuation without monolithic payload loss

Authenticated compact criteria, full receipt/dependency digest pages, and typed recovery manifests and allowlisted diagnostic-root fallback precede parent records. All children bind parent row/id/source SHA. Inline index limits retain one generic source-root continuation. Workspaces > Evidence exposes an authorized, credential-redacted 4096-character paged reader; source replacement, conversation revocation, forged pointers, and changed redaction policy reject continued reads. Raw history/checkpoint omission remains explicit; no execution grant is created.

Primary production paths: [WorkspaceDiagnosticCriteria.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceDiagnosticCriteria.kt), [WorkspaceDiagnosticReferences.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceDiagnosticReferences.kt), [DiagnosticContinuationRequest.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/DiagnosticContinuationRequest.kt).

Behavior coverage: [ProtectedDiagnosticProjectionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/ProtectedDiagnosticProjectionTest.kt), [DiagnosticContinuationRequestTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/DiagnosticContinuationRequestTest.kt), [DiagnosticDatabaseSourceTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSourceTest.kt).

Qualification boundary: Root/overflow continuation requires the exact still-retained authorized local source and exposes only diagnostic criterion/reference/readiness and permitted recovery fields; unrelated history/drafts remain excluded. The archive is not a standalone execution checkpoint. Global protected source cap remains 1500000 bytes; criterion pages 256 KiB/16 pages, inline reference storage 256 KiB, at most 1024 criterion manifests and 256 recovery manifests plus one generic root fallback. Room/Compose integration awaits required Android CI.

<a id="item-26"></a>
### 26. Reduce export hydration, decryption, and allocation work

One export invocation owns one frozen redactor/cache, capped at 512 KiB (128 KiB reduced-memory) and 16 entries. Current row/chat identity, policy limit, plaintext hash and every encrypted chunk revision bind reuse; authority/revisions are rechecked on hits and misses. Projection still spends each current row budget. Cache retains only encoded content-redacted output and fixed-vocabulary/hash indices, and clears on completion/pressure/revocation.

Primary production paths: [WorkspaceDiagnosticReuse.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceDiagnosticReuse.kt), [WorkspaceDiagnosticPayload.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceDiagnosticPayload.kt), [WorkspaceRepository.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceRepository.kt).

Behavior coverage: [WorkspaceDiagnosticReuseTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceDiagnosticReuseTest.kt), [DiagnosticDatabaseSourceTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSourceTest.kt).

Qualification boundary: Measured host tests prove avoided repeated decryption and refusal controls, not an end-to-end Android speedup or 50% workspace-stage reduction. Continuation review is manual on-demand reading, outside export hydration reuse.

<a id="item-27"></a>
### 27. Carry causal identity and output origin through every stage

Actual copy/export paths attach source-checked selected revision/run/fence/route and part origin/invocation metadata; retained model identity stays retained, application reports stay application output, mixed/unknown lineage stays explicit. Exact output bytes are fingerprinted. Clipboard body remains exact, metadata is in ClipDescription. Historical exports never borrow current ownership. Exports append attribution only when it matches the selected answer. Legacy or mismatched answers retain their exact selected text; clipboard diagnostics still record unknown state, and verified model/application/retained/Gateway provenance remains attached.

Primary production paths: [AssistantOutputProvenance.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/AssistantOutputProvenance.kt), [ChatScreen.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatScreen.kt), [ChatViewModel.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatViewModel.kt).

Behavior coverage: [AssistantOutputProvenanceTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/AssistantOutputProvenanceTest.kt), [ChatViewModelStartupTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatViewModelStartupTest.kt).

Qualification boundary: No new provider invocation or latency is inferred by report rendering/copy/export; existing per-stage monotonic tracing remains separately scoped. Full Android clipboard/Compose/ViewModel compilation awaits CI.

<a id="item-28"></a>
### 28. Render stable report blocks incrementally

Base f9e3dd5e already routes long reports above 4096 characters through 2048-character visual pages, off-main conflated preparation, stable selected-revision/owner identities and an eight-page LRU, while durable storage pages remain independent. Exact existing tests retain a 5892-character report across at least three visual pages without losing text.

Primary production paths: [AssistantResponsePresentation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/AssistantResponsePresentation.kt), [BoundedAssistantDocument.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/BoundedAssistantDocument.kt), [AssistantChronologicalContent.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/AssistantChronologicalContent.kt).

Behavior coverage: [AssistantResponsePresentationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/AssistantResponsePresentationTest.kt), [BoundedAssistantDocumentTransitionTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/BoundedAssistantDocumentTransitionTest.kt).

Qualification boundary: No redundant renderer rewrite. Release-like frame timing, physical display refresh-rate measurements and device scrolling/resizing remain pending hardware qualification.

<a id="item-29"></a>
### 29. Repair microphone capture recovery independently of speech inference

Listening/UI/cue readiness occurs after first nonempty admitted PCM. Exhausted existing bounded route grace cannot trigger identical recorder recreation. Capture-only failure retains a healthy initialized reusable recognizer after confirmed capture release; any later decoder callback/accept/finish/native fault independently prevents reuse, even if capture failure won error priority. Existing route ownership, privacySensitive request, stop/restart and native retirement fences remain intact. Communication-route selection uses actual device identities independently of optional display names; missing, blank or unreadable names retain a safe display label and cannot prevent a valid selection attempt.

Primary production paths: [MoonshineVoiceRecognizer.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/MoonshineVoiceRecognizer.kt), [VoiceCaptureFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptureFailure.kt), [VoiceCommunicationRoute.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCommunicationRoute.kt).

Behavior coverage: [MoonshineVoiceRecognizerTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/MoonshineVoiceRecognizerTest.kt), [AndroidVoiceCaptureRouteTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/AndroidVoiceCaptureRouteTest.kt), [AndroidVoiceCaptureTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/AndroidVoiceCaptureTest.kt).

Qualification boundary: Host injected decoder/capture and real Android Robolectric framework behavior were exercised. No physical microphone arbitration, native model inference or hardware latency qualification was claimed.

<a id="item-30"></a>
### 30. Turn these exact failure chains into regression gates

Captured failure dimensions feed behavior regressions and a compiling negative control. Early Android classes run in the real app test graph; the full unit/coverage gates still run. Emulator acceptance requires every named registry persistence test. Exact source manifests and all30 source/test mappings are retained.

Primary production paths: [pr-validation.yml](../../.github/workflows/pr-validation.yml), [run_release0950_acceptance.sh](../../scripts/run_release0950_acceptance.sh), [test_native_memory_smoke.py](../../scripts/tests/test_native_memory_smoke.py).

Behavior coverage: [GitHubSavedPageResizeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedPageResizeTest.kt), [AgentRunnerSavedPageResizeTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerSavedPageResizeTest.kt), [CalibratedModelOutputPreparationTest.kt](../../app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/CalibratedModelOutputPreparationTest.kt).

## Validation and release sequence

Scoped host receipts and exact source manifests are retained in [the evidence directory](evidence/intelligence-audit-30-2026-12-05/). They distinguish production algorithms, Android boundary adapters, Robolectric execution and tests that require the complete app or a device. The saved-page regressions were also run against an earlier compiling implementation; the future-result budget regressions were checked with a deliberate reserve-omission mutation. Expected failures are retained with their precise control type.

The first complete hosted suite compiled production and test sources and ran 18,388 tests, exposing nine failures. The retained failure receipt identifies the exact candidate, checkout tree, job and artifact digest. Follow-up corrections preserve the original failure assertions, restore the real restart fixture, align prompt-tool answer and result budgets, and omit empty legacy-export attribution; each source change has a focused passing receipt and a compiling negative control. Full hosted requalification remains required.

The second complete hosted suite ran 18,398 tests: 18,390 passed, six were skipped, and two exposed remaining recovery-action projection defects. The current correction preserves an explicit pending-approval gate through repeated projection and prevents a generic verification hint from assigning resumable extraction behavior to an unrelated retained review failure. Both original failing methods remain byte-identical. The scoped production suite passes all 32 tests; the compiling earlier recovery object fails exactly the two original methods and two added regressions.

The concurrent diagnostic-intelligence changes retain immutable receipt snapshots. Review found that Kotlin interface delegation did not preserve Map value equality across restored snapshots. Explicit equality and hash-code semantics now preserve entry values independent of insertion order; all six ledger tests pass, and the original implementation fails the added restore/equality regression. Snapshot digests, permissions and cache ownership remain independent of this value comparison.

The concurrent voice changes are integrated with a final, bounded complete-source caption refinement. It requires confirmed complete untruncated input, retained PCM from its true beginning through completion, and the existing eight-word, 128-character and eight-second limits. Incremental input must actually signal its end. One final request uses the existing bounded worker; rejection preserves verified partial captions, and a successful final alignment cannot be downgraded by an older result. The 107 focused tests pass, while disconnecting only the final handoff compiles and fails five of the eight new completion cases. The native replay separately retains every initial and widened crop result, binds text and PCM to external fixture manifests, and permits complete-source reconciliation only for eligible generated Pocket audio. Original independently transcribed public-audio crops must still pass directly. These are host behavior and acoustic fixture observations, not handset timing or immediate recovery measurements.

The final combined-source CPU native replay passes with all 28 whole recordings and all 54 public-recording crop cases directly aligned. Of 50 generated Pocket crop cases, 38 align initially and 47 after the controlled fixed-extra-context probe; 3 remaining crop rejections remain visible and reference exactly 1 separate successful complete-source alignments. Their 1 mandatory-word substitution controls reject. All 104 planned cases and the original six CI failure observations remain present. Nineteen receipt-validator tests cover 91 subcases, including negative controls for disconnected admission and external source binding. This fixed 500 ms extra-context stress probe is distinct from production recovery. The detailed native qualification summary and observations are retained in the evidence directory.

The early Android regression selection includes the new failure-chain tests. Full unit, coverage, lint, static analysis, native smoke, Android API 34 and API 36 acceptance, Windows Gateway, package integrity and release checks remain required. The persistent profile tool-registry acceptance now verifies all twenty-four named instrumentation results on both acceptance emulators.

The local full-Android compiler admission could not establish the required verified memory headroom. Full compilation is therefore a hosted gate; scoped host checks are not described as a complete Android build.

The reviewed release request is Android **0.9.66.19 (153)** with Gateway **18.1.6**. Existing release automation must verify the merged source, required main checks, Baseline/Startup Profiles, signed assets, checksums and provenance before publishing. The existing broader scoped-release disclosures in [the release notes](../../RELEASE_NOTES.md) remain in force.

Concurrent branch commits are incorporated without rewriting their history. Every push uses an expected-head lease; merge uses the tested PR head; publication uses the merged main identity. A new contributor commit requires a refreshed comparison and current-revision qualification.

Physical microphone behavior, handset frame timing, live-provider quality and real-world latency improvements require measurements on the target environment. Deterministic fixture coverage and bounded algorithm improvements do not establish those measurements.

The final concurrent discovery and diagnostic repair is preserved with its source-bound evidence and early regressions. Discovery remains bounded to admitted visible tools, issue-inventory normalization affects stale-progress bookkeeping only, and unchanged nested diagnostic text remains byte-preserved after redaction. The combined early gate selects 193 exact class/method patterns. All 41 changed Kotlin files pass the pinned lint check without weakening repository coverage. The event-recorder fake now implements the new memory-wait interface with zero affected rows; its original assertions remain unchanged and complete Android test compilation stays a hosted gate.

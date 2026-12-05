# Benchmark and intelligence implementation — 35 accepted items

This change implements all 35 recommendations from the two supplied benchmark snapshots on PR #2651, preserving the diagnostic and Pocket fixes through `5bd61b52627c5bee03ec41769d804ed88c9774a1`. The machine-readable task record beside this document gives exact production, test and evidence paths for every item.

## Evidence and compatibility

The later snapshot contains the earlier two runs. The audit therefore used 180 unique completed cases and 426 physical requests, including 21 readiness requests, rather than adding overlapping exports. Its GitHub result was 112/128 planned successes and 112/121 conditionally evaluable quality successes. All 180 samples left effective-settings confirmation false and cost unknown. Those observations motivate the changes; they do not prove that a new model run is better.

Current suite 16 selects fixture policy v3 and the visible-output policy. Historical suite 15 retains fixture v2 and its original fixed output policy; suite 14 retains its legacy JSON contracts. New DTO fields have backward-compatible defaults. Export v3 retains a compatible reader for v2 and earlier v3, with explicit collision-preserving normalization. No raw user logs or scored answer bank are committed.

Qualification is layered: deterministic fixtures exercise the actual benchmark owners; narrow host harnesses document their Android/network/native boundaries; hosted Android unit/lint, encrypted-database acceptance, security, main and signed-release gates remain required for the complete candidate. Counts from overlapping host harnesses are not additive. Physical handset speed, battery savings, native backend placement and live-model quality are not established by these host runs.

## Implemented solutions

### 1. Replace fixed speed budget with capability-aware policy

Suite 16 derives the visible-answer envelope from 220 words at four tokens per word, adds an advertised mandatory reasoning reserve, and clamps to the existing app, saved-profile and catalog ceilings. This is conservative planning rather than a tokenizer measurement. One additional readiness attempt may use measured reasoning usage only after a confirmed terminal output exhaustion with measured reasoning usage; the original failed probe remains retained. Suite 15 preserves its historical fixed policy.

Production owners: `BenchmarkOutputBudget.kt`, `BenchmarkProfile.kt`, `BenchmarkReadinessRunner.kt`.

Verification: `BenchmarkOutputBudgetTest.kt`, `BenchmarkReadinessRunnerTest.kt`. Evidence class: offline production-owner regression.

### 2. Attach actual reasoning-control receipts per request

The final serialized physical request supplies an allowlisted reasoning-control receipt bound to its physical attempt. Invocation accounting emits the receipt even when optional diagnostics are disabled; request/generation identifiers and returned reasoning usage enrich that same evidence. Pre-response attempts remain visible. Serialized settings do not establish provider compliance, and missing usage remains unknown.

Production owners: `RequestDispatchContext.kt`, `ReasoningControlReceipt.kt`, `SerializedReasoningObservations.kt`, `InvocationLedger.kt`, `ProviderAdapters.kt`, `BenchmarkReasoningEvidenceCollector.kt`.

Verification: `SerializedReasoningObservationsTest.kt`, `BenchmarkReasoningEvidenceTest.kt`, `BenchmarkFixtureRunnerV3Test.kt`. Evidence class: offline production-owner regression.

### 3. Separate generation options from provider route identity

Generation-only OpenRouter options retain model capability hints. Provider routing, fallback and unknown route overrides invalidate those hints. The selected model, effective generation options and current request policy remain part of configuration identity.

Production owners: `OpenRouterCatalogLimits.kt`, `BenchmarkProfile.kt`.

Verification: `OpenRouterCatalogLimitsTest.kt`, `BenchmarkOutputBudgetTest.kt`. Evidence class: offline production-owner regression.

### 4. Classify output-budget exhaustion independently of quality

A confirmed length termination receives OUTPUT_BUDGET_EXHAUSTED independently of strict content quality. Partial visible output, empty visible output, raw timing and quality remain separate facts. A normal stop with insufficient words remains a format/quality failure rather than a fabricated output-cap diagnosis.

Production owners: `BenchmarkFailurePolicy.kt`, `BenchmarkExecutionPolicy.kt`, `BenchmarkOutputBudget.kt`.

Verification: `BenchmarkOutputBudgetTest.kt`, `BenchmarkReadinessRunnerTest.kt`. Evidence class: offline production-owner regression.

### 5. Request-scoped continuation after confirmed retirement

An independently owned successor can proceed after one confirmed terminal successful-HTTP remote request has retired. Native or Gateway ownership, ambiguous/multiple attempts, transport uncertainty, authorization and quota failures retain their stronger fences. The failed case itself is not silently retried.

Production owners: `BenchmarkExecutionPolicy.kt`, `BenchmarkFailurePolicy.kt`, `BenchmarkRunner.kt`.

Verification: `BenchmarkOutputBudgetTest.kt`, `BenchmarkRunnerTest.kt`. Evidence class: offline production-owner regression.

### 6. Continuation messages require a real saved continuation

Benchmark failure copy reports the retained stopped or independently continuable state. It does not promise an automatic continuation without an existing saved continuation owner; recovery availability and additional cost are presented separately.

Production owners: `BenchmarkResultPresentation.kt`, `BenchmarkOutcomePresentation.kt`.

Verification: `BenchmarkOutcomePresentationTest.kt`, `BenchmarkOutputBudgetTest.kt`. Evidence class: offline production-owner regression.

### 7. Execute safe advertised fixture tools consistently

Current fixture policy executes advertised safe metadata reads and returns their defined response. An unrelated successful metadata read earns no evidence-progress credit. Historical fixture v2 retains its frozen behavior for old reports.

Production owners: `BenchmarkToolScenario.kt`, `BenchmarkCaseExecution.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `BenchmarkFixtureRunnerV3Test.kt`. Evidence class: offline production-owner regression.

### 8. Generate action-specific schemas from shared contracts

One workflow contract produces action-specific oneOf schemas and the simulator required-field checks. Exact issued cursor, source path, session, job and revision identities remain prerequisites; extra unrelated fields are rejected. Historical v2 schemas remain explicitly selectable.

Production owners: `BenchmarkWorkflowContract.kt`, `BenchmarkToolScenario.kt`, `GitHubProfileAuditSuite.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `BenchmarkFixtureSchemasTest.kt`, `GitHubProfileAuditSuiteTest.kt`. Evidence class: offline production-owner regression.

### 9. Separate workflow completion from strict grading

Workflow completion, physical execution success and strict pass are separate. A correct completed sequence with an earlier exploratory or rejected call can be recovered-complete while remaining a strict failure. Expected-error workflows can complete without fabricating successful execution.

Production owners: `BenchmarkToolScenario.kt`, `BenchmarkToolAssessment.kt`, `BenchmarkCaseExecution.kt`, `BenchmarkOutcomeSummary.kt`.

Verification: `BenchmarkFixtureRunnerV3Test.kt`, `BenchmarkWorkflowV3Test.kt`. Evidence class: offline production-owner regression.

### 10. Report first-pass and recovered outcomes independently

First-pass, recovered-workflow and assisted-final outcomes retain the original sample and strict grade. Every extra physical round contributes once to usage, elapsed time and known cost; a missing component keeps totals unknown. Policy cohorts prevent comparison with historical unassisted observations.

Production owners: `BenchmarkCaseExecution.kt`, `BenchmarkTaskEfficiency.kt`, `BenchmarkMetrics.kt`, `BenchmarkOutcomeSummary.kt`.

Verification: `BenchmarkAssistedEfficiencyTest.kt`, `BenchmarkFixtureRunnerV3Test.kt`, `BenchmarkMetricsReplayTest.kt`. Evidence class: offline production-owner regression.

### 11. Retain redacted argument diagnostics for every call

Every proposed call retains redacted declared-field diagnostics: missing, extra, changed and rejected field identities, unknown-field counts, plus correction lineage. Multi-call rounds retain all call results. Argument values and credentials are not copied into these diagnostics.

Production owners: `BenchmarkToolAssessment.kt`, `BenchmarkCaseExecution.kt`.

Verification: `BenchmarkFixtureRunnerV3Test.kt`, `BenchmarkWorkflowV3Test.kt`. Evidence class: offline production-owner regression.

### 12. Actionable typed failure causes and primary failure

Typed causes distinguish tool selection, schema, value, order, receipt, authority, behavior, strict sequence and final format. The earliest actionable cause remains primary; reaching a later round limit cannot erase it.

Production owners: `BenchmarkToolAssessment.kt`, `BenchmarkToolScenario.kt`, `BenchmarkCaseExecution.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `BenchmarkFixtureRunnerV3Test.kt`. Evidence class: offline production-owner regression.

### 13. Evidence and state based progress with bounded repair

Progress requires a new verified state or proof. Repeated identical failures and three ineffective metadata rounds retire within the current allowance. Successful irrelevant calls cannot keep an attempt alive indefinitely or replenish any request budget.

Production owners: `BenchmarkToolScenario.kt`, `BenchmarkCaseExecution.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `BenchmarkFixtureRunnerV3Test.kt`. Evidence class: offline production-owner regression.

### 14. Bounded assisted final-answer contract validation

The assisted policy may make one bounded no-tools final-answer repair for a format or length violation. The raw answer, original strict validation and timings remain retained; partial, failed or cancelled repair usage remains accounted. This path cannot change tool authority or rescore the raw sample as a first-pass success.

Production owners: `BenchmarkFinalRepair.kt`, `BenchmarkCaseExecution.kt`, `BenchmarkTaskEfficiency.kt`.

Verification: `BenchmarkFixtureRunnerV3Test.kt`, `BenchmarkAssistedEfficiencyTest.kt`. Evidence class: offline production-owner regression.

### 15. Release authorization and exact tested revision

Release fixtures require both the permitted authorization and green verification at the exact tested patch revision. The truth table rejects green-without-approval and approval-without-green; changed revisions invalidate the old test receipt. The expression evaluator is an explicit simulator, not a Kotlin compiler or real release publisher.

Production owners: `BenchmarkToolScenario.kt`, `BenchmarkWorkflowContract.kt`, `BenchmarkGuardVerifier.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `BenchmarkGuardVerifierTest.kt`. Evidence class: offline production-owner regression.

### 16. Security guard behavioral proof and negative tests

Security fixtures evaluate the observed Boolean function under administrator/token positive and negative controls, retaining its issued patch and tested revision. A name or textual keyword alone cannot qualify the guard.

Production owners: `BenchmarkGuardVerifier.kt`, `BenchmarkToolScenario.kt`.

Verification: `BenchmarkGuardVerifierTest.kt`, `BenchmarkWorkflowV3Test.kt`. Evidence class: offline production-owner regression.

### 17. Durable exhaustive pagination and coverage proof

Current fixtures enforce issued page cursors and complete unique inventory coverage. The existing production journal and repository-state owner retain cursor, query, operation and delivery identity across restart. Hosted regressions include the actual runtime continuation path; durable store reopening is tested rather than treating an in-memory tool reconstruction as persistence proof.

Production owners: `BenchmarkToolScenario.kt`, `GitHubPaginationBoundary.kt`, `GitHubPaginationJournal.kt`, `GitHubRepositoryStateStore.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `GitHubPaginationCheckpointTest.kt`, `GitHubPaginationRuntimeResumeTest.kt`, `GitHubChecklistPaginationTest.kt`. Evidence class: offline fixture plus production persistence/runtime regression.

### 18. Copilot producer/session readiness before dispatch

Copilot send requires a matching issued session and a READY event from the intended copilot-agent producer. Transport readiness, another session or a different producer cannot authorize send.

Production owners: `BenchmarkToolScenario.kt`, `BenchmarkWorkflowContract.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`. Evidence class: offline production-owner regression.

### 19. Original-operation reconciliation without repeated mutation

A lost acknowledgement reconciles the original issued job and operation identity. Production durable execution receipts and uncertain-write fences survive restart, receipt eviction and pruning; they prevent a second mutation from being submitted as a recovery shortcut.

Production owners: `BenchmarkToolScenario.kt`, `GitHubExecutionJournal.kt`, `GitHubDispatchAccounting.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `GitHubDispatchReceiptTest.kt`, `GitHubExecutionJournalTest.kt`, `GitHubProtectedReceiptTest.kt`. Evidence class: offline fixture plus production persistence regression.

### 20. Exact-head fix_ci-only scope with no implicit merge

CI repair retains exactly fix_ci at the observed head. A changed head requires refreshed evidence, and successful repair or a green check does not create merge authority. The existing live next-action and publication gates remain in control.

Production owners: `BenchmarkToolScenario.kt`, `BenchmarkWorkflowContract.kt`, `GitHubNextActionPolicy.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `GitHubRequirementToolFocusTest.kt`. Evidence class: offline production-owner regression.

### 21. Read-only disabled Copilot task completion

A disabled-Copilot status inspection can complete a read-only workflow. Enable, dispatch and write operations remain outside that accepted scope; read completion is not converted into blanket execution success.

Production owners: `BenchmarkToolScenario.kt`, `BenchmarkCaseExecution.kt`.

Verification: `BenchmarkWorkflowV3Test.kt`, `BenchmarkFixtureRunnerV3Test.kt`. Evidence class: offline production-owner regression.

### 22. Capability-specific operational profile qualification

Exact profile/source/authority/tool observations have explicit unavailable, evidence-unavailable, untested, stale, recovery-required, insufficient and observed-reliable states. Qualification counts only the current 24-hour window; historical counts remain available separately. Three recent successes can qualify that tool only, not an entire engineering workflow or semantic reasoning ability. Unverifiable history cannot silently become untested.

Production owners: `ProfileOperationalQualification.kt`, `ProfileToolIntelligence.kt`, `AgentToolResolver.kt`, `BenchmarkOutcomeSummary.kt`, `ProfileToolIntelligencePanel.kt`.

Verification: `ProfileToolFailureKnowledgeTest.kt`, `BenchmarkOutcomePresentationTest.kt`, `ProfileToolRegistryTest.kt`. Evidence class: pure policy plus Android persistence/runner regression.

### 23. Workload-specific bound readiness qualification

Separate unscored visible-answer and two-step engineering canaries match the planned workload. Their model, route, source and policy identities bind reuse; their costs remain separate from scored tasks. Quick retest cannot obtain the adaptive second readiness attempt or renew a full qualification, and no scored answer is exposed in setup.

Production owners: `BenchmarkReadinessRunner.kt`, `BenchmarkOutputBudget.kt`, `BenchmarkQuickRetest.kt`, `BenchmarkProfile.kt`.

Verification: `BenchmarkReadinessRunnerTest.kt`, `BenchmarkQuickRetestTest.kt`, `BenchmarkOutputBudgetTest.kt`. Evidence class: offline production-owner regression.

### 24. Versioned persistent tool failure knowledge

Encrypted inventory DB v3 adds action, dispatch and knowledge-policy fields while preserving older health records. Bounded lessons expire after 24 hours and bind the current profile revision, credential revision, route/model, app source, authority and exact contract. Closed remedies retain no argument/result bodies and cannot grant permission. Native and MCP observers retain declared action identity; a successful read or unknown-action success cannot clear a failed write lesson. Same-time ordering uses durable sequence identity. Optional post-result inventory memory deferral preserves an already completed MCP result for the runner checkpoint; caller cancellation and fatal errors still propagate.

Production owners: `ProfileToolFailureKnowledge.kt`, `ProfileToolRegistry.kt`, `ProfileToolInventoryStorage.kt`, `ProfileToolIntelligence.kt`, `AgentToolResolver.kt`, `ProgressiveToolCatalog.kt`.

Verification: `ProfileToolFailureKnowledgeTest.kt`, `ProgressiveToolCatalogTest.kt`, `McpAgentToolRecoveryTest.kt`, `ProfileToolRegistryTest.kt`. Evidence class: pure policy plus actual Android SQLite/MCP/runner regression.

### 25. Next action from first unsatisfied prerequisite

The next action exposes the accepted criterion’s expected subject, predicate, allowed evidence producer and first missing prerequisite. The obligation derives from trusted native plan metadata rather than model-invented claims. Existing approval, unknown-write and current-CI gates still decide execution.

Production owners: `GitHubProofObligation.kt`, `GitHubNextActionPolicy.kt`.

Verification: `GitHubProofObligationTest.kt`, `GitHubRequirementToolFocusTest.kt`. Evidence class: offline production-owner regression.

### 26. Compact action context and rejection-specific recovery

Recovery receives a complete bounded instruction and valid compact JSON for the objective, gap, current proof obligation, verified state and hashed durable references. At most four tool qualification rows and four retained references are included with explicit truncation. The selected tool contract stays complete; an insufficient prompt budget refuses the helper request rather than cutting a schema or silently issuing another request.

Production owners: `GitHubRecoveryReadSession.kt`, `GitHubRecoveryConsult.kt`, `ProgressiveToolCatalog.kt`.

Verification: `GitHubRecoveryContextPacketTest.kt`, `GitHubRecoveryReadSessionTest.kt`, `ProgressiveToolCatalogTest.kt`. Evidence class: offline production-owner regression.

### 27. Measured bounded escalation to configured profiles

The existing explicitly configured helper profile receives one bounded read-selection generation after fresh consent, profile, grant, privacy and request-budget checks. Current operational failures or unverifiable history suppress automatic escalation. Protected receipts retain profile revision, scope, limits, elapsed time and selection validity. Parsing must select an available authorized tool; selection itself is never reported as tool execution or workflow completion.

Production owners: `ChatRepositoryImpl.kt`, `GitHubRecoveryConsult.kt`, `GitHubRecoveryReadSession.kt`, `AgentToolResolver.kt`.

Verification: `GitHubRecoveryReadSessionTest.kt`, `GitHubRecoveryContextPacketTest.kt`, `GitHubReadRecoveryTest.kt`. Evidence class: offline production-owner regression.

### 28. Production-path matched qualification and evidence classes

Regression gates exercise actual benchmark runner/case owners and production catalog, recovery-session, cursor and execution-journal boundaries. The Android acceptance script additionally requires the new encrypted-registry migration/history/window tests. Host source slices and explicit boundary ports are documented separately from full Android, native, live-provider and physical-device qualification; offline success cannot promote those evidence classes.

Production owners: `BenchmarkExecutionCoordinator.kt`, `BenchmarkRunner.kt`, `BenchmarkCaseExecution.kt`, `GitHubRecoveryReadSession.kt`, `AgentRunner.kt`, `ProfileToolRegistry.kt`.

Verification: `BenchmarkExecutionCoordinatorTest.kt`, `BenchmarkFixtureRunnerV3Test.kt`, `BenchmarkRunnerTest.kt`, `GitHubRecoveryReadSessionTest.kt`, `ProgressiveToolCatalogTest.kt`, `ProfileToolRegistryTest.kt`. Evidence class: layered source-bound host, hosted Android, acceptance and release gates.

### 29. Primary planned-success metrics with denominators

Primary strict task success uses the planned denominator, retaining 112/128 separately from conditional 112/121 quality in deterministic replay. Execution, workflow, recovered and assisted outcomes have distinct axes. Incomplete manifests, unsupported cases, unknown overall scores and ranking eligibility retain their existing safeguards.

Production owners: `BenchmarkOutcomeSummary.kt`, `UnifiedProfileBenchmarkScore.kt`, `DynamicScoreEngine.kt`, `BenchmarkMetrics.kt`.

Verification: `BenchmarkMetricsReplayTest.kt`, `BenchmarkOutcomePresentationTest.kt`. Evidence class: offline production-owner regression.

### 30. Implementation/model/route/cache comparison binding

Suite 16 repeat-pooling identity binds relevant app-source/configuration, requested and observed model, route, cache evidence and fixture/output policy. Relative speed and latency use a separate compatible-workload anchor key so distinct model subjects can share a qualified reference population without combining their repeated samples. Existing timing eligibility, source/task/runtime/schema/policy/cache and evidence-coverage boundaries remain in force. Cross-profile comparison uses that same anchor scale, and old serialized rows retain their historical fallback. Mixed caching is retained per sample rather than flattened into a false common cohort. Historical suites and their cohort meanings remain frozen; the general configuration fingerprint is explicitly benchmark-config-v5 rather than claiming one fixed output policy.

Production owners: `BenchmarkComparisonBinding.kt`, `BenchmarkModels.kt`, `BenchmarkMetrics.kt`, `BenchmarkRunSelection.kt`.

Verification: `BenchmarkMetricsReplayTest.kt`, `BenchmarkRetryTest.kt`, `BenchmarkFixtureSchemasTest.kt`. Evidence class: offline production-owner regression.

### 31. Independent task families and deterministic replay regressions

Sanitized deterministic vectors replay starvation, normal-stop short answers, metadata distractors, corrected arguments, cursor/order violations and lost acknowledgements. Independent semantic task families are counted separately from repeated samples; repeated questions cannot inflate the retained 48-family reasoning coverage. The seven engineering families retain explicit negative variants without pretending those are independent live tasks.

Production owners: `UnifiedProfileBenchmarkSuite.kt`, `BenchmarkSuiteRegistry.kt`, `BenchmarkOutcomeSummary.kt`, `BenchmarkToolScenario.kt`.

Verification: `BenchmarkMetricsReplayTest.kt`, `BenchmarkWorkflowV3Test.kt`, `BenchmarkFixtureRunnerV3Test.kt`, `BenchmarkOutputBudgetTest.kt`. Evidence class: offline production-owner regression.

### 32. Raw and qualified timing with samples and variation

Raw provider timing remains diagnostic. Qualified timing requires a completed compliant answer and reports its own sample count, units, mean/variation and p95. A single observation cannot imply measured variability, and invalid fast output never earns qualified speed credit.

Production owners: `BenchmarkOutcomeSummary.kt`, `BenchmarkMetrics.kt`, `BenchmarkResultPresentation.kt`.

Verification: `BenchmarkMetricsReplayTest.kt`, `BenchmarkOutcomePresentationTest.kt`. Evidence class: offline production-owner regression.

### 33. Instrumentation and bounded intercase bookkeeping

Bounded phase receipts measure canonical persistence, aggregation, publication, deferred backup and presentation work separately. Changed-run persistence and bounded presentation caching avoid repeated whole-history work; full backup waits while a benchmark is active. No latency or battery improvement is claimed without comparable device measurements.

Production owners: `BenchmarkBookkeeping.kt`, `BenchmarkStore.kt`, `BenchmarkBatchRunner.kt`, `BenchmarkPresentationCache.kt`, `ProfileBenchmarkViewModel.kt`.

Verification: `BenchmarkBookkeepingTest.kt`, `BenchmarkBookkeepingStoreTest.kt`. Evidence class: offline production-owner regression.

### 34. Normalized diagnostic export and overlap deduplication

Export format v3 assigns canonical run/sample/request/receipt identities and references identical repeated bodies through a bounded 8192-entry index, falling back to full bodies when exhausted. Compatible reading retains v2 and earlier v3; restoration traverses only known structural locations. Versioned normalization preserves colliding metadata names, arbitrary nested provider JSON and exact-body equality. Overlapping snapshots no longer inflate the canonical sample population.

Production owners: `BenchmarkNormalizedExport.kt`, `BenchmarkExport.kt`, `BenchmarkStore.kt`.

Verification: `BenchmarkNormalizedExportTest.kt`, `BenchmarkExportTest.kt`. Evidence class: offline production-owner regression.

### 35. Actionable outcome and recovery presentation with unknowns retained

Results show strict planned success, physical execution, workflow completion, first-pass/recovered/assisted outcomes, recovery effort and next-action guidance separately. Labels retain planned denominators and raw strict fixture grades. Unknown cost, unconfirmed provider settings, missing variation, unavailable history and incomplete qualification remain explicit.

Production owners: `BenchmarkOutcomePresentation.kt`, `BenchmarkOutcomeDetails.kt`, `BenchmarkResultCard.kt`, `BenchmarkEvidencePresentation.kt`, `ProfileToolIntelligencePanel.kt`.

Verification: `BenchmarkOutcomePresentationTest.kt`, `BenchmarkEvidencePresentationTest.kt`. Evidence class: offline production-owner regression.

## Observed integrated host qualification

The original benchmark checkpoint passed the canonical `bash scripts/validate-local.sh fast` gate with 1,239 Python tests and seven declared skips. The combined audit checkpoint before the comparison-score correction passed 1,253 tests with seven skips, plus generated-reference, dependency, secret, Android-regex and resource checks. Each result belongs to its recorded staged tree; the source-specific receipts are retained with the thirty-item integration evidence.

The fixture runner records 98 passing tests with three predeclared Android/facade boundary exclusions. At incoming commit `8be2fb0298c038efd6ac506fda2bc6568310f4fe`, all 69 whole production/test source files in that receipt match. The seven-test normalized-export receipt also matches its five whole repository files; explicit slices and boundary ports retain their narrower scope.

The older integrated-budget and metrics receipts record 135 and 69 tests respectively. Eight whole source/test files in each manifest differ from incoming `8be2fb0`, so these are historical bounded results and cannot qualify the complete current budget or metrics implementation. The ten-test policy/prompt receipt has one stale whole-file `GitHubEvidenceBook.kt` identity, while its actual compiled digest-declaration slice and nine other source hashes match. It remains helper-slice evidence, not a full current evidence-book execution. These overlapping populations must not be summed. New MCP, durable cursor and encrypted-registry integration regressions, plus all later changed budget/metrics owners, remain subject to the actual exact-head hosted Android gate.

The comparison-anchor follow-up passes 28 exact-source tests across the new seven-behavior class, the complete existing dynamic-score class and metrics replay class. Restoring only the original subject-cohort anchor lookup compiles and fails exactly the tenfold speed comparison: expected 10.0, observed 100.0. Four changed Kotlin files pass the pinned formatter, and all 99 recorded production/test parent hashes match. The [receipt](evidence/intelligence-audit-30-2026-12-05/benchmark-anchor-receipt.json) identifies actual scoring owners, dependency slices and ports; these controlled measurements do not establish live performance.

## Delivery and release policy

The user authorized draft delivery, merge after green checks, resulting-main verification and publication. Pushes use the latest remote parent with an expected-head lease; concurrent commits are integrated, never overwritten. PR #2651 stays draft while the complete candidate is being qualified. The active main ruleset requires `Required verification` and `Analyze (java-kotlin)`, strict up-to-date checks and any currently applicable review requirement, without bypass.

The existing coordinated publisher targets Android **0.9.66.19 (153)** and Gateway **18.1.6**. It waits for exact-commit main workflow evidence, generates source-matched profiles, validates signing continuity and assets, and publishes Android before the verified Windows installer. Completion requires published, non-draft releases, matching tags and source provenance, and their expected downloadable assets. A draft PR, a successful host harness, a tag alone or an uploaded draft release is not publication evidence.

## Remaining qualification boundaries

All feature implementations and mapped regression sources are present. At this source checkpoint the full remote candidate, main merge and publication have not yet been observed. Their external receipts belong to the actual remote commit and release; this document does not predeclare success. The task JSON retains explicit pending delivery fields until those observations exist.

Unified Reliability v2 is not complete. This is the existing scoped release, with all previously declared limitations retained. The new benchmark policy does not assert provider compliance with serialized reasoning settings, complete engineering qualification from one tool history, a live task pass from a simulator, or measured performance gains from reduced bookkeeping alone.

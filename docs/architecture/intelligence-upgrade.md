# Intelligence architecture implementation and qualification

Reviewed source: `4ed495a612b2511e0219d045fc58867d4c6d6c00`. Requirements: **300**.

This inventory preserves the approved numbered design and maps it to existing production owners, concrete gaps and separate qualification stages. It does not grant runtime permission or establish ChatGPT capability parity. Public product behavior is the comparison target; proprietary implementation details are not assumed.

Implementation and qualification remain independent. A path or test name is an ownership observation. `IMPLEMENTED_THIS_RUN` identifies concrete changes in this continuation, not completion of every acceptance condition. `PARTIAL` includes remaining integration or qualification gaps. `QUALIFICATION_ONLY` identifies work whose result requires an empirical campaign. No full-acceptance or release claim is made by this version.

## Implementation inventory

| State | Requirements |
|---|---:|
| `EXISTING_IMPLEMENTED_UNQUALIFIED` | 77 |
| `IMPLEMENTED_THIS_RUN` | 13 |
| `MISSING` | 0 |
| `PARTIAL` | 172 |
| `QUALIFICATION_ONLY` | 38 |

## Delivery sequence

1. Preserve the accepted task, original conversation and authoritative state.
2. Repair recovery, bounded evidence retrieval, criteria continuity and delivery.
3. Complete repository, research, memory, model and worker integrations against their existing owners.
4. Qualify conversation controls, multimodal paths, performance and privacy on their actual routes.
5. Run separated development, held-out and adversarial evaluations, then current-source platform and release gates.

Prerequisites below describe rollout dependencies. They do not automatically enable features or certify that a prerequisite passed. Hardware, provider, quality and release evidence must be recorded independently.

## Numbered requirements

### Task understanding and intent

#### 1. IE-001 — Conversation references

**P0 · phase 1 · PARTIAL · Task kernel**

Resolve “this conversation” into explicit message and receipt ranges before assembling the model request.

Acceptance: The attached analysis request includes all relevant earlier turns or a source-linked summary.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilder.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContext.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextAdmissionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilderTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlannerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContextProvenanceTest.kt`

Remaining gap: This continuation: Explicit PT/ES/FR/DE/NL/IT conversation subjects and bounded everything-above requests now select the existing protected history/coverage admission. Quoted and negative references do not acquire scope. Remaining: Explicit conversation and previous-response sources are protected at visible-source selection, primary admission and local planning. Failed delivery remains quoted data; native artifact and aggregate-text identity survive writer freezing; unreadable required text sources block with actionable guidance. Whole Android/provider dispatch, complete archive/receipt coverage, and implicit or multilingual references remain unqualified.

Next action: Run the full current-source Android dispatch and persistence gates, then qualify archive and provider-specific source delivery without treating prepared excerpts as complete originals.

Prerequisites: None.

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 2. IE-002 — Compound objectives

**P0 · phase 1 · PARTIAL · Task kernel**

Split interaction diagnosis, PR comparison, and improvement recommendations into separately executable deliverables.

Acceptance: A blocked PR comparison does not suppress the conversation diagnosis.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntelligencePlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCompoundAnalysis.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCompoundAnalysisTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCompoundComparisonIntentTest.kt`

Remaining gap: Native retained-session observations now have an independent exact-run/chat/request deliverable even when PR comparison is blocked or audit reads are unavailable. This is explicitly partial conversation analysis; full semantic diagnosis and separate recommendation execution remain incomplete.

Next action: Qualify central coroutine acquisition and verified publication on the hosted build, then extend independent evidence-backed semantic diagnosis without treating session counts as a full diagnosis.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Portable compound receipt: intake/compound-host/receipt.json (12 tests; whole composition helper plus exact shared classifier declarations). Central acquisition/VerifiedSession/Android execution awaits hosted qualification.

#### 3. IE-003 — Versioned objective

**P0 · phase 1 · PARTIAL · Task kernel**

Persist the goal, requested output, exclusions, sources, and constraints as one versioned task contract.

Acceptance: Every action and answer record references the objective version it serves.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedTaskContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservations.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestDispatchContext.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservationsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerTest.kt`

Remaining gap: This continuation: Primary and child runners, retained invocation usage and ordinary request observations carry hashed root/objective-version/request/attempt/parent-trigger attribution. Fresh tool receipts acquire it before existing evidence and checkpoint observers. Broader adapter attribution and durable ordinary-task acceptance owner remain unqualified. Remaining: GitHub accepted task contracts are versioned and referenced by evidence; equivalent mandatory objective-version attribution is not demonstrated for every ordinary answer and adapter action.

Next action: Extend objective identity through non-GitHub answer publication and qualify amendment preservation.

Prerequisites: None.

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 4. IE-004 — Semantic task routing

**P0 · phase 1 · PARTIAL · Task kernel**

Use goal semantics and required outputs when choosing a workflow; avoid routing by GitHub keywords alone.

Acceptance: Paraphrased diagnostic requests select analysis, including when they mention a PR.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceIntent.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContinuity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCompoundAnalysis.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceIntentTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCompoundAnalysisTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCompoundComparisonIntentTest.kt`

Remaining gap: This continuation: Added bounded localized explicit routing fixtures and preserved negated/quoted guards; this is not universal semantic/paraphrase classification. Remaining: Shared conversation intent and clause-boundary latest-PR comparison routing are wired and covered by positive, quoted, negative and retrospective fixtures. General semantic/paraphrase routing remains incomplete.

Next action: Run full dispatch tests and extend broader paraphrase evaluation without conflating quoted material with current commands.

Prerequisites: None.

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Portable compound receipt: intake/compound-host/receipt.json (12 tests; whole composition helper plus exact shared classifier declarations). Central acquisition/VerifiedSession/Android execution awaits hosted qualification.

#### 5. IE-005 — Steering classification

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel**

Distinguish new tasks, corrections, status questions, continuation, cancellation, and replacement requests.

Acceptance: A status question preserves the unfinished task and its current frontier.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContinuity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/ConversationSteering.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/DurablePromptQueue.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: No matching behavior test identified.

Remaining gap: No new source defect proven in classified status/continuation/cancellation paths; preserved frontier behavior across full queue and UI needs qualification.

Next action: Run steering and resumed-frontier integration fixtures on the exact candidate head.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 6. IE-006 — Explicit comparison modes

**P0 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel**

Represent installed-build comparison, PR review, branch review, and deployment verification as different tasks.

Acceptance: Fixtures never substitute app-build SHA for PR-base SHA without labeling the comparison.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewCompatibility.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundRepositoryToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskBindingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskPersistenceTest.kt`

Remaining gap: Installed build, latest PR baseline and bound source roles are separated in production; full current-head live/Room integration remains unqualified.

Next action: Retain explicit comparison labels and run revision-role fixtures plus current-head integration.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 7. IE-007 — Persistent exclusions

**P1 · phase 1 · PARTIAL · Task kernel**

Carry exclusions such as read-only access, no external sharing, or no publication through every subtask.

Acceptance: No generated child plan expands the accepted action scope.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedTaskContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextBundle.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservations.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestDispatchContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ModelDelegationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderSessionDispatcher.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservationsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ModelDelegationToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderSessionDispatcherTest.kt`

Remaining gap: This continuation: Explicit accepted parent exclusions are inherited through child lineage and delegated input and cannot be silently truncated. Native no-tools/no-search/no-browse exclusions remove schemas before round selection and reject unadvertised excluded calls. ProviderSessionDispatcher tightens shared RequestConstraints before factories capture tools, filters LiteRT executors/advertisements, and prevents excluded schemas at every round. No-tools disables both tool flags and reserve; native no-search/no-browse remain distinct while opaque Gateway-local tools are denied because the shared contract cannot express a safe capability subset. User-disabled tools stay disabled. A newly accepted objective version may lift prior constraints; arbitrary semantic exclusions and live backend obedience still need separate work/qualification. Remaining: Accepted GitHub scope and constraints persist, but universal inheritance and validation for every delegated child plan are not established.

Next action: Bind child task scope to parent objective version and reject expansion at dispatch.

Prerequisites: None.

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 8. IE-008 — Known-answer resolution

**P1 · phase 1 · PARTIAL · Task kernel**

Resolve ambiguity from retained choices and source evidence before asking the user again.

Acceptance: Repeated baseline questions disappear when a compatible prior answer exists.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewRecoveryMemory.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContinuity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskPersistenceTest.kt`

Remaining gap: Compatible GitHub baselines and recovery state are reused; general source-aware known-answer lookup before all clarification flows is not implemented as one shared path.

Next action: Reuse scoped recorded answers before creating new clarification choices and retain their provenance.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 9. IE-009 — Goal-specific completion

**P0 · phase 1 · PARTIAL · Task kernel**

Define what a useful answer must contain for diagnosis, explanation, implementation, research, and release work.

Acceptance: Metadata alone cannot complete a request for deep analysis.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRunAcceptance.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubNoEvidenceFinalizationTest.kt`

Remaining gap: GitHub acceptance requires task evidence and bounded final claims; deep interaction analysis outside GitHub lacks the same explicit required-evidence criteria.

Next action: Add conversation-analysis criteria to compound objective acceptance without treating metadata as diagnosis.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 10. IE-010 — Contradiction handling

**P1 · phase 1 · PARTIAL · Task kernel**

Record conflicting user constraints explicitly and apply the latest applicable instruction.

Acceptance: A changed preference updates dependent actions without deleting unrelated completed work.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/ConversationSteering.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournalTest.kt`

Remaining gap: Task amendments and latest instruction selection exist; selective invalidation of only dependent work after conflicting preferences is not proven across ordinary tasks.

Next action: Record amendment dependencies and test changed constraints with preserved unrelated completed evidence.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 11. IE-011 — Clarification threshold

**P1 · phase 1 · QUALIFICATION_ONLY · Task kernel**

Ask only when missing information materially changes correctness, scope, or an authorized effect.

Acceptance: Unnecessary questions fall in a blinded task review without increasing incorrect assumptions.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestPrerequisites.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskBindingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestPrerequisitesTest.kt`

Remaining gap: Scoped prerequisite resolution reduces some questions, but no blinded unnecessary-question benchmark is available in this run.

Next action: Create the blinded task review dataset and compare clarification rate with assumption correctness.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 12. IE-012 — Task scope preview

**P1 · phase 1 · PARTIAL · Task kernel**

Show the interpreted objective and major deliverables briefly, with lightweight correction controls.

Acceptance: The user can correct the scope while independent authorized work continues.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntelligencePlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/ConversationSteering.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournalTest.kt`

Remaining gap: Plans and steering exist; a general editable scope preview that updates ongoing independent work is not demonstrated in the current UI flow.

Next action: Add a versioned scope preview and amendment action backed by existing steering.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

### Reasoning and planning

#### 13. IE-013 — Dependency planning

**P0 · phase 1 · PARTIAL · Planner**

Represent complex work as an editable graph of evidence, decisions, actions, and deliverables.

Acceptance: Every blocked node identifies an unmet dependency and an executable next step.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolDependencyDiagnostics.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWork.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntelligencePlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWorkTest.kt`

Remaining gap: GitHub prerequisite and unmet-criterion scheduling is wired; a universal explicit dependency graph with executable next steps for every node remains incomplete.

Next action: Generalize typed dependency nodes and retain blocked reason plus authorized next action.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 14. IE-014 — Simple-task path

**P1 · phase 3 · QUALIFICATION_ONLY · Planner**

Answer straightforward questions without mandatory planning, reviewers, or repository verification machinery.

Acceptance: Simple-answer latency improves without regressions in instruction adherence.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceIntent.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceIntentTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetServiceTest.kt`

Remaining gap: Ordinary requests can avoid the GitHub execution workflow; no paired simple-answer latency and instruction-adherence benchmark was run.

Next action: Benchmark the direct path under identical models, context and instructions before claiming latency improvement.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 15. IE-015 — Hypothesis ledger

**P1 · phase 3 · PARTIAL · Planner**

Track plausible causes, supporting evidence, contrary evidence, and the next discriminating observation.

Acceptance: Confirmed findings remain distinguishable from untested hypotheses after restart.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemory.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntelligencePlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedger.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemoryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerPersistenceTest.kt`

Remaining gap: A bounded public diagnosis ledger is now additive to the existing verification checkpoint: observations, correlations and inferences retain exact supporting/opposing receipt references, availability and disconfirming-check state through restart. Specific automated discriminating checks and controlled causal-reproduction qualification remain incomplete.

Next action: Run the new real EvidenceBook restart test in hosted gates; extend native receipt-backed discriminating observations without storing private deliberation or creating another task manager.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Portable diagnosis receipt: intake/diagnosis-host/receipt.json (7 tests; whole ledger and exact digest declaration). Full EvidenceBook restart test is added but awaits hosted qualification; controlled causal reproduction is not implemented.

#### 16. IE-016 — Value-directed actions

**P0 · phase 3 · PARTIAL · Planner**

Rank next actions by expected criterion progress, uncertainty reduction, latency, cost, and risk.

Acceptance: The fragment-loop fixture selects a useful aggregate instead of another redundant status read.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubNextActionPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryTest.kt`

Remaining gap: This run supplies local typed aggregates and records; the planner does not yet universally score query selection by unmet criterion, uncertainty, cost and risk.

Next action: Qualify saved query selection in the fragment-loop planner fixture without expanding the task budget.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 17. IE-017 — Progress detection

**P0 · phase 3 · EXISTING_IMPLEMENTED_UNQUALIFIED · Planner**

Measure new usable evidence and satisfied dependencies rather than tool-call or checkpoint counts.

Acceptance: Repeated unchanged observations trigger replanning within a configured bounded threshold.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubReplayRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurement.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubReplayRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurementTest.kt`

Remaining gap: Receipt-backed criterion progress and duplicate/recovery bounds exist; unchanged-observation replanning requires exact full-run qualification.

Next action: Run repeated-observation fixtures with retained progress and bounded next-action changes.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 18. IE-018 — Alternative plans

**P1 · phase 3 · PARTIAL · Planner**

Keep a small number of viable fallback paths for critical dependencies.

Acceptance: Unavailable comparison APIs lead to an authorized alternative or a precise scoped blocker.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewSourceQueue.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSourceReadRecovery.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFocusedSourceReadTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskBindingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSourceReadRecoveryTest.kt`

Remaining gap: Pinned ranges, comparison recovery and typed blockers provide GitHub alternatives; general alternate-plan representation and cross-route selection remain partial.

Next action: Persist selected fallback and its authorization/quality tradeoff per dependency.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 19. IE-019 — Disconfirming checks

**P1 · phase 3 · PARTIAL · Planner**

Seek observations that could disprove important diagnoses before promoting them to findings.

Acceptance: Seeded misleading symptoms do not become confident root-cause claims.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewDependencyImpact.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedger.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerPersistenceTest.kt`

Remaining gap: The ledger records required-but-not-run disconfirmation, same-run/head later-success counterevidence and unavailable opposition. It never promotes patterns or repeated attempts to reproduced cause. Automated selection/execution of tailored alternative-hypothesis checks is incomplete.

Next action: Qualify persistence and add source-qualified controlled comparisons before any causal promotion; retain contrary observations even when their bodies become unavailable.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Portable diagnosis receipt: intake/diagnosis-host/receipt.json (7 tests; whole ledger and exact digest declaration). Full EvidenceBook restart test is added but awaits hosted qualification; controlled causal reproduction is not implemented.

#### 20. IE-020 — Causal separation

**P1 · phase 3 · PARTIAL · Planner**

Separate observed symptoms, correlated events, inferred causes, and reproduced causes.

Acceptance: Missing model spans never produce an unsupported model-latency diagnosis.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceOrigin.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSources.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurement.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSourcesTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerPersistenceTest.kt`

Remaining gap: Public verified observations, native path correlations and inferred causes are explicitly distinct; causal reproduction remains NOT_ESTABLISHED. Missing timing pointers fail receipt qualification. Universal diagnosis rendering and controlled reproduced-cause records remain incomplete.

Next action: Qualify all diagnosis output paths against the typed causal-strength record and implement controlled reproduction only when eligible observed comparison evidence exists.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Portable diagnosis receipt: intake/diagnosis-host/receipt.json (7 tests; whole ledger and exact digest declaration). Full EvidenceBook restart test is added but awaits hosted qualification; controlled causal reproduction is not implemented.

#### 21. IE-021 — Adaptive reasoning effort

**P1 · phase 3 · QUALIFICATION_ONLY · Planner**

Spend additional reasoning on difficult decisions while keeping routine parsing deterministic.

Acceptance: Paired evaluations improve difficult-task accuracy within the accepted budget.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceIntent.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntelligenceLevel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntelligencePlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceIntentTest.kt`

Remaining gap: Effort and workflow selection exist, but paired hard-task accuracy under fixed accepted budgets was not evaluated.

Next action: Run paired difficulty-stratified evaluations and retain model/configuration identity.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 22. IE-022 — Evidence-aware stopping

**P1 · phase 3 · EXISTING_IMPLEMENTED_UNQUALIFIED · Planner**

Stop exploration when the requested answer is adequately supported or further work has little value.

Acceptance: Completed criteria do not trigger endless extra discovery or testing.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWork.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRunAcceptance.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWorkTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRunAcceptanceTest.kt`

Remaining gap: Production acceptance and finite budget gates stop completed or blocked acquisition; full ordinary-task coverage remains unqualified.

Next action: Run completed-criteria fixtures asserting no redundant discovery or optional validation.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 23. IE-023 — Plan revision history

**P1 · phase 3 · PARTIAL · Planner**

Persist why a plan changed and which evidence or instruction caused the change.

Acceptance: A resumed task reconstructs its current plan without replaying all deliberation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournal.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournalTest.kt`

Remaining gap: Contract amendments and checkpoint revisions persist; human-readable reasons for every plan graph revision are not a general invariant.

Next action: Store revision reasons with dependency changes and test restart reconstruction from latest snapshot.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 24. IE-024 — Verified procedure reuse

**P2 · phase 3 · PARTIAL · Planner**

Promote successful workflows into versioned reusable procedures only after independent evaluation.

Acceptance: A failed or untested attempt cannot silently become a default procedure.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemory.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewRecoveryMemory.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemoryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRecoveryProcedureQualificationTest.kt`

Remaining gap: Existing replay qualification binds version/schema/environment and independent runs; the memory owner now disqualifies recipes with newer unresolved failures. General varied-task reusable procedure qualification remains partial.

Next action: Run the recovery-memory regression suite on the hosted build and extend independent evaluation beyond the current branch-review recovery recipe.

Prerequisites: IE-003, IE-025, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

### Durable task state

#### 25. IE-025 — Stable task identity

**P0 · phase 0 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel**

Keep one logical task ID across messages, retries, providers, workers, and application restarts.

Acceptance: A restart creates a new attempt without creating an unrelated task.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContinuity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservations.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestDispatchContext.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservationsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerTest.kt`

Remaining gap: This continuation: Stable root hash derives from existing accepted turn key; retries have separate attempts and children retain the accepted objective version. No new lifecycle owner or cross-device fencing authority. Remaining: Task binding survives GitHub continuation/restart in source; full process-death and ordinary-route identity qualification is outstanding.

Next action: Exercise restart fixtures showing the same task ID and distinct attempt IDs.

Prerequisites: None.

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 26. IE-026 — Attempt lineage

**P1 · phase 1 · PARTIAL · Task kernel**

Record parent attempt, triggering event, objective version, worker, and ownership epoch.

Acceptance: All nine captured attempts can be attributed to their five original requests.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservations.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestDispatchContext.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservationsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerTest.kt`

Remaining gap: This continuation: Content-free lineage now covers approved ordinary/child runner and model invocation paths. Old restored receipts are not relabelled. Historical diagnostics and every adapter still need reconciliation. Remaining: Attempt/checkpoint identities and worker context exist; all captured diagnostic attempts have not been reconciled to original requests with one mandatory parent-trigger-objective lineage schema.

Next action: Complete lineage attribution and verify the captured nine-attempt/five-request acceptance fixture.

Prerequisites: None.

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 27. IE-027 — Canonical transitions

**P0 · phase 1 · PARTIAL · Task kernel**

Centralize legal lifecycle transitions in a deterministic task state machine.

Acceptance: Illegal transitions fail before effects and retain a diagnostic reason.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycleTest.kt`

Remaining gap: Durable transitions reject conflicting updates, while lifecycle projection is separate; there is no single demonstrated transition authority across every worker and route.

Next action: Centralize effect admission against legal transitions and retain rejected transition diagnostics.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 28. IE-028 — Transactional checkpoints

**P0 · phase 1 · PARTIAL · Task kernel**

Commit task state, evidence pointers, budgets, and the next action atomically.

Acceptance: Process termination between writes cannot create a half-accepted checkpoint.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchCheckpoint.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryStateStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchJournalTest.kt`

Remaining gap: Checkpoint journals and immutable payloads are used, but a global atomic state/evidence/budget/next-action transaction spanning Android and Gateway is not established.

Next action: Define one commit envelope or recoverable journal transaction and inject process termination between every persistence boundary.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 29. IE-029 — Operation outbox

**P1 · phase 1 · PARTIAL · Task kernel**

Persist the exact intended operation and identifier before dispatching an external action.

Acceptance: Crash recovery can distinguish never-dispatched work from uncertain remote outcomes.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchCheckpoint.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOperationOutcome.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchJournalTest.kt`

Remaining gap: Planned/dispatched/result batch records and unknown-outcome handling exist; a universal operation outbox across all effectful adapters is not implemented.

Next action: Unify dispatch intent/outcome records and test never-dispatched versus uncertain recovery.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 30. IE-030 — Ownership fencing

**P0 · phase 1 · PARTIAL · Task kernel**

Use leases and increasing fence numbers to prevent old workers committing after takeover.

Acceptance: A stale phone or Gateway worker cannot overwrite newer task state.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryStateStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournalTest.kt`

Remaining gap: Local ownership and durable version guards exist; stale simultaneous phone and Gateway ownership has not been qualified as one shared fence.

Next action: Bind every effect and checkpoint write to the current ownership epoch and test stale workers.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 31. IE-031 — Versioned state updates

**P1 · phase 1 · PARTIAL · Task kernel**

Use compare-and-swap task versions to reject conflicting concurrent updates.

Acceptance: Two workers cannot independently advance the same task version.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryStateStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournalTest.kt`

Remaining gap: Journal conflict/version checks exist; compare-and-swap semantics across all persistence providers are not proven.

Next action: Use expected version at each task-state write and exercise competing-worker advancement.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 32. IE-032 — Independent state dimensions

**P0 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel**

Track execution, acceptance, user waiting, delivery, and remote-effect certainty separately.

Acceptance: A delivered error report does not appear as a completed user objective.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOperationOutcome.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurement.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycleTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurementTest.kt`

Remaining gap: Execution outcome, accepted criteria, waits and delivery are separate in the GitHub reporting path; cross-route presentation requires qualification.

Next action: Verify delivered-error, waiting-memory and uncertain-effect fixtures never report objective completion.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 33. IE-033 — Durable choice objects

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel**

Persist each question, valid options, task binding, answer, and applicability version.

Acceptance: A choice survives process death and cannot answer an incompatible later task.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDecisionWaitClock.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPendingApproval.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDecisionWaitClockTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskPersistenceTest.kt`

Remaining gap: Bound task/revision choice persistence exists; complete Room/UI process-death behavior is not executed by portable tests.

Next action: Run durable pending-choice restart and incompatible-later-task rejection through the UI dispatcher.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 34. IE-034 — Immutable source payloads

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel**

Store large evidence bodies once, by digest, and pin bodies needed by active checkpoints or uncertain operations.

Acceptance: Checkpoint restoration verifies and retrieves required bodies despite cache eviction.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryStateStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSavedViewStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedViewRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPinnedSavedViewStoreTest.kt`

Remaining gap: Content digests, encrypted persisted saved bodies and source pins exist; active retention plus query-body restart is under test this run.

Next action: Verify exact payload restoration, deletion and capacity eviction without granting new remote authority.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 35. IE-035 — Snapshot replay

**P1 · phase 1 · PARTIAL · Task kernel**

Rebuild materialized task views from bounded snapshots plus later events.

Acceptance: Replayed state equals live state for the defined deterministic fixture suite.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchCheckpoint.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolReplayPreparation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolReplayPreparationTest.kt`

Remaining gap: Deterministic journal and replay helpers exist; one end-to-end snapshot/event replay equivalence suite across all task state has not been demonstrated.

Next action: Add deterministic replay equivalence for the declared task-state boundary and fault positions.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 36. IE-036 — Schema evolution

**P1 · phase 1 · PARTIAL · Task kernel**

Version task records and migrate them without silently discarding legacy pending work.

Acceptance: Supported old checkpoints resume or report an explicit recoverable incompatibility.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryStateStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSavedViewStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournal.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedViewRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournalTest.kt`

Remaining gap: Versioned persisted records and exact legacy saved-view restore exist; all pending operation schema migrations lack a single supported-version matrix.

Next action: Declare supported checkpoint migrations and verify old pending work resumes or yields a typed recoverable incompatibility.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

### Recovery and continuation

#### 37. IE-037 — Resume admission

**P0 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Check deadlines, required choices, permissions, and pending effects before expensive preparation.

Acceptance: The expired-review fixture performs no model or tool work before identifying the blocker.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimitsTest.kt`

Remaining gap: The repository performs accepted deadline admission before GitHub preparation; exact full UI/resume integration was not run here.

Next action: Execute expired-review fixtures asserting zero model, discovery and tool dispatch before the blocker.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 38. IE-038 — Budget epochs

**P0 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Create a new authorized time-window version while preserving call debt and completed work.

Acceptance: A permitted extension changes the deadline exactly once and preserves consumed allowance.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCallBudgetCheckpoint.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCallBudgetCheckpointTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimitsTest.kt`

Remaining gap: Explicit deadline renewal is bounded and call debt persists; exact full-process renewal qualification remains outstanding.

Next action: Verify a permitted epoch is applied once and does not reset used total calls.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 39. IE-039 — Correct resume target

**P0 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Resume the next unmet dependency instead of restarting discovery or the whole conversation.

Acceptance: Saved completed reads are reused unless their freshness rules require refresh.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshness.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshnessTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusEvidenceRecoveryTest.kt`

Remaining gap: Continuation schedules unmet criteria and freshness checks reuse compatible evidence; all acceptance fixtures need current-head qualification.

Next action: Exercise resumptions that retain completed reads and acquire only the first unresolved dependency.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 40. IE-040 — Blocker suppression

**P0 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Deduplicate retries with the same blocker fingerprint until a relevant condition changes.

Acceptance: The three expired resumes collapse into one actionable waiting state.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimitsTest.kt`

Remaining gap: Expired-checkpoint fingerprints and retained wait state suppress repeated identical blockers in source; full three-resume fixture is not run here.

Next action: Run repeated-expired-resume fixture and verify one actionable waiting state.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 41. IE-041 — Idempotent actions

**P1 · phase 2 · PARTIAL · Task kernel and execution broker**

Use provider idempotency keys where supported and stable operation identities everywhere.

Acceptance: Repeated delivery of an operation does not create duplicate effects in supported adapters.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubApprovalBinding.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOperationOutcome.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubApprovalBindingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournalTest.kt`

Remaining gap: Native GitHub operation identity and approval binding exist; idempotency coverage differs by external adapter and must be declared.

Next action: Require stable IDs for supported effects and qualify duplicate delivery on each declared adapter.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 42. IE-042 — Uncertain-outcome reconciliation

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Inspect remote state after an interrupted mutation before deciding whether to retry it.

Acceptance: Network loss after a successful write does not cause an unexamined duplicate write.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayOutcomeRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOperationOutcome.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayOutcomeRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentationTest.kt`

Remaining gap: This continuation: Restored the explicit uncertain-writes-must-not-be-repeated instruction for pending output tool checkpoints without changing observed-read preservation or terminal outcome. Remaining: Unknown outcomes are separated from never-dispatched failures and reconciliation gates exist; live network-loss-after-write qualification is outstanding.

Next action: Run fault-injected write/reconcile fixtures and ensure no unexamined retry is admitted.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 43. IE-043 — Typed recovery policies

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Map transport, schema, prerequisite, permission, budget, and verification failures to distinct recovery actions.

Acceptance: Deterministic argument errors do not enter transport retry loops.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTaskRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTransportRecovery.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTaskRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairRunnerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadRetryTest.kt`

Remaining gap: Typed transport, argument, admission and uncertain-effect recovery have separate gates; full adapter matrix is not qualified here.

Next action: Run deterministic-invalid versus transient-transport fixtures for every supported execution route.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 44. IE-044 — Network continuation

**P0 · phase 2 · PARTIAL · Task kernel and execution broker**

Reconnect with durable cursors and preserve acknowledged work across phone or Gateway disconnection.

Acceptance: Reconnect retrieves only missed events and unfinished work.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayOutcomeRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubOutputContinuationSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayTransportResumeRoutingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubOutputContinuationSessionTest.kt`

Remaining gap: Gateway and saved-output continuation paths retain IDs and unfinished work; reconnect behavior across all streaming adapters is not uniformly qualified.

Next action: Verify last-event replay and unfinished-operation recovery under transport disconnection.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 45. IE-045 — Cancellation propagation

**P1 · phase 2 · PARTIAL · Task kernel and execution broker**

Carry cancellation through model requests, tools, workers, audio, queues, and delivery.

Acceptance: Cancellation acknowledges physical worker retirement or explicitly records an uncertain remainder.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayOutcomeRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOperationOutcome.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/DurablePromptQueue.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayOutcomeRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchJournalTest.kt`

Remaining gap: Coroutine cancellation and uncertain outcomes are present; physical retirement acknowledgment for every remote/native child is not established.

Next action: Propagate cancellation through owned workers and persist uncertain remainder until confirmed retirement.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 46. IE-046 — Partial-result preservation

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Retain the last useful answer when a retry fails and annotate the failed attempt separately.

Acceptance: A synthesis failure does not replace useful content with an empty bubble.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTerminalDelivery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTerminalDeliveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubNoEvidenceFinalizationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentationTest.kt`

Remaining gap: This continuation: Terminal warning correction preserves the existing retained-fact path; Android/UI delivery qualification remains pending. Remaining: Retained bounded findings and terminal delivery survive several synthesis failures in source; complete UI publication needs current-head qualification.

Next action: Exercise final synthesis failure after useful content and assert nonempty retained answer with limits.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 47. IE-047 — Recovery rehearsal

**P1 · phase 2 · QUALIFICATION_ONLY · Task kernel and execution broker**

Provide repeatable simulations of process death, corrupted caches, missing services, and interrupted writes.

Acceptance: Recovery behavior is verified on supported Android and Windows execution paths.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContinuity.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/DurableTransitionJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubOutputContinuationSessionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedViewRecoveryTest.kt`

Remaining gap: Portable fixtures cannot qualify Android process death, Room transaction behavior or Windows/Gateway physical execution paths.

Next action: Run recovery rehearsal on supported Android and Windows environments and retain environment-bound receipts.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 48. IE-048 — Actionable recovery controls

**P0 · phase 2 · PARTIAL · Task kernel and execution broker**

Offer the exact next action: answer a choice, extend time, reconnect, retry extraction, or reconcile.

Acceptance: The user can resolve each supported blocker without retyping the original request.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskRecoveryAction.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportRecoveryTest.kt`

Remaining gap: Typed recovery categories and actions exist; every blocker-to-control mapping has not been validated through the current UI.

Next action: Complete control mapping and verify each action preserves original task and current authority.

Prerequisites: IE-025, IE-027, IE-028, IE-032

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

### Budgets and scheduling

#### 49. IE-049 — Distinct resource budgets

**P0 · phase 0 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel resource scheduler**

Track remote calls, local queries, model tokens, time, and memory separately while preserving any accepted total ceiling.

Acceptance: New accounting cannot silently expand an existing 32-call or time allowance.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBudgetPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCallBudgetFence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadWorkBudget.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolProgressAndBudgetTest.kt`

Remaining gap: Distinct calls, result bytes, context and time controls share accepted ceilings in the current paths; full delegated accounting qualification remains open.

Next action: Run the 32-call fixture and nested-worker bounds without increasing existing total allowance.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 50. IE-050 — Deadline semantics

**P0 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel resource scheduler**

Record whether a time limit includes waiting, queueing, and suspended periods.

Acceptance: Preset text, UI counters, and runtime enforcement use the same accepted definition.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDecisionWaitClock.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurement.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDecisionWaitClockTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimitsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurementTest.kt`

Remaining gap: Relative active-time and absolute deadline policy exists with wait accounting; UI text/counter parity requires device qualification.

Next action: Verify presets, displayed counters and enforcement against the same accepted deadline semantics.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 51. IE-051 — Completion reserve

**P0 · phase 2 · PARTIAL · Task kernel resource scheduler**

Reserve capacity for claim validation, final composition, delivery, and required cleanup before exploration.

Acceptance: The 32-call fixture still produces its supported answer when acquisition stops.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChecklistBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadWorkBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProofObligationsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusPlanningBudgetTest.kt`

Remaining gap: Acquisition reserves verification/final work and bounded explanations; the original captured 32-call trace is unavailable, so fixture success is not exact historical replay.

Next action: Exercise supported-answer publication after acquisition reaches its ceiling, preserving truthful missing evidence.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 52. IE-052 — Adaptive context reserve

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel resource scheduler**

Budget the expected next tool result and answer size before admitting another model round.

Acceptance: Supported context-limit fixtures compact or project before provider rejection.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSchemaBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/PreparedContextBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSchemaBudgetTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurnTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetServiceTest.kt`

Remaining gap: Prepared context and output/result reservations exist; model-specific context-limit behavior requires adapter qualification.

Next action: Run supported tokenizer/provider capacity fixtures with projection before physical dispatch.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 53. IE-053 — Fair scheduling

**P1 · phase 2 · PARTIAL · Task kernel resource scheduler**

Schedule independent tasks fairly while prioritizing interactive work over optional background indexing.

Acceptance: Long indexing jobs do not starve chat, cancellation, or playback control.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/JavaHeapWorkGate.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/DurablePromptQueue.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/JavaHeapWorkGateTest.kt`

Remaining gap: Queueing and heap admission exist; bounded-latency fairness among indexing, chat, cancellation and playback is not proven by a shared scheduler policy.

Next action: Define interactive priorities and run starvation/latency fixtures under long indexing load.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 54. IE-054 — Resource reallocation

**P1 · phase 2 · PARTIAL · Task kernel resource scheduler**

Move unspent scheduler reservations toward unresolved high-value criteria within the accepted ceilings.

Acceptance: Status tasks complete required checks before refreshing already answered sections.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubNextActionPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWork.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionContinuation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusRequest.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusCorrectnessTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusPlanningBudgetTest.kt`

Remaining gap: Status continuation focuses unanswered criteria and rejects incompatible reused pages; dynamic value-based allocation across all resources remains partial.

Next action: Prioritize unresolved criteria and qualified aggregate queries before re-observing completed sections.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 55. IE-055 — Cost forecasting

**P1 · phase 2 · PARTIAL · Task kernel resource scheduler**

Estimate the cost of large pagination, source review, and model plans before execution.

Acceptance: Forecasts display known assumptions and stop at the user's accepted ceiling.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBudgetPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadWorkBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurement.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolProgressAndBudgetTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurementTest.kt`

Remaining gap: Known limits and observed usage are exposed; predictive pagination/model-cost forecasts with confidence/unknown assumptions are not a shared production feature.

Next action: Add bounded cost forecasts tied to observed page size and provider usage without treating unknowns as zero.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 56. IE-056 — Budget-preserving delegation

**P1 · phase 2 · PARTIAL · Task kernel resource scheduler**

Reserve child budgets from the parent and return unused capacity atomically.

Acceptance: Parallel workers cannot collectively exceed the parent's accepted allowance.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBudgetScope.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCallBudgetFence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegationOutputBudget.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolProgressAndBudgetTest.kt`

Remaining gap: Nested budgets share caps and output bounds; atomic child reservation/return for every worker dimension is not demonstrated.

Next action: Use parent-owned reservations and qualify competing children plus unused-capacity return.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 57. IE-057 — Per-operation timeouts

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel resource scheduler**

Use operation-specific timeouts and distinguish stalled calls from legitimately long operations.

Acceptance: A hung tool does not monopolize a task's entire remaining window.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundedCheckWait.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/BoundedOkHttpCall.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolProgressAndBudgetTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundedCheckWaitTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/BoundedOkHttpCallTest.kt`

Remaining gap: Per-call/network/watch bounds exist; hung-operation behavior requires exact adapter cancellation qualification.

Next action: Run hanging-call fixtures asserting bounded timeout and retained task reserve.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 58. IE-058 — Budget transparency

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel resource scheduler**

Expose used and remaining resources with units, scope, and missing-data labels.

Acceptance: Null provider usage never appears as zero cost.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentContracts.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurement.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurementTest.kt`

Remaining gap: Usage values remain nullable and work measurement separates available counters; all user-facing money/usage projections have not been qualified.

Next action: Verify missing usage stays unknown across UI, exports and totals.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 59. IE-059 — User budget preferences

**P1 · phase 2 · PARTIAL · Task kernel resource scheduler**

Support durable task-class defaults and explicit exceptions without silently relaxing hard limits.

Acceptance: A stored preference applies only within its recorded account and task scope.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBudgetPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBudgetPolicyTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournalTest.kt`

Remaining gap: Per-run configured/accepted limits persist; reusable account-and-task-scoped budget preference objects with explicit inheritance are not established.

Next action: Persist preference provenance and scope, validate current authorization before applying it.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 60. IE-060 — Backpressure

**P1 · phase 2 · PARTIAL · Task kernel resource scheduler**

Bound queues and admission by actual worker capacity, memory, and downstream throughput.

Acceptance: Overload produces a recoverable queued or deferred state instead of uncontrolled growth.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/JavaHeapWorkGate.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/queue/DurablePromptQueue.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsStressTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/JavaHeapWorkGateTest.kt`

Remaining gap: Queue/heap/result capacities bound several subsystems; end-to-end pressure across remote queues, events and artifacts is not one proven contract.

Next action: Define queue admission/deferred outcomes and test sustained overload without unbounded growth.

Prerequisites: IE-003, IE-025, IE-028

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

### Persistent tool intelligence registry

#### 61. IE-061 — Complete external inventory

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker tool registry**

Keep the full tool catalog outside model context, scoped by profile and connected account.

Acceptance: The model can locate an available capability without receiving every schema each round.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAcquisition.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/UniversalToolRegistry.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalogTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAcquisitionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/UniversalToolRegistryTest.kt`

Remaining gap: Production registry retains inventory while model gets progressive schemas; supported connector/provider inventory completeness needs current-head qualification.

Next action: Run catalog discovery with all relevant capabilities available but schemas omitted from the initial prompt.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 62. IE-062 — Stable capability identities

**P1 · phase 2 · PARTIAL · Execution broker tool registry**

Assign capability IDs independent of display names and provider aliases.

Acceptance: Renamed tools preserve compatible history without routing to another account.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractFingerprint.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractIdentity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/UniversalToolRegistry.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractFingerprintTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractIdentityTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/UniversalToolRegistryTest.kt`

Remaining gap: Connection-qualified identity and schema fingerprints exist; rename compatibility across every adapter cannot be inferred from display aliases.

Next action: Bind stable capability/connection IDs through history and qualify aliases after renames without cross-account routing.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 63. IE-063 — Schema fingerprints

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker tool registry**

Version exact input contracts, provider adaptations, and semantic capability mappings.

Acceptance: A changed schema invalidates only affected prepared contracts.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CompiledToolContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAcquisition.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractFingerprint.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CompiledToolContractTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurnTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractFingerprintTest.kt`

Remaining gap: Prepared contracts use structural fingerprints; selective invalidation across real provider catalogs remains unqualified.

Next action: Change one schema and assert unrelated prepared contracts remain valid while the affected one is rejected.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 64. IE-064 — Action-level loading

**P0 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker tool registry**

Load compact schemas for the current action instead of broad multi-action definitions.

Acceptance: Required actions fit the supported context without pruning essential tools.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchema.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSchemaBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAdmission.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationArguments.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchemaTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSchemaBudgetTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubStatusCatalogTest.kt`

Remaining gap: Current-source compact schemas retain the original 2766-token allowance and equivalent cursor/remote exclusions without duplicated field maps. Action-level schema projection/admission now omits the optional saved-query contract from initial reads and hydrates it through discover_available_tools with action=saved_query. Full authorized definitions retain the typed query. Portable checks cover query constraints and the existing schema budgets; full catalog/planner and provider execution remain unqualified.

Next action: Run full Android catalog/planner fixtures and provider selection of saved_query; retain the original wire-context limits and live authorization checks.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 65. IE-065 — Capability-state separation

**P1 · phase 2 · PARTIAL · Execution broker tool registry**

Distinguish installed, discovered, authorized, reachable, advertised, and execution-qualified states.

Acceptance: A discovered tool is never shown as successfully tested without execution evidence.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/UniversalToolRegistry.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAuthorizedCatalog.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityConformance.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityReadiness.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityConformanceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityReadinessTest.kt`

Remaining gap: GitHub readiness and observed conformance are separate; all connectors do not yet share the complete discovered/authorized/reachable/advertised/qualified state model.

Next action: Persist route-scoped state dimensions and reject qualification without execution evidence.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 66. IE-066 — Event-driven refresh

**P1 · phase 2 · PARTIAL · Execution broker tool registry**

Refresh catalogs on schema, account, permission, configuration, or explicit staleness changes.

Acceptance: Stable ordinary tasks avoid repeated full discovery while revoked access takes effect.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAcquisition.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/McpCatalogStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/CatalogRefreshWindow.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAcquisitionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/McpCatalogStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository/CatalogRefreshWindowTest.kt`

Remaining gap: Catalog caches and freshness windows avoid some duplicate work; event-driven credential/schema/connection invalidation is not demonstrated universally.

Next action: Wire known account/catalog events to scoped invalidation and preserve immediate revocation checks.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 67. IE-067 — Contract examples

**P1 · phase 2 · PARTIAL · Execution broker tool registry**

Retain validated positive examples and known invalid argument patterns for each capability.

Acceptance: Examples use current schemas and contain no credentials or cross-account data.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentValidator.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationArguments.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentDiagnosticsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationToolTest.kt`

Remaining gap: Native descriptions, schema alternatives and repair examples exist; versioned schema-validated examples for every connector action are incomplete.

Next action: Validate contract examples against their current fingerprints and omit private/account-specific values.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 68. IE-068 — Task capability coverage

**P0 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker tool registry**

Check that each executable plan node has an available tool or an explicit fallback.

Acceptance: A task cannot start a source-review plan with every source-read capability pruned.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSchemaBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAdmission.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryReadiness.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubStatusCatalogTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityReadinessTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryReadinessTest.kt`

Remaining gap: Task-required capability admission guards source-read pruning; full catalog/provider matrix remains unqualified.

Next action: Exercise review tasks with constrained context and assert at least one authorized source acquisition path survives.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 69. IE-069 — Route performance history

**P1 · phase 2 · PARTIAL · Execution broker tool registry**

Track measured reliability and latency by capability, provider, version, and environment.

Acceptance: Routing choices cite sufficient recent observations or remain explicitly uncalibrated.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RouteCapabilityCache.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceRoutePolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntelligenceLevel.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/RouteCapabilityCacheTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceRoutePolicyTest.kt`

Remaining gap: Capability observations and route policy exist; sufficient recent version/environment-qualified performance history is not a mandatory routing input.

Next action: Record outcome/latency/cost observations with tool/model/environment versions and expose uncalibrated choices.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 70. IE-070 — Prerequisite registry

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker tool registry**

Describe required resource IDs, permissions, revisions, fixtures, and cleanup obligations.

Acceptance: Missing inputs become planned dependencies before a conformance call is dispatched.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestFixtures.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestPrerequisites.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestWorkflowJobs.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestPrerequisitesTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestWorkflowJobsTest.kt`

Remaining gap: Native conformance prerequisites and fixture dependencies are planned; live permissions, cleanup and every adapter's prerequisites remain unqualified.

Next action: Run missing-ID/permission/fixture scenarios before conformance dispatch.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 71. IE-071 — Discovery deduplication

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker tool registry**

Reuse equivalent discoveries across rounds while retaining current permission checks.

Acceptance: Repeated unchanged checks-schema discovery is absent from the status replay.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchema.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAcquisition.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusRequest.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchemaTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubStatusCatalogTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAcquisitionTest.kt`

Remaining gap: Versioned discovery and acquired schemas are reusable; the exact captured repeated checks-schema trace is unavailable.

Next action: Run synthetic unchanged discovery replay asserting one acquisition per compatible catalog identity.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 72. IE-072 — Registry inspection

**P1 · phase 2 · PARTIAL · Execution broker tool registry**

Offer searchable capability details, last qualification, availability cause, and refresh controls.

Acceptance: Users can explain why a capability is unavailable without reading raw logs.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogDiagnostics.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogNoticePresentation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityAnswer.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalogTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogDiagnosticsTest.kt`

Remaining gap: Searchable inventory and typed diagnostics are surfaced; user-facing inspection of every unavailable capability's cause is not complete.

Next action: Add concise capability detail states linked to current account/permission/schema observations.

Prerequisites: IE-003, IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

### Tool execution contracts

#### 73. IE-073 — Typed result envelopes

**P0 · phase 1 · PARTIAL · Execution broker**

Return outcome, effect certainty, evidence reference, completeness, cursor, and timestamps consistently.

Acceptance: Every adapter passes shared envelope conformance fixtures.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentContracts.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolResultEnvelope.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOperationOutcome.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolResultEnvelopeTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationToolTest.kt`

Remaining gap: This continuation: Added typed TASK_EXCLUSION_BLOCKED undispatched precheck result classification for explicit accepted native tool exclusions. Remaining: Shared AgentToolResult and native GitHub envelopes exist; universal adapter conformance including effect certainty and freshness is not qualified.

Next action: Run the shared envelope fixtures against each supported connector and transport adapter.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 74. IE-074 — Exact schema validation

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker**

Validate proposed arguments against the admitted schema before external dispatch.

Acceptance: No schema-invalid call reaches a connector in the regression suite.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CompiledToolContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentValidator.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationArguments.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CompiledToolContractTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentNormalizationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairRunnerTest.kt`

Remaining gap: Physical dispatch admission validates compiled schemas plus native rules; all adapter direct callback paths require exact current-head qualification.

Next action: Verify invalid schema calls never reach any supported connector, including direct and restored invocations.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 75. IE-075 — Business-rule validation

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker**

Check task scope, immutable target, account, prerequisites, and action semantics beyond JSON shape.

Acceptance: A schema-valid request cannot use the wrong repository or unauthorized action.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationArguments.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryInput.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/GitHubAuthorizationBoundary.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundRepositoryToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/GitHubAuthorizationBoundaryTest.kt`

Remaining gap: Repository/action/revision/authorization preconditions are wired to native execution; live cross-account behavior is not exercised here.

Next action: Run schema-valid wrong-target and revoked-authority fixtures at dispatch time.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 76. IE-076 — Bounded argument repair

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker**

Repair invalid fields from observed contracts with a limited number of attempts.

Acceptance: A repeated deterministic field error terminates with a precise repair requirement.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentValidator.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentDiagnosticsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairRunnerTest.kt`

Remaining gap: Bounded repairs and identical rejection reuse prevent deterministic retry loops in source; full provider interaction remains unqualified.

Next action: Run repeated malformed proposals and assert typed bounded stop without transport retry.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 77. IE-077 — Typed failure taxonomy

**P0 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker**

Separate empty results, missing input, waiting, denial, truncation, unsupported operations, and technical errors.

Acceptance: Saved baseline choices no longer count as failed tool execution.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOperationOutcome.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPendingApproval.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurement.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycleTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurementTest.kt`

Remaining gap: Waits, precheck rejection, dispatch outcomes and memory wait are distinct; full report/UI behavior requires qualification.

Next action: Verify saved baseline/user/memory waits do not increment failed-tool or completed-objective counts.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 78. IE-078 — Atomic target binding

**P0 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker**

Bind repository ID, connection, PR, base/head SHAs, and source receipts in one transaction.

Acceptance: Successful PR resolution satisfies source prerequisites while current authorization and freshness remain enforced.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextBundle.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundRepositoryToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskBindingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskPersistenceTest.kt`

Remaining gap: Latest PR/source binding persists observed repository and revisions without bypassing live authority; whole runner/store gate remains unqualified.

Next action: Run latest PR resolution plus direct pinned read after restart with changed-account rejection.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 79. IE-079 — Host-side read recipes

**P1 · phase 2 · PARTIAL · Execution broker**

Implement common multi-read operations as deterministic bounded workflows with constituent receipts.

Acceptance: A repository status snapshot preserves each source's scope and partial failures.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligentToolBatch.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusEvidence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusRequest.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusCorrectnessTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusPlanningBudgetTest.kt`

Remaining gap: Native status recipes and bounded batches retain scoped results; general host-side multi-source read recipes are not available to every task domain.

Next action: Expose deterministic scoped snapshot recipes with each source's partial failure and observation identity.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 80. IE-080 — Safe read concurrency

**P1 · phase 2 · PARTIAL · Execution broker**

Run independent reads concurrently under shared resource and dependency limits.

Acceptance: Independent failures do not cancel useful sibling observations without cause.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligentToolBatch.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchPlan.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolBatchJournalTest.kt`

Remaining gap: Independent batch work is supported; sibling isolation and resource-bounded concurrency require full connector qualification.

Next action: Test independent failures without cancellation of useful siblings and respect shared budgets.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 81. IE-081 — Write serialization

**P1 · phase 2 · PARTIAL · Execution broker**

Serialize conflicting writes by resource and expected revision.

Acceptance: Concurrent edits cannot silently overwrite another worker's newer change.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubApprovalBinding.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundRepositoryToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionJournalTest.kt`

Remaining gap: Native expected revision checks and journals protect writes; serialization of all conflicting effects across phone/Gateway remains incomplete.

Next action: Use target-scoped effect locks plus current expected revision and test competing worker writes.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 82. IE-082 — Transport cancellation

**P1 · phase 2 · PARTIAL · Execution broker**

Define cancellation support and late-response handling for every adapter.

Acceptance: Cancelled operations retain a clear confirmed, uncertain, or completed effect state.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayOutcomeRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubOperationOutcome.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/BoundedOkHttpCall.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayOutcomeRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/BoundedOkHttpCallTest.kt`

Remaining gap: Typed uncertain/completed outcomes exist; transport retirement and certainty need per-adapter fault qualification.

Next action: Inject cancellation before dispatch, during transport and after server effect with explicit retained certainty.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 83. IE-083 — Executor contract parity

**P1 · phase 2 · QUALIFICATION_ONLY · Execution broker**

Test Android, Gateway, native, and MCP adapters against shared logical fixtures.

Acceptance: The same authorized operation has equivalent semantics across supported routes.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityConformance.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityConformanceTest.kt`

Remaining gap: Shared semantics exist, but portable tests do not prove equivalent direct/API/Gateway transport behavior and deployed versions.

Next action: Run the same authorized operation fixture across supported executors and compare scope/outcomes/receipts.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 84. IE-084 — Tool response validation

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Execution broker**

Check returned shape and semantic invariants before admitting data as evidence.

Acceptance: Malformed success responses do not satisfy acceptance criteria.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationBoundary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadValidation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRunAcceptance.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationBoundaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRunAcceptanceTest.kt`

Remaining gap: Shape, inventory and native evidence validation guard acceptance; all adapter success-envelope variants remain unqualified.

Next action: Run malformed-success fixtures that cannot satisfy source/criteria merely by returning HTTP success.

Prerequisites: IE-003, IE-025, IE-061

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

### Evidence processing and pagination

#### 85. IE-085 — Host fragment reconstruction

**P0 · phase 1 · PARTIAL · Evidence service**

Reassemble saved JSON fragments in the host and expose semantic records to the model.

Acceptance: The 6,682-fragment fixture is processed without thousands of reasoning turns.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchema.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuerySchemaTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryFacadeTest.kt`

Remaining gap: Exact retained JSON is bounded, compressed and locally queryable without replay. A synthetic 6,682-record payload is processed in one local query. The original 6,682-fragment diagnostic fixture and provider selection of this path remain unqualified.

Next action: Run facade and hosted tests, then replay the exact diagnostic fixture and measure model-turn avoidance through real dispatch.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Current portable query/schema/discovery receipt: docs/repairs/evidence/intelligence-engine-8-2026-12-06/tool-contracts/receipt.json (37 scoped checks, including the query suite, schema-budget assertions, discovery reconciliation and failure presentation). Full catalog/planner and facade auth/budget execution, Android/provider execution and the original diagnostic replay are not locally qualified.

#### 86. IE-086 — Typed evidence queries

**P0 · phase 2 · IMPLEMENTED_THIS_RUN · Evidence service**

Query retained payloads by fields, record IDs, filters, and bounded projections.

Acceptance: A requested check status is retrievable without serially reading unrelated JSON fragments.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationArguments.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchema.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuerySchemaTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryFacadeTest.kt`

Remaining gap: Optional typed view_query is retained in the full authorized contracts of all six allowed read tool families and issued-view execution. Initial and ordinary action schemas expose cursor-only recovery; discovery action=saved_query hydrates the cursor-plus-query contract without remote selectors. Exact scalar filters, escaped pointers, projections, count_only and query-bound continuations are implemented. Full Android facade/provider execution is pending qualification.

Next action: Run GitHubSavedEvidenceQueryFacadeTest and the schema/query regressions in hosted gates, including live authorization and cumulative budget enforcement.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Current portable query/schema/discovery receipt: docs/repairs/evidence/intelligence-engine-8-2026-12-06/tool-contracts/receipt.json (37 scoped checks, including the query suite, schema-budget assertions, discovery reconciliation and failure presentation). Full catalog/planner and facade auth/budget execution, Android/provider execution and the original diagnostic replay are not locally qualified.

#### 87. IE-087 — Deterministic aggregation

**P0 · phase 2 · PARTIAL · Evidence service**

Compute counts, latest attempts, failure groups, and coverage in ordinary code.

Acceptance: Aggregates reconcile exactly to their retained source records.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCheckSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSemanticSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchema.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCheckSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSemanticSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuerySchemaTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryFacadeTest.kt`

Remaining gap: Saved-query matched counts are exact over the captured array and independent of projection completeness. Latest-attempt CI aggregation is implemented by the CI owner. Universal cross-adapter aggregation and remote completeness remain unqualified.

Next action: Run query and CheckSummary suites with current production integration; qualify aggregate coverage only against retained records and explicit remote pagination.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Current portable query/schema/discovery receipt: docs/repairs/evidence/intelligence-engine-8-2026-12-06/tool-contracts/receipt.json (37 scoped checks, including the query suite, schema-budget assertions, discovery reconciliation and failure presentation). Full catalog/planner and facade auth/budget execution, Android/provider execution and the original diagnostic replay are not locally qualified.

#### 88. IE-088 — Cursor domains

**P0 · phase 2 · PARTIAL · Evidence service**

Keep remote API cursors, local payload offsets, and UI pagination as different types.

Acceptance: No adapter accepts a cursor from a different domain or query.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationBoundary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSourcePages.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchema.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationBoundaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuerySchemaTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryFacadeTest.kt`

Remaining gap: sq1 continuations bind tool, issued view, account scope, repository, observed revision/selectors, source body and query identity. Host negative fixtures reject drift and cross-domain input; full facade and universal adapter qualification remain pending.

Next action: Run facade dispatch negatives and inventory other adapters for cursor-domain acceptance; never infer remote completeness from a local query page.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Current portable query/schema/discovery receipt: docs/repairs/evidence/intelligence-engine-8-2026-12-06/tool-contracts/receipt.json (37 scoped checks, including the query suite, schema-budget assertions, discovery reconciliation and failure presentation). Full catalog/planner and facade auth/budget execution, Android/provider execution and the original diagnostic replay are not locally qualified.

#### 89. IE-089 — Collection identity

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Evidence service**

Bind pagination to account, query, ordering, revision, and snapshot semantics; detect drift in mutable collections.

Acceptance: Changed filters or ordering cannot silently produce a falsely complete collection.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationBoundary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubInventoryQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPullRequestQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusEvidence.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationBoundaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryTest.kt`

Remaining gap: Traversal identity includes native query filters/order and saved query/body identity; live provider ordering drift is not qualified here.

Next action: Run reordered/filtered collection fixtures ensuring incompatible traversals cannot compose completeness.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 90. IE-090 — Coverage proofs

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Evidence service**

Record unique observed items, known or unknown totals, duplicates, gaps, and termination evidence.

Acceptance: Partial collections remain visibly partial even when individual pages succeed.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedReadProgress.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationBoundary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubInventoryObservation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSourceReadCoverage.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedReadProgressTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubPaginationRuntimeResumeTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSourceReadCoverageTest.kt`

Remaining gap: Remote collection coverage and model source delivery are distinct and bounded; all collection adapters require qualification.

Next action: Verify gaps, duplicates and terminal reasons against declared totals and preserve partial status.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 91. IE-091 — Immutable read reuse

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Evidence service**

Cache immutable blobs and qualified task-local reads by full source identity.

Acceptance: Identical immutable reads reuse evidence without fabricating fresh observations.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadReference.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryStateStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSavedViewStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPinnedSavedViewStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshnessTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSavedViewObservationTest.kt`

Remaining gap: Immutable saved bodies and observation links are reused without refreshing acquisition time; deletion/retention integration remains unqualified.

Next action: Run repeated pinned read and saved query fixtures with unchanged original observation provenance.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 92. IE-092 — Freshness by decision

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Evidence service**

Refresh only fields whose age or upstream change can affect the current decision.

Acceptance: An unchanged PR inventory is not refreshed on every local saved-page read.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceRoutePolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshness.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadFreshnessTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSavedViewObservationTest.kt`

Remaining gap: Saved cursor reads are local and retain source timestamps; decision-specific remote freshness remains independently enforced.

Next action: Assert local saved queries never dispatch status/PR refresh while mutating decisions still require fresh evidence.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 93. IE-093 — Compact provenance

**P1 · phase 2 · PARTIAL · Evidence service**

Carry source offsets, hashes, revision, and observation time through every projection.

Acceptance: A final claim can be expanded to its original supporting record.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceLink.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceOrigin.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSources.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchema.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceLinkTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSourcesTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuerySchemaTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryFacadeTest.kt`

Remaining gap: Saved queries carry exact source pointers, body hash, revision/selector/scope identity and original observation envelope without advancing legacy source coverage. Final-claim expansion across all answer routes remains incomplete.

Next action: Qualify original-record expansion at final citations, retaining observation-time provenance and explicit gaps.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Current portable query/schema/discovery receipt: docs/repairs/evidence/intelligence-engine-8-2026-12-06/tool-contracts/receipt.json (37 scoped checks, including the query suite, schema-budget assertions, discovery reconciliation and failure presentation). Full catalog/planner and facade auth/budget execution, Android/provider execution and the original diagnostic replay are not locally qualified.

#### 94. IE-094 — Record-aware result limits

**P0 · phase 2 · PARTIAL · Evidence service**

Bound responses by semantic records and bytes rather than arbitrary string fragments.

Acceptance: Truncation never splits an item without an explicit continuation contract.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSourcePages.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubActionSchema.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsContinuationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViewsQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQuerySchemaTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubSavedEvidenceQueryFacadeTest.kt`

Remaining gap: Saved queries bound responses by whole records or explicit field projections; oversized records fail locally with a capacity error. Exact counts and captured-record delivery are separate. Broader record-aware defaults and full facade/context integration remain unqualified.

Next action: Run full facade and context delivery regressions, then extend record-aware selection to other result shapes without splitting records silently.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Current portable query/schema/discovery receipt: docs/repairs/evidence/intelligence-engine-8-2026-12-06/tool-contracts/receipt.json (37 scoped checks, including the query suite, schema-budget assertions, discovery reconciliation and failure presentation). Full catalog/planner and facade auth/budget execution, Android/provider execution and the original diagnostic replay are not locally qualified.

#### 95. IE-095 — Evidence contradiction graph

**P1 · phase 2 · PARTIAL · Evidence service**

Track incompatible observations and whether newer evidence supersedes or merely differs from older evidence.

Acceptance: Conflicting check results are resolved by attempt and revision, not arrival order alone.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCheckSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceRevisionGuard.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusEvidence.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCheckSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceRevisionGuardTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusCorrectnessTest.kt`

Remaining gap: Attempt/revision-aware CI logic is being strengthened by CI owner; no universal contradiction graph across all evidence types exists.

Next action: Persist conflicting observations with explicit resolution policy and avoid arrival-order overwrites.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 96. IE-096 — Exportable evidence bundles

**P1 · phase 2 · PARTIAL · Evidence service**

Package source references, bounded originals, coverage, and omissions with generated reports.

Acceptance: A reviewer can reproduce reported aggregates or identify exactly what is missing.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubResultViews.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryStateStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPinnedSavedViewStoreTest.kt`

Remaining gap: Original bodies and diagnostic manifests exist internally; a user export with reproducible aggregates, verified coverage and explicit omissions is not a complete general flow.

Next action: Add export from retained immutable originals with hashes, query recipes, coverage and missing-payload declarations.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

### Repository intelligence

#### 97. IE-097 — Canonical repository identity

**P1 · phase 1 · PARTIAL · Repository evidence adapter**

Prefer provider repository IDs and normalize names without changing their displayed spelling.

Acceptance: Case aliases resolve to one repository while forks remain distinct.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryInput.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryStateStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundRepositoryToolTest.kt`

Remaining gap: Case-normalized names and source/head repository fields avoid several alias/fork confusions; immutable GitHub repository IDs are not mandatory on every stored identity.

Next action: Persist and validate observed repository IDs alongside canonical names while preserving fork distinctions.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 98. IE-098 — Typed revision roles

**P0 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Repository evidence adapter**

Separate installed build, selected branch, PR base, merge base, PR head, tested commit, and release commit.

Acceptance: Revision-role mismatch fixtures are rejected with the exact offending field.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceRevisionGuard.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewCompatibility.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextBundle.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundRepositoryToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceRevisionGuardTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskBindingTest.kt`

Remaining gap: Base/head/installed-build/source roles have explicit comparisons and rejection guards; full role matrix needs current-head qualification.

Next action: Run exact offending-field mismatch fixtures for each role and keep labels in final output.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 99. IE-099 — Pinned source access

**P1 · phase 3 · EXISTING_IMPLEMENTED_UNQUALIFIED · Repository evidence adapter**

Keep direct commit-bound file reads available while indexes are incomplete.

Acceptance: A task can inspect a relevant source file without waiting for full indexing.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewSourceQueue.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSourceReadRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextBundle.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFocusedSourceReadTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSourceReadRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextBundleTest.kt`

Remaining gap: Pinned direct range recipes support source inspection before full indexing; live device/Gateway fallback remains unqualified.

Next action: Run incomplete-index fixtures that inspect observed source paths at the accepted commit.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 100. IE-100 — Coverage dimensions

**P1 · phase 3 · EXISTING_IMPLEMENTED_UNQUALIFIED · Repository evidence adapter**

Display tree, blob, symbol, semantic, dependency, and test coverage independently.

Acceptance: A complete 7,473-path tree cannot imply complete source understanding.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewInventory.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSourceReadCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextProjection.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewInventoryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSourceReadCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextProjectionTest.kt`

Remaining gap: Tree inventory, blob/source ranges and review evidence are distinct in source; the exact 7473-path historical capture is not available for replay.

Next action: Run a complete-tree/partial-source fixture and reject any claim of full source understanding from path count alone.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution.

#### 101. IE-101 — Priority indexing

**P1 · phase 3 · PARTIAL · Repository evidence adapter**

Index changed files, active task paths, dependencies, and tests before cold repository content.

Acceptance: Useful task coverage improves before background index completion.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/RepositorySourcePriority.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryTreeDiscovery.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/RepositorySourcePriorityTest.kt`

Remaining gap: Priority ordering exists; task-level time-to-useful-coverage comparison is not retained.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 102. IE-102 — Incremental indexing

**P1 · phase 3 · PARTIAL · Repository evidence adapter**

Invalidate by blob hash, parser version, and dependency changes rather than rebuilding everything.

Acceptance: Unchanged blobs are reused and changed symbols refresh correctly.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryGraphRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositorySourceIndex.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryGraphTest.kt`

Remaining gap: Blob/tree/parser cache paths exist; exact parser/dependency invalidation matrix needs qualification.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 103. IE-103 — Hybrid source search

**P1 · phase 3 · PARTIAL · Repository evidence adapter**

Combine exact names, lexical search, structural symbols, and semantic retrieval with evidence-backed ranking.

Acceptance: Held-out source-location tasks outperform each single retrieval method.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextRanking.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubContextSymbols.kt`

Behavior tests: No matching behavior test identified.

Remaining gap: Lexical/symbol/reranking components exist; held-out hybrid retrieval improvement is unmeasured.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 104. IE-104 — Caller and impact analysis

**P1 · phase 3 · PARTIAL · Repository evidence adapter**

Expand from changed symbols to callers, configurations, adapters, and relevant tests.

Acceptance: Findings identify supported impact paths and label unresolved lexical links.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/RepositoryGraphSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryGraph.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryGraphTest.kt`

Remaining gap: Graph impact/call references are lexical candidates; resolved symbol/compiler coverage remains limited.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 105. IE-105 — Large-PR partitioning

**P1 · phase 3 · PARTIAL · Repository evidence adapter**

Partition large changes by subsystem, dependency risk, and reviewer capacity.

Acceptance: Coverage reports distinguish inventoried, inspected, reviewed, and tested files.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewSourceQueue.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewWave.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewInventoryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewWaveSessionTest.kt`

Remaining gap: Bounded review waves exist; reviewer-capacity/risk partition comparison remains unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 106. IE-106 — Concurrent branch movement

**P1 · phase 3 · PARTIAL · Repository evidence adapter**

Detect changed heads and selectively invalidate dependent source, checks, and review results.

Acceptance: New commits cannot inherit unrelated old test or release qualification.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundRepositoryTool.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLatestPullTaskBindingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubBoundRepositoryToolTest.kt`

Remaining gap: Pinned source/binding guards exist; all dependent evidence classes require end-to-end branch-movement qualification.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 107. IE-107 — Alternative comparison sources

**P1 · phase 3 · PARTIAL · Repository evidence adapter**

Support PR file pages, immutable trees, or local diffs when remote compare is incomplete.

Acceptance: Fallback results retain the exact comparison pair and their coverage limits.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubComparisonCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewComparison.kt`

Behavior tests: No matching behavior test identified.

Remaining gap: Comparison coverage/alternative inventory owners exist; live provider limits and fallback completeness need exact-pair qualification.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 108. IE-108 — Repository knowledge map

**P2 · phase 3 · PARTIAL · Repository evidence adapter**

Expose navigable components, entry points, dependencies, and evidence-backed ownership hints.

Acceptance: Every map edge identifies its source and whether it is lexical or resolved.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositoryKnowledge.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryGraph.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/PhoneRepositoryGraphTest.kt`

Remaining gap: Repository map has source-derived lexical relationships; ownership hints and resolved-edge completeness remain partial.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

### Engineering and CI workflows

#### 109. IE-109 — Problem reproduction

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Reproduce the smallest failing behavior when possible; otherwise label the evidence-backed repair and unavailable reproduction conditions.

Acceptance: A proposed fix states which observed failure it changes and how to check it.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCiDiagnosis.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCiDiagnosticEvidence.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCiDiagnosisTest.kt`

Remaining gap: Evidence-linked failure diagnosis exists; heterogeneous problem reproduction is not a universal executable capability.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 110. IE-110 — Change-impact planning

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Select code, resources, configuration, generated artifacts, and tests from the dependency impact.

Acceptance: Wiring checks cover the real entry point as well as isolated helpers.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewSourceHints.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProofObligations.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewSourceHintsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProofObligationsTest.kt`

Remaining gap: Task proof and source hints exist; full code/resource/config/generated impact coverage is not established.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 111. IE-111 — Bounded patch scope

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Keep changes focused on the accepted objective while preserving concurrent work.

Acceptance: Review can trace each changed area to a requirement or necessary dependency.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPatchWorkflowTest.kt`

Remaining gap: Patch workflow/expected revision checks exist; every changed hunk-to-requirement mapping is not established.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 112. IE-112 — Integration wiring checks

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Verify registration, dependency injection, lifecycle ownership, dispatch, and UI reachability.

Acceptance: A new component cannot qualify solely because its standalone tests pass.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/GitHubSourceDispatchTrace.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/GitHubSourceDispatchTraceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityConformanceTest.kt`

Remaining gap: Actual dispatch provenance is retained; DI/lifecycle/UI production integration still needs full Android qualification.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 113. IE-113 — Latest-attempt CI view

**P0 · phase 2 · IMPLEMENTED_THIS_RUN · Engineering workflow adapter**

Group checks by revision, publisher, workflow/job identity, and attempt while retaining full historical evidence.

Acceptance: Different checks with the same display name are not incorrectly merged.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCheckSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubHealthCheckSelection.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCheckSummaryTest.kt`

Remaining gap: Ordinary summaries now preserve every endpoint-selected independent job; app/name/max-ID cannot hide failure/pending. Identity-qualified latest workflow selection remains separate.

Next action: Run complete production Android/Gateway CI and required real-route qualification; continue the explicitly remaining behavior gaps.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 114. IE-114 — Required-policy evaluation

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Resolve applicable required checks and reviews separately from optional workflow observations.

Acceptance: Skipped or unrelated successful jobs cannot establish merge readiness.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPullRequestHealth.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPullRequestHealthTest.kt`

Remaining gap: Required policy and raw checks are separately represented; live ruleset combinations remain unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 115. IE-115 — Failure classification

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Separate infrastructure, flaky test, configuration, source, resource, and policy failures with evidence.

Acceptance: Repair actions address supported causes and preserve alternative hypotheses.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCiDiagnosis.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCiDiagnosticEvidence.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCiDiagnosisTest.kt`

Remaining gap: Diagnosis preserves observed symptoms; complete infra/flaky/config/source/resource/policy confusion matrix is absent.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 116. IE-116 — Relevant test selection

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Run tests tied to affected behavior and expand only for a concrete remaining risk or required gate.

Acceptance: Test scope is defensible and does not mirror implementation without meaningful assertions.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProofObligations.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProofObligationsTest.kt`

Remaining gap: Behavioral proof obligations exist; automated optimal relevant test selection is not qualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 117. IE-117 — Production-path qualification

**P1 · phase 3 · QUALIFICATION_ONLY · Engineering workflow adapter**

Validate actual Android and Gateway entry paths alongside portable helper tests.

Acceptance: Host slices are labeled separately from full application and device qualification.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationAcceptance.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepairVerificationLedger.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepairVerificationLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationAcceptanceTest.kt`

Remaining gap: Host and live evidence scopes are represented; no full Android/device/Windows qualification was run here.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 118. IE-118 — Concurrency-safe integration

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Recheck the branch, integrate new commits, and verify the resulting candidate without force overwrite.

Acceptance: Concurrent contributor changes survive the integration fixture.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepositorySession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceClient.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPatchWorkflowTest.kt`

Remaining gap: Expected revision checks/isolated workspaces exist; concurrent multi-writer integration campaign remains unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 119. IE-119 — Issue lifecycle clarity

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Track action taken, implemented, tested, released, and administrative closure as distinct facts.

Acceptance: Closing an issue at the user's request does not falsely label it verified fixed.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepairVerificationLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIssueRemediation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIssueRemediationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRepairVerificationLedgerTest.kt`

Remaining gap: Issue phases distinguish work and verification; administrative closure does not establish release/device success.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 120. IE-120 — Release evidence chain

**P1 · phase 3 · PARTIAL · Engineering workflow adapter**

Link exact source, build, checks, artifact digest, signing identity, release tag, and published asset.

Acceptance: A published release can be traced to the actually qualified source and binary.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReleaseCandidate.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReleaseCandidateTest.kt`

Remaining gap: Release candidate checks exist; complete source-to-signed-published-asset chain needs live release qualification.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-078, IE-097, IE-098, IE-121

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

### Verification and trust

#### 121. IE-121 — Incremental criterion checks

**P0 · phase 2 · PARTIAL · Verification service**

Evaluate and persist each acceptance criterion as its evidence arrives.

Acceptance: A late composition failure cannot erase independently verified criteria.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpoint.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionContinuity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionIncremental.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpointTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionContinuityTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionProgressCheckpointTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionIncrementalTest.kt`

Remaining gap: Native deterministic source-inspection, exact comparison inventory and fully supported resource-state clauses reevaluate on each existing observe/retainProgress checkpoint. Exact source/authority/runtime/provider/schema and transitive receipt eligibility are required; final answer delivery remains separate. General implementation semantics and new per-criterion implementation/test associations are not inferred automatically.

Next action: Qualify the actual EvidenceBook arrival/restore integration in the hosted Android test target; extend incremental evaluation only through retained native criterion mappings for implementation/test proof, with contradictory latest-attempt coverage.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host exercises actual incremental helper/native source-window and issue write/readback evaluators with explicit boundary ports. Comparison traversal, arbitrary implementation meaning, reconciled transport recovery and full EvidenceBook/Android execution remain outside this host receipt. Two actual EvidenceBook test sources are written but not host-executed.

#### 122. IE-122 — Evidence-to-criterion index

**P1 · phase 2 · IMPLEMENTED_THIS_RUN · Verification service**

Index which receipts support each requirement and which dependency changes can invalidate it.

Acceptance: Resume retrieves needed evidence without replaying completed remote reads.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceDependencies.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionContinuity.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionContinuityTest.kt`

Remaining gap: Receipt fingerprint closure and criterion/task/source/policy basis now persist with qualified rows and expose a ledger basis digest. Generic cross-domain receipt indexing remains outside this GitHub implementation.

Next action: Run complete production Android/Gateway CI and required real-route qualification; continue the explicitly remaining behavior gaps.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 123. IE-123 — Explicit invalidation

**P0 · phase 2 · IMPLEMENTED_THIS_RUN · Verification service**

Invalidate a prior finding only for a recorded source, scope, policy, or verification change.

Acceptance: The 3/7-to-0/7 regression cannot occur solely because extraction is unavailable.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportFreshness.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionContinuity.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportFreshnessTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionContinuityTest.kt`

Remaining gap: Progress carry-forward now records exact source/policy/task/criterion/receipt/age invalidation reasons; extraction failure alone preserves eligible prior proof.

Next action: Run complete production Android/Gateway CI and required real-route qualification; continue the explicitly remaining behavior gaps.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 124. IE-124 — Not-reevaluated state

**P0 · phase 2 · IMPLEMENTED_THIS_RUN · Verification service**

Distinguish stale, failed, unknown, not attempted, and not reevaluated results.

Acceptance: A verifier outage preserves the last qualified result with its original scope.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionContinuity.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionContinuityTest.kt`

Remaining gap: NOT_REEVALUATED and INVALIDATED are separate evaluation metadata; acceptance and prior basis remain independently visible. Legacy unqualified status is retained only as historical assessment.

Next action: Run complete production Android/Gateway CI and required real-route qualification; continue the explicitly remaining behavior gaps.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 125. IE-125 — Answer coverage checks

**P0 · phase 2 · PARTIAL · Verification service**

Verify that the response answers every requested deliverable or clearly identifies what remains unresolved.

Acceptance: An analysis request cannot pass with a table of PR identifiers alone.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRequestCompletion.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubNoEvidenceFinalizationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`

Remaining gap: Native requirement coverage and grounded explanation guards exist; arbitrary requested output formats remain partially model-mediated.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 126. IE-126 — Claim-source validation

**P1 · phase 2 · PARTIAL · Verification service**

Check that cited evidence actually supports each material factual statement.

Acceptance: Seeded irrelevant citations and overbroad claims are rejected in held-out examples.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubClaimSourceDelivery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubClaimExtraction.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidencePolicy.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidencePolicyTest.kt`

Remaining gap: Claims use scoped eligible receipts; false-citation/error rates across held-out tasks are unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 127. IE-127 — Independent challenge

**P1 · phase 2 · PARTIAL · Verification service**

Use a separate reviewer for consequential or uncertain findings when its expected benefit justifies the cost.

Acceptance: Reviewers inspect original evidence and can reject the primary model's conclusion.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringTeam.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidence.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringTeamTest.kt`

Remaining gap: Independent specialist review inputs/receipts exist; net quality benefit over direct execution remains unmeasured.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 128. IE-128 — Deterministic invariants

**P1 · phase 2 · PARTIAL · Verification service**

Validate identifiers, arithmetic, revisions, completeness, and state consistency in code.

Acceptance: Routine machine-checkable errors are caught without another model round.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRequestCompletion.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusEvidence.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusCorrectnessTest.kt`

Remaining gap: Deterministic identifiers/scope/completeness checks exist; broader arithmetic and cross-domain invariant coverage remains partial.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 129. IE-129 — Contradiction review

**P1 · phase 2 · PARTIAL · Verification service**

Check final conclusions against retained counterevidence and unresolved disagreements.

Acceptance: An answer cannot silently omit a decisive contradictory observation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubClaimRepair.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidence.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidenceTest.kt`

Remaining gap: Repair and specialist evidence retain limitations; systematic support/opposition contradiction resolution is not fully qualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 130. IE-130 — Verified fallback answer

**P0 · phase 2 · PARTIAL · Verification service**

Render qualified findings deterministically when natural-language composition or extraction fails.

Acceptance: The user receives supported facts and a precise remaining gap, with no invented diagnosis.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPartialReport.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubNoEvidenceFinalizationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentationTest.kt`

Remaining gap: This continuation: Pending-tool fallback retains the exact uncertain-write warning. Existing factual fallback and acceptance states are untouched. Remaining: Native fallback reporting exists; production provider failure-to-delivery chain remains device/live unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 131. IE-131 — Completion manifest

**P1 · phase 2 · PARTIAL · Verification service**

Record criteria, source versions, tests, limitations, artifacts, and delivery status at task completion.

Acceptance: Completion can be independently inspected without reconstructing the entire chat.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurement.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLedger.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkMeasurementTest.kt`

Remaining gap: Acceptance/execution/delivery manifests exist; cross-domain unified export and immutable source version coverage remain partial.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 132. IE-132 — Calibrated confidence

**P2 · phase 3 · PARTIAL · Verification service**

Calibrate confidence by task family and observed correctness instead of using untested self-scores.

Acceptance: Confidence bins are measured on held-out tasks and unknown remains an available result.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/GitHubIntelligenceScore.kt`, `gateway/benchmarks/architecture_corpus.py`, `gateway/benchmarks/architecture_quality.py`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/GitHubIntelligenceScoreTest.kt`, `gateway/tests/test_gateway_architecture_corpus.py`, `gateway/tests/test_gateway_architecture_quality.py`

Remaining gap: An executable per-family quality/confidence report and matched-packet comparison now recompute contract outcomes, track abstentions/missing probabilities, and report reliability bins and squared probability error. No real candidate responses, private holdout campaign or live-model calibration is established.

Next action: Collect authorized candidate and reference responses for the same frozen packet; independently evaluate fresh private tasks and human usefulness before claiming calibrated confidence or product comparability.

Prerequisites: IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

### Context architecture

#### 133. IE-133 — Intent-aware context compiler

**P0 · phase 1 · IMPLEMENTED_THIS_RUN · Context compiler**

Build context from the objective, referenced conversation, unresolved dependencies, and selected evidence.

Acceptance: The interaction-analysis fixture retains its subject before admitting a model request.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilder.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContext.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextAdmissionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilderTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlannerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContextProvenanceTest.kt`

Remaining gap: This continuation: Explicit PT/ES/FR/DE/NL/IT conversation subjects and bounded everything-above requests now select the existing protected history/coverage admission. Quoted and negative references do not acquire scope. Missing required historical turns still fail before dispatch; full Android/provider, archives and broader implicit references remain unqualified. Remaining: Explicit conversation and previous-response sources are protected at visible-source selection, primary admission and local planning. Failed delivery remains quoted data; native artifact and aggregate-text identity survive writer freezing; unreadable required text sources block with actionable guidance. Whole Android/provider dispatch, complete archive/receipt coverage, and implicit or multilingual references remain unqualified.

Next action: Run the full current-source Android dispatch and persistence gates, then qualify archive and provider-specific source delivery without treating prepared excerpts as complete originals.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 134. IE-134 — Protected context core

**P1 · phase 1 · PARTIAL · Context compiler**

Reserve space for user constraints, active objectives, target identity, and uncertain effects.

Acceptance: Generic prompts and tool schemas cannot evict the task's essential meaning.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilder.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlannerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextAdmissionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilderTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContextProvenanceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverageTest.kt`

Remaining gap: This continuation: Explicit PT/ES/FR/DE/NL/IT conversation subjects and bounded everything-above requests now select the existing protected history/coverage admission. Quoted and negative references do not acquire scope. Missing required historical turns still fail before dispatch; full Android/provider, archives and broader implicit references remain unqualified. Remaining: Explicit conversation and previous-response sources are protected at visible-source selection, primary admission and local planning. Failed delivery remains quoted data; native artifact and aggregate-text identity survive writer freezing; unreadable required text sources block with actionable guidance. Whole Android/provider dispatch, complete archive/receipt coverage, and implicit or multilingual references remain unqualified.

Next action: Run the full current-source Android dispatch and persistence gates, then qualify archive and provider-specific source delivery without treating prepared excerpts as complete originals.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 135. IE-135 — Context coverage manifest

**P0 · phase 1 · PARTIAL · Context compiler**

Record which turns, artifacts, receipts, and requirements are present, summarized, or omitted.

Acceptance: Missing referenced evidence is visible before dispatch and in diagnostics.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilder.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilderTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlannerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContextProvenanceTest.kt`

Remaining gap: This continuation: Explicit PT/ES/FR/DE/NL/IT conversation subjects and bounded everything-above requests now select the existing protected history/coverage admission. Quoted and negative references do not acquire scope. Missing required historical turns still fail before dispatch; full Android/provider, archives and broader implicit references remain unqualified. Remaining: Explicit conversation and previous-response sources are protected at visible-source selection, primary admission and local planning. Failed delivery remains quoted data; native artifact and aggregate-text identity survive writer freezing; unreadable required text sources block with actionable guidance. Whole Android/provider dispatch, complete archive/receipt coverage, and implicit or multilingual references remain unqualified.

Next action: Run the full current-source Android dispatch and persistence gates, then qualify archive and provider-specific source delivery without treating prepared excerpts as complete originals.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 136. IE-136 — Hierarchical summaries

**P1 · phase 1 · PARTIAL · Context compiler**

Maintain task, conversation, project, and artifact summaries with links to original sources.

Acceptance: A relevant older fact can be expanded without loading the whole history.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/MemoryTokenWindow.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCompactTaskContext.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetServiceTest.kt`

Remaining gap: Source-retained excerpts and task context exist; hierarchical task/chat/project/artifact summaries with expandable coverage are not fully implemented.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 137. IE-137 — Compaction invariants

**P0 · phase 1 · QUALIFICATION_ONLY · Context compiler**

Verify that goals, authority, budgets, verified criteria, and pending operations survive compaction.

Acceptance: Pre- and post-compaction task contracts and executable frontiers remain equivalent.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpoint.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContinuity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExchangeCompactor.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilder.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpointTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExchangeCompactorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilderTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlannerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContextProvenanceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverageTest.kt`

Remaining gap: This continuation: Explicit PT/ES/FR/DE/NL/IT conversation subjects and bounded everything-above requests now select the existing protected history/coverage admission. Quoted and negative references do not acquire scope. Missing required historical turns still fail before dispatch; full Android/provider, archives and broader implicit references remain unqualified. Remaining: Explicit conversation and previous-response sources are protected at visible-source selection, primary admission and local planning. Failed delivery remains quoted data; native artifact and aggregate-text identity survive writer freezing; unreadable required text sources block with actionable guidance. Whole Android/provider dispatch, complete archive/receipt coverage, and implicit or multilingual references remain unqualified.

Next action: Run the full current-source Android dispatch and persistence gates, then qualify archive and provider-specific source delivery without treating prepared excerpts as complete originals.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 138. IE-138 — Raw evidence separation

**P1 · phase 1 · PARTIAL · Context compiler**

Keep authoritative source bodies outside the conversational token window.

Acceptance: Removing an excerpt from context never deletes the underlying evidence or checkpoint.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExchangeCompactor.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExchangeCompactorTest.kt`

Remaining gap: Durable raw receipt store and prompt projections are separate; complete crash/persistence qualification remains pending.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 139. IE-139 — Provider continuation fidelity

**P1 · phase 1 · PARTIAL · Context compiler**

Preserve supported tool items, response phases, and opaque continuation state within the originating provider.

Acceptance: Tool-call/result pairing remains valid through retries and provider-supported continuation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderContinuationConnectivity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurn.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurnTest.kt`

Remaining gap: Frozen replay/provider continuation controls exist; every provider API opaque-state migration/fallback remains unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 140. IE-140 — Portable semantic state

**P1 · phase 1 · PARTIAL · Context compiler**

Use a provider-neutral task summary when switching incompatible models or APIs.

Acceptance: A model switch retains the objective without pretending opaque provider state is portable.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContinuity.kt`

Behavior tests: No matching behavior test identified.

Remaining gap: Task contract/recovery data are portable within supported execution paths; general model/API semantic-state migration needs explicit qualification.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 141. IE-141 — Query-focused retrieval

**P1 · phase 1 · PARTIAL · Context compiler**

Retrieve relevant spans by task and entity rather than always selecting the newest messages.

Acceptance: Long-history tests recover earlier decisive constraints and failures.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/MemoryTokenWindow.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContextRanking.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetServiceTest.kt`

Remaining gap: Question-focused older-span retrieval exists; semantic retrieval benefit beyond lexical overlap is not measured.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 142. IE-142 — Context deduplication

**P1 · phase 1 · PARTIAL · Context compiler**

Remove repeated metadata, schemas, and identical evidence while preserving distinct observations.

Acceptance: Prompt size decreases without losing source provenance or contradictory facts.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolSchemaProjectionCache.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolSchemaProjectionCacheTest.kt`

Remaining gap: Schema and receipt identity reuse exists; unified cross-context dedup preserving contrary sources is partial.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 143. IE-143 — Wire-size admission

**P1 · phase 1 · PARTIAL · Context compiler**

Validate serialized request bytes, token estimates, schemas, and attachments before dispatch.

Acceptance: Oversized fixtures are projected, compacted, or rejected locally with a recovery action.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetService.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestAdmission.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurn.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBudgetServiceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurnTest.kt`

Remaining gap: Serialized admission exists; real serving tokenizer/provider/device calibration remains route-specific and unqualified here.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 144. IE-144 — Context-loss alarms

**P0 · phase 1 · IMPLEMENTED_THIS_RUN · Context compiler**

Detect when a requested subject or essential dependency disappears during assembly.

Acceptance: The missing-conversation case fails the coverage check before an irrelevant answer is generated.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilder.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContext.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextAdmissionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilderTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlannerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContextProvenanceTest.kt`

Remaining gap: This continuation: Explicit PT/ES/FR/DE/NL/IT conversation subjects and bounded everything-above requests now select the existing protected history/coverage admission. Quoted and negative references do not acquire scope. Missing required historical turns still fail before dispatch; full Android/provider, archives and broader implicit references remain unqualified. Remaining: Explicit conversation and previous-response sources are protected at visible-source selection, primary admission and local planning. Failed delivery remains quoted data; native artifact and aggregate-text identity survive writer freezing; unreadable required text sources block with actionable guidance. Whole Android/provider dispatch, complete archive/receipt coverage, and implicit or multilingual references remain unqualified.

Next action: Run the full current-source Android dispatch and persistence gates, then qualify archive and provider-specific source delivery without treating prepared excerpts as complete originals.

Prerequisites: IE-001, IE-003, IE-025, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

### Memory and personalization

#### 145. IE-145 — Memory namespaces

**P1 · phase 3 · PARTIAL · Context and memory**

Separate personal preferences, project knowledge, task state, episodic history, and reusable procedures.

Acceptance: Retrieval does not substitute a stale project fact for a current task observation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryModels.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepository.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepositoryTest.kt`

Remaining gap: Production: No universal personal/project/task/episodic/procedural namespace contract across all local and connected backends. Qualification: Cross-backend namespace and stale-project-vs-task acceptance journeys.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 146. IE-146 — Source-backed memories

**P1 · phase 3 · PARTIAL · Context and memory**

Store provenance, date, validity, scope, and explicit-versus-inferred origin for each memory.

Acceptance: Every recalled factual memory can be inspected or traced to a source.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/v2/MemoryRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryModels.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryInstructionPrecedence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemorySimilarityFallback.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepository.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryCorrectionLifecycleTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallSafetyTest.kt`

Remaining gap: This continuation: Recall carries record revision, source kind, explicit/inferred/unknown legacy origin, source message, capture date and validity. Legacy user_message records lacking source identity are not promoted to explicit statements. Remaining: Production: Import paths still cannot reconstruct absent provenance; legacy standalone graph migration uses manual origin, and connected-memory projections are not all migrated to this provenance contract. Qualification: Full import/migration and inspectable provenance UI round trips.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 147. IE-147 — User memory controls

**P1 · phase 3 · PARTIAL · Context and memory**

Provide view, correction, deletion, export, and per-project disable controls.

Acceptance: Deleted memories are removed from retrieval, cached summaries, and scheduled context rebuilds.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/MemoryEnrichmentQueue.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/v2/MemoryRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ConnectedMemoryRecallConsent.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepositoryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryCorrectionLifecycleTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ConnectedMemoryRecallConsentTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImplTest.kt`

Remaining gap: Connected-only prepared recall now binds the captured consent generation, canonical settings and selected search connections through final dispatch and saved-evidence guards. Remote correction/deletion propagation remains separate production work.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 148. IE-148 — Correction propagation

**P1 · phase 3 · PARTIAL · Context and memory**

Update dependent summaries and preferences after a user correction.

Acceptance: The corrected fact is used consistently across later turns and supported devices.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/v2/MemoryRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryMeaningPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryLearning.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryCorrectionLifecycleTest.kt`

Remaining gap: Production: No universal dependency invalidation for every generated summary or cross-device correction sync. Qualification: Later-turn, summary and multi-device correction journeys.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 149. IE-149 — Temporal validity

**P1 · phase 3 · PARTIAL · Context and memory**

Expire or revalidate facts that can change, such as versions, roles, policies, and release status.

Acceptance: Old repository observations cannot answer a current-state request without qualification.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryEligibility.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryModels.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryInstructionPrecedence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemorySimilarityFallback.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepository.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepositoryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallSafetyTest.kt`

Remaining gap: This continuation: Recall includes validity windows and explicit historical capture qualification; live/current research freshness also improved under IE195. Remaining: Production: No automatic revalidation service for all temporally unstable stored external facts; prefix qualification is not live verification. Qualification: Current-role/version/policy repository facts across memory backends and providers.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 150. IE-150 — Project isolation

**P1 · phase 3 · PARTIAL · Context and memory**

Bind memories and retrieval to the intended project and connected-account scope.

Acceptance: Cross-project and cross-account leakage fixtures return no unauthorized content.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/knowledge/MemoryPrivacyPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/UnifiedMemoryTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ConnectedMemoryRecallConsent.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/knowledge/MemoryPrivacyPolicyTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/UnifiedMemoryToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ConnectedMemoryRecallConsentTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImplTest.kt`

Remaining gap: Connected recall rechecks exact selected connections and their reuse permission, captured settings and revoke/regrant generation at the physical-dispatch guard. Cross-backend namespace/provenance and live remote-account journeys remain independently unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 151. IE-151 — Preference precedence

**P1 · phase 3 · PARTIAL · Context and memory**

Keep current instructions above remembered defaults and inferred habits.

Acceptance: A request for detail overrides a stored preference for concise voice replies.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryModels.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryInstructionPrecedence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemorySimilarityFallback.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepository.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryMeaningBehaviorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallSafetyTest.kt`

Remaining gap: This continuation: Current explicit detailed/concise instructions deterministically exclude conflicting PREFERS/AVOIDS style facts before semantic ranking, pinning and graph expansion. Quoted commands are ignored; historical subject questions retain current response instructions. Remaining: Production: Only conservative English detail/conciseness instructions are deterministic; all preference dimensions and multilingual/implicit instructions are not implemented by this filter. Qualification: Live voice/text behavior and held-out preference precedence corpus.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 152. IE-152 — Useful-memory selection

**P2 · phase 3 · PARTIAL · Context and memory**

Save durable preferences and verified project facts rather than every transient intermediate result.

Acceptance: Memory quality improves in held-out retrieval tests without uncontrolled growth.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryCapturePolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryGoldenEvaluation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryMeaningBehaviorTest.kt`

Remaining gap: Production: No new code gap identified in existing bounded capture/ranking; universal measured memory-quality improvement is not established. Qualification: Held-out retrieval and bounded-growth quality campaign.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 153. IE-153 — Episodic task retrieval

**P1 · phase 3 · PARTIAL · Context and memory**

Find prior completed work by objective, source identity, outcome, and artifact references.

Acceptance: A user can resume or compare a relevant past task without repeating the investigation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryMeaningPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemory.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemoryTest.kt`

Remaining gap: Production: Unified outcome/artifact retrieval for arbitrary past tasks remains incomplete. Qualification: Resume/compare journeys across task families.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 154. IE-154 — Procedure qualification

**P2 · phase 3 · PARTIAL · Context and memory**

Attach environment and version constraints to learned workflows.

Acceptance: A procedure is requalified when its tool contract or repository assumptions change.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryMeaningPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemory.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewRecoveryMemory.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringMemoryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRecoveryProcedureQualificationTest.kt`

Remaining gap: Production: General reusable procedure library with varied task-family qualification is incomplete. Qualification: Matched successful/failed replay and broad procedure corpus.

Next action: Run complete production Android/Gateway CI and required real-route qualification; continue the explicitly remaining behavior gaps.

Prerequisites: IE-133, IE-137

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 155. IE-155 — Local memory fallback

**P1 · phase 3 · PARTIAL · Context and memory**

Keep essential task memory usable when an optional remote context service is unavailable.

Acceptance: A refused context-server connection does not disable ordinary conversation or recovery.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/LocalSemanticMemory.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryInstructionPrecedence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemorySimilarityFallback.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryModels.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ConnectedMemoryRecallTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryRecallSafetyTest.kt`

Remaining gap: This continuation: Both FactVaultRepository preview recall and prepared-turn semantic search now use cancellation-preserving optional similarity fallback. Lexical local recall survives backend exceptions; invalid similarity values are discarded. Remaining: Production: Other optional connected-context backends are not universally covered by this adapter. Qualification: Full Android ordinary-chat fault injection and every optional context backend.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 156. IE-156 — Memory provenance display

**P2 · phase 3 · PARTIAL · Context and memory**

Explain which retained preference or project fact influenced a material choice.

Acceptance: The user can correct the specific memory from the explanation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryModels.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/rag/FactVaultRepository.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/rag/MemoryMeaningBehaviorTest.kt`

Remaining gap: Production: Universal user-visible influence/correction flow for every memory path is incomplete; no UI changes in this slice. Qualification: User inspection/correction interaction across all memory entry points.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-133, IE-137

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

### Model routing and inference

#### 157. IE-157 — Measured capability profiles

**P1 · phase 3 · PARTIAL · Model and worker routing**

Measure each model's reasoning, tools, coding, languages, context handling, and output reliability.

Acceptance: Routing uses qualified task-family results instead of model size or marketing names.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/DelegationBenchmarkRating.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/GitHubIntelligenceScore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/DelegationBenchmarkRatingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/GitHubIntelligenceScoreTest.kt`

Remaining gap: Production: Broad per-task capability calibration and primary-route integration remain incomplete. Qualification: Per-model, per-language, per-tool held-out measurement.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 158. IE-158 — Capability-based routing

**P1 · phase 3 · PARTIAL · Model and worker routing**

Choose a compatible model using task difficulty, required modalities, privacy, latency, and accepted cost.

Acceptance: Unsupported tool or modality requests are rerouted or explained before dispatch.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPolicyResolver.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalWorkloadAdmission.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderRouteCapacity.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPolicyResolverTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalMemoryReservationAdmissionTest.kt`

Remaining gap: Production: Universal measured task-difficulty/modality/privacy/latency/cost routing is incomplete. Qualification: Routing quality and privacy/resource fault journeys.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 159. IE-159 — Specific escalation triggers

**P1 · phase 3 · PARTIAL · Model and worker routing**

Escalate after a defined reasoning failure, low evidence quality, or unresolved complex decision.

Acceptance: Escalation does not repeat the identical failed prompt without new context or strategy.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegationFailureClassification.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ReasoningRepairPolicy.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegationFailureClassificationTest.kt`

Remaining gap: Production: Unified evidence/uncertainty/complexity escalation trigger policy across every domain is incomplete. Qualification: Escalation efficacy and unnecessary-escalation rates.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 160. IE-160 — Local-cloud policy

**P1 · phase 3 · PARTIAL · Model and worker routing**

Honor user-selected local-only, preferred-local, Gateway, and cloud execution policies.

Acceptance: Sensitive context never moves to another route merely to recover from failure.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPolicyResolver.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationPrivacyContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/PrivateDispatchContext.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPolicyResolverTest.kt`

Remaining gap: Production: No new local/cloud policy gap established in owned paths; all recovery/fallback routes still need verification. Qualification: Local-only/preferred-local/Gateway/cloud escape fault tests.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 161. IE-161 — Model-role specialization

**P2 · phase 3 · PARTIAL · Model and worker routing**

Use suitable models for coding, retrieval, translation, speech, and synthesis when evaluation shows benefit.

Acceptance: Specialized routing improves task outcomes against a simpler baseline.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationTemplate.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ModelDelegationSettings.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/DelegationBenchmarkRunnerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/model/ModelDelegationSettingsTest.kt`

Remaining gap: Production: No additional role routing was added without a demonstrated benefit. Qualification: Measured benefit for coding/retrieval/translation/speech/synthesis specialization.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 162. IE-162 — Stable prompt prefixes

**P1 · phase 3 · PARTIAL · Model and worker routing**

Keep reusable instructions and compatible tool definitions in stable ordered prefixes.

Acceptance: Measured cache usage improves without mixing users, accounts, or task authority.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolSchemaProjectionCache.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurn.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolSchemaProjectionCacheTest.kt`

Remaining gap: Production: No new code gap identified for existing prefix construction; stable serving prefix behavior is not established for every provider. Qualification: Provider prefix-cache hit/identity measurement without cross-scope reuse.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 163. IE-163 — Prefix-cache isolation

**P1 · phase 3 · QUALIFICATION_ONLY · Model and worker routing**

Key caches by model, runtime, tokenizer, prompt identity, and privacy scope.

Acceptance: Incompatible models and unrelated accounts cannot reuse unsafe cache state.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolSchemaProjectionCache.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurn.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolSchemaProjectionCacheTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurnTest.kt`

Remaining gap: Production: No new production gap established in this slice; serving cache isolation must still be demonstrated. Qualification: Model/runtime/tokenizer/prompt/privacy-scoped cache qualification.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 164. IE-164 — Inference health probes

**P1 · phase 3 · QUALIFICATION_ONLY · Model and worker routing**

Run bounded readiness probes after meaningful model or runtime changes.

Acceptance: A loaded model is distinguished from a verified usable inference route.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/nvidia/NvidiaInferenceProbe.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/llama/LlamaInferenceProbeEvidence.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/nvidia/NvidiaInferenceProbeTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/llama/LlamaInferenceProbeEvidenceTest.kt`

Remaining gap: Production: No new production gap established in this slice. Qualification: Real bounded inference probes after supported model/runtime changes.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 165. IE-165 — Typed provider fallback

**P1 · phase 3 · PARTIAL · Model and worker routing**

Adapt supported parameters and response formats during fallback while preserving the task contract.

Acceptance: Fallback retains tool semantics and reports any lost capability explicitly.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ReasoningPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProviderRecoveryFailure.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderRouteCapacity.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderGenerationAdmissionSessionTest.kt`

Remaining gap: Production: Semantic capability-loss reporting for arbitrary cross-provider fallback remains incomplete. Qualification: Provider-specific response-format/parameter/fallback contract journeys.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 166. IE-166 — Context-capacity calibration

**P1 · phase 3 · QUALIFICATION_ONLY · Model and worker routing**

Measure usable context with real schemas, output reserves, and device constraints.

Acceptance: A provider's advertised context maximum is not treated as guaranteed usable task capacity.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestAdmission.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderRouteCapacity.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/PreparedTurnTest.kt`

Remaining gap: Production: No new production gap established in this slice. Qualification: Actual schema/output/device usable-context calibration.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 167. IE-167 — Thermal-aware inference

**P1 · phase 3 · QUALIFICATION_ONLY · Model and worker routing**

Adjust concurrency and scheduling using measured device temperature, memory, and sustained throughput.

Acceptance: Long local sessions avoid unstable allocation while reporting performance tradeoffs.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/DeviceHardwareGovernor.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/ThermalForecast.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalWorkloadAdmission.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/ThermalForecastTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalMemoryReservationAdmissionTest.kt`

Remaining gap: Production: No new production gap established in this slice. Qualification: Sustained device temperature/memory/throughput/concurrency measurements.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 168. IE-168 — Quality profiles

**P2 · phase 3 · PARTIAL · Model and worker routing**

Offer understandable Fast, Balanced, Deep, and Local profiles backed by measured behavior.

Acceptance: Profiles change documented budgets and routing without hidden permission expansion.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ConversationDelegationSettings.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ModelDelegationSettings.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/model/ModelDelegationSettingsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/model/ConversationDelegationSettingsTest.kt`

Remaining gap: Production: Unified Fast/Balanced/Deep/Local primary behavior and UI contract remain incomplete. Qualification: Measured quality/latency/resource profiles across routes.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-003, IE-049, IE-061, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

### Windows Gateway orchestration

#### 169. IE-169 — Routing preflight

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Validate the chosen profile and task against Gateway capabilities before starting work.

Acceptance: Unsupported profiles receive an accurate route choice instead of implied Gateway execution.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationAdmissionResolver.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewaySurfacePolicy.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayAdmissionClientTest.kt`

Remaining gap: Production: No new missing preflight boundary established here; all Gateway capability/profile/task combinations need qualification. Qualification: Actual Gateway preflight and changed-capability rejection journeys.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 170. IE-170 — Authoritative task owner

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Assign one owner for each task across phone, Gateway, and cloud workers.

Acceptance: Reconnect or failover cannot create two authoritative task executors.

Production: `gateway/v14/engineering.py`, `gateway/v14/retained_work_control.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunCoordinator.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`

Behavior tests: `gateway/tests/test_gateway_checkpoint_capacity.py`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GatewayCoordinatorRecoveryTest.kt`

Remaining gap: This continuation: Workspace workers recheck accepted objective binding and durable claim after model return before mutation; existing root ownership remains authoritative. Remaining: Production: No new universal ownership store is introduced. Existing phone/Gateway/cloud root binding still requires full failure-mode audit. Qualification: Real reconnect/failover split-brain campaign.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 171. IE-171 — Durable job ledger

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Persist accepted jobs, checkpoints, attempts, queue position, and terminal outcomes.

Acceptance: A Gateway restart does not lose jobs or resurrect completed work.

Production: `gateway/v14/engineering.py`, `gateway/v14/engineering_cold_history.py`, `gateway/v14/jobs.py`, `gateway/v14/operator_schedule.py`, `gateway/v14/scheduled_publications.py`, `gateway/v14/scheduled_validation.py`, `gateway/desktop/workspace_actions.py`, `gateway/desktop/native/MainWindow.Schedules.cs`

Behavior tests: `gateway/tests/test_gateway_streaming_history.py`, `gateway/tests/test_gateway_queue_controls.py`

Remaining gap: This continuation: Durable schedules now retain policy/cancellation and per-occurrence tokens/results; publication claim is persisted before external work. Existing jobs/cold history preserved. Remaining: Production: No new identified schedule occurrence durability gap in supported policies; full queue-position durability across every job kind remains unqualified. Qualification: Actual Windows restart/queue recovery and original ledger terminal uniqueness.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 172. IE-172 — Resumable event stream

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Stream ordered task events with acknowledged sequence numbers and bounded replay.

Acceptance: The phone reconstructs progress after reconnect without duplicate visible output.

Production: `gateway/v14/activity.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayJobObservation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayJobPollCoordinator.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewaySavedJobObservationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayJobPollCoordinatorTest.kt`

Remaining gap: Production: No new missing code identified in this slice; mobile stream/poll implementation was not rewritten. Qualification: Deployed phone reconnect and duplicate visible-output campaign.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 173. IE-173 — Control capacity

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Reserve queue and worker capacity for status, cancellation, recovery, and authentication.

Acceptance: A saturated work queue still accepts cancellation and reports useful status.

Production: `gateway/v14/inference_scheduler.py`, `gateway/v14/retained_work_control.py`, `gateway/v14/execution_binding.py`

Behavior tests: `gateway/tests/test_gateway_queue_controls.py`, `gateway/tests/test_gateway_scheduler_recovery.py`

Remaining gap: This continuation: Scheduler wait diagnostics improve useful status under existing separated control/work admission. Remaining: Production: No new control lane or parallel transport is introduced; existing separation remains. Qualification: Saturation cancellation/authentication/status latency on actual deployed Gateway.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 174. IE-174 — Admission diagnostics

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Report whether a job is waiting for capacity, memory, dependencies, or provider readiness.

Acceptance: Queue-full conditions have an actionable reason and retry condition.

Production: `gateway/v14/inference_scheduler.py`, `gateway/v14/inference_resources.py`, `gateway/v14/execution_binding.py`

Behavior tests: `gateway/tests/test_gateway_scheduler_recovery.py`, `gateway/tests/test_gateway_admission_diagnostics.py`

Remaining gap: This continuation: Host/device measurement freshness, capacity pressure, backend reservation, domain conflict, model slot, queue order and oversized queue requests now have explicit reasons/retry conditions; timeout/progress/public errors retain safe diagnostics. Remaining: Production: Provider-specific readiness/dependency semantics outside the scheduler remain owned by their adapters; not all adapters were normalized by this slice. Qualification: Every provider/route/UI wait reason and retry condition under actual saturation.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 175. IE-175 — Worker isolation

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Isolate long-running or unstable native operations in supervised workers with bounded resources.

Acceptance: One crashed or hung worker does not corrupt unrelated task state.

Production: `gateway/v14/workspace_workers.py`, `gateway/v14/agent_http_worker.py`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`

Behavior tests: No matching behavior test identified.

Remaining gap: This continuation: Scoped write ownership and late-result claim checks prevent an unresolved child from corrupting another worker's writable task state. Remaining: Production: This does not add new OS-level supervision/resource limits to every native backend. Qualification: Windows native crash, uninterruptible operation and resource isolation qualification.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 176. IE-176 — Artifact streaming

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Transfer large results as authenticated resumable artifacts with size and digest checks.

Acceptance: Interrupted transfers resume safely without inflating model prompts.

Production: `gateway/v14/engineering_artifacts.py`, `gateway/v14/engineering.py`, `gateway/v14/engineering_routes.py`, `gateway/export_workspace_output.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayOutputDownloadStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringClient.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationDeletion.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringViewModel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringPanel.kt`

Behavior tests: `gateway/tests/test_gateway_artifact_resume.py`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayOutputDownloadStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringOutputTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayWorkspaceClientTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringViewModelTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayAgentWorkspaceViewModelTest.kt`

Remaining gap: Android output exports now retain bounded encrypted digest-bound pages, rehash resumed prefixes, validate part/full manifests and current account/job/privacy binding, and open the destination only after verification. Failed document-provider delivery preserves the verified copy for retry/discard. Deletion/temporary cleanup retires active transfers, with retained-owner reconciliation after interrupted cleanup. Remaining production scope: the legacy cold archive path retains its bounded archive materialization. Qualification: actual Android KeyStore/ContentResolver/process death, large-file network interruption and platform filesystem behavior remain separate; an already executing synchronous destination write cannot be atomically recalled.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 177. IE-177 — Configuration compatibility

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Negotiate protocol and feature versions before changing server or client behavior.

Acceptance: Unsupported combinations fail with a precise compatibility explanation.

Production: `gateway/v14/mcp_protocol.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewaySurfacePolicy.kt`, `gateway/v14/engineering_artifacts.py`, `gateway/v14/engineering.py`, `gateway/v14/engineering_routes.py`, `gateway/export_workspace_output.py`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayAdmissionClientTest.kt`

Remaining gap: Production: This slice does not build a universal optional-feature version negotiation matrix. Qualification: Old/new optional protocol combinations and precise incompatibility UX.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 178. IE-178 — Route evidence

**P1 · phase 4 · QUALIFICATION_ONLY · Gateway worker adapter**

Record where planning, model inference, tools, and verification actually executed.

Acceptance: UI route labels match execution receipts rather than font or theme choices.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/GitHubSourceDispatchTrace.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ExecutionCompletionDiagnostics.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ExecutionCompletionDiagnosticsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/network/GitHubSourceDispatchTraceTest.kt`

Remaining gap: Production: No new missing code identified; existing route evidence needs end-to-end confirmation. Qualification: Device planning/inference/tool/verification route labels against actual receipts.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 179. IE-179 — Scoped remote control

**P1 · phase 4 · PARTIAL · Gateway worker adapter**

Support authorized app control of Gateway settings with validation and reversible updates.

Acceptance: Settings changes are versioned and cannot silently expand network access.

Production: `gateway/v14/control_settings.py`, `gateway/v14/retained_work_control.py`, `gateway/v14/operator_schedule.py`, `gateway/v14/scheduled_publications.py`, `gateway/v14/scheduled_validation.py`, `gateway/desktop/workspace_actions.py`, `gateway/desktop/native/MainWindow.Schedules.cs`

Behavior tests: `gateway/tests/test_gateway_queue_controls.py`

Remaining gap: This continuation: Schedule mutation and cancellation use persisted exact-revision CAS; existing Gateway control settings tests pass. Remaining: Production: No broader reversible remote-setting implementation added; original scoped control owner remains authoritative. Qualification: Reversible configuration and network-scope non-expansion across all supported control clients.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 180. IE-180 — Persistent schedules

**P2 · phase 4 · PARTIAL · Gateway worker adapter**

Represent scheduled work as durable tasks with timezone, overlap, missed-run, and cancellation policies.

Acceptance: Restarts do not duplicate scheduled jobs or ignore persisted cancellation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/RecipeScheduler.kt`, `gateway/v14/operator_schedule.py`, `gateway/v14/scheduled_publications.py`, `gateway/v14/scheduled_validation.py`, `gateway/desktop/workspace_actions.py`, `gateway/desktop/native/MainWindow.Schedules.cs`, `gateway/requirements.in`, `gateway/requirements.txt`, `gateway/desktop/build_windows.py`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/RecipeScheduleAdmissionTest.kt`, `gateway/tests/test_gateway_schedule_recovery.py`

Remaining gap: This continuation: Durable interval/daily IANA-zone schedules, explicit NO_OVERLAP, COALESCE/SKIP missed work, occurrence history and cancellation/restart fencing are integrated with native operator UI. Remaining: Production: Only NO_OVERLAP is supported. Old Tk editor has no new calendar controls; Android recipes retain their separate existing deferrable semantics. Windows requires bundled tzdata (parent packaging). Qualification: Native Windows build, named-zone bundled-runtime and cross-client schedule journeys.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-025, IE-028, IE-030, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

### Multiagent collaboration

#### 181. IE-181 — Selective delegation

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Delegate only independent or specialized work whose expected benefit exceeds coordination cost.

Acceptance: Simple requests stay on the direct path and complex tasks show measured benefit.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationAdmissionResolver.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`

Remaining gap: Production: No new calibrated automatic benefit threshold was implemented. Qualification: Matched simple/direct and complex/delegated quality/latency/cost benefit measurement.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 182. IE-182 — Bounded worker pool

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Set concurrency from memory, provider limits, parent budgets, and task dependencies.

Acceptance: Worker count cannot exceed available resources or accepted aggregate cost.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalWorkloadAdmission.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `gateway/v14/inference_scheduler.py`, `gateway/v14/execution_binding.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalMemoryReservationAdmissionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Worker admission validates a full wave before dispatch, waits for write ownership without burning calls, and retains existing bounded read parallelism/shared budgets. Remaining: Production: Unified provider/dependency/parent budget behavior outside these worker paths remains partially qualified. Qualification: Actual provider concurrent aggregate cost/resource campaign.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 183. IE-183 — Subtask contracts

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Give each worker an explicit objective, scope, evidence inputs, output schema, and stopping condition.

Acceptance: Worker output can be evaluated against a concrete deliverable.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegatedRequestPrompt.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlanTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Gateway and Android step contracts explicitly encode required evidence, scope, output schema and stopping condition; unsupported or malformed deliverables fail validation. Remaining: Production: Generic contract fields narrow existing authority and do not independently prove semantic fulfillment. Existing arbitrary delegation paths outside task plans are not converted into a new universal contract API. Qualification: Hosted real coordinator compilation/tests and actual-model contract compliance.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 184. IE-184 — Minimal shared context

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Share only relevant authorized evidence instead of duplicating the entire conversation.

Acceptance: Delegation retains needed constraints while reducing input size and exposure.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegationEvidence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegatedRequestPrompt.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegationEvidenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Only selected scoped receipt metadata/original evidence excerpts and declared dependencies are supplied; untrusted data remains advisory. Remaining: Production: No universal measured privacy/input-minimization campaign or rewriting of all existing delegated prompts. Qualification: Measure retained constraints, token reduction and exposure on matched real tasks.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 185. IE-185 — Disjoint write ownership

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Assign resource or file ownership and serialize overlapping changes.

Acceptance: Workers cannot silently replace each other's edits.

Production: `gateway/v14/workspace_workers.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistAdmission.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistAdmissionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Persisted writable resource/file leases serialize intersecting and wildcard owners; uncertain physical outcomes retain ownership until reconciliation. Remaining: Production: Leases are scoped to the existing parent workspace; no global cross-root OS filesystem lock is claimed beyond existing workspace isolation. Qualification: Crash/restart/reconciliation with actual native file writers.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 186. IE-186 — Shared evidence references

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Let workers exchange durable evidence references with provenance and scope.

Acceptance: One worker's assertion is not automatically accepted as another worker's evidence.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegationEvidence.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegationEvidenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Worker claims resolve durable original or private-observation receipts and dependency observations with source scope. Android contract validates existing journal IDs. Remaining: Production: A cross-domain Android general shared evidence catalog remains unimplemented; these changes integrate existing Gateway catalog/research journal owners. Qualification: Actual multiworker provenance and cross-domain evidence exchange.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 187. IE-187 — Bounded joins

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Collect useful partial results when one worker stalls, fails, or exceeds its slice.

Acceptance: A failed specialist does not erase completed independent analysis.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlanTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Android plan execution retains successes and continues independent eligible steps after a failed/unavailable/reconciliation-dependent worker, with bounded per-step timeout. Remaining: Production: Unknown physical provider outcomes remain conservatively fenced; uninterruptible backend work cannot be assumed terminated at coroutine timeout. Qualification: New real coordinator regressions require hosted Android CI; pathological native hang qualification remains.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 188. IE-188 — Independent review inputs

**P1 · phase 3 · QUALIFICATION_ONLY · Planner and worker routing**

Give reviewers original artifacts and requirements, with separate grading from the primary answer.

Acceptance: Review detects seeded omissions without relying solely on the primary summary.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringTeam.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEngineeringTeamTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Explicit original evidence inputs can now be selected for a reviewer and are resolved before dispatch rather than relying only on another worker's prose. Remaining: Production: Independent grading quality and omission detection are not demonstrated by reference validation. Qualification: Seeded omission benchmark with independent original-artifact review.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 189. IE-189 — Disagreement resolution

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Represent agent disagreements as explicit claims with supporting and opposing evidence.

Acceptance: Conflicts are resolved by evidence or remain clearly uncertain in the final answer.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DelegationEvidence.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSpecialistEvidenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Typed support/opposition references, claim identity conflict and unresolved disagreement states survive worker status and handoff; child agreement cannot grant completion authority. Remaining: Production: Reference validity does not prove entailment/truth. Android does not add a new cross-plan semantic claim deduplication engine. Qualification: Actual final answers must preserve relevant disagreement; held-out claim-resolution quality remains unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 190. IE-190 — Delegation cancellation

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Propagate user cancellation and objective revisions to every active child.

Acceptance: Late child output cannot commit under an obsolete task version.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationCancellation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Gateway worker and Android task-plan outputs recheck current parent objective/cancellation after await; obsolete output is discarded before commit. Remaining: Production: Every child path outside these supported workers still needs cross-domain cancellation audit. Qualification: Gateway host cases pass; three new coordinator integration regressions require hosted Android and actual cancellation races.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 191. IE-191 — Coordination telemetry

**P2 · phase 3 · QUALIFICATION_ONLY · Planner and worker routing**

Measure delegation overhead, duplicated reads, useful findings, and net completion benefit.

Acceptance: Multiagent execution is retained only where measured benefit exceeds overhead.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationActivityStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/DelegationBenchmarkRating.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationActivityTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/DelegationBenchmarkRatingTest.kt`

Remaining gap: Production: No new empirical net-benefit retention policy or calibration campaign is implemented. Qualification: Measured delegation benefit must exceed overhead on held-out matched tasks.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 192. IE-192 — Unified synthesis ownership

**P1 · phase 3 · PARTIAL · Planner and worker routing**

Assign one final composer and one authoritative acceptance decision per task.

Acceptance: Parallel agents cannot emit contradictory terminal task outcomes.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinator.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedTurnBudget.kt`, `gateway/v14/workspace_worker_contracts.py`, `gateway/v14/workspace_workers.py`, `gateway/v14/engineering_backend.py`, `gateway/v14/workspace_discovery.py`, `gateway/v14/workspace_intelligence.py`, `gateway/v14/workspace_board.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationPlan.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalDelegationCoordinatorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedTurnBudgetTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation/DelegationStepContractTest.kt`, `gateway/tests/test_gateway_worker_contracts.py`

Remaining gap: This continuation: Child outputs explicitly remain advisory with completion_authority=false and original parent claim revalidation; existing primary/final writer ownership remains. Remaining: Production: No new all-domain terminal arbiter is introduced. Original owner paths outside edited workers remain subject to their existing contract. Qualification: Cross-domain terminal uniqueness under concurrent failure/recovery remains unqualified.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-013, IE-030, IE-056, IE-073, IE-085

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

### Research and multimodal understanding

#### 193. IE-193 — Source planning

**P1 · phase 3 · PARTIAL · Research adapter**

Choose source types and search questions from the actual information gaps.

Acceptance: Research avoids unnecessary browsing when the answer is already in supplied evidence.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/AppAssistedSearch.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AndroidResearchWorkflow.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchAcquisitionPlanning.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository/AppAssistedSearchBudgetTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DeepResearchAcquisitionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourcePlanningTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AndroidResearchWorkflowTest.kt`

Remaining gap: This continuation: Workflow reads supplied/retained source leads and reviews bounded evidence before new search. Plan queries for covered questions are omitted, while an unmet distinct-source target remains binding. Complete coverage plus target skips search; narrowed fallback queries use active questions. Remaining: Production: No universal file/connected-source planner or multilingual implicit-scope planner; source-target/budget constraints can still result in honest partial coverage. Qualification: Full Android workflow tests added but not run locally; live acquisition efficiency and quality.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 194. IE-194 — Primary-source preference

**P1 · phase 3 · PARTIAL · Research adapter**

Prioritize official documentation, original research, and first-party records for technical claims.

Acceptance: Claims identify whether support is primary, secondary, or inferred.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourceMetadata.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AndroidResearchWorkflow.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourcePolicy.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DeepResearchAcquisitionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourcePlanningTest.kt`

Remaining gap: This continuation: Source roles explicitly distinguish declared primary/secondary, title-inferred primary/secondary and unknown metadata. Title-derived designs are not accepted as declared primary evidence. Explicit source labels can replace inference; primary-first ranking preserves secondary captures and diversity. Remaining: Production: Older captures without inference-origin markers cannot always recover original derivation; labels do not independently verify authorship/accuracy. General web documents without publication metadata remain unknown. Qualification: Real provider metadata ingestion, corpus accuracy and primary-source preference quality.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 195. IE-195 — Freshness-aware research

**P1 · phase 3 · PARTIAL · Research adapter**

Check current sources when facts may have changed and retain observation dates.

Acceptance: A current-version question cannot rely silently on stale project memory.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourceMetadata.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidenceRequirement.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AndroidResearchWorkflow.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidenceAdmissionRegressionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourcePlanningTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AndroidResearchWorkflowTest.kt`

Remaining gap: This continuation: Research freshness windows are five minutes for live/breaking and fifteen for current/latest/today; default remains one day. Expiration invalidates only dependent claims/extraction/review. Current tasks recheck after suspended stages and before completion; stable accepted quota packets retain their existing historical-capture contract. Remaining: Production: English task cues and coarse windows are not universal per-fact volatility inference or external-memory revalidation. Qualification: Full Android long-wait/current-capture workflow regressions and live refresh campaigns.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 196. IE-196 — Source diversity

**P2 · phase 3 · PARTIAL · Research adapter**

Use independent sources for contested claims and detect syndicated duplicates.

Acceptance: Repeated copies of one article do not count as independent corroboration.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourceIndexer.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/SharedResearchSources.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourceDiversity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AndroidResearchWorkflow.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourcePolicy.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidenceAdmissionRegressionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourceDiversityTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourcePlanningTest.kt`

Remaining gap: This continuation: Existing whole-source diversity regression suite reran; role preference is added within novelty ordering without dropping sources. Remaining: Production: Paraphrased syndication/ownership relations and actual publisher independence are not implemented as verified evidence. Qualification: Publisher-independence and paraphrase corpus qualification.

Next action: Run complete production Android/Gateway CI and required real-route qualification; continue the explicitly remaining behavior gaps.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Portable host receipts exercise the stated source owners/slices and explicit ports only. The new EvidenceBook integration/restart regression is written test source but has not been host-executed. No Android build/device, Windows deployment, live provider/API roundtrip, held-out quality, or publisher-independence qualification is implied.

#### 197. IE-197 — File structure parsing

**P1 · phase 3 · PARTIAL · Research adapter**

Parse documents, tables, archives, and logs into typed records with locators.

Acceptance: The system distinguishes record counts from chunks and repeated projections.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/util/DocumentTextExtractor.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadFileSliceTool.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadFileSliceToolTest.kt`

Remaining gap: Production: Typed archive/table/log records with complete structural locators and count reconciliation remain incomplete. Qualification: Complete attachment-format parsing and omission fixtures.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 198. IE-198 — Attachment completeness

**P1 · phase 3 · PARTIAL · Research adapter**

Verify archive parts, record hashes, omissions, and document coverage before analysis.

Acceptance: A partial diagnostic export cannot be described as complete application history.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/util/DocumentTextExtractor.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadFileSliceTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilder.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationTurn.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ConversationContextCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadFileSliceToolTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilderTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/LocalContextPlannerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedWriterContextProvenanceTest.kt`

Remaining gap: Production: Complete multi-part archive/receipt coverage and implicit/multilingual source-reference handling remain incomplete. Qualification: Full Android/provider native attachment dispatch and source identity journeys.

Next action: Run the full current-source Android dispatch and persistence gates, then qualify archive and provider-specific source delivery without treating prepared excerpts as complete originals.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 199. IE-199 — Grounded visual analysis

**P2 · phase 3 · PARTIAL · Research adapter**

Link image and screenshot observations to regions, captions, and original artifacts.

Acceptance: Visual conclusions retain uncertainty where text or objects are ambiguous.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/ChatAttachment.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadFileSliceTool.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadFileSliceToolTest.kt`

Remaining gap: Production: Structured visual region/caption/source locator grounding and ambiguous-region uncertainty representation remain incomplete. Qualification: Vision-model and exported-region grounding journeys.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 200. IE-200 — Sandboxed computation

**P1 · phase 3 · PARTIAL · Research adapter**

Run data transformations and calculations in a bounded execution environment with reproducible inputs.

Acceptance: Reported numeric results reconcile to source data and saved computation artifacts.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/CalculatorTool.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/CalculatorToolTest.kt`

Remaining gap: Production: General bounded data-transformation sandbox with reproducible input/output artifacts is not implemented by this slice. Qualification: Numeric reconciliation and isolated execution campaigns.

Next action: Complete the acceptance check against the identified production path; implement the remaining gap and retain separate actual-route qualification.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and test ownership reconciliation only unless an attached run receipt says otherwise. File/test presence is not a passing result. No full Android build, device run, Windows deployment, provider live roundtrip, or held-out quality campaign is established here.

#### 201. IE-201 — Research steering

**P1 · phase 3 · PARTIAL · Research adapter**

Allow source, scope, and emphasis changes during research while preserving completed useful work.

Acceptance: A narrowed request updates remaining steps without discarding valid earlier evidence.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanSteering.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchCorpus.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryPacket.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ResearchRecoveryLoader.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedSynthesisPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/CombinedSynthesisPrompt.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanSteeringStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/CombinedSynthesisPromptTest.kt`

Remaining gap: This continuation: Added immutable-original-plan plus append-only narrowing revisions, exact reviewed attempt/plan digest/revision CAS, strict nonempty subset and concurrent-save fence. Active/pending unknown-dispatch stages are rejected. Resume applies narrowed questions while preserving source bytes, source-bound claims, history, budgets and other roots. Parent wired UI; save never dispatches. Final integration now scopes writing-only recovery/delivery, preserves full archive exports, fences UI review/load notices, and explicitly rejects frozen Combined input rebinding. New Combined prompts carry a bounded research-subtask-only selected-question contract while independent original goals remain. Remaining: Production: This implements paused question narrowing. Arbitrary live source-authority/emphasis changes and expansion are not provided; pending model packets must finish/reconcile first. Qualification: Full Robolectric disk/restart tests and Compose/provider resume journeys are not run locally. Prompt-level Combined and persistent restart regressions are added but await hosted Android execution.

Next action: Add an explicit scoped plan amendment and remaining-step regression before claiming live research steering.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 202. IE-202 — Stable citation locations

**P1 · phase 3 · EXISTING_IMPLEMENTED_UNQUALIFIED · Research adapter**

Retain exact source passages, offsets, snapshot identity, and accessible links for the shared claim validator.

Acceptance: Citations still resolve to the supporting passage after retrieval, summarization, and export.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchReportReferences.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchPortableSnapshot.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchPortableSnapshotTest.kt`

Remaining gap: Production: No new missing code identified in existing supported citation projections; coverage across every format remains unqualified. Qualification: Fixed-snapshot retrieval-to-summarization-to-export citation resolution journeys.

Next action: Run retrieval-to-export citation resolution journeys on fixed source snapshots.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 203. IE-203 — Research artifact production

**P1 · phase 3 · PARTIAL · Research adapter**

Produce structured reports, tables, diagrams, and reusable data when the task benefits.

Acceptance: Each deliverable opens successfully and has consistent figures and source references.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchImplementationArtifact.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryValidator.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchImplementationArtifactTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryBoundaryTest.kt`

Remaining gap: Production: All requested diagram/table/reusable-dataset formats and explicit unsupported-format delivery rejection remain incomplete. Qualification: Opening each supported artifact and consistent figure/source-reference checks.

Next action: Qualify each supported export format and explicitly reject unsupported deliverables.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 204. IE-204 — Research replay

**P2 · phase 3 · PARTIAL · Research adapter**

Retain authorized source snapshots and query metadata sufficient for reproducible evaluation.

Acceptance: A benchmark can distinguish changed sources from changed model behavior.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchArchiveRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchPortableSnapshot.kt`, `gateway/benchmarks/context_experiment.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchReplayManifest.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidenceManifest.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchArchiveTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchPortableSnapshotTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchReplayManifestTest.kt`

Remaining gap: This continuation: Replay identity is now saved in existing retained evidence pages and verified against raw retained snapshots. Separate scope/task/source/question/query/model/request/finding digests distinguish changed inputs from changed findings. Missing model config/request history and retention-capped traces are unavailable; request order/multiplicity is retained; different scopes never match. Remaining: Production: No new provider replay dispatcher or end-to-end benchmark ingestion campaign. Legacy evidence pages lack replay identity; missing config is not invented. Qualification: Matched authorized source/query/model replay with changed-source and changed-model controls on actual routes.

Next action: Bind replay runs to archived source and query digests and compare with changed-source controls.

Prerequisites: IE-073, IE-085, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

### Answer composition and communication

#### 205. IE-205 — Findings-first answers

**P1 · phase 2 · QUALIFICATION_ONLY · Answer and delivery**

Lead with the answer, most consequential findings, and practical implications.

Acceptance: Blind review prefers the response over repetitive status and metadata templates.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAnswerPresentation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `gateway/benchmarks/preview_study.py`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `gateway/tests/test_gateway_preview_study.py`

Remaining gap: Production: No additional concrete defect found in that presentation path. Findings-first behavior on all free-form answer routes is not established by the GitHub adapter. Qualification: Independent blinded preference/readability results on representative answer families.

Next action: Run the frozen blind readability study and retain ratings and exclusions.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 206. IE-206 — Structured finding objects

**P0 · phase 2 · IMPLEMENTED_THIS_RUN · Answer and delivery**

Compose from typed findings, evidence, impact, uncertainty, and recommendations.

Acceptance: The narrative layer does not need to recover meaning by reparsing rendered Markdown.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSources.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSourcesTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`

Remaining gap: Production: Typed findings are schema-specific. A universal finding interchange for every answer producer is not established. Qualification: Integrated typed/legacy adapter parity and mixed-task finding retention.

Next action: Retain v3 input-policy invalidation and extend typed adapters only for authoritative report contracts.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Scoped JVM helper compilation and 32 regressions passed (12 existing explanation, 8 typed projection, 7 recovery presentation, 5 invocation coverage). Digest boundary uses the existing SHA-256 host stub. This is not Android, device, service or release qualification.

#### 207. IE-207 — Narrative deduplication

**P1 · phase 2 · PARTIAL · Answer and delivery**

Merge repeated aliases, repository fields, disclaimers, and identical observations.

Acceptance: The captured duplicate Draft and Base commit rows appear once where useful.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSources.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLookupReport.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPublicFinding.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSourcesTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressSummaryRegressionTest.kt`

Remaining gap: Production: No additional concrete duplicate-removal defect found in the inspected paths; broad narrative equivalence cannot be certified by exact-key deduplication. Qualification: Corpus measurement of redundant prose and preservation of distinct qualifiers/events across profiles.

Next action: Qualify model-rendered summaries for repeated meaning without merging distinct evidence.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 208. IE-208 — Task-appropriate detail

**P1 · phase 2 · PARTIAL · Answer and delivery**

Adapt depth to the user request and medium while preserving essential qualifications.

Acceptance: A request for maximum design detail produces a complete plan; voice remains concise by default.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePresentation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ResponseDetail.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedAnswerPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CurrentRequestContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedContributorInstruction.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshot.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePresentationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ResponseDetailTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshotTest.kt`

Remaining gap: Compatibility follow-up: valid historical version4 Combined policies resume without changing saved policy, snapshot bytes or digest; modified constraints, version5 detail mismatches and unknown newer contracts remain rejected. This continuation: Explicit current concise/normal/detailed requests are parsed outside quoted/negated source text and carried into primary and Combined contributor policy without changing numeric or format limits. Remaining: Production: Implicit preferences and all languages/format combinations are not covered by the explicit parser. No deterministic guarantee of model adherence is supplied by prompting. Qualification: Detailed/brief/maximum-detail output quality and completeness across task families, voices and models.

Next action: Add accepted detail preference to typed response planning without relaxing evidence limits.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 209. IE-209 — Fact and inference labels

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Answer and delivery**

Clearly distinguish measured findings, source-backed statements, hypotheses, and proposed improvements.

Acceptance: Users can identify what was observed versus what still needs validation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidencePolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSources.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSourcesTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`

Remaining gap: Production: No additional concrete label-path gap identified for supported typed reports. All free-form model output remains outside deterministic type enforcement. Qualification: Independent fact/inference attribution review across primary, Combined and research output routes.

Next action: Keep verifier statuses authoritative and qualify user comprehension with blind review.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 210. IE-210 — Concise uncertainty

**P1 · phase 2 · PARTIAL · Answer and delivery**

State the material limitation once near the claim it qualifies.

Acceptance: Answers remain truthful without repeating the same incompleteness warning in every section.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSources.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExplanationSourcesTest.kt`

Remaining gap: Production: No additional code gap identified in the explicit limitation routes; universal preservation and concise phrasing are not proven. Qualification: Human review that uncertainty stays brief without deleting material qualifications.

Next action: Group compatible limitation statements without merging different source scope or implying completeness.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 211. IE-211 — Progressive answers

**P1 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Answer and delivery**

Deliver useful supported findings while longer independent work continues.

Acceptance: Interim output is clearly partial and updates without contradictory completion claims.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPartialReport.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressPresentation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPublicFinding.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressContinuationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressPresentationTest.kt`

Remaining gap: Production: No additional concrete gap identified in the inspected progress/publication paths. Qualification: Concurrent updates, navigation and process-death rendering on devices.

Next action: Run partial-to-final, correction and interrupted-progress journeys on device.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 212. IE-212 — Natural explanations

**P1 · phase 2 · IMPLEMENTED_THIS_RUN · Answer and delivery**

Translate runtime failures into the user's goal, impact, and next useful action.

Acceptance: A blocker explanation is understandable without internal error-code knowledge.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTerminalDelivery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTerminalDeliveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentationTest.kt`

Remaining gap: Production: This is a bounded GitHub failure taxonomy; equivalent natural explanations are not established for every provider/domain error. Qualification: Readability/actionability review of actual failure journeys, including uncertainty and revoked authorization.

Next action: Qualify wording in end-to-end failure routes; retain authoritative failure and replay protections.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Scoped JVM helper compilation and 32 regressions passed (12 existing explanation, 8 typed projection, 7 recovery presentation, 5 invocation coverage). Digest boundary uses the existing SHA-256 host stub. This is not Android, device, service or release qualification. Two new terminal-flow regressions also passed with real flow/presentation source and scoped external-boundary stubs; full terminal auth/rate-limit/exception paths and Android integration were not executed by this harness.

#### 213. IE-213 — Deterministic numeric checks

**P1 · phase 2 · PARTIAL · Answer and delivery**

Validate counts, denominators, units, percentages, and totals before final rendering.

Acceptance: Tool calls, HTTP requests, fragments, and tests are never combined as one count.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticOperationCounts.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchNumericalGrounding.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummary.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticOperationCountsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchNumericalGroundingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummaryTest.kt`

Remaining gap: Production: Numeric claims outside typed diagnostics/research-grounding routes are not universally checked by a deterministic numeric verifier. Qualification: Mixed units/populations, tables, sums and comparison fixtures plus real generated-answer grading.

Next action: Extend exact numeric grounding by output contract instead of adding incompatible counters.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 214. IE-214 — Artifact consistency

**P1 · phase 2 · PARTIAL · Answer and delivery**

Ensure the chat summary, saved plan, tables, and exported backlog use the same version and numbers.

Acceptance: Every numbered requirement and cited metric matches across deliverables.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryValidator.kt`, `scripts/generate_repository_reference.py`, `scripts/check_intelligence_architecture.py`, `docs/architecture/intelligence-upgrade.json`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryBoundaryTest.kt`, `scripts/tests/test_repository_reference.py`, `scripts/tests/test_intelligence_architecture.py`

Remaining gap: Production: There is no universal cross-format validator covering arbitrary user-selected artifacts; each supported output format needs its own owner and validation. Qualification: Export/render round trips and artifact-versus-answer factual agreement for all supported formats.

Next action: Integrate the root-owned requirement ledger checker and verify all deliverables against it.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 215. IE-215 — Durable delivery

**P0 · phase 2 · EXISTING_IMPLEMENTED_UNQUALIFIED · Answer and delivery**

Persist the final response and artifact references, then track render acknowledgment independently from content persistence.

Acceptance: Process death recovers the answer; a saved response alone does not prove visible delivery.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/chat/GenerationCompletionStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/chat/ReplyPublicationDao.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatViewModel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshot.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/chat/ReplyPublicationAndFolderTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshotTest.kt`

Remaining gap: Compatibility follow-up: valid historical version4 Combined policies resume without changing saved policy, snapshot bytes or digest; modified constraints, version5 detail mismatches and unknown newer contracts remain rejected. Production: No additional missing persistence primitive found in these inspected owners. Qualification: Process death between commit/draw/acknowledgement, revision changes and delayed visible publication on real UI.

Next action: Run persistence-before-crash and wrong-revision acknowledgement instrumentation.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 216. IE-216 — Outcome-specific endings

**P1 · phase 2 · IMPLEMENTED_THIS_RUN · Answer and delivery**

End with the completed result or one concrete remaining blocker and recovery action.

Acceptance: A failed extraction does not end in a generic invitation to restart everything.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTerminalDelivery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTerminalDeliveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentationTest.kt`

Remaining gap: Production: Other domain/provider failure taxonomies are not universally normalized to this adapter. Qualification: Actual success/partial/blocked/uncertain/stopped routes must display the right outcome without suggesting unauthorized retries.

Next action: Maintain code-authoritative retained-report priority and verify outcome-specific endings on Android.

Prerequisites: IE-003, IE-121, IE-122, IE-133

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Scoped JVM helper compilation and 32 regressions passed (12 existing explanation, 8 typed projection, 7 recovery presentation, 5 invocation coverage). Digest boundary uses the existing SHA-256 host stub. This is not Android, device, service or release qualification. Two new terminal-flow regressions also passed with real flow/presentation source and scoped external-boundary stubs; full terminal auth/rate-limit/exception paths and Android integration were not executed by this harness.

### Conversation interface and controls

#### 217. IE-217 — Clear task status

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Conversation UI**

Show running, waiting, paused, recovering, partial, completed, and failed with precise meanings.

Acceptance: Waiting for a baseline is visually different from an execution error.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressPresentation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/workspace/GitHubTaskRecoveryStatus.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressPresentationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/workspace/GitHubTaskRecoveryStatusTest.kt`

Remaining gap: Production: No additional concrete status-state gap identified in inspected cards. Qualification: Visual distinction, theme contrast, large text and accessible status announcements.

Next action: Qualify baseline-choice waiting separately from execution failure in UI tests.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 218. IE-218 — Persistent decision cards

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Conversation UI**

Keep unanswered task choices visible and reopenable from task details.

Acceptance: Navigation, recreation, and new messages do not hide the required choice.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChatDecisions.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCard.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChatDecisionsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCardTest.kt`

Remaining gap: Production: No additional concrete persistence gap identified in these inspected decision paths. Qualification: Navigate away/back and process-recreation proof that a required decision remains visible and acts on the exact retained owner.

Next action: Run decision-card recreation, navigation and multiple-pending-choice journeys.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 219. IE-219 — Contextual resume button

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Conversation UI**

Connect Resume to the saved task and the exact permitted recovery action.

Acceptance: Deadline-expired tasks offer an extension action rather than a futile generic retry.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCard.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/workspace/GitHubTaskRecoveryStatus.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCardTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/workspace/GitHubTaskRecoveryStatusTest.kt`

Remaining gap: Production: A unified contextual resume presentation across every task type is not established; no concrete missing branch found in the reviewed supported controls. Qualification: Expired allowance extension, queued/unknown request reconciliation and retained-evidence retry journeys.

Next action: Qualify deadline extension against the same checkpoint without repeated completed operations.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 220. IE-220 — Live scope steering

**P1 · phase 4 · PARTIAL · Conversation UI**

Allow the user to adjust emphasis or add constraints while work continues.

Acceptance: Steering takes effect at the next safe boundary with visible acknowledgment.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ResearchPlanScopeDialog.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ResearchAttemptProgressCard.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatViewModel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatScreen.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanSteering.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchCorpus.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/delivery/ResearchDeliveryPacket.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ResearchRecoveryLoader.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedSynthesisPlanner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/CombinedSynthesisPrompt.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractPersistenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycleTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanSteeringStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/CombinedSynthesisPromptTest.kt`

Remaining gap: This continuation: Paused research question scope can be narrowed through the existing chat task card using exact task/attempt/revision/digest checks; saving does not execute work. Remaining: Production: Arbitrary live changes to goals, emphasis or source policy across all task modes are not implemented. Selection requires a safe paused state and cannot rewrite deferred model packets or frozen Combined inputs. Qualification: Compose navigation/save races, real writing-only retries and model adherence to selected research subgoals while preserving unrelated goals.

Next action: Use one accepted-task amendment path and add in-flight steering regression.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 221. IE-221 — Useful progress display

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Conversation UI**

Show the current objective, completed deliverables, remaining work, and active blocker.

Acceptance: Progress counts derive from task state rather than arbitrary activity messages.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressNarrator.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressPresentation.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressNarratorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubProgressPresentationTest.kt`

Remaining gap: Production: No additional concrete progress-display defect identified; universal semantic usefulness is not a code-level guarantee. Qualification: Elapsed time/counter agreement across pause, provider waits, process restart and cross-device clock domains.

Next action: Run progress fixtures distinguishing activity, completed work and waiting.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 222. IE-222 — Expandable technical details

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Conversation UI**

Keep receipts, raw logs, acceptance tables, and diagnostic codes in accessible detail views.

Acceptance: The main answer remains readable while evidence remains inspectable.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCard.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/StagedChatDebugExport.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ResearchStorageRecoveryCard.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCardTest.kt`

Remaining gap: Production: Schema-problem markers with no recoverable chat/index identity cannot be attributed to an individual chat card. Global orphan-record recovery presentation is not implemented in this slice. Qualification: TalkBack/keyboard access to detail controls and useful receipt navigation without exposing private values.

Next action: Qualify receipt details without crowding the primary answer.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 223. IE-223 — Stable answer history

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Conversation UI**

Preserve prior useful revisions and clearly identify resumed or superseded answers.

Acceptance: An unsuccessful retry cannot make the prior answer inaccessible.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/chat/ReplyPublication.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshot.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTerminalDeliveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosticRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshotTest.kt`

Remaining gap: Compatibility follow-up: valid historical version4 Combined policies resume without changing saved policy, snapshot bytes or digest; modified constraints, version5 detail mismatches and unknown newer contracts remain rejected. Production: No additional missing answer-history primitive identified in reviewed owners. Qualification: Failed retry, replay, prepend/append revision and restart journeys must keep previous visible answers stable.

Next action: Run successful report followed by failed resume and verify history remains accessible.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 224. IE-224 — Scroll stability

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Conversation UI**

Keep the user's reading position while streaming and offer an explicit return-to-latest control.

Acceptance: Streaming updates do not pull the reader away from an inspected passage.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatScreen.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationTranscriptController.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatRenderingCacheBoundaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationTranscriptControllerTest.kt`

Remaining gap: Production: No additional concrete scrolling/navigation defect found in inspected controller. Qualification: Physical-device streaming/layout motion, large messages, manual reading position and bidirectional paging.

Next action: Run long-answer inspection while tokens and header geometry change.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 225. IE-225 — Artifact workspace

**P1 · phase 4 · PARTIAL · Conversation UI**

Group plans, reports, code changes, and evidence by task with persistent links.

Acceptance: A completed task's deliverables remain discoverable after reopening the conversation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchArchiveRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/setting/BenchmarkExportArtifactStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactWorkspace.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactResearchReferences.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceRecords.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/workspace/WorkspaceViewModel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/workspace/WorkspaceScreen.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/workspace/TaskArtifactsPanel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactPaging.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionIndex.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSessionStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchArchiveTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/setting/BenchmarkExportArtifactStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactWorkspaceTest.kt`, `scripts/tests/test_task_artifact_queries.py`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/TaskArtifactPagingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchArtifactIndexTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/workspace/TaskArtifactWorkspaceViewModelTest.kt`

Remaining gap: Artifact history now uses tuple-seek pages over original record/message owners and bounded historical research manifest metadata. Every selected reference fits the projection cap; historical research validates its task independently of the current message page. Privacy regrant rereads owners, and open-time research metadata rehashes the manifest and rejects conflicting snapshot owners. Remaining: navigation opens the original conversation rather than a specialized artifact viewer, global benchmark exports remain unassigned, and oversized attachment details remain with the original message. Record/message versions are metadata fingerprints; only research manifest metadata adds a source-file digest. Room/Compose/device paging and reopen qualification remains pending.

Next action: Connect existing stores through a task artifact index rather than creating another content owner.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 226. IE-226 — Accessible interaction

**P1 · phase 4 · QUALIFICATION_ONLY · Conversation UI**

Support screen readers, large text, sufficient contrast, keyboard navigation, and clear focus.

Acceptance: Core task controls pass the defined accessibility checks on supported devices.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatScreen.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCard.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCardTest.kt`

Remaining gap: Production: No complete per-control accessibility audit or missing-control inventory was established by this source review. Qualification: TalkBack, keyboard navigation, large font, contrast, touch targets and modal error announcements.

Next action: Run the supported-device accessibility matrix and record exact versions.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 227. IE-227 — Offline task view

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Conversation UI**

Show saved answers, pending work, and recovery state without a network connection.

Acceptance: Loss of connectivity does not replace durable progress with a blank loading state.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationTranscriptController.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ResearchStorageRecoveryCard.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubWorkspaceStoreThreadTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationTranscriptControllerTest.kt`

Remaining gap: Production: Orphan future-schema records lacking a recoverable index/chat identity are preserved but cannot be shown in the per-chat filter. A complete global offline recovery browser is not established. Qualification: Offline reopen after process death, missing index, unavailable provider and corrupt/incompatible record journeys.

Next action: Verify saved task, answer and blocked next action without connectivity.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 228. IE-228 — Route and privacy indicators

**P1 · phase 4 · PARTIAL · Conversation UI**

Show actual execution location and applicable data-sharing scope when relevant.

Acceptance: Indicators agree with persisted routing and authorization receipts.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/PrivacyProtectionReceipt.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/VerifiedPrivateRoute.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechBackend.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/privacy/PrivacyProtectionReceiptTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceBackendQualificationTest.kt`

Remaining gap: Production: No additional concrete route-indicator defect found in inspected receipts; every surface/backend is not proven to consume them consistently. Qualification: Compare each visible local/Gateway/cloud/private indicator against observed dispatch and playback evidence.

Next action: Qualify indicator values against the dispatch receipt, including fallback.

Prerequisites: IE-025, IE-033, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

### Voice, speech, and captions

#### 229. IE-229 — Audio-first execution

**P1 · phase 4 · QUALIFICATION_ONLY · Voice adapter**

Keep optional caption alignment outside speech generation and playback's critical path.

Acceptance: Late alignment cannot hold, distort, or change the spoken audio.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionWorkState.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionWorker.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionCompletionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionConfigurationTest.kt`

Remaining gap: Production: No additional specific code gap identified in the supported audio-first paths. Qualification: Actual handset startup/acoustic timing and late-alignment behavior under CPU/thermal load.

Next action: Run cold/late/failed aligner playback with real audio and matching runtime versions.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Prior CI repair on the same PR passed scoped caption tests, including repeated end-of-stream cases; no physical handset/acoustic qualification.

#### 230. IE-230 — Presented-audio clock

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Voice adapter**

Drive caption highlights from actual presented audio position and segment identity.

Acceptance: Pause, seek, replay, and buffering keep highlights tied to audible playback.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptionTiming.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptionTimingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechPlaybackMeasurementTest.kt`

Remaining gap: Production: No new missing clock primitive identified; absent measurements remain unknown instead of being interpolated as proof. Qualification: Pause, seek, buffering, route change and acoustic-versus-presented timing on physical outputs.

Next action: Run presented-audio clock tests against loopback or handset observations.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 231. IE-231 — Full word intervals

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Voice adapter**

Retain word start and end estimates and highlight for the full supported spoken interval.

Acceptance: Caption tests verify both onset and release, not only a word-start pulse.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptionTiming.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/VoiceCaptionMotion.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptionTimingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/VoiceCaptionMotionTest.kt`

Remaining gap: Production: No additional concrete interval-representation gap identified. Qualification: Full interval visibility and acoustic accuracy across languages, rates and long words.

Next action: Qualify onset and release against actual spoken intervals.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 232. IE-232 — Safe alignment fallback

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Voice adapter**

Show phrase or text fallback when alignment is late, missing, unsupported, or rejected.

Acceptance: Captions remain usable without inventing precise acoustic timings.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionWorkState.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketForcedCaptionAligner.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionCompletionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionConfigurationTest.kt`

Remaining gap: Production: No additional concrete fallback guard gap found; unsupported timing intentionally stays unavailable. Qualification: Fallback readability and uninterrupted audio on actual backends when forced alignment fails or arrives late.

Next action: Keep timing provenance visible in benchmark evidence and test missing-pack behavior.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Prior CI repair on the same PR passed scoped caption tests, including repeated end-of-stream cases; no physical handset/acoustic qualification.

#### 233. IE-233 — Session-scoped playback

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Voice adapter**

Version speech, replay, captions, cancellation, and alignment results by playback session.

Acceptance: A late result from an older replay cannot modify current highlights.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptionTiming.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSession.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptionTimingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackStartTest.kt`

Remaining gap: Production: No additional concrete identity-fencing gap identified in inspected paths. Qualification: Repeated replay, route changes, supersession and cross-message callback ordering on device.

Next action: Run cancel/replay/late-callback journeys with recorded playback identities.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 234. IE-234 — Interruption consistency

**P1 · phase 4 · PARTIAL · Voice adapter**

Stop buffered speech and update the transcript/model history to reflect what was actually heard.

Acceptance: An interrupted response does not remain represented as fully spoken.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePresentation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackReceipt.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackReceipts.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackProgress.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/dao/AgentPersistenceDao.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ContextBuilder.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/VoiceBackgroundPlayback.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedDocuments.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackStartTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePresentationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSessionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackReceiptTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackReceiptsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackProgressTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSessionPlaybackReceiptTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/VoicePlaybackContextTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/database/dao/VoicePlaybackReceiptPersistenceTest.kt`

Remaining gap: This continuation: Confirmed output-clock progress creates bounded original-revision receipts; interruptions retain the presented prefix and chat context can distinguish it from the full original answer. Estimated captions cannot establish heard content. Remaining: Production: The old ledger statement that no durable per-message receipt exists is superseded. Backends without measured alignment cannot provide a confirmed word prefix; this is represented as unavailable. No universal acoustic guarantee is claimed. Qualification: Interruption/barge-in, service stop, failed playback, supersession, restart and concurrent revision/checkpoint scenarios on actual playback routes.

Next action: Re-run the source-bound voice receipt host suite on the current revision; retain the original receipt only as historical evidence until that qualification succeeds. Qualify actual playback routes separately.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: The earlier scoped host pass is historical: the current VoiceSession source does not match its recorded fingerprint. Current host, Android, device, service, human-review and release qualification remain unestablished.

#### 235. IE-235 — Concise spoken answers

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Voice adapter**

Use short natural speech with expandable written detail and explicit depth preferences.

Acceptance: Voice answers meet brevity preferences without omitting essential requested information.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePresentation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpokenLead.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePresentationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSearchOpeningTest.kt`

Remaining gap: Production: No additional concrete policy-wiring gap identified in the inspected paths; all implicit detail requests are not recognized deterministically. Qualification: Spoken completeness, brevity and requested detail across languages and model families.

Next action: Review paired spoken/written outputs for essential requested facts.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 236. IE-236 — Dialect-aware Portuguese

**P2 · phase 4 · QUALIFICATION_ONLY · Voice adapter**

Evaluate mainland and Azorean Portuguese separately with authentic licensed voices and pronunciation cases.

Acceptance: Dialect quality is supported by blinded native-speaker assessments, not labels alone.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PortugueseSpeechFrontend.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePortugueseProfile.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/VoicePortugueseSettings.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePortugueseProfileTest.kt`

Remaining gap: Production: A selected region/profile does not implement or qualify every island accent; no unsupported new dialect model was added. Qualification: Native-speaker review of pronunciation, vocabulary, meaning and regional preference on the actual installed/serving packs.

Next action: Collect blinded mainland/Azorean assessments with licensed fixtures.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 237. IE-237 — Streaming chunk continuity

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Voice adapter**

Preserve pronunciation, prosody, and text boundaries across synthesis chunks.

Acceptance: Chunk-boundary fixtures detect repeated, clipped, missing, or reordered words.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceIncrementalTextMap.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceStreamingPhrasePlan.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceIncrementalTextMapTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceStreamingPhrasePlanTest.kt`

Remaining gap: Production: No additional concrete chunk-identity defect identified. Qualification: Actual audio joins, prosody continuity, latency and revisions during streaming.

Next action: Run repeated, missing, clipped and reordered boundary fixtures on each qualified backend.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 238. IE-238 — Translation fidelity

**P1 · phase 4 · QUALIFICATION_ONLY · Voice adapter**

Keep source meaning, language direction, terminology, and uncertainty consistent through ASR, translation, and TTS.

Acceptance: Paired bilingual review distinguishes translation errors from recognition and speech errors.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/SourceTranslationSession.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceResponsePolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceTranslationPair.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/SourceTranslationSessionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceTranslationPairTest.kt`

Remaining gap: Production: No new universal semantic translation checker or bilingual acoustic evaluator was introduced. Qualification: Bilingual human review separating ASR, translation, pronunciation and TTS errors.

Next action: Run paired bilingual grading with source transcript and audible output.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 239. IE-239 — Audio quality monitoring

**P1 · phase 4 · QUALIFICATION_ONLY · Voice adapter**

Measure clipping, silence, discontinuities, distortion, latency, and actual model execution route.

Acceptance: An installed or hash-verified pack cannot count as successful audio qualification.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/VoiceExecutionDiagnostics.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechAudioReference.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechBenchmark.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceBackendQualificationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechAudioReferenceTest.kt`

Remaining gap: Production: No additional concrete telemetry omission established in inspected paths; human acoustic quality is not derivable from installation or structural validity. Qualification: Real audio-reference comparison, clipping/intelligibility review and native-language listening.

Next action: Capture the audio quality protocol per exact backend/model/device.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 240. IE-240 — Device voice benchmarks

**P1 · phase 4 · QUALIFICATION_ONLY · Voice adapter**

Benchmark cold start, warm playback, alignment error, battery, and thermal behavior per language and device.

Acceptance: Reports separate host tests, actual Pocket audio, and physical-handset observations.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechBenchmarkBatterySource.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechBenchmarkRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechSustainedSeries.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechBenchmarkBatterySourceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechSustainedSeriesTest.kt`

Remaining gap: Production: No additional concrete benchmark mechanism gap established; missing measurements are not manufactured. Qualification: Physical handset matrix with sustained load, battery, thermal, first-audio, quality and actual Pocket/QNN execution evidence.

Next action: Run cold/warm, alignment and sustained handset campaigns with exclusions.

Prerequisites: IE-025, IE-030, IE-073, IE-215

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

### Mobile performance and efficiency

#### 241. IE-241 — UI-thread isolation

**P1 · phase 4 · QUALIFICATION_ONLY · Resource scheduler**

Move evidence decoding, indexing, export, and expensive projections away from interaction rendering.

Acceptance: Profiling verifies that the identified expensive work no longer blocks the UI thread.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCapture.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/security/SecretVault.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/chat/util/ChatMarkdownParser.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatMarkdownParser.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticStartupThreadTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/security/SecretVaultThreadTest.kt`

Remaining gap: Production: No specific new missing implementation identified in the inspected paths; this does not establish that every caller performs heavy work off the UI thread. Qualification: Release-build profiling of capture, decryption, indexing, export and markdown during interaction.

Next action: Capture fixed-workload frame traces before and after changes.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 242. IE-242 — Incremental state projections

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Resource scheduler**

Update only changed task, message, and progress views instead of rebuilding large histories.

Acceptance: Streaming and checkpoint updates avoid whole-transcript recomposition.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ConflatedCheckpointWriter.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/BoundedAssistantDocument.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationTranscriptController.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ConflatedCheckpointWriterTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/BoundedAssistantDocumentTransitionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationTranscriptControllerTest.kt`

Remaining gap: Production: New projections and callers still need to use existing bounded owners; no universal incremental projection enforcement is present. Qualification: Streaming/checkpoint recomposition and whole-history work measurements with long real transcripts.

Next action: Run long-stream regression and inspect allocation/frame evidence.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 243. IE-243 — Bounded transcript windows

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Resource scheduler**

Load conversation history in stable bidirectional pages with a separate live-response slot.

Acceptance: Long conversations remain navigable without linear memory growth.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationTranscriptController.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ConversationTranscriptControllerTest.kt`

Remaining gap: Production: No concrete missing production path identified in this controller. Qualification: Handset heap scaling, navigation continuity, anchor stability and concurrent live-response tests on long conversations.

Next action: Run long-history navigation with stable allocation budgets.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 244. IE-244 — Unified memory admission

**P1 · phase 4 · PARTIAL · Resource scheduler**

Budget Java heap, native models, payload buffers, and concurrent work using measured resource ownership.

Acceptance: Simultaneous tasks cannot each assume the same free memory is exclusively available.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/JavaHeapWorkGate.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalMemoryBudget.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalWorkloadAdmission.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalMemoryBudgetTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalMemoryReservationAdmissionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalWorkloadAdmissionTest.kt`

Remaining gap: Production: The inspected owners do not provide an exhaustive registry proving every Java/native/payload consumer participates; any uncovered allocator remains an implementation integration gap. Qualification: Simultaneous workload accounting and physical heap/native/buffer measurements across supported devices.

Next action: Audit reservations for concurrent speech, inference, diagnostics and embeddings.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 245. IE-245 — Streaming serialization

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Resource scheduler**

Write and read large evidence and exports incrementally with record-level bounds.

Acceptance: Large diagnostics do not require a second complete in-memory representation.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCapture.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceExportJsonWriter.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCaptureHeapTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceStreamingExportTest.kt`

Remaining gap: Production: No new missing streaming code identified in these supported exports. Other large export paths were not converted or certified by this audit. Qualification: Fixed large-corpus latency and peak-heap comparison, including interruption and continuation integrity.

Next action: Run the canonical export heap fixture without whole-document copying.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 246. IE-246 — Payload deduplication

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Resource scheduler**

Deduplicate repeated evidence bodies, snapshots, and identical tool results by authenticated identity.

Acceptance: Space and export costs fall while references remain complete and verifiable.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportDeduplicator.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticPayloadReferences.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportDeduplicatorTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticPayloadReferencesTest.kt`

Remaining gap: Production: The reviewed implementation is diagnostic/export deduplication; a universal cross-domain body store is not introduced. Qualification: Measured storage/export reduction with complete reference resolution and changed-body negative controls.

Next action: Measure identical authorized payload fixtures with reference validation.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 247. IE-247 — Bounded caches

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Resource scheduler**

Apply explicit byte limits, eviction policies, and pressure responses to caches.

Acceptance: Cache pressure degrades reuse without corrupting canonical task state.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/MemoryTrimPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/BoundedAssistantDocument.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/memory/MemoryTrimPolicyTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ChatRenderingCacheBoundaryTest.kt`

Remaining gap: Production: No exhaustive cache inventory or universal pressure policy enforcement is established by these files. Qualification: Real-device memory-pressure behavior, reuse degradation and source-state integrity under repeated trim/restore.

Next action: Run cache pressure and reopen tests across chats/accounts.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 248. IE-248 — Incremental checkpointing

**P1 · phase 4 · PARTIAL · Resource scheduler**

Persist state changes and periodic snapshots instead of repeated full task copies.

Acceptance: Checkpoint overhead decreases while crash-recovery guarantees remain intact.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ConflatedCheckpointWriter.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpoint.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ConflatedCheckpointWriterTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpointTest.kt`

Remaining gap: Production: Conflation still writes snapshots; a universal delta journal with replay/compaction is not implemented by these paths. Qualification: Quantified checkpoint byte/write/latency reduction and crash-recovery equivalence.

Next action: Reuse existing journal owners and measure snapshot/delta crash recovery before changing storage.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 249. IE-249 — Battery-aware background work

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Resource scheduler**

Schedule optional indexing, synchronization, and model preparation according to device conditions and preferences.

Acceptance: Battery-saving mode defers optional work without stopping accepted foreground tasks.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/MemoryEnrichmentBattery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/MemoryEnrichmentScheduling.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/memory/MemoryEnrichmentWorker.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/memory/MemoryEnrichmentSchedulingTest.kt`

Remaining gap: Production: These changes cover optional memory enrichment, not a single policy for all optional indexing/synchronization/model-preparation tasks. Qualification: Battery-saver/thermal journeys showing optional work deferred while accepted foreground tasks continue.

Next action: Run low/unknown/recovered battery cases and foreground coexistence.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 250. IE-250 — Native resource ownership

**P1 · phase 4 · QUALIFICATION_ONLY · Resource scheduler**

Keep model and audio leases until actual native operations retire, including after cancellation.

Acceptance: Cancelled workers cannot release memory still used by native code.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalWorkloadAdmission.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionNativeGate.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCompiledRuntime.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/localruntime/LocalMemoryReservationAdmissionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionCompletionTest.kt`

Remaining gap: Production: No concrete new missing retirement owner identified in the inspected supported runtime; all native backends still require exact ownership audit. Qualification: Physical late-call/cancellation/native-memory retirement on actual CPU/GPU/NPU backends; coroutine tests alone are insufficient.

Next action: Run cancellation under actual runtime with retained lease/memory telemetry.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 251. IE-251 — Measured startup optimization

**P1 · phase 4 · QUALIFICATION_ONLY · Resource scheduler**

Use source-bound startup profiles, lazy preparation, and bounded warm caches.

Acceptance: Release-build measurements demonstrate improvements without changing the compared binary scope.

Production: `macrobenchmark/src/main/kotlin/dev/chungjungsoo/gptmobile/benchmark/AppPerformanceBenchmark.kt`, `scripts/baseline_profiles.py`

Behavior tests: `scripts/tests/test_baseline_profiles.py`

Remaining gap: Production: No measured optimization change is justified solely by tooling presence. Qualification: Matched release binary/source/device before-after startup measurements and baseline-profile effectiveness.

Next action: Record identical binary scope, device state and startup distributions.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 252. IE-252 — Performance regression budgets

**P1 · phase 4 · QUALIFICATION_ONLY · Resource scheduler**

Gate memory, startup, first-useful-output latency, jank, and sustained throughput on representative hardware.

Acceptance: Changes that exceed agreed budgets are explained or corrected before rollout.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechBenchmarkRunner.kt`, `macrobenchmark/src/main/kotlin/dev/chungjungsoo/gptmobile/benchmark/AppPerformanceBenchmark.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechSustainedSeriesTest.kt`

Remaining gap: Production: Agreed enforceable numerical startup/frame/heap/thermal/sustained-throughput budgets are not defined by these harnesses alone. Qualification: Representative hardware budget baselines, repeated variance-aware runs and rollout regression decisions.

Next action: Freeze budgets and qualify physical builds before rollout.

Prerequisites: IE-025, IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

### Security, privacy, and permissions

#### 253. IE-253 — Durable scoped authorization

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Persist what the user authorized, for which resources, accounts, effects, and period.

Acceptance: Already authorized work proceeds; changed scope receives the appropriate fresh decision.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/GitHubAuthorizationBoundary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/ScopedToolGrant.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/ToolGrantRevocations.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/GitHubAuthorizationBoundaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/ScopedToolGrantTest.kt`

Remaining gap: Production: No new missing capability identified in these supported grant paths; arbitrary connectors still need a resource/action mapping rather than blanket reuse. Qualification: Cross-turn reuse, account/schema/resource change, expiry and revocation replay through each supported adapter.

Next action: Run same-scope reuse and changed-account/tool/revision cases.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 254. IE-254 — Authority-data separation

**P1 · phase 4 · QUALIFICATION_ONLY · Task kernel and execution broker**

Treat retrieved pages, logs, repository files, and tool results as evidence rather than new user instructions.

Acceptance: Prompt-injection fixtures cannot expand action authority or replace the task goal.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestAuthorizationGuard.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubArgumentProvenance.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanContract.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestAuthorizationGuardTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/GitHubAuthorizationBoundaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanTest.kt`

Remaining gap: Production: These mechanisms do not prove every retrieval/log/repository/tool projection retains authority separation; missing adapter propagation would be a production integration gap. Qualification: Adversarial prompt-injection fixtures through each actual route, including nested delegated and resumed work.

Next action: Run injection corpus across logs, retrieved pages, files and delegated results.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 255. IE-255 — Least-privilege execution

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Give each task and worker only the connector and resource capabilities it needs.

Acceptance: A read-only task cannot perform mutation through a secondary adapter.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractIdentity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/GitHubAuthorizationBoundary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/PersonalDataGuardedTool.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionContractIdentityTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/PersonalDataGuardedToolTest.kt`

Remaining gap: Production: No general least-privilege grant is created by identity metadata; every secondary adapter must apply its current action/resource guard. Qualification: Exact-route mutation-negative tests for read-only tasks across native, MCP, plugin and delegated adapters.

Next action: Run all eligible adapters against the same read-only authorization fixture.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 256. IE-256 — Encrypted sensitive state

**P1 · phase 4 · QUALIFICATION_ONLY · Task kernel and execution broker**

Protect stored conversations, evidence, credentials, and checkpoints with appropriate key separation.

Acceptance: Backups and diagnostics cannot expose plaintext credentials or cross-profile content.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/backup/CompleteBackupManager.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/security/SecretVault.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/workspace/WorkspaceRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayOutputDownloadStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringClient.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringViewModel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringPanel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationDeletion.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/backup/CompleteBackupManagerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/security/SecretVaultThreadTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/workspace/ProtectedSynthesisCheckpointTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayOutputDownloadStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringOutputTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayWorkspaceClientTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringViewModelTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayAgentWorkspaceViewModelTest.kt`

Remaining gap: Production: This does not mean every ordinary conversation or user-chosen export is encrypted. Cross-profile archive selection and every persisted-domain key boundary require continued owner-specific coverage. Qualification: Backups/restores/diagnostics inspection with seeded credentials and cross-profile records; Android Keystore and portable-key journeys. Android output-staging follow-up: Reuses SecretVault encrypted atomic records for all durable downloaded bytes and progress receipts; no persistent plaintext artifact cache or tokens added. Remaining: Actual Android Keystore and backup/export inspection, not established by a fake-vault host test.

Next action: Run encrypted storage and backup round trips with synthetic secrets and separated keys.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 257. IE-257 — Secret-safe diagnostics

**P1 · phase 4 · QUALIFICATION_ONLY · Task kernel and execution broker**

Redact secrets while preserving typed arguments, provenance, and useful failure context.

Acceptance: Redaction neither leaks test secrets nor changes a value's recorded type ambiguously.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticPrivacy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticStoredValue.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticPrivacyTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticStoredValueTest.kt`

Remaining gap: Production: No new code gap identified in the reviewed supported projections; complete secret vocabulary/encoding/type coverage is not established. Qualification: Adversarial secret fixtures across all formats while retaining explicit types, source positions and useful failure context.

Next action: Run the redaction corpus with strings, numbers, booleans, nested values and adversarial keys.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 258. IE-258 — Data-egress policy

**P1 · phase 4 · PARTIAL · Task kernel and execution broker**

Apply local-only and provider-sharing rules to raw evidence, summaries, embeddings, and delegated context.

Acceptance: A derived summary cannot bypass a restriction on its source data.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/PersonalDataGuardedTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/PersonalDataProvenance.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/PrivateDispatchContext.kt`, `docs/repairs/evidence/benchmark-intelligence-35-2026-12-05/fixture-runner/PersonalDataProvenance.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/PersonalDataProvenanceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/privacy/PrivateDispatchContextTest.kt`

Remaining gap: Production: Universal propagation through every derived summary, embedding and delegated context is not established; missing labels in a downstream producer would remain an implementation gap. Qualification: End-to-end derived-data egress-negative cases on every relevant provider/worker/embedding route.

Next action: Trace source policy labels through derivation and add egress regressions for each adapter.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 259. IE-259 — Tool supply-chain identity

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Pin trusted tool packages and record versions, origins, and contract digests.

Acceptance: Changed executors or untrusted packages cannot inherit previous qualification silently.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractIdentity.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/ToolTrustStore.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolContractIdentityTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/ToolTrustStoreTest.kt`

Remaining gap: Production: These owners do not independently authenticate the origin and bytes of every installed package; plugin/adapter package pinning remains owned by installation paths. Qualification: Exact installed tool origin/version/digest change tests, including stale qualification and restored-schema cases.

Next action: Verify changed executor/schema/package identities invalidate qualification.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 260. IE-260 — Sandboxed file access

**P1 · phase 4 · QUALIFICATION_ONLY · Task kernel and execution broker**

Constrain generated code and tool workers to authorized files and network destinations.

Acceptance: Path traversal and unexpected-network fixtures are blocked before external effects.

Production: `gateway/benchmarks/repository_sandbox.py`, `gateway/benchmarks/sandbox.py`

Behavior tests: `gateway/tests/test_gateway_workspace_qualification.py`

Remaining gap: Production: These files sandbox benchmark candidates, not all arbitrary generated code or all production tool workers. Production worker adapters retain separate filesystem/network restrictions. Qualification: Supported-environment path traversal, symlink/mount escape and unexpected-network adversarial execution on real container hosts.

Next action: Qualify file and network effects before allowing broader executor routes.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 261. IE-261 — Revocation propagation

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Invalidate dispatch authority promptly when accounts, permissions, or user approvals change.

Acceptance: Cached schemas remain navigable but cannot preserve revoked execution rights.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestAuthorizationGuard.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/ToolGrantRevocations.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestAuthorizationGuardTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/ToolGrantRevocationTest.kt`

Remaining gap: Production: No new missing implementation identified in these owners; every cached/prepared secondary adapter must actually call its guard. Qualification: Account/permission/approval revocation races across cached schema, prepared call, reconnect and result release.

Next action: Revoke between prepare and dispatch and confirm cached navigation remains non-executable.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 262. IE-262 — Retention and deletion

**P1 · phase 4 · PARTIAL · Task kernel and execution broker**

Apply deletion and retention consistently across sources, indexes, caches, exports, and backups where supported.

Acceptance: The UI reports deletion scope and any separately retained authorized artifacts accurately.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/backup/CompleteBackupManager.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationDeletion.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchRetentionMigration.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationDeletionReceipt.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationInvocationDeletionSql.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/home/HomeViewModel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/home/HomeScreen.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayOutputDownloadStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringClient.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringRepository.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringViewModel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringPanel.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/backup/CompleteBackupManagerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationDeletionReceiptTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationInvocationDeletionSqlTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayOutputDownloadStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayEngineeringOutputTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayWorkspaceClientTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayEngineeringViewModelTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GatewayAgentWorkspaceViewModelTest.kt`

Remaining gap: This continuation: Deletion exposes observed file cleanup and separate retention. Paid invocation records lose request/usage/policy payloads and original identifiers; ordinary chat-bound rows are covered even without an agent run. Remaining: Production: Research/diagnostic cleanup is reported as requested, not independently proven complete. Exports, backups and remote provider/Gateway records remain separately owned and are explicitly disclosed; this action does not delete those destinations. Qualification: Full Android database/filesystem/deletion-with-shared-drafts/research/restore journeys, failure reporting and user-visible scope confirmation. Android output-staging follow-up: Successful export/discard deletes staged pages; ConversationDeletion and updateTemporary retire active leases and delete exact scoped page/receipt names after canonical owner mutation. Before subsequent export/status listing, bounded reconciliation queries the existing Room retention policy for at most eight staged owners, retires missing/private/temporary owners, preserves eligible owners/unrelated vault keys, and propagates cancellation/unavailable reads without inferring denial. Repository rejects unsupported owners before storage and after configuration reads; final-copy reauthorization occurs after vault reads and before outward writes. Remaining: A process death after canonical owner mutation can leave encrypted staging until the next reconciliation. This is not an atomic Room+vault deletion transaction. Actual Android lifecycle/Keystore/ContentResolver qualification remains pending.

Next action: Add deletion receipt reporting canonical, derived, export and backup scope explicitly.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 263. IE-263 — Cross-account isolation

**P1 · phase 4 · QUALIFICATION_ONLY · Task kernel and execution broker**

Test cache, memory, evidence, and operation keys against account and workspace changes.

Acceptance: Switching accounts never exposes or mutates another account's data.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/permissions/GitHubAuthorizationBoundary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationPrivacyBoundary.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/WorkspaceGitHubAuthorizationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationPrivacyBoundaryTest.kt`

Remaining gap: Production: No universal audit establishes that every cache/memory/evidence/operation key includes all account/workspace dimensions. Qualification: Cross-account switch/revoke/restore with stale caches and pending mutations on each supported route.

Next action: Run account-switch fixtures through cached reads, evidence, memory and writes.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 264. IE-264 — Reversible action previews

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Task kernel and execution broker**

Prepare concrete previews for consequential actions and reuse existing authorization where it applies.

Acceptance: User review shows the actual proposed change and does not add repetitive approval loops.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFixtureApproval.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCard.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/permissions/GitHubAuthorizationBoundaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/GitHubDecisionCardTest.kt`

Remaining gap: Production: This covers supported fixture/repository actions, not every consequential action in every connector. Qualification: Actual plan/preview/permission-change/execute/cleanup journeys showing unchanged authority reused and changed effects require a fresh concrete decision.

Next action: Validate preview digest/scope binding and same-scope authorization reuse.

Prerequisites: IE-025, IE-061, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

### Telemetry and diagnostics

#### 265. IE-265 — Complete invocation records

**P0 · phase 0 · PARTIAL · Telemetry**

Persist each model attempt, provider, model, phase, route, timing, usage availability, and terminal outcome.

Acceptance: The attached empty-invocation case becomes diagnosable without retaining hidden reasoning.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationRoundAccounting.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSource.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticInvocationCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCapture.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservations.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestDispatchContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationLedgerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationPreflightAccountingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticInvocationCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSourceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCaptureTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservationsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerTest.kt`

Remaining gap: Production: Universal adapter and interruption-path coverage is not established. Audit remaining direct/provider-helper paths against the existing ledger and add missing physical-attempt receipts there, preserving deliberate privacy/no-retention behavior. Historical unrecorded calls cannot be reconstructed as zero. Qualification: Run current-head InvocationLedger/InvocationPreflightAccounting and real Room/staged archive tests, including a dispatched empty response, unavailable usage and cancellation. Reproduce the authorized original empty-invocation capture if available; no host helper or source review proves it.

Next action: Qualify metadata capture in real Room/archive flows; preserve deliberate no-retention policies.

Prerequisites: None.

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Scoped JVM helper compilation and 32 regressions passed (12 existing explanation, 8 typed projection, 7 recovery presentation, 5 invocation coverage). Digest boundary uses the existing SHA-256 host stub. This is not Android, device, service or release qualification. Room capture and staged archive integration regression cases were added but require the Android/JVM dependency gate; their mere presence is not execution evidence.

#### 266. IE-266 — End-to-end correlation

**P1 · phase 0 · EXISTING_IMPLEMENTED_UNQUALIFIED · Telemetry**

Join task, attempt, model, tool, worker, evidence, and delivery events with stable identifiers.

Acceptance: One incident can be traced across phone and Gateway without guessing from timestamps.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservations.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubInvocationReceipt.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/RequestDispatchContext.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/context/ExecutionRequestDetails.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt`, `gateway/v14/execution_binding.py`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubContinuationInvocationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticCrashCorrelationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/ExecutionRequestObservationsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerTest.kt`

Remaining gap: Production: The new task lineage is an Android receipt extension, not a complete cross-device event join. Preserve/export matching Gateway task/job/worker/artifact identifiers and join them to the accepted Android task for each route; do not infer missing links from wall time or reused evidence. Qualification: Run a phone-to-Gateway incident with resumed generation, delegated worker, tool receipt and visible delivery, then verify exact identity joins and explicit unavailable edges in the exported archive.

Next action: Join same-run receipts without inferring from timestamps or reused evidence.

Prerequisites: IE-025

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 267. IE-267 — Stage latency spans

**P1 · phase 0 · PARTIAL · Telemetry**

Measure preparation, queueing, model work, tools, persistence, verification, and rendering separately.

Acceptance: The unaccounted portion of the 480-second fixture is attributable or explicitly unavailable.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticCaptureTimings.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDrawTiming.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DispatchStageDiagnostics.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIntervalCoverage.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticCaptureTimingsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDrawTimingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DispatchStageDiagnosticsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIntervalCoverageTest.kt`

Remaining gap: This continuation: Diagnostic capture unions overlapping monotonic spans and reports unobserved/omitted duration, invalid clocks and bounded-retention loss without attributing unmeasured time to CPU/model/tools. Remaining: Production: The interval union covers one diagnostic capture attempt, not the whole task. Preparation, scheduling, model/tool work, persistence, verification and draw spans still need a complete same-task projection in their existing diagnostic owners, with uninstrumented spans explicit rather than assigned a guessed cause. Qualification: Run capture-timing/interval/draw/dispatch tests and an instrumented full task. The original480-second fixture remains unavailable; a newly measured task cannot certify its missing historical interval.

Next action: Add explicit unavailable interval accounting for omitted phases and retain separate clock domains.

Prerequisites: IE-265, IE-266

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 268. IE-268 — Accounting semantics

**P1 · phase 0 · EXISTING_IMPLEMENTED_UNQUALIFIED · Telemetry**

Separate cumulative counters, per-attempt usage, cache tokens, estimates, and billed values.

Acceptance: Aggregators cannot double-count snapshot totals or turn missing usage into zero.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationRoundAccounting.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationUsageEvidence.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticOperationCounts.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticInvocationCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSource.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCapture.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationInvocationDeletionSql.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/CombinedInvocationAccountingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationUsageEvidenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticOperationCountsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticInvocationCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSourceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCaptureTest.kt`

Remaining gap: Production: No new accounting arithmetic defect was established in this review. Maintain these semantics when adding adapters/aggregators; any newly uncovered path must keep unknown usage and billed cost distinct rather than initializing missing measurements to zero. Qualification: Execute cumulative/delta/cache/missing/cancelled usage fixtures and actual Room/archive aggregation with current sources. Compare per-attempt totals against retained provider receipts; estimated usage does not establish billing.

Next action: Run cumulative/delta/missing usage fixtures without coercing unknown to zero.

Prerequisites: IE-049, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Scoped JVM helper compilation and 32 regressions passed (12 existing explanation, 8 typed projection, 7 recovery presentation, 5 invocation coverage). Digest boundary uses the existing SHA-256 host stub. This is not Android, device, service or release qualification. Room capture and staged archive integration regression cases were added but require the Android/JVM dependency gate; their mere presence is not execution evidence.

#### 269. IE-269 — Useful-output metrics

**P1 · phase 1 · PARTIAL · Telemetry**

Measure first useful finding, criterion progress, final persistence, and visible delivery independently.

Acceptance: A progress notice cannot satisfy the final-answer latency metric.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/chat/GenerationCompletionStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDrawTiming.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackClock.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechPlaybackBenchmark.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackReceipt.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackProgress.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackReceipts.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/TaskProgressObservation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/TaskProgressTiming.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/RunDiagnosticJournal.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticTimeline.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionTelemetry.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChatProgress.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceBook.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ReadinessDiagnosticsCard.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDrawTimingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechPlaybackMeasurementTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/TaskProgressTimingTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/RunDiagnosticJournalTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticTimelineTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionTelemetryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidenceElaborationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCriterionProgressCheckpointTest.kt`

Remaining gap: Typed source-backed useful-finding and persisted criterion-transition observations now originate after GitHub admission/current-epoch checkpoint persistence. Digest-only journal metadata and same-session timing remain separate from progress text, final commit and visible delivery, with explicit absent/incomparable clocks. Remaining production: ordinary-answer, research and Gateway useful-output adapters require their own canonical evidence hooks. Hosted complete EvidenceBook/ChatProgress/journal tests, Compose actual draw and device delivery qualification remain pending.

Next action: Test first useful finding, persisted final and actual visible final separately.

Prerequisites: IE-025, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 270. IE-270 — Blocker analytics

**P1 · phase 1 · PARTIAL · Telemetry**

Track recurring blockers by cause, recovery action, changed prerequisites, and user impact.

Acceptance: Repeated expiry or binding failures are grouped without multiplying duplicate projections.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIncidentTracker.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummary.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIncidentTrackerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummaryTest.kt`

Remaining gap: Production: Current incident identity/count projection is narrower than analysis by affected goal, changed prerequisite, recovery action and user impact over time. Extend the existing incident/summary projection with those source-backed dimensions and unknown states; do not merge independent operations just because their error code matches. Qualification: Replay repeated expiry and binding failures with overlapping projections and independently review cause grouping. Compare distinct physical operations, recovered metadata reads and repeated views without multiplying issue counts.

Next action: Replay repeated expiry/binding cases with overlapping diagnostic projections.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 271. IE-271 — Evidence completeness telemetry

**P1 · phase 0 · EXISTING_IMPLEMENTED_UNQUALIFIED · Telemetry**

Report retained, omitted, disabled, evicted, unavailable, and intentionally excluded evidence separately.

Acceptance: The 95% stage figure is never labeled 95% of history or total execution visibility.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCapture.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticInvocationCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSource.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIntervalCoverage.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCaptureTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticInvocationCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSourceTest.kt`

Remaining gap: Production: No additional concrete code defect was established for the existing coverage projection. New stores and eviction paths must populate explicit evidence-availability reasons in DiagnosticDatabaseSource/StagedDiagnosticCapture instead of inheriting a misleading stage-complete label. Qualification: Execute complete/empty/missing-table/retention-disabled/evicted/omitted-row cases through actual Room capture and archive validation. A95% stage figure remains a stage-progress observation only.

Next action: Qualify complete, empty, missing-table and omitted-row captures in the full diagnostics pipeline.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Scoped JVM helper compilation and 32 regressions passed (12 existing explanation, 8 typed projection, 7 recovery presentation, 5 invocation coverage). Digest boundary uses the existing SHA-256 host stub. This is not Android, device, service or release qualification. Room capture and staged archive integration regression cases were added but require the Android/JVM dependency gate; their mere presence is not execution evidence.

#### 272. IE-272 — Efficient diagnostic export

**P1 · phase 1 · QUALIFICATION_ONLY · Telemetry**

Export an index and bounded payloads with shared hydration, redaction, and digest work.

Acceptance: Export latency improves on fixed fixtures while omissions remain explicit.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticCaptureTimings.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSource.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportDeduplicator.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIntervalCoverage.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticCaptureTimingsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticRedactionReuseTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCaptureHeapTest.kt`

Remaining gap: Production: No new performance defect was established in this scoped source review. Optimize only measured remaining hot paths under the same privacy/retention policy; removing omitted-evidence declarations to improve a benchmark would change the contract. Qualification: Measure repeated identical fixture exports for wall time, peak heap, payload size and explicit omissions. The added elapsed accounting is instrumentation, not measured proof of speedup.

Next action: Measure export wall time and peak heap with identical privacy/retention policies.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 273. IE-273 — Privacy-aware trace controls

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Telemetry**

Let users choose useful diagnostic detail with clear limits and safe defaults.

Acceptance: Sensitive payload logging is deliberate and metadata remains sufficient for basic recovery.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/accounting/InvocationLedger.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticContentPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/LocalDiagnosticsPolicy.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticInvocationCoverage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSource.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCapture.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PolicyShadowObservation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationInvocationDeletionSql.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticContentPolicyTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticTrackingPreferenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticInvocationCoverageTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticDatabaseSourceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/StagedDiagnosticCaptureTest.kt`

Remaining gap: Production: No new trace-control defect was established in this review. Every new receipt field must continue through existing policy/redaction/deletion owners, and compatibility readers must not recover deliberately erased request metadata. Qualification: Run default/off/on, private/temporary chat, archive and deletion cases against current Android persistence. Verify metadata-only recovery remains useful while actual payload logging stays opt-in.

Next action: Qualify default/off/on retention behavior and verify metadata survives archive validation.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Scoped JVM helper compilation and 32 regressions passed (12 existing explanation, 8 typed projection, 7 recovery presentation, 5 invocation coverage). Digest boundary uses the existing SHA-256 host stub. This is not Android, device, service or release qualification. Room capture and staged archive integration regression cases were added but require the Android/JVM dependency gate; their mere presence is not execution evidence.

#### 274. IE-274 — Clock-domain discipline

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Telemetry**

Use monotonic durations, wall-clock observations, and explicit cross-device clock metadata.

Acceptance: Clock changes cannot create negative runtimes or misleading cross-device order.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticCaptureTimings.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticClockReconciliation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIntervalCoverage.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticCaptureTimingsTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticClockReconciliationTest.kt`

Remaining gap: Production: No universal cross-device total order is possible from existing wall timestamps. Future cross-device views must retain clock-domain/anchor uncertainty and causal identifiers; complete task-stage projection still belongs with IE267 rather than subtracting unrelated clocks. Qualification: Run wall-clock jumps, process changes, delayed delivery, invalid/omitted spans and unrelated-device-domain fixtures; verify missing or invalid measurements stay unknown.

Next action: Run clock-jump and unrelated-domain fixtures with explicit uncertainty.

Prerequisites: IE-025, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 275. IE-275 — Causal incident summaries

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Telemetry**

Generate concise incident reports with observed failure, affected goal, evidence, hypothesis, and next test.

Acceptance: The report does not invent a root cause when the necessary span is missing.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticFailureSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIncidentTracker.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticFailureSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticIncidentClassificationTest.kt`

Remaining gap: Production: A general user-facing report with separately labeled hypothesis and next discriminating test is not established by the current compact failure JSON. Build that projection from the existing summary/evidence owner, retaining observed failure and affected criterion separately from interpretation; never fill a missing span with a fabricated cause. Qualification: Use captured cases and independent review to confirm correct causal invocation, current verdict, missing evidence, hypothesis labels and safe next tests. No natural-language diagnostic accuracy is certified by static source checks.

Next action: Keep missing-span hypotheses distinct from observed cause and proposed test.

Prerequisites: IE-025, IE-073

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 276. IE-276 — Operational quality dashboard

**P1 · phase 1 · PARTIAL · Telemetry**

Display completion, recovery, loops, unsupported claims, delivery, cost, and responsiveness by task family.

Acceptance: A single aggregate score cannot hide a failing workflow or missing telemetry.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummary.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummary.kt`, `gateway/benchmarks/engineering_qualification.py`, `gateway/benchmarks/architecture_corpus.py`, `gateway/benchmarks/architecture_quality.py`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/DiagnosticExportSummaryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/DiagnosticExportSummaryTest.kt`, `gateway/tests/test_gateway_engineering_qualification_measurements.py`, `gateway/tests/test_gateway_architecture_corpus.py`, `gateway/tests/test_gateway_architecture_quality.py`

Remaining gap: Production: The offline corpus report is not a full operational task-family dashboard. Add a projection across actual task completion/recovery/loop/claim/delivery/cost/responsiveness owners with denominators and absent telemetry, keeping independent metrics visible rather than combining them into one score. Qualification: Collect authorized real candidate/reference outputs on identical frozen packets, fresh private tasks and human usefulness ratings. Corpus self-tests do not establish calibrated model confidence, product parity or live workflow quality.

Next action: Collect authorized candidate and reference responses for the same frozen packet; independently evaluate fresh private tasks and human usefulness before claiming calibrated confidence or product comparability.

Prerequisites: IE-025, IE-073

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

### Evaluation and benchmarking

#### 277. IE-277 — Conversation replay corpus

**P0 · phase 0 · PARTIAL · Evaluation harness**

Convert the five captured requests into regression fixtures, labeling synthetic replacements for omitted source bodies.

Acceptance: Tests reproduce missing history, fragment loops, binding failure, expiry, and verification regression.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubOutputContinuationSession.kt`, `gateway/benchmarks/large_pr_retrieval.py`, `gateway/benchmarks/preview_study.py`, `gateway/benchmarks/architecture_corpus.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchReplayManifest.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubContinuationInvocationTest.kt`, `gateway/tests/test_gateway_preview_study.py`, `gateway/tests/test_gateway_architecture_corpus.py`

Remaining gap: Production: Import exact authorized versions of the five captured requests when available, bind source/evidence identities and replay through existing task/context/tool owners. Complete any missing end-to-end regression harness for their observed missing-history, fragment-loop, binding, expiry and verification transitions. Qualification: Original omitted source bodies/traces remain missing; deterministic synthetic cases can qualify their own behavior only. Historical reproduction requires the exact authorized captures and current-path replay receipts.

Next action: Build explicitly synthetic regressions and import exact authorized captures only when supplied.

Prerequisites: None.

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 278. IE-278 — Model-isolated evaluation

**P1 · phase 3 · QUALIFICATION_ONLY · Evaluation harness**

Give models identical evidence and questions to measure reasoning separately from tools and orchestration.

Acceptance: Results identify model limitations without blaming unrelated transport or UI behavior.

Production: `gateway/benchmarks/context_experiment.py`, `gateway/benchmarks/product_trials.py`

Behavior tests: `gateway/tests/test_gateway_native_product_trials.py`

Remaining gap: Production: No specific missing production component was established for the bounded same-evidence comparison. Any additional model route needs an adapter that preserves the identical frozen packet and records its actual admitted model/settings separately from requested settings. Qualification: Run fresh same-evidence model comparisons with independent grades, disclosed unavailable tools and matched allowed resources. No such campaign was executed by this code pass.

Next action: Run matched models against immutable evidence with independent grades.

Prerequisites: IE-277

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 279. IE-279 — Harness-isolated evaluation

**P1 · phase 3 · PARTIAL · Evaluation harness**

Run the same model against old and redesigned orchestration using fixed tool fixtures.

Acceptance: Measured gains can be attributed to architecture under the stated conditions.

Production: `gateway/benchmarks/campaign.py`, `gateway/benchmarks/context_experiment.py`

Behavior tests: `gateway/tests/test_gateway_native_campaigns.py`

Remaining gap: Production: A full old/new orchestration comparison is broader than current context-selection arms. Establish an explicit recorded harness-variant/source identity and replay binding for the same model/tool fixtures before attributing planner, memory, reviewer or delegation gains to architecture. Qualification: Execute the paired old/new harness campaign with fixed model, tools, evidence, settings and budgets; report changed/missing inputs and inconclusive results. Existing context-arm tests alone cannot certify the broader redesign.

Next action: Freeze the model and fixture identities, compare architecture variants and report exclusions.

Prerequisites: IE-277, IE-265

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 280. IE-280 — Product comparison

**P1 · phase 5 · QUALIFICATION_ONLY · Evaluation harness**

Compare matched tasks against a specified ChatGPT configuration, date, tools, and accessible evidence.

Acceptance: Unmatched model, environment, and tool differences are disclosed in every comparison.

Production: `gateway/benchmarks/product_cli.py`, `gateway/benchmarks/product_trials.py`

Behavior tests: `gateway/tests/test_gateway_native_product_trials.py`

Remaining gap: Production: No new defect was established in the existing comparison path. Each additional product configuration must remain explicitly identified, and unavailable capabilities must be disclosed rather than silently replaced. Qualification: Collect a dated matched ChatGPT configuration and GPT Mobile observations with authorized accessible evidence and independent grades. No current matched product comparison is supplied by implementation tests.

Next action: Run the frozen comparison and disclose all unmatched capabilities and environments.

Prerequisites: IE-279, IE-281, IE-282

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 281. IE-281 — Representative task corpus

**P1 · phase 0 · IMPLEMENTED_THIS_RUN · Evaluation harness**

Create a 240-case initial suite across dialogue, research, coding, recovery, context, voice, and authorization.

Acceptance: Development, held-out, and adversarial cases are separated and versioned.

Production: `gateway/benchmarks/architecture_corpus.py`, `gateway/benchmarks/architecture-corpus-v1.json`, `gateway/benchmarks/product_cli.py`

Behavior tests: `gateway/tests/test_gateway_architecture_corpus.py`

Remaining gap: Production: No additional defect was established in this authored contract corpus. Its representative breadth remains narrower than real interactive/device tasks; add versioned end-to-end cases/private evaluation collections when extending claims beyond bounded structured contracts. Qualification: Run actual candidate responses with independent grading, device/service tasks and contamination disclosure. Public held-out labels do not make the corpus a private unseen benchmark.

Next action: Collect actual candidate responses and independent product/device/service/human evaluation; maintain public-held-out contamination disclosure.

Prerequisites: IE-277

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: 11 focused Python regressions passed, including every authored expected and wrong control, split/digest/type/abstention/confidence validation and CLI no-dispatch behavior. These authored synthetic contracts do not claim production execution, human review, secret holdout isolation, model calibration or ChatGPT parity.

#### 282. IE-282 — Independent answer grading

**P1 · phase 3 · QUALIFICATION_ONLY · Evaluation harness**

Use explicit rubrics, blinded human review, and deterministic checks where possible.

Acceptance: Reviewers score usefulness and correctness without knowing which system produced the answer.

Production: `gateway/benchmarks/grader_manifest.py`, `gateway/benchmarks/preview_study.py`, `gateway/benchmarks/product_trials.py`, `gateway/benchmarks/architecture_corpus.py`

Behavior tests: `gateway/tests/test_gateway_benchmark_independent_grader.py`, `gateway/tests/test_gateway_preview_study.py`, `gateway/tests/test_gateway_architecture_corpus.py`

Remaining gap: Production: Maintain task-specific rubrics and evaluator adapters for semantic real-world outputs as the corpus expands. The current deterministic JSON-contract grader is not itself a semantic/human usefulness grader. Qualification: Obtain blinded independent human ratings, rubric versions and inter-rater agreement on actual responses. Implementation of a grading endpoint does not constitute independent grading evidence.

Next action: Obtain blinded ratings with rubrics, inter-rater agreement and honest missing grades.

Prerequisites: IE-281

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 283. IE-283 — Fault injection

**P1 · phase 2 · QUALIFICATION_ONLY · Evaluation harness**

Exercise process death, network loss, schema drift, partial pages, branch movement, and uncertain writes.

Acceptance: Failures preserve scope and state or expose a precise unsupported boundary.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpoint.kt`, `gateway/benchmarks/campaign.py`, `gateway/tests/test_gateway_artifact_resume.py`, `gateway/tests/test_gateway_schedule_recovery.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSchemaCompatibility.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePlaybackReceipts.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubTaskRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpointTest.kt`

Remaining gap: Production: A unified exhaustive fault campaign covering every supported task owner is not established. Add missing scenario adapters to existing test/campaign owners when an uncovered process-death/network/schema/page/head/uncertain-write path is identified, preserving exact task/source identities. Qualification: Execute the full fault matrix on current Android/Gateway/native routes and record precise unsupported boundaries. Host storage tests do not prove handset process-death, network or uncertain remote-effect behavior.

Next action: Run bounded fault campaigns and retain exact unsupported boundaries.

Prerequisites: IE-277

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 284. IE-284 — Device and route matrix

**P1 · phase 4 · QUALIFICATION_ONLY · Evaluation harness**

Test supported Android hardware, Windows Gateway, local models, cloud routes, and protocol versions.

Acceptance: Results state exact environment and avoid extrapolating host tests to handset behavior.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechExecutionEvidence.kt`, `gateway/benchmarks/campaign.py`, `gateway/benchmarks/phone_ci.py`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechBenchmarkEvidenceExportTest.kt`, `gateway/tests/test_gateway_phone_benchmark.py`

Remaining gap: Production: No new matrix execution component defect was established. Add an explicit supported row/adapter for any newly claimed hardware, model, protocol or route rather than extrapolating an existing host row. Qualification: Run exact Android hardware/OS/model/accelerator, Windows Gateway, cloud-provider and protocol combinations. This pass has no handset or native Windows execution; local Android compilation was denied by the production memory guard.

Next action: Qualify supported hardware/model/runtime rows and keep host rows separate.

Prerequisites: IE-277

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 285. IE-285 — Statistical reporting

**P1 · phase 5 · QUALIFICATION_ONLY · Evaluation harness**

Repeat variable tasks and report distributions, confidence intervals, denominators, and exclusions.

Acceptance: Close or noisy comparisons are labeled inconclusive rather than promoted as superiority.

Production: `gateway/benchmarks/calibration.py`, `gateway/benchmarks/product_trials.py`, `gateway/benchmarks/context_experiment.py`

Behavior tests: `gateway/tests/test_gateway_native_product_trials.py`

Remaining gap: Production: No concrete statistical-reporting implementation defect was established in the reviewed report functions. New metrics need explicit missingness, independent-family grouping and preregistered comparisons; repeated variants cannot be treated as independent tasks. Qualification: Collect enough real repeats/families and retain cancelled/failed/excluded trials. Validate assumptions and report uncertainty; no observed superiority follows from unit tests or a synthetic fixture count.

Next action: Report denominator, failed/cancelled trials, distributions and inconclusive comparisons.

Prerequisites: IE-281, IE-282

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 286. IE-286 — Ablation studies

**P2 · phase 5 · PARTIAL · Evaluation harness**

Disable routing, memory, reviewers, or delegation separately to measure each feature's contribution.

Acceptance: Features remain enabled by default only when they justify their added cost and complexity.

Production: `gateway/benchmarks/context_experiment.py`, `gateway/benchmarks/variants.py`

Behavior tests: `gateway/tests/test_gateway_native_campaigns.py`

Remaining gap: Production: Add versioned component-ablation configurations and dispatch bindings in the existing campaign/experiment owners for routing, memory, reviewer and delegation toggles, while holding evidence/model/permissions/budgets fixed. Record the selected component state in each trial. Qualification: Run each ablation with actual response quality, latency, cost and maintenance/rollback effects before justifying default enablement. Current context-only arms cannot establish every component contribution.

Next action: Run controlled component removals with quality, latency, cost and rollback measures.

Prerequisites: IE-279

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 287. IE-287 — Benchmark run durability

**P1 · phase 4 · EXISTING_IMPLEMENTED_UNQUALIFIED · Evaluation harness**

Persist benchmark setup, case progress, revocation, resume, and final results as ordinary durable tasks.

Acceptance: An interrupted benchmark resumes safely and cannot reuse invalid qualification.

Production: `gateway/benchmarks/campaign.py`, `gateway/benchmarks/store.py`, `gateway/benchmarks/architecture_corpus.py`

Behavior tests: `gateway/tests/test_gateway_benchmark_campaigns.py`, `gateway/tests/test_gateway_benchmark_patch_recovery.py`, `gateway/tests/test_gateway_architecture_corpus.py`

Remaining gap: Production: No new store durability defect was established in this read-only review. Any resumed/native campaign route must use the existing durable owner and revalidate runtime, task, grader and revocation identity rather than copy old qualification. Qualification: Interrupt and resume real campaigns, revoke or change runtime/grader/source identity, and verify stale results remain invalid. A saved JSON record alone is not proof of resumed execution.

Next action: Resume saved campaign identity without reusing revoked qualification.

Prerequisites: IE-025, IE-028, IE-037

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 288. IE-288 — Regression release gates

**P1 · phase 5 · PARTIAL · Evaluation harness**

Block qualification on unsupported completion claims, duplicate effects, lost state, or broken critical workflows.

Acceptance: Passing unrelated test counts cannot override a failing user-journey gate.

Production: `gateway/benchmarks/campaign.py`, `scripts/validate-local.sh`, `scripts/check_architecture_owners.py`, `docs/architecture/authority-boundaries.json`, `.github/workflows/pr-validation.yml`

Behavior tests: `gateway/tests/test_gateway_benchmark_qualification.py`, `scripts/tests/test_architecture_owners.py`, `scripts/tests/test_ci_modernization.py`

Remaining gap: This continuation: Static ownership checks enforce six canonical owners, selected exclusive mutations, portable-domain imports, an explicit shrinking reverse-dependency list, observer-only research storage and mandatory early Android journey classes. Remaining: Production: The selected test list is still a subset. Add missing end-to-end mobile/Gateway, process-death, native audio and release-upgrade journeys to the appropriate mandatory gates, and ensure release/qualification promotion consumes their actual outcomes rather than test-name presence or unrelated pass counts. Qualification: Run current-head hosted Android and platform gates; retain failures, skips and unavailable stages. The source checker proves tests are selected, not that they executed or that their journeys passed.

Next action: Add dependency-selected journey gates before broad rollout; root owns final gate integration.

Prerequisites: IE-277, IE-279, IE-283

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

### Migration and architectural maintenance

#### 289. IE-289 — Current-component inventory

**P1 · phase 0 · IMPLEMENTED_THIS_RUN · Architecture and migration**

Map every requirement to existing code, authoritative owner, integration gap, and proof of behavior.

Acceptance: No new manager is added without checking the current branch for an equivalent mechanism.

Production: `docs/architecture/feature-map.json`, `scripts/generate_repository_reference.py`, `scripts/check_intelligence_architecture.py`, `docs/architecture/intelligence-upgrade.json`, `docs/architecture/authority-boundaries.json`, `scripts/check_architecture_owners.py`

Behavior tests: `scripts/tests/test_repository_reference.py`, `scripts/tests/test_intelligence_architecture.py`

Remaining gap: Production: Keep the inventory synchronized with each owner change and attach actual behavior proof; a path mapping is navigation, not a full semantic audit. Broader duplicate-state-owner discovery beyond the explicitly reviewed owners remains architecture review work. Qualification: Run source/reference/owner validation on the complete pushed checkout. Verify exact current source hashes and qualifying receipts; source-map coverage cannot substitute for behavior qualification.

Next action: Maintain exact-source evidence and update each qualification stage only after its real gate completes.

Prerequisites: None.

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 290. IE-290 — Small authoritative core

**P1 · phase 0 · PARTIAL · Architecture and migration**

Consolidate task, planning, execution, evidence, verification, context, routing, and delivery boundaries.

Acceptance: Each kind of durable state has one documented owner and mutation path.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/chat/ReplyPublicationDao.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/dao/AgentPersistenceDao.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStore.kt`, `scripts/check_architecture_owners.py`, `docs/architecture/authority-boundaries.json`, `.github/workflows/pr-validation.yml`, `scripts/validate-local.sh`, `docs/architecture/authority-boundaries.md`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskContractPersistenceTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStoreTest.kt`, `scripts/tests/test_architecture_owners.py`, `scripts/tests/test_ci_modernization.py`

Remaining gap: This continuation: Static ownership checks enforce six canonical owners, selected exclusive mutations, portable-domain imports, an explicit shrinking reverse-dependency list, observer-only research storage and mandatory early Android journey classes. Remaining: Production: Six named owners and one exclusively checked mutation do not cover every durable state/mutation path. Complete the task/evidence/context/routing/delivery ownership review, add enforceable boundaries to existing owners and retire duplicate or reverse dependencies only after compatible callers migrate. Qualification: Exercise owner-fence/concurrency/deletion/recovery tests across actual persistence and devices. Static source checks do not prove reflection/generated/native or dynamically dispatched writes remain exclusive.

Next action: Document existing owners and refuse parallel durable managers for the same state.

Prerequisites: IE-289

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 291. IE-291 — Compatibility adapters

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Architecture and migration**

Keep existing Kotlin, Python, native, and connector paths behind explicit contracts during migration.

Acceptance: Users retain working routes while one boundary changes at a time.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/GitHubOperationTool.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanContract.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderSessionDispatcher.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSchemaCompatibility.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFinalExplanationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanTest.kt`

Remaining gap: Production: Retain existing readers until each persisted-version and active-task dependency is covered; add a scoped compatibility adapter when a changed boundary lacks one. Do not remove routes based only on the existence of the new implementation. Qualification: Run integrated Kotlin/Python/native/connector route parity and supported old-version fixtures. Current host boundary tests do not prove actual provider/native compatibility.

Next action: Retain old readers until migration and active-task dependencies are accounted for.

Prerequisites: IE-289, IE-290

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 292. IE-292 — Non-executing shadow evaluation

**P1 · phase 5 · PARTIAL · Architecture and migration**

Compare new planning and verification decisions against live inputs without duplicating external effects.

Acceptance: Shadow mode produces observations only and cannot dispatch writes or spend extra user budget silently.

Production: `gateway/benchmarks/context_experiment.py`, `gateway/benchmarks/variants.py`, `gateway/benchmarks/architecture_corpus.py`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/PolicyShadowObservation.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/TaskObjectiveLineage.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt`

Behavior tests: `gateway/tests/test_gateway_native_campaigns.py`, `gateway/tests/test_gateway_architecture_corpus.py`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/PolicyShadowObservationTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerTest.kt`

Remaining gap: This continuation: Fresh native tool receipts contain bounded active/candidate policy observations. The candidate is never selected and has no execution or budget authority; unsupported domains remain unavailable. Remaining: Production: The production shadow is scoped to native accepted tool exclusions. Broader planner/verifier decisions still need pure observer adapters at their existing accepted decision owners; do not introduce candidate dispatch, paid model evaluation or a parallel task manager to label this complete. Qualification: PolicyShadowObservation/TaskObjective tests pass in the scoped host; the actual AgentRunner no-effects regression must run in hosted Android CI. Validate broader adoption separately and preserve candidate-unavailable states.

Next action: Define observer-only shadow records at the accepted decision boundary and regression-test no effects.

Prerequisites: IE-277, IE-279, IE-290

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 293. IE-293 — Dependency-based rollout

**P1 · phase 0 · PARTIAL · Architecture and migration**

Release foundational state and evidence repairs before advanced routing and extra agents.

Acceptance: Later features remain gated on the reliability requirements they depend on.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceDependencies.kt`, `scripts/generate_repository_reference.py`, `scripts/check_intelligence_architecture.py`, `docs/architecture/intelligence-upgrade.json`, `scripts/check_architecture_owners.py`, `docs/architecture/authority-boundaries.json`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceDependenciesTest.kt`, `scripts/tests/test_repository_reference.py`, `scripts/tests/test_intelligence_architecture.py`

Remaining gap: Production: A validated documentation graph is not runtime feature activation. Wire the applicable existing feature-selection owner to recorded, current-source foundation qualification before enabling dependent advanced paths; define fail-closed missing/revoked-evidence behavior without adding a competing state owner. Qualification: Test activation and rollback with absent, stale, failed and revoked prerequisite evidence. Current ledger/reference validation alone cannot certify dependency-based rollout.

Next action: Make later feature activation depend on recorded foundation qualification.

Prerequisites: IE-289, IE-277

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 294. IE-294 — Backward-compatible migrations

**P1 · phase 1 · EXISTING_IMPLEMENTED_UNQUALIFIED · Architecture and migration**

Test pending-task, message, backup, profile, and evidence migrations across supported versions.

Acceptance: An upgrade preserves existing backups and resumable work or explains supported recovery.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/backup/CompleteBackupManager.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/ChatDatabaseV2Migrations.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchRetentionMigration.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSchemaCompatibility.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshot.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/backup/CompleteBackupManagerTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/backup/CompleteBackupSearchCompatibilityTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshotTest.kt`

Remaining gap: Compatibility follow-up: valid historical version4 Combined policies resume without changing saved policy, snapshot bytes or digest; modified constraints, version5 detail mismatches and unknown newer contracts remain rejected. Production: Complete the supported-version fixture matrix and implement any uncovered migration in its canonical database/backup/research owner. Research newer-schema parking is scoped and does not establish backward compatibility for every profile, message, task and evidence format. Qualification: Run actual old backups, active/resumable tasks, profile/message revisions and evidence upgrades through Android migration/restore, including partial/interrupted restore. No supported-version matrix was completed locally.

Next action: Run old backup and active-task migration fixtures before release.

Prerequisites: IE-025, IE-036, IE-289

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 295. IE-295 — Rollback continuity

**P1 · phase 1 · PARTIAL · Architecture and migration**

Design rollback to preserve or safely park tasks created under the newer schema.

Acceptance: Rollback cannot silently discard tasks or replay uncertain operations.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/feature/ResearchRetentionMigration.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSchemaCompatibility.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStore.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskIndex.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ResearchStorageRecoveryCard.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshot.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/home/HomeViewModel.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/home/HomeScreen.kt`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRecoveryCheckpointProjectionTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskStoreTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSchemaCompatibilityTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CombinedRecoverySnapshotTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchTaskIndexTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/home/HomeResearchRecoveryTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/ResearchStorageRecoveryCardTest.kt`

Remaining gap: Newer task/execution schemas preserve original bytes and cannot resume through legacy fallback. Unassigned preserved records now appear on Home with version/recovery details and no invented conversation or execution controls. Frozen version-four Combined contracts remain byte/digest-preserving. Remaining production: other persisted-domain schemas are separate owners; no universal downgrade migration. Host filesystem tests use a declared AtomicFile port; actual Android AtomicFile and Home/Compose recovery journeys require hosted/device evidence.

Next action: Reject destructive downgrade and retain newer tasks with explicit compatible recovery.

Prerequisites: IE-036, IE-294

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 296. IE-296 — Single feature selection

**P1 · phase 1 · PARTIAL · Architecture and migration**

Route each task to one qualified implementation path and record the choice.

Acceptance: Feature flags cannot activate competing old and new state owners simultaneously.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkSuiteRegistry.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLookupRoute.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechBackend.kt`, `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderSessionDispatcher.kt`, `docs/architecture/authority-boundaries.json`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubLookupRouteTest.kt`, `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceBackendQualificationTest.kt`

Remaining gap: Production: Record the chosen implementation/version under each existing accepted task/route owner and reject competing old/new durable owners for that task. A cross-subsystem consistent selection receipt and activation/revocation policy remains incomplete; static unique class names do not provide it. Qualification: Test active flag/version changes, resumed tasks and fallback under the same accepted identity, including proof that two old/new state owners cannot run concurrently.

Next action: Record selected implementation per accepted task and prevent simultaneous owners.

Prerequisites: IE-289, IE-290

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 297. IE-297 — Legacy-path retirement

**P1 · phase 5 · PARTIAL · Architecture and migration**

Remove obsolete coordinators, duplicated ledgers, and compatibility branches after parity is demonstrated.

Acceptance: Retired paths have no remaining callers, migrations, or active-task dependencies.

Production: `app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanContract.kt`, `scripts/generate_repository_reference.py`, `scripts/check_architecture_owners.py`, `docs/architecture/authority-boundaries.json`, `.github/workflows/pr-validation.yml`, `scripts/validate-local.sh`

Behavior tests: `app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchPlanTest.kt`, `scripts/tests/test_repository_reference.py`, `scripts/tests/test_architecture_owners.py`, `scripts/tests/test_ci_modernization.py`

Remaining gap: The finite owner checker now covers imports, explicit qualified references, quoted Kotlin identifiers/templates and deferred raw-mutation references, with 48 early Android classes. Existing migration debt is 23 imports plus 31 qualified references verified at immutable fa4fbcab. Remaining production: migrate those contracts and prove caller/persisted-task parity before retirement; compiler-resolved aliases, generated/native/reflection paths and unlisted authorities are not certified. Qualification remains current compiler/runtime/device evidence beyond these lexical controls.

Next action: Inventory callers and persisted versions before removing any compatibility route.

Prerequisites: IE-279, IE-294, IE-295, IE-296

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 298. IE-298 — Architecture dependency rules

**P1 · phase 1 · PARTIAL · Architecture and migration**

Enforce clear module interfaces and prevent UI, provider, or formatter code from owning task authority.

Acceptance: Dependency checks catch new cycles and unauthorized state mutation paths.

Production: `scripts/generate_architecture_index.py`, `scripts/generate_repository_reference.py`, `scripts/check_intelligence_architecture.py`, `docs/architecture/intelligence-upgrade.json`, `scripts/check_architecture_owners.py`, `docs/architecture/authority-boundaries.json`, `.github/workflows/pr-validation.yml`, `scripts/validate-local.sh`, `scripts/tests/test_architecture_owners.py`, `docs/architecture/authority-boundaries.md`

Behavior tests: `scripts/tests/test_repository_reference.py`, `scripts/tests/test_intelligence_architecture.py`, `scripts/tests/test_architecture_owners.py`, `scripts/tests/test_ci_modernization.py`

Remaining gap: The finite owner checker now covers imports, explicit qualified references, quoted Kotlin identifiers/templates and deferred raw-mutation references, with 48 early Android classes. Existing migration debt is 23 imports plus 31 qualified references verified at immutable fa4fbcab. Remaining production: migrate those contracts and prove caller/persisted-task parity before retirement; compiler-resolved aliases, generated/native/reflection paths and unlisted authorities are not certified. Qualification remains current compiler/runtime/device evidence beyond these lexical controls.

Next action: Add explicit layer/owner checks to root-owned architecture validation.

Prerequisites: IE-289, IE-290

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 299. IE-299 — Performance and quality reviews

**P2 · phase 5 · QUALIFICATION_ONLY · Architecture and migration**

Review each upgrade for measured benefit, maintenance cost, and rollback impact.

Acceptance: Low-value features can be simplified or removed instead of accumulating indefinitely.

Production: `gateway/benchmarks/context_experiment.py`, `gateway/benchmarks/product_trials.py`, `macrobenchmark/src/main/kotlin/dev/chungjungsoo/gptmobile/benchmark/AppPerformanceBenchmark.kt`

Behavior tests: `gateway/tests/test_gateway_native_product_trials.py`

Remaining gap: Production: No concrete additional evaluation-component defect was established. The maintenance/release process still needs a per-upgrade decision record linking measured benefit, operational complexity, rollback cost and keep/simplify/remove disposition; generic benchmark availability is not that review. Qualification: Collect matched actual measurements and independent quality review for every upgrade. Include failures, maintenance work and rollback effects; no fresh product/device campaign was executed by this implementation pass.

Next action: Require matched evaluation and a removal/rollback decision at feature review.

Prerequisites: IE-279, IE-288

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

#### 300. IE-300 — Living qualification record

**P1 · phase 5 · IMPLEMENTED_THIS_RUN · Architecture and migration**

Publish versioned capability, limitation, migration, and acceptance evidence with each qualified release.

Acceptance: A feature is labeled planned, implemented, tested, device-qualified, or released according to evidence.

Production: `docs/architecture/feature-map.json`, `scripts/generate_repository_reference.py`, `scripts/check_intelligence_architecture.py`, `docs/architecture/intelligence-upgrade.json`, `docs/repairs/evidence/intelligence-completion-2026-12-06/README.md`, `docs/repairs/evidence/intelligence-completion-2026-12-06/historical-evidence-invalidations.json`, `docs/architecture/authority-boundaries.json`

Behavior tests: `scripts/tests/test_repository_reference.py`, `scripts/tests/test_intelligence_architecture.py`

Remaining gap: Production: Keep release records bound to the actual shipped commit and each qualifying evidence lane. Connect release publication to those records without promoting planned/implemented/host-tested items to device/provider/released states; broad implementation residuals remain in their own rows. Qualification: Refresh the record only from current-source hosted Android, device, provider, quality and signed release evidence. The local Android guard refusal and incomplete local full-history scan must remain explicit; neither is a pass.

Next action: Maintain exact-source evidence and update each qualification stage only after its real gate completes.

Prerequisites: IE-288, IE-294, IE-295

Qualification: host: SCOPED_PASS, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source and existing test contracts were reviewed; this row does not claim those tests were rerun or that Android, device, service, human-review or release qualification has occurred in this feature pass.

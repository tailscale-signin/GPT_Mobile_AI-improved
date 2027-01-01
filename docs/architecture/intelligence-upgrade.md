Warning: truncated output (original token count: 135669)
Total output lines: 6679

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

Limit: Source reconciliation identifies the named production mechanisms and concrete missing or unqualified acceptance scope. Listed regression files are relevant source evidence, not a claim they executed in this run. Portable host results, when separately recorded, do not qualify full Android/Room, Windows/Gateway, live provider/authentication, or hosted current-head execution. Portable diagnosis receipt: intake/diagnosis-host/receipt.json (7 tests; whole ledger and exact digest declaration). Full EvidenceBook restart test is added but …115669 tokens truncated…the same model/tool fixtures before attributing planner, memory, reviewer or delegation gains to architecture. Qualification: Execute the paired old/new harness campaign with fixed model, tools, evidence, settings and budgets; report changed/missing inputs and inconclusive results. Existing context-arm tests alone cannot certify the broader redesign.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

Qualification: host: NOT_RUN, android: NOT_RUN, device: NOT_RUN, live_provider: NOT_RUN, quality: NOT_RUN, release: NOT_RUN.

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

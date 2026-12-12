# Intelligence Engine 10.1 acceptance ledger

The December 11 audit covers the six unsuccessful live runs and the two Suite 17 export runs. The installed application was `651f7601`. This source comparison starts at `2135c0089d847af8510b8f2fe41f0fe41db9ece8` on draft PR #2651. The latest recorded Suite 17 score was 83.75%, down from 94.17% across different rotations. Reproduce performance and model behavior against matched fixtures before attributing the difference to an implementation.

Gateway references below use [Gateway 20 and Intelligence Engine 10](gateway-20-intelligence-10.json). Benchmark acceptance still uses the [December 9 benchmark ledger](../repairs/benchmark-intelligence-80-2026-12-09.md) for its original scope. An existing owner identifies the code to extend. The final column records remaining evidence or implementation. None of the December 11 performance targets has a measured post-change result in this ledger.

| ID | Requirement | Existing owner or Gateway overlap | This change and remaining acceptance |
| --- | --- | --- | --- |
| I01 | Dynamic task complexity classification | EngineeringAdaptivePolicy, Q04, Q05, C06 | Gateway task selection now records a bounded structural complexity forecast before dispatch. Compare that forecast and model-policy classification to independently graded task complexity. |
| I02 | Automatic mathematical verification | RequestedNumericAnswer, GitHubVerifiedCalculation | The answer validator checks an explicitly requested projection of two linear equations exactly. A JVM replay rejected both recorded wrong values and accepted both correct projections. A matched model run remains pending. |
| I03 | Logical consistency checking | CalculatorTool, B09 | The task-specific calculator enumerates finite candidates against supplied statement truth sets and distinguishes unique, ambiguous and inconsistent outcomes. A JVM tool replay of the premises shared by both recorded failures identified C. Live model translation of the premises remains unqualified. |
| I04 | Planning dependency validation | CalculatorTool, ObjectiveToolRanking, B03 | A bounded native solver verifies dependencies and the minimum finish time for up to eight nonpreemptive tasks on identical workers. A JVM tool replay returned five minutes for the recorded planning problem. Live model selection remains unqualified. |
| I05 | Independent verification for uncertain answers | GitHubVerificationCheckpoint, AH04 | Verify that uncertain claims receive independent evidence before delivery. |
| I06 | Confidence-driven reasoning escalation | GitHubReasoningPolicy, Q05 | Qualify escalation against matched confident and ambiguous tasks. |
| I07 | Provider-specific reasoning capability registry | Q07, BenchmarkReasoningControlEvidence | Exercise capability selection against actual adapters and supported controls. |
| I08 | Respect explicit user reasoning overrides | GitHubReasoningPolicy, Q02 | Prove overrides survive request serialization, recovery and fallback. |
| I09 | Separate model accuracy from orchestration accuracy | BenchmarkInspectionAttribution, AH04 | Verify independent denominators and matched export presentation. |
| I10 | Learn from previous verified execution failures | GitHubRecoveryProgress, P09 | Bind reuse to compatible scope and confirmed previous failures. |
| I11 | State-dependent tool availability | ProgressiveToolCatalog, BenchmarkPublicWorkflowPlan | The assisted Agent Merge and Copilot handshake fixtures narrow the catalog by observed stage and retire it on terminal verification. Qualify equivalent live routing. |
| I12 | Automatic prerequisite resolution | GitHubReadPrerequisiteProgress, ObjectiveToolRanking | The assisted fixture starts with status and uses the observed head. Qualify broader prerequisite resolution. |
| I13 | Deterministic execution of known workflow transitions | BenchmarkPublicWorkflowPlan, Q10 | The fixture offers one authorized transition and validates it before dispatch. Verify the live workflow and matched tool counts. |
| I14 | Safe normalization of equivalent arguments | GitHubRecoveryCalls, ToolExecutionBudget | An isolated JVM replay of the production normalizer and read-window rules matched the retained corrections for both archived invocations and all four file ranges. A one-line change to either request kept it ineligible for automatic dispatch. A mobile regression covers the same single- and three-file shapes with anonymized paths. Android execution remains pending. |
| I15 | Suppression of previously rejected arguments | ToolArgumentRepairBudget, ToolProgressTracker | Production suppression is restored from the durable repair snapshot and does not reissue the independent-read proposal. Source-bound regressions cover unchanged requests after restore and renewed eligibility after a changed action, constraint, schema or explicit new turn. Current-head Android/JVM execution remains pending. |
| I16 | Prevention of redundant successful calls | BenchmarkPublicWorkflowPlan, ToolProgressTracker, M10 | Assisted verification retires the repair catalog after its terminal receipt. Measure redundant live operations. |
| I17 | Parallel execution of independent reads | IntelligentToolBatch, D02 | Qualify independent read batching and dependency ordering under contention. |
| I18 | Dynamic tool-schema compression | ToolSchemaProjectionCache, GitHubActionSchema, P01 | Assisted single-action schemas now bind issued identifiers and omit redundant alternatives. The host still validates the full contract. See the JVM measurements below. |
| I19 | Reusable authorized tool catalogs | ToolCatalogAdmission, ProgressiveToolCatalog, M06, C07 | Gateway task selection now forecasts required capability and authorization categories without granting them. Exercise actual permission, repository and profile changes against retained catalogs. |
| I20 | Mandatory verification following mutations | GitHubWorkspaceClient, AM04 | Enrollment checks require the same repository and open head before the write and on readback. Invalid action elements reject the entire request. Qualify authorized GitHub enrollment and subsequent CI separately. |
| I21 | Incremental context construction | ToolReplayIndex, P01, P03 | Gateway replaces previously delivered historical source ranges with exact read recipes. Under context pressure it bounds prior assistant prose and preserves intervening user messages. Replay of the original investigation remains pending. |
| I22 | Evidence-reference substitution for large results | ToolReplayPreparation, P02 | Android can substitute a receipt for an already delivered complete page with a retained original and native summary. Pending, reserved and cited pages retain priority. Gateway host tests cover exact repeat reads. |
| I23 | Exact request-size forecasting | ToolReplayEnvelopeBudget, Q06 | The final serialized UTF-8 request owns byte admission, and the private-content-free receipt records total, tool-schema and evidence bytes. Source-bound tests cover OpenAI Responses, Anthropic and Gemini tool-result envelopes, one-use 413 replanning and route-bound pre-dispatch rejection. Actual provider byte ceilings and current-head Android/JVM execution remain pending. |
| I24 | Task-level token ceilings | ToolBudgetPolicy, P01 | Verify accounting across resumed attempts and shared task actions. |
| I25 | Reserved final-answer capacity | ToolExecutionBudget, D07 | Replay long runs and verify a final evidence-backed answer remains deliverable. |
| I26 | Provider quota forecasting where supported | ProviderLimitDecision, K06, K08 | Exercise observed quota metadata and unavailable quota states against a real provider. |
| I27 | Admission-wait optimization | D03, D04, D10 | The Gateway scheduler measures capacity once per admission decision and once per status snapshot, including bypass candidates. A host case verifies freshness on the next decision. Matched device timings with and without competing work remain pending. |
| I28 | Adaptive model-round limits | EngineeringAdaptivePolicy, D05 | Verify useful progress and limits across task modes, retries and incomplete answers. |
| I29 | Semantic result deduplication | GitHubInvestigationProgress, P07 | Qualify distinct facts versus duplicate or rephrased observations. |
| I30 | Progressive compression of historical evidence | ToolReplayIndex, P02, P06 | Measure context reduction and recover original receipts on demand. |
| I31 | Durable task execution checkpoints | ToolResultCheckpoint, AM03, I01, Gateway A10 | Gateway now retains every material task-state write, including same-revision checkpoints, and reconstructs selected historical state after reopening without restoring a lease. Five source-bound host cases cover gaps, migration, HTTP ownership and protected cold-history compaction. Exercise an Android process restart against the exact candidate and original task. |
| I32 | Provider-independent partial report delivery | GitHubPartialReadProgress, GitHubProviderTerminalCheckpoint, Q10 | Gateway rechecks pinned blob identities after synthesis fails, preserves partial counts and the selected revision across reopening, and keeps source paths in the protected report. Live Android quota recovery still requires a device run. |
| I33 | Explicit fallback-profile authorization | ProviderLimitResumeWorker, Q02, Q08 | Qualify user-authorized profile switching with the same checkpoint and retained budgets. |
| I34 | Interrupted claim verification recovery | GitHubVerificationCheckpoint, I05 | Resume the exact unfinished claims after a provider or application interruption. |
| I35 | Progress tracking without evidence eviction | GitHubInvestigationProgress | The `02f01274` implementation retains up to 4,096 compact evidence identities without eviction, enters a conservative saturated state at capacity and continues to admit independently verified progress. Source-bound regressions cover old-read replay after 300 intervening reads, durable-history restore, saturation beyond 4,096 identities and old search-result replay. Replaying the original long-running device incident remains pending. |
| I36 | Separate pending user decisions from failures | GitHubReviewCheckpoint, D08 | An explicit new chat turn can reopen a dismissed baseline selector on the same repository and head. Polling the same dismissed turn leaves it paused. The Android device replay remains pending. |
| I37 | Resume only unfinished acceptance criteria | GitHubVerificationCheckpoint, B08, I05 | Gateway prioritizes remaining criteria only on a matching revision. Repeated resumes and changed revisions have host coverage. Device continuation remains open. |
| I38 | Protect against concurrent branch changes | GitHubWorkspaceClient, T01, T03, T09 | Qualify branch movement between approval, write and verification. |
| I39 | Recovery without resetting consumed budgets | ToolCallBudgetCheckpoint, I09 | Host tests verify deadline and call, retry and token accounting across paused continuations. Authorized profile fallback still needs separate verification. |
| I40 | Distinguish blocked, partial and verified completion | GitHubProviderTerminalCheckpoint, AH04 | Verify structured outcomes and accurate UI text for unavailable evidence. |
| I41 | Matched-seed benchmark comparisons | BenchmarkMatchedModes, BenchmarkComparisonBinding | Repeat the latest Suite 17 run with its exact rotation, profile and comparable app builds. |
| I42 | Multi-run reliability scoring | BenchmarkComparisonMatrix, AH03, AH04 | The export qualifier reports consistently passing and unstable cases for independent repeated runs of the same suite, policy, manifest, seed, profile settings and observed subject. The original two rotations do not form a matched group. |
| I43 | Versioned semantic answer validation | BenchmarkValidation, BenchmarkAnswerContract | Suite 18 grades bounded equivalent word forms and reports the same concept verdict in exports. Both recorded rain answers passed a host replay of the new grader and failed the frozen Suite 17 grader. Device benchmark reruns remain pending. |
| I44 | Strict action-order qualification | BenchmarkWorkflowContract, BenchmarkPublicWorkflowPlan | Existing order checks remain. Run Suite 17 in raw and assisted cohorts and verify each action receipt. |
| I45 | Separate first-pass and recovered success | BenchmarkInspectionAttribution, BenchmarkEngineeringComparison | Verify no original success is reclassified as recovery when exporting. |
| I46 | Actual user-visible latency | BenchmarkCaseExecution, K10 | Qualify timing at the actual output boundary under controlled trials. |
| I47 | Separate admission overhead | BenchmarkCaseExecution, D04 | Compare measured admission versus active execution in controlled trials. |
| I48 | Benchmark context efficiency | BenchmarkContextExperiment, Q09 | Establish matched input-token baselines and verify the context reduction target. |
| I49 | Live read-only GitHub qualification | AH02, AH10 | The original CI receipt identified Actions run 47928771412 on 6435462a. The live read-only job log replay through the Gateway parser matched the locked-dependency advisory on job 147011188777. The mobile log renderer located the same finding at line 123, including an exact action identity. Hosted Gateway qualification passed the exact attempt over authenticated read-only GitHub, including refusal of the same run paired with an incorrect commit. Full Android investigation and matched token measurement remain pending. |
| I50 | Regression testing of recorded failures | W06, W09 | W06 retains five exact-source behavior fixtures for the recorded numeric projection, finite-logic, worker-constrained planning and locked-dependency CI diagnosis failures. W09 adds a deterministic typed replay contract and sanitized quota-partial fixture that cannot reauthorize unsafe work. The original Suite 17 grades are unchanged; the protected diagnostic, matched benchmark and device failures still require candidate replay. |

## Diagnostic evidence from the December 11 archive

The archive recorded 85% completion. Two protected synthesis checkpoints (1,233,900 and 1,234,279 source bytes) produced bounded summaries. Both critical and recent application log stages reported that tracking was disabled. The original protected values require the authorized device store.

Protected continuation reads now stream the source hash and redacted representation, retain the requested 4,096-character window, and preserve the existing UTF-16 offsets and digest bindings. A JVM replay checked a Unicode record larger than either archived checkpoint and verified that a change in credential redaction prevents splicing pages. Re-exporting the original records on the authorized device remains pending.

## Current-head qualification update

At `67908f28ba65505a906bcedeafd5606be7531a2b`, the canonical fast host gate passed 1,388 tests with seven conditional skips. It revalidated the 400-requirement ledger, 159 current-or-historical host evidence cases and all 18 mandatory scenario records without promoting any unobserved scenario.

A focused Gradle request for `ToolArgumentRepairBudgetTest`, `RequestByteBudgetTest` and `GitHubInvestigationProgressTest` did not execute because this worker has no configured Android SDK. The failure occurred while configuring `:local-gguf-runtime`, before test execution. The source-bound regressions above therefore remain pending current-head Android/JVM execution; they are not recorded as a new pass from this worker.

## Paused engineering work and inference accounting

For I23–I25 and I39, the Gateway forecasts each JSON request after model and cache settings are applied. It compares that forecast with the prepared HTTP body when available. The receipt separates requested, serialized, transmitted and provider-reported controls. Job totals use coherent prompt and completion counts from verified responses. A missing or inconsistent count leaves the overall total unknown. Reservations still count toward admission.

For I31, I36, I37 and I39, a bare continuation of a paused engineering job restores the task contract and user instructions. The successor inherits the remaining allowances and original deadline. Earlier verification guides the next action only on the same revision. Publication still requires fresh evidence. An unresolved write, a changed contract, an exhausted allowance or a pending merge decision keeps the checkpoint intact.

Gateway host tests exercise repeated continuations, receipt replay and database migration. They do not establish Android process recovery, a live provider quota forecast or a reduction against the 387,945-token investigation.

## Assisted workflow schema measurements

An isolated Kotlin/JVM run exercised the assisted planner and production contract validator with lightweight agent data carriers. It checked valid arguments against the original and offered schemas, and rejected an extra status request after enrollment, a mismatched SHA, a foreign Copilot session and missing task data. The original simulator and raw-model grader are unchanged.

The following measurements sum compact UTF-8 input schemas once per stage. Agent Merge used a 40-character SHA. Copilot used the six-character session ID in the test and one ready observation. These figures exclude provider envelopes, prompts, tool outputs and any additional polling.

| Workflow | Previous single-action schemas | Receipt-bound schemas |
| --- | ---: | ---: |
| Agent Merge, three stages | 2,131 bytes | 916 bytes |
| Copilot, four stages | 2,866 bytes | 1,216 bytes |

Nine JVM tests passed across the planner and enrollment verifier. A separate simulated transport replay of the workspace method checked preflight, readback and duplicate-write prevention. The full Android suite and matched live benchmark remain unqualified.

# Task, context, schema and policy implementation handoff

Base: `4ed495a612b2511e0219d045fc58867d4c6d6c00`; working branch `work/intelligence-completion-2026-12-06`. All edits are already in the shared isolated checkout. No commits, pushes or generated ledger changes were made by this agent.

## Implemented behavior

- Ordinary primary and child runs now use `TaskObjectiveLineage`: stable root, accepted objective version, current request digest, attempt, parent attempt and trigger. Values are hashes or bounded native labels. Existing `TaskObjectiveScope` carries accepted exclusions in memory; the original accepted task/checkpoints remain authoritative. Metadata is persisted only by the existing tool/checkpoint, invocation and request-observation owners. Restored receipts are not relabelled.
- Delegated tasks inherit explicit parent exclusions before dispatch. If the combined subtask and exclusions exceed the configured child input bound, dispatch fails without dropping constraints or raising the bound. Native no-tools/no-search/no-browsing restrictions cannot be lifted by a child instruction. An actual newly accepted objective version can lift them. Search and page-reading exclusions remain distinct.
- The IE-292 policy shadow observer writes bounded content-free active/candidate comparisons in fresh tool execution receipts. The research preview candidate is deliberately stricter about search/page boundaries; it is never selected. Other capability domains explicitly have no candidate. The observer accepts immutable decision data, has no execution callback, preserves the selected result and records false execution/budget authority.
- Current explicit response-detail instructions now become CONCISE/NORMAL/DETAILED in `CombinedAnswerPolicy` v5 and primary/contributor instructions. The latest nonquoted, nonnegated current instruction wins; numeric word limits, item counts and formats are unchanged. Default NORMAL adds no prompt text.
- Explicit Portuguese, Spanish, French, German, Dutch and Italian conversation-analysis references and bounded everything-above requests use the existing source protection/coverage gates. Negative and quoted requests do not acquire conversation scope.
- The compact-schema CI regression is fixed without raising 2766. Root JSON Schema validators still own every field constraint. The remote alternative is expressed as absence of saved-view fields instead of repeating all remote field names. Repeated query documentation was consolidated. The unchanged original compact contract assertions pass with saved-query validation/continuation tests.
- The pending-tools terminal explanation again says uncertain writes must not be repeated, while preserving observed reads and completed-operation receipts. Original terminal assertions were not weakened.

## Verification

Portable source-bound suites in `objective-host` and `tool-host` compile current whole policies/helpers plus explicit DTO/environment ports; receipts include source hashes and commands. Objective/context/detail/shadow/failure presentation: **30 tests pass**. Saved query/view/schema/admission: **23 tests pass**, including the exact original 2766-token ceiling and constraint-preservation assertions. Ktlint 1.3.1 format/check passed exclusively owned files. Common ChatRepository formatting is checked separately to avoid reformatting another owner's changes.

These do not qualify whole AgentRunner, ChatRepository, InvocationLedger/Room, actual Android lifecycle, opaque provider-internal tools, Gateway or live write-loss recovery. Hosted current-head Android CI is the integration gate.

### Critical added Android tests

- `dev.chungjungsoo.gptmobile.data.agent.AgentRunnerTest.ordinaryToolResultsReachEvidenceAndReplayWithTheAcceptedObjective`
- `dev.chungjungsoo.gptmobile.data.agent.AgentRunnerTest.aDisagreeingShadowPolicyCannotExecuteOrReplaceTheSelectedToolDecision`
- `dev.chungjungsoo.gptmobile.data.agent.tool.ModelDelegationToolTest.acceptedParentExclusionsReachTheWorkerWithChildLineage`
- `dev.chungjungsoo.gptmobile.data.agent.tool.ModelDelegationToolTest.inheritedConstraintsCannotBeSilentlyOmittedToFitAChildRequest`
- `dev.chungjungsoo.gptmobile.data.accounting.ExecutionRequestObservationsTest.ordinaryRequestDetailsCarryOnlyTheAcceptedObjectiveReceipt`
- `TaskObjectiveLineageTest`, `PolicyShadowObservationTest`, `ResponseDetailTest`, updated `ConversationContextCoverageTest`, updated `GitHubFailurePresentationTest`.
- Keep both original current-head failures in the gate: `GitHubTerminalDeliveryTest.uncertainWritesKeepObservedReadFactsWithoutReenteringTheSession` and `ToolCatalogAdmissionTest.compactReadContractsFitTheReportedAllowanceAndKeepEveryArgumentConstraint`.

## Requirement mapping and remaining work

`residual-map.json` has one row for every IE-001 through IE-144 requirement, its original concrete gap/next action, a code-vs-qualification classification, and the changes in this scope. All retain acceptance_satisfied=false. Added detail policy maps to IE-208; observer-only shadow comparison maps to IE-292. Broad claims such as every adapter's objective lineage, universal dependency planning, a distributed Android/Gateway outbox/transaction, general semantic context resolution, arbitrary output-format validation, full cross-domain evidence export and calibrated retrieval quality still need the concrete work named in the map. No placeholder completion flags were added.

External evidence limitations remain: the exact original 32-call trace (IE-051), repeated checks-schema capture (IE-071), 6682-fragment capture (IE-085), and 7473-path historical tree (IE-100) are unavailable. Synthetic tests are not replacements for historical replay. Signed release/live-provider/device results and measured quality improvements require their own executions.

## Integration notes

Root owns source-generation/ledger/CI changes. Portable harness source lists compiling `CurrentRequestContract` or `CombinedAnswerPolicy` need `ResponseDetail.kt` and `GitHubRequestMaterial.kt`; lists compiling `TaskObjectiveLineage` also need `PolicyShadowObservation.kt`. No database schema column/migration was introduced. ChatRepository edits are limited to approved primary runner/child runner/ledger call sites plus the additional `turnKey` argument in their existing call; root owns its separate voice/deletion forwarding methods.

## Independent root integration review

Reviewed 22 voice/DAO/context/deletion/research UI/store files; exact hashes and residual observations are in `independent-review-receipt.json`. Fixed paid-invocation privacy erasure and ordinary turn-key deletion scope in `ConversationInvocationDeletionSql`; all attributed policy/usage/assist/admission metadata is removed and retained cost row identities are rotated. Exact production SQL passed six SQLite checks against Room v54. Added `ConversationInvocationDeletionSqlTest` for the hosted Android gate. Existing best-effort research/diagnostic owners do not confirm physical erasure, so deletion wording now says their cleanup was requested. No further blocking voice ownership or research scope mutation defect was established in code review.

## Final bounded IE-007 provider admission extension

The existing RequestConstraints.withoutTools and adapter allowTools / Gateway-local flags now carry accepted exclusions before any provider factory captures executors. ProviderSessionDispatcher inherits the current objective or accepts the primary/child caller's exact scope, narrows existing permissions only, filters native executor/schema inputs, and suppresses excluded per-round schemas. No-tools clears both flags and tool-result reserve. No-search and no-browse preserve their distinct native capability subsets; Gateway-local opaque tools are denied for either exclusion because their contract has no capability-level admission. AgentRunner independently filters every selected catalog and still rejects an unadvertised excluded invocation before dispatch. Child prompt/tool preparation and private local session options use the same accepted scope. Existing route, permission, accounting and selected-model owners remain unchanged.

Portable provider-boundary-host compiles whole ProviderSessionDispatcher, RequestConstraints, RemoteInferenceAdmissionSession, InferenceAdmission, TaskObjectiveLineage and PolicyShadowObservation and runs the unchanged existing dispatcher tests plus three new boundary tests and objective tests: **13/13 passed**. Android entities and unrelated provider/Combined DTOs are explicit ports. Whole objective/detail/context suite remains **30/30 passed**. Neither proves native-engine/Gateway backend obedience or full AgentRunner/ChatRepository compilation. Add `ProviderSessionDispatcherTest` to the hosted Android early gate; the new AgentRunner test is `acceptedExclusionsRemoveNativeSchemasAndStillBlockUnadvertisedCalls`. No new production file was added in this follow-up.

## Final integration audit and freeze

HomeViewModel deletion failure no longer promises a retry after Room may already have committed: it states cleanup stopped, some local data may already be removed, and independent exported/backed-up/remote copies remain. Root voice/DAO/home/research interfaces, my objective/accounting/context/provider call sites, and latest research projection/frozen-retry calls were inspected for symbol, nullable type, suspension, default-constructor and ownership integration. Delegation/Workspace owner independently confirmed its constructor, DAO, coroutine and coordinator signatures; memory/research owner confirmed its API boundaries and separately repaired confirmed review-load/save-notice and delivery-scope issues. No additional confirmed Kotlin signature mismatch remains from this focused review. The diagnostic timing constructor's extra clock read is compatible with the existing injected-clock test.

Final ktlint checks passed new provider/runner tests and sources, shared ChatRepositoryImpl and HomeViewModel. All production edits are frozen for the first draft push; only these scratch reports were refreshed. Android/Room/Compose, actual full AgentRunner, device concurrency and real provider/Gateway checks remain hosted or device qualification.

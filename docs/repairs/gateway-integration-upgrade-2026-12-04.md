# Gateway and GitHub integration upgrade

Repository: `tailscale-signin/GPT_Mobile_AI-improved` · PR: #2651 · candidates: Android 0.9.66.19 / Gateway 18.1.6.

The accepted task is to implement the complete 20-item diagnostic follow-up, preserve concurrent work, qualify the combined PR head, merge after required checks succeed, then publish the exact qualified main revision. The machine-readable checkpoint is `gateway-integration-upgrade-2026-12-04-task.json` in this directory. It records implementation and verification separately from publication.

## Diagnosis and intended behavior

Gateway transport is not model authorship. An application-generated report can legitimately use Gateway tool results without a model generating its final words. Previously, retained Gateway response metadata could color that report as though the model had written it. The new presentation stores authorship independently of transport, including restored history. Only verified model text receives the Gateway model accent; application reports retain an explicit source label.

The final text also depends on the accepted route, available model context, durable-job capability, required tool readiness and saved evidence delivery. The upgrade makes those boundaries observable and recoverable. It preserves the selected profile/model and current grants; a Gateway-required policy rejects an unavailable route before sending instead of quietly switching execution.

## Complete implementation scope

| # | Feature | Production behavior and verification boundary |
| --- | --- | --- |
| 1 | Authorship and Gateway participation | Store response authorship separately from transport and replay publication; verify mixed model/application history and restored source labels. |
| 2 | Explicit route policy | Persist selected-profile, Gateway-preferred and Gateway-required choices; retain a per-turn route decision with the actual scope, model and reason. Read and planning scopes do not acquire write authority. |
| 3 | Natural final explanation | Offer one admitted, no-tools model interpretation of immutable verified findings. Keep the canonical report and verdict authoritative, validate evidence links, retain actual model lineage and provide a typed fallback. |
| 4 | Complete tool-cycle budget | Reserve pending protocol, minimum page delivery and final prose before continuation admission. Do not count zero tool-result reserve as a viable full tool cycle. |
| 5 | Canonical saved pages | Keep native-issued page body identities separate from runner annotations. Restore only exact scope, cursor and source-bound journal evidence; never relax content hashes to accept a mismatch. |
| 6 | Deterministic continuation queue | Prioritize issued inventory/page continuations and their known prerequisites before discretionary schema discovery or no-progress termination. Reconstructed queues remain bound to retained receipts. |
| 7 | Stable tool inventory cursors | Bind pagination to the authorized schema inventory. Changing live health, last-use time or execution availability does not invalidate an unchanged inventory page. |
| 8 | Source discovery recovery | Coalesce concurrent success and failure, cache permanent faults per profile/source/authority, apply bounded transient backoff, and permit explicit repair of only the selected source. Cancellation does not poison readiness. |
| 9 | Priority indexing | Persist requested paths with the background job and combine priority with fair directory coverage. The job does not silently lose subsystem priorities after accepting them. |
| 10 | Truthful map maintenance | Expose failed, paused and cancelled jobs as such instead of reporting continuous updating. Incomplete source coverage remains explicit. |
| 11 | Typed index failure | Preserve storage, authorization, cursor and input failure causes. Reconcile a bounded same-revision cursor race; do not permanently collapse it into generic request rejection. |
| 12 | Incremental graph storage | Reuse encrypted, content-addressed fragments; commit root, ownership references and summary atomically. Read legacy snapshots and migrate on the next successful save; retain integrity, capacity and four-revision retention boundaries. |
| 13 | Latest PR selection | Recognize natural requests based on the latest PR, resolve its actual head and baseline, and preserve ambiguity handling before workflow execution. |
| 14 | Typed recovery actions | Share recovery classification across ordinary and Combined chat and checkpoint presentation. Distinguish repairable configuration, known-unsent retry, waiting and uncertain-outcome reconciliation. |
| 15 | Complete contract provenance | Record selected, advertised, validated and executed schema digests plus submitted/normalized argument digests. Keep exact MCP catalog authority. Recheck the executor contract after queueing and reject changed contracts before dispatch. Restored queues do not invent an original model presentation. |
| 16 | Durable continuity | Persist once-per-input explanation attempts/results and canonical page identities across restart. Preserve existing exact pending-batch and model/route guards, including Gateway physical dispatch receipts across restart and configuration changes. |
| 17 | Memory-aware inference | Observe actual host RAM on Windows/Linux, including cgroup limits, and reserve nonzero request/output memory. Backend/KV availability stays unknown without exact qualified runtime measurements; unknown allocations retain conservative serial admission. |
| 18 | Qualified prefix reuse | Reuse a stable prefix only when exact model/runtime/template/endpoint, isolated slot and owner lineage qualify. Missing qualification, owner changes, interrupted outcomes or invalid measurements keep the request cold. |
| 19 | Causal diagnostics | Retain route and stage-specific decisions, authorship, local admission failures and typed recovery instead of treating every missing final response as a provider failure. |
| 20 | Version-bound repair verification | Persist source changes, exact-revision tests, release publication, issue closure and installed runtime as independent stages. Closing an issue or matching an app source SHA does not establish execution of the affected scenario. |

## Source and test navigation

Android route and presentation entry points include `GatewayChatSubmission`, `GatewayOwnedTurnPolicy`, `GatewayRouteDecision`, `ResponseAuthorship`, `ResponseSourceAppearance` and `ApiStateFlowExtensions`. `GitHubVerifiedSession`, `GitHubFinalExplanation`, `GitHubContinuationBudget`, `GitHubChecklistSchedule`, `GitHubResultViews` and `GitHubReplayRecovery` own final-answer and evidence continuity. `ProfileDiscoveryCoordinator`, `ProfileToolRegistry`, `ToolContractIdentity`, `ToolExecutionBudget` and `GitHubRepairVerificationLedger` own readiness, contract identity and verification projections.

Gateway entry points include `v14/capability_inventory.py`, `v14/code_graph/index_jobs.py`, `index_priority.py`, `index_errors.py`, `maintenance.py`, `fragments.py`, `inference_execution.py`, `inference_resources.py` and the inference scheduler/transport. The configuration guide delivered with this change defines the exact runtime qualification inputs for memory and prefix reuse.

Regression groups include `ProfileDiscoveryCoordinatorTest`, `ToolContractIdentityTest`, `ToolExecutionContractIdentityTest`, `GitHubRepairVerificationLedgerTest`, `ResponseAuthorshipTest`, `GatewayRouteDecisionTest`, `GatewayChatSubmissionTest`, `ExecutionRecoveryGuidanceTest`, `GitHubFinalExplanationTest`, `GitHubFinalExplanationSessionTest`, `GitHubToolCycleBudgetTest`, `GitHubChecklistScheduleTest`, `GitHubReplayRecoveryTest`, and Gateway inventory, index, fragment storage, inference resource and selected-execution suites. The task checkpoint records executed scope. A portable helper harness with data-boundary stubs is not a full Android integration test.

## Acceptance and publication

Required repository, Android, Gateway, Windows installer and release checks remain in force. Generated architecture, feature, diagnostic and package identities must match the submitted bytes. Release scope must enumerate the new paths and describe the remaining qualification limits. A new concurrent commit requires reconciliation and exact-head verification before merge; a successful run on an earlier head is retained as historical evidence.

No live provider answer-quality, token-saving percentage, physical handset performance, VRAM measurement or installed Windows-to-phone scenario is inferred from source changes or host regressions. The new controls expose missing evidence rather than substituting issue state or UI color. Publication is complete only after the main-revision release pipeline verifies its tags, signed artifacts, digests and source attestations.

## Concurrent diagnostic recovery integration

The integrated candidate preserves the diagnostic audit and durable GitHub read
recovery from `cd37a9a44d1da161d4e7a12b6ba73f4dc24d579a`. Two independently reproduced
integration defects were corrected before renewed hosted qualification.

- A claimed transport wake reconciles any original Gateway command, then restores
  its accepted client read. A newly available Gateway cannot convert that wake
  into a new engineering job or replace its journal, deadline or spent allowances.
  Four actual-boundary tests pass; unchanged parent source fails three controls,
  including the attempted new submission, while a fresh eligible request passes.
- Compact cached-source hydration and source-window parsing acquire the shared
  preparation lease. Metadata and path hints remain available when an export or
  occupied capacity prevents hydration. The old source reproduces the export
  interleaving race. Thirteen focused JUnit cases pass at both one-permit and
  two-permit heap configurations, including cancellation and nested lease reuse.

These portable tests execute the changed production boundaries with named
peripheral fixtures. They do not replace full Android, Room, coordinator, device
or release qualification. The current-head hosted checks and subsequent main
publication checks remain required.

## Hosted Android regression reconciliation

The full Android JUnit run on `bb275dc46789db63b4c61fe3337aa5a128704f9f` (workflow `47479487398`, job `145546866145`) exposed 19 failed cases across 12 classes. Production and test compilation succeeded. The subsequent changed-behavior coverage step lacked the JaCoCo XML after the failed unit task; its required-evidence gap list was empty. That is not independent evidence of a coverage-threshold defect.

Two LiteRT failures exposed a production interaction with the new contract provenance. `ToolResultEnvelope` forwarded the complete audit chain on every callback even though the local result reservation was bounded. The correction excludes only `tool_contract_chain` from the model-facing receipt; the complete event/journal receipt, call and operation identities, dispatch state, result and outcome remain intact. The existing 2,048-byte callback limit and retry admission remain unchanged. Focused callback/envelope regressions and a previous-envelope negative control demonstrate the overflow and retry-budget difference.

The other 17 cases needed current fixtures or assertions: per-schema readiness probes; typed baseline selection; purpose-based progress; separately owned model segments; canonical native saved-page digests distinct from delivered projections; scrollable recovery controls; known battery/thermal readings for optional warmup; and the current context-window caption callback. The tests retain original ownership, exact delivery, full frozen-case, approval and no-automatic-action assertions. A negative hardware-telemetry control retains ordinary speech while declining optional inference.

Concurrent `3d9c5017` adaptive evidence work remains preserved. Its source waves, selected-profile synthesis, reserve accounting, scope-bound encrypted evidence and hypothesis checkpoints received focused review. Ninety-nine relevant Gateway tests passed. All 598 Gateway payload hashes match the published source commit; the manifest source label is corrected to that reachable revision.

These host results do not substitute for the integrated Android/Compose suite, coverage, Windows packaging or final main-commit publication gates. The current source must pass those independently before merge and release.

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

## Scalability integration reconciliation

Concurrent intelligence scalability source through `e1035bbd44d6d478704c9b35f7158ece75a83589` and the later product/performance update `e21b9c0d5b172c85e7ff47467379e73b6c22f631` remain preserved. Review reproduced four additional source defects and applied narrow corrections:

- Twenty coordinating parent tools could occupy every global tool permit while waiting for their children. Trusted host coordinator metadata now leaves that physical capacity to child calls. Nineteen actual-scheduler tests pass; the original source fails the saturation control. Sixty children dispatch and complete exactly once, and ordinary calls remain capped at twenty even when caller arguments claim coordinator status.
- After journal rotation, deleting only the checkpoint snapshot made a fresh instance ignore its surviving committed head and grant an empty task. Read, initial-write and journal initialization now reject retained journal/head markers and their atomic-file sidecars. Fourteen focused actual-source journal, round-budget and saved-page cases pass, including no redispatch and restoration of the original unknown-write/round state. The portable AtomicFile adapter does not establish physical Android crash durability.
- Catalogue publication copied only the outer declaration list. Producer-owned JSON maps, arrays and dependency lists could subsequently change warm entries while persisted bytes and digests remained fixed. Preparation now owns DTOs decoded once from the exact serialized record bodies, and the published result uses the same owned entries. Thirty actual-source registry/discovery tests pass against real SQLite JDBC transactions. Eight warm reads require no extra read-decodes; reopened storage returns the same declaration. Android SQLCipher, keystore and device behavior remain hosted/device scope.
- Cold compaction omitted recovery/capture selection metadata and several consumers read tombstones as complete jobs. Cold markers now retain those bounded selectors, authenticate them against the payload, and hydrate consumers or parent metadata updates before use. All 104 affected Gateway tests pass; four new cases fail on the original source. Tests cover original recovery reuse, capture/owner isolation, revoked access, retained controls/dashboard evidence, archive restore and metadata tampering.

The credential-history failure at fixture line 59 was the fixed public byte-estimate method label emitted by the production token receipt and copied unchanged by the benchmark generator. Its exception applies only to that complete literal JSON line at the exact fixture path. Source-formula, generator-copy and fixture checks bind the classification; ten real-scanner controls retain detection for changed paths, fields, values, extra line content and adjacent credentials. All 300 pinned-scanner controls pass. Malformed provenance produces a sanitized failure, with fourteen reporting regressions passing. Full reachable history, exact-head Android checks and signed publication remain independent gates.

The complete Gateway run subsequently passed 2,537 Python cases with 44 environment-dependent skips and seven JavaScript tests. The retained local graph passed all three history-integrity cases, all 300 declaration controls and the actual history scan with zero findings. These are historical boundaries before the concurrent evidence/scanner refinements. The later `bf976957` evidence changes received fresh 31-case Gateway and 14-case Kotlin helper verification; those source bytes remain unchanged through `562b8c97`. Both independently added estimate-label provenance/control suites are retained under one identical exact-line classification. Current-head hosted history and complete Android qualification remain required.

The later product update also exposed filtered search and favorite-page ownership defects. Blank scoped and historical-outcome queries now use the same bounded scope predicates, preserve outcome message anchors and include archived candidates. Favorite cursors belong to the exact group, query and member selection, including the interval before a debounced replacement query runs. Twenty-one actual controller/history/SQL tests pass with real SQLite JDBC FTS4 and transactions behind named platform boundaries; original-source controls demonstrate the missing filters, stale cursor and missing archived candidate. The shared `562b8c97` transcript fix preserves expanded current windows and restores the latest window after acceptance from older history. Whole HomeViewModel, Room, SQLCipher, Compose and device behavior are separate qualification.

The combined candidate through the shared `562b8c97` source then passed all 1,225 canonical fast cases (seven skips), all three history-integrity cases, all 308 declaration controls and the retained local history scan with zero findings. Subsequent concurrent wiring changes and the final hosted reachable graph require separate qualification; these receipts do not claim full Android integration or release success.

## Final shared-branch reconciliation

The concurrent wiring repairs through `7947bd71` remain preserved. The combined cold-history implementation keeps metadata-only hot queries, authenticates one archived payload at a time, distinguishes missing legacy selector fields from explicit null markers, and bounds results after owner/capture matching. Both workers' recovery and archive tests remain. Seventy-six affected Gateway tests and twenty-five workflow policy tests pass, including mandatory startup import authentication and forged projected capture metadata. The subsequent shared test correction makes ciphertext corruption deterministic; its package hash must be regenerated before publication.

A resumed benchmark retains its saved batch ID, so that ID alone cannot own Android callbacks. Four actual-service regressions reproduced stale starts, promotion failures, notification controls and timeouts affecting a new execution of the same batch. Each execution now carries its own foreground token while retaining its durable batch ID and the bounded Stop/Skip persistence barrier. Twenty complete coordinator/service lifecycle cases pass with real Robolectric API34 and explicit storage/Hilt ports. Physical-device service execution is not inferred.

A cancelled historical full Android run revealed additional fixture mismatches. The saved-page controls now prove that an isolated invalid refusal authorizes nothing while an independently issued prior cursor remains valid, including exact tool route and arguments. The body-denial fixture selects a real native page without assuming a diagnostic label is contiguous inside one fragment. Review restoration supplies the same completed exchanges to the evidence book and runner checkpoint; policy tests account for authorized continuation inventory checks and explicitly reject discovery after authority invalidation. Three native-page controls and five admission/checkpoint controls pass locally. The complete private-reading, runner and verified-session behaviors remain mandatory early hosted regressions; full-suite coverage, memory, DEX, history and publication gates are unchanged.

The shared `6b7bb757` refinements preserve retry debt before physical dispatch and restrict permit exemption to app-declared coordinators whose children re-enter the batch scheduler, including writes and unknown operations. The original orphan-snapshot controls remain. Thirty-two freshly compiled scheduler/checkpoint cases pass against the combined source. The source-reader fixture now uses the unchanged 256-byte useful-evidence minimum; explicit 48/255-byte controls for both reader capabilities retain zero dispatch, zero logical-call use and zero byte spend. Four focused method/retention controls pass; complete binding and Android remain hosted. The additional independent scanner provenance tests are preserved under the same exact-line exception.

The complete combined candidate passed 1,229 canonical fast cases (seven skips). Independent reruns of the preserved `6b7bb757` research-index and Quick retest artifacts passed eight and seventeen cases after verifying fourteen exact source identities. Full Room recovery/delete tests remain in the hosted early step. The main and signed publication identities have not yet been qualified at this checkpoint.

The final combined local history gate also passed all three integrity cases and all 318 declaration controls, with zero findings and a complete identity report from pinned scanner 8.30.1. Hosted exact-head history and final main/publication checks remain required.

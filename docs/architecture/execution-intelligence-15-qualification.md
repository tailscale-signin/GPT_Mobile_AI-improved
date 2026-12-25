# Execution and Adaptive Intelligence Engine 15.0

The 340 requirements span existing implementations, repairs and proposed features.
This ledger identifies production owners to extend and the evidence still needed
for each package. An owner path is a navigation aid, not proof of acceptance.
Qualification must use the exact PR head and, for publication, the actual merged
revision and release assets.

| Requirements | Production owners | Qualification still needed |
| --- | --- | --- |
| 001–020 | `data/agent/TaskObjectiveLineage.kt`, `AgentRunCoordinator.kt`, `data/github/GitHubVerifiedSession.kt` | Exercise independent objectives, interrupted checkpoints and evidence-backed completion together. |
| 021–040 | `data/github/GitHubEvidenceBook.kt`, `GitHubTaskLifecycle.kt`, `GitHubChecklistSchedule.kt` | Change the head during a run and verify unaffected receipts survive while stale proof is rejected. |
| 041–060 | `data/agent/ProgressiveToolCatalog.kt`, `data/github/GitHubAuthorizedCatalog.kt` | Measure warm discovery and verify permission changes invalidate cached advertisements. |
| 061–080 | `data/agent/ToolExecutionBudget.kt`, `ToolCallBudgetCheckpoint.kt` | Inject failures and restarts; check durable debt and reserved verification capacity. |
| 081–100 | `data/agent/AnswerValidationSession.kt`, `data/github/GitHubAcceptancePublicationEvidence.kt` | Verify each criterion against exact arguments and revision, including contradictions. |
| 101–120 | `data/agent/CheckpointWriteGate.kt`, `DurableTransitionJournal.kt` | Inject storage and ownership failures at persistence boundaries and reconcile unknown writes. |
| 121–140 | `data/agent/AcceptedIntelligenceSettings.kt`, `data/research/ResearchIntelligencePolicy.kt` | Compare levels on identical requests with measured first useful response and quality. |
| 141–160 | `data/research/ResearchAcquisitionPlanning.kt`, `ResearchSourceDiversity.kt` | Exercise inaccessible sources, alternative retrieval and evidence-gap searches. |
| 161–180 | `data/research/ResearchTimeouts.kt`, `data/network/NetworkRetryUtils.kt`, `BoundedResponseText.kt` | Test DNS, TLS, redirects, cancellation, oversized responses and cooldown recovery. |
| 181–200 | `data/research/ResearchClaimVerification.kt`, `ResearchEvidenceManifest.kt` | Verify source identity, contradictory claims, freshness and citation continuity. |
| 201–220 | `data/context/ContextBudgetService.kt`, `RollingContextWindowCompactor.kt`, `data/accounting/InvocationLedger.kt` | Measure actual provider usage and preserve current constraints during compaction. |
| 221–240 | `data/network/ProviderReasoningCapabilities.kt`, `ProviderRetryPolicy.kt`, `data/privacy/PrivacyProfileEligibility.kt` | Exercise streamed arguments, provider compatibility and privacy-preserving fallback. |
| 241–260 | `data/agent/GatewayHandoffQueuePolicy.kt`, `GatewayOutcomeRecovery.kt`, `gateway/` | Test reconnect, exclusive ownership, durable cursors and Windows restart on the actual server. |
| 261–280 | `data/localruntime/`, `data/agent/ProgressWatchdogSession.kt`, `macrobenchmark/` | Run physical-device cold-start, streaming, memory, battery and thermal benchmarks. |
| 281–300 | `presentation/ui/chat/InteractiveAnswerChart.kt`, `GitHubWorkflowButton.kt`, `ChartExportController.kt` | Verify accessible values, retained chat and workflow controls, and XLSX export on device. |
| 301–320 | `data/voice/`, `caption-core/` | Measure caption alignment, interruption, multilingual accuracy and device resource use. |
| 321–340 | `data/accounting/InvocationLedger.kt`, `data/privacy/PrivateDispatchContext.kt`, `.github/workflows/` | Qualify diagnostic integrity, privacy, Android, Marketplace, GenieX, Gateway and signed publication gates. |

Paths beginning with `data/` and `presentation/` are relative to
`app/src/main/kotlin/dev/chungjungsoo/gptmobile/`.

## Current continuation

GitHub checklist breadth now scopes first-page evidence to the exact tool and
query. Response reads stop at one byte beyond the configured limit and handle
zero-length reads without spinning. Network retries check cancellation before
dispatch and reject fatal errors. Targeted host tests cover these changes.
Full Android, Windows, live-provider and release qualification remain separate.

The proposed 95% completion and recovery targets, discovery share and latency
targets require representative measurements. No package is marked fully
qualified by this ledger alone.

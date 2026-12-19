# Open issue triage, December 19, 2026

Reviewed the 28 open diagnostic issues against PR #2651, starting at
`c83e123f9944069f66ab6084502f053c78ab15ef`. The reports describe older
installed builds. The table records the action or existing branch repair and
the relevant regression coverage. External service availability and device
behavior still require live qualification.

| Issues | Action and evidence |
| --- | --- |
| #4030 | Identify the local Combined budget admission block and preserve the saved limits. See `CombinedTurnBudget`, `ProviderExceptionDetails`, and `CombinedTurnBudgetTest`. The report does not establish a provider quota failure. |
| #4027, #4028 | Reuse matching saved claim proposals for targeted freshness recovery. Publication still verifies current receipts. Added regression in `GitHubEvidencePolicyTest`. |
| #4021 | Defer a missing ZDR catalog model to the provider with the original routing policy intact. Known provider exclusions still block. Added `PrivacyEndpointObservationTest` and `OpenRouterPrivacyPreflightTest` cases. |
| #4022, #4023 | Retain revision-bound PR observations and recover changed heads with bounded fresh reads. See `GitHubPrReadStage`, `GitHubSelfTestPullReads`, `GitHubPrReadRecoveryTest`. |
| #4019 | Check requested commit identities and reject incomplete policy/check evidence. See `GitHubCheckSummary`, `GitHubStatusRequest`, `GitHubCheckSummaryTest`. |
| #4018, #4029 | Preserve checkpoint storage failures and prevent corrupt checkpoints from becoming new work. See `GitHubRepositoryStateStore`, `GitHubClaimStorageTest`, and typed failure handling in `AgentFailureEvidence`. The generic provider HTTP rejection in #4029 still requires a fresh provider response to diagnose. |
| #4024, #4025, #4026 | Bound execution and preserve partial acceptance evidence. See `GitHubChecklistBudget`, `GitHubExecutionContinuation`, `GitHubAcceptanceRecoveryEvidenceTest`. |
| #4016, #4004 | Normalize only exact authorized catalog selectors and reject unsupported schema combinations. See `ToolCatalogInventorySelection`, `ToolArgumentValidator`, `ToolCatalogInventorySelectionTest`. |
| #4017 | Retain interrupted extraction batches and resume unfinished work. See `GitHubClaimExtraction`, `GitHubClaimCheckpointTest`. |
| #4005 | Preserve the visible draft on revision-owner conflicts. See `AnswerValidationSession`, `AnswerValidationFailureTest`. |
| #4010, #4011, #4012, #4013, #4014, #4015, #4006, #4007, #4008, #4009 | Classify DNS, timeout and access denial separately, bound retries and preserve source limitations. See `ReadUrlTool`, `ReadUrlFailureReceipt`, `SearchIncidentRegressionTest`. Remote outages and access restrictions can recur. |
| #4002, #4005, #4020 | Preserve tool failure and provider ownership evidence without replaying uncertain operations. See `AgentFailureEvidence`, `ToolArgumentValidator`, `AgentFailureEvidenceTest`. The generic reports lack sufficient detail to establish a single root cause. |

Regression tests in the branch describe intended behavior. Android and live
provider verification remain separate from host validation.

Validation on the delivery candidate: fast gate passed 1,718 tests with 10 skips, Android regex and resource checks passed, and changed Kotlin files passed ktlint 1.3.1. Four privacy observation tests passed in an isolated JVM host harness with infrastructure stubs. Android unit compilation was refused by the existing memory guard.

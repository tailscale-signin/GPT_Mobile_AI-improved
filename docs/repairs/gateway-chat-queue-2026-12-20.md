# Gateway chat, queue recovery and Android incident follow-up

## Why a benchmark can succeed while Send stalls

The benchmark can qualify and invoke a model without reserving a chat turn. Ordinary chat also checks routing, model support and conversation ownership. Routing and admission shared a busy flag. An immediately resumed continuation could hit its own guard and drop the send, leaving “Checking the selected model” as the last user-visible status. A separate repository check treated discovery of a Gateway as consent to exclusive chat. The new send path carries completed checks through one attempt. It preserves the draft on a timeout or a changed selection and respects explicit exclusivity, pinned conversations and pending operations.

During desktop startup the manager opens the journal while the Gateway is paused. Recovery previously submitted work immediately. A worker could defer while draining and never run again after resume. The server now registers the original queued job once and waits for manager resume before using a worker. Retirement wakes waiting tasks without sending them. Android separately checks the saved result when the progress feed is busy or transcript refresh fails.

## Regression coverage for 41 reports

The reports contain 59 incidents, including repeated observations and batches with only an error code for some entries. The table maps each report to the behavior under test. It records the scope of a repair or safeguard. It cannot establish the original cause of a redacted exception, reproduce a third-party outage or certify that historical commands finished.

| Reports | Behavior covered | Representative regression suite |
| --- | --- | --- |
| #4031 | Retry only brief database lock contention before dispatch, preserve local failure attribution and keep typed Gateway admission errors separate. | GatewayReservationLockTest, GatewayConversationRequestTest, ProviderInterruptionReceiptTest |
| #4032 | Refresh an unpinned read once after a PR head change. A pinned or mutating request stays fenced. | GitHubReviewProgressTest |
| #4033, #4036 | Preserve per-check identities in a bounded status response and respect the task deadline and remaining tool allowance. | GitHubStatusCorrectnessTest, GitHubStatusPlanningBudgetTest |
| #4034, #4056, #4057, #4063 | Resolve a base-only comparison to a verified head, checkpoint paired tree reads and avoid asserting deletions from partial inventories. | GitHubPinnedRevisionReplayTest |
| #4035, #4064 | Continue the exact repository and revision pair when evidence supports it. Ask for a missing baseline when it cannot be established. | GitHubAdaptiveReviewTest, GitHubReviewProgressTest |
| #4037, #4062 | Refresh incomplete status identity once. Never let snapshot-only coverage certify a full health request. | GitHubStatusPlanningBudgetTest, GitHubStatusCorrectnessTest |
| #4038, #4042 | Stop optional enrichment at the shared call, result-byte or operation limit. Preserve the final admitted result. | MultiEngineSearchToolTest |
| #4039 | Distinguish historical read failures from unresolved writes, preserve the number of outstanding operations and retain reconciliation for ambiguous outcomes. | ToolReconciliationEvidenceTest |
| #4040 | Preserve stream acceptance, visible output and incomplete generation separately. An unclassified accepted stream error cannot authorize replay. | ProviderTransportFailureTest |
| #4041 | Use the reserved final response round after an unsent capacity rejection. The reported 8,273-token limit still applies. | AgentCapacityReplanTest, AdaptiveAdmissionTest |
| #4043, #4046, #4048, #4066, #4068 | Suppress immediate repeated reads of a timed-out page. Keep other URLs eligible and preserve budget exhaustion separately. | ReadUrlToolTest, MultiEngineSearchToolTest |
| #4044, #4045, #4047, #4049 | Preserve unavailable, denied and payment-required outcomes across cached refusals. Do not spend another page allowance on a known denied origin. | ReadUrlToolTest |
| #4050 | Distinguish a conflicting issue-list cursor from ordinary expiry. A fresh query requires the original filters and current authority. | GitHubPaginationRuntimeResumeTest |
| #4051, #4054 | Use valid workflow and job identities for bounded reads. Report missing prerequisites and unexecuted fixture steps as incomplete. | GitHubSelfTestReadsTest, GitHubVerifiedSessionTest |
| #4052, #4053 | Isolate document extraction errors from transport failures. Reset stale tool-round finish state and report partial output only if a draft exists. | ReadUrlToolTest, AnswerValidationStructuredTest |
| #4055, #4058 | Compare effective tool and delegation settings. Ignore migration display state and ordering while blocking material permission or routing changes. | ConfiguredDispatchAuthorityTest, PreparationReplayFenceTest |
| #4059, #4070, #4071 | Reject truncated saved-page notes. Recover from the exact verified page only when a fresh read and matching digest support it. | SavedPageDeterministicRecoveryTest, GitHubClaimExtractionTest |
| #4060 | Disambiguate a named repository for a read only within existing selected connections. Preserve ambiguity across accounts. | GitHubTaskAcceptanceScopeTest |
| #4061 | Retain unavailable executor or schema evidence and prevent dispatch without a bound executor. | ToolAdmissionFailureReceiptTest |
| #4065 | Give each saved claim batch a bounded interval capped by both original task and worker deadlines. | GitHubVerifiedSessionTest |
| #4067 | Preserve sanitized exception-type hashes for exact, call-bound execution failures. The report did not name the tool or exception. | ToolReportIncidentProjectionTest |
| #4069, #4071 | Advertise the supported changes read and base revision in the compact schema. Give bounded guidance for invalid decision options. | GitHubOperationToolTest, GitHubDecisionToolTest |

## Device and desktop checks for release qualification

1. On the rebuilt Android app, benchmark the selected Gateway model. Send an ordinary prompt twice rapidly. Confirm one user turn, one model invocation and a final reply using the same endpoint and model.
2. Interrupt metadata access, edit the draft, then restore the connection. The changed draft must remain unsent until the next explicit Send.
3. Queue a message in a new Gateway conversation. Confirm it is visible locally before the remote chat exists. With a saved queued job, restart the desktop manager and confirm it resumes under the original job ID.
4. Restrict progress feed capacity while a job finishes. Confirm result recovery after the instructed delay, with no second inference or duplicate answer.
5. Verify that canceled, superseded, expired and identity-mismatched work cannot be restarted by a later resume or status check.

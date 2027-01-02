# Open issue review, 31 December 2026

Reviewed against PR #4398 at 29b4f8135c8cfe26d75844143250fe1f6032de86.
The actions below distinguish code changes, existing regression coverage and
external prerequisites. Android execution and live provider verification remain
unqualified until CI and device tests run.

| Issues | Investigation and action |
| --- | --- |
| #4427, #4418, #4408, #4407, #4416 | Corrected HTTP refusal classification and cached read receipts. Preserve access, payment and missing-page causes, prohibit replay of denied requests and retain the original status separately for cached results. Transport interruption still requires a different authorized source or a later retry. See ReadUrlFailureReceiptTest and ReadUrlToolTest. |
| #4424, #4425, #4419, #4414, #4413 | Reviewed search aggregation, timeout handling and SearchFailureNotice. Existing SearchFailureNoticeTest and MultiEngineSearchToolTest cover unavailable engines, partial results and bounded recovery. Provider outages cannot be repaired by the app; configure another authorized engine or retry after recovery. Unknown causes remain unknown. |
| #4412 | Reviewed WebSearchTool credential cooldown and SearchServiceHealth. Reconnect the selected search connection after checking its credentials. Existing WebSearchToolTest covers connection behavior. No credentials were available to repair the remote account. |
| #4417 | Reviewed ReadUrlTool admission and SearchTaskRecovery. The page budget must remain bounded; use retained evidence or start a new turn. ReadUrlToolTest and adaptive search tests cover admission. |
| #4410, #4415 | Reviewed ToolArgumentValidator and its schema and constraint repair paths. GitHubArgumentAdmissionTest and ToolArgumentDiagnosticsTest cover exact selectors, bounded corrections and invalid composite arguments. Corrections must preserve user scope. |
| #4421, #4346 | Reviewed GitHub response and permission classification. A 404 can mean missing or inaccessible; a 403 can have several causes. GitHubFailureRecoveryClassificationTest and GitHubRateLimitResponseEvidenceTest cover typed evidence. Check the selected connection's repository access and endpoint permissions. |
| #4423, #4420, #4347 | Reviewed GitHubTaskAcceptanceScope, GitHubBoundRepositoryTool and GitHubStatusRequest. Preserve PR revision binding and report unavailable policy observations without claiming verification. GitHubStatusCorrectnessTest and GitHubBoundRepositoryToolTest cover stale or mismatched evidence. |
| #4345, #4343, #4342 | Reviewed acceptance finalization and research delivery. GitHubNoEvidenceFinalizationTest and SearchFailureNoticeTest cover retained evidence and qualified partial results. Historical reports without causal evidence cannot establish a specific underlying fault. |

Closure records the investigation and corrective action for each report.
External access, service availability and live verification remain dependent on
the user's configured connections and CI.

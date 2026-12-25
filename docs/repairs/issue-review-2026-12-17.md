# December 17 incident review

The reports describe the installed build e6f4062b. Review was performed against
the PR branch at f6841c8 and its subsequent repairs. Device reproduction and
hosted Android tests remain separate qualification steps.

| Issues | Action and evidence |
| --- | --- |
| 3909, 3910 | Reviewed bounded pagination recovery in GitHubRemotePageRecovery and GitHubPaginationBoundary. Missing pages require native page evidence; incomplete traversal remains visible. |
| 3911, 3912 | Reviewed PR head guards and GitHubAcceptanceRecoveryEvidence. A changed head requires fresh evidence. Inaccessible checks or protection cannot be declared verified. |
| 3913 | Reviewed provider admission and GitHubSchemaBudget. Capacity remains a hard boundary; the installed report used a conservative 4096-token window. |
| 3914, 3915 | Reviewed GitHubNoOutputProgress and OutputLimitRecoverySession. Reasoning-only output and repeated visible text have bounded recovery and retain the partial draft. |
| 3916, 3924 | Reviewed ReadUrlTool redirect limits and scoped Web Intelligence acquisition. Timeouts and redirect loops require an alternate source or a later authorized attempt. Redirect loops are not followed indefinitely. |
| 3917, 3918 | Reviewed GitHubResultViews cursor ownership and correction calls. A cursor is bound to its issuing operation; wrong-operation requests are rejected before dispatch. |
| 3919, 3920 | Added a required query to the advertised GitHub search contract, including action-specific projections. Added a contract regression for missing queries and saved cursors. |
| 3921 | Reviewed answer-review failure classification and retained output handling. The report lacks the original review error, so its exact cause remains unknown. |
| 3922, 3926 | Corrected locally proven read-only transport failures in observed outcomes and retained reconciliation checks. Explicit reconciliation debt, unknown mutations and unsupported receipts remain blocked. Added regression coverage. |
| 3923, 3925 | Reviewed the incident batches against the source, search, budget and reconciliation paths above. Batch reports omit some per-operation details; budget exhaustion remains bounded. |

Kotlin formatting and generated inventory checks were run locally. Android
unit execution and physical-device reproduction require hosted qualification.
Issue closure records the requested review and source actions. It does not
establish that every reported device incident has been reproduced or resolved
on an installed build.

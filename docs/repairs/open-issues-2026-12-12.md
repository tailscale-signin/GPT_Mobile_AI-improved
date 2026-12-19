# December 12 open-issue repairs and actions

Repository: **tailscale-signin/GPT_Mobile_AI-improved**. Active draft: **PR #2651**, branch `feature/windows-native-benchmark-kit`.

Both GitHub search and the complete REST inventory returned **76 open issues: #3581 through #3656**. All were inspected. The reports came from earlier app source revisions; the review began at `40db0b4b` and preserves concurrent work through `69f1b0235`. Approved diagnostic payloads were not modified or copied into this record.

The owner instructed that a completed action counts as resolution. Every entry below identifies the actual repair, executed regression, source review or configuration diagnosis and its limits. GitHub closure is an action-tracking outcome; it does not establish restored account credit, endpoint availability, device behavior or successful replay of an old task.

## Repairs and integration

1. **Search cooldown reports:** a matching native search receipt with no dispatch now produces a source-unavailable explanation and backoff guidance. Contradictory or foreign receipts cannot acquire it.
2. **Unsupported MCP schemas:** the exact native rejection maps to tool-unavailable instead of a generic failure. Contract and permission checks remain enforced.
3. **Document extraction handoff:** incomplete inline documents preserve bounded continuation arguments and an observed retrieval receipt. The body-received flag uses actual consumed bytes, including zero-byte early EOF, and unread coverage remains explicit.
4. **Deadline recovery:** a current typed expired-window stop overrides stale continuation guidance. It requests a new time grant while preserving uncertain-write and changed-authority precedence.
5. **Unavailable model recovery:** both typed missing/unavailable-model categories retain configuration-repair guidance and suppress unchanged retry. Ambiguous HTTP404s remain ambiguous.
6. **Concurrent CI and restart fixes preserved:** another worker delivered the equivalent observer-compatible Docker fixture correction while this intake was active. That commit and its following interrupted-profile-check fix were retained instead of duplicating the local fixture repair.

## Validation

| Scope | Observed result |
| --- | --- |
| Search/report and document handoff owners | 7 passed |
| Existing authorized tool-name tests | 5 passed |
| Existing adaptive search tests | 11 passed |
| Checkpoint, terminal and deadline recovery | 15 passed |
| Provider rejection classification | 14 passed |
| Current Gateway profile checks | 4 passed |
| Original-source / deliberately weakened controls | Compiled and failed the expected 5, 2, 1 and 1 regressions |
| Independent source review | Approved after the empty-body observation correction |
| Canonical fast validation | Passed: 1,440 run / 1,433 passed / 7 conditional skips |

Source hashes from every positive JVM receipt were rechecked against the integrated tree. New full diagnostic-projection tests are committed for hosted Android execution. Full Android, real Docker execution, physical devices and live providers were not qualified by the host scopes above. The current branch still requires its applicable hosted checks before any merge or release.

[Machine-readable per-issue ledger](open-issues-2026-12-12-task.json) · [Integrated evidence](evidence/open-issues-2026-12-12/integration-receipt.json) · [Deadline regression evidence](evidence/issue-deadline-recovery-2026-12-12/after-receipt.json)

## Every issue

### Issue 3581

**[Debug] tools · TOOL_FAILURE · REPEATED_FAILURE**

**Finding:** The unchanged PR context operation was suppressed after repeated failures. The incident timeline also contains pagination-incomplete, but does not retain the original PR response.

**Action completed:** Reviewed the bounded repeated-failure guard and current partial PR inventory handling; retained the guard and recorded the diagnostic cause. Existing metadata-only PR context and explicit file coverage must be used when a file inventory hits GitHub limits.

**Verification:** Existing behavioral regression source reviewed; no new execution of these two Android classes.

**Remaining limits:** The original upstream PR failure cannot be reproduced from redacted payload alone. A metadata read is not complete file-review evidence.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [GitHubPullFileInventory.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubPullFileInventory.kt)

### Issue 3582

**[Debug] tools · TOOL_FAILURE · tool_precheck**

**Finding:** PR precheck reached the exact-call repeat limit: three prior admissions included two dispatched failures and one unsent refusal.

**Action completed:** Reviewed current repeat accounting and bounded recovery. The refusal remains explicit; corrected arguments, retained evidence or an independently authorized operation are required instead of resetting the spent limit.

**Verification:** Existing bounded-retry and repeat-limit regression source reviewed.

**Remaining limits:** No new successful PR read or installed-device recovery is established.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [ToolDependencyDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolDependencyDiagnostics.kt)

### Issue 3583

**[Debug] chat · GITHUB_EVIDENCE_REQUIRED · LINKED_RECEIPT_INELIGIBLE**

**Finding:** The incident retained 43 receipts but no verified acceptance criteria; linked claims included failed operations. Receipt presence did not prove successful completion.

**Action completed:** Reviewed current criterion-to-receipt eligibility and retained-checkpoint behavior; kept failed reads ineligible and preserved all unmet criteria. Recorded the action for closure without upgrading the failed operation to success.

**Verification:** Executed the complete GitHubVerificationCheckpointTest as part of the 15-test host suite; related acceptance-work source reviewed.

**Remaining limits:** No successful rerun of the original GitHub task is claimed. Live operation and answer quality still require current authorized evidence.

**Source:** [GitHubAcceptanceWork.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWork.kt) · [GitHubVerificationCheckpoint.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpoint.kt) · [GitHubEvidencePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidencePolicy.kt)

### Issue 3584

**[Debug] chat · GITHUB_TASK_INCOMPLETE · task_budget**

**Finding:** The accepted task time window was expired. Remaining tool calls did not grant additional elapsed time. Inspection also reproduced a current recovery projection that allowed an older generic resume hint to override a newer typed deadline stop.

**Action completed:** Fixed GitHubEffectiveRecovery to honor the current typed deadline stop as well as the original failure. Recovery now asks for an explicit new time window, preserves receipts and remaining criteria, and retains uncertain-write/authority precedence.

**Verification:** 15 focused JVM tests passed (12 existing checkpoint/terminal cases and 3 new deadline recovery cases). A compiling negative control failed exactly the new deadline-stop regression.

**Remaining limits:** A fresh time grant remains required. This repair does not prove the projection defect caused every historical expiry or that any expired task completed.

**Source:** [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt) · [GitHubExecutionLimits.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt) · [GitHubTaskLifecycle.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt)

### Issue 3585

**[Debug] chat · SOURCE_PAYMENT_REQUIRED · model_invocation**

**Finding:** Anthropic returned HTTP 400 with typed BILLING_UNAVAILABLE at model invocation; automatic retry was already disabled.

**Action completed:** Reviewed the captured denial against current provider rejection handling and added/ran a regression for the exact Anthropic credit-denial shape. It retains BILLING_UNAVAILABLE, rejects unchanged automatic retry, gives configuration-repair guidance, and excludes provider account prose.

**Verification:** Executed full ProviderRejectionDiagnosticsTest: 14/14 passed, including knownAnthropicCreditDenialRequiresConfigurationRepairWithoutRetainingProviderText.

**Remaining limits:** An app patch cannot restore API account credit. Review billing/usage for the selected API account or explicitly select an eligible profile before retrying saved work. No live account change or successful generation was observed.

**Source:** [ProviderRejectionDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderRejectionDiagnostics.kt) · [ProviderFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt)

### Issue 3586

**[Debug] chat · GATEWAY_CAPABILITY_UNAVAILABLE · CONNECT_TIMEOUT**

**Finding:** The selected LLAMA Gateway capability preflight ended in CONNECT_TIMEOUT before upstream inference. The report contains no observed Gateway recovery.

**Action completed:** Reviewed the capability-error producer, typed transport diagnostics, same-route bounded preflight, readiness negotiation and recovery hint. Preserved the selected Gateway/model identity and no-inference/no-replay guards. Documented restoring reachability and refreshing capabilities on that same connection before resuming retained work.

**Verification:** Inspected GatewayCapabilityFailureEvidenceTest.nestedConnectTimeoutRetainsItsTypedCauseWithoutConnectionDetails and localPreflightFailureRetainsItsTransportCategoryWithoutDisclosingTheEndpoint. Inspected LocalConnectionPreflightTest.cooldownIsHonoredAndTransientFailureRecoversBeforeOneInferenceDispatch and persistentFailureStopsAfterBoundedChecksWithoutInference. These existing tests were not rerun in this intake.

**Remaining limits:** Host/network reachability was not measured from the affected phone. Start/reconnect the selected Gateway, check its configured address/port and network path, then explicitly refresh capability readiness. An audit/closure does not establish restored connectivity.

**Source:** [GatewayCapabilityFailureEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityFailureEvidence.kt) · [LocalConnectionPreflight.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalConnectionPreflight.kt) · [LocalServiceHealth.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalServiceHealth.kt) · [GatewayAPIImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt) · [GitHubFailurePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePolicy.kt)

### Issue 3587

**[Debug] chat · SOURCE_UNAVAILABLE · model_invocation**

**Finding:** NVIDIA returned HTTP 410 with typed GONE; the capture does not identify which endpoint/model was retired.

**Action completed:** Verified the existing HTTP410 path retains GONE, disables unchanged retry and requests configuration repair. During this review, fixed a related concrete defect: an explicit model_unavailable HTTP404 now receives the same no-retry/configuration-recovery fields as model_not_found. Ambiguous 404s remain unclassified as model retirement.

**Verification:** Executed full ProviderRejectionDiagnosticsTest: 14/14 passed, including httpGoneRecordsStatusCategoryWithoutInventingAModelDeprecation and explicitUnavailableModelRequiresConfigurationRepairForEitherTypedField. Pre-fix negative control: 14 tests, one failure because model_unavailable lacked retry/recovery fields.

**Remaining limits:** The related model_unavailable repair is not proof of the HTTP410 root cause. Verify the selected provider endpoint and current model availability; the incident omitted their raw identities. No endpoint replacement or live NVIDIA request was performed.

**Source:** [ProviderRejectionDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderRejectionDiagnostics.kt) · [ProviderFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt)

### Issue 3588

**[Debug] tools · TOOL_UNAVAILABLE · UNKNOWN_TOOL**

**Finding:** A tool name not present in the advertised round was requested while local catalog discovery was available; the request was not dispatched.

**Action completed:** Reviewed current catalog recovery and executed all five AuthorizedToolNames tests plus the connection-scope negative control. Exact advertised names and connection-scoped aliases are preserved without selecting another account.

**Verification:** AuthorizedToolNames 5/5 passed; deliberately removing connection scoping caused exactly two expected failures. Catalog integration source reviewed.

**Remaining limits:** The report omits the requested private tool name. Availability of the original external MCP tool is not established.

**Source:** [ProgressiveToolCatalog.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt) · [AuthorizedToolNames.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AuthorizedToolNames.kt)

### Issue 3589

**[Debug] tools · TOOL_UNAVAILABLE · UNKNOWN_TOOL**

**Finding:** A tool name not present in the advertised round was requested while local catalog discovery was available; the request was not dispatched.

**Action completed:** Reviewed current catalog recovery and executed all five AuthorizedToolNames tests plus the connection-scope negative control. Exact advertised names and connection-scoped aliases are preserved without selecting another account.

**Verification:** AuthorizedToolNames 5/5 passed; deliberately removing connection scoping caused exactly two expected failures. Catalog integration source reviewed.

**Remaining limits:** The report omits the requested private tool name. Availability of the original external MCP tool is not established.

**Source:** [ProgressiveToolCatalog.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt) · [AuthorizedToolNames.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AuthorizedToolNames.kt)

### Issue 3590

**[Debug] tools · TOOL_FAILURE · tool_precheck**

**Finding:** The original application-owned cause is UNSUPPORTED_TOOL_SCHEMA, confirmed against the report code identity; the generic TOOL_FAILURE obscured this local MCP contract rejection.

**Action completed:** Implemented exact public mapping to TOOL_UNAVAILABLE and added both a pure alias regression and a full diagnostic-projection regression. Unsupported input/output contracts still block execution before dispatch.

**Verification:** The new seven-case source-report suite passed; original declarations reproduce five failures. Full Android projection regression is added but was not run locally.

**Remaining limits:** No private MCP schema was provided, so its unsupported keyword cannot be repaired or qualified here; no contract validation was relaxed.

**Source:** [IssueReportCodes.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportCodes.kt) · [AgentToolResolver.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver.kt)

### Issue 3591

**[Debug] chat · GATEWAY_CAPABILITY_UNAVAILABLE · CONNECT_TIMEOUT**

**Finding:** The selected LLAMA Gateway capability preflight ended in CONNECT_TIMEOUT before upstream inference. The report contains no observed Gateway recovery.

**Action completed:** Reviewed the capability-error producer, typed transport diagnostics, same-route bounded preflight, readiness negotiation and recovery hint. Preserved the selected Gateway/model identity and no-inference/no-replay guards. Documented restoring reachability and refreshing capabilities on that same connection before resuming retained work.

**Verification:** Inspected GatewayCapabilityFailureEvidenceTest.nestedConnectTimeoutRetainsItsTypedCauseWithoutConnectionDetails and localPreflightFailureRetainsItsTransportCategoryWithoutDisclosingTheEndpoint. Inspected LocalConnectionPreflightTest.cooldownIsHonoredAndTransientFailureRecoversBeforeOneInferenceDispatch and persistentFailureStopsAfterBoundedChecksWithoutInference. These existing tests were not rerun in this intake.

**Remaining limits:** Host/network reachability was not measured from the affected phone. Start/reconnect the selected Gateway, check its configured address/port and network path, then explicitly refresh capability readiness. An audit/closure does not establish restored connectivity.

**Source:** [GatewayCapabilityFailureEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityFailureEvidence.kt) · [LocalConnectionPreflight.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalConnectionPreflight.kt) · [LocalServiceHealth.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalServiceHealth.kt) · [GatewayAPIImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt) · [GitHubFailurePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePolicy.kt)

### Issue 3592

**[Debug] chat · SOURCE_UNAVAILABLE · model_invocation**

**Finding:** NVIDIA returned HTTP 410 with typed GONE; the capture does not identify which endpoint/model was retired.

**Action completed:** Verified the existing HTTP410 path retains GONE, disables unchanged retry and requests configuration repair. During this review, fixed a related concrete defect: an explicit model_unavailable HTTP404 now receives the same no-retry/configuration-recovery fields as model_not_found. Ambiguous 404s remain unclassified as model retirement.

**Verification:** Executed full ProviderRejectionDiagnosticsTest: 14/14 passed, including httpGoneRecordsStatusCategoryWithoutInventingAModelDeprecation and explicitUnavailableModelRequiresConfigurationRepairForEitherTypedField. Pre-fix negative control: 14 tests, one failure because model_unavailable lacked retry/recovery fields.

**Remaining limits:** The related model_unavailable repair is not proof of the HTTP410 root cause. Verify the selected provider endpoint and current model availability; the incident omitted their raw identities. No endpoint replacement or live NVIDIA request was performed.

**Source:** [ProviderRejectionDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderRejectionDiagnostics.kt) · [ProviderFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt)

### Issue 3593

**[Debug] chat · SOURCE_PAYMENT_REQUIRED · model_invocation**

**Finding:** Anthropic returned HTTP 400 with typed BILLING_UNAVAILABLE at model invocation; automatic retry was already disabled.

**Action completed:** Reviewed the captured denial against current provider rejection handling and added/ran a regression for the exact Anthropic credit-denial shape. It retains BILLING_UNAVAILABLE, rejects unchanged automatic retry, gives configuration-repair guidance, and excludes provider account prose.

**Verification:** Executed full ProviderRejectionDiagnosticsTest: 14/14 passed, including knownAnthropicCreditDenialRequiresConfigurationRepairWithoutRetainingProviderText.

**Remaining limits:** An app patch cannot restore API account credit. Review billing/usage for the selected API account or explicitly select an eligible profile before retrying saved work. No live account change or successful generation was observed.

**Source:** [ProviderRejectionDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/ProviderRejectionDiagnostics.kt) · [ProviderFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt)

### Issue 3594

**[Debug] chat · GITHUB_EVIDENCE_REQUIRED · UNSUPPORTED_CLAIMS**

**Finding:** The incident reported unsupported claims, with only one verified claim; the captured criteria lacked matching qualifying proof.

**Action completed:** Reviewed current informational-claim eligibility, source freshness and checkpoint preservation. Unsupported output stays unverified and the recovery retains the accepted obligations.

**Verification:** Executed the complete GitHubVerificationCheckpointTest as part of the 15-test host suite; related claim/evidence source reviewed.

**Remaining limits:** The captured output cannot be retrospectively accepted; no live rerun is claimed.

**Source:** [GitHubAcceptanceWork.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubAcceptanceWork.kt) · [GitHubVerificationCheckpoint.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpoint.kt) · [GitHubEvidencePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEvidencePolicy.kt)

### Issue 3595

**[Debug] chat · GITHUB_TASK_INCOMPLETE · final_synthesis**

**Finding:** Full catalog/conformance work stopped with missing executed workflow/job identities, continuation requirements and unexercised operations; the historical report also retained seven ready read candidates.

**Action completed:** Reviewed the current integration preparation, candidate schedule and stop report. Current code reports admitted independent lanes before generic operation blockers, records exact missing prerequisites and retains fixture/cleanup authority.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** Full live catalog qualification and fixture execution have not been established by this intake. Existing current-source scheduling repairs were reviewed; no claim that all capabilities passed.

**Source:** [GitHubIntegrationReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationReport.kt) · [GitHubIntegrationPreparation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationPreparation.kt) · [GitHubChecklistSchedule.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChecklistSchedule.kt) · [GitHubTestChecklist.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt)

### Issue 3596

**[Debug] chat · GITHUB_TASK_INCOMPLETE · task_budget**

**Finding:** The accepted task time window was expired. Remaining tool calls did not grant additional elapsed time. Inspection also reproduced a current recovery projection that allowed an older generic resume hint to override a newer typed deadline stop.

**Action completed:** Fixed GitHubEffectiveRecovery to honor the current typed deadline stop as well as the original failure. Recovery now asks for an explicit new time window, preserves receipts and remaining criteria, and retains uncertain-write/authority precedence.

**Verification:** 15 focused JVM tests passed (12 existing checkpoint/terminal cases and 3 new deadline recovery cases). A compiling negative control failed exactly the new deadline-stop regression.

**Remaining limits:** A fresh time grant remains required. This repair does not prove the projection defect caused every historical expiry or that any expired task completed.

**Source:** [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt) · [GitHubExecutionLimits.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt) · [GitHubTaskLifecycle.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt)

### Issue 3597

**[Debug] chat · GITHUB_TASK_INCOMPLETE · task_budget**

**Finding:** The accepted task time window was expired. Remaining tool calls did not grant additional elapsed time. Inspection also reproduced a current recovery projection that allowed an older generic resume hint to override a newer typed deadline stop.

**Action completed:** Fixed GitHubEffectiveRecovery to honor the current typed deadline stop as well as the original failure. Recovery now asks for an explicit new time window, preserves receipts and remaining criteria, and retains uncertain-write/authority precedence.

**Verification:** 15 focused JVM tests passed (12 existing checkpoint/terminal cases and 3 new deadline recovery cases). A compiling negative control failed exactly the new deadline-stop regression.

**Remaining limits:** A fresh time grant remains required. This repair does not prove the projection defect caused every historical expiry or that any expired task completed.

**Source:** [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt) · [GitHubExecutionLimits.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt) · [GitHubTaskLifecycle.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt)

### Issue 3598

**[Debug] chat · GITHUB_TASK_INCOMPLETE · task_budget**

**Finding:** The accepted task time window was expired. Remaining tool calls did not grant additional elapsed time. Inspection also reproduced a current recovery projection that allowed an older generic resume hint to override a newer typed deadline stop.

**Action completed:** Fixed GitHubEffectiveRecovery to honor the current typed deadline stop as well as the original failure. Recovery now asks for an explicit new time window, preserves receipts and remaining criteria, and retains uncertain-write/authority precedence.

**Verification:** 15 focused JVM tests passed (12 existing checkpoint/terminal cases and 3 new deadline recovery cases). A compiling negative control failed exactly the new deadline-stop regression.

**Remaining limits:** A fresh time grant remains required. This repair does not prove the projection defect caused every historical expiry or that any expired task completed.

**Source:** [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt) · [GitHubExecutionLimits.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt) · [GitHubTaskLifecycle.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt)

### Issue 3599

**[Debug] chat · GITHUB_TASK_INCOMPLETE**

**Finding:** The accepted task time window was expired. Remaining tool calls did not grant additional elapsed time. Inspection also reproduced a current recovery projection that allowed an older generic resume hint to override a newer typed deadline stop.

**Action completed:** Fixed GitHubEffectiveRecovery to honor the current typed deadline stop as well as the original failure. Recovery now asks for an explicit new time window, preserves receipts and remaining criteria, and retains uncertain-write/authority precedence.

**Verification:** 15 focused JVM tests passed (12 existing checkpoint/terminal cases and 3 new deadline recovery cases). A compiling negative control failed exactly the new deadline-stop regression.

**Remaining limits:** A fresh time grant remains required. This repair does not prove the projection defect caused every historical expiry or that any expired task completed.

**Source:** [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt) · [GitHubExecutionLimits.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt) · [GitHubTaskLifecycle.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt)

### Issue 3600

**[Debug] chat · GITHUB_TASK_INCOMPLETE · task_budget**

**Finding:** The accepted task time window was expired. Remaining tool calls did not grant additional elapsed time. Inspection also reproduced a current recovery projection that allowed an older generic resume hint to override a newer typed deadline stop.

**Action completed:** Fixed GitHubEffectiveRecovery to honor the current typed deadline stop as well as the original failure. Recovery now asks for an explicit new time window, preserves receipts and remaining criteria, and retains uncertain-write/authority precedence.

**Verification:** 15 focused JVM tests passed (12 existing checkpoint/terminal cases and 3 new deadline recovery cases). A compiling negative control failed exactly the new deadline-stop regression.

**Remaining limits:** A fresh time grant remains required. This repair does not prove the projection defect caused every historical expiry or that any expired task completed.

**Source:** [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt) · [GitHubExecutionLimits.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt) · [GitHubTaskLifecycle.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt)

### Issue 3601

**[Debug] chat · REQUIRED_TOOL_CAPABILITY_UNAVAILABLE · tool_readiness**

**Finding:** All authorized, advertised and executable GitHub capability counts were zero; the preflight correctly recorded no dispatch and no remote acceptance.

**Action completed:** Reviewed current GitHubCapabilityReadiness, which distinguishes an absent selected inventory from pending/failed catalog acquisition and an unbound executor. It offers the corresponding connection/tool configuration or catalog-refresh recovery while preserving the checkpoint.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** A usable selected GitHub connection and enabled profile/chat tools are still prerequisites. No permission bypass or unobserved remote authorization is asserted.

**Source:** [GitHubCapabilityReadiness.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityReadiness.kt) · [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt) · [GitHubReportRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReportRecovery.kt)

### Issue 3602

**[Debug] tools · INVALID_ARGUMENTS · OTHER_SCHEMA_CONSTRAINT**

**Finding:** The catalog action/name selection failed a semantic schema constraint with one name; exact selector values are absent from the approved diagnostic report.

**Action completed:** Reviewed current exact-selector repair and action-contract lookup. Recovery keeps the selected tool and operation, offers a local schema lookup for unknown actions, and never changes connection scope or accepts malformed selectors.

**Verification:** Existing selector-recovery behavioral methods reviewed, including namedReadAliasSelectsRangesAndUnknownActionsExposeAnExecutableLocalContractLookup and scalarRepairNeverResolvesAliasesPrivateUnadvertisedColdOrRevokedNames.

**Remaining limits:** The precise rejected action cannot be reconstructed from content-free field shapes; these full catalog classes were not executed locally in this intake.

**Source:** [ToolArgumentValidator.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentValidator.kt) · [ProgressiveToolCatalog.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt) · [ToolArgumentRepairBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairBudget.kt)

### Issue 3603

**[Debug] chat · GITHUB_TASK_INCOMPLETE · claim_extraction**

**Finding:** Claim extraction timed out with retained observations and mutable claims that had expired. The report recorded unknown remote acceptance and no automatic resume.

**Action completed:** Reviewed durable extraction batch failure/checkpoint handling and current verifier-input recovery. Previously saved criteria and receipts are preserved; an incomplete provider attempt does not authorize replay or make stale mutable evidence current.

**Verification:** Executed the complete GitHubVerificationCheckpointTest as part of the 15-test host suite; inspected GitHubClaimExtractionTest and claim-extraction source.

**Remaining limits:** The originating provider timeout was not reproduced, and expired mutable observations need a fresh authorized read. Host checkpoint validation is not live provider qualification.

**Source:** [GitHubVerifiedSession.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerifiedSession.kt) · [GitHubVerificationCheckpoint.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubVerificationCheckpoint.kt) · [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt)

### Issue 3604

**[Debug] chat · GITHUB_TOOL_CONTEXT_BUDGET · provider_admission**

**Finding:** The incident estimated 15,823 tokens for the current request and 16,616 prompt tokens against a 4,096-token admitted capacity, leaving no room for 699 required schema tokens.

**Action completed:** Reviewed ToolCatalogAdmission and recovery guidance. The current code exposes the measured admission breakdown, reclaims only optional replay when possible and preserves the current request, answer reserve and protocol-safety reserve. The request requires an actually larger eligible route or an explicitly smaller scope.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** The historical oversized request cannot fit the captured route. No hidden request truncation, fabricated route capacity or successful dispatch is claimed.

**Source:** [ToolCatalogAdmission.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolCatalogAdmission.kt) · [ExecutionRecoveryGuidance.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/ExecutionRecoveryGuidance.kt) · [GitHubFailurePresentation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePresentation.kt)

### Issue 3605

**[Debug] chat · CHAT_FAILED · unknown**

**Finding:** Generic CHAT_FAILED reports had an unrecognized code and no retained typed cause or stage, so the original runtime defect cannot be identified from these payloads.

**Action completed:** Reviewed current provider stream error capture and incident handling. Provider error values now retain source/code availability and invocation evidence; distinct stages and exception fingerprints are not collapsed into one generic incident. Recorded the insufficient-evidence finding for action-based closure.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** The original underlying failures remain unidentified. This is a reporting/review action, not a claim that the unobserved cause was reproduced or repaired.

**Source:** [ProviderAdapters.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderAdapters.kt) · [IssueReportIncidents.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportIncidents.kt)

### Issue 3606

**[Debug] chat · CHAT_FAILED · unknown**

**Finding:** Generic CHAT_FAILED reports had an unrecognized code and no retained typed cause or stage, so the original runtime defect cannot be identified from these payloads.

**Action completed:** Reviewed current provider stream error capture and incident handling. Provider error values now retain source/code availability and invocation evidence; distinct stages and exception fingerprints are not collapsed into one generic incident. Recorded the insufficient-evidence finding for action-based closure.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** The original underlying failures remain unidentified. This is a reporting/review action, not a claim that the unobserved cause was reproduced or repaired.

**Source:** [ProviderAdapters.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderAdapters.kt) · [IssueReportIncidents.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportIncidents.kt)

### Issue 3607

**[Debug] tools · INVALID_ARGUMENTS · OTHER_SCHEMA_CONSTRAINT**

**Finding:** The catalog action/name selection failed a semantic schema constraint with one name; exact selector values are absent from the approved diagnostic report.

**Action completed:** Reviewed current exact-selector repair and action-contract lookup. Recovery keeps the selected tool and operation, offers a local schema lookup for unknown actions, and never changes connection scope or accepts malformed selectors.

**Verification:** Existing selector-recovery behavioral methods reviewed, including namedReadAliasSelectsRangesAndUnknownActionsExposeAnExecutableLocalContractLookup and scalarRepairNeverResolvesAliasesPrivateUnadvertisedColdOrRevokedNames.

**Remaining limits:** The precise rejected action cannot be reconstructed from content-free field shapes; these full catalog classes were not executed locally in this intake.

**Source:** [ToolArgumentValidator.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentValidator.kt) · [ProgressiveToolCatalog.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProgressiveToolCatalog.kt) · [ToolArgumentRepairBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairBudget.kt)

### Issue 3608

**[Debug] chat · GITHUB_TASK_INCOMPLETE · final_synthesis**

**Finding:** Full catalog/conformance work stopped with missing executed workflow/job identities, continuation requirements and unexercised operations; the historical report also retained seven ready read candidates.

**Action completed:** Reviewed the current integration preparation, candidate schedule and stop report. Current code reports admitted independent lanes before generic operation blockers, records exact missing prerequisites and retains fixture/cleanup authority.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** Full live catalog qualification and fixture execution have not been established by this intake. Existing current-source scheduling repairs were reviewed; no claim that all capabilities passed.

**Source:** [GitHubIntegrationReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationReport.kt) · [GitHubIntegrationPreparation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationPreparation.kt) · [GitHubChecklistSchedule.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChecklistSchedule.kt) · [GitHubTestChecklist.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt)

### Issue 3609

**[Debug] chat · SOURCE_PAYMENT_REQUIRED · provider_admission**

**Finding:** A local provider-admission gate retained a prior PROVIDER_QUOTA denial and stopped before dispatch; no new remote failure was observed.

**Action completed:** Reviewed the saved quota gate, generation-round recheck and cause-specific blocked-message implementation. Retained the no-dispatch decision and documented the permitted explicit recheck after account/profile correction; no silent provider switch or renewed spend was introduced.

**Verification:** Source review of primaryProviderAdmissionFailure and ProviderGenerationAdmissionSession. Inspected ProviderGenerationAdmissionSessionTest.retainedActionSkipsGenerationButEveryActualRoundRechecksTheOriginalGate and cancellationOfAdmissionNeverEntersTheProviderOrBecomesAQuotaFailure; these session tests were not rerun in this intake.

**Remaining limits:** The report is evidence of the local refusal, not a fresh billing read. API quota/billing or an explicit eligible-profile change remains necessary before an authorized recheck; no successful remote generation was observed.

**Source:** [ChatRepositoryImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt) · [ProviderGenerationAdmissionSession.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderGenerationAdmissionSession.kt) · [ProviderFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt) · [ProviderBudgetEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderBudgetEvidence.kt)

### Issue 3610

**[Debug] chat · SOURCE_PAYMENT_REQUIRED · provider_admission**

**Finding:** A local provider-admission gate retained a prior PROVIDER_QUOTA denial and stopped before dispatch; no new remote failure was observed.

**Action completed:** Reviewed the saved quota gate, generation-round recheck and cause-specific blocked-message implementation. Retained the no-dispatch decision and documented the permitted explicit recheck after account/profile correction; no silent provider switch or renewed spend was introduced.

**Verification:** Source review of primaryProviderAdmissionFailure and ProviderGenerationAdmissionSession. Inspected ProviderGenerationAdmissionSessionTest.retainedActionSkipsGenerationButEveryActualRoundRechecksTheOriginalGate and cancellationOfAdmissionNeverEntersTheProviderOrBecomesAQuotaFailure; these session tests were not rerun in this intake.

**Remaining limits:** The report is evidence of the local refusal, not a fresh billing read. API quota/billing or an explicit eligible-profile change remains necessary before an authorized recheck; no successful remote generation was observed.

**Source:** [ChatRepositoryImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt) · [ProviderGenerationAdmissionSession.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/provider/ProviderGenerationAdmissionSession.kt) · [ProviderFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt) · [ProviderBudgetEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderBudgetEvidence.kt)

### Issue 3611

**[Debug] chat · GATEWAY_CAPABILITY_UNAVAILABLE · CONNECT_TIMEOUT**

**Finding:** The selected LLAMA Gateway capability preflight ended in CONNECT_TIMEOUT before upstream inference. The report contains no observed Gateway recovery.

**Action completed:** Reviewed the capability-error producer, typed transport diagnostics, same-route bounded preflight, readiness negotiation and recovery hint. Preserved the selected Gateway/model identity and no-inference/no-replay guards. Documented restoring reachability and refreshing capabilities on that same connection before resuming retained work.

**Verification:** Inspected GatewayCapabilityFailureEvidenceTest.nestedConnectTimeoutRetainsItsTypedCauseWithoutConnectionDetails and localPreflightFailureRetainsItsTransportCategoryWithoutDisclosingTheEndpoint. Inspected LocalConnectionPreflightTest.cooldownIsHonoredAndTransientFailureRecoversBeforeOneInferenceDispatch and persistentFailureStopsAfterBoundedChecksWithoutInference. These existing tests were not rerun in this intake.

**Remaining limits:** Host/network reachability was not measured from the affected phone. Start/reconnect the selected Gateway, check its configured address/port and network path, then explicitly refresh capability readiness. An audit/closure does not establish restored connectivity.

**Source:** [GatewayCapabilityFailureEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityFailureEvidence.kt) · [LocalConnectionPreflight.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalConnectionPreflight.kt) · [LocalServiceHealth.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalServiceHealth.kt) · [GatewayAPIImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt) · [GitHubFailurePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePolicy.kt)

### Issue 3612

**[Debug] tools · GITHUB_TRANSIENT_NETWORK · tool_execution**

**Finding:** Typed DNS failure during github_context action=checks. Four read attempts were recorded, with three unanswered reads and one HTTP response.

**Action completed:** Reviewed read-only transport retry, circuit cooldown and operation-scoped retry debt. Confirmed bounded same-authority read recovery, no automatic replay of writes, and retention of incomplete observations; documented resuming the exact saved read after DNS/network recovery.

**Verification:** Inspected GitHubReadRetryTest.circuitProbeAfterTwoServerErrorsCompletesTheOriginalRead, circuitRecoveryNeverWaitsForWritesOrLongCooldowns, and wrappedTlsFailureIsReportedWithoutRetryingOrTrippingTheCircuit. Existing tests were not rerun in this intake.

**Remaining limits:** The affected device DNS/network path was not available for measurement. Restore connectivity and resume the saved exact operation with its existing retry debt; a completed HTTP response in one report does not establish full inventory coverage.

**Source:** [GitHubReadRetry.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadRetry.kt) · [GitHubRequestCircuit.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRequestCircuit.kt) · [GitHubRetryAllowance.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRetryAllowance.kt) · [GitHubTransportRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTransportRecovery.kt)

### Issue 3613

**[Debug] tools · GITHUB_TRANSIENT_NETWORK · tool_execution**

**Finding:** Typed DNS failure during github_pr action=context. Three read attempts were recorded, all unanswered.

**Action completed:** Reviewed read-only transport retry, circuit cooldown and operation-scoped retry debt. Confirmed bounded same-authority read recovery, no automatic replay of writes, and retention of incomplete observations; documented resuming the exact saved read after DNS/network recovery.

**Verification:** Inspected GitHubReadRetryTest.circuitProbeAfterTwoServerErrorsCompletesTheOriginalRead, circuitRecoveryNeverWaitsForWritesOrLongCooldowns, and wrappedTlsFailureIsReportedWithoutRetryingOrTrippingTheCircuit. Existing tests were not rerun in this intake.

**Remaining limits:** The affected device DNS/network path was not available for measurement. Restore connectivity and resume the saved exact operation with its existing retry debt; a completed HTTP response in one report does not establish full inventory coverage.

**Source:** [GitHubReadRetry.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReadRetry.kt) · [GitHubRequestCircuit.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRequestCircuit.kt) · [GitHubRetryAllowance.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRetryAllowance.kt) · [GitHubTransportRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTransportRecovery.kt)

### Issue 3614

**[Debug] chat · GITHUB_TASK_INCOMPLETE · MATCHING_OBSERVATION_INCOMPLETE**

**Finding:** Status verification was 5/7: commit-check and review-decision observations were missing even though other policy evidence was retained. A branch-protection 404 did not establish those missing observations.

**Action completed:** Reviewed current status request/evidence and call admission. Routine status now has a bounded allowance for paged checks and revision-bound review reads; missing check or review observations stay explicit and cannot grant readiness.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** No fresh current-head check/review collection for the historical app task was executed in this intake; merge/release readiness is not established.

**Source:** [GitHubStatusRequest.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusRequest.kt) · [GitHubStatusEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubStatusEvidence.kt) · [GitHubExecutionLimits.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt)

### Issue 3615

**[Debug] chat · SOURCE_PAYMENT_REQUIRED · response_stream**

**Finding:** An OpenAI response.failed event carried insufficient_quota after an HTTP200 handshake. Generation did not complete; remote acceptance remained unknown and replay was disabled.

**Action completed:** Reviewed current stream classification, budget-specific guidance and saved-response evidence. Confirmed the application distinguishes successful HTTP handshake from failed generation, retains the quota cause and saved output, and does not authorize whole-request replay.

**Verification:** Inspected ProviderStreamFailureTest.failedResponseAndHttpRejectionUseTheSameBudgetCategory and acceptedStreamWithExhaustedCreditsRequiresConfigurationInsteadOfRetry; these stream integration tests were not rerun in this intake.

**Remaining limits:** API billing/usage correction or an explicitly selected eligible profile is still required. The report does not establish a response completion or permission to replay an uncertain accepted request. No live provider request was performed.

**Source:** [ProviderStreamFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderStreamFailure.kt) · [ProviderFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt) · [ProviderBudgetEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderBudgetEvidence.kt)

### Issue 3616

**[Debug] voice · VOICE_MICROPHONE_BUSY · capture_read**

**Finding:** Android reported silenced microphone input despite granted permission and foreground access; zero PCM samples were captured, output focus was denied and the local recognizer still held its own lease. This does not establish a competing app lease.

**Action completed:** Reviewed current AndroidVoiceCapture and microphone ownership behavior. Current code allows permitted recording despite denied output focus, requests private-input arbitration, shares one bounded initial-route settling window, preserves the recorder during a transient policy transition, announces readiness only after captured PCM, and stops after persistent platform silencing. Documented the device-side recovery boundary.

**Verification:** Inspected AndroidVoiceCaptureTest.deniedOutputFocusDoesNotBlockPermittedRecordingOrPcm, persistentSilencingAfterRecordingStartsIsNotAnAppLeaseConflict, inputRouteCanRecoverBeforeTheFirstReadWithoutRecreatingTheRecorder, and transientSilencingDuringFirstReadDiscardsThatBufferAndKeepsTheRecorder. These Android tests were not rerun in this intake.

**Remaining limits:** Physical ASUS/Android capture was not tested. Check the system microphone switch, keep Voice foreground, finish another active recording/call if present and explicitly retry. The incident does not identify another microphone owner, and no such owner is assumed.

**Source:** [MoonshineVoiceRecognizer.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/MoonshineVoiceRecognizer.kt) · [VoiceMicrophoneLease.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceMicrophoneLease.kt) · [VoiceCaptureFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptureFailure.kt)

### Issue 3617

**[Debug] chat · GATEWAY_CAPABILITY_UNAVAILABLE · CONNECT_TIMEOUT**

**Finding:** The selected LLAMA Gateway capability preflight ended in CONNECT_TIMEOUT before upstream inference. The report contains no observed Gateway recovery.

**Action completed:** Reviewed the capability-error producer, typed transport diagnostics, same-route bounded preflight, readiness negotiation and recovery hint. Preserved the selected Gateway/model identity and no-inference/no-replay guards. Documented restoring reachability and refreshing capabilities on that same connection before resuming retained work.

**Verification:** Inspected GatewayCapabilityFailureEvidenceTest.nestedConnectTimeoutRetainsItsTypedCauseWithoutConnectionDetails and localPreflightFailureRetainsItsTransportCategoryWithoutDisclosingTheEndpoint. Inspected LocalConnectionPreflightTest.cooldownIsHonoredAndTransientFailureRecoversBeforeOneInferenceDispatch and persistentFailureStopsAfterBoundedChecksWithoutInference. These existing tests were not rerun in this intake.

**Remaining limits:** Host/network reachability was not measured from the affected phone. Start/reconnect the selected Gateway, check its configured address/port and network path, then explicitly refresh capability readiness. An audit/closure does not establish restored connectivity.

**Source:** [GatewayCapabilityFailureEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityFailureEvidence.kt) · [LocalConnectionPreflight.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalConnectionPreflight.kt) · [LocalServiceHealth.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalServiceHealth.kt) · [GatewayAPIImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt) · [GitHubFailurePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePolicy.kt)

### Issue 3618

**[Debug] chat · GITHUB_TASK_INCOMPLETE · final_synthesis**

**Finding:** Full catalog/conformance work stopped with missing executed workflow/job identities, continuation requirements and unexercised operations; the historical report also retained seven ready read candidates.

**Action completed:** Reviewed the current integration preparation, candidate schedule and stop report. Current code reports admitted independent lanes before generic operation blockers, records exact missing prerequisites and retains fixture/cleanup authority.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** Full live catalog qualification and fixture execution have not been established by this intake. Existing current-source scheduling repairs were reviewed; no claim that all capabilities passed.

**Source:** [GitHubIntegrationReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationReport.kt) · [GitHubIntegrationPreparation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationPreparation.kt) · [GitHubChecklistSchedule.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubChecklistSchedule.kt) · [GitHubTestChecklist.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt)

### Issue 3619

**[Debug] chat · GITHUB_TASK_INCOMPLETE · acceptance_verification**

**Finding:** The visible criteria were 4/5 while subordinate conformance still lacked 69 required capabilities, including live execution, workflow/job identity and continuation evidence.

**Action completed:** Reviewed current checklist/conformance propagation and the precise integration stop report; top-level progress cannot retire unverified subordinate obligations. Pending continuation and live-evidence prerequisites remain in the saved plan.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** No full catalog qualification is claimed. Missing live execution and owned fixture cleanup remain execution prerequisites.

**Source:** [GitHubTestChecklist.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt) · [GitHubCapabilityConformance.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubCapabilityConformance.kt) · [GitHubIntegrationReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationReport.kt)

### Issue 3620

**[Debug] chat · GITHUB_TASK_INCOMPLETE**

**Finding:** The conformance checkpoint retained four graph-input blockers plus missing workflow/job, live execution and continuation evidence.

**Action completed:** Reviewed current graph-input and selected-revision prerequisite handling together with the integration report. The report distinguishes missing graph indexing/inputs from an observed graph and lists the exact prerequisites rather than marking them passed.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** Current authorized graph inputs and live workflow/job evidence still must be supplied/executed for qualification.

**Source:** [GitHubIntegrationReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationReport.kt) · [GitHubSelfTestPrerequisites.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestPrerequisites.kt) · [GitHubIntegrationPreparation.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationPreparation.kt)

### Issue 3621

**[Debug] chat · GITHUB_TASK_INCOMPLETE**

**Finding:** The accepted task time window was expired. Remaining tool calls did not grant additional elapsed time. Inspection also reproduced a current recovery projection that allowed an older generic resume hint to override a newer typed deadline stop.

**Action completed:** Fixed GitHubEffectiveRecovery to honor the current typed deadline stop as well as the original failure. Recovery now asks for an explicit new time window, preserves receipts and remaining criteria, and retains uncertain-write/authority precedence.

**Verification:** 15 focused JVM tests passed (12 existing checkpoint/terminal cases and 3 new deadline recovery cases). A compiling negative control failed exactly the new deadline-stop regression.

**Remaining limits:** A fresh time grant remains required. This repair does not prove the projection defect caused every historical expiry or that any expired task completed.

**Source:** [GitHubEffectiveRecovery.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubEffectiveRecovery.kt) · [GitHubExecutionLimits.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubExecutionLimits.kt) · [GitHubTaskLifecycle.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTaskLifecycle.kt)

### Issue 3622

**[Debug] chat · GATEWAY_CAPABILITY_UNAVAILABLE · CONNECT_TIMEOUT**

**Finding:** The selected LLAMA Gateway capability preflight ended in CONNECT_TIMEOUT before upstream inference. The report contains no observed Gateway recovery.

**Action completed:** Reviewed the capability-error producer, typed transport diagnostics, same-route bounded preflight, readiness negotiation and recovery hint. Preserved the selected Gateway/model identity and no-inference/no-replay guards. Documented restoring reachability and refreshing capabilities on that same connection before resuming retained work.

**Verification:** Inspected GatewayCapabilityFailureEvidenceTest.nestedConnectTimeoutRetainsItsTypedCauseWithoutConnectionDetails and localPreflightFailureRetainsItsTransportCategoryWithoutDisclosingTheEndpoint. Inspected LocalConnectionPreflightTest.cooldownIsHonoredAndTransientFailureRecoversBeforeOneInferenceDispatch and persistentFailureStopsAfterBoundedChecksWithoutInference. These existing tests were not rerun in this intake.

**Remaining limits:** Host/network reachability was not measured from the affected phone. Start/reconnect the selected Gateway, check its configured address/port and network path, then explicitly refresh capability readiness. An audit/closure does not establish restored connectivity.

**Source:** [GatewayCapabilityFailureEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityFailureEvidence.kt) · [LocalConnectionPreflight.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalConnectionPreflight.kt) · [LocalServiceHealth.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalServiceHealth.kt) · [GatewayAPIImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt) · [GitHubFailurePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePolicy.kt)

### Issue 3623

**[Debug] chat · GATEWAY_CAPABILITY_UNAVAILABLE · CONNECT_TIMEOUT**

**Finding:** The selected LLAMA Gateway capability preflight ended in CONNECT_TIMEOUT before upstream inference. The report contains no observed Gateway recovery.

**Action completed:** Reviewed the capability-error producer, typed transport diagnostics, same-route bounded preflight, readiness negotiation and recovery hint. Preserved the selected Gateway/model identity and no-inference/no-replay guards. Documented restoring reachability and refreshing capabilities on that same connection before resuming retained work.

**Verification:** Inspected GatewayCapabilityFailureEvidenceTest.nestedConnectTimeoutRetainsItsTypedCauseWithoutConnectionDetails and localPreflightFailureRetainsItsTransportCategoryWithoutDisclosingTheEndpoint. Inspected LocalConnectionPreflightTest.cooldownIsHonoredAndTransientFailureRecoversBeforeOneInferenceDispatch and persistentFailureStopsAfterBoundedChecksWithoutInference. These existing tests were not rerun in this intake.

**Remaining limits:** Host/network reachability was not measured from the affected phone. Start/reconnect the selected Gateway, check its configured address/port and network path, then explicitly refresh capability readiness. An audit/closure does not establish restored connectivity.

**Source:** [GatewayCapabilityFailureEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityFailureEvidence.kt) · [LocalConnectionPreflight.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalConnectionPreflight.kt) · [LocalServiceHealth.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalServiceHealth.kt) · [GatewayAPIImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt) · [GitHubFailurePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePolicy.kt)

### Issue 3624

**[Debug] chat · GATEWAY_CAPABILITY_UNAVAILABLE · CONNECT_TIMEOUT**

**Finding:** The selected LLAMA Gateway capability preflight ended in CONNECT_TIMEOUT before upstream inference. The report contains no observed Gateway recovery.

**Action completed:** Reviewed the capability-error producer, typed transport diagnostics, same-route bounded preflight, readiness negotiation and recovery hint. Preserved the selected Gateway/model identity and no-inference/no-replay guards. Documented restoring reachability and refreshing capabilities on that same connection before resuming retained work.

**Verification:** Inspected GatewayCapabilityFailureEvidenceTest.nestedConnectTimeoutRetainsItsTypedCauseWithoutConnectionDetails and localPreflightFailureRetainsItsTransportCategoryWithoutDisclosingTheEndpoint. Inspected LocalConnectionPreflightTest.cooldownIsHonoredAndTransientFailureRecoversBeforeOneInferenceDispatch and persistentFailureStopsAfterBoundedChecksWithoutInference. These existing tests were not rerun in this intake.

**Remaining limits:** Host/network reachability was not measured from the affected phone. Start/reconnect the selected Gateway, check its configured address/port and network path, then explicitly refresh capability readiness. An audit/closure does not establish restored connectivity.

**Source:** [GatewayCapabilityFailureEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayCapabilityFailureEvidence.kt) · [LocalConnectionPreflight.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalConnectionPreflight.kt) · [LocalServiceHealth.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/LocalServiceHealth.kt) · [GatewayAPIImpl.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt) · [GitHubFailurePolicy.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFailurePolicy.kt)

### Issue 3625

**[Debug] chat · GITHUB_TASK_INCOMPLETE · final_synthesis**

**Finding:** The full-catalog run retained 131 unverified capabilities, with conditional fixture mode, owned disposable-resource prerequisites and 14 approval-blocked operations.

**Action completed:** Reviewed fixture approval, owned-resource/cleanup and capability-stop handling. Current reporting explicitly identifies fixture-approval mode and owned fixtures instead of granting mutation authority or treating inventory traversal as qualification.

**Verification:** Current production-source review only; related complete Android/live regression suites were not executed by the focused deadline host run.

**Remaining limits:** The requested fixture policy, explicit approvals and cleanup lifecycle are still required before those mutation capabilities can be qualified.

**Source:** [GitHubIntegrationReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubIntegrationReport.kt) · [GitHubFixtureTestMode.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubFixtureTestMode.kt) · [GitHubTestChecklist.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubTestChecklist.kt)

### Issue 3626

**[Debug] tools · DISPATCH_OUTCOME_UNKNOWN · tool_execution**

**Finding:** The remote MCP service returned MCP_TOOL_ERROR after dispatch. No approved read-only contract was established, so execution outcome remains unknown and requires reconciliation.

**Action completed:** Reviewed the production dispatch fence and paired regressions for unknown writes and explicitly approved read-only retries. Retained reconciliation and blocked automatic replay; a URL argument alone cannot establish read-only execution.

**Verification:** Reviewed remoteNestedToolErrorCannotRepeatAWriteNowOrAfterRecovery and explicitlyApprovedReadsCanRetryRemoteErrorsWithoutRediscovery; not executed locally in this intake.

**Remaining limits:** The service-side outcome is unavailable; administrative closure does not assert that the remote operation failed or succeeded.

**Source:** [AgentToolResolver.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver.kt) · [ToolFailureMetadata.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolFailureMetadata.kt) · [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt)

### Issue 3627

**[Debug] tools · DISPATCH_OUTCOME_UNKNOWN · tool_execution**

**Finding:** The remote MCP service returned MCP_TOOL_ERROR after dispatch. No approved read-only contract was established, so execution outcome remains unknown and requires reconciliation.

**Action completed:** Reviewed the production dispatch fence and paired regressions for unknown writes and explicitly approved read-only retries. Retained reconciliation and blocked automatic replay; a URL argument alone cannot establish read-only execution.

**Verification:** Reviewed remoteNestedToolErrorCannotRepeatAWriteNowOrAfterRecovery and explicitlyApprovedReadsCanRetryRemoteErrorsWithoutRediscovery; not executed locally in this intake.

**Remaining limits:** The service-side outcome is unavailable; administrative closure does not assert that the remote operation failed or succeeded.

**Source:** [AgentToolResolver.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver.kt) · [ToolFailureMetadata.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolFailureMetadata.kt) · [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt)

### Issue 3628

**[Debug] tools · APP_ERROR · tool_execution**

**Finding:** The native reader requested bounded document extraction, but DOCUMENT_EXTRACTION_REQUIRED was exposed as generic APP_ERROR without a source receipt.

**Action completed:** Implemented OUTPUT_LIMIT reporting, retained the exact bounded extraction continuation, and added a receipt with the observed request/body state. Early EOF with zero bytes now records bodyReceived=false; unread coverage remains explicit.

**Verification:** Seven source-report tests passed, including all three document-handoff cases; original code reproduced five expected suite failures. Peer review confirmed actual consumed-byte binding.

**Remaining limits:** This proves continuation/receipt behavior, not extraction of the original private document or full Android parser integration.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [DocumentExtractionHandoff.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/DocumentExtractionHandoff.kt) · [IssueReportCodes.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportCodes.kt)

### Issue 3629

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** read_url reached the result-byte allowance (23084 of 24576 bytes used; AFTER_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3630

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** web_search reached the result-byte allowance (24562 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3631

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** web_search reached the result-byte allowance (24562 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3632

**[Debug] tools · TOOL_FAILURE · tool_precheck**

**Finding:** The original application-owned cause is UNSUPPORTED_TOOL_SCHEMA, confirmed against the report code identity; the generic TOOL_FAILURE obscured this local MCP contract rejection.

**Action completed:** Implemented exact public mapping to TOOL_UNAVAILABLE and added both a pure alias regression and a full diagnostic-projection regression. Unsupported input/output contracts still block execution before dispatch.

**Verification:** The new seven-case source-report suite passed; original declarations reproduce five failures. Full Android projection regression is added but was not run locally.

**Remaining limits:** No private MCP schema was provided, so its unsupported keyword cannot be repaired or qualified here; no contract validation was relaxed.

**Source:** [IssueReportCodes.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/IssueReportCodes.kt) · [AgentToolResolver.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver.kt)

### Issue 3633

**[Debug] tools · DISPATCH_OUTCOME_UNKNOWN · tool_execution**

**Finding:** The remote MCP service returned MCP_TOOL_ERROR after dispatch. No approved read-only contract was established, so execution outcome remains unknown and requires reconciliation.

**Action completed:** Reviewed the production dispatch fence and paired regressions for unknown writes and explicitly approved read-only retries. Retained reconciliation and blocked automatic replay; a URL argument alone cannot establish read-only execution.

**Verification:** Reviewed remoteNestedToolErrorCannotRepeatAWriteNowOrAfterRecovery and explicitlyApprovedReadsCanRetryRemoteErrorsWithoutRediscovery; not executed locally in this intake.

**Remaining limits:** The service-side outcome is unavailable; administrative closure does not assert that the remote operation failed or succeeded.

**Source:** [AgentToolResolver.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver.kt) · [ToolFailureMetadata.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolFailureMetadata.kt) · [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt)

### Issue 3634

**[Debug] tools · DISPATCH_OUTCOME_UNKNOWN · tool_execution**

**Finding:** The remote MCP service returned MCP_TOOL_ERROR after dispatch. No approved read-only contract was established, so execution outcome remains unknown and requires reconciliation.

**Action completed:** Reviewed the production dispatch fence and paired regressions for unknown writes and explicitly approved read-only retries. Retained reconciliation and blocked automatic replay; a URL argument alone cannot establish read-only execution.

**Verification:** Reviewed remoteNestedToolErrorCannotRepeatAWriteNowOrAfterRecovery and explicitlyApprovedReadsCanRetryRemoteErrorsWithoutRediscovery; not executed locally in this intake.

**Remaining limits:** The service-side outcome is unavailable; administrative closure does not assert that the remote operation failed or succeeded.

**Source:** [AgentToolResolver.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AgentToolResolver.kt) · [ToolFailureMetadata.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolFailureMetadata.kt) · [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt)

### Issue 3635

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** web_search reached the result-byte allowance (24552 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3636

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** web_search reached the result-byte allowance (24571 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3637

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** read_url reached the result-byte allowance (24565 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3638

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** web_search reached the result-byte allowance (24565 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3639

**[Debug] tools · SOURCE_UNAVAILABLE · retrieval**

**Finding:** The requested URL returned HTTP 404; the request was dispatched and classified as an unavailable source.

**Action completed:** Reviewed current HTTP status preservation, per-URL negative caching and independent-source continuation. No access bypass or false successful document read was introduced; documented this external unavailable source as the actioned cause.

**Verification:** Reviewed sourceHttpRejectionsRetainStatusWithoutPublishingBodyOrUrl and missingSourceCacheRetainsTypedFailureWithoutInventingAnotherRequest.

**Remaining limits:** The URL is intentionally omitted from the public report. The remote 404 cannot be repaired or its content recovered from this report.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3640

**[Debug] tools · SOURCE_UNAVAILABLE · retrieval**

**Finding:** The requested URL returned HTTP 404; the request was dispatched and classified as an unavailable source.

**Action completed:** Reviewed current HTTP status preservation, per-URL negative caching and independent-source continuation. No access bypass or false successful document read was introduced; documented this external unavailable source as the actioned cause.

**Verification:** Reviewed sourceHttpRejectionsRetainStatusWithoutPublishingBodyOrUrl and missingSourceCacheRetainsTypedFailureWithoutInventingAnotherRequest.

**Remaining limits:** The URL is intentionally omitted from the public report. The remote 404 cannot be repaired or its content recovered from this report.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3641

**[Debug] tools · SOURCE_ACCESS_BLOCKED · retrieval**

**Finding:** The requested URL returned HTTP 403 and was correctly classified as access blocked.

**Action completed:** Reviewed the HTTP access-denial path and retained its exact response/dispatch evidence. Access denial remains a source prerequisite; action recorded without attempting to bypass the restriction.

**Verification:** Existing access-denial and reader-refusal regression source reviewed; no live external request made.

**Remaining limits:** Only the remote site or a permitted connection can change access. No successful access is claimed.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3642

**[Debug] tools · SOURCE_UNAVAILABLE · retrieval**

**Finding:** The requested URL returned HTTP 404; the request was dispatched and classified as an unavailable source.

**Action completed:** Reviewed current HTTP status preservation, per-URL negative caching and independent-source continuation. No access bypass or false successful document read was introduced; documented this external unavailable source as the actioned cause.

**Verification:** Reviewed sourceHttpRejectionsRetainStatusWithoutPublishingBodyOrUrl and missingSourceCacheRetainsTypedFailureWithoutInventingAnotherRequest.

**Remaining limits:** The URL is intentionally omitted from the public report. The remote 404 cannot be repaired or its content recovered from this report.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3643

**[Debug] tools · SOURCE_UNAVAILABLE · precheck**

**Finding:** The reader suppressed a repeated unavailable URL through the negative cache; this occurrence did not dispatch another request.

**Action completed:** Reviewed source-owned cache evidence and existing regression coverage. Preserved the distinction between an earlier HTTP failure and an unsent local cached refusal, with other authorized sources unaffected.

**Verification:** Reviewed missingSourceCacheRetainsTypedFailureWithoutInventingAnotherRequest.

**Remaining limits:** The original resource remains externally unavailable; a cache hit does not establish a new HTTP observation.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3644

**[Debug] tools · SOURCE_UNAVAILABLE · retrieval**

**Finding:** The requested URL returned HTTP 404; the request was dispatched and classified as an unavailable source.

**Action completed:** Reviewed current HTTP status preservation, per-URL negative caching and independent-source continuation. No access bypass or false successful document read was introduced; documented this external unavailable source as the actioned cause.

**Verification:** Reviewed sourceHttpRejectionsRetainStatusWithoutPublishingBodyOrUrl and missingSourceCacheRetainsTypedFailureWithoutInventingAnotherRequest.

**Remaining limits:** The URL is intentionally omitted from the public report. The remote 404 cannot be repaired or its content recovered from this report.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3645

**[Debug] tools · SOURCE_UNAVAILABLE · retrieval**

**Finding:** The requested URL returned HTTP 404; the request was dispatched and classified as an unavailable source.

**Action completed:** Reviewed current HTTP status preservation, per-URL negative caching and independent-source continuation. No access bypass or false successful document read was introduced; documented this external unavailable source as the actioned cause.

**Verification:** Reviewed sourceHttpRejectionsRetainStatusWithoutPublishingBodyOrUrl and missingSourceCacheRetainsTypedFailureWithoutInventingAnotherRequest.

**Remaining limits:** The URL is intentionally omitted from the public report. The remote 404 cannot be repaired or its content recovered from this report.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3646

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** read_url reached the result-byte allowance (24435 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3647

**[Debug] chat · SOURCE_PAYMENT_REQUIRED · response_stream**

**Finding:** An OpenAI response.failed event carried insufficient_quota after an HTTP200 handshake. Generation did not complete; remote acceptance remained unknown and replay was disabled.

**Action completed:** Reviewed current stream classification, budget-specific guidance and saved-response evidence. Confirmed the application distinguishes successful HTTP handshake from failed generation, retains the quota cause and saved output, and does not authorize whole-request replay.

**Verification:** Inspected ProviderStreamFailureTest.failedResponseAndHttpRejectionUseTheSameBudgetCategory and acceptedStreamWithExhaustedCreditsRequiresConfigurationInsteadOfRetry; these stream integration tests were not rerun in this intake.

**Remaining limits:** API billing/usage correction or an explicitly selected eligible profile is still required. The report does not establish a response completion or permission to replay an uncertain accepted request. No live provider request was performed.

**Source:** [ProviderStreamFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderStreamFailure.kt) · [ProviderFailure.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderFailure.kt) · [ProviderBudgetEvidence.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/error/ProviderBudgetEvidence.kt)

### Issue 3648

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** web_search reached the result-byte allowance (24574 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3649

**[Debug] tools · SOURCE_UNAVAILABLE · unknown**

**Finding:** One selected search-engine attempt was dispatched and no engine produced a usable result; the report preserves a retryable aggregate source failure.

**Action completed:** Reviewed current isolated engine failure/timeout handling, retained sibling evidence and bounded retries. Ran source-failure classification regressions and the current adaptive search suite; documented the provider-side limitation.

**Verification:** New seven-case source-report suite and eleven-case adaptive search suite passed. Multi-engine transport integration source reviewed.

**Remaining limits:** No original query or provider endpoint is included, so live service recovery is not verified.

**Source:** [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [SearchFailureReceipt.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/SearchFailureReceipt.kt) · [SearchFailureReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/SearchFailureReport.kt)

### Issue 3650

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** read_url reached the result-byte allowance (24570 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3651

**[Debug] tools · APP_ERROR · unknown**

**Finding:** The native cause was PROVIDER_COOLDOWN and no request was dispatched. The old report collapsed this deliberate temporary pause to APP_ERROR.

**Action completed:** Implemented a same-call, native-aggregate receipt projection to SOURCE_UNAVAILABLE, with zero dispatched attempts and RETRY_AFTER_BACKOFF. Foreign calls, tool names and contradictory counts cannot acquire the cooldown explanation.

**Verification:** All seven focused source-report tests passed; original declarations reproduced five suite failures. Full diagnostic integration regression added for hosted execution.

**Remaining limits:** The cooldown remains enforced. External provider authentication, quota or availability may still need correction; no live successful search is claimed.

**Source:** [SearchFailureReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/SearchFailureReport.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3652

**[Debug] tools · APP_ERROR · unknown**

**Finding:** The native cause was PROVIDER_COOLDOWN and no request was dispatched. The old report collapsed this deliberate temporary pause to APP_ERROR.

**Action completed:** Implemented a same-call, native-aggregate receipt projection to SOURCE_UNAVAILABLE, with zero dispatched attempts and RETRY_AFTER_BACKOFF. Foreign calls, tool names and contradictory counts cannot acquire the cooldown explanation.

**Verification:** All seven focused source-report tests passed; original declarations reproduced five suite failures. Full diagnostic integration regression added for hosted execution.

**Remaining limits:** The cooldown remains enforced. External provider authentication, quota or availability may still need correction; no live successful search is claimed.

**Source:** [SearchFailureReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/SearchFailureReport.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3653

**[Debug] tools · APP_ERROR · unknown**

**Finding:** The native cause was PROVIDER_COOLDOWN and no request was dispatched. The old report collapsed this deliberate temporary pause to APP_ERROR.

**Action completed:** Implemented a same-call, native-aggregate receipt projection to SOURCE_UNAVAILABLE, with zero dispatched attempts and RETRY_AFTER_BACKOFF. Foreign calls, tool names and contradictory counts cannot acquire the cooldown explanation.

**Verification:** All seven focused source-report tests passed; original declarations reproduced five suite failures. Full diagnostic integration regression added for hosted execution.

**Remaining limits:** The cooldown remains enforced. External provider authentication, quota or availability may still need correction; no live successful search is claimed.

**Source:** [SearchFailureReport.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/SearchFailureReport.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3654

**[Debug] tools · SOURCE_UNAVAILABLE · retrieval**

**Finding:** The requested URL returned HTTP 404; the request was dispatched and classified as an unavailable source.

**Action completed:** Reviewed current HTTP status preservation, per-URL negative caching and independent-source continuation. No access bypass or false successful document read was introduced; documented this external unavailable source as the actioned cause.

**Verification:** Reviewed sourceHttpRejectionsRetainStatusWithoutPublishingBodyOrUrl and missingSourceCacheRetainsTypedFailureWithoutInventingAnotherRequest.

**Remaining limits:** The URL is intentionally omitted from the public report. The remote 404 cannot be repaired or its content recovered from this report.

**Source:** [ReadUrlTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/ReadUrlTool.kt) · [ToolReportDiagnostics.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/ToolReportDiagnostics.kt)

### Issue 3655

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** read_url reached the result-byte allowance (24571 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

### Issue 3656

**[Debug] tools · TOOL_BUDGET_EXHAUSTED · RESULT_BYTES**

**Finding:** read_url reached the result-byte allowance (24571 of 24576 bytes used; BEFORE_DISPATCH); the configured allowance was 24 KiB.

**Action completed:** Reviewed current minimum-useful-source preflight, shared result accounting and adaptive search budgets; executed all eleven current adaptive search tests. The app now blocks low-byte source requests before dispatch and preserves retained evidence instead of increasing the spent allowance.

**Verification:** AdaptiveWebSearch 11/11 passed against complete source closure. Current preflight/snapshot budget regressions in the other two classes reviewed, not executed locally.

**Remaining limits:** The configured byte ceiling remains enforced. Full Android/research integration and the original exhausted run were not replayed; no claim that arbitrary research fits 24 KiB.

**Source:** [ToolExecutionBudget.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolExecutionBudget.kt) · [MultiEngineSearchTool.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/MultiEngineSearchTool.kt) · [AdaptiveWebSearch.kt](../../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/AdaptiveWebSearch.kt)

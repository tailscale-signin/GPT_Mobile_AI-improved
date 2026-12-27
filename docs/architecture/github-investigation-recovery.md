# GitHub investigation and recovery

## Why a successful read can leave a task incomplete

The partial Android build 155 export stopped at 59% under memory pressure. It retained six runs, 156 tool receipts and 101 model invocation records. One run completed, two returned partial results and three were blocked. Four tool receipts failed. The eight report correlations map to seven distinct issues. The remaining failures involve planning, delivery and provider state, so a tool success rate alone would be misleading. The export also reported 220 dropped log events. These observations describe the retained sample only.

| Retained run | Tool receipts | What to verify |
| --- | ---: | --- |
| Read-only integration check | 11 | Two named files had been processed, yet only five of ten capabilities were qualified. Release independent reads as soon as their real prerequisites hold. |
| Branch review | 47 | A full revision passed as a ref and the same revision passed as a commit must share a comparison. A delivered page suffix must survive a smaller rendering budget. |
| CI investigation | 24 | A CI reference to generated output is a lead. Resolve the exact source path before requesting a read. |
| Status check | 7 | Preserve the successful path. A completed check needs no extra discovery. |
| Implementation | 14 | Earlier tool activity prevented a safe restart after a DNS failure. Surface the reason for manual review. |
| Deep analysis | 53 | The last two requests reached output limits. Preserve the draft and tool receipts across the change of reader. |

## Decision order

Each decision uses the existing task binding, selected connection, revision and receipt journal. A new model or a higher retry limit is unnecessary. The same decisions apply during resumed work.

1. **Check authority and outstanding operations.** A changed account, an expired task or an uncertain mutation blocks further automatic work. Inspect the original operation before considering any new write.
2. **Choose the next unfinished requirement.** Freeze the read-only sample before execution. An optional catalog entry cannot become a prerequisite or redirect the accepted revision. An explicit PR request must first resolve that PR.
3. **Separate the different kinds of progress.** Named path coverage, directory discovery, file pagination, source delivery and tests each require their own evidence. A partial directory walk yields a lower bound. A complete sample still leaves whole-repository coverage open.
4. **Prefer verified local evidence.** A terminal page can answer a smaller recovery request only for its issued recipe, matching tool, view, start offset, source and prior delivery proof. Return a reference to the original call. An explicit reread, projection gap, mismatched digest or different source must go through normal validation.
5. **Choose a recovery action from the recorded cause.** A pre-dispatch DNS failure uses the host cooldown. An interrupted stream may permit a new generation from saved work. A provider wait remains a separate scheduling decision. An exhausted output budget can produce a partial answer without changing the task's acceptance criteria.
6. **Verify before reporting.** A selector, a local schema, a shared page and a partial comparison grant no new remote execution credit. Keep failed and unverified criteria visible.

## Effort and recovery

The Android request creates one GitHubIntelligencePlan. It classifies the task once and records both the selected slider setting and the effective reasoning effort. With no selection the saved GitHub level remains in force. The request leaves tool grants, the account, and the profile's limits unchanged.

| Slider | Simple lookup | Investigation or engineering |
| --- | --- | --- |
| Instant, Fast | Instant | Intelligent |
| High (BALANCED) | Intelligent | Intelligent |
| Extra High (DEEP) | Intelligent | Deep Engineering |
| PRO, Ultra | Intelligent | Maximum Intelligence |

GitHubIntelligencePlanTest checks each row against all four saved levels. GitHubExecutionStageTest checks the visible answer reserve and the review path. Execution and text-only readers share the original draft and continuation allowance. When a separate review is required, a revised answer needs its own verdict. A saved-page reference also requires a unique call and result in retained history. Conflicting scopes, sources or range coordinates block reuse.

## Issue trace

| Report | Change on the Android path | Regression coverage |
| --- | --- | --- |
| [#4297](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4297) Incomplete integration | GitHubInspectionPlan, GitHubTestChecklist and GitHubSelfTestReads bind checks and runs to the selected revision. GitHubRepositorySession finishes the named sample independently and exposes targeted reads. PhoneRepositoryGraph keeps repository coverage separate. | GitHubInspectionPlanTest, GitHubReadOnlyAcceptanceTest, PhoneRepositoryGraphSessionTest, GitHubSelfTestGraphTest |
| [#4298](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4298) Incomplete pagination | GitHubComparisonPage normalizes full revision selectors. GitHubAdaptiveReview resumes verified directory progress without bulk patches. GitHubPaginationBoundary rejects conflicting pins and protects stored pages from partial results. | GitHubComparisonRecoveryTest, GitHubPinnedTreeComparisonTest |
| [#4299](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4299) DNS | ProviderContinuationConnectivity and ProviderLimitDecision use the host recovery interval. ProviderWaitReview distinguishes earlier tool activity, unknown outcomes and uncertain scheduling. After settled reads, the runner can resume once from a locally refused DNS precheck without replaying the read. | GitHubLogicalContinuationRunnerTest, ProviderContinuationConnectivityTest, ProviderLimitDecisionTest, GitHubFailurePresentationTest |
| [#4300](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4300) Read precheck | GitHubReviewSourceHints matches complete filename extensions and filters bare CI artifact references. GitHubResultViews preserves corrective actions. IssueReportCodes classifies incomplete trees as missing evidence. The precise rejected paths were unavailable in the report. | GitHubExactSourceLocationsTest, GitHubResultViewsStressTest, ToolPrecheckIssueReportTest |
| [#4301](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4301) Stream interruption | GitHubTaskRecovery shares continuation rules with the output checkpoint owner. Preserve explicit vetoes. A response that already started cannot be treated as a rejected HTTP request. | GitHubExecutionRecoveryTest, GitHubFailurePresentationTest |
| [#4302](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4302) Tool selection | ProgressiveToolCatalog admits a batch only for exact authorized local saved-query schemas on one connection. Each selection retires separately. Querying a saved page spends a call, respects the cleanup reserve and requires its own issued cursor. It does not spend a new source acquisition slot or advance pagination. | GitHubSavedQuerySelectionTest, ToolCatalogSelectorRecoveryTest |
| [#4303](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/issues/4303) Output limit | ChatRepositoryImpl routes execution replans through GitHubOutputContinuationSession. The original owner retains the draft, handoff journal and spent allowance. GitHubDeliveredPage prevents redundant recovery of an already delivered terminal suffix. | GitHubExecutionRecoveryTest, GitHubSavedPageResizeTest, GitHubFailurePresentationTest |

## Reproduction and acceptance

Run `bash scripts/validate-local.sh fast` for repository checks. On a configured Android build host, run the following targeted tests.

```sh
bash gradlew :app:testDebugUnitTest \
  --tests '*GitHub*' --tests '*PhoneRepositoryGraphSessionTest' \
  --tests '*ProviderContinuationConnectivityTest' --tests '*ProviderLimitDecisionTest' \
  --tests '*ToolCatalogSelectorRecoveryTest' --tests '*ToolPrecheckIssueReportTest' --tests '*ToolReportIncidentProjectionTest'
```

For device qualification, repeat the read-only preset on a pinned revision with a truncated tree and two known Kotlin files. Expect one completed named selection, a targeted range read and no repeated terminal cursor. Repeat with a missing file and require incomplete coverage. Interrupt a multi-directory comparison and verify that the same revision resumes, then change the head and verify that its old progress is rejected. Exercise the DNS cooldown, an interrupted accepted stream, a refused wait after earlier tool activity and an output limit after a reader change. Verify the terminal result, continuation count and remote operation receipts across process restart.

A live service can still lose connectivity or impose an output ceiling. Host fixtures cannot establish device behavior, provider availability or exhaustive repository coverage.

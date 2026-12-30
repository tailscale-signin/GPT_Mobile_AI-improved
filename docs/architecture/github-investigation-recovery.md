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

## Branch review and CI diagnosis of 2026-12-29

One exported run compared `5143bb5d..654d0de2` and diagnosed run 52573113773. The model worked 15 of 276 seconds before Android ended the process. Each row gives the observed cause and the rule that replaced it.

| Observation | Rule | Regression coverage |
| --- | --- | --- |
| A 1.9 MB read waited for a flat 32 MB of free heap. 31.8 MB was free, so the run restarted six times. | JavaHeapWorkGate reserves 16 MB plus the estimate. Work without an estimate keeps the flat share. | JavaHeapWorkGateTest |
| 23 search calls read 94 of 15,165 files in path order. The first match was near position 1,478. | GitHubSearchOrder puts files named by GitHub code search first, then app source, tests and documents, generated files last. A hint only changes the order. Every match is still read in the pinned revision, and a hint never counts as coverage. Automatic paging ends when the remaining allowance cannot finish the search. | GitHubSearchOrderTest, GitHubSearchFrontierTest |
| The comparison was refused at an estimated 8.1 MB. The real diff was 139 KB, because the estimate adds whole file sizes. Reads then covered only the first 48 lines of each file. | A request for changed line ranges is not refused by the estimate. The response limit still applies, and a failure is named in `locations_unavailable_reason`. Full patches keep the estimate. | GitHubPinnedTreeComparisonTest |
| The CI summary named only the job that failed. Two jobs before it had been stopped, one without ever getting a machine. | GitHubStoppedJobs records cancelled, timed-out and never-started jobs of the same run, attempt and revision. The reason stays open unless it was observed. | GitHubStoppedJobsTest |
| The answer check rejected eight valid claims because the corrected index table was wrong in every row. | After the one correction, GitHubClaimBatches keeps every valid claim and drops only unusable records. No claim is accepted without its evidence. | GitHubClaimRepairTest |
| 18% of a saved CI log page was log text. | GitHubSavedFragments joins consecutive whole lines into one record. `records` restores the exact originals for evidence. | GitHubSavedFragmentPagingTest |

## Five GitHub runs of 2026-12-30

One exported session of build 156 (`4721ed87`) holds a branch review, a CI diagnosis, a status report, a request to fix all issues on the latest PR branch and one Continue. All ran at PRO with a window of 461,000 tokens, and no prompt used more than 76,000. Only the status report finished. Each row gives the observed cause and the rule that replaced it.

| Observation | Rule | Regression coverage |
| --- | --- | --- |
| The review ended after 108 of 1,200 seconds with 113 of 129 changed line ranges unread. An interim summary was taken for the finished review. | While changed source is unread, GitHubReviewWave issues the next planned reads and keeps the reply as an unverified note. The number of automatic waves depends on the effort, and four minutes stay free for the written review. | GitHubReviewWaveTest, GitHubReviewWaveSessionTest |
| Each result was cut to 8 KB for the model, even at PRO. | ReplayAllowance.githubFirstPageBytes allows up to 32 KB for the first look at a GitHub result when the window is wide enough. Later pages and their cursors keep the 8 KB limit. | GitHubFirstPageAllowanceTest |
| "Report remaining uncertainty" could not pass, because naming a gap counted as missing evidence. | GitHubRequestCompletion accepts named gaps beside at least one verified observation when the requirement asks for them. Source that the app can still read is unfinished work and not a gap. | GitHubRequestCompletionTest |
| Two complete CI diagnoses were discarded. The app had read the evidence before it asked the model, so the first reply looked like a plan. | GitHubFinishedAnswer treats a reply over successful reads of the same run as an answer. It is checked and shown, marked as unverified. | GitHubFinishedAnswerTest |
| A correct value with a wrong CI label blocked its requirement. | GitHubEvidencePolicy counts it as a plain fact. It proves nothing about CI. | GitHubEvidencePolicyTest |
| A search for an error code read 113 of 15,186 files and found nothing. GitHub returns no hits for a fork unless the query says `fork:true`, and README files were read first. | GitHubSearchOrder asks for forks, takes up to 100 hints and reads files whose name shares a word with the query first. | GitHubSearchOrderTest |
| Three model rounds read API addresses before they reached the text of an issue. | GitHubIssueRecord puts the report first and drops fields that only address the API. | GitHubIssueRecordTest |
| The request named the latest PR branch and the app had resolved it, but the model still asked which branch to use. | The issue queue says why the target was chosen. GitHubSettledTargetTool answers that one question from the accepted target. It never approves a write, and every other choice still goes to the person. | GitHubSettledTargetToolTest |
| Continue started a run that stopped at the same question, and the reply did not show the question. | GitHubPendingChoice shows the question with its options. A typed number, label or PR number answers it. Continue uses the recommended option and never picks one that was not recommended. | GitHubPendingChoiceTest |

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

## Bulk issue repair and evidence quality

A captured 13-issue run made 19 primary model calls, four claim-extraction calls and 19 tool calls. Six were discovery calls and three failed. It had a complete list but no full issue-context receipts and passed one of 15 criteria. Some source readers were already available. Both schema admission and the decision to read actual reports matter. A high token allowance alone cannot fix a missing prerequisite.

### What happens before the first engineering draft

1. The runner checks workspace authority, task state, time and call limits. A positive latest-PR placement directive requests the live open-PR inventory and exact PR head. Code reads and writes use that task binding. The saved workspace stays unchanged. An ambiguous, unavailable or incompatible branch stops dependent writes.
2. A complete live inventory freezes membership. The list contains compact rows and validated read arguments, with additional detail on demand. A list or search hit never counts as reading an issue body. Native batches issue independent, individually charged context calls. The same approval, cancellation and rate limits apply to every call.
3. The six effort settings target 1, 2, 3, 4, 6 and 8 independent reads per batch. Available context, source capacity, outstanding proof and cleanup obligations can reduce the batch. With enough room, Pro needs three batches for 13 reports and Ultra needs two. The runner can split these further. A bulk request does not authorize parallel writes.
4. The model receives a short issue checklist alongside retained tool observations. It focuses on the next issue and links its diagnosis, source, change, revision checks and any authorized closure to separate evidence. A failed report stays recoverable while other reports advance. A terminal claim requires verified proof even after restart.
5. A read-only attempt with a frozen nonempty intake can publish a bounded negative status and next read without a second model pass. Positive claims, unresolved writes, approval requests and tests still use the verification ledger. Mutable facts can be refreshed together before publishing. An old receipt never becomes current just because it was reused.

### Routing and credentials

Select the engineering profile in the GitHub workspace. Use a configured, permitted high-capability model for diagnosis and patching. A separate remote helper for reporting requires both team consent and reporting consent. Profile streaming, provider fallback and the same-model GitHub fallback control are separate choices. Keep provider restrictions and privacy controls in place. Large working windows require matching route information and remain bounded by the effective settings. Do not infer a host limit from the marketing name of a model.

Use a fine-grained token scoped to the selected repository with only the necessary read and write permissions. Replace the credential through Manage connections, verify access, then revoke the superseded token. Classic credentials require exact write approval. A detected administrative or deletion scope blocks native writes. A missing scope header supplies no proof of narrow permissions.

### How to compare runs

Run `python3 scripts/validation/github_issue_metrics.py capture1.zip capture2.zip` locally against complete, single-run diagnostic exports. Output contains counts only. A missing cache count stays unknown. The cache ratio uses the sum of reported cached tokens divided by the sum of measured primary input tokens, and requires coverage of every primary call. A complete receipt proves that the app obtained a body. Verify actual model delivery separately in the request trace. The delivered summary can omit criteria beyond its 64-row limit.

Use the same controlled repository, starting revision and policy on both sides of each comparison. Use disposable copies for mutation trials. Test at least the following cases before tuning defaults.

| Scenario | Required observation |
| --- | --- |
| Thirteen ordinary open reports | Every body acquired once, no orphan tool results |
| Empty intake | Verified zero without a patch |
| Multiple inventory pages | Freeze only a complete consistent traversal |
| Duplicate issue titles | Separate issue numbers and state |
| Large issue body | Visible truncation, original available for continuation |
| Narrow model window | Required reads retained within capacity |
| Three local argument errors | Independent safe read or explicit bounded stop |
| Changed PR head | Refresh or reject stale selectors before editing |
| Incomplete tree with known path | Try the matching pinned path |
| Incomplete tree without known path | Explain coverage limits |
| Expired mutable state | Refresh only required facts |
| Pending write or lost response | Reconcile before another mutation |
| Process restart | Recover cohort and verified phases |
| Overprivileged credential | Stop automatic writes |
| Provider missing cache details | Unknown cache ratio |

For a comparable 13-report workload, aim for acquisition by round four, at most one discovery call, under five percent failed calls and over seventy percent cached primary input when reported. These are experiment targets. Rank successful work by independently verified patches and tests. Track closure, cost and elapsed time separately.

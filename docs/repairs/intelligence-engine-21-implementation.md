# Intelligence Engine 21 implementation and verification

[Design and incident reconstruction](../architecture/intelligence-engine-21.md) · [Draft PR 2651](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/pull/2651)

This change builds on the first repairs in `397270c83`. It retains the existing tool, profile, GitHub, research and Gateway execution owners. Use the source and tests below to evaluate each behaviour. The branch remains a development build.

## Execution and recovery

| Boundary | Runtime behaviour | Primary regression coverage |
|---|---|---|
| Task admission | ChatRepositoryImpl records the owner, objective, digests of the profile, route and policy, plus actual allowances. A rejected protected write stops the tool loop. Temporary and private turns skip persistent policy storage. | IntelligenceObjectivesTest, RequestPlanningAdmissionEvidenceTest |
| Ready work | IntelligenceObjectives rejects cycles and missing prerequisites. IntelligentToolBatch ranks ready reads within existing barriers. Restored, failed and unresolved operations cannot satisfy missing proof. | IntelligentToolBatchTest, IntelligenceObjectivesTest |
| Interrupted dispatch | AgentRunner and ToolBatchCheckpoint bind the operation, scope, objective, tool contract and accepted effect before dispatch. A matching interrupted read can resume. A changed binding or an uncertain write requires reconciliation. A queued question remains a user interaction. | ToolRecoveryOwnershipTest, IntelligentToolBatchTest |
| Shared acquisition | SharedTurnReads and SharedGitHubRead admit equivalent in-flight reads after checking scope, arguments, route and permissions. The follower rechecks access and receives the original observation identity and time. Forced verification, private turns and writes remain separate. | SharedGitHubReadTest, SharedToolCallBrokerTest, GitHubOperationToolTest |
| Context | ContextBudgetService and ModelOutputPreparation measure admitted content with output and safety reserves. The repository tries a smaller evidence packet when required. AgentRunner permits one smaller local preparation on evidence that the failed request was unsent. | AdaptiveAdmissionTest, AgentCapacityReplanTest, UnsentCapacityReplanTest, PreparedContextBudgetTest |
| Research and answers | Research owners choose pages before optional crawl enrichment. Enforce source age and access, reuse eligible reads, rotate after transient errors and withhold preview-only evidence. A proposed correction that introduces a URL absent from its packet and request is rejected. The presence of a link alone cannot verify a claim. | SearchCrawlStageTest, AndroidResearchWorkflowTest, LocalResearchWorkflowTest, IntelligenceWorkflowSessionTest |
| Delivery | IntelligenceTurnLedger adds bounded observations to the fenced answer receipt. It reports visible answer timing separately from tool success, restoration and uncertainty. The UI separates setup, waits, safe retry and retained answers. Voice rechecks ownership after suspension. | AnswerDeliveryReceiptTest, ResponseStatusPolicyTest, GitHubApiDeliveryTest, IssueReportGroupingBoundaryTest, VoiceReplyOwnershipTest |
| Gateway | The engineering owner validates the submitted digest, accepted route, identity, latest checkpoint and lease before proceeding. Pending effects and uncertain inference require inspection. The ordinary queue rechecks the submitted request through dispatch. | test_gateway_intelligence_engine21.py, test_gateway_conversations.py, test_gateway_post_merge_recovery.py |

## GitHub cases

| Case family | Decision and test |
|---|---|
| #4032–4035, #4050, #4056–4057, #4063–4064 | Pin the requested pair, resume progressing directory walks and invalidate refreshed page suffixes. Reject conflicting pagination and stale review metadata. Identical duplicate checks count once in partial observations and prevent continuation or completion. Conflicting rows suppress outcome totals. See GitHubPinnedRevisionReplayTest, GitHubArchivedExecutionReplayTest and GitHubStatusPlanningBudgetTest. |
| #4036–4039, #4051, #4054–4055, #4058 | Preserve prerequisites, dispatch certainty and budget failures separately. Check job attempt, target revision, operation identity and post-action evidence. See GitHubWorkflowExecutionEvidenceTest, GitHubExecutionLedgerTest and ToolRecoveryOwnershipTest. |
| #4037, #4059, #4062 | Bind requirements to matching observations and keep unrelated criteria unresolved. See GitHubRequestCompletionTest, GitHubCriterionAcceptanceRegressionTest and GitHubSubordinateAcceptanceTest. |
| #4065 | A timeout during claim extraction can occur with tool capacity remaining. Persist validated batches before counting them as durable. Recheck an interrupted local save against the same draft and receipt generation. Preserve a completed batch of explicit gaps only on the same pending plan. A gap cannot certify a criterion or authorize a provider retry. See GitHubVerifiedSessionTest. |
| #4031, #4040–4049, #4052–4053, #4060–4061, #4066–4068 | Keep provider failures, read deadlines, missing executors, context limits and exhausted calls distinguishable. A prior timeout does not establish that a later tool failure had the same cause or URL. See the context, research and delivery suites above and ResearchHandoffDecisionTest. |

The initial design covered 34 issues and 68 incidents. The four subsequent cases added six reports across three runs. These are regression inputs. Reproducing a signal in a fixture cannot establish resolution on the reporting device.

## Interpreting the regression tests

The session tests cover the previous timeout and a second interruption between validating a batch and storing its manifest. They also check a stalled local retry, changed checkpoint and owner cancellation. The unfinished extraction tests separate a single tool-free recovery with observed acceptance from a stream carrying an unexpected operation. The latter permits no second provider attempt. A completed malformed answer has one schema repair.

The context fixtures now test whole paragraphs with a bounded UTF-8 request, a single oversize paragraph that must be omitted, and a reduced limit on the second admission. The graph discovery test holds the schema out of the next request twice and checks that the exact status lookup can be attempted once after name discovery. Neither lookup authorizes indexing.

## Deployment controls

- Shadow scheduling is the default. Set `-Pengine21Scheduling=true` to activate candidate read ordering in a test build. The shadow comparison sends no additional requests. Disable it by omitting the property.
- Use the existing `sharedReadOnlyToolCalls` preference to disable eligible sharing and `-PgithubAdaptiveReview=false` to disable adaptive review separately. Keep the selected model and existing effort and provider policies.
- The Android additions use optional fields in existing records. An older completed record remains inspectable. Missing admission proof prevents automatic replay of interrupted operations. Gateway retains its existing protected store and legacy route checks. Rollback must preserve queues, pending operation IDs and protected checkpoints.
- Run `bash scripts/validate-local.sh fast` and the affected Android and Gateway suites. Run `python3 -B -m unittest scripts.validation.test_engine21_trials` for the trial validator. Its input contract and a fixture are in the validation module and test.

## Qualification still required

Run the controlled repository and Windows tests with a disposable target, including a lost mutation response and a concurrent head change. On Android, test upgrade and process death, accessibility announcements, interruption, voice ownership and multi-profile cancellation. Verify actual provider routes, source permissions and latency with at least 30 matched pairs per scenario. Submit redacted observations to `python3 -m scripts.validation.engine21_trials trials.json`. Missing data, safety violations and p95 regressions above 10% block expansion. A successful consistency check still requires independent provenance review. No synthetic result authorizes rollout, issue closure, merge or publication.

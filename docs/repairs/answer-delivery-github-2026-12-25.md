# Build 153 answer delivery and GitHub recovery

The integration branch starts at 34721bbf5ad0696cd98ddfd8129f1a25b124c6ea on #4251. Its CI changes stay in the parent PR. This work targets the seven open reports #4254 through #4260. Only synthetic examples belong in source control.

| Scope and owner | Regression criteria |
| --- | --- |
| 1–3, 11 • AnswerDataset, AdaptiveAnswerLayout, AnswerValidationSession | Share timeline rules, preserve facts locally, revise only a verified visual and retain usable prose. Keep required output and malformed data unresolved. |
| 4–7, 12 • ChatRepositoryImpl, IntelligenceEffort, RequestConstraints, ResponseContinuationPlan | Bound short Instant work by calls, time and output. Carry effort through recovery, account for reasoning and limit repeated context. Preserve user limits and long-form scope. |
| 8–10 • ContinuationTextProgress, OutputLimitRecoverySession | Reconcile prose before persistence. Preserve true split words, dates and structured text. Track offsets and verify durable replay. |
| 13 • Chat presentation | Separate window and viewport evidence from measured draw events. |
| 14–16 • GitHubAcceptanceReportDiagnostics and diagnostic capture | Separate observed and qualified outcomes. Retain both transport and model observations and bounded content-free terminal facts under pressure. |
| #4254–#4257, #4259 • GitHub repository reads, checklist, acceptance work | Recover bounded reads and overlapping pages. Never turn incomplete coverage into a pass or replay writes. |
| #4258, #4260 • Answer review, provider and search | Retain failure reasons and useful answers, keep parser and evidence checks strict. |

## Research

- [Output and reasoning tokens](https://platform.openai.com/docs/guides/reasoning) share the generation budget.
- [Git trees](https://docs.github.com/en/rest/git/trees#get-a-tree) can require nonrecursive subtree reads.
- [Pagination](https://docs.github.com/en/rest/using-the-rest-api/using-pagination-in-the-rest-api) and [workflow runs](https://docs.github.com/en/rest/actions/workflow-runs#list-workflow-runs-for-a-repository) require stable filters and complete page coverage.
- [Compose lazy list state](https://developer.android.com/develop/ui/compose/lists#reacting-to-scroll-position) distinguishes composition from viewport visibility.

Run focused JVM tests and the repository fast gate. Device rendering, live providers and restarts need separate observations.

## Implementation and test map

Kotlin owners are under `app/src/main/kotlin/dev/chungjungsoo/gptmobile`. Each test class is under the matching `app/src/test/kotlin` package unless specified. No diagnostics archive, credentials or provider text is needed for these tests.

| Item | Change | Regression tests |
| --- | --- | --- |
| 1 | `data/model/TimelinePanels`, `AnswerDataset` and `AdaptiveAnswerLayout` share panel bounds and a short-answer target. | TimelinePanelsTest, AdaptiveAnswerLayoutTest |
| 2 | Validate each balanced panel, keep dates, events and source links in order, and allow only an unambiguous closing bracket repair. | TimelinePanelsTest, AnswerDatasetProjectionTest |
| 3 | `data/agent/AnswerBlockRepair` sends a single defective fence to the correction writer and validates the spliced answer. `IntelligenceWorkflowSession` checks requested visuals. | AnswerValidationSessionTest, AnswerVisualCompletionTest |
| 4 | `IntelligenceEffort` allows reasoning headroom on short Instant requests within existing limits. | IntelligenceEffortTest |
| 5 | `InstantAnswerBudget` admits one automatic recovery on eligible tool-free turns, before 30 seconds and within 2,048 output tokens. This checks eligibility before dispatch. | IntelligenceEffortTest, OutputLimitRecoverySessionTest |
| 6 | `data/agent/provider/RequestConstraints` preserves the selected effort and explicit reasoning restrictions for continuations and corrections. | IntelligenceEffortTest |
| 7 | `data/repository/ChatRepositoryImpl` uses the turn's reported reasoning and remaining allowance to size recovery. | IntelligenceEffortTest, OutputLimitRecoverySessionTest |
| 8 | `ContinuationBoundary` and `ContinuationTextProgress` match repeated prose and protect structured text. | ContinuationTextProgressTest |
| 9 | `ResponseContinuationPlan` and `OutputLimitRecoverySession` request suffixes and align incoming text with the retained list item or heading. | ResponseContinuationPlanTest, ContinuationTextProgressTest |
| 10 | `AnswerSegmentChain` checks complete text coverage. Persist the accepted text and log the join offset and useful bytes. | AnswerSegmentChainTest, OutputLimitRecoverySessionTest |
| 11 | `AnswerValidationSession` retains the prior draft if a correction fails, skips optional broken visuals only with usable retained prose, and requires requested formats. | AnswerValidationSessionTest, TimelinePanelsTest |
| 12 | `ChatRepositoryImpl` skips a redundant standalone repeated answer for that request, preserves attachment context and limits draft replay. | ResponseContinuationPlanTest |
| 13 | `presentation/ui/chat/ChatScreen`, `ChatMarkdown` and `AnswerDrawCallback` distinguish selected, visible, drawn and submitted frames. | AnswerViewportTest |
| 14 | `data/github/GitHubAcceptanceReportDiagnostics` separates observed, formally verified, downgraded, missing and omitted counts. `authentication/incident_report_contract.py` accepts the new counters. | GitHubAcceptanceReportDiagnosticsTest, authentication/test_failure_details.py |
| 15 | `data/network/ReadinessHttpTrace` and `data/accounting/InvocationRoundAccounting` correlate transport and provider facts per physical attempt. | ReadinessHttpTraceTest, ToolReportIncidentProjectionTest |
| 16 | `data/diagnostics/DiagnosticEventEnvelope` and `BoundedDiagnosticLogStore` preserve bounded typed metadata during log pressure. | ToolReportIncidentProjectionTest |
| #4254–#4256 | `GitHubRepositorySession` recovers oversized commit and tree reads, keeps partial inventories explicit and pins workflow discovery. `GitHubBoundedResponse` distinguishes header and stream limits. | GitHubPersistentEvidenceTest, GitHubContinuityUpgradeTest |
| #4257 | `GitHubTestChecklist` can request one live, filter-preserving traversal for an overlapping terminal page that fits in a single read. The original gap remains unresolved until verified. | GitHubPaginationBoundaryTest |
| #4258–#4260 | `GitHubSelfTestReads` uses a same-revision observed path for ranges and both search aliases. `GitHubAcceptanceWork` preserves unmapped evidence gaps. Provider limits stay separate from GitHub byte limits. | GitHubSelfTestReadsTest, GitHubAcceptanceWorkTest, ToolReportIncidentProjectionTest |
| Related #4249 | Integrated the source-handle distinction, fenced search parsing and evidence-gap handling with their tests from the parallel repair branch. | GitHubReplayRecoveryTest, WebSearchResultsTest, GitHubAcceptanceWorkTest |

## Observations

- Local JVM replay passed 28 test cases across five classes. Replaying the six private responses preserved all 76 ordered timeline events in eight panels. Fourteen joins were stable across seven packet sizes. Ten changed and four retained their original splits.
- The authentication suite passed 327 tests. Room schema comparison passed.
- The host validation suite passed with 1,777 tests passing and 10 skipped after retrieving the pinned historical Git objects. Changed Kotlin files passed ktlint. Android production and unit compilation are tracked separately.
- No device frame timings, process-kill exercise, live model performance comparison or fresh full GitHub acceptance run is claimed. The reported 43/51 is a historical observation. This branch does not change any qualification to passed without evidence.

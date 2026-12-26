# GitHub review and answer recovery

## Scope

Work on `tailscale-signin/GPT_Mobile_AI-improved` started at PR #4272, branch
`release/nexus-android-154-gateway-18.1.7`, parent
`3ef6571830ac98ff3b6ca9f4867b230b6955e548`. The PR base was `main` at
`34ffcb7d1addc62e9cfc5e47409e73d88948c000`. All behavior changes are in the Android
GitHub task, provider and diagnostic paths. Release versions, signing, CI gates,
Gateway services and permission prompts are unchanged.

## Observed failure

The build 153 capture retained 54 successful GitHub results, including 23 cached
results. The interaction measurement classified 14 of 31 dispatched reads as
duplicates after normalization. This count alone cannot establish which calls
were unnecessary. The writer stopped during final synthesis after using both length
continuations. The app retained a private 37,829-character draft and delivered
a partial report with 16 verified claims. One acceptance criterion passed, one
was blocked and one remained untested. The capture was incomplete, so these
counts describe the retained run only.

The historical comparison covered the installed build through the then-current
PR #4270 head. It listed 73 changed files and recorded source observations for
17. The other 56 had no source observation. All 137 planned ranges were header
fallbacks. The model had attempted 32. The metadata and repeated headers could
not establish what changed in the implementation or prove a whole-PR review.

## Requirements and checks

| Requirement | Production behavior | Regression coverage |
| --- | --- | --- |
| Prioritize evidence | `GitHubReviewSourceQueue` and `GitHubReviewInventory` rank incident files, use exact locations at the observed revision and stop feeding read offsets back into the planner. Explicit files, saved cursors, located changes and exhaustive requests remain eligible. | `GitHubReviewSourceHintsTest` and `GitHubReviewContinuationTest` cover a 73-file example with 8 attempted and 129 deferred header ranges. Deferred ranges stay unverified. |
| Preserve comparison scope | `GitHubEngineeringMemoryPolicy` keeps the installed, base and head revisions plus observed coverage when the prompt shrinks. | `GitHubReviewContinuationTest` checks the smallest retained brief and incomplete source coverage. |
| Finish the answer within limits | `ChatRepositoryImpl` and `GitHubSynthesisPlan` distinguish length requests from tool and transport recovery. The last length request prioritizes missing requirements and closing the draft. Structured responses and explicit length goals get separate instructions. | `GitHubSynthesisPlanTest` and `GitHubOutputContinuationSessionTest` exercise counters, planning rejection, structured output and checkpoint restore. |
| Avoid replay | `GitHubOutputContinuationSession` saves exhaustion in one write. A new attempt may use a larger effective output window only with matching task, evidence, route, permissions and policy. Old unbound checkpoints stay blocked. | `GitHubSynthesisPlanTest` covers unchanged and smaller windows, route and policy edits, legacy checkpoints and a single new closing request. |
| Return useful verified work | `GitHubVerifiedSession` can pass complete paragraphs from a fresh read-only writer to the existing verifier. It discards the open tail and retains the failure. It cannot expose the private draft, settle a pending operation or bypass a required reviewer. | `GitHubTruncatedReviewTest` runs the agent loop with simulated provider events. It checks partial publication, no false completion and no dispatch of a broken tool envelope. |
| Keep the cause visible | `OutputContinuationDiagnosis`, `GitHubEvidenceBook`, `DiagnosticFailureSummary` and `IntelligenceHealth` preserve the current stop, stage, recovery and validated counters in small reports. `GitHubEffectiveRecovery` and `GitHubFailurePresentation` explain the next step. | `GitHubCheckpointCompactionTest`, `DiagnosticFailureSummaryTest`, `IntelligenceHealthTest` and `GitHubFailurePresentationTest` cover compact events, stale failures, malformed counters and private text. |

## Issue review

The repository had no open issues at intake or immediately before the first push.
The 75 most recent closed reports supplied comparison cases. Four report IDs
in the bundle's history matched #4267, #4268, #4269 and #4271. None established
the same failed run. These historical issues were already closed.

| Prior reports | Constraint on this change |
| --- | --- |
| #4253, #4264, #4271 | Bind comparisons to recorded revisions and require matching evidence before reuse. |
| #4254, #4255, #4256, #4257, #4260 | Keep tool pagination, tool result size and answer length separate. Preserve issued cursors. |
| #4262, #4263, #4268, #4269 | Reject malformed or stale tool evidence. Never execute a truncated control message. |
| #4250, #4252, #4258, #4259, #4267 | Require supported claims and keep incomplete criteria visible even when a useful partial answer is delivered. |

## Additional reports on the reviewed branch

PR #4273, `release/nexus-154-reviewed`, incorporated the original implementation
as a parent of `b43ac8425c1c3fd81fd9d566e3897209dd58b074`. During testing, three
new reports arrived from build 154 at `16818c68`, a test merge of the earlier
release candidate. The following changes apply on the successor.

| Issue | Observation and response | Regression |
| --- | --- | --- |
| #4274 | Four of seven criteria passed. The report omitted the specific prerequisites. When detailed preparation is missing, preserve only known blocker types with positive counts and matching operation families. Explain pending access, approval and continuation requirements without granting a retry. | `GitHubAcceptanceRecoveryEvidenceTest`, `GitHubIntegrationStopReasonTest` |
| #4275 | A dispatched read and its chat recorded a tool settings change during delivery. Both paths now retain a recognized recovery action. Revalidate under current settings and reconcile uncertain outcomes first. A delivery error alone cannot prove that no request was sent. | `ToolFailureMetadataTest`, `PreparationReplayFenceTest` |
| #4276 | Six of seven checks passed. Review decisions were missing while the policy observation was complete. When a compact result lacks a usable decision, allow one live read for the same PR, head and base if the schema and budget permit it. Identify unresolved reviews and retain unknown status. The original report does not prove a cache hit. | `GitHubStatusPlanningBudgetTest` |

## Host checks and limits

| Local check | Observed result |
| --- | --- |
| Kotlin 2.4.20 on JVM 21, including the Compose and serialization plugins | Recompiled 47 sources, including all changed Kotlin files, against cached dependencies. |
| JUnit 4.13.2 and Robolectric | 952 tests passed in 64 suites. A separate 22 suites covering provider authority, claim extraction, stage budgets, issue reporting and related paths passed 453 tests. |
| `bash scripts/validate-local.sh fast` | Passed. The Python runner reported 1,787 tests with 10 skipped. Generated references, Android resource preflight, repository policy and diff checks passed. |
| ktlint | All 23 changed Kotlin files passed. |

An offline check used the retained task and draft with the production Kotlin
selection and diagnostic functions. It selected 3,598 characters for private
verification, excluded the incomplete tail, recovered the two-of-two limit and
rejected reopening the legacy checkpoint. No provider received the capture.
The captured 32,768-token context limits the continuation stage to at most 8,192
output tokens even with a configured cap of 9,001. Raising that cap alone cannot
create more space. A shorter request for remaining findings is the practical
recovery for this existing conversation.

The [diagnosis receipt](evidence/github-continuation-2026-12-25/public-diagnosis.json)
records a separate seven-test host run. Local tests use cached Android dependencies
and simulated provider events. A clean Android build, device behavior, live-model
quality and release qualification require separate evidence on the new commit.

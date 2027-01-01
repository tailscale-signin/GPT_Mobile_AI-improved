# GitHub intelligence diagnostic review — 2027-01-01

## Task and source binding

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
- Active draft PR: #4432, `fix/gateway-sleep-aware-readiness-20261231`.
- Reviewed starting head: `400757bc94070fc64e6fc9676e825ffcf5167173`.
- Observed base: `main`, `654d0de2e860e0597dfd079f1f850698c5a9a6bc`.
- Isolated working branch: `work/github-intelligence-review`.
- Scope: review the supplied retained diagnostic capture and all 12 open issue reports; fix concrete GitHub investigation, report parsing and execution-continuation defects. Preserve selected repository/revision, authorization, source evidence, finite budgets and unknown-write reconciliation.
- Diagnostic app revision: `50051f5ed7315de3e531a910575801b1d31bc8a3`, version 0.9.66.22, build 156. This is distinct from the reviewed PR head.

## Ownership and acceptance ledger

| Requirement | Owner paths | Verification | Status |
| --- | --- | --- | --- |
| Yield useful pinned search hits before automatic broad pagination | `GitHubSearchFrontier`, existing replay owner and search tests | Positive matches retain exact cursor/read recipe; empty-page and finite-budget behavior remain covered | Implemented; host frontier tests pass; full replay integration awaits Android |
| Recognize structured app-report error codes as unverified hints | `GitHubIssueIntelligence` and tests | Direct debug/batch fields, malformed/oversized/deep input, marker matching, bounded inspection | Implemented; 40-test host suite passes with search-owner coverage |
| Keep accepted unlimited GitHub admission known on continuation | `ToolExecutionBudget`; budget and verified-session tests | Whole budget owner, accounting/restore, finite limits and unavailable-observation cases | Implemented; 121-test host suite passes; full session integration awaits Android |
| Avoid repeating already-settled PR/cohort questions | `GitHubSettledAnswerQuestions`, `GitHubEvidencePolicy` and tests | Recompute accepted latest-PR proof and original frozen intake; preserve permissions and uncertain writes | Implemented; 10 proof/guard host tests pass; renderer awaits Android |
| Review current issue cohorts and separate existing protections from remaining work | All 12 open reports #4454–#4465 and current source | Three installed-revision cohorts inspected independently | Completed review; provider/reproduction gaps remain explicit |
| Preserve concurrent work and qualify integration | Source inventories, architecture references, CI selectors | Canonical fast gate, source hashes, current-head fetch and required CI | See the integration record below |

## Retained diagnostic findings

Two PRO runs retained 16 invocations, 42 successful tool receipts and 276,072 provider-reported tokens. Both stayed PARTIAL at 1/12 criteria. No production source file, change, commit, test or issue-close operation was observed. The follow-up used four claim-extraction invocations and no primary/evidence-resume invocation.

Three signature searches consumed 15 remote pages, nine empty, despite useful first-page production matches and exact source-read recipes. Optional investigation stopped at 40 observed calls with 218 remaining; this was a no-progress stop, not allowance exhaustion. The no-progress guard is preserved. Yielding useful matches addresses the upstream search waste; it does not itself prove subsequent model-selected source reads or complete implementation.

`ToolExecutionBudget.remainingCalls()` represented an accepted unlimited GitHub policy as null, while continuation treats null as unavailable admission. It now returns the existing unlimited sentinel for that GitHub case only. Ordinary research/null semantics, spending, deadline, verification and uncertain-write rules remain intact.

The captured follow-up records effective/configured call limits of 2147483647, but remaining_known=false and remaining_source=NOT_RECORDED; CONTINUE_WORK and RESUME_UNFINISHED_WORK are retained. This matches the known-unlimited versus unknown-admission defect.

Structured report parsing reads bounded app-shaped JSON and direct codes only. Title/marker matching is a format hint, not authentication, root-cause proof or authority. Optional question suppression requires current task-bound source and intake proof and changes no completion decision.

## Initial validation at `400757bc94`

- Budget host suite: 121 passed. Same current tests against baseline `400757bc94070fc64e6fc9676e825ffcf5167173`: 120 passed, one expected failure in the new unlimited-admission assertion.
- Issue/search host suite: 40 passed. Baseline parser/frontier with the same tests: 35 passed, five expected behavior failures (four report signatures, one search yield).
- Settled-question proof suite: 10 passed, including the two initial classifier/intent checks. Complete current PR-selection/target owners and exact cohort/receipt declarations executed. The full renderer test remains unexecuted locally.
- All 12 changed Kotlin files pass ktlint.
- Host runners record source/dependency hashes and exact declaration slices. They do not execute Android transport, Keystore, UI, a live model or the complete session/renderer.
- Added explicit PR-validation selectors for settled-answer questions, search frontier, issue intelligence and native continuation. Existing remote continuation, budget and verified-session selectors remain without duplication.
- Canonical `bash scripts/validate-local.sh fast` passed with task-local repository-pinned Python dependencies: 1,863 tests, 10 existing skip events (CMake/native and graph/compiler prerequisites); no failures/errors. Android regex/resource, CI policy, generated metadata, secret scan and diff checks passed.
- Local focused Gradle execution reached project configuration but could not resolve the Java 21 compiler toolchain. This environment has a Java runtime without the complete JDK; the Android tests did not run.
- Feature-reference generation reached the existing 512 KiB reader bound. Compacted navigation prose within the touched features and retained the new owner/test references; the cap and serializer are unchanged. Generated wire size: 524,235 bytes.

## Remaining issue-specific work

Existing source-binding and path recovery protects later revisions but does not reproduce older missing-path/argument failures. The OpenRouter report with a 256-token reasoning-only result and the Groq tool-use rejection require separate route reproductions; neither is certified fixed. Completion-coverage failures need actual missing criterion work/evidence, not acceptance relaxation.

The archive also records selected Gateway models not loaded, UI stalls, non-GitHub MCP connection refusals and memory enrichment waiting for a model. Those findings are independent of the successful OpenRouter-backed GitHub reads. This patch does not claim to repair or qualify those other systems.

Host tests do not establish Android device behavior, live provider response quality, installation, merge or release. Those states remain separate in the final result.

## Integration record

The initial change `e1350d3956522acaf01817684c1d434f5fb0caae` was replayed onto PR #4432 at `03831d9c4e2037550be7de23a7fa75aa2322d75a`. The base remained `654d0de2e860e0597dfd079f1f850698c5a9a6bc`. The intervening emulator timeout adjustment is preserved.

| Behavior | Production code | Regression coverage |
| --- | --- | --- |
| Recover missing and duplicate assessment rows from accepted criteria, persist a concrete next step and honor reconciliation and wait decisions | `GitHubVerificationExecution`, `GitHubAcceptanceWork` | `GitHubVerificationExecutionTest` failed twice before the changes and passed after them |
| Keep explicit unmeasured batches when resuming unfinished work with an identical plan, evidence context, draft and intent | `GitHubClaimWindows`, `GitHubVerifiedSession` | `GitHubClaimWindowsTest` exercises changed inputs, mixed assertions and pending checkpoints |
| Require a published revision receipt for an implementation heading, label list coverage and hide the unlimited integer | `GitHubEvidencePolicy`, `GitHubAnswerPresentation` | `GitHubEvidencePolicyTest`, `GitHubAnswerPresentationTest` |
| Give direct incident signatures priority within the twelve-result limit | `GitHubIssueIntelligence` | `GitHubIssueIntelligenceTest` exercises a report preceded by fifteen other codes |
| Retain output settings and tool rejection context in the private run journal | `ProviderFailureReceipt`, `ProviderRejectionDiagnostics`, `OpenAIAPIImpl` | `ProviderFailureReportTest`, `ProviderRejectionDiagnosticsTest` exercise output limits, unknown values, content exclusion and schema changes |

A recorded gap supplies no evidence. A change to the receipt context reopens incomplete batches. Existing freshness, admission, authorization and final verification checks remain in control.

The private receipt links the stage and invocation to a known role, requested and observed limits, reasoning controls, output byte counts and an optional digest of the last proposed operation. The HTTP, JSON and SSE chat handlers can add a digest of the serialized tool catalog and a closed tool choice on a typed rejection. Payload inspection is bounded at 524,288 characters and 512 tool entries. The receipt excludes prompts, argument values and raw tool names. A proposal does not establish dispatch. Actual tool execution still requires the execution ledger. Matching limits alone cannot prove which component imposed a cap. The public reporting service contract is unchanged.

### Local checks on the integration tree

- 272 focused JVM checks passed. These include 121 budget, 41 issue and search, 10 target and intake, 35 execution and reservation, 41 claim and recovery, 19 provider and 5 presentation checks. The host runs use whole owners and selected declaration slices. The five presentation checks isolate the renderer with a predetermined implementation intent. Full session and Android rendering remain unqualified.
- `bash scripts/validate-local.sh fast` exited 0. Python ran 1,863 tests with 10 skips. The repository reference, architecture, audit, resource, CI and whitespace checks passed. ktlint 1.3.1 passed on 25 changed Kotlin files.
- The installed Java 21 compiler modules allowed Gradle to progress beyond configuration. The online build was stopped on an analytics attempt. With ObjectBox analytics disabled as in CI, two attempts ended when the daemon disappeared during `:app:kspDebugKotlin`. Neither attempt reached Android application tests. The PR test selection includes the new regressions.

The historical incidents still need a fresh live trace. A published revision is separate from same-revision test success, issue closure, merge and release.

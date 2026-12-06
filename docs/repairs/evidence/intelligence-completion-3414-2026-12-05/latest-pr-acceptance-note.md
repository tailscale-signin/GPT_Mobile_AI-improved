# Latest-PR source binding and subordinate acceptance proof

## Status and scope

Implementation is complete and frozen in the shared working tree. Current portable qualification: **31 tests passed**, including the budget integration follow-up, Kotlin compilation exit 0, JUnit exit 0. Checked source head: `d6259e4acee530b5fd3f3d6bc023642f5373334a` plus the working-tree changes identified by SHA-256 in the receipt. Starting head was `8e49f5cf9e09f39162f2dfc7b9d1917a053a686d`; observed base was main `6435462ac6f306d63b720205a9f2aafc33de1e4d`. No commit or remote mutation was made by this agent.

Repository: `tailscale-signin/GPT_Mobile_AI-improved`, PR #2651, branch `feature/windows-native-benchmark-kit`.

## Behavior implemented

- Explicit latest-PR selection now also applies to mixed inspection/implementation requests. The existing read-only live inventory and metadata prerequisites establish one task-scoped PR/head. Saved workspace selection stays unchanged; first complete PR selection survives later inventories and restoration. A failed latest metadata observation cannot fall back to main or an earlier PR head.
- The binding is derived from durable authorized receipts and carries request digest, repository, connection, task binding, PR number, base/head, branch, and selection/head receipt IDs. A verified same-branch publication can advance the head only from its exact observed parent. Foreign connections, other branches, stale-parent publications, and ineligible receipts cannot advance it.
- Source argument binding uses actual compact/native action mapping and actual current schemas. It supplies omitted selectors, preserves an explicit comparison-base read, rejects conflicting selectors, and enforces exact branch/head for changes. Raw facade calls are covered. Prerequisite metadata and authorized foreign source reads retain their existing routes. Create-branch operations preserve the requested destination while pinning their source branch/head.
- EvidenceBook's accepted-head and prompt methods derive this binding without rewriting the original task contract. Legacy accepted-main metadata cannot become this task's head; the prompt exposes both the unchanged acceptance fields and the derived source binding.
- Mixed clauses receive subordinate diagnosis, report, implementation, validation and conditional-resolution proof steps beneath the unchanged original criterion and source span. The existing verification owners inspect actual source, publication and exact-revision CI receipts. An issue inventory cannot prove diagnosis or implementation. Successful publication alone cannot prove validation, and a newer failed CI attempt invalidates old success.
- Unknown conditions remain unresolved under the complete original instruction; splitting cannot authorize mutation or drop a condition. Existing frozen issue-cohort verification retains its own route. Work planning chooses the first unmet proof instead of repeatedly remapping an inventory to the compound criterion.
- A narrow pre-existing routing inconsistency was repaired: an explicit review of all/every issues/bugs/defects based on the latest PR requests complete inventory for that PR. Some/single issues, local logs, quoted requests and negated review wording do not trigger this added rule.

## Files owned

Production: `GitHubChecklistBudget.kt`, `GitHubTaskAcceptanceScope.kt`, `GitHubReviewComparison.kt`, `GitHubInteractionComparison.kt`, `GitHubAcceptanceContract.kt`, `GitHubAcceptanceWork.kt`, `GitHubCriterionAcceptance.kt`, `GitHubRequestCompletion.kt`; only `acceptedPromptContract` and `acceptedHeadSha` in `GitHubEvidenceBook.kt`.

New tests: `GitHubLatestPullTaskBindingTest.kt` (7), `GitHubSubordinateAcceptanceTest.kt` (6), `GitHubLatestPullTaskPersistenceTest.kt` (1 hosted integration). Existing expectations updated in `GitHubAdvisoryReviewRoutingTest.kt` (4), `GitHubReviewProgressTest.kt`, and `GitHubTaskAcceptanceScopeTest.kt` (new `implementationOnTheLatestPrNeverFreezesTheSavedMainHeadAsItsSource`).

Source-frontier owner owns the complementary `GitHubProofObligations` head-observation fix. Root owns wrapper/ChatRepository/VerifiedSession wiring, schemas/error-code registration, CI, generated references, documentation and release scope. Root wrapper checks the source again when a prepared operation dispatches, rejects a changed target, retains original and actual arguments, and preserves authorized foreign reads. This agent reviewed that wiring but does not claim Android execution evidence for it.

## Reproducible evidence

Runner: `/tmp/gptmobile-audit-3414/latest-pr-acceptance-validation/run.py`

Command:

```sh
python3 /tmp/gptmobile-audit-3414/latest-pr-acceptance-validation/run.py --repo /tmp/gptmobile-audit-3414/repo --deps /tmp/gptmobile-d7a45-tools --out /tmp/gptmobile-audit-3414/latest-pr-acceptance-validation/current
```

Receipt/logs: `/tmp/gptmobile-audit-3414/latest-pr-acceptance-validation/current/{receipt.json,compile.log,junit.log}`. The receipt names exactly 94 compiled inputs: 39 complete owners/tests, 46 exact declaration slices, and 9 declared boundary files; all complete input and compiled SHA-256 values are retained. Final effective writers replace historical harness ports in the inventory, so overwritten or deleted ports/suites are not represented as compiled.

Suites: `GitHubLatestPullTaskBindingTest` 7/7; `GitHubSubordinateAcceptanceTest` 6/6; `GitHubAdvisoryReviewRoutingTest` 4/4; existing `GitHubAcceptanceWorkTest` 5/5. All source fixtures are synthetic and sanitized.

### Budget integration follow-up

Root's integration review identified that `GitHubChecklistBudget` counted only top-level producers. A compound REQUEST_SPECIFIC criterion could therefore lose its verification reserve even after a staged write or CI target existed. The budget now considers required subordinate proof producers, counts their parent once, and releases the reserve when those proof steps are complete or deferred. Producer identity comes from the accepted contract; report prose cannot introduce a proof route. Existing conditions, dependencies, cleanup rules, task ceilings and deadline behavior remain intact.

The call site re-derives the latest-PR binding from digest-checked accepted request text and the same trusted receipts, then passes it to the source-frontier owner's `GitHubProofObligations.observed` helper. It does not trust a supplied report binding. Prompt-contract callers recover the unchanged original request from the compiled acceptance contract.

Final command adds `--budget --out /tmp/gptmobile-audit-3414/latest-pr-acceptance-validation/budget-integration`. That output directory contains the final `receipt.json`, `compile.log` and `junit.log`: **31/31 passed**. It compiles 100 effective inputs: 43 whole files, 48 exact declaration slices and 9 declared ports. ChecklistBudget, ProofObligations, and core TaskCallAllowance are complete source files. Cleanup checkpoint/lifecycle/retired-read predicates are exact actual declarations; the content-fixture branch throws if entered and is not exercised.

The existing `GitHubProofAllocationTest` passes 9/9, including three new regressions:

- `compoundProofProducersCountTheirParentOnceAfterWorkIsObserved`
- `completedDeferredOrUnacceptedSubordinateProofCannotHoldTheReserve`
- `taskBoundPrChecksRetainTheirReserveAfterAnExplicitComparisonBaseRead`

The last case exercises the real source resolver followed by both budget owners: workspace main A, PR B, pending CI B recorded under the workspace branch, and a later explicit base A read retain the existing two-call reserve. A forged request digest plus supplied binding cannot activate it; a subsequent actual transition on the PR branch retires the old pending check. An older test fixture was corrected to identify its intended branch transition with the real `head_observation=true` classification.

Changed Kotlin was formatted with ktlint; owned-file `git diff --check` passed. Kotlin compiler heap remains 768 MiB and JUnit heap 512 MiB. No test/budget/deadline/approval gates were weakened.

## Limits

This is scoped host-JVM qualification, not an Android build or emulator run. The complete acceptance contract/work/criterion/request-completion/PR-planning owners are compiled, while task-scope source methods are exact declaration slices. HTTP/network execution, initial target admission, current-grant validation, Room, and full durable EvidenceBook integration are not exercised by this harness. Omitted authority-bearing paths throw if reached; unused DTO/Compose/answer-format ports are separately declared. The new full EvidenceBook persistence test and scope test require the hosted Android unit gate.

Conditional clauses whose complete condition has no existing verifier stay NOT_TESTED/BLOCKED; the change intentionally supplies no model-created authority or speculative condition success. Creating a child branch is guarded and source-pinned; it does not silently replace the selected PR target for future edits. An explicitly different subsequent source remains subject to the original task boundary.

## Mutation controls

The original two controls compiled successfully and produced the expected behavioral failures using the same 22 selected tests:

- `mutation-execution-selector`: restores the old execution-task exclusion in `latestPullRequested`; **8 failures** (7 binder regressions and mixed advisory/execution routing).
- `mutation-missing-proof`: removes generated subordinate obligations; **6 failures** (all subordinate acceptance/planning regressions).

Each directory contains `receipt.json`, `compile.log`, and `junit.log` under the runner directory. These are explicit harness mutations of the changed sources, not historical-branch or full-build qualification. No production file was mutated for these controls.

Budget follow-up control: `mutation-top-level-proof-only` compiles the actual owners with subordinate producer counting disabled. The extended 31-test suite records **3 expected failures**, precisely the three new budget integration regressions. Its receipt and logs are under `/tmp/gptmobile-audit-3414/latest-pr-acceptance-validation/mutation-top-level-proof-only/`. Production files remain unchanged after the green 31-test run.

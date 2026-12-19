# Focused source acquisition and saved-page note recovery

Repository: tailscale-signin/GPT_Mobile_AI-improved
Base/working branch: feature/windows-native-benchmark-kit (PR 2651)
Base SHA: 8e49f5cf9e09f39162f2dfc7b9d1917a053a686d
Intent: consume retained exact pending search frontiers or ranked unread source windows under the current next-action decision, and derive bounded explicitly attributed observations from exactly delivered saved pages when private notes are unusable. Preserve current authority, revision, finite task budgets and delivery receipts.

Parent owns integration in GitHubVerifiedSession and AgentRunner. No commit/push from this agent.

## Completed implementation

- `GitHubSearchFrontier`: consumes only retained native, successful, digest-matching search frontiers for the exact binding/repository/current revision and semantic query. Keeps the exact issued cursor and lets the later terminal page retire only its own frontier. A partial zero-hit page never becomes absence or complete coverage.
- `GitHubExecutionContinuation` / `GitHubReviewSourceQueue`: emits one bounded pinned source read under the current native ACQUIRE decision. Ranked source windows precede continued search where both families are admitted. Strict visible schemas, immutable replayable reads, active task scope, no approvals/unknown outcomes, finite remaining budget and at most eight durable focused attempts remain mandatory. Exact arguments/call identity prevent duplicate reads. Captured headers cannot retire a distinct requested source window. Required-refresh receipt selection narrows only for the native complete-mapping marker with valid distinct subset IDs.
- `SavedPageDeterministicNotes` / `SavedPageDeliveryRound` / `SavedPageReading`: bounded extraction from known native source pages/fragments/inventory fields after an empty or invalid private note response, only with matching fresh successful physical provider completion. Exact delivered body/source/cursor identities, selected call IDs and unique results must match. The original 1,536-byte note allowance also pays for producer/reason metadata. The notes say they are deterministic untrusted excerpts with incomplete coverage; invalid model output is never executed. Protocol failure, missing completion, cancellation and privacy rejection never gain delivery. Original failure details survive, with an exact issued smaller page or another authorized retained-page reader as a scoped alternative. Native initial/range page integration and Unicode boundaries are tested.
- `GitHubProofObligations`: only native current-head observations can supersede pending CI. A comparison-base source read cannot silently retire current-head checks. An independently derived selected-PR binding can place head B at its actual metadata/publication anchor despite the saved workspace remaining main at A. Default-branch CI at exactly B maps to that selected branch; later native observations on the PR branch still retire B, while later main/cached/foreign/invalid observations cannot. ChecklistBudget derivation and acceptance integration are sibling-owned.

## Changed owned files

Production: `data/github/GitHubSearchFrontier.kt`, `GitHubExecutionContinuation.kt`, `GitHubReviewSourceQueue.kt`, `GitHubProofObligations.kt`; `data/agent/SavedPageDeterministicNotes.kt` (new), `SavedPageDeliveryRound.kt`, `SavedPageReading.kt`.

Tests: `data/github/GitHubFocusedSourceReadTest.kt` (new, 7), `GitHubProofObligationsTest.kt` (new, 5), one real-range fixture in `GitHubExecutionContinuationFindingTest.kt`; `data/agent/SavedPageDeterministicRecoveryTest.kt` (new, 8), `SavedPageNativeExtractionTest.kt` (new, 1).

All paths are under the matching `app/src/main/kotlin/dev/chungjungsoo/gptmobile/` or `app/src/test/kotlin/dev/chungjungsoo/gptmobile/` roots.

## Source-bound validation

Tested revision: `d6259e4acee530b5fd3f3d6bc023642f5373334a` plus uncommitted implementation, independently hashed in each receipt. Compiler: Kotlin 2.4.20 with actual runtime/serialization/coroutines and JUnit 4.13.2; all tool JAR hashes retained.

Reproduce from any clone of these bytes with:

```sh
python3 run.py --repo /path/to/repo --tools /path/to/kotlin-jars --out /tmp/source-recovery-fixed
```

Runner: `/tmp/gptmobile-audit-3414/source-recovery-validation/run.py`.

- Fixed: **29/29 pass**, `fixed/receipt.json`, `fixed/compile.log`, `fixed/junit.log`.
- Existing compatibility classes included: `SavedPageReadingCapacityTest` (4), `GitHubSearchFrontierTest` (4).
- Focused negative control: `--negative focused` disables only the exact compiled focused-read return; **five expected behavioral failures**.
- Extraction negative control: `--negative extraction` disables only deterministic fallback admission; **three expected behavioral failures** from the empty/invalid completed reader and real native range-page tests.
- Reserve-head negative control: `--negative reserve-head` promotes arbitrary receipt source SHAs into the branch-head map; **three expected behavioral failures**, including the comparison-base regression and cached/false head observations.
- Reserve-binding negative control: `--negative reserve-binding` discards the native selected-PR binding; **one expected behavioral failure** reproduces the workspace-main-versus-PR reserve bug.
- `ktlint` passes all 12 owned changed Kotlin files. `git diff --check` passes.

Negative controls mutate generated test inputs only, never the repository. Their nonzero JUnit exit is required evidence that the regression detects removal of the fix, not a current-source test failure.

The harness compiles 26 whole production/test source files and exact declarations from 45 related source owners. Each receipt lists original source SHA-256 values, exact compiled-source SHA-256 values (including negative mutations), whole/sliced boundaries, tools, throwing/opaque ports, commands and actual exit statuses. Unexercised orchestration paths throw; relevant privacy, validation, delivery, budget, outcome and authority-classification gates are actual source. Full Android, AgentRunner, VerifiedSession, ChatRepositoryImpl and live HTTP/provider behavior are not qualified by this host suite. The selected-PR binding in the ProofObligations unit class is a native-shaped fixture; the sibling's separately executed actual resolver/ChecklistBudget host test passed in its 31-test suite, including the accepted-contract derivation, old-main versus selected-PR reserve, rejected forged digest and later real PR head transition. Shared Android integration remains hosted.

Publish only `run.py` and each variant's `receipt.json`, `compile.log`, `junit.log`. Do not publish generated `sources/` (contains explicit harness ports), `tests.jar`, tool JARs, raw uploaded diagnostics or private conversations.

## Integration review and limits

Read-only review confirmed parent wiring supplies exact selected reading source IDs and preserves recovery producer metadata before the existing final on-wire digest/delivery acknowledgement and atomic checkpoint consumption. The focused read is selected only after comparison-gap recovery and uses `evidence.acceptedHeadSha()`; latest-PR tasks derive that from the validated current task source binding. Current tool dispatch/policy validation remains before emission and execution.

Sibling review found no blocker in extraction/focused scheduling; reviewer did not execute this host suite. Our independent review of source binding, public presentation, report freshness and repository callback wiring found the CI reserve gap above and no other concrete authority/acceptance blocker. Historical claims remain outside current acceptance; malformed targeted-freshness mappings fall back to all stale receipts. Existing full-suite integration and live/device qualification remain required by their original gates.

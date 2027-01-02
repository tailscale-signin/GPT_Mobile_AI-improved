# GitHub integration and intelligence review — 2027-01-01

## Evidence boundary

This review covers the five open issues #4454–#4458, the supplied partial Build 156
diagnostic archive (`c041b34b5d21`), and the current PR #4432 source. The captured
chat selected an older `main` revision. Its runtime results are not qualification
of this PR. The archive is incomplete because collection encountered Java heap
pressure; empty crash and invocation files do not establish an absence of events.

One retained run made 69 model calls, consumed 1,329,034 input and 18,975 output
tokens, and verified only one of three requirements in approximately 13.6 minutes.
Its 85 logical tool outcomes comprise 42 successes, 35 nondispatched outcomes and
8 failures. A later run collected six useful tool outcomes before waiting for
memory without a model call. Three overlapping reads of the same completed CI log
accounted for nine remote reads. These observations motivate better orchestration
and evidence reuse; they do not establish a current-build latency improvement.

## Implemented repairs

1. **Explicit latest PR selection.** `GitHubReviewComparison` selects the newest
   created PR from a complete inventory for an explicit latest-PR request. The
   installed build's branch no longer overrides that request. Inventory
   completeness, ambiguous ties and accepted-task binding remain enforced.
2. **Expired local memory waits.** `ProviderLimitResumeWorker` settles an owned,
   expired `LOCAL_MEMORY` checkpoint before asking whether foreground execution
   may start. `ProviderWaitStore` uses the existing transactional terminal path,
   ownership fence and saved output. It does not prepare a provider request, load
   a profile or dispatch work to expire a wait.
3. **Bounded saved-receipt previews.** `GitHubReceiptPreview` stops serialization
   at 16,000 UTF-8 bytes and drops an incomplete trailing scalar. Opening another
   receipt or dismissing the sheet cancels and invalidates the previous selection.
   The saved receipt is unchanged. The protected payload is still hydrated before
   preview serialization; this is not a bound on the whole persistence load.
4. **Instant on qualified native OpenAI Responses routes.** Accepted Instant
   requests serialize `reasoning.effort = none` when the existing exact endpoint
   and model capability check supports disabling reasoning. Engineering escalation
   and mechanical recovery no longer override this rule. Mandatory, unknown and
   custom routes retain their existing capability handling.

The GitHub execution panel now labels ready tool results separately from verified
requirements and avoids describing saved/local results as new remote operations.
Focused regression classes are included in the early Android CI selection; the
full suite and existing gates remain required.

## Verification

- Latest-PR selector: seven host tests pass; the previous selector fails three
  new regression cases.
- Memory-wait coordination: 17 recovery host tests pass; the previous worker
  ordering fails three new cases. Added Room persistence cases still require
  Android execution.
- Receipt preview: four JVM tests pass with a 96 MiB heap; the previous full
  serialization approach fails the bounded-traversal and UTF-8 cases.
- Native reasoning: the existing profile reasoning host suite passes 184 tests;
  the previous policy fails two reasoning tests, requesting `low` for ordinary
  Instant and `high` for an Instant engineering request.

These host suites exercise production policy/serialization owners. They do not
replace Android compilation, Room execution, UI interaction, WorkManager timing,
live provider requests or paired device performance measurements. Local Gradle
execution stopped at unresolved Kotlin multiplatform plugin 2.4.20 before Android
test compilation. No Android pass or release qualification is claimed here.

## Remaining work and proof required

| Priority | Change | Acceptance evidence |
|---|---|---|
| High | Reproduce #4454 provider challenges and use source-specific cooldown plus alternate evidence | Useful current-build answer without repeating a known blocked source or hiding its failure |
| High | Replay #4455/#4457 task-source recovery and #4456 cursor/schema cases through real dispatch | Accepted PR/head retained across correction, restart and compaction; stale mutations blocked |
| High | Plan verification evidence before optional exploration for #4458 | All three requested requirements verified, or a useful partial answer with the exact unresolved requirement |
| High | Reuse completed CI logs by repository, source SHA, run ID, attempt and job | Fewer physical reads for the same three-slice workload, identical error evidence and rerun invalidation |
| Medium | Traverse known pagination and correction recipes without another model call at every step | Reduced calls with the same final evidence, explicit no-progress termination and preserved user cancellation |
| Medium | Present task target, verified requirements, current action and recovery in one compact GitHub card | Users can identify the accepted branch and next missing proof without opening raw receipts |
| Medium | Keep PRO as one lead investigator and Ultra as bounded parallel agents sharing evidence | Distinct assignments, deduplicated reads, one coherent synthesis and no unsupported completion |

Retain the seven slider levels and their established Gateway reasoning ceilings:
0, 4,000, 16,000, 32,000, 64,000, 256,000 and 1,000,000. They are maximum cumulative
allowances with separate output budgets, not mandatory consumption targets.
`MAXIMUM` is the existing internal PRO label and is not by itself proof of a
slider-routing defect. Context capacity is also distinct from actual input usage.

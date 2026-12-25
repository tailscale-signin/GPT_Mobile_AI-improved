# GitHub issue repairs and qualification boundaries

Intake revision: `3a45e9e61682704f2ea4fcb0f8bd3f81755d3910`, PR #2651,
`feature/windows-native-benchmark-kit`. All 25 initial open issue bodies were
read. Issue #3318 appeared during the final refresh and is assigned to the root
repair owner. The accompanying `github-issues-action-evidence.json` contains one
action row for each of the 26 issues. It contains no uploaded log bodies,
credentials, real source contents, or private request text.

## Repair actions

| Issues | Observed failure | Action and boundary |
| --- | --- | --- |
| #3293 | Local model initialization failed before dispatch | Verified the inherited typed missing-download/incompatible-accelerator repair in `7df87635b76b509b953025f999b1ab426feb856e` against the current branch. Seven selection tests pass. This does not establish which downloaded artifact was unavailable on the reporting device. |
| #3294–#3308, #3311–#3312 | Seventeen DNS failures before `read_url` dispatch | Verified the inherited preservation of `DNS_FAILED`/`DNS_RECOVERY` through owned repeat history and client/server diagnostic contracts. The hostname and external DNS cause are redacted; no claim of restored external connectivity or server deployment is made. |
| #3309–#3310 | Repeat limit after three unsent attempts, earlier cause rendered as `OTHER` | Current repeat-history tests verify typed DNS cause retention and original unsent-attempt ownership. Retry caps and dispatch accounting remain enforced. |
| #3313–#3314 | Incomplete integration conformance; log records `REVISION_CONTEXT_INVALIDATED` | Fixed a generic older `RESUME_UNFINISHED_WORK` failure masking mandatory cleanup/new-suite recovery. The invalidated suite remains partial, its immutable context and receipts remain unchanged, and uncertain writes, approvals and changed authority retain precedence. Snapshot and stop report expose the exact conflict codes and count when recorded. The historical conflict reason is absent from the supplied log and remains unknown. The 68 unmet capability rows are still unverified obligations. |
| #3315–#3317 | Two blocked latest-PR source calls followed by comparison-required failure | Source identity now binds independently of optional comparison acquisition. Verified running-build and earlier heads of the selected PR can serve as immutable read/comparison baselines; writes stay at the current selected PR head. Durable acceptance retains and validates those bounded baselines. Native PR list projection preserves creation timestamps, allowing newest-created selection when the most recently updated PR is older. The exact original missing-binding operand was not retained in the approved reports. |
| #3318 | `JavaHeapWorkDeferred` collapsed into `APP_ERROR` at planning | Root-owned repair and validation are recorded by the main repair checkpoint. This child evidence bundle does not qualify that catch or claim its tests ran. |

The large live PR body was also tested against the existing generic evidence
projection. Its head/base repository identities survived. No speculative change
was made to `GitHubEvidenceProjection`.

## Changed production and repository regression sources

Production owners changed by the issue-repair agent:

- `data/agent/GitHubTaskAcceptanceScope.kt`: accept only task-observed immutable read baselines while retaining the selected head for comparisons and implementation.
- `data/github/GitHubReviewComparison.kt`: source-only binding and retention of observed runtime/previous-head baseline identities.
- `data/github/GitHubAcceptanceLedger.kt`: validate and retain one to three unique exact read-baseline SHAs, with the PR base first.
- `data/github/GitHubWorkspaceClient.kt`: retain `created_at` in native open-PR list items.
- `data/github/GitHubEffectiveRecovery.kt`: mandatory invalidated-suite cleanup/restart decision precedes generic resume.
- `data/github/GitHubIntegrationRunContext.kt`: stable distinct conflict codes, with original immutable context retained.
- `data/github/GitHubIntegrationReport.kt`: carry conflict codes/count into the stop report.

The six repository regression classes are `GitHubLatestPullTaskBindingTest`,
`GitHubSubordinateAcceptanceTest`, `GitHubWorkspaceClientTest`,
`GitHubEffectiveRecoveryTest`, `GitHubCapabilityConformanceTest`, and
`GitHubIntegrationStopReasonTest`. These reside under
`app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github`.

## Executed checks

| Host scope | Current source | Intake-source control | What the control establishes |
| --- | ---: | ---: | --- |
| Planner, task-source guard, durable acceptance, proof allocation and related criterion regressions | 85 passed | 85 run, 4 failed | The old guard rejects valid runtime/previous-head baselines, fails to bind a zero-diff PR, and fails the new durable-baseline validation expectation. |
| Effective recovery and immutable revision context | 5 passed | 5 run, 3 failed | The old recovery selects `CONTINUE_WORK` for an invalidated suite; exact conflict-code projections are absent. |
| Native open-PR projection into the actual planner | 2 passed | 2 run, 2 failed | The old projection drops `created_at`; the actual planner then returns `PR_SELECTION_REQUIRED` instead of selecting newest-created PR #12. |
| Inherited local model selection repair | 7 passed | Not rerun; repair already exists at intake | Current branch preserves typed selection guidance, cancellation and memory behavior within the declared host ports. |
| Inherited repeat-history/DNS repair | 11 passed | Not rerun; repair already exists at intake | Current branch preserves owned DNS cause and repeat/disposition accounting. |

All 13 owned Kotlin production/test files also passed ktlint 1.3.1 after formatting.

Total: **110 passing focused host tests**. Controls use the same current test
expectations with the intake production code, compile successfully, and fail
nine expected assertions across the three control runs. Reproducing a portable
harness does not increase this distinct test count.

The planner harness compiles the complete current `GitHubReviewComparison`,
`GitHubInteractionComparison`, source queue, inventory/coverage helpers and
criterion owners. It compiles complete `GitHubTaskScope.sourceBinding` and
`sourceArguments` methods as exact slices, together with the actual tool schema
factory and schema validator. Unused DTO/Compose and fixture-boundary ports are
listed in the receipt; fixture operations and unused reconciliation entry points
throw if reached. This does not qualify initial Android scope admission, durable
EvidenceBook storage, Room, live authorization, or the full AgentRunner.

The recovery harness compiles the complete `GitHubEffectiveRecovery`,
`GitHubIntegrationRunContext`, `GitHubEvidenceOrigin`, and
`GitHubAcceptancePublicationEvidence`. Exact slices supply the primary-failure
classifier, verification eligibility, transport vocabulary and authority field.
It executes the new resolve/attach/precedence test plus four existing revision
context test methods. Two assertions calling the full `GitHubTaskLifecycle` and
`GitHubExecutionContinuation` wrappers are explicitly omitted from this host
slice and remain in the repository test. Unrelated inventory and publication
paths throw if reached. The full `GitHubIntegrationStopReasonTest`, full
conformance suite and wrapper behavior remain hosted Android JVM gates.

The projection harness extracts the exact native list dispatch arm and complete
`project`/`pageResult` functions. Its request port supplies a fixed REST array and
records the route; its pagination metadata port returns no Link metadata. It
joins those results to the independently compiled actual positive planner. It
does not execute Ktor, GitHub HTTP, credentials, Link pagination, or writes. The
full HTTP-bound `GitHubWorkspaceClientTest` remains a hosted JVM gate.

The selection harness uses exact selection/readiness code with explicit
repository, DTO and in-memory package-metadata ports. It excludes Room, native
accelerator initialization and real on-disk metadata serialization. The repeat
harness uses complete repeat-history/evidence/batch owners plus exact DTO and
closure slices; unused exception classification and unsupported persistence
paths throw. Its null-file checkpoint port does not qualify durable storage.

No Android APK, physical device, actual DNS resolution, live GitHub review,
replacement conformance suite completion, or missing fixture/workflow/graph
execution is claimed. Java shared perf-data-file warnings in host logs concern concurrent JVM
instrumentation, not application warnings.

## Reproduction

Use the Kotlin 2.4.20 compiler, serialization 1.11.0, coroutines 1.11.0, JUnit
4.13.2 and other dependency JARs identified by hashes in the receipts. Set
`GITHUB_REPAIR_REPO` to the repository root, `GITHUB_REPAIR_JARS` to their directory,
and `GITHUB_REPAIR_OUT` to a writable scratch directory. Harnesses do not write to
the repository. Run from the repository root:

```bash
python docs/repairs/evidence/pocket-full-repair-2026-12-06/github-source-binding-host.py \
  --repo "$GITHUB_REPAIR_REPO" --deps "$GITHUB_REPAIR_JARS" \
  --out "$GITHUB_REPAIR_OUT/binding-current" --budget --legacy

python docs/repairs/evidence/pocket-full-repair-2026-12-06/github-source-binding-host.py \
  --repo "$GITHUB_REPAIR_REPO" --deps "$GITHUB_REPAIR_JARS" \
  --out "$GITHUB_REPAIR_OUT/binding-baseline" --budget --legacy \
  --revision 3a45e9e61682704f2ea4fcb0f8bd3f81755d3910 --overlay-tests

python docs/repairs/evidence/pocket-full-repair-2026-12-06/github-revision-recovery-host.py \
  --repo "$GITHUB_REPAIR_REPO" --deps "$GITHUB_REPAIR_JARS" \
  --out "$GITHUB_REPAIR_OUT/recovery-current"

python docs/repairs/evidence/pocket-full-repair-2026-12-06/github-revision-recovery-host.py \
  --repo "$GITHUB_REPAIR_REPO" --deps "$GITHUB_REPAIR_JARS" \
  --out "$GITHUB_REPAIR_OUT/recovery-baseline" \
  --revision 3a45e9e61682704f2ea4fcb0f8bd3f81755d3910

python docs/repairs/evidence/pocket-full-repair-2026-12-06/github-projection-host.py \
  --repo "$GITHUB_REPAIR_REPO" --jars "$GITHUB_REPAIR_JARS" \
  --planner-classes "$GITHUB_REPAIR_OUT/binding-current/classes" \
  --planner-receipt "$GITHUB_REPAIR_OUT/binding-current/receipt.json" \
  --out "$GITHUB_REPAIR_OUT/projection-current"

python docs/repairs/evidence/pocket-full-repair-2026-12-06/github-projection-host.py \
  --repo "$GITHUB_REPAIR_REPO" --jars "$GITHUB_REPAIR_JARS" \
  --planner-classes "$GITHUB_REPAIR_OUT/binding-current/classes" \
  --planner-receipt "$GITHUB_REPAIR_OUT/binding-current/receipt.json" \
  --out "$GITHUB_REPAIR_OUT/projection-baseline" \
  --revision 3a45e9e61682704f2ea4fcb0f8bd3f81755d3910

python docs/repairs/evidence/pocket-full-repair-2026-12-06/github-local-selection-host.py \
  --repo "$GITHUB_REPAIR_REPO" --deps "$GITHUB_REPAIR_JARS" \
  --out "$GITHUB_REPAIR_OUT/selection-current"

python docs/repairs/evidence/pocket-full-repair-2026-12-06/github-repeat-history-host.py \
  --repo "$GITHUB_REPAIR_REPO" --deps "$GITHUB_REPAIR_JARS" \
  --out "$GITHUB_REPAIR_OUT/repeat-current"
```

The three baseline commands intentionally exit nonzero when the regressions
reproduce. The planner and recovery scripts reuse the committed declaration
extraction helpers under the prior evidence directory; their committed paths remain in the harnesses, and the compiled source hashes
are recorded in the receipts. Historical absolute scratch paths
in command receipts describe the executed environment and are not prerequisites
for reproduction.

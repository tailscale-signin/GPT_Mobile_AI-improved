# Repository-health planning enhancement: issue #3319

## Observed incident and limits

The approved issue report records `STATUS_HEALTH`, 32 used calls out of 32,
zero remaining calls, zero verification reserve, one pending continuation,
three of seven requirements verified, and 20 verified claims. Its missing
observation categories are commits, commit checks, required-check policy, and
review decisions. The installed build was `2aa52032895c023867615c14e7eb689e787bb121`.
The report does not contain the original read sequence. These facts establish
an incomplete exhausted task, not which scheduling path produced that incident.

This enhancement addresses reproduced defects in the latest PR source at
`a55cedeaccaecaee49dff6c6c5951d7543e5c845`. The regression fixture is synthetic;
its exact missing obligations differ from the incident. It is not a replay of
the incident or a live GitHub conformance result.

## Implemented behavior

| Boundary | Reproduced problem | Implemented action |
| --- | --- | --- |
| Accepted health requirements | When the estimated remaining check pages equaled the remaining allowance, check reservation could consume every remaining call before independent accepted health observations. | Keep ready independent health observations ahead of that all-consuming reservation. Preserve checks-only reservation and the first exact-head check page. |
| Finite review scope | A long check inventory preceded even a small complete, already-observed open-PR review cohort. | Use the same validated inventory for planning and acceptance. Prefer the cheaper accepted review cohort only when its known reads fit, both obligations cannot fit together, and every pending read is currently admissible. Count schema acquisition as an additional call. |
| Review leases | Acceptance could accept identical nonempty placeholder strings as PR head/base revisions, although the planner required full SHAs. | Require positive PR numbers and complete 40-hex head/base leases in the shared review inventory. Incomplete or malformed scope stays unverified. |
| Mutable PR pagination | A refreshed middle page could retain an earlier terminal suffix and falsely appear complete. | Invalidate every saved offset at or after the refreshed page. Fresh trailing pages are required before complete inventory/review coverage returns. Explicit incomplete/invalid-Link/truncated results and malformed refresh rows retire their offset/suffix before rejection. |

The default 32-call health ceiling and receipt-local zero verification reserve
are unchanged. The new finite accepted-health-obligation priority is ordinary
health planning and applies with check-page protection both enabled and
disabled. It is separate from the experimental read-proof cohort, whose
default configuration remains zero percent. Existing checks-only protection
and shadow candidate semantics remain intact. No grant, connection, repository
role, retry allowance, write
capability, or completion criterion is broadened. Existing observed check
failures remain in the inventory. Unknown, incomplete, denied, stale, or
different-revision evidence is not converted into success.

The 32-call fixture uses the actual Repository Health preset row and seven
status requirements, 3,100 exact-head checks, and two observed open PRs. The
unchanged source verifies three requirements with active check protection and
five in default/shadow mode; the changed source verifies six in both modes.
The changed source retains the first observed failure and 2,500 of 3,100 check
rows, leaves the check requirement blocked, and records the pinned next page as
requiring a new allowance. It does not claim that this entire scope fits in 32
calls or renew the exhausted budget.

## Validation

| Run | Compilation | JUnit result |
| --- | --- | --- |
| Current worktree source | Passed | 23/23 passed |
| Immutable `a55cede` production source, identical current tests | Passed | Eleven intended behavior failures; 12 passed |

The 23 tests consist of the whole new `GitHubStatusPlanningBudgetTest` class
(16 tests) and seven exact methods with their original fixture helpers from
`GitHubStatusCorrectnessTest`. The retained methods cover truncated refresh,
middle check-page recovery, checks-only/shadow reservation, overlapping check
membership, refreshed partial PR inventories, mixed PR page sizes, and mixed
check page sizes. All seven pass on both sources.

The new controls additionally exercise accepted criteria, shadow mode,
revision/epoch/freshness/verification eligibility, selected repository and role,
missing or foreign-connection tools, blocked/cooling review members, schema
discovery cost, finite versus incomplete inventory, existing small-inventory
ordering, honest exhausted-budget checkpoints, malformed revisions, and a
refreshed middle PR page, and direct/enveloped incomplete or truncated observations.

Ktlint formatting/checks were applied to the three changed Kotlin files. The
archived current receipt binds their final bytes by SHA-256. Logs have one
terminal newline and portable path placeholders; receipts hash the stored log
form. The compiler also emits three unchanged warnings in reused dependency slices
(`GitHubExecutionLedger`, `GitHubInteractionComparison`, and
`GitHubInventoryObservation`); both source variants report them.

## Exact source and host boundary

`github-status-budget-host.py` reuses only the source-generation phase of the
previous portable `github-source-binding-host.py`; it reads no prior classes.
It compiles the complete current `GitHubStatusRequest`, `GitHubStatusEvidence`,
and `GitHubStatusPolicyEvidence` owners, the complete new test class, actual
native schema factories, argument validation, transport recovery, request IDs,
and receipt unwrapping. The status preset row and lookup parser are exact
source slices. Policy response projection/validation is exact; Ktor response
capture is excluded. Every compiled source, slice, and port is enumerated in
the receipts.

The reused dependency harness has explicit unused or throwing boundaries for
Android/Compose, invocation diagnostics, persistent evidence storage, some
fixture/reconciliation paths, and initial task admission. The status planner,
coverage evaluator, requirements, checkpoint, and budget logic are not replaced.
The discovery-cost test supplies an explicit authorized directory schema as a
fixture; it does not claim execution of the full live catalog.

The full existing `GitHubStatusCorrectnessTest` class was not run by this host
harness. Its additional facade, progressive catalog, durable EvidenceBook,
renderer, lifecycle, and wrapper cases remain a hosted JVM CI gate. No Android
device, provider runner, Ktor HTTP, persistent store, live GitHub account, or
end-to-end status delivery was exercised here. Those boundaries must not be
reported as passed by these receipts.

## Reproduction

Use the repository checkout, a directory containing the Kotlin 2.4.20 compiler,
serialization compiler plugin, Kotlin/serialization/coroutines dependencies,
JUnit 4.13.2 and Hamcrest, and separate fresh output directories:

```sh
python docs/repairs/evidence/pocket-enhancement-2026-12-06/github-status-budget-host.py \
  --repo /path/to/repo --deps /path/to/kotlin-host --out /tmp/status-current

python docs/repairs/evidence/pocket-enhancement-2026-12-06/github-status-budget-host.py \
  --repo /path/to/repo --deps /path/to/kotlin-host --out /tmp/status-control \
  --revision a55cedeaccaecaee49dff6c6c5951d7543e5c845
```

The control intentionally exits nonzero because the same regression assertions
fail against the unmodified production sources. It must compile successfully
before those failures count as a negative control.

Hosted selectors: `dev.chungjungsoo.gptmobile.data.github.GitHubStatusPlanningBudgetTest`
and the complete `dev.chungjungsoo.gptmobile.data.github.GitHubStatusCorrectnessTest`.

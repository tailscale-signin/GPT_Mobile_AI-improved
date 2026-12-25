# Diagnostic intelligence recovery

## Accepted scope and source

This repair implements the sixteen findings agreed after examining the December 5
partial diagnostic capture. The captured application was 0.9.66.19 (153), source
`e4eceb0e1c57dd45cdb07f9c3fef3a4c5ea70baf`. Implementation started from PR #2651,
`feature/windows-native-benchmark-kit`, at
`e49a10dde828bc3e1d52522df3dc716c364abb4e`, against main
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. The concurrent Pocket test change at
`8bc25770a3519d72f3a5e3bfec44611e2faefc8a` and its follow-up
`78b7e31fa9432dc619fbebbf15c5c585f931ae02` are retained during integration.

These are separate source observations. Installed source, candidate source,
validated source, merged source and delivered packages must not be substituted
for one another. The task record carries implementation and publication state;
host evidence records bind executed tests to source hashes. Hosted validation and
release provenance bind the final commits and packages.

## Runtime design

An allocation refusal carries its operation and measured headroom through the
runner, repository and terminal adapters. The existing durable wait store can
park a supported request as `LOCAL_MEMORY`, with `decision=null`; a memory wait is
not a provider rejection. The agent run becomes `WAITING_MEMORY`, releases its
active worker, and preserves its message, receipt journal and output checkpoint.

The existing WorkManager scheduler observes the saved wait. It checks current
headroom before hydrating the request, requires recovery hysteresis, and validates
the same run/fence, profile, permissions, task deadline, input digest and receipt
journal. A transactional claim gives one worker the continuation. A lost response
or process restart reconciles that claim. Completed tools are not submitted
again, uncertain writes require reconciliation, and repeated wakes do not renew
the accepted deadline or accepted execution allowance. Flows with another durable
owner, including unsupported Combined/research or remote-job transitions, retain a
specific blocked recovery requirement rather than receiving invented replay
permission.

Optional derived caches register weak owners with one pressure coordinator.
Admission, diagnostic capture and Android trim callbacks use those same owners.
The callbacks release disposable payload references without cancelling active
operations, deleting source evidence, or changing authorization. Released weights
are estimates, not measured RSS reductions.

The evidence book now maintains an immutable versioned receipt projection. Each
changed receipt is deeply frozen and hashed once. Snapshots cache trusted receipt
and pending-page projections; a replacement invalidates the snapshot. The digest
names its new scheme, so an old scheduling checkpoint cannot silently become
current under different digest semantics. This removes repeated serialization of
the full receipt corpus from the planner's common path.

Conformance preparation records actual lower bounds and prerequisites before
fixture creation. Selection retains the remaining calls, verification reserve,
cleanup reserve, chosen action and reason. A plan is obsolete when its receipt
revision or selection budget no longer matches. Readiness is not execution proof.
Workflow evidence must identify an executed job, and owned fixtures require their
complete cleanup lifecycle. Expiring mutable pages receive explicit priority;
commit-pinned inventories can retain stable continuation identity without
pretending mutable branch or issue inventories are permanent.

The diagnostic exporter writes a bounded active-run/latest-terminal envelope
before bulk history. It preserves the existing stage plan and resume cursor
shape. Emergency retrieval rejects oversized encrypted payloads by stored size
before decrypting them. When pressure persists, later ordinary collectors are
parked without being invoked. Critical evidence and committed cursors remain;
normal collection resumes only after fresh memory admission. The incident retains
causal stage, typed resource requirements and bounded conformance admission facts.
Selected tool arguments and connection aliases are replaced with a digest in the
compact admission summary.

## Sixteen-item implementation map

| # | Scope | Implementation and verification |
| --- | --- | --- |
| 1 | Durable memory wait | `LocalMemoryWait`, `ProviderWaitStore`, guarded Room transitions and `AgentRunCoordinator`; refusal, claim, ownership and restart regressions. |
| 2 | Shared memory coordination | `IntelligenceMemoryPressure`, heap gate and existing broker/profile/render/source cache owners; active operations retain ownership. |
| 3 | Incremental planning | `GitHubReceiptLedger`, evidence-book snapshots and checklist projections; 114-receipt append/replacement, mutation isolation and restart digest tests. |
| 4 | Emergency diagnostic tail | `DiagnosticIncidentEnvelope`, exact-run database summary and staged capture; active/terminal identity, cursor integrity, parking and resume tests. |
| 5 | Schema headroom | Scoped status phasing uses actual remaining schema capacity above and below 4096 tokens; all requested operations remain discoverable and authority remains unchanged. |
| 6 | Complete request budget | Existing final `PromptBudgetReceipt` and `RequestAdmission` account for serialized input, current replay, future result headroom, uncertainty and output once. Regression reproduces the 5632-token, 32-token deficit boundary. |
| 7 | Smaller-page recovery | Existing current-branch saved-view replay recovery retains scope, range, byte ceiling and model delivery receipts. Its complete recovery regressions remain required. |
| 8 | Conformance feasibility | `GitHubConformanceFeasibility` and integration preparation retain call lower bounds, budget shortfall and workflow/fixture prerequisites. |
| 9 | Useful next action | Checklist schedule and integration report bind the selected action and reason to exact receipt/budget state; obsolete selection cannot establish current admission. |
| 10 | Pagination lifetime | Boundary receipts retain expiry and immutable-source policy; schedule prioritizes issued pages without relaxing mutable-source freshness. |
| 11 | Workflow and fixture prerequisites | Existing executed-job and owned-fixture lifecycle admission is retained and represented in feasibility; missing prerequisites remain blocked. |
| 12 | Latest PR and choices | Existing live latest-PR resolver is regression-tested against the exact audit request. Lifecycle metadata preserves a saved choice as `WAITING_FOR_USER` without resurrecting it after successful completion. |
| 13 | Endpoint isolation | Required tool admission does not consult unrelated discovery when the required operation is already callable. Authentication and ambiguity checks still apply. |
| 14 | Independent foreground reads | Repository readiness exposes the authorized pinned-source read recovery independently of index readiness. A direct range-read regression runs while discovery remains incomplete and preserves its continuation. |
| 15 | Causal and visible state | Memory wait presentation covers chat, home and Combined Mode; incomplete waiting contributions cannot enter synthesis or generic retry. Incident summaries preserve same-run resource cause and bounded admission facts. |
| 16 | Exact source qualification | Existing release identity/provenance gates remain. The constrained heap gate adds `GitHubIntelligenceHeapTest` alongside diagnostic/export tests and uses exact tested source hashes. |

## Qualification boundaries

The new combined heap regression runs in a real JVM constrained to 256 MiB. It
retains 114 sizeable receipts, reads immutable projections 200 times, checks that
only the original 114 bodies were hashed, causes a typed impossible allocation
reservation, releases an optional cache, and captures/resumes diagnostics across
controlled memory samples. Its deterministic pressure samples test admission and
resume behavior; they are not a physical Android allocation trace. The existing
64 MiB streamed-export regression remains separate.

Focused host harnesses compile the actual changed production classes. Any
unexercised Android, authority or persistence ports are identified in their
receipts. They do not replace complete Android compilation, Room/WorkManager
behavior, the normal unit suite, lint, device validation, or the canonical
`Required verification` aggregate. The local environment cannot satisfy the
repository's verified 8960 MiB Android compiler headroom requirement; that gate is
preserved and hosted CI owns full Android qualification.

Passing tool handlers do not imply every conformance criterion passed. No result
here establishes physical QNN/GPU execution, live-provider generation success,
universal offline repository coverage or the absence of unobserved bugs. Required
checks are inspected at the actual shared-branch head, and again at the merged
main revision before signed release publication is accepted.

## Shared-branch integration follow-up

The thirty-item audit integration preserves all sixteen changes above. Review
found that Kotlin interface delegation in `GitHubReceiptSnapshot` did not supply
the value equality of the delegated `Map`. Restoring identical receipts could
therefore compare unequal. The snapshot now explicitly compares entries and
uses their matching hash code, independent of insertion order and revision
metadata. Existing deep freezing, digest identity and authorization checks
retain their separate roles.

The complete six-test receipt-ledger class passes with the production fix. The
compiling original implementation fails exactly the added restoration/value
semantics regression. The [source-bound receipt](evidence/intelligence-audit-30-2026-12-05/receipt-value-semantics.json)
records the toolchain, commands, source hashes and both outcomes. Complete
evidence-book restoration remains part of the exact-head hosted suite.

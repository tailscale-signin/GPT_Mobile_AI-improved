# Accepted Adaptive effort in Android Research

## Scope and ownership

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Base: `17cf8a4acb94cf2bacd31db069490fd68070a18e` on the published feature branch.
Working branch: `adaptive-research-allocation-20261213`.
Intent: connect the accepted Instant–Pro preference to optional Android Research allocation without changing required evidence or granting more execution budget.

This is a scoped implementation of acceptance item 5. It does not close that item, the other Adaptive acceptance items, or any signed-publication gate.

## Implemented behavior

`AndroidResearchWorkflow.run` captures the inherited `AcceptedIntelligenceEffortScope` before starting work. `ResearchRunLedger` persists that selection once for its existing research-root owner. A later attempt to replace the effort on the same retained root is rejected. An accepted effort with a missing owned ledger is rejected before any model or tool dispatch. Acquisition fingerprints, accepted source targets, questions, source captures, user limits and existing reservations remain unchanged.

The selected effort narrows optional scheduling:

| Accepted effort | Maximum reader lanes | New optional FIND_GAPS stage admissions |
| --- | ---: | ---: |
| Instant | 1 | 0 |
| Fast | 1 | 1 |
| Balanced | 2 | 2 |
| Deep | 4 | 4 |
| Pro | 6 | 8 |
| Legacy unset | Existing configured concurrency | Existing behavior |

Reader lanes also remain bounded by the original configured concurrency. One lane always remains available, so required work can drain even at Instant. The four affected sites are the academic discovery queue, its persisted overflow drain, retained academic reading, and ordinary page reading. The bounded discovery queue uses nonblocking admission; reducing workers does not turn its producer into a blocking queue writer. For a selected effort, ordinary page batches skip occupied leases and claim only the readers that can start in the current wave; queued required sources retain no expiring unused lease and the outer loop continues draining them. Legacy unset keeps its previous claim behavior.

Initial planning, required searches, source reads, extraction and review retain their existing policies. The optional limit applies only to the additional FIND_GAPS model assistance. When that allowance is unavailable, the workflow uses its existing deterministic query fallback from the accepted unresolved questions. It does not mark missing coverage complete or lower the accepted source target. Required verification and final-answer reserves retain their existing ownership.

Each new optional gap stage has an admission identity derived from the research root, accepted task, collection-policy fingerprint and saved round. The ledger persists the reservation before model dispatch. Repeated IDs and exhausted allowances are refused without setting a hard-limit failure or debiting required acquisition capacity. A validated, already deferred FIND_GAPS packet resumes under its existing admission and existing provider/hard-budget controls.

Ledger version 6 retains versions 3–5 for migration. Historical runs did not record optional planning admissions, so a retained older ledger cannot grant a fresh measured allowance when an effort is present. Its required work can continue. The explicit migration from the older phase budget also retains this closed optional allowance. An unset legacy effort preserves the previous behavior.

## Validation

The retained host harness compiles the actual production effort policy, research ledger, settings and required-reader completion pool, with only UI/default-selection ports stubbed. The source hashes and dependency hashes are in the receipts.

| Check | Result |
| --- | --- |
| Focused Kotlin/JVM policy, ledger and queue tests | 19 passed |
| Enforcement-disabled negative control | 6 expected failures among the same 19 tests |
| Changed Kotlin files | 10 files passed ktlint 1.3.1 |
| Whitespace | `git diff --check` passed |
| Full Android workflow / Robolectric tests | Added, not executed in the local host harness |
| Device, live provider, cost, latency and battery qualification | Not established by this change |

The negative control restores configured reader concurrency and uncapped optional planning while retaining the other compiled code. The tests detect excess reader parallelism, repeat/restart admissions and failed-persistence bypass. It is an enforcement negative control, not a full Android build of the historical revision.

New integration regressions in `AndroidResearchWorkflowTest` verify that Instant still reads all three required sources while limiting reader parallelism and optional gap-model calls, and that a missing owned ledger prevents dispatch. A `ResearchDeferredResumeTest` case uses the actual `ResearchSessionStore` to retain a Fast gap packet, reconstruct the store, resume the exact prompt and preserve its spent optional allowance. A `ResearchSessionStoreTest` regression verifies the old phase-budget migration cannot grant new optional planning. These tests require the Android test environment; their source alone is not passing execution evidence.

Reproduce the scoped host checks with the verified Kotlin/compiler, coroutines, serialization and JUnit jars:

```bash
python docs/repairs/evidence/adaptive-research-allocation-2026-12-13/qualify_policy.py \
  --dependencies /path/to/verified-jars --output /path/to/positive-output
python docs/repairs/evidence/adaptive-research-allocation-2026-12-13/qualify_policy.py \
  --dependencies /path/to/verified-jars --output /path/to/negative-output --negative-control
```

## Remaining boundaries

This change governs Android-owned Research acquisition, including model stages executed on an already admitted remote route. It does not implement universal optional-tool or specialist allocation for every Single, Multi, Combined, GitHub and Gateway execution owner. Those owners retain their existing policies. A later explicit effort revision for an active Research root needs its own durable revision contract; changing a composer value cannot provide one.

The change does not demonstrate faster answers, lower energy use, better quality or live-provider compliance. Those conclusions require matched observations. All fifteen Adaptive acceptance holds and the coordinated release gates remain open until separately satisfied.

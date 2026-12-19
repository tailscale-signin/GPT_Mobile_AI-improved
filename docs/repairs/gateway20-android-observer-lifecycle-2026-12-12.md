# Android engineering observer lifecycle and adaptive synchronization

## Behavior completed in this change

The process recovery monitor now restores observation of retained engineering
bindings after the startup recovery gate opens. A missing or cancelled periodic
WorkManager registration is recreated even when the phone has no route. An
existing unfinished registration remains in place. The process foreground hook
checks the current route again, because returning from sleep can preserve the
same Android `Network` without issuing another connectivity callback. A newly
accepted binding also wakes this observer on an unchanged network.

The process coordinator and periodic worker share one bounded passive slice.
Concurrent wakes coalesce; they do not queue duplicate sweeps. Every request is
selected from the retained store and reaches the existing polling path with
`allowCreate = false`. No submission or control callback exists on the portable
observer. Accepted request IDs, Gateway job IDs, output cursors, mutation
reconciliation and Gateway execution ownership retain their existing owners.

Automatic engineering observations now use local network and hardware readings:

| Observed conditions | Cadence | Maximum jobs | Pages per job | Slice budget |
| --- | ---: | ---: | ---: | ---: |
| Available unmetered route and healthy known hardware | 60 seconds | 16 | 2 | 45 seconds |
| Metered or unknown metering, Battery Saver, moderate pressure, or incomplete hardware readings | 5 minutes | 4 | 1 | 15 seconds |
| Missing/unknown route, severe thermal pressure, or battery at 5% or less while known unplugged | 5 minutes | 0 | 0 | No transfer |

The observer rechecks conditions before each job. A budget reduction stops the
next read rather than discarding a page already received. Attempts retain their
fairness timestamp even after failure or cancellation, so one unavailable
Gateway cannot monopolize the bounded job window. Resource deferrals preserve
the checkpoint without consuming transport retries. The process observer stops
immediate retrying after three failed slices and can be woken by the next route,
foreground or accepted-job event; the periodic registration remains available.

Foreground work and explicit controls retain priority through the existing
foreground workload signal and per-request access coordinator. Manual Check now
uses control priority so an automatic status or workspace read cannot delay it.
It bypasses automatic resource admission and cadence without acquiring authority
to submit or replay a command.

Automatic visible engineering polling now uses the same bounded slice and
rechecks conditions before its workspace and saved-command readbacks. Healthy
visible tasks keep the existing 5-second active / 30-second idle cadence.
Conserving conditions use 30 seconds while active and 60 seconds while idle;
unavailable routes or critical resource pressure defer reads and recheck after
60 seconds. A per-chat, per-surface cadence owner prevents multiple callers from
accelerating these reads. Workspace and transcript follow-ups have independent
cadences so one surface cannot starve the other; their job observations still
share the same slice owner.

The ordinary chat observer and interrupted-task recovery handoff explicitly
select automatic refresh. Their retained conversation mirrors use the same
resource admission, bounded follow-up slice and continuation-page owner. The
page owner rechecks conditions before each next page and preserves the existing
verified commit of a page already received. Pending instruction/admission
lookups remain GET-only and count against the automatic follow-up budget.

## Behavioral verification

The following runs used the actual working-tree source in the isolated
`gateway20-next-20261212` worktree. Its starting commit was
`107e819b558c3e5c37f3c4bb20c8ff1584d69fcd`; per-file hashes in the generated
receipts bind the compiled source bytes. Final immutable evidence must be
captured again after integration onto the published parent revision.

| Harness | Observed result | Executed scope |
| --- | --- | --- |
| `scripts/validation/gateway_android_observation_host.py` | 53 JUnit cases and 3 exact-query SQLite cases passed | Whole portable access coordinator, bounded activity page, observation policy, fair selection, passive observer, recovery coordinator, visible cadence and continuation-page owners; production update value declaration; exact DAO paging queries |
| `scripts/validation/gateway_passive_sync_host.py` | 31 JUnit cases passed | Whole network recovery monitor, engineering worker, recovery coordinator, local condition reader and existing optional index synchronization owners, with declared Android/HTTP/storage boundary ports |
| ktlint 1.3.1 | Passed on the changed Kotlin files | Source and fixture formatting |
| `git diff --check` | Passed | Patch whitespace |

The new observer cases exercise startup gating, offline registration repair,
same-network foreground return, accepted-job wakeup, concurrent periodic and
process observation, resource-budget changes, retained cursors, bounded timeouts,
retry exhaustion, fair selection, cancellation and explicit-control priority.
The visible/cursor cases also exercise shared cadence, resource recovery,
distinct workspace/transcript follow-ups, missing routes, bounded continuation,
resource changes after a page commit, and cancellation during follow-up reads.
The caller-route harness additionally checks that a failed foreground Android
network probe defers recovery safely and a later successful probe wakes it.

Four repository/WorkManager tests were added to
`GatewayEngineeringSubmissionTest` for cancelled registration restoration,
preserving existing work while waking a new binding, and excluding rejected or
fully mirrored terminal jobs, plus the automatic-resource/explicit-Check
boundary. `GatewayEngineeringViewModelTest` now exercises the new automatic
entry, failure cadence and a manual Check during Battery Saver polling. These
Android-dependent cases were **not run** in this environment; the portable
caller harness declares its repository and WorkManager boundary ports explicitly.

Reproduction commands, with dependency and output directories supplied locally:

```sh
python3 scripts/validation/gateway_android_observation_host.py \
  --dependencies "$DEPENDENCY_DIRECTORY" --output "$OBSERVATION_RESULTS"
python3 scripts/validation/gateway_passive_sync_host.py \
  --repo "$REPOSITORY_DIRECTORY" --dependencies "$DEPENDENCY_DIRECTORY" \
  --out "$CALLER_ROUTE_RESULTS"
python3 scripts/check_android_unit_compile_memory.py
```

## Remaining qualification

The unchanged Android memory preflight reported `UNKNOWN`: verified cgroup
headroom was unavailable, and `MemAvailable` was 8,919,830,528 bytes against the
required 9,395,240,960 bytes (8960 MiB). No full Android compilation or retry was
started. Full Hilt construction, Room-generated adapters, encrypted persistence,
Compose lifecycle wiring, physical Android sleep/restart, real battery/network
transitions and live Android/Gateway HTTP recovery remain unqualified.

Source implementation and platform qualification are distinct. AF04 and AF05
now have connected production paths from startup/foreground/network recovery
through retained-ID, cursor-bound observation and periodic registration repair.
AF08 now covers the background and visible engineering observers, their
workspace/command readbacks and linked conversation refreshes, alongside the
existing resource-aware optional repository mirror. These are candidates for
`IMPLEMENTATION_IDENTIFIED` with that source scope; host evidence does not
qualify physical Android sleep, restart or runtime integration. The seven
mandatory end-to-end scenario statuses are unchanged. No ledger or generated
architecture status is changed by this patch.

## Integration owner correction

The canonical architecture gate found two new reverse dependencies on the presentation startup gate. Integration moves the actual singleton to `data/readiness/StartupRecoveryGate.kt`, preserves the presentation typealias, and directs the new observers to the data owner. The single-owner registry is retained and the obsolete worker edge removed. The exact owner, presentation compatibility file and existing/new startup tests execute in the expanded host driver: 60 Kotlin tests and three exact SQLite-query tests passed. The caller-route suite reran with its declared data-layer startup boundary: 31 passed. Both v1 and v2 receipts are retained; full Android construction remains outside this host execution.

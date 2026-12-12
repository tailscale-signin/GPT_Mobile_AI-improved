# Gateway 20 Android observation and retained activity

This change starts from PR #2651 at `a9992a9c6b5d51e7ab4143fc7764c2984318157d`
on `feature/windows-native-benchmark-kit`, targeting `main` at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. It repairs the phone's existing
observation and activity paths; the Gateway retains task execution authority.

## Runtime changes

The previous repository mutex serialized every task's network observation,
workspace operation and explicit control. A slow observation of one job could
delay Stop for another job. The new coordinator serializes operations by saved
request ID. Explicit controls retire that task's passive observation child,
wait for it to leave its transactional work and then enter the existing control
path. Queued writes remain ordered and are never cancelled by observation.
User and lifecycle cancellation still propagate. Idle request IDs retain no
coordinator entry.

Polling now reads the selected binding header directly. Admission checks,
global scheduling and observer selection use metadata without event histories.
Each received event page is saved with its cursor, then released from the
observer's local binding. The original command, source, owner, execution
selection, privacy checks and unknown-outcome fences remain on these paths.
A preempted observer can return only the saved local snapshot, after the same
conversation privacy check; it cannot create or resume work.

The visible activity window now loads at most 200 events using SQLite keyset
queries. Older and newer controls replace that window rather than accumulating
all historical event objects. Revision cursors do not shift when new events
arrive. The unread badge uses an independent count, so it still includes retained
events outside the visible window. The existing 10,000-event retention policy
and original event bytes remain unchanged. Historical pages can be read offline;
failed page loads preserve the previous cursor and a delayed result cannot be
published into another selected chat. These queries require no schema change.

Store migration and JSON reads use the injected IO dispatcher. Android's
existing WorkManager, connection monitor, durable Room store and ViewModel
remain responsible for scheduling, storage and presentation.

## Observed validation

The reproducible command is:

```bash
python3 scripts/validation/gateway_android_observation_host.py \
  --dependencies /path/to/qualified-kotlin-jars \
  --output build/qualification-android-observation
```

The source-bound [receipt](evidence/gateway20-android-continuation-2026-12-12/receipt.json)
records 10 passing Kotlin/JUnit cases for the complete production access
coordinator and activity-page owner. The update value type is an exact
production declaration slice. No runtime implementation is substituted.

Three SQLite behavior cases execute the exact new DAO query strings. They cover
stable pages across database reopen and concurrent arrivals, accurate unread
counts independent of page hydration, and complete, isolated traversal of the
original task's retained events. These tests do not execute Room-generated
adapters or encrypted Android storage.

Two Room integration tests and two ViewModel navigation tests were added. The
existing submission, refresh and workspace tests now bind the metadata lookup
path. These Android-dependent suites were **not run locally**. The unchanged
isolated Android unit-compilation gate refused execution because the required
8,960 MiB of verified RAM/cgroup headroom was unavailable (`UNKNOWN`, missing
cgroup observation). No compilation gate was bypassed. Changed Kotlin files
passed ktlint 1.3.1.

## Requirement interpretation and remaining qualification

AF07 now has an identified implementation for a bounded retained result window,
including production SQL, store, ViewModel and activity navigation. AF01, AF03
and AF10 receive narrower improvements to off-main decoding, offline retained
activity and task-control isolation; the complete cross-application and
physical-memory criteria should remain partial until their broader paths are
reviewed and qualified.

This change does not establish Android process-death or device-reboot recovery,
sleep/reconnect behavior, physical low-memory responsiveness, live Gateway
HTTP integration, or any of the seven pending end-to-end scenarios. A07, B08,
I02, I10 and the broader connection/synchronization requirements are not
promoted by these host results. Merge and release still require the integrated
candidate's required checks and existing qualification gates.

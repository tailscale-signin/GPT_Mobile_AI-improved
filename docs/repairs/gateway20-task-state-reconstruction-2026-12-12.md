# Gateway 20 deterministic task-state reconstruction

## Scope

This continuation started from PR #2651 head
`8e1c9f503b8f10c2dbcec51cb85ff9f9225ebd8d`. Before submission, three
concurrent app/benchmark/voice commits advanced the branch through
`3997ff9afe26f15fd51cac4f6ce3e25deaa4830f`; they are preserved in the
integrated product commit
`febc0159d413a72bfdc5f5d0f2772b468b9a1114`. The change implements
requirement A10 without changing the seven outstanding mandatory end-to-end
scenarios.

The previous `engineering_events` table retains one display projection per
phase revision. Real checkpoints, lease changes and scheduler wakes can change
within the same revision, so those display records cannot reconstruct the
retained task.

## Product behavior

`engineering_state_history` now records every material `engineering_jobs` row
change in the same SQLite transaction. A record retains the exact task payload,
state, revision, scheduling time and only the fact that a lease was active. It
never retains or restores the lease value or owner epoch. Sequence gaps,
malformed payloads and unsupported schemas fail closed.

New tasks begin with complete sequence-zero history. Existing stores receive an
explicitly incomplete migrated baseline rather than invented transitions.
Authenticated cold-history compaction moves the complete history into the
protected backup and retains an incomplete live baseline that reads the
original task through the existing authenticated cold record.

The owner can observe the current or a selected historical public state at
`GET /gateway/engineering/jobs/{job_id}/state`. Other principals cannot read it;
the response omits dynamic server time and execution authority.

Per job, the live journal is bounded at 20,000 transitions and 256 MiB. Reaching
capacity aborts the task-state write rather than allowing unjournaled progress.
The existing full and incremental encrypted database backups include the new
table, and verification reports its record count.

## Observed qualification

Five source-bound host cases passed on Linux / Python 3.12.16. They cover
same-revision checkpoints, historical selection after reopen, sequence-gap
rejection, honest migration, authenticated HTTP owner isolation and protected
cold-history compaction. The immutable receipt is
`docs/repairs/evidence/gateway20-task-state-2026-12-12/host-receipt-v2.json`
(`993a3382e3b7fa2cdd9655f9e9d68a832a647f776198cd69fa25a1e5cd01df29`).

Focused integration passed 191 transition, HTTP, streaming-history,
incremental-backup, package-runtime and credential-suspension cases. The full
Gateway host gate passed 211 Python suites reporting 3,073 cases with 40
declared environment skips, plus all seven browser bridge cases. The canonical
fast gate passed 1,437 cases with seven declared environment skips, as well as
the inventory, regex, resource, package and provenance checks.

The preceding live head's Windows Gateway matrix exposed four fixture/platform
failures after its Linux jobs passed: two SQLite readers were committed but not
closed before Windows temporary-directory cleanup, the credential-isolation
fixture removed the Windows Git discovery path, and an otherwise unrelated
public-key fixture depended on transient host entropy. The candidate explicitly
closes those readers, retains only `PATH`/Windows runtime roots while still
removing ambient credentials, and uses a fixed public-only EC key. All 38
affected suspension cases pass locally; a new hosted Windows run remains the
required platform observation.

These are host observations. They do not qualify an Android process death, a
live GitHub mutation or quota outcome, the exact-head large-context scenarios,
or publication.

The architecture ledger now records 225/400 requirements as implementation
identified, 175 partial, 593 host evidence records and 208 evidence-linked
requirements. Mandatory end-to-end qualification remains 11/18.

# Gateway persistence, cursor observation and cold history

This implements Gateway portions of accepted intelligence scalability scope
`a0d6b089d`, based on live parent `ba5163df48b0c56cdeb9f379b61071094596e6eb`.
The integration commit's canonical package manifest and full Android qualification
remain authoritative for release.

## Incremental persistence and independent readers

Ordinary progress on an unchanged queued/running generation updates only changed
public fields and the new event in the existing synchronous SQLite transaction.
It does not rewrite a retained result or rebuild the conversation projection.
Admission, dispatch/claim, result, terminal, identity and generation transitions
retain the original full projection and commit path. Event retention uses an
indexed sequence cutoff. A failed commit rolls back the in-memory event/cursor and
never wakes an observer. `synchronous=FULL` remains required.

Conversation and engineering snapshot reads open independent read-only SQLite
connections. They use WAL snapshots without taking the writer's Python lock.
Engineering job, due-work, update and artifact page reads use this path.
Transactional schema markers avoid repeated DDL on initialized reads/writes;
migrations still run under the writer transaction. Cold decoding shares the
caller's transaction/snapshot, including an explicit parent metadata update.

## Cursor observation

Committed events feed a bounded sorted cursor index. SSE reads at most 256 events
per page, waits for a conflated post-commit notification and keeps the existing
heartbeat. Subscription is established before reading, avoiding the read/wait
race. Ten thousand notifications while a loop is occupied schedule one wake callback per
subscriber. The global subscriber cap is 128. Canceling an observer removes only
its subscription. Missing, duplicate or malformed sequence evidence still causes
a reconciliation snapshot; generation changes remain explicit.

Android retains one shared replay owner. A bounded replay slice can reopen with
its last accepted cursor after a cooldown or transport backoff. Heartbeat cursor
advancement does not invent meaningful progress. A server Retry-After preserves a
window for reading the saved result before another stream attempt. Authority
changes and terminal results stop renewal. A terminal envelope at the last
progress sequence remains observable. No detached Android background reader or
mutation replay was introduced.

## Streaming backup and explicit cold compaction

Backup format 2 copies SQLite to a private temporary disk snapshot, then writes
one MiB AES-GCM frames. Each frame authenticates its position and header. A final
authenticated manifest binds completion, total size, database digest and protected
engineering key. Verification/restoration decrypt to disk in bounded chunks.
Legacy format 1 archives remain readable. The new format has a 64 GiB database
bound; it does not use whole-database serialization or base64 allocation.

Run from the Gateway directory, supplying passwords only at the interactive
prompt:

```sh
python -m v14.engineering_backup backup /path/jobs.db /path/history.enc
python -m v14.engineering_backup verify /path/history.enc
python -m v14.engineering_backup compact /path/history.enc /path/jobs.db
```

Compaction requires the Gateway to be stopped and obtains its state-directory
lock. It checks the backup's installation/key and exact retained job revision,
then moves at most 256 settled terminal jobs per invocation. Prepared,
dispatched or uncertain operations and uncertain model attempts prevent moving
that job. Original encrypted artifact chunks and encrypted job payloads are
written to immutable cold files; both file and directory publication are synced
before descriptors commit. SQLite VACUUM subsequently reclaims free hot pages.

Job/request identities, operation tombstones, evidence, artifact manifests and
pins remain in the live journal. Owner-scoped job/catalog/artifact reads verify
and load cold records. Missing or modified records fail closed. A lost encryption
key cannot be replaced merely because all payload chunks are cold. Later portable
backups materialize cold records, so restoring a backup does not depend on files
in the original installation. Cold jobs no longer consume hot-history admission
capacity; a separate one-million-record metadata ceiling remains.

This reclaims hot SQLite pages, not all retained disk storage. Cold files, protected
keys and external backups must remain available. Interrupted publication can leave
an unreferenced encrypted file; automatic deletion of such files is intentionally
outside this change. Maintenance and archive verification never establish remote
operation success or authorize execution.

## Verification

The canonical package builder generated and validated a manifest in an isolated
copy of these sources. The tracked manifest was left to integration ownership;
runtime integrity validation was not disabled.

- 473 Gateway v14 tests passed, including journal crash/restart, lifecycle,
  HTTP ownership, engineering admission and existing archive behavior.
- 70 focused journal/SSE, streaming history, retained artifact and engineering
  HTTP cases passed. A subsequent 103-case conversation/metadata/desktop/cold
  history run passed, including the process-exit regression. The final ten-case
  streaming history suite also passed after adding the skipped-job starvation
  regression. These overlapping runs are not a count of distinct cases.
- The focused journal tests verify an independent reader while a writer holds
  its lock and an uncommitted transaction; rejected read-side writes; no
  notification after a failed commit; and the actual SSE generator remaining
  idle without periodic reads before waking immediately after a commit.
- A real 541,986,816-byte SQLite snapshot (over 512 MiB) was backed up and verified
  using format 2. Peak traced Python allocations were 3,165,105 bytes. This is a
  Python-allocation measurement, not process RSS or Windows qualification.
- Four coroutine/JUnit cursor lifecycle tests passed against the complete
  production coordinator, retry policy, observation models and DTO models. The
  host harness uses explicitly scoped ports for unused Android/network/decoder
  boundaries; full Android compilation and the added API SSE terminal test remain
  part of the integration gate. Ktlint 1.3.1 passed for all four changed Kotlin
  production/test files.

New regressions cover legacy restore, cold read-through and portable restore,
wrong ownership/key loss, retention of uncertain operations, interrupted file
publication, missing cold bytes, explicit metadata rehydration and an actual
process exit before descriptor commit. Existing SQLite write-denial tests observe
both the writer connector and the new independent read connector.

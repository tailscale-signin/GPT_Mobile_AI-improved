# Gateway 20 durable journal and ownership history

## Accepted source and scope

Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
Parent PR: `#2651`, `feature/windows-native-benchmark-kit`.
Main baseline: `6435462ac6f306d63b720205a9f2aafc33de1e4d`.
Starting PR head: `904664ff1b8b04a4a67ea51f2cc4f1fa2df10a4e`.
Isolated working branch: `work/gateway20-durable-state`.

Implement compatible journal migration (AM08) and retained execution ownership
history (H10), with behavior regressions and atomic writes. Existing lease,
epoch, mutation uncertainty, cancellation and privacy boundaries remain the
execution authority.

A10 remains partial. Existing engineering events contain display projections,
and additional checkpoints can change within the same revision. Those records
cannot faithfully reconstruct complete prior execution state. No history is
invented, and no replay path is introduced to dispatch earlier operations.

## Journal compatibility (AM08)

Startup validates core-table identity keys, column affinities, generated-field
compatibility and required extension fields before recovery. Supported additive
columns and indexes remain intact. Future or ambiguous version metadata,
versioned journals missing core tables, and incompatible tables stop startup
without replacing the retained database.

Legacy timestamps migrate in one transaction using pages of at most 256 scalar
rows. Private JSON payloads do not enter the migration result set. Boolean,
nonfinite, missing and malformed timestamps remain unknown. A new database now
creates both core tables and its version marker atomically; the marker cannot
commit before the tables exist.

Executed on the isolated changed source with the pinned Gateway Python 3.12
environment: eight new compatibility regressions, 31 existing stability cases
and ten existing journal scalability cases passed. The original implementation
accepted journals missing both primary keys and using BLOB public JSON, then
stamped them as version one; the new compatibility checks reject that case.
An initial integrated-test attempt correctly rejected the stale package
manifest before its test setup. Regenerating the source manifest enabled the
unchanged package-integrity gate and the successful runs above.

These host observations qualify the selected SQLite contracts; complete
Android/Windows/candidate qualification and publication remain separate gates.

## Ownership transition history (H10)

The existing engineering controller records admission, claim, release, recovery,
revocation and confirmed physical stop in the same transaction that changes
its retained ownership. Epoch advancement and lease checks keep their existing
behavior. A late worker cannot append a successful release or restore ownership
after cancellation or recovery. Recovery retains uncertain operation outcomes.

The append-only history uses authenticated encryption and a hash-linked chain.
Records contain only bounded metadata, epoch numbers and hashes of lease,
principal and process identities. They contain no bearer lease, source text,
task objective, model output or full task snapshot. A missing protected key is
never replaced while ownership ciphertext exists. New admissions begin history;
upgraded tasks label their first observed transition without inventing earlier
ownership.

Each job has a 20,000-record and 32 MiB limit. Each claim reserves capacity for
revocation and its later stop confirmation. Capacity failure rolls back the
claim and epoch increment. Read pages contain at most 20 observations, verify
their record identities and chain, and report unavailable sequence gaps.
Integrity, encryption or append failures roll back the corresponding ownership
write rather than publishing a transition without its history.

The authenticated owner can read `/gateway/engineering/jobs/{job_id}/ownership`
or its `/v1` alias. The capability response advertises protocol version one.
This endpoint is observational and grants no execution authority. The
engineering store remains schema version two; the new history has its own
version-one marker and rejects an unknown marker without overwriting records.

Executed host validation after integrating the history:

| Scope | Result |
| --- | --- |
| New encrypted ownership, rollback, cancellation, paging, corruption and HTTP owner cases | 13 passed |
| Existing engineering transition and 1,000-step endurance suite | 61 passed |
| Existing real selected-execution contracts | 33 passed |
| Existing durable continuation suite | 38 passed |
| Existing journal startup, migration, streaming and restoration suite | 36 passed |

The final ownership cases also cover a deleted history origin and intermediate
record. Earlier broad passing runs retain their own source scope. No host test
here establishes device process-termination qualification, live GitHub mutation
reconciliation or full task-state reconstruction.

## Concurrent incremental-backup integration

Concurrent commits `03612bd9c` and `d98e831bf` introduced a separate committed
incremental archive format and public API. This candidate preserves that format,
its writer and its `--base` command forms alongside the ordered `--parent` chain.
One `verified_snapshot()` owner detects both formats using the complete magic
prefix, verifies mixed chains and delegates restoration to one atomic database
and key installation path. Receipts retain `format_version` and add an explicit
`archive_format` so the two incremental encodings cannot be mistaken for each
other.

Both writers share bounded cold-history materialization and require the same
protected engineering key and nonempty Gateway installation identity. The peer
delta decoder now authenticates its first frame before creating or copying a
reconstruction target. Conflicting CLI selectors reject before password entry
or archive IO.

After integration, focused suites passed **18 incremental**, **23 streaming
history**, **32 engineering memory**, and **14 ownership** cases, **87 total**.
The seven new incremental cases cover mixed-format chains, compatibility APIs,
key and installation mismatches, authentication before target creation and CLI
argument ownership. These are scoped host observations and overlap the final
full Gateway run; they do not establish installed Windows or device outcomes.

# Rebuild a corrupt derived repository index

Requirement **AM09** is implemented by the graph service's explicit
`rebuild_corrupt` index option. It reconstructs disposable repository graph data
from currently authorized, immutable Git source. Original engineering jobs,
uncertain operations, execution evidence and human notes are not reconstruction
inputs and remain unchanged.

## Start an explicit repair

Send the following JSON through the existing authenticated graph endpoint,
`POST /gateway/engineering/graph` (or its `/v1` alias). Use the selected
repository, branch and observed full commit SHA. The example SHA is a
placeholder, not an executable source selection.

```json
{
  "action": "index",
  "repository": "owner/repository",
  "branch": "main",
  "commit_sha": "0123456789abcdef0123456789abcdef01234567",
  "rebuild_corrupt": true
}
```

The initial repair is synchronous and explicit. Do not combine it with an old
`index_cursor`, `background`, `job_action` or `retry_failed`. The request does not
create or resume an engineering task, register a branch-maintenance watch, or
authorize execution. Existing Gateway admission and repository access checks
continue to apply.

A successful response includes `graph.derived_rebuild`, the processed and
expected file counts, and the ordinary `has_more` / `index_cursor` fields. Repair
reads at most 24 source files per batch with at most four concurrent reads.
Truncated recursive trees use the existing bounded directory frontier. Large
or unsupported files retain their normal explicit coverage limitations.

When `has_more` is true, continue with `action: "index"`, the same repository,
branch and commit, and the returned `index_cursor`. Omit `rebuild_corrupt` on
continuation. The encrypted checkpoint retains repair provenance across restart;
later batches also use fresh Git blobs, current repository authorization and a
transactional replacement guard. A repaired graph is structural source evidence.
Its completion fields do not establish runtime correctness or successful tests.

## What the guard verifies

The service first authenticates and inspects the selected revision's encrypted
root, summary, fragment references and fragment payloads. Missing fragments,
damaged ciphertext, invalid compressed data and inconsistent summary identities
or counts can establish corruption. A healthy checkpoint is not reset. Unknown
graph/storage schemas and future extractors are not converted to current data.

The existing protected key must be available. If the root no longer
authenticates, an independently authenticated summary or one of at most four
referenced sibling fragments must prove that the protected key can still read
this index. A missing or wrong key is never generated or replaced by repair.
When all candidate records are unreadable, restore the protected key and verified
data through the existing backup procedure before retrying.

Reconstruction resolves the exact commit's tree, verifies tree response
identities and unambiguous paths, and verifies every downloaded blob against its
pinned Git object digest. It does not reuse the old manifest, old graph fragments
or a public archive cache. The Gateway rechecks the principal, account and
repository after source reads and before publishing.
Optional captured reads leave repair checkpoints untouched; recall preparation
continues them through the same guarded source path without public-fragment reuse.

Within one SQLite write transaction, the replacement compares the observed root,
summary, fragment references and encrypted fragment bytes. It also checks that
the protected key still matches. A changed generation causes the repair to stop
without overwriting the competing writer. Root, summary, references and repaired
fragments commit together or all roll back. Freshly reconstructed fragments
replace damaged matching immutable IDs, including IDs still owned by historical
revisions; already authenticated fragments from a resumed repair are retained.

Before reading ciphertext, repair bounds root and summary records to twice the
normal graph byte limit and bounds the selected revision's referenced ciphertext
and metadata to the same allowance. Oversized damaged records stop for offline
inspection. The existing decoded graph and host-memory admission limits remain.

## Stop conditions

| Error code | Meaning and next action |
| --- | --- |
| `INDEX_REBUILD_NOT_REQUIRED` | No selected root exists, or no supported corruption was found. Inspect current status and use ordinary indexing when appropriate. |
| `INDEX_REBUILD_SCHEMA_UNSUPPORTED` | A graph/storage schema or extractor is newer or incompatible. Use a compatible Gateway; do not reset the checkpoint. |
| `INDEX_REBUILD_KEY_UNVERIFIED` | The protected key is missing, invalid, changed, or cannot authenticate independent index records. Restore the verified key/data. |
| `INDEX_REBUILD_CHANGED` | Another writer changed the observed checkpoint. Reconcile its current status before issuing a fresh repair. |
| `INDEX_REBUILD_SOURCE_INVALID` | A commit, tree or blob response failed source identity or shape checks. Verify the pinned source and provider response. |
| `INDEX_REBUILD_INCOMPLETE` | The initial bounded batch did not finish. The old checkpoint remains intact; retry explicitly after resolving the interruption. |
| `INDEX_STORAGE_CAPACITY` / `INDEX_MEMORY_PRESSURE` | The repair cannot safely inspect or hold the records within existing bounds. Resolve storage or measured host-memory pressure. |

Authorization loss, cancellation, provider throttling and transport failures
retain their existing closed error behavior. A failed initial repair does not
publish successful siblings from its incomplete batch. After the first repaired
checkpoint commits, ordinary continuation preserves its verified partial progress
on recoverable transport waits. Source-free error receipts contain no private
source or exception bodies.

## Behavioral evidence

`gateway/tests/test_gateway_graph_recovery.py` uses real SQLite transactions and
AES-GCM records. It covers root, summary and fragment corruption; wrong and
missing keys; key changes during source reads; revocation and account changes;
wrong commit/tree/blob identities; malformed trees; truncated tree discovery;
public-cache avoidance; rollback faults; competing root and fragment writers;
and resumed repair where historical revisions retain the same damaged IDs.
The retained-record regression compares original engineering jobs, uncertain
operations, encrypted evidence, notes, note lookup rows and maintenance watches
before and after repair.

Run the focused suite with:

```bash
python3 -m unittest discover -s gateway/tests -p test_gateway_graph_recovery.py -v
```

These are host behavioral tests. They do not establish Windows packaging,
physical-device qualification, live GitHub availability or merge approval.

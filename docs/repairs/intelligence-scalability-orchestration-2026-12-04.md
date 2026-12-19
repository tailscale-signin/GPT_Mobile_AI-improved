# Incremental Android intelligence persistence and replay

## Scope

This implements the Android orchestration portions of the authorized intelligence scalability work: incremental durable tool checkpoints, indexed research execution recovery with record-level corruption isolation, and incremental replay preparation. The implementation starts at shared scope commit `a0d6b089d00fd9c65d179be5d781cc03425ac5e1`. Integration supplies the weighted `JavaHeapWorkGate` API and coordinated `GitHubRetryAllowance.delete` from the companion work.

## Durable tool transitions

`ToolBatchCheckpoint` migrates version 1 and 2 snapshots to version 3 on the first write. Its snapshot contains a journal sequence and digest. Ordinary mutations append only changed entries and control fields, through `DurableTransitionJournal`; the initial enqueue and periodic compaction produce full snapshots. Normal compaction occurs after 128 transition frames or 2 MiB of journal data. Existing limits on logical state, call identities, batch grouping, source projection hashes, provider invocation envelopes and protected provider recovery digests remain enforced.

Every transition has a length bound, sequence number, parent digest and SHA-256 frame checksum. Append completion requires `FileDescriptor.sync()`. A separate constant-size atomic head receipt records the latest committed sequence and digest, detecting a missing journal or a lost complete committed tail as well as damaged or incomplete frames. A durable tail ahead of an older head receipt can be recovered conservatively after an interrupted receipt publication. Snapshot publication precedes journal rotation; a redundant pre-rotation journal is checked and skipped using the snapshot position.

The dispatch claim is durable before the tool callback runs. A lost response preserves the unknown-write fence, and completed results remain retained without dispatching the original call again. Result publication remains in the existing `NonCancellable` path. Compaction cannot turn an already-durable dispatch claim into an unclaimed operation. Multiple checkpoint instances share coordination and invalidate cached state when another instance writes; cold recovery reads and validates the snapshot and journal. Instance caches also track the file identity, size and timestamp of snapshots, logs and head receipts.

Cold checkpoint hydration receives a weighted heap reservation. Dispatch-critical fsync transitions remain inside their existing ownership mutex. Retry storage is a sibling of the checkpoint, retains the task binding, and is deleted through the retry ledger's own coordinated deletion API. Conversation deletion fences existing checkpoint instances and removes all snapshot, log, head and retry siblings.

Older app versions reject the new snapshot schema. Migration does not reinterpret an unknown operation as permission to dispatch it.

## Indexed research recovery

`ResearchTaskIndex` stores small navigation entries under each chat. Existing history receives a one-time migration scan. Subsequent selected-chat recovery decodes only the selected execution records. New navigation is durable before the corresponding accepted execution record becomes visible. The index is disposable: every selected result is checked against its canonical execution identity, and malformed navigation is rebuilt from canonical history. A canonical execution takes precedence over its compatibility task projection.

Malformed, oversized or non-file execution records are quarantined in place. Recovery continues for unrelated tasks, while the affected task appears in a bounded `ResearchStorageProblem` flow and `ResearchSessionStore.featureDiagnostics().storageRecovery`. A persistent marker prevents removal of a damaged execution from exposing an old compatibility task as fresh work. Original evidence bytes remain retained. Restoring a valid canonical record clears its diagnostic. Chat deletion uses indexed ownership even when the owned execution cannot be decoded.

The body-retention scan still fails closed if evidence references are corrupt; it never supplies a partial set of retained body IDs to garbage collection. Temporary task deletion does not create a persistent index.

## Incremental context replay

Each `AgentRunner` now owns a bounded `ToolReplayIndex` alongside its existing rendering cache. The index retains measurements, duplicate fingerprints and task-specific relevance scores for unchanged result objects. Appending an exchange indexes its new results, and a repeated projection with identical context inputs reuses the measured projection.

Projection reuse is keyed by history version, both token budgets, task intent, consumed IDs, exact delivered digests, required saved-page digests, priority calls and retained control annotations. Changed backing lists invalidate their segment. Removed exchanges release their index references, and oversized histories use the original bounded preparation path without retaining the oversized index.

The provider projection, mandatory annotations, original invocation identity and final serialized token ceiling remain authoritative. The index does not create delivery proof, relax a source requirement, raise a token cap or grant execution. Replay preparation receives a weighted heap reservation at its suspend boundary.

## Verification

The reproducible host harness and source receipts are in `docs/repairs/evidence/intelligence-scalability-orchestration-2026-12-04/`. The final suite contains 111 tests, including the existing replay, source paging, delivery proof and original-call migration tests plus the new journal, research index and replay index regressions.

Measured work assertions include:

- Forty completed tool calls, plus finishing their batch, require one full snapshot and 81 durable transition frames with constant-size head receipts. Reopening restores all 40 results and dispatches none again.
- Ninety calls cross the 128-frame rotation threshold and restore all original batch members afterward.
- After migration of 48 research tasks, recovering one selected chat decodes one canonical execution record; a second recovery decodes one more.
- Appending to an 80-result replay indexes one new result. Identical replay requests hit the projection cache. Indexed and uncached projections match exactly across token ceilings, task changes, delivery proofs, required pages, priorities and retained control.
- Negative cases cover incomplete frames, lost complete committed tails, changed frame/head bytes, a durable tail ahead of its head receipt, unknown mutations, changed authority, changed protected result bytes, concurrent checkpoint instances, malformed/oversized/non-file research records, damaged navigation, deletion fencing and corrupt body-retention references.

The harness compiles complete changed storage and replay files and the real receipt/source guards, with exact declaration slices for surrounding contracts. Its Android `AtomicFile` boundary is a JVM port using real fsync and atomic rename; its Robolectric runner name is a declared JVM test-runner port. Heap admission, retry deletion coordination, provider failure event formatting and unexercised research corpus/delivery dependencies are explicit ports. This evidence does not claim a complete Android build, actual Robolectric execution, full `AgentRunner` or `ResearchSessionStore` compilation, physical-device recovery, real provider dispatch, or power-loss qualification. CI and the companion integration tests own those boundaries.

Kotlin formatting and `git diff --check` pass. No paid model request or remote mutation was used for these tests.

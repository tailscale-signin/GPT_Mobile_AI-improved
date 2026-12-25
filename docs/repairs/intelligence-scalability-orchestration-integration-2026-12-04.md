# Intelligence scalability: Android integration corrections

This follow-up starts at integration revision **46c730a4d** and exercises the
actual Android-side retry, compiled schema, adaptive scheduling, heap admission
and incremental checkpoint implementations together.

## Corrected behavior

- A server Retry-After or circuit cooldown is persisted before deciding whether
  this invocation can wait. A cooldown beyond the inline limit or absolute
  deadline remains attached to the original GitHub dispatch receipt. Duration
  addition saturates at Long.MAX_VALUE, so overflow cannot authorize an early
  request.
- The invocation's local physical read budget is checked before a durable retry
  claim. A rejected local budget does not spend a physical attempt. Successful
  claim intent remains conservative until the corresponding response body is
  delivered.
- Physical requests bind their retry claim to a request ID and monotonically
  increasing attempt generation. Out-of-order responses cannot settle a
  different target or a newer unanswered attempt. Headers from an interrupted
  body are discarded when the retry advances. Existing boolean target ledgers
  migrate on the next claim without resetting retry counts or deadlines.
- GitHubDispatchAccounting owns the retry allowance and cooldown fields when it
  finishes the original receipt, including a circuit rejection before a send.
  AgentRunner preserves an invocation's earlier physical-send intent when a
  later retry is refused; a newly resumed invocation does not inherit a false
  claim that it has dispatched.
- Compiled schema input, property-name, pattern-length and pattern-work bounds
  count Unicode code points consistently with the shared Gateway dialect.
  Immutable owned plans, identity caching and exact numeric semantics remain.
  All compact native GitHub schemas and the hidden full schema fit the existing
  512-property/1024-enum bounds; no widening was needed.
- RAM-only ToolBatchCheckpoint instances short-circuit the deleted-file lookup
  when no file identity exists. The integrated scheduler test exposed the
  previous nullable lookup against a concurrent set.

## Verification

**180 JUnit tests passed** against actual production sources and explicitly
identified declaration slices. This includes the complete IntelligentToolBatch,
JavaHeapWorkGate, GitHubRetryAllowance, GitHubReadRetry, GitHubDispatchAccounting,
GitHubRequestCircuit, CompiledToolContract and original incremental storage/replay
implementations. The shared contract test exercised the latest **32 canonical
fixture rows** from the integrating checkout; its resource SHA-256 is retained.

New tests cover long waits, absolute deadlines and overflow, request ownership,
failed response bodies, stale completion generations, aggregate retry debt,
legacy ledger migration, persisted cooldowns, deletion racing an active writer,
RAM checkpoint reuse, supplementary Unicode boundaries and native schemas.
Existing scheduler, mutation-uncertainty, read-observation and source replay
tests run in the same compilation.

Ktlint and git diff --check passed. All 126 source hashes, compiled declaration
slice hashes, environment-port hashes and the shared fixture hash matched the
final tested inputs.

The source-bound host harness uses a JVM AtomicFile port with real fsync and
atomic rename, plus a JUnit runner alias for Robolectric annotations. It does
not qualify Android AtomicFile, device lifecycle, live HTTP or the complete
AgentRunner. The full AgentRunnerRetryAccountingTest is added for Android CI and
is not counted among the 180 host tests. No full Android build gate was bypassed.

Evidence and the reproducible harness are in
docs/repairs/evidence/intelligence-scalability-orchestration-integration-2026-12-04/.
Generated inventories and release metadata remain owned by the integrating
change.

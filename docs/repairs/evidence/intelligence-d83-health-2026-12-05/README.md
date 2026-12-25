# Diagnostics d83: retrieval, recovery, and service health evidence

The implementation starts from `d6259e4acee530b5fd3f3d6bc023642f5373334a`. This folder records the bounded host qualifications for D10, D15, D16 and related D17 regressions. It also identifies the committed full application regressions for D11. The original incident archive was captured from `e4eceb0e1c57dd45cdb07f9c3fef3a4c5ea70baf`; the relevant FTS implementation was unchanged between that capture and the implementation baseline.

## Implementation and acceptance boundaries

| Item | Production behavior | Qualification and remaining boundary |
| --- | --- | --- |
| D10 | `DocumentSearchIndex` checks connection identity and physical `schema_version`; transactionally rebuilds its disposable table/triggers; checks the cookie captured inside the DDL transaction before publishing readiness. A table-loss or changed-generation race gets one shared retry. `MemoryDocumentRepository` returns explicit unavailable recall after failed repair, preserving conversation/project scope. | Six real SQLite FTS4 cases pass with the complete production index. The original five-case suite fails four cases on the baseline. The added commit race fails on the first fix and passes after the cookie correction. Eight committed `DocumentSearchRecoveryTest` Room cases cover application integration, table-query races, bounded exhaustion and unavailable recall. Room/SQLCipher/handset execution remains a separate gate. |
| D11 | Existing production decoder, local canonicalizer, validator and durable correction allowance remain authoritative. No malformed output gains dispatch permission. | Four `LocalToolRecoveryPipelineTest` regressions connect split output decoding to catalog/Runner preflight, one authorized operation, valid correction, restored exhaustion and disabled/ambiguous frames. They are committed for the full JVM application test gate; this host bundle does **not** execute `AgentRunner` or qualify a particular model/runtime/template artifact. |
| D15 | Warmup distinguishes foreground, export and capacity deferrals from actual retryable failures. Release signals wake a current waiter; one wait is capped at 30 seconds, one recheck is allowed, and a fresh WorkManager fallback is delayed 60 seconds. Retained frontier, retry limits, current selection checks and existing source/inference/voice/heap concurrency guards remain in force. Typed outcomes and next eligible conditions are retained. | Thirty-two tests run complete production queue, gates, scheduler, release signals and encrypted store code. Removing the playback release signal fails one wake test; changing a deferral back to `RETRY` fails four tests. Android WorkManager dispatch/lifecycle and real handset memory timing are separate gates. |
| D16 | Sync observations retain a preassigned local operation ID, a closed failed stage and failure category. Capability/status/checkpoint/transfer phases stay distinct. Prior remote index uncertainty, original attempt hashes, last good revision and scope checks remain separate from local progress. Existing MCP per-configuration cooldown and reconfiguration isolation are retained. | Eleven observation/mirror/index-checkpoint tests pass. Erasing the failed stage fails one test; falsely confirming unknown acceptance fails two. Committed `GatewayGraphRepositoryTest` exercises actual transport stage wiring/cancellation and `McpFailureDiagnosticsTest` exercises independent and revised endpoint configurations. Those full transport tests are not executed by this host bundle. |

The host results are engineering regressions, not live server, model, Android or release acceptance. A healthy optional endpoint does not authorize native GitHub operations; native permissions remain checked through the existing operation owner. No tool setting is silently enabled.

## Retained runs

| Directory | Expected result | What differs |
| --- | --- | --- |
| `fts-initial-current` | 5 tests, 0 failures | First fix, `440111997e806d6711d0da746dc4c2fffa0fa3a1` |
| `fts-baseline` | 5 tests, 4 failures | Unchanged `d6259e4a` production index; missing table, missing insert trigger, outer rollback, connection replacement fail |
| `fts-race-current` | 6 tests, 0 failures | Cookie correction, `ec829cdee70985bd21e2e826008789657e80a92f` |
| `fts-race-negative` | 6 tests, 1 failure | First fix fails the trigger-drop/write-at-commit case |
| `fts-formatted-current` | 6 tests, 0 failures | Same production index with the committed, formatted host fixture |
| `fts-formatted-race-negative` | 6 tests, 1 failure | Same commit race negative control with that formatted fixture |
| `fts-formatted-baseline` | 5 tests, 4 failures | Original baseline with the committed, formatted initial fixture |
| `warmup-current` | 32 tests, 0 failures | Complete production owners and committed tests |
| `warmup-no-release-wake` | 32 tests, 1 failure | Only the playback release signal is disconnected |
| `warmup-retry-on-deferral` | 32 tests, 4 failures | Preflight deferrals return `RETRY` |
| `sync-current` | 11 tests, 0 failures | Complete observation object, mirror and index acceptance checkpoint, including `CHECKPOINT_READ` |
| `sync-erase-stage` | 11 tests, 1 failure | The failed stage is replaced with `UNOBSERVED` |
| `sync-confirm-unknown` | 11 tests, 2 failures | An explicitly unknown original attempt is falsely promoted to confirmed |

Each directory contains a receipt, compiler output and lossless JUnit output JSON. The `stdout_stderr` value preserves the original output bytes, including final blank lines; the manifest binds both those raw bytes and their JSON container. Receipts bind source and compiled slice hashes, dependency hashes, explicit host ports and commands. Initial FTS evidence is retained separately from the later race fix; no earlier result is relabeled as evidence for the later source. `recorded-fixtures` preserves the original fixture bytes as data for those earlier hashes. The formatted fixtures were rerun separately, so the checked-in executable recipes also have matching current test hashes.

## Reproduction

Use the repository-pinned Kotlin 2.4.20 compiler/serialization plugin, coroutines and serialization 1.11.0, JUnit 4.13.2 and the dependency versions listed in the receipts. SQLite JDBC 3.50.2.0 supplies real FTS4 for the SQL host fixture; its Android cursor/transaction adapter is explicit and does not simulate Room or SQLCipher qualification. The warmup suite uses MockK 1.14.11 with its recorded Byte Buddy and Objenesis dependencies. No precompiled application owner is reused without matching its source and jar identity.

The recipes accept explicit paths and do not download dependencies. `TOOLS`, `SQLITE_JAR`, `MOCKK_DEPS` and `OUT` below are paths supplied by the caller. Set `REPO` to the intended checkout and `EVIDENCE` to this directory. These are portable source checks and do not waive the repository's Android compiler memory guard.

```sh
python "$EVIDENCE/run-fts.py" --repo "$REPO" --tools "$TOOLS" --sqlite "$SQLITE_JAR" --out "$OUT/fts"
python "$EVIDENCE/run-fts.py" --repo "$REPO" --tools "$TOOLS" --sqlite "$SQLITE_JAR" --out "$OUT/fts-race-negative" --source-ref 440111997e806d6711d0da746dc4c2fffa0fa3a1
python "$EVIDENCE/run-fts.py" --repo "$REPO" --tools "$TOOLS" --sqlite "$SQLITE_JAR" --out "$OUT/fts-baseline" --source-ref d6259e4acee530b5fd3f3d6bc023642f5373334a --fixture "$EVIDENCE/fixtures/initial/FtsPhysicalSchemaHostTest.kt"
python "$EVIDENCE/run-warmup.py" --repo "$REPO" --tools "$TOOLS" --mockk-deps "$MOCKK_DEPS" --out "$OUT/warmup"
python "$EVIDENCE/run-warmup.py" --repo "$REPO" --tools "$TOOLS" --mockk-deps "$MOCKK_DEPS" --out "$OUT/warmup-no-wake" --negative no-release-wake
python "$EVIDENCE/run-warmup.py" --repo "$REPO" --tools "$TOOLS" --mockk-deps "$MOCKK_DEPS" --out "$OUT/warmup-retry" --negative retry-on-deferral
python "$EVIDENCE/run-sync.py" --repo "$REPO" --tools "$TOOLS" --state-classes "$OUT/warmup/tests.jar" --state-receipt "$OUT/warmup/receipt.json" --out "$OUT/sync"
python "$EVIDENCE/run-sync.py" --repo "$REPO" --tools "$TOOLS" --state-classes "$OUT/warmup/tests.jar" --state-receipt "$OUT/warmup/receipt.json" --out "$OUT/sync-no-stage" --negative erase-stage
python "$EVIDENCE/run-sync.py" --repo "$REPO" --tools "$TOOLS" --state-classes "$OUT/warmup/tests.jar" --state-receipt "$OUT/warmup/receipt.json" --out "$OUT/sync-false-confirmation" --negative confirm-unknown
```

Run the current warmup build before the sync recipe, since sync checks the compiled state-store jar and its source-bound receipt. Negative controls must compile and fail the named behavioral assertions; compilation errors are not negative-control success. Compare the observed counts with the table above.

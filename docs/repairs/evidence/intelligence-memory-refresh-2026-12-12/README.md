# Current-source portable memory rerun

The token privacy correction changed `MemoryLearning.kt`, invalidating the
`continuation-memory` source binding in the 300-row intelligence inventory.
This directory records a new execution of the original December 6 portable
memory scope. The original receipt and harness remain unchanged at
`docs/repairs/evidence/intelligence-completion-2026-12-06/memory/receipt.json`
and `docs/repairs/evidence/intelligence-completion-2026-12-06/run_memory.py`.

## Executed scope

The harness compiles the same 13 complete production files and three test files
as the historical run. Production policies, models, selection, graph recall,
learning, eligibility, capture, meaning, and golden evaluation are compiled
without extracting or replacing their implementation. Only the two
`javax.inject` annotations are stubbed.

| JUnit class | Passed |
| --- | ---: |
| `MemoryRecallSafetyTest` | 5 |
| `MemoryMeaningBehaviorTest` | 18 |
| `MemorySelectionTest` | 3 |
| Total | 26 |

Compilation and test execution both returned exit 0. Every copied compilation
input matches the corresponding current source hash; those source hashes were
unchanged after execution. The receipt retains exact commands, input hashes,
dependency hashes, annotation-port contents, test names, and log hashes.

The bounded compiler heap is 600 MiB and the test heap is 256 MiB, matching the
original portable harness. The current pinned dependencies use Kotlin 2.4.20
and JUnit 4.13.2. The receipt explicitly records the annotation-jar difference
from the historical classpath. No Gradle or full Android build was started;
the 8960 MiB full-Android admission requirement is unchanged.

## Qualification limits

This execution does not qualify Android `FactVaultRepository` persistence or
dispatch, Room, device execution, live embedding backends, native similarity
quality, or release acceptance. It does not use the newer token-specific test
suite as a substitute for the original broader memory scope.

The existing five requirement mappings, implementation states, and qualification
states are unchanged. Only `continuation-memory` points to this new receipt and
its actually compiled source hashes.

`source-audit.json` checks all 17 registered evidence entries and all 156 declared
source bindings, including their corresponding receipt bindings. The sole stale
binding before this rerun was `MemoryLearning.kt`; none remain afterward. The
other 16 evidence entries were checked for source freshness, not re-executed.

## Reproduction

Run `run_memory.py` with `--dependencies` pointing to the pinned JVM dependency
directory containing `pinned-sha256.json`, and `--work` pointing to a new empty
path. The harness refuses an existing work directory so old class files cannot
establish a pass. Use `--evidence` to preserve a subsequent run separately.

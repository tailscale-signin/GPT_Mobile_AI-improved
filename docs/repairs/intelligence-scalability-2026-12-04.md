# Intelligence scalability and stability implementation — 2026-12-04

## Accepted scope and concurrent work

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. PR: #2651, `feature/windows-native-benchmark-kit` into `main`.
The original review examined `58c69383389d2959dc7bebec9b4a908e3b9d4a40`. Implementation began on `ba5163df48b0c56cdeb9f379b61071094596e6eb`. Concurrent benchmark fix `96fad32076c7579b0cebcc09df4acb6da6bf4a61` and Gateway/intelligence upgrade `c14507b4d44b5db5c7531a7ffe246ce0459df824`, ancestor-cgroup correction `de919fc2dea21dd3db9f2a49b78edb560d904d66`, and benchmark/nested-admission correction `bb275dc46789db63b4c61fe3337aa5a128704f9f` and native compiler-headroom correction `9b4027eea533d24266678b72e25eda546da5a6b9` are preserved in the integration history. No force push is authorized by this scope.

The user authorized all ten reviewed features, draft PR submission, merge after green verification, and publication after green main verification. This document records implementation boundaries; the task JSON and GitHub receipts record qualification/publication state.

## Implemented features

| # | Feature | Production behavior | Qualification focus |
|---|---|---|---|
| 1 | Incremental execution journals and isolated recovery | Android stores sequenced fsynced deltas with atomic head receipts and periodic snapshots; research navigation selects canonical task records and quarantines corruption. Gateway progress transactions update deltas and readers use independent WAL snapshots. | Torn/lost tails, interrupted publication, original invocation/delivery proof, unknown writes, independent readers, selected-chat work |
| 2 | Separate scheduling lanes | Trusted tool aliases and endpoint families receive independent congestion feedback under profile and process caps. Recovery work waits without filling the shared executor; status/cancel/auth use reserved control capacity. | Semantic errors do not throttle healthy lanes; cancellation does not retire a live physical worker; backlog leaves controls responsive |
| 3 | Memory reservations | Parsing/index/catalog/replay working sets reserve weighted Java heap capacity and share native headroom. Gateway reserves host buffers and exact qualified backend allocations with fresh domain observations; unknown allocation remains explicit and serial. | No invented KV from JSON byte length; loaded resident bytes are not allocated per request; stale/new requirements cannot bypass admission; leases survive cancellation until completion |
| 4 | Lazy phone graph queries | Digest-bound node/edge pages and symbol/trigram/adjacency postings narrow supported queries before shard decoding. Missing, changed or unsupported indexes fall back to canonical graph execution. | Exact ordering, cursors, result/provenance parity; raw blob and preparation progress invalidation; bounded page work |
| 5 | Incremental replay preparation | A bounded per-run index reuses immutable measurements, fingerprints, relevance and exact projections, keyed by budgets, delivery proofs and required controls. | Appending indexes only new evidence; mutated backing data invalidates; final serializer and source delivery remain authoritative |
| 6 | Compiled tool contracts | Android and Gateway compile owned bounded contracts, resolve acyclic local references, precompile a restricted regex dialect, validate numeric/boolean semantics consistently, and retain rejected catalog declarations with an explicit reason. | Shared differential fixtures; mutation of caller-backed schema containers; total-work limits; adversarial regexes; compiled-plan reuse; validator provenance covers both implementation files |
| 7 | Incremental persistent catalogs | Immutable declaration bodies back atomic versioned manifests; source epochs validate bounded warm caches. Authenticated list-change notifications fence stale discovery, invalidate only the affected source and preserve TTL fallback. | Real SQLite migration, two generations, corrupt-copy recovery, 2,048-contract warm reads, one-change writes, authority retention and actual modern/legacy MCP notifications |
| 8 | Durable aggregate retry allowance | Per-task operation identity and physical read targets retain retry usage, absolute deadlines and server cooldowns across HTTP retry, tool recovery and process reconstruction. Unknown writes retain their existing reconciliation fence. | Interrupted requests, body delivery vs headers, continuation debt, long Retry-After, local rejection, task deletion, conservative dispatch proof |
| 9 | Shared event-driven observation | Bounded indexed cursor reads and post-commit notifications drive SSE. Shared Android observation renews from its accepted cursor with retry/backoff and polling fallback. | Gap/generation evidence, terminal same-cursor envelope, reconnect, independent cancellation, subscription capacity before headers |
| 10 | Streaming archives and reclaimable terminal history | Authenticated chunked archives stream through private disk snapshots. Explicit offline compaction verifies exact archived revisions and retains authenticated cold read-through, evidence pins and operation tombstones. | Large backup bounded allocation; process exit before descriptor commit; wrong/missing bytes/keys; cold portability; unchanged uncertain operations |

## Verification evidence and limits

The original orchestration repair note records 111 Kotlin/JUnit cases; the integrated source-bound run passed 181 cases with 34 shared schema fixtures and verified 126 source identities. The final retrieval suites passed 29 catalog/coordinator, 17 graph/topology, 9 actual MCP transport, and 7 availability/output/elicitation cases. The Gateway repair note records overlapping broad v14 and focused journal/archive/observation suites; these counts must not be summed as distinct tests. Root compiler/validator/heap/retry tests and shared Python/Kotlin dialect fixtures are part of the integrated gate.

The final frozen Gateway run covered 179 Python suites with 2,518 tests reported, 44 environment skips and seven passing browser tests. Its sole failure was an embedded memory-probe/source byte mismatch, resolved by preserving concurrent commit `0327faced9a0280d57aa2582f92a8008655d8c16` and passing all eleven workspace-profile tests. Final ownership, graph-index and engineering follow-up scopes passed 128 cases; all five shutdown ownership regressions passed. A subsequent complete canonical Gateway run passed all 179 suites: 2,475 Python tests passed, 44 environment-specific tests skipped, and all seven browser tests passed. All 603 recorded Gateway files remained unchanged throughout the run. That run predates the later adaptive-evidence integration; its focused follow-up is recorded below and hosted exact-head qualification remains required. Actual cross-process tests retain ownership through cancelled finalizers, nested lifecycle cleanup and a graph heartbeat that outlives its coordinator; a late heartbeat cannot revive an interrupted lease.

Measured work assertions include one initial snapshot plus 81 transition frames for forty completed calls, one canonical task decode for a selected chat after a 48-task index migration, one newly indexed result when an 80-result replay grows, and zero full inventory decodes on a qualified warm read. These are operation-count assertions on controlled fixtures, not claimed handset latency improvements.

A 541,986,816-byte SQLite database was backed up and verified with a 3,165,105-byte peak in traced Python allocations. This is not process RSS, GPU memory, Windows-device or Android-device qualification.

Host JVM suites use explicitly declared Android/DI boundary ports. Full Android/Robolectric, native smoke, Windows package and exact-source hosted CI remain release gates. The local full build memory guard remains unchanged; this environment's available RAM does not satisfy its required admission floor.

Qualified memory profiles are exact runtime/model observations. Unreported backend allocation is not inferred from model weight size, parameter count, host RAM or JSON bytes. Active reservations remain conservative alongside fresh OS availability, so throughput is not claimed from reservation arithmetic alone. Unsupported device telemetry remains unknown.

Cold compaction requires a stopped Gateway and a verified encrypted archive. It reclaims hot SQLite pages and admission capacity; cold records, keys and backups still occupy disk. No automated deletion of unknown outcomes, pinned evidence, archive keys or orphan cold files is introduced.

## Concurrent durable recovery integration

Concurrent diagnostic/recovery upgrade `cd37a9a44d1da161d4e7a12b6ba73f4dc24d579a` and owned-route/compact-export correction `94cf1da65e46d116276eb7d3384294c56306b54b` are preserved. The combined implementation journals consumed-round ownership, reopens the exact retained retry operation after canonical argument correction, and accepts only the originally recorded graph route recipe. Missing or mismatched recovery identity fails closed; a wake cannot reset retry debt, cooldown or its absolute deadline.

Conditional preparation and exclusive diagnostic capture share weighted reservations and fresh native headroom. Query-cache v3 identity includes preparation ordering/focus; wrapped TLS, cancellation and incomplete error causes cannot trigger a native read fallback.

The merged source-bound orchestration suite passed 219 cases with 148 verified source identities and 34 shared fixtures. The complementary suites passed 13 heap/preparation cases under each of 256 MiB and 512 MiB, 18 graph cases, nine warmup/priority cases, 16 fallback cases and five compact-export cases under each heap mode. These counts overlap earlier scopes. Full runner/budget/wait-store and Gateway submission routing remain part of canonical Android CI.

## Concurrent adaptive evidence integration

Concurrent adaptive evidence changes at `3d9c50172aa99f7a0824c1318623a6d8644397f0` and result-envelope/test corrections at `ec5f0081f4adb5a054d3f9df0bffd4baaa76abc3` are preserved. The encrypted-state table guard includes both cold-history tables and the new workspace evidence index. A lost-key regression verifies that retained index ciphertext prevents replacement-key creation and remains readable only after restoring the original key. The focused Gateway integration passed 154 tests, 32 HTTP tests and package integrity for all 608 files.

A recovered automatic source read must retain its synthesis boundary. The review-wave classifier now follows the exact task-bound deterministic wake and source receipt only when tool identity, arguments and trusted eligible receipts agree. Foreign or changed identities cannot establish that ancestry. The new regression failed before the fix; all 14 focused wave/source-hint checks pass afterward. Full session and runner execution remain part of hosted Android qualification.

The current envelope integration passed 221 source-bound JVM cases with 155 verified source identities and all compiled slices and shared fixtures matching `b4e7b0ccc7432f4e0527e976e1cded1fa8232a45`. This expands the earlier 219-case suite with the complete current envelope/projection/contract classes and upstream envelope regressions. The model-facing result omits the internal contract chain while the full retained event and journal receipt remain intact. The bounded early Android selectors from concurrent commit `9185e8ba162ab96161c584a69bca55afca05e5f3` are preserved.

## Retained logical-call charge after recovery refusal

Concurrent revisions through `b4df501b2fc9402c36fc4cd1218816ffbd828a50` are preserved, including restored counters, nested scheduling, recovery indexes, cold-history consumers and lost-snapshot journal guards. A further source-bound regression showed that a resumed read ending in a local retry refusal could overwrite an earlier interrupted claim with its current `dispatched=false` result and refund one logical call on the next restart.

The checkpoint now records the interrupted claim before replaying a read. That historical charge survives the retained result, journal replay, snapshot compaction and explicit budget-retry preparation. The current attempt's dispatch receipt remains unchanged. A fresh, proven pre-dispatch refusal still costs zero calls and can use the existing explicit retry path. The new marker cannot be accepted without its original started claim, and an interrupted claim cannot be reopened as a never-dispatched call.

The merged production-source suite passes 236 cases with 155 source hashes, 53 compiled slices and its shared fixture verified. Three supplemental capacity/restart cases pass. The unmodified-source negative control has exactly two targeted failures among twelve journal cases; the fresh-refusal control passes. Full AgentRunner assertions are added for hosted Android execution and are not claimed as portable-runner qualification. The new cold-history suite separately passes 22 cases and the canonical Gateway manifest verifies 609 files; exact-head hosted and publication checks remain required.

## Windows fixture portability qualification

Hosted Gateway validation at `5c6e5bcd74316600011674f0b8a2288143e8a307` exposed Windows-specific fixture failures. SQLite connection context managers committed or rolled back transactions but did not close their handles, so temporary database cleanup failed with `WinError 32`. The shared contract fixture also depended on the platform's default text encoding.

The four affected test modules now explicitly close their SQLite connections while retaining their transaction contexts, and read the shared Unicode contract fixture as UTF-8. Concurrent fixture and manifest fixes through `e165371b1405b7e69a2bd40d45c37ae1bc19e68e` are preserved; the additional journal-trigger fixture closes its remaining connection. The reconciled focused host run passes all 47 cases. A separate control retains every SQLite connection from the ten affected cases: the original fixtures leave 20 of 126 handles open, while the repaired fixtures leave none open without relying on garbage collection. A simulated CP1252 default reproduces the old fixture-decoding failure and accepts the explicit UTF-8 repair. Production behavior and workflow requirements are unchanged by these fixture repairs; actual Windows and complete exact-head hosted qualification remain required.

## Packaged chat method size

The same hosted UI Review APK reported `ChatScreenContent` at 16,767 DEX code units, exceeding the existing 16,383-unit ART gate. Its model-settings dialog composition is extracted into a private composable in the same file, still called inside the original dialog-open condition. Parent saveable state and the location permission launcher retain their ownership; the helper forwards the original inputs and permission request callback. The moved body is source-equivalent after that callback substitution, and changed-file Kotlin formatting passes. These source checks do not establish runtime UI behavior or the resulting DEX size. Android compilation, the relevant instrumented settings behavior and the unchanged packaged-method gate remain hosted qualification requirements.

## Release sequence

1. Reconcile the live PR head using a non-forced expected-head update.
2. Run required verification against the resulting PR commit; do not accept missing, skipped, cancelled or failed required jobs as green.
3. Merge the qualified head and verify the actual resulting main commit.
4. Verify signed Android and paired Gateway publication, tag targets, asset completeness and downloaded publication evidence before marking the task published.

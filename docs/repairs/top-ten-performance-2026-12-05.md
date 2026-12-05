# Ten product and performance improvements — 2026-12-05

## Authorized delivery

Implement the ten recommendations from the repository review on the current PR branch, preserve concurrent changes, keep PR #2651 in draft during qualification, merge only after current-head checks succeed, then publish only after main qualifies. The implementation began at `cd37a9a44d1da161d4e7a12b6ba73f4dc24d579a`; concurrent commits `94cf1da65e46d116276eb7d3384294c56306b54b` and `3d9c50172aa99f7a0824c1318623a6d8644397f0` were subsequently integrated; further Android regression and intelligence upgrades through `e1035bbd44d6d478704c9b35f7158ece75a83589` were preserved before final validation. The release base remains `6435462ac6f306d63b720205a9f2aafc33de1e4d`.

## Implementation and acceptance boundaries

1. **Search**: literal title matching, encrypted indexed conversation/Combined/archive search, bounded result pages, snippets, exact source navigation, transactional invalidation and deletion, and incremental archive indexing.
2. **Transcript**: bounded bidirectional windows with stable navigation, a separate live overlay, and item-level streaming state rather than repeated grouping of retained history.
3. **Voice ownership**: cancellation-aware queued preparation, stale-work rejection at actual native entry, and explicit ownership through cancellation, retirement and quarantine. Uninterruptible native construction must retain its resource owner; cancellation cannot pretend the native handle is gone.
4. **Tool retention**: shared reads retain at most 32 idle results, at most 1 MiB per result and 8 MiB per broker. A conservative UTF-16/object charge includes result, retained/trace content, JSON metadata, provenance and references without serializing copies. Oversized results still reach subscribers. Idle LRU eviction and application memory callbacks preserve active subscribers and wait for final native/network cleanup.
5. **Startup**: database restore, migration, interruption/recovery journals, credential maintenance and durable queue ownership remain required. Local-model reconciliation and download scheduling have independent status/retry ownership. Model loads, transfers, imports and deletes await their feature; remote chat/navigation can proceed after core recovery. Optional preparation does not turn a recovery failure into success.
6. **Repository ranking**: per-blob symbol/documentation frequencies are retained with the encrypted catalog. A scoped persistent BM25F corpus stores postings, lengths and document fingerprints; changes update affected records and postings. Warm scoring traverses matching postings and feature/path boosts. Restored indexes reconcile against the currently admitted immutable tree and metadata. The index is bounded to 160,000 postings and 16 MiB estimated memory, with 24 MiB aggregate retained cache. A visible full bounded-scan fallback preserves recall above capacity. Ranking explanations retain immutable source identity and do not claim source loading or authority.
7. **Profiles**: real unminified profile generation is separate from optimized measurement and release consumption. Source manifests, profile hashes and packaged-profile checks must agree before a distribution release can qualify.
8. **Benchmark retest**: Quick retest reuses only an exact compatible recent full-setup proof, repeats fresh canaries/probes and all scored tasks, and records reuse provenance. Expired, imported, changed or failed setup cannot qualify through stale proof. Unknown remote serving revisions remain provisional and excluded from strict comparisons.
9. **Workload presets**: Fast conversation, Long spoken replies, Battery saving and Balanced use compatible measured evidence, sustained/energy requirements and explicit runtime/backend identity. Unsupported or unmeasured choices remain ineligible; no automatic fallback may counterfeit an explicit processor choice.
10. **Ownership extraction**: conversation history/search, transcript projection, native preparation, benchmark readiness, startup recovery, feature preparation, payload accounting and repository ranking each have focused owners. Existing durable recovery and cancellation boundaries remain intact.

## Validation

- Root production-source JVM slice: 29 tests passed, covering shared read/coalescing/cancellation/byte pressure, core and feature startup ownership, exact BM25F equivalence, changed/deleted records, persisted postings and corpus integrity, stale-field rejection and account isolation.
- Conversation production-source host suite: 35 tests passed, including actual SQLite index/counter/FTS queries, bounded archive hashing, answer identity navigation, bounded paging and invalidation flow. Full Room/SQLCipher/Compose and the added ViewModel integration cases remain hosted qualification.
- Voice production-source suites: 196 tests passed (81 policy/health/export, 52 native ownership, 63 benchmark/workload/energy), including 18 added behavior regressions.
- Benchmark production-source host suite: 58 tests passed; profile/delivery Python subset: 61 tests passed. Full Room transactions and actual device profile generation remain hosted qualification.
- Admission integration: 36 focused JVM tests passed, including actual reservation retirement, exact retry boundary, unknown memory and legacy receipt/export compatibility. Admission, exception, stored receipt and retry backoff now share the captured effective memory budget.
- Canonical fast validation at the integrated search/benchmark checkpoint: 1,224 Python tests passed with seven conditional skips, 2,622 literal regex patterns checked with zero errors, and resource preflight passed.
- Canonical fast validation before final integration: 1,213 Python tests passed with seven conditional skips; regex, resources, CI policy and generated-reference checks passed.
- The local complete Android compile admission returned `UNKNOWN`: the host had less than the required 8,960 MiB verified RAM/cgroup headroom and complete cgroup ancestry was unavailable. The gate was preserved and no full Android build was started locally.
- Host ports isolate Android/domain contracts and use an in-memory repository-state port; this is not qualification of Android encryption, Room, Compose, Hilt, native runtime, physical devices or a signed package.
- Integrated source validation, exact-head hosted checks, main checks and publication receipts are recorded in the task checkpoint as they complete. Source implementation and scoped host tests do not imply release publication.

## Measurement limits

No physical-device speedup, battery saving, speech accuracy, GPU/NPU execution or model-answer-quality improvement is asserted from source changes alone. The delivered benchmarks/profile pipeline must produce fresh measurements on the exact candidate and relevant devices. Existing scoped-release limitations continue to apply.

## Reference navigation budget

The active generated feature map reached its existing 512 KiB reader bound. Uniquely referenced auxiliary source/test links after each feature’s first eight entries were moved into the existing exact-identity navigation archive only when byte-identical to the starting head. References changed by subsequent concurrent commits were restored to the active map. Every feature, routing entry, positive/negative fixture, invariant, validation command, source file and current/concurrent change remains intact. The compact active map remains within its unchanged bound.

## First hosted integration follow-up

The initial delivery at `e21b9c0d5b172c85e7ff47467379e73b6c22f631` matched the locally validated source tree. CodeQL production compilation then exposed three unresolved accepted-turn navigation calls. The concurrent repair in `ac024e657050c23dc55b74b5637a2c788d19505c` restored direct navigation calls; the follow-up guards those calls to preserve the prior behavior of an already-current expanded tail. Two real accepted-persistence/coordinator tests cover a 120-turn historical window returning to the latest 40 and a 120-turn current window retaining its expansion. They remain pending Android execution. Further concurrent scanner, MCP, evidence and review-wave repairs through `e0f8efd07948c8fe5767bc772c42c6c896aa8fa0` are preserved. Cancelled runs on replaced heads are diagnostic evidence only.

The combined follow-up passed the canonical fast gate (1,224 tests reported, seven conditional skips) and 30 source-host cache/startup/ranking regressions, including the concurrent cache freshness correction. The new accepted-turn Android tests remain selected for the full hosted unit suite; host results do not establish their execution.

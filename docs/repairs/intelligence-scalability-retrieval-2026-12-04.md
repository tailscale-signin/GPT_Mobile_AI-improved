# Repository graph and tool inventory scalability

Implementation scope: features 4 and 7 from the intelligence architecture review,
based on PR #2651 at `ba5163df48b0c56cdeb9f379b61071094596e6eb` and the shared
implementation scope commit `a0d6b089d00fd9c65d179be5d781cc03425ac5e1`.

## Phone graph queries

`PhoneGraphQueryIndex` adds a disposable persistent index to the existing
`GitHubRepositorySession.repositoryMap` path. A warm literal search, symbol lookup,
or caller/callee query reads postings and the necessary 128-row node/edge pages
before considering full shard deserialization. Canonical ranking, independent
node/edge cursors, source evidence, field projections, and byte-budget renderers
remain shared with `PhoneRepositoryGraph` and `PhoneGraphQueryPage`.

The key includes account, connection, repository/ref/commit/tree, the observed tree,
parser version, qualification paths, raw blob and parsed shard presence, and the
prepared-through checkpoint. Newly cached raw source cannot be hidden by an older
index. The checkpoint also invalidates stale retry/processing metadata. Every page
is content addressed and checked on use; the manifest is written last. Storage
uses the existing encrypted `phone-graph:` source-index tier and its quotas.

Short, fuzzy, or expanded natural-language searches and other map operations keep
the canonical path. Missing, corrupt, old, or unreadable index pages also fall back.
Index construction is bounded by node, edge, posting and serialized-byte limits,
the original read deadline, and weighted `JavaHeapWorkGate` admission. A failed
optional cache write cannot replace the source-derived result. Warm lookups do not
acquire a parsing permit. They still inspect the current immutable tree and source
inventory; this is not a constant-time repository snapshot lookup.

The deterministic 10,000-node regression finds one distinct target while decoding
at most one 128-row node page, no edge rows, and at most 12 index pages. Other tests
compare results and cursor behavior with the canonical engine, exercise filters,
restart/account/connection isolation, source coverage changes, and corrupt pages.
The session regression covers raw source arriving after a tree-only index exists.

## Persistent tool inventories

`ProfileToolInventoryStorage` migrates the encrypted inventory databases from v1
to v2. Full declaration bodies are shared by content digest; two generation
manifests contain ordered digest references. A changed contract adds its body,
unchanged contracts reuse their records, and removal replaces only the complete
generation manifest. The independent recovery database remains. Migration retains
legacy bodies verbatim, preserving checksum failures instead of accepting corrupt
legacy generations as valid data.

A bounded cache retains verified decoded inventories. SQLite source-epoch triggers
and the schema cookie invalidate it for another connection's writes, declaration
corruption, or dropped tables. Ordinary warm reads check this small identity and
do not decode, hash, or compile every schema again. Health events and changes to an
unrelated connection do not invalidate the current source's cache. Large catalogs
that exceed the warm-memory allowance can be read cold; the cache does not grow
without bound.

Refresh publication retains at most eight authorities per profile/source and
applies a 64 MiB declaration payload quota per database, protecting the current
publication and active refreshes. Unreferenced declaration bodies and retired
authority history are collected. These are disposable metadata limits, not
execution receipt eviction. SQLite can reuse freed pages; the limit does not
claim to shrink an existing database file immediately.

External input/output schemas compile during discovery under the shared bounded
schema dialect. Unsupported entries remain in the complete inventory with a
persisted `unavailableReason` and dialect marker. The inventory view and export
show that reason and exclude it from verified availability. Legacy entries obtain
this derived observation on cold restore; warm reads do not compile again. Current
execution admission remains responsible for the full live contract and grants.
Encoding, cold decode, publication, schema admission and history comparison use
the Java heap work gate; a warm lookup stays outside it.

## Source notifications

The legacy SDK's typed `ToolListChangedNotification` handler and valid modern SSE
`notifications/tools/list_changed` frames invalidate only the affected live
configuration. The manager removes its warm readiness/catalog state, expires the
profile inventories, and invalidates the saved MCP manifest. Source revisions
fence an in-flight listing, including the publication and persistence boundaries.
A rejected old generation does not open the endpoint failure circuit. A changed
configuration ignores an older transport's notification. The existing TTL and
version probe remain fallback mechanisms when no notification arrives.

Notifications are invalidation hints. They do not supply schemas, change grants,
authorize tools, repeat tool calls, or erase completed execution results. Disk
restore is suppressed while a saved catalog is known to be invalidated. Persistence
checks that its generation is still current before publishing its manifest.

## Validation evidence and limits

- Complete production graph/parser/index/store/paging sources plus the index and
  existing query-resolution suites: **16 tests passed** in scoped JVM execution.
- Complete inventory registry/storage/model/change/fingerprint sources and the
  expanded instrumentation test class: **19 tests passed** against real SQLite
  JDBC 3.50.2.0, including foreign keys and transactional migration. A 2,048-tool
  catalog performs 32 repeated warm reads without additional schema decoding;
  changing one contract writes one declaration per database copy.
- Complete `McpClientManager`, modern transport, legacy response observation,
  readiness/persistence and connectivity/framing helpers, real Ktor MockEngine and
  MCP Kotlin SDK 0.15.0: **9 tests passed**. These cover actual modern/legacy
  notification frames, independent connections, obsolete configurations,
  invalidation during listing, and invalidation during manifest persistence.
- Scoped compilers use a 768 MiB heap; test runners use 512 MiB. The repository's
  Gradle memory and configuration-cache policies are unchanged. Changed Kotlin
  sources pass ktlint 1.3.1 and `git diff --check`.

The scoped host runs use explicit Android/DI and external service boundary ports.
They do not qualify Android SQLCipher/keystore behavior, Hilt generation, UI
composition, privacy/credential policy, or a device runtime. The graph session
regression requires the integrated JVM/Android build. Canonical required checks
and exact-head merge/release qualification belong to the parent implementation
task; these scoped results are not substitutes for those gates.

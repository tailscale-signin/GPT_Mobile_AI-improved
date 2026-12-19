# Gateway 20 and Intelligence Engine 10 implementation review

December 12, 2026 · PR #2651 · starting revision `ad22424928c818db8c4dcda540ebd6a1867128d6`

The [architecture ledger](../architecture/gateway-20-intelligence-10.json) now identifies implementations for 297 of 400 requirements. The remaining 103 are partial. The 34 changes below advance implementation status. They confer no release authority.

| Area | Requirements advanced | What changed |
| --- | --- | --- |
| CI diagnosis | X06, X10 | Select the first actionable step, check job, attempt and revision, and require a read of the implicated source before supplying a repair location. |
| Operations and timing | H09, K10, AG02, AG03, AG05, AG10 | Attribute physical calls to the owning job and expose paginated, bounded timings. An interrupted request intent remains unresolved. A checkpoint write measurement excludes database commit time. |
| Fixture authorization | AH03 | Check the approved test repository, actor, permissions, resource ownership, route and payload again before writes and cleanup. |
| Repository analysis | N04, N07, O01, O06 | Index symbol and module lookups, preserve ambiguous imports, record both endpoint blobs, and verify language-server locations against checkout bytes and UTF-16 positions on POSIX. |
| Recovery | J01, J05, J08, W08 | Distinguish recovery causes, reject retries after uncertain writes and stop loops that only change attempt metadata. |
| Planning | R01, U01 | Require a planner to cite inspected paths and cover scoped acceptance criteria with an acyclic proposal. Parent acceptance and publication remain separate. |
| Host benchmarks | W07, AD10, AH05, AH07, AH08, AH09 | Run matched scan and index trials, generated patch checks, interrupted claim recovery and concurrent worker waves in the discovered Gateway test suite. |
| Pagination | I06, L01, L03, L06, L08, L10 | Share coverage logic between interactive and scheduled REST reads. Reopen encrypted PR filename pages only after validating the target and a fresh first page. |
| Tool identity and caching | E09, M02, M05 | Separate facades with different schemas, authority or effects. Accept only unambiguous, endpoint-specific revision selectors for immutable reads. Recheck the active scope before returning data. |

## Interpreting the evidence

- 256 requirements link to at least one host record. Of these, 248 link to a record whose declared inputs still match this checkout. That includes 207 of the 297 identified implementations.
- Of 756 records, 684 match the declared inputs. The other 72 are historical Kotlin records. Counts can overlap across suites and requirements.
- The [requalification logs](evidence/gateway20-requalification-2026-12-12/) cover 455 distinct Python tests across 457 earlier records. The [scope checks](evidence/gateway20-read-scope-2026-12-12/host.json) reran affected cases after the dispatch changes. The [manifest check](evidence/gateway20-manifest-source-2026-12-12/host.json) reran rollback coverage after package regeneration.
- The [offline benchmark](evidence/gateway20-graph-execution-2026-12-12/regression.json) checked 1,200 relationships in 2,400 generated source files and compared 123 identical lookup requests in three paired trials. The 64 patch cases verify exact bytes and stale rejection. They do not measure a live model's ability to discover a repair.
- The [collection tests](evidence/gateway20-inventory-chain-2026-12-12/host.json) exercised 3,000 records in each of five fixture inventories and a 2,305-file interruption. Terminal pagination describes what was observed and cannot guarantee an atomic snapshot of a moving collection. The PR file collector spends an additional revision read before persisting each new private page after the first.
- The [packaged restart check](evidence/gateway20-graph-execution-2026-12-12/continuity.json) passed 12 checks with real HTTP and SQLite, using loopback GitHub and inference substitutes. Its recorded package hash identifies the earlier build in this review.

## Release boundary

The ledger retains 11 previously recorded passes out of 18 scenarios. Android termination, thousands of check contexts, concurrent branch updates, lost mutation responses, quota exhaustion, original-task continuation and untrusted repository instructions remain unqualified end to end. All recorded outcomes must match the final candidate before publication. Live provider access, installed Windows behavior, physical Android recovery, real container execution and signed publication were not established by the host checks.

Run `python scripts/check_gateway_generation.py --require-release-qualification` on the final candidate. The gate remains closed for this review.

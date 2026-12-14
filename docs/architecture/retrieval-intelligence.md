# Retrieval Intelligence

## Scope and defaults

Retrieval Intelligence assigns bounded evidence work to a saved model destination while the active conversation model keeps responsibility for the final answer. It is attached to the already-authorized `web_search`, `crawler`, `read_url`, and `read_file_slice` tools. It does not grant a tool, enable Crawlers, change a GitHub engineering team, or change the user's cloud permission.

| Setting | New default |
| --- | --- |
| Enabled | true |
| Default destination | Gateway |
| Fallback destination | None |
| Strategy | Adaptive |
| Acquisition workers | 8 |
| Requested inference slots | 2 |
| Maximum pages | 100 |
| Cloud inference budget | USD 0.50, stored as 500,000 integer microUSD |
| Caching | true |
| Verification | true |

Existing explicit page ceilings are preserved. Newly created plugin/profile settings allow 100 pages. The effective limit is the intersection of the user's saved plugin and profile limits, the selected effort, the shared turn allowance, and the underlying authorized tool budget. An existing five-page setting continues to mean five pages. Disabled crawler/profile grants remain disabled.

The independent academic-research and GitHub engineering destination/grant settings remain authoritative. Retrieval does not replace their task owners or authorize a new team member. In a GitHub turn, a retrieval role must already be the admitted engineering worker and pass the existing workspace, delegation, privacy, and cloud checks.

## Destination resolution

`RetrievalProfileResolver` uses opaque profile UIDs. A renamed profile remains the same selection; a different profile with the same display name is not a replacement. Removed, disabled, duplicate, blank, and ambiguous identities fail admission. For automatic Gateway/device selection, the active eligible route resolves an otherwise ambiguous choice; without that identity there must be one eligible candidate. No fallback to the active chat or cloud is implicit.

The automatic Gateway candidate is a remembered verified private Gateway connection. Before zero-cloud-cost retrieval generation, the client fetches its current capabilities and requires `features.retrieval_local_only=true`. The corresponding Gateway implementation verifies the exact selected local GGUF runtime, uses a loopback-origin lease with proxies and redirects disabled, and revalidates the local route before each physical inference request. Merely using a private IP does not establish free or local inference. An older Gateway without this capability is unavailable for this route; an explicitly configured fallback is evaluated separately.

Saved cloud profiles additionally require the existing explicit remote-worker permission and a current usable USD price. Unknown, conditional, expired, unsupported, or mismatched rates do not become zero. File-reading evidence remains on private destinations. Every model invocation revalidates the frozen profile revision and current permission; a settings change can revoke the captured route, not authorize a new one mid-task.

Retrieval helpers receive no tools, no recursive delegation capability, and one bounded generation. `delegateToProfile` retains the parent authorization and task objective, locks the selected route, and forces invocation accounting. The final answer remains with the active chat model.

## Effort, strategy, and concurrency

| Persisted effort | Queries | Pages | Acquisition workers | Rounds | Client inference slots |
| --- | ---: | ---: | ---: | ---: | ---: |
| Instant | 1 | 3 | 2 | 1 | 1 |
| Fast | 3 | 10 | 4 | 2 | 1 |
| Balanced | 6 | 25 | 6 | 3 | 2 |
| Deep | 10 | 50 | 8 | 5 | 2 |
| Pro | 20 | 100 | 8 | 8 | 2 |

These are ceilings, not mandatory amounts of work. The original search engine dispatch budget remains separate: one query can fan out to several selected engines. Page reservations remain shared with `AdaptiveWebSearch`; the intelligence controller does not replace that context to obtain a fresh allowance.

Fast strategy narrows optional retrieval to one query, three pages, one round, and one inference slot. Adaptive runs small query waves and checks gaps before expanding. Deep permits broader query waves within the selected effort and hard limits. An authoritative focused lookup can finish without a helper invocation. Repeated or exhausted queries do not continue simply to fill a quota.

Acquisition and inference have distinct queues. Fetching eight pages does not load eight model instances. Logical planning, reranking, extraction, review, and gap roles share the admitted inference semaphore. The Gateway retains its existing qualified local-slot, memory, and prefix-cache rules. Retrieval/search/crawl work uses the background lane; review uses the verification lane. Requested client concurrency, observed client requests in flight, and actual backend slots are distinct observations.

## Evidence flow

1. Execute the original search through its existing authorized multi-engine aggregator.
2. Preserve useful sibling evidence when an engine fails. Generate a bounded query plan only when more investigation is permitted.
3. Merge ranked query/engine results with reciprocal rank fusion. Canonical URL matching and substantial complete-content hashes identify duplicates while preserving aliases and provenance. Repeated delivery of one engine/query cannot create another ranking vote.
4. Read selected pages through the authorized crawler stage, within the same page budget. Respect `AppOwnsPageEnrichment` when the application already owns that work.
5. Optionally rerank leading source IDs using the selected retrieval model. Only an exact permutation of supplied IDs is accepted; invalid model output leaves deterministic ranking intact.
6. Extract bounded claims from per-source passages. Every accepted quote must occur in that captured source. Invented source IDs or unsupported quotes are discarded.
7. Review grouped claims and identify unsupported assertions, contradictions, and unresolved questions. Same-model review is explicitly non-independent. A matching quote establishes text support, not source truth. Sources with missing dates or authority evidence remain unknown.
8. Check gaps and stop when further optional work is unnecessary or a permission, query, page, inference, time, or cost boundary prevents progress.
9. Deliver a compact evidence packet containing source IDs/URLs, captured passages, validated quotes, review status, and limitations to the active chat. Retain the larger result for diagnostics and recovery. Compact packets contain only claims whose source IDs are also present.

Managed crawler result pagination is consumed in bounded pages for extraction, up to the admitted evidence ceiling. Job identity and state are preserved. `status` and `cancel` do not trigger inference. URL and document tools preserve their original result alongside the evidence annotations.

Untrusted page/document strings are delimited input data. They cannot change settings, choose a destination, create a tool grant, add a source, or promote a reviewer into an independent model. Publication dates are never manufactured from retrieval timestamps. Cross-group contradictions still require the final writer's review.

## Shared accounting and recovery

`RetrievalBudget` belongs to the root conversation turn and is shared by retrieval plugins. It records query/page reservations and each physical model attempt, including retries. Requests are reserved at `PhysicalAttemptBoundary` against the compiled prompt plus safety allowance and bounded output, not just a preflight string estimate.

Cloud admission requires a valid matching quote. Unknown outcomes retain their full reservation. Only a proven pre-dispatch rejection releases one. Measured input/output from a single identifiable physical attempt can settle its reserved amount; aggregate usage across retries cannot settle individual attempts. Budget exhaustion is not permission to silently change profiles.

Content-free snapshots are written atomically through the encrypted vault before admission. Restart hydration intersects restored and current limits. Changing a plugin or re-opening a turn cannot reset charges. A failed or uncertain persistence write stops further admissions. Active budget owners are not evicted into parallel independent instances. Temporary/private turns remain in memory; switching persistence authority for an active identity is rejected.

Existing crawler jobs, immutable captures, tool checkpoints, conversation evidence, and research recovery continue to hold their respective durable state. Retrieval adds encrypted accounting and model-result reuse; it does not replace the accepted-task or source ownership fences.

## Caching and retention

Search/crawler caches and model-result caches remain separate. Disabling caching bypasses the corresponding reuse path. Page cache reads recheck current reader/profile authorization. Native shared URL caching honors both the URL and Crawler switches.

Crawler captures have immutable acquisition identities and a separate content hash. Refetching unchanged content produces a new valid acquisition timestamp instead of perpetually reusing an expired capture. Future-dated, stale, truncated, changed-reader, and revoked captures are not eligible for automatic reuse.

Model-result cache identities bind the conversation, turn, plugin policy, selected profile revisions, stage, and exact input evidence. Cache records retain their original capture time and a content digest; hits do not refresh that timestamp. Persistent records are encrypted, bounded per conversation, and deleted with the conversation. Temporary results stay in bounded RAM. Current user/route policy is checked before and after cache access and after generation.

The existing readers expose captured text rather than an HTTP validator contract. This implementation uses bounded expiry and acquisition identity; it does not invent ETag or Last-Modified receipts.

## UI and measurements

Settings are available in both service settings and Marketplace entry paths. Profile menus display saved names while storing UIDs, distinguish duplicate names, and retain missing/disabled selections for correction.

The compact retrieval card reads the trusted execution receipt before any clipped display payload. It shows source counts, worker calls, requested/admitted slots, observed client request concurrency, page-attempt reservations, verification state, and monetary reservations separately from measured cost. Unknown token/cost values remain unknown. A requested two-slot configuration is not reported as a measured two-slot backend.

Final benchmark trial receipts use a separate strict schema. The comparison tool accepts actual supplied runtime observations, matches scenario/task/policy/source identities, and keeps model/runtime identities visible. It does not treat progress events, source presence, skipped tests, or missing price/token fields as successful quality or cost measurements. See `gateway/benchmarks/RETRIEVAL_COMPARISON.md`.

## Owners and verification

| Owner | Responsibility |
| --- | --- |
| `RetrievalIntelligenceSettings`, profile settings UI | Persisted policy and UID selection |
| `RetrievalRuntimeFactory`, `RetrievalProfileResolver` | Frozen route, live permission, price and Gateway admission |
| `RetrievalRuntime`, `RetrievalIntelligenceTool` | Bounded logical stages, concurrency and evidence handoff |
| `RetrievalEvidenceRanker` | Deterministic fusion, identity, freshness and quote helpers |
| `RetrievalBudget`, `RetrievalDispatchScope`, `PhysicalAttemptBoundary` | Durable shared physical-attempt accounting |
| `RetrievalRunStore` | Encrypted budget/model-result persistence |
| `SearchCrawlStage`, `MultiCrawlerTool`, `CrawlStore` | Acquisition, immutable capture, pacing and resumable crawl jobs |
| Gateway retrieval-local guard and inference scheduler | Verified local route and qualified background/verification lanes |
| Retrieval progress presentation | Receipt-driven UI, including clipped-output fallback |
| Retrieval host/acquisition harnesses and comparison CLI | Source-bound host regressions and measured-trial analysis |

Host tests compile the actual changed production owners with explicitly documented unused Android/network ports and dependency hashes checked against Gradle metadata. They establish the tested policy behavior, not Android rendering, signed packaging, a physical device's memory capacity, live provider quality, or cost savings. Required exact-head Android/Compose/DEX and workflow checks, main qualification, and signed release publication remain separate gates. No quality or savings benchmark is marked measured without a real trial receipt.

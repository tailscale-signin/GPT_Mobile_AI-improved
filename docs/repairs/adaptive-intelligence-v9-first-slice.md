# Adaptive Intelligence Engine 9.0 — first implementation slice

Base PR head: `24a8c26b6ff6dbf11444c3023c961061ff24a76a`. This is not a claim that all 150 items are implemented.

## Changed behavior

- A1/A3/A10, K104/K108: an implicit, self-contained status lookup may receive a qualified answer only about a confidently known, widely documented historical death of a public figure when search fails. The packet and writer now share one contract. Explicit verification, changing current facts, compound requests, follow-ups and attachments stay source-required. Reconciliation still blocks replay.
- O142: fallback delivery is marked as unassessed question resolution; a delivered limitation is not factual verification. Retained source count uses the selected sources.
- D31/D32/D33/D39 and L116/L117: PRO delivery and evidence review instructions preserve materially relevant supported findings, add distinct context, distinguish allegations and use useful supported timelines. This is prompt integration, not proof of increased information yield.
- J97/J98/O147: advisory output limits and content filtering now have distinct diagnostic reasons. Truncated output is still rejected; automatic continuation is not implemented.
- Added narrow fallback and existing truncation regression assertions; refreshed source-bound inventory and feature references.

## Qualification

A focused Kotlin host harness compiled the exact SearchTaskRecovery.kt source (SHA-256 ad28fda0f14278839488fbc108a00fea87525173ec0e28f0ce9551fb4b58b26e) with stubbed tool-result boundary; ten assertions passed. The full Android unit tests, generated-reference check, device and live-provider qualification have not been run in this environment. The host harness does not qualify the actual search or model runtime.

## 150-item checklist — status by original range

Each range denotes ten original roadmap items. Existing mechanisms are observed in inspected source, not certified complete. All items require individual end-to-end qualification.

| Range | Area | Current status |
|---|---|---|
| 1–10 | Instant | Partial; qualified fallback implemented; speed and provider-failure behavior unqualified |
| 11–20 | FAST/Balanced | Existing adaptive policies; full audit pending |
| 21–30 | Deep | Existing research planning; full audit pending |
| 31–40 | PRO | Partial; improved synthesis guidance; unique-findings benchmark pending |
| 41–50 | Search | Existing health, admission, failover and dedup owners; full audit pending |
| 51–60 | Crawler | Existing bounded page enrichment; full audit pending |
| 61–70 | Evidence | Existing scoped cache and freshness; full audit pending |
| 71–80 | Routing | Existing immutable effort policies; full audit pending |
| 81–90 | Delivery | Existing conditional PRO streaming; full audit pending |
| 91–100 | Tokens/models | Partial; precise advisory-limit diagnostics; full review recovery pending |
| 101–110 | Reliability | Partial; qualified synthesis preserves reconciliation boundary |
| 111–120 | Accuracy | Partial; qualified historical fallback and evidence-review guidance |
| 121–130 | Visuals | Not audited |
| 131–140 | Mode integration | Not audited |
| 141–150 | Benchmarks | Partial; regression assertions added; full benchmark execution pending |

No item is marked fully verified end-to-end. No release or merge is authorized by this record.

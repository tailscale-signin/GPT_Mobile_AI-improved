# Diagnostic intelligence repairs — December 14, 2026

This work tracks the forty requirements from the 14:35 diagnostic-intelligence audit on PR #2651 (`feature/windows-native-benchmark-kit`). The starting branch revision is `ae8cddcb582ab8cd9d17234403a8404e27a418f9`; the requested repository is `tailscale-signin/GPT_Mobile_AI-improved`.

The uploaded log is not committed. Its identity is SHA-256 `9f09aa99202408c3c279d7570788d50569243a36e231e9178e9d940bc32c2fe6`. Regression cases use synthetic identities and payloads. The complete forty-item requirement, source, test and qualification map is [the task ledger](diagnostic-intelligence-2026-12-14-1435-task.json). Existing working task contracts, verification, delivery and release owners are retained and explicitly distinguished from new implementation.

Concurrent commits `6679ffc` and `c4a0bc9` were integrated without overwriting the other worker's changes. The latter integration parent is `c4a0bc99ff4f8fb1664566762ea2ec352a669daa`. Both affected benchmark host suites were rerun successfully against that integration.

The runtime navigation manifest was already within 103 bytes of its 512 KiB cap. New owners remain directly indexed. Ninety unchanged auxiliary references, beyond each feature's first twelve candidates, moved to the existing revision-bound navigation archive. Every route entry, positive/negative fixture, changed source and concurrently integrated source remains directly indexed. All referenced code/tests remain in place, their archived blob/SHA-256 identities are retained, and the runtime cap is unchanged. The regenerated manifest is 517,124 bytes.

## Why these repairs are needed

The capture contained 2,634 diagnostic-budget placeholders among 3,202 JSONL records. Its summary represented only 561 of 3,188 retained source occurrences. Those gaps prevented a reliable whole-session health assessment. The readable evidence also showed typed discovery timeouts, omitted numeric schema allowances, broken receipt projections and inconsistent waiting/local outcome labels. Repeated checkpoint phases and GC activity justified measuring and reducing redundant work; they did not prove a particular cache defect or a UI freeze by themselves.

Reviewing the current implementation found narrower production defects: concurrent protected reads could repeat hydration; cache-hit spans could report false; cancelled checkpoint workers could make a drain appear successful; a resumed retry scope did not narrow its retained deadline; two fallback selectors could resolve to the same inference profile; generic provider failures discarded physical HTTP boundary details; and arbitrary diagnostic text could promote the NPU qualification flag.

## Implementation decisions

### Preserve useful evidence within bounded diagnostics

Minimal typed envelopes retain event identity and omission provenance when optional formatting cannot run. Distinct admission reasons, bounded critical retention, valid receipt projections and explicit partial coverage preserve what is known without reconstructing missing private content. Typed catalog failures remain distinguishable from unresolved dependencies and eventual task outcomes. Snapshot-scoped counters and phase aggregation keep counts meaningful during concurrent export.

The critical lane has one additional bounded producer and a compact metadata ceiling. It retains terminal, dispatch, acceptance and delivery observations during ordinary producer saturation. Emergency pressure and recording headroom remain authoritative; lost records increment explicit counters. Persistence does not retry a partially completed I/O failure, fatal error or cancellation. Credential filtering also applies to metadata identifiers. Receipt projections remain whole JSON objects instead of cut strings, and harmless Boolean fields such as `checkpoint_shared_result` survive.

The summary accounts for omitted bodies, missing identities, unknown outcomes, truncation and source-range mismatches. Its observed failures remain lower bounds when coverage is partial. Even a fully exported retained file does not establish whole-session health: `wholeSessionFailureCount` stays null and `wholeSessionHealth` stays `UNKNOWN_RETAINED_EXPORT_ONLY`.

### Make planning and acquisition respect their actual limits

Schema decisions carry the numeric planning allowance, estimation method, required/admitted/omitted costs and distinct context, response and safety reserves. Required capabilities remain ahead of optional schemas. Capability knowledge, current discovery and observed execution are separate states. Discovery ownership and retry accounting stay within existing budget owners; joining shared work cannot manufacture a new deadline or allowance.

Explicit fallback policy remains authoritative. Distinct selectors that resolve to the same effective profile produce only one inference route. A retained retry operation adopts a smaller later parent deadline, and existing scopes observe the same persisted limit.

Discovery now has its own metadata HTTP ceiling, independent of logical calls, result bytes and inference attempts. The originating task owns initialization, paginated discovery and metadata retries; a joining caller cannot replace that owner. The actual send hook reserves before dispatch and rechecks the deadline after durable reservation. Local allowance refusal does not become evidence of a failed endpoint. The real pinned MCP SDK fixture verifies that a later ordinary tool call does not inherit a completed discovery's exhausted owner.

Durability follows existing ownership: GitHub task metadata counters persist in the protected tool-budget checkpoint. Ordinary task counters remain in the existing in-memory tool-budget owner; restored LocalMemory/Gateway deadlines narrow that owner. Ordinary metadata counter restoration across process death is not qualified here. Version-one checkpoints migrate without inventing historical metadata counts; unreadable version-two metadata cannot silently renew an allowance. Background preparation remains separately bounded and labelled.

### Reuse evidence safely and retain durable outcomes

Protected checkpoint hydration is coalesced through a fixed number of locks while each consumer revalidates live authorization and ciphertext generation. Cached checklist inputs and projections are bounded, detached from mutable caller containers and eligible for shared pressure eviction. Cache-hit timing now reflects actual reuse. A cancelled checkpoint writer reports its incomplete flush instead of treating worker termination as durability.

Research scheduling adapts new acquisition and inference admissions to measured pressure while preserving active owners, accepted concurrency ceilings, route selection, cloud budget and the root deadline. Constrained pressure halves acquisition capacity, with a minimum of one, and limits inference to one. Emergency or unavailable pressure telemetry admits one in each lane. Running work retains its owner and capacity can recover on later admission/release. Existing task contracts, acceptance ledgers, progress models, result identities and delivery persistence remain canonical.

Repeated-query admission uses canonical arguments: different web queries no longer share one repeat bucket, while repeated identical queries still reach the existing no-progress limit. A validated native decision pause retains `WAITING_FOR_USER` through contract, model and checkpoint projection, including legacy checkpoint decoding. Known local completion marks remote dispatch `NOT_APPLICABLE`. Unknown effects or reconciliation debt take precedence over either label; neither local completion nor a wait establishes task completion or answer delivery.

Healthy evidence-phase observations are aggregated into bounded counts, duration totals, extrema and fixed histograms. Slow, failed and warning/error observations remain individually represented. Groups cannot cross capture epochs. The profiling procedure records actual cache hits and preserves authorization checks; it does not infer UI stalls from concurrent GC duration.

### Record the physical provider boundary without overstating it

Transport evidence distinguishes DNS lookup, connection setup, TLS, request headers/body, completed local body bytes and response headers. Generic transport failures retain these facts, and terminal capture binds them to the admitted physical attempt and original diagnostic capture epoch. A completed HTTP exchange or local write does not establish successful model inference. Existing response status, stream, first-payload and delivery receipts supply their own separate observations.

QNN diagnostic text no longer promotes execution qualification. Library integrity, engine initialization, selected accelerator, actual backend execution, usable output and cleanup remain distinct facts. The existing device qualification harness and release gates remain required.

## Validation and qualification

The canonical `bash scripts/validate-local.sh fast` gate passed, reporting **1,662 tests with 10 expected skips**. Policy, architecture/requirement inventories, generated references, dependency, security and resource checks passed. All 81 changed Kotlin source/test files pass ktlint1.3.1. The [repository validation receipt](evidence/diagnostic-intelligence-2026-12-14-1435/repository-validation.json) records the source bindings and local fixture repair.

Source-bound host receipts record exact compiled files/declarations and explicitly identify boundary ports. The test counts below are executions in separate scopes, which can overlap; they are not counts of distinct features or device qualifications. The final diagnostic refresh includes credential/private-address filtering and truncation-only partial-coverage regressions. Recorder privacy/epoch transitions and counter snapshots use the existing recorder/file locks.

| Executed scope | Passing tests | Retained evidence |
| --- | ---: | --- |
| Bounded diagnostic processing, coverage, privacy and capture-shaped fixture | 146 | [Receipt](evidence/diagnostic-intelligence-2026-12-14-1435/diagnostic-processing/receipt.json) |
| Canonical tool budgets, outcomes and checkpoint migration | 97 | [Receipt](evidence/diagnostic-intelligence-2026-12-14-1435/tool-outcomes/receipt.json) |
| Schema admission and metadata budgets | 30 | [Receipt](evidence/diagnostic-intelligence-2026-12-14-1435/capability-intelligence/receipt.json) |
| Complete MCP manager and actual SDK request ownership | 12 | [Receipt](evidence/diagnostic-intelligence-2026-12-14-1435/mcp-sdk/receipt.json) |
| Retrieval routes, budgets and physical admission | 128 | [Receipt](evidence/diagnostic-intelligence-2026-12-14-1435/retrieval-routes/receipt.json) |
| Checkpoint hydration/cache and writer cancellation | 35 + 10 | [Cache](evidence/diagnostic-intelligence-2026-12-14-1435/checkpoint-cache/receipt.json), [writer](evidence/diagnostic-intelligence-2026-12-14-1435/checkpoint-writer/receipt.json) |
| Research runtime/scheduler and backup/reopen | 83 + 17 | [Runtime](evidence/diagnostic-intelligence-2026-12-14-1435/research-pressure/receipt.json), [backup](evidence/diagnostic-intelligence-2026-12-14-1435/research-backup/receipt.json) |
| Query-aware repeat admission | 4 | [Receipt](evidence/diagnostic-intelligence-2026-12-14-1435/query-repeat/receipt.json) |
| Task/output contracts, incremental acceptance and public diagnosis | 55 + 13 + 7 | [Contracts](evidence/diagnostic-intelligence-2026-12-14-1435/task-contracts/receipt.json), [acceptance](evidence/diagnostic-intelligence-2026-12-14-1435/criterion-incremental/receipt.json), [diagnosis](evidence/diagnostic-intelligence-2026-12-14-1435/public-diagnosis/receipt.json) |
| Real OkHttp loopback and terminal transport capture | 22 | [Receipt](evidence/diagnostic-intelligence-2026-12-14-1435/provider-transport/receipt.json) |
| Profile/reasoning serialization and physical admission observations | 59 + 6 | [Profiles](evidence/diagnostic-intelligence-2026-12-14-1435/profile-reasoning/receipt.json), [admission](evidence/diagnostic-intelligence-2026-12-14-1435/execution-observations/receipt.json) |
| Integrated effort enrollment and benchmark observability | 45 + 32 | [Effort](evidence/diagnostic-intelligence-2026-12-14-1435/benchmark-effort/receipt.json), [observability](evidence/diagnostic-intelligence-2026-12-14-1435/benchmark-observability/receipt.json) |
| Native qualification gates and diagnostic-text rejection | 4 | [Receipt](evidence/diagnostic-intelligence-2026-12-14-1435/backend-evidence/receipt.json) |

Compiled negative controls restore the starting cancelled-writer, repeated-query and retry-deadline owners, or restore the removed diagnostic-text promotion. They fail the newly added regression cases as expected. The Research backup graph also rebuilt and passed its existing 155-case evidence prerequisite; those are prerequisite tests, not newly authored regressions.

The unchanged local Android compiler admission guard reports unknown cgroup headroom against its 8,960 MiB requirement. No Android compiler or retry was started. The complete app/Robolectric tests, Room/keystore lifecycle, physical phone soak, actual provider inference and NPU/backend execution therefore retain pending qualification. The [checkpoint and pressure profiling procedure](../performance/checkpoint-pressure-qualification.md) and existing installed-artifact-bound performance harness are ready for those measurements. No historical pass, model setting, library hash or source inventory is promoted into release qualification.

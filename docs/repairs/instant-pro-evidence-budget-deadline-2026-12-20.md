# App search evidence capacity and acquisition deadline

This repair continues PR #2651 from the source identity recorded in the adjacent
task checkpoint. Source review identified two remaining Instant–Pro delivery
gaps: app-owned search could receive no result space after optional history filled
the context, and separate search or page stages could restart the acquisition
clock.

The implementation extends the existing context planner and adaptive search
owner. Initial app-search planning protects a useful evidence floor before
optional conversation history is selected. The floor is one quarter of the
accepted context, capped at 2,048 tokens. A writer without tool schemas can use
remaining initial headroom for evidence, up to the existing one-half-context and
32,768-token limits. Output, safety and explicitly required conversation context
remain reserved. Later evidence-bearing writer plans do not reserve the same
packet a second time, and execution budgets cannot be replenished.

Cache lookup keeps its separate bounded I/O window. Genuinely missing acquisition
starts one monotonic clock in `AdaptiveWebSearch`; aggregate fallback, existing
follow-up searches and page waves consume its remaining time. Expiry cannot open
a fresh physical search or page allowance. Fresh effort presets distinguish each
query's timeout from the whole acquisition window, allowing useful Pro depth
without restarting the total clock. Any tighter owner deadline remains
authoritative. Custom policy constructors keep their existing timeout as the
default total, and no call, page, token or permission allowance is increased.
A partial result keeps its acquired sources and unmet requirements. Unknown
mutation outcomes, authority changes and cancellation remain fenced by the
current recovery contracts.

| Effort | Per-query timeout | Total acquisition ceiling |
| --- | --- | --- |
| Instant | 3 seconds | 3 seconds |
| Fast | 6 seconds | 6 seconds |
| High | 10 seconds | 30 seconds |
| Extra High | 12 seconds | 60 seconds |
| Pro | 12 seconds | 120 seconds |

Both time ceilings appear separately in the acquisition receipt. They are maxima;
sufficient evidence still permits early completion at every level.

The source-record manifest added by the parallel delivery repair is transferred
alongside every successful compacted packet, including retained-cache delivery.
Capacity failures and limitations-only responses clear that per-request manifest.

No new multi-stage claim verification is part of this repair. Source acquisition
and request admission remain distinct from factual verification.

## Qualification

The following source-bound checks passed against implementation head
`6dd14732fda3368ea3b8f569d1341f8d549bce14` plus the working source hashes recorded
in [the evidence folder](evidence/instant-pro-evidence-budget-deadline-2026-12-20/).
The final bound-dispatch rerun used concurrent base
`4742f8577974a0333beefe67b081aa897138d588`; the relevant search and planner bytes
were unchanged:


| Check | Result | Scope |
| --- | --- | --- |
| Reservation and history host | 12 tests passed | The actual planner, conversation coverage and chronological history selectors; includes normal and detailed 4K writers, required conversation, spare initial capacity and unchanged ordinary text planning. |
| Search host | 153 tests passed | Actual acquisition/aggregation owners with callback engines/readers, strict partial-read fences, distinct per-query/total ceilings, one deadline, compaction, source serialization observations and adjacent Pro spans. |
| Bound dispatch and cache host | 8 original methods passed, plus 8 reservation prerequisites | Actual bound tool budgets and cache integration; preserves authority refusals, depleted call/byte limits and initial admission order. |

The initial validation attempts stopped when the shared workspace filesystem
filled; neither produced a passing JUnit outcome. The checkout and new outputs
were moved to the separate task filesystem before the successful runs. Existing
recorded dependency pins were verified; no checksum was regenerated.

An intermediate 153-case run passed JUnit but was rejected because concurrent
formatting changed a source hash. The final search and history runs passed against
stable formatted source bytes; only their current receipts are retained here.

These synthetic checks do not establish live provider answer quality or page
depth within the shared deadline. Full Android compilation was not admitted by
the unchanged memory gate. Canonical fast validation, generated-reference refresh
and exact-head hosted CI remain part of the parent release task.

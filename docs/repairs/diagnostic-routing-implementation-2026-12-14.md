# Diagnostic and routing repairs — 14 December 2026

## Task identity

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`
- Target PR: #2651, `feature/windows-native-benchmark-kit`
- Observed target head before implementation: `5b5d1e2a13fabcf72b47c5a48da4921365f2f886`
- PR base branch: `main`, observed `6435462ac6f306d63b720205a9f2aafc33de1e4d`
- Integration branch: `audit/diagnostic-routing-20261214`
- Intent: implement the 32 repair and qualification tasks from the 14 December diagnostic/profile-routing audit while preserving concurrent PR changes and all admitted authority, evidence, deadline and selected-profile boundaries.

## Implementation ownership

| Workstream | Backlog IDs | Isolated working branch |
|---|---|---|
| Profile routing and actual AI participation | R01–R06, H08 | `audit/diagnostic-routing-ui-20261214` |
| Scheduling, conformance and continuation | B01–B07, B11, D03, H06–H07 | `audit/diagnostic-scheduling-20261214` |
| Evidence, diagnostics and voice | B08–B10, B12–B13, D01–D02, H03–H04 | `audit/diagnostic-evidence-20261214` |
| Search/context budgets and integration | H01–H02, H05, H09, D04 | `audit/diagnostic-routing-20261214` |

All workstreams started from the observed target head. The integration preserves concurrent commits through `bed111c8b9e47879655cb0ffb0932e6fc1b80127` and rechecks the remote head before a normal fast-forward push. No concurrent commits are replaced.

## Qualification boundary

The 31 software repair items have implementations or preserved behavior with added regression coverage. **D04 remains partly qualified:** portable source-bound checks establish only their declared behavior; full current-head Android CI and physical phone/server acceptance require their own results. This report does not claim installed-device repair, signed release, measured speedup or successful live inference. The final commands, hashes, logs and qualification states are recorded in [diagnostic-routing-validation-2026-12-14.json](diagnostic-routing-validation-2026-12-14.json).

## Selected profile and missing server traffic

The retained audit showed application-driven GitHub checks, not a successful primary inference request. The selected profile did not by itself establish that a prompt reached the server. Optional narration could fail locally while API checks continued. The reviewed evidence did not establish an alternate cloud-profile dispatch.

The workflow now offers **Application checks** and **AI-assisted checks** with explicit descriptions. Application checks identify the app as the author of the API inspection. AI-assisted completion additionally requires a generation receipt from the same selected profile. Required analysis is bounded by the original task and worker windows, at most 60 seconds and 768 output tokens, and the selected profile's output allowance. Optional explanation keeps its 20-second ceiling. An unavailable analysis leaves the task incomplete.

Requested identity, prepared route, HTTP dispatch, inference dispatch, remote acceptance, generation and answer delivery remain separate observations. Blank LLAMA/OLLAMA model configuration displays as **Gateway default** until a model is observed. Conflicting observations remain unresolved. Cooldown diagnostics preserve both the originating probe/profile and the current requester. No route is silently substituted when analysis is unavailable.

The native LiteRT adapter cannot currently prove the separate no-tools analysis contract. AI-assisted mode is visibly unavailable for that selection while Application checks remain available. LLAMA/Gateway retains AI-assisted availability. A profile change while the dialog is open cannot silently change the accepted execution mode.

## Search, context and authorization implementation

| ID | Implemented behavior | Behavioral regression |
|---|---|---|
| H01 | Each bound source receives independent bounded result projections, including late discovery and compatible MCP search. Ordinary tools retain cumulative bytes. Runner finalization distinguishes an ordinary-result stop from run-wide exhaustion. Initial admission, finite call ceilings, retained-result bounds and provider replay admission still apply. | Direct acquisition, queued-source, mixed ordinary/source, finite call and zero-capacity regressions; full runner and MCP mapping regressions added for canonical Android CI. |
| H02 | Context fitting can borrow only from application-owned output/result reserves. A bounded local replan removes optional owned GitHub instructions while retaining the full user request, profile, project rules, recovery, memory and documents. Frozen writers and delegated/Combined contracts cannot enter this fallback. | `DiagnosticContextBudgetTest`: the captured 4,096-token shape, explicit output preservation, full caller-owned instruction retention and unavoidable mandatory overflow. |
| H05 | Existing unknown-outcome fences remain authoritative. The captured body-complete/no-response shape has an explicit regression; partial evidence and physical-attempt debt survive and cannot authorize replay. | `TrustedSearchRecoveryTest`: stronger child receipts veto transient recovery; retained partial sources and unresolved debt remain. |
| H09 | Typed authorization failures retain the first blocked call as their cause and the captured permission revision hash. Subsequent calls report the same gate without another permission prompt, dispatch or consumed call. | `AppAssistedSearchBudgetTest`: changed-query denial, stable causal identity and captured revision, no dispatch. |

Final combined source scopes pass 16 search reservation/dispatch cases, 12 context-budget cases and 92 recovery/lifecycle/budget cases. These scopes overlap and their counts must not be added as unique product tests. The portable harnesses explicitly declare their Android/network/storage boundaries.

Concurrent PR advances `0125000` and `e0afdfa` were observed after implementation began. Their benchmark qualification and adaptive advisory admission changes were preserved in the integration.

The later concurrent `c8a5df3` crawler/reporting and Android regression repairs were also fetched and preserved. Its fresh user-stop fence, provider stream collection assertions, crawler authority and diagnostic compatibility changes remain authoritative during integration.

Concurrent `edba736`, `16254fe` and `dcaade2` were subsequently merged without replacing their commits. They tighten benchmark cutoff evidence, split primary delivery below the ART gate and reject invalid advisory settlements. Only generated audit inventories conflicted; they were regenerated from the merged production source.

The subsequent `76db427` Research Intelligence implementation is also preserved. Shared invocation, research context, source-budget, crash and final-delivery boundaries were reviewed together. Its benchmark-test assertion correction was independently reproduced: the affected case and complete 115-case module passed. Fresh checks bind the combined source; earlier component receipts remain historical evidence for their original bytes. Concurrent `c339317` corrected two adaptive-workflow formatting issues and was preserved before the final gate. Subsequent `f8564ea` carries the evidence catalog through the split delivery function, and `b6c110f` binds benchmark assistance lineage to explicit delivery policy; both are preserved. The later `bed111c` validates retained advisory output before atomically restoring stage state; its Android execution remains part of the pending resulting-head gate. Hosted preflight also exposed CRLF backlog rows and a blank log EOF, corrected without changing parsed records or runtime/test inputs.

## Remaining implemented backlog

The complete machine-readable mapping is [diagnostic-routing-implementation-backlog-2026-12-14.csv](diagnostic-routing-implementation-backlog-2026-12-14.csv).

| ID | Behavior in the combined candidate |
|---|---|
| R01 | Explicit application versus AI-assisted modes, bounded selected-profile analysis and verified participation before AI-assisted completion. |
| R02 | Actual provider receipts and prepared route identity distinguish preparation, dispatch, acceptance, generation, observed model and failure stage. |
| R03 | Cooldown source/requester, probe purpose, network epoch, age and scope remain attributable; bounded same-route metadata retry is preserved. |
| R04 | Requested and fully prepared profile/model/provider/URL/connection identities are checked across primary, auxiliary, continuation and repair purposes. |
| R05 | Gateway-default model selection remains unresolved until observed provider lineage establishes a model identity. |
| R06 | Capability wait remains initial, never-dispatched, bound-profile recovery; auxiliary/continuation purposes, expired deadlines and started operations remain excluded. |
| B01 | Operative profile/chat/configured/workflow/scope/request ceilings reach receipts and UI. Scope replacement no longer leaves an inoperative lower workflow ceiling as binding. |
| B02 | Cold discovery plus its dependent operation reserves two calls; an admitted schema can use one remaining call. |
| B03 | Schema reuse is bound to session, epoch, authorization and tool contract. |
| B04 | Bounded exact-head skipped-only CI observation stops low-value dependency crawling while preserving continuation and fair access to unvisited families. |
| B05 | Hidden expiring continuations acquire the exact schema with a discovery-plus-operation reserve. |
| B06 | Checks/status feeds honor page size and preserve native continuation without claiming unseen rows. |
| B07 | Representative inspection is an explicit frozen new-task scope; existing full conformance and Continue retain their accepted coverage. |
| B08 | One canonical graph catalog supplies effects, replay, indexing, schemas and diagnostics. Reads, cache/index work, persistent notes and external provider work retain distinct authority. |
| B09 | Typed acceptance prevents quoted or negated mutation wording from giving existing-fixture inspection a mutation/cleanup obligation. |
| B10 | Canonical graph actions, including task_context_bundle/unreachable, and concrete prerequisite blockers survive diagnostics. |
| B11 | Primary exhausted resource, secondary loop stop and observed model rounds remain distinct; user-stop retains precedence. |
| B12 | Actual monotonic evidence/checkpoint spans and bounded checklist reuse retain exact current receipt, authority, runtime, tool, scope, plan and budget identity. Cached protected reads recheck authority after revision I/O. |
| B13 | Compact CI scheduling views follow durable original observation, preserving row identity, revision, outcomes, steps and continuation without certifying malformed/truncated proof. |
| H03 | Bounded safe crash types/frames correlate process/session/time without exposing messages/paths or inventing a historical root cause. |
| H04 | Policy-silenced/system-muted capture is distinct from owned-lease contention; policy silence cannot trigger an automatic recorder recreation loop. |
| H06 | Canonical exclusive schema branches and bounded shape correction repair invalid saved-page requests without coercing opaque cursors. |
| H07 | Missing known authenticated originals are scoped to the actual saved report, accepted request, repository and current head; current authorization and original deadline still govern. No remote read is introduced. |
| H08 | Exact-byte generation ownership joins fenced message commit and matching measured draw evidence. Existing answer-only synthesis eligibility remains unchanged; LLAMA is still excluded from that separate synthesis path. |
| D01 | Scoped content-addressed encrypted bodies use existing atomic publication, shared in-flight leases and reference-aware cleanup. Current readers support legacy manifests; older readers fail closed on new manifests. |
| D02 | Authenticated semantic continuation pages retain source/redacted-value digests, typed rows, stable offsets and explicit text fallback, without execution authority. |
| D03 | Relevant bounded graph qualification and exact-SHA reads work with partial indexes; tree/source/graph/compiler/test readiness remains separate. |

## Integration defects repaired after component validation

Independent review of the combined checkout found and repaired additional caller/receiver problems:

1. Initial-only source classification missed late discovery; a global source flag exempted unrelated tools from cumulative bytes. Per-bound-source classification now covers both cases, and compatible MCP definitions are tagged before binding.
2. Runner finalization still promoted ordinary-result exhaustion to a whole-run stop. Native budget scope now governs the reason, notice, terminal decision and transport deferral. Raw exhaustion remains available to proof/replay checks; unknown and legacy untyped failures remain conservative.
3. Analysis persistence rejected newly emitted budget/provider fields. A closed validator now validates the actual schema, identifiers, budget, output hash and size.
4. The final_explanation_current slot was missing from mutable-current classification. STARTED could be stored but completion was rejected as an immutable overwrite. Only that current projection was added; operation receipts and task contracts remain immutable.
5. Retained-proof recovery passed a nullable head and assumed scope fields absent from normal saved reports. It now validates an ephemeral scope against the saved report and accepted contract before restoring exact originals.
6. The receiver lacked the new silence codes and permission hash. Closed capability `C1` now negotiates support. Actual readiness responses remain 4,096 bytes extended and 1,022 bytes legacy; no existing capability or size limit was removed.
7. Actual LiteRT sessions retain internal tool ownership. The UI now communicates this unsupported required-analysis mode without expanding the native execution contract.
8. The later Research merge exposed a persisted-result gap: pending batches had retained the exhaustion flag but discarded its scope. Newly written checkpoints now preserve typed scope and bind it into the semantic witness; legacy entries still default to whole-run exhaustion. Aggregated results retain ordinary-result scope only when every exhausted child proves that scope.
9. Optional causal crash-envelope capture could throw before the original report/log sinks ran. It now uses the existing bounded capture guard; fatal delegation and its nonallocating path remain unchanged. This application callback integration was reviewed statically and is not qualified by the pure causal-evidence host tests.

## Executed combined scopes

| Scope | Passing cases |
|---|---:|
| Search reservation and dispatch | 16 |
| Context budget and mandatory prompt floor | 12 |
| Recovery, lifecycle, canonical budgets and typed persistence/aggregation | 92 |
| Scheduling, scope, argument repair and call ceilings | 76 |
| Graph/evidence/storage/semantic pages | 26 |
| Criterion incremental production owners | 13 |
| Gateway/mode/health/delivery, including availability guard | 51 |
| Provider reasoning and selected dispatcher | 59 |
| Actual checkpoint method integration | 8 |
| Receiver contracts and HTTP boundary | 234 |
| Current benchmark export qualification module | 116 |

The recorded canonical `bash scripts/validate-local.sh fast` gate passed on the merged source through `b6c110f` (before the later `bed111c` advisory change): **1,646 tests run, 1,636 passed, 10 skipped and zero failures**. Ktlint 1.3.1 passed across all **322 changed Kotlin files**. The existing open-issue recovery harness also compiled and passed its **17 cases** after adding the incoming real integrity owner to its inventory. The validation manifest retains original failures, replacements and exact source boundaries. Portable tests do not execute every added application regression. Full verified-session/ledger, runner, MCP mapping, diagnostic-submission and Compose/Room tests remain part of the required Android gate.

## Exact-source qualification (D04)

1. Reconcile the current PR branch and regenerate the existing source and diagnostic inventories.
2. Run the canonical host gate, changed Kotlin formatting and the affected production-owner regression scopes. Keep source hashes, commands, passed/skipped counts and declared boundary ports.
3. Push without replacing concurrent commits and inspect checks on the actual resulting head. A pending, cancelled, skipped or older-head check does not qualify this candidate.
4. Full Android compilation remains governed by the existing 8,960 MiB verified-headroom admission. The local observation is `UNKNOWN`; no compilation was started. Android SDK and ADB are absent in this environment.
5. Physical qualification still requires the candidate APK and selected server: exercise application-only versus required-AI mode, reconcile invocation/request IDs with server observations, confirm no alternate profile on failure, observe model-to-durable-answer-to-render lineage, and repeat lifecycle/continuation cases under their original budgets. These are unexecuted acceptance scenarios, not passing receipts.

## Component evidence

- [Routing source/test ledger](diagnostic-routing-2026-12-14.json)
- [Scheduling source/test ledger](../validation/diagnostic-scheduling-2026-12-14.json)
- [Evidence component ledger](diagnostic-evidence-2026-12-14.json)
- [Combined checkpoint/receiver integration ledger](diagnostic-evidence-integration-2026-12-14.json)
- [Combined validation manifest](diagnostic-routing-validation-2026-12-14.json)

Component records retain their historical source identities. Later combined runs are identified separately; none establishes an unexecuted device, provider, merge or publication outcome.

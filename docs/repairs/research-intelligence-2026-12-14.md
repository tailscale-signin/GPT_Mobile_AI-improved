# Research Intelligence implementation — December 14, 2026

## Change and ownership

This implementation applies the accepted Research Intelligence design to PR #2651 (`feature/windows-native-benchmark-kit`). The starting revision was `5b5d1e2a13fabcf72b47c5a48da4921365f2f886`; the final task record identifies the concurrent branch revisions integrated before publication. The 146 original requirements remain in [the backlog](research-intelligence-2026-12-14-backlog.csv). Implementation and empirical qualification are tracked separately: a source file, passing host fixture or generated feature inventory does not establish a working Android release.

The [146-row implementation map](research-intelligence-2026-12-14-implementation.csv) distinguishes preserved baseline behavior, candidate code and external qualification gates.

The existing ResearchTaskStore remains the semantic task owner. A ResearchRootRuntime supplies its durable physical ledger, trusted acquisition/inference admission and user controls. Search, crawler, native readers, academic sources and all Research model roles borrow that same runtime. Existing provider, Combined, privacy, source, memory and tool limits still apply. There is no second autonomous agent engine.

## Default policy and explicit routes

Fresh Research intelligence settings select Gateway, no fallback, adaptive strategy, eight acquisition workers, two inference slots, 100 page attempts, 500000 microUSD (USD 0.50), caching and verification enabled, a 15-minute wall deadline and 20% completion reserve. Existing explicit settings remain explicit; unsupported newer settings are preserved and blocked instead of silently downgraded. The original requested source goal remains distinct from the physical page ceiling. A 100-page request budget cannot promise 300 independent sources.

At acceptance, settings resolution freezes the worker, configured fallback, article Examiner, independent reviewer and final writer. The exact UID, model, profile revision, route capability and permission origin are recorded. Display names are not route identities. Missing, disabled, duplicate or changed profiles produce a precise blocker. NONE never borrows an active cloud profile. A local private address alone does not establish zero-cloud-cost execution: Gateway must supply current verified local-only capability. Cloud destinations retain accepted and live permissions and require known applicable USD pricing.

## Physical work and completion

The root enforces eight acquisition permits and two inference permits across all contributors and nested roles. Per-host acquisition fairness limits one host to two concurrent requests. A parent coordinator never holds a child inference permit; pauses and retry delays release permits. Required review and completion precede optional discovery. Backend memory/native admission can reduce actual concurrency.

Compatible contributors share one root planning lock around plan lookup, generation, bounded repair and commit. The planning lock is distinct from storage locks and physical-work permits, so a model request does not hold the journal mutex. A waiting contributor rechecks its accepted task, participant and cancellation authority after acquiring the lock; it reuses the committed plan instead of launching another full PLAN request.

Every physical provider attempt persists its compiled worst-case reservation before transport entry. Physical retries and repairs count independently. Proven non-dispatch releases only that reservation. An ambiguous provider outcome retains its entire bound; aggregate retry usage is not invented as per-attempt measurement. The ledger uses integer microUSD with conservative price rounding. Measured, reserved and unresolved charges remain distinct. Budget storage failure prevents dispatch. Restart preserves charges, original deadlines and authority; a missing ledger does not become a fresh allowance.

Collection stops before the accepted wall deadline to leave completion time. Optional cloud stages cannot consume the protected completion floor. Required review and final writing share the accepted root cap, and deterministic partial delivery needs no additional inference. Completion feasibility records and minimum writer/reviewer reservation are described in the policy mapping. A protected minimum is not a promise that an arbitrarily large future corpus can be fully reviewed.

## Context, evidence and caching

CompiledResearchEnvelope binds the exact instruction, source packet, output cap, safety margin, route/model, capacity provenance and capability revision. No tools or unrelated conversation history are added after admission. Unknown capacity is explicitly a conservative 4096-token policy, not a runtime measurement. Current verified Gateway context observations are used only for their exact route/model/revision. An explicitly configured smaller fallback must recompile the unfinished packet before dispatch; it cannot clip or reread the original source to pretend it fitted.

Structured stages remain internal. The ordinary conversation receives progress and a report, never PLAN/EXTRACT/REVIEW JSON fragments. Only complete, schema-valid, grounded records can be salvaged from a truncated response. Raw partial output remains a private artifact; a partial packet is never falsely acknowledged as finished. Claims carry capture version/hash, exact quotation and span, producing invocation/profile and review provenance. Numeric findings retain population/intervention/outcome/comparator relationships. Relevance, textual support, document coverage, independent review and final acceptance remain separate dimensions.

Semantic reuse is scoped by root, frozen policy, exact compiled envelope, canonical model and role. Only valid completed stages enter the bounded singleflight cache. Cache hits retain original invocation and observation time and still recheck authority and grounding. Stop, revocation and deletion invalidate the root cache. Source HTTP/result caches continue to honor freshness and permissions; disabling Research caching is propagated to acquisition adapters.

DOI/work identity is separate from URL aliases and capture versions. Distinct papers sharing a registered study remain distinct works. The cohort relationship index requires quoted registry/cohort identifiers bound to current source versions and validated spans. Registry-only matches are candidates; shared explicitly identified cohorts have a separate confirmed-identity status. Neither status estimates participant overlap nor proves statistical independence. Citation cards retain exact capture versions; an unavailable cited capture cannot silently open the latest paper instead.

Publication metadata records the exact subject, provider record and digest, observation time, explicit status and related publication. Crossref update notices and PubMed correction/retraction relationships distinguish the notice from the affected original work. A retained cache entry preserves its original observation time. Retracted work is unsuitable for current supporting evidence; unresolved corrections or expressions of concern require metadata review. An unattributed legacy peer-reviewed flag cannot satisfy a requirement for verified peer review.

## Scientific appraisal and recovery

Typed missingness, versioned design rubrics and full-document coverage gates remain in force. Identical duplicate appraisal judgments normalize; conflicting duplicates produce typed conflicts with one targeted repair. Independent appraisal reviews bind the frozen artifact hash, exact source content/version and inspected chunk. Valid rejected or incomplete reviews stay partial instead of being retried until they appear successful. Automatic examinations suppressed by an unchanged missing-Examiner configuration do not churn the outbox. Worker and transaction-heavy coordinator stages are split into explicit helpers.

A corrupt derived saved-reading note is quarantined only after raw binding, provider proof, task scope and delivery identity validate. Authorized raw evidence and consumed counters survive; no uncertain action is replayed. Each semantic request records its exact unfinished packet, chosen route and envelope before dispatch. Imported active attempts become interrupted for reconciliation.

Task revisions use compact metadata with immutable source and claim pages, so stage-only checkpoints reuse the retained corpus. New retained pages and verified body shadow copies use protected suffixes that the older collector does not remove. Logical chunk IDs, source hashes and replay bindings remain unchanged. Current readers, collection and backup understand both legacy embedded/ordinary-page storage and the protected representation. This preserves evidence bytes across an older collector; it does not claim that an older app can resume a newer policy. Backup imports preserve existing debt, deadlines and conflicting local state, and restore active attempts as interrupted.

## Durable report and user controls

Root controls are distinct: Pause suspends new work without renewing the deadline; Resume continues unfinished work; Finish now stops new inference and uses retained evidence; Stop or revocation prevents further authorized work and automatic publication. Attempt generation and revision checks fence stale controls.

A valid report alone does not complete the task. Completion requires the accepted source goal, question coverage, required independent review, no pending stage, an accepted report and attachment. Exhaustion or unavailable writer produces a bounded cited evidence summary or a precise nonempty status. Research contributors use deterministic evidence briefs from the shared corpus without adding six writer calls; those briefs are marked as application output without an authoring-model invocation. The existing framed Combined final writer keeps its accepted primary route. A six-contributor empty failure uses one canonical Combined partial status slot and preserves contributor rows; cancellation and waiting owners cannot trigger it.

Report bytes, exact packet/source/claim manifest, revision and unique attachment state are written as one publication record before visible text is emitted. Finalization uses attempt/run/previous-digest compare-and-swap. Lost acknowledgements restore the saved report without another writer. SAVED, ATTACHED and DRAWN are separate observations; DRAWN is acknowledged only after the exact report content tree draws. New-device imports restore saved bytes as SAVED rather than claiming an archived frame was drawn again.

Settings and compact progress cards expose role destinations, actual source/review counts, Plan/Sources/Evidence/Activity views and distinct controls. Internal diagnostics remain expandable; no invented percentage substitutes for completion criteria.

## Accounting and related application repairs

Combined timing now preserves monotonic logical and physical origins rather than mixing queue and completion timestamps. Physical retry uncertainty remains explicit. Trace schema 2 records cache reuse separately from physical generations; old supported traces remain readable. Diagnostic exports carry content-free compiled-envelope receipts, not raw prompts or credentials.

The application fixes retain microphone ownership when recognizer destruction fails, preserve a bounded redacted causal crash envelope, propagate typed failure causes and coalesce encrypted-database opening off the UI thread. Existing cursor/schema and GitHub verification/deadline repairs are preserved as baseline owners, not claimed as new changes. [The accounting/reliability map](research-intelligence-accounting-reliability-2026-12-14.md) records their exact scope.

## Validation and practical limits

The evidence directory contains reproducible compiler/test commands, source and dependency hashes, explicit host boundary ports and observed outputs. The runtime suite exercises actual budget/scheduler/physical-boundary owners; the workflow suite compiles actual AndroidResearchWorkflow and LocalResearchWorkflow with explicit platform/provider boundaries; evidence/publication tests execute actual TaskStore and report logic with an explicit host AtomicFile adapter. These are meaningful scoped proofs, not an Android build.

| Observed scope | Result |
|---|---:|
| Root policy, physical budgets, scheduler and completion runtime | 78 tests passed |
| Evidence, appraisal and report publication | 155 tests passed |
| Whole Research workflow and coordinator | 121 tests passed |
| Frozen profile factory, policy and semantic cache | 63 tests passed |
| Existing retrieval owners with root integration | 125 tests passed |
| Accounting | 30 tests passed |
| Diagnostics and related pure recovery helpers | 15 tests passed |
| Backup and persistent evidence recovery | 17 tests passed |
| Profile statistics | 6 tests passed |
| Exact report draw identity | 3 pure tests passed |
| Matched benchmark qualification parser | 5 tests passed |
| Changed Kotlin formatting | 166 files passed |

These suites overlap and their counts must not be summed as distinct tests. Final source alignment checks match the whole-file hashes in the recorded receipts to the integrated branch. The seven Combined Room regressions and three actual Compose drawing tests are authored for Android CI; the pure draw identity tests do not substitute for rendering those tests.

The standard repository fast checks passed after integration: 1,645 Python tests ran with 10 skips and no failures; policy, integrity, dependency, generated inventory, regex and resource checks passed. The final integration also preserves six concurrent commits and corrects a strict-assertion method typo in the newly arrived benchmark test. Changed-file ktlint and affected host suites passed within their documented scopes. New Android/Room/Compose tests are included in the PR's focused CI group. This host has no Android SDK and is below the repository's protected full-compiler memory threshold; the guard is preserved. Actual phone lifecycle, microphone, SQLCipher, Gateway/provider transport and drawing tests require their hosted/device environments.

The redacted replay catalog covers 12 incident boundaries. `scripts/qualify_research_intelligence.py` compares fixed case cohorts using the existing observed-recovery validator. Different model/route/policy/corpus/environment, missing cases, duplicate cases and unsupported success cannot become a claimed improvement. Host injections cannot establish live performance, and missing cost stays unknown. A matched real-device/Gateway performance campaign has not been run; no quality, latency or dollar improvement percentage is asserted.

Older source-bound intelligence evidence invalidated by these changes is archived in `superseded-evidence.json` and removed from current qualification claims. It is not rehashed to impersonate a new test execution. The final task/qualification records distinguish executed checks, authored platform tests and outstanding empirical gates.

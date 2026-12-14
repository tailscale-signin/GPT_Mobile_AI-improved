# Crawler Intelligence implementation and qualification

This change implements the accepted dedicated crawler workforce on draft PR
#2651, `feature/windows-native-benchmark-kit`. It starts from
`2f578618b0b45cadcbc431c914d4cc3b77154ce5`; concurrent commits are retained through
normal Git reconciliation. Implementation, scoped tests, complete Android CI,
main qualification and publication remain separate observations.

## Accepted behavior

The crawler has its own saved AI profile and Fast, Adaptive or Deep strategy.
The primary chat model remains responsible for the answer. Crawler settings do
not change the Instant–PRO effort of that model. A single eligible private
Gateway can be selected automatically; an ambiguous, disabled or missing saved
profile requires an explicit selection. Cloud processing is disabled by default.
An alternative profile is used only when it was saved explicitly and the
original capability read failed before inference submission. An uncertain
inference result is reconciled under its original operation ID.

Fresh settings allow at most eight acquisition workers, two inference slots,
100 pages and USD 0.50 per research request. Newly created plugin and profile
settings both default to the 100-page ceiling without enabling a crawler grant.
Existing installations retain their saved narrower allowances, including the
legacy five-page profile default and twenty-page plugin default. Effective
policy intersects global, profile, selected-source and live permission limits.
Lower worker/slot limits also constrain concurrent jobs while they are active.

## Requirement map

| Accepted feature | Implementation and behavior | Focused evidence |
| --- | --- | --- |
| Dedicated profile and explicit fallback | `CrawlerProfileResolver`, `CrawlerIntelligenceSettings`, capability negotiation and saved-profile identity checks | Profile selection, ambiguity and cloud-denial tests |
| Persistent settings and migration | Versioned nested settings, profile overrides, import/backup admission, preserved inactive future fields | Settings, backup and configuration tests |
| Independent Fast/Adaptive/Deep | Deterministic passage ranking, conditional Adaptive extraction including nonlexical sources, Deep source analysis | Managed controller tests and matched mode benchmark |
| Shared acquisition and inference limits | `CrawlerResourcePool`, domain throttling, Gateway queue, existing background model scheduler | Global/lower-limit, per-domain, queue and cancellation tests |
| Specialized evidence roles | Bounded source-window selection, relevance, passage extraction, source-grounded comparison and coverage checks share the same admission and model request | Late/multilingual passages, forged-source and comparison tests |
| Reuse existing models | Private Gateway capability route and existing model scheduling; no new model process per crawler worker | Adapter/model-routing tests; live native scheduling remains separate |
| Layered cache | HTTP-aware acquisition, content/query/model/authority-bound Android checkpoints and bounded Gateway result cache | HTTP age/no-store/Vary, context invalidation and cached permission tests |
| Shared USD 0.50 ceiling | Durable integer reservation ledger bound to principal/research root; unknown usage remains held | Concurrent reservation, restart, overrun and unknown-outcome tests |
| Citations and verification | Exact source passages, source IDs/hashes, UTF-16/code-point mapping, retrieval time and explicit model-comparison labels | Invalid passage, provenance, Unicode and presentation tests |
| Durable control | Saved frontier, committed pages before inference, pause/resume/cancel, original-operation observation and deletion fencing | Restart, terminal-pause, cache and deleted-chat tests |
| Settings and progress UI | Profile/strategy/budget controls, capability check, active jobs, source viewer, bounded comparisons and pending-cost display | Settings/presentation tests and source-level API review |
| All shared chat/search routes | `AgentToolResolver`, managed crawler integration, `SearchCrawlStage`, compact evidence handed to the primary model | Query propagation, private-source rejection and permission-revocation tests |
| Matched measurement and release | Synthetic matched corpus, source-bound receipts, exact-path release scope, required CI and publication gates | Retained receipts; full build and publication must be observed independently |

## Acquisition and evidence boundaries

Direct managed crawler calls use the dedicated `CrawlerIntelligenceController`
when Crawler Intelligence is enabled. The generic Retrieval crawler wrapper is
used only when that dedicated owner is disabled. Under the dedicated owner,
reader calls carry an internal acquisition-only context; the signed companion
receives a deterministic-only policy and the Android controller performs
semantic processing once.

Web Search keeps the complete Retrieval planning, fusion, extraction, review
and gap pipeline. It calls the managed crawler under trusted
`CrawlerAcquisitionOnly`, which selects a raw acquisition controller without
dedicated crawler inference. Those raw jobs use a separate persisted owner
namespace, so they cannot later appear as completed dedicated analysis. Direct
companion tools retain their own selected AI processing policy. These contexts
are internal authority boundaries, never model-visible arguments or new source
permissions.

Native and companion captures retain HTTP freshness metadata. `no-store`,
`private`, `no-cache`, `Set-Cookie`, unsupported `Vary`, malformed age/date and expiry
can prohibit automatic reuse. Origin age is included. The original retained
source remains available as the user's research history, while automatic raw
and semantic cache reuse is disabled when the policy requires it. Android's
automatic reuse ceiling is five minutes and the default without explicit
source metadata is one minute. Every cached delivery rechecks current authority.

Analysis keys bind the content hash, question, effective policy, helper profile,
Gateway destination and credential identity. Comparisons also bind the retained
source context. A newer source set cannot inherit an older comparison. Reusing
identical source content remaps the citation to the current URL and source ID.
Historical spending is not attributed to a new research request. A resumed job
retains its original research root even when invoked from a later chat message;
current permissions remain required. Companion grant expiry uses the original
epoch-second message timestamp. Deletion fencing uses the same timestamp units.

Budget progress retains atomic receipt tuples and their monotonic accounting
revision within each Gateway ledger/root. A later settled receipt clears older
reservations, and an out-of-order response cannot restore them. Completed job
cards explicitly show the request totals observed at that job’s last update; a
later sibling job can contain a more recent receipt. The Gateway remains the
authority for current admission and reservations.

Quoted-passage validation establishes that the retained source contains a
passage. It does not establish factual truth, source independence, publication
quality or agreement by independent reviewers. Model conclusions remain
unverified conclusions. Semantic comparisons show both passages and both source
hashes with `MODEL_COMPARISON` or remote-evidence status. Contradictory or
unresolved comparisons prevent optimistic early coverage stopping.

The primary model receives compact passages, citations, conflicts and progress
instead of every raw document. Full retained sources remain inspectable.
Source text is untrusted input; no page text authorizes tools, changes the budget
or selects a provider endpoint.

## Gateway operation and cost ownership

The Gateway advertises `crawler-intelligence-v1` on its authenticated
capabilities route. Requests use saved profile/model identities, bounded source
windows and existing Gateway chat/tools authority. Android sends no provider
endpoint supplied by a source or model. Cloud routes require both explicit app
permission and a host-owned registered profile with current reviewed pricing,
credentials and an enforceable billable output limit. Missing or expired
pricing stops paid work. Setup and protocol details are in
[`gateway/CRAWLER_INTELLIGENCE.md`](../../gateway/CRAWLER_INTELLIGENCE.md).

The durable ledger admits reservations before physical dispatch and shares
spending across dedicated crawler jobs and roles under the original research
root, bounded by the saved dedicated policy and a hard USD 0.50 ceiling. A new
job or policy does not replenish that root. Generic Retrieval plugins use their
separately configured durable conversation-turn ledger; the two feature budgets
do not form a universal combined cap. The processing-owner boundary prevents
duplicate inference for the same acquisition without merging those ledgers.
Cancellation closes the upstream response before
the physical inference lease is released. Missing provider usage remains an
unknown held amount, never a reported zero-cost success. GET observes the
original operation; it does not submit a replacement inference.

Cloud prices in documentation are illustrative configuration values, not
provider quotes or benchmark measurements. Local ledger cost of zero does not
measure electricity, hardware cost, GPU time or paid-provider invoices.

## Retained validation

The evidence directory is
[`evidence/crawler-ai-workforce-2026-12-13`](evidence/crawler-ai-workforce-2026-12-13).
Each receipt binds the sources actually exercised. Counts from older runs are
not added to their reruns.

* `managed-host.json` and `.log`: 46 passing Kotlin/JVM tests of production
  coordination, evidence, source policy, persistence and search routing. The
  runner declares Android, HTTP, Room and other boundary ports explicitly.
* `settings-host.json` and `.log`: 32 passing settings, migration, import/backup
  and presentation cases, with zero skips.
* `settings-ui-symbol-review.json`: source-level inspection of current Compose,
  Hilt, network and call signatures. This is not compiler or device evidence.
* `matched-benchmark.json`: 64 matched operations across the same eight
  synthetic sources, including duplicate, late, multilingual, contradictory,
  irrelevant and injected material. The real Gateway contracts, projection,
  ledger and cache run with an explicitly synthetic provider adapter.
* `backend-host.json` and `.log`: the combined Gateway suite passes 142 tests,
  including all 18 crawler cases and the incoming Retrieval local-route,
  private-inference, scheduler, memory and selected-dispatch regressions. The
  companion runs 56 tests with 55 passes and one existing optional HTML-extractor
  skip. These exercise their real service, storage, transport and durable-state
  owners using synthetic inference and captured or loopback fixtures. The
  receipt binds 47 stable source files and identifies the unavailable pinned
  HTML extractor. Four benchmark regressions and seven GatewayCheck cases also
  pass together with `python3 -S`, without site packages. Both incoming Retrieval
  suites are explicitly included in the canonical Gateway gate.

The matched benchmark records host processing time, adapter calls, passage
coverage, grounding, comparisons, cache behavior and observed local ledger
amounts. It does not measure real model accuracy, provider latency, native GPU
throughput, thermal behavior, battery use or actual provider bills. No ChatGPT
equivalence or end-to-end live-model qualification is claimed.

The first canonical integration run exposed a stale readiness-v2 assertion in
concurrent commit `1c9aa45d9` and a benchmark import path that shadowed the
Gateway package for later tests. The assertion now matches the implemented v3
contract while preserving all rejection cases; 110 qualifier tests pass. The
benchmark restores its original import path after loading production owners.
The combined eleven-case discovery verifies the affected import order.

## Integration and publication gates

Run `bash scripts/validate-local.sh fast` after refreshing the repository
inventories and Gateway package manifest. The bounded Kotlin runners supplement
the canonical checks. They do not replace the full Android build, Compose/Hilt,
minification, signed APK, Windows packaging or other required hosted workflows.
The local full-Android memory gate must not be bypassed when its required
headroom cannot be established.

Before each push and merge, fetch the shared branch and preserve new commits.
Merge requires the current candidate and base to satisfy the repository's
required verification and CodeQL checks. Main must then independently pass the
release workflows. The existing version request remains Android 0.9.66.19
(153) and Gateway 18.1.6. Only an observed non-draft release with the expected
verified artifacts establishes publication. The task checkpoint records
current integration/publication status separately from this implementation map.

## December 14 integrated cache and profile repairs

The follow-up working tree based on `172af9a4c19420e3ac03cab9c9797375916a3996`
repairs observed integration defects without promoting broader acceptance:

- Encode capture time, original capture identity and content hash explicitly. Legacy records without complete identity remain inspectable with unknown age and cannot enter automatic reuse.
- Derive each job's cited source identity from its own job and the original capture, so another query cannot replace historical findings. Reject changes to committed capture fields.
- Retain HTTP freshness through managed and search-stage wrappers. New calls require fresh, authorized, intact captures and enabled caching before reusing a completed job.
- Keep exact-call replay and unfinished-operation recovery idempotent. A new call can retry an exhausted partial acquisition; pending model inference keeps its original operation and submission.
- Reject ambiguous saved Gateway identities and render one disabled menu choice per duplicate identity. Unknown legacy retrieval times are shown explicitly.

The retained current host receipts record 125 Retrieval tests, 58 managed-crawler
tests, 43 acquisition tests and 33 settings/presentation tests. These suites
overlap; their counts are separate observations, not a unique-test total.
Compilation and execution succeeded against the recorded working-tree source
hashes and approved dependencies. The baseline Android APK and Kotlin-lint
workflows on `172af9a4` passed; those baseline results do not qualify the follow-up
source. Exact follow-up hosted CI, independent main checks and verified public
artifacts remain mandatory.

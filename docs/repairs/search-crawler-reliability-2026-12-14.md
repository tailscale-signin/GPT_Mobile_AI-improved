# Search and crawler reliability implementation

## Accepted scope and revision

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
- Target: existing draft PR #2651, `feature/windows-native-benchmark-kit`.
- Starting head: `ae8cddcb582ab8cd9d17234403a8404e27a418f9`.
- Integrated concurrent head before final validation: `a74c4174e8fffdb88efe44a4b5f6a85994021c17`. The benchmark/watchdog commits, the diagnostic/execution-budget change, and subsequent benchmark observation fixes were preserved. A stale-parent publication was refused before the branch moved; the combined source was then requalified. Unchanged executed owners retain valid exact-byte receipts; the final inventory-dependent dispatch test was re-executed.
- Base at acceptance: `main`, `6435462ac6f306d63b720205a9f2aafc33de1e4d`.
- Audit source head: `e62961be0c5ceb7447e162d6c2d705b7941ab2e6`; captured diagnostic build: `866c2ab0c6f9aebbe91f690af7db2266cc6356b9`, 0.9.66.19 (153).
- Intent: implement SC01–SC30, preserve existing grants and concurrent changes, validate affected behavior and update the existing draft branch.

The retained capture contained two failed app-assisted search attempts and no executed crawler/page-reader operation in the selected conversation. Static crawler findings and default-setting improvements are therefore distinguished from observed failures. The original byte-budget exhaustion reports were a different capture; this implementation does not relabel the present capture as exhausted.

## Effective defaults and compatibility

New settings retain Gateway as the optional evidence helper, no implicit AI fallback, adaptive strategy, eight acquisition workers/two inference slots/100 pages as ceilings, caching and verification. Everyday work begins with two workers, a five-source target and two page reads; Instant retains its smaller three-source allowance. Routine managed reads default to ten selected pages and two acquisition workers, without following links; an explicitly requested page count remains bounded by saved ceilings. Single-URL reads remain one page at depth zero. Explicit deep crawling follows scoped links (default depth two) within saved ceilings. Lower saved limits still win.

`SearchSafeSearch.MODERATE` is the default. Native DuckDuckGo and Brave receive explicit supported filtering values; Firecrawl and Exa receive their documented boolean moderation parameters. Unsupported Moderate routes are labeled rather than represented as filtered. Strict refuses a route without a compatible strict setting before network dispatch. It does not equate boolean moderation with a documented strict level. Provider filtering remains provider assurance, not a guarantee that every returned page is suitable.

Native AUTO/Termux no longer advertise an unapplied date filter. Direct compatibility callers receive an unsupported-filter notice, while aggregate results retain per-engine capability evidence. DuckDuckGo HTML/Lite are identified as one provider family. Only selected, authorized independent engines can provide fallback evidence; no provider or cloud permission is added automatically.

The optional **Use everyday defaults** action resets helper routing/strategy and conservative acquisition preferences only when chosen. Loading saved settings does not reset routes, disabled features, reader selections, explicit SafeSearch Off, or stricter/lower limits. New profiles select the native reader only on their first permitted crawler enablement. Restored profiles retain ambiguous/empty reader selections; the UI explains how to select a reader. Jina and external readers remain opt-in.

Cloud budget labels and receipts explicitly limit their meaning to **helper inference**. Search/crawler API charges, final-writer costs and the separate retrieval/crawler budget owners are not silently included. A positive dollar ceiling never grants cloud permission.

## Audit requirement map

| ID | Implementation and verification target |
| --- | --- |
| SC01 | Shared normalized source delivery accepts `results`, retrieval `sources`, structured MCP and retained payload envelopes; preserves dates, origins, captures and partial metadata. Retrieval delivery and app-acquisition regressions exercise the formerly empty consumer path. |
| SC02 | Current-turn source intent distinguishes factual search, reading and explicit capability diagnostics. Authorized deferred catalogs retain their identity and pending discovery path; unavailable diagnostics receive a concrete task outcome. |
| SC03 | Caller-derived deadlines leave delivery reserve; optional helper/model/progress work is bounded, Gateway capability probes are coalesced without extending positive freshness, and completed sibling evidence survives timeout. Aggregate queue/recovery/refill waits use the same caller deadline. Parent cancellation still propagates. |
| SC04 | Typed search failures distinguish timeout, permission, DNS, empty evidence, malformed contracts and budget exhaustion. A durable application-owned explanation is emitted before terminal pre-writer failure; retry metadata identifies a new user turn instead of an automatic retry loop. |
| SC05 | Explicitly named authorized connector groups receive one bounded live refresh; unrelated MCP services are not warmed. Existing schema quarantine and permission admission remain active. |
| SC06 | Discovery misuse retains the existing one-repair boundary. Deferred source catalog lookup is recorded as pending discovery rather than proof that a capability is denied or absent. |
| SC07 | Answer delivery and requested-task execution are persisted separately. A response may complete while source diagnostics correctly record `NOT_EXECUTED` or partial coverage. |
| SC08 | Known missing source capabilities terminate diagnostic setup before unnecessary Pro planning/review/model work; pending discovery remains actionable. |
| SC09 | Self-contained source diagnostic turns are grounded in the active request and do not inherit an unrelated earlier factual answer. A page scrape does not count as a crawler test. |
| SC10 | Transport observation uses the actual child execution receipt, parsed-source counts remain separate, snippets are labeled `SNIPPETS_ONLY`, and source-text reviews with contradictions cannot pass verification. Filtering capability, configured routes and observed dispatch status have separate meanings. |
| SC11 | Effective policy/progress reports actual executable call and result-byte limits, instead of presenting a max-int configuration sentinel as unlimited executable work. |
| SC12 | UTF-8 receipts distinguish initial retained payload, retained evidence and projected delivery before final admission. Redundant full retained copies were removed. Existing final ToolExecutionBudget projection settlement/refund behavior is retained and behavior-tested. |
| SC13 | Redacted typed source-policy snapshots are captured before acquisition as protected run-linked checkpoints and logs. No queries, credentials or private endpoints are admitted. The existing combined-policy snapshot table contract is preserved. |
| SC14 | Retrieval progress exposes meaningful acquisition/model/source/verification counts and partial/timeout states; unobserved or empty counters do not imply successful work. |
| SC15 | Native AUTO/Termux date capability is truthful; supported API providers retain real recency mapping. Aggregate per-engine unsupported-filter metadata remains visible. |
| SC16 | Saved profile routing is preserved and configuration readiness is distinguished from observed health/dispatch. Explicit preset, primary/fallback identity and inherited limits are reviewable in settings. |
| SC17 | UI and machine-readable receipts identify helper-only cloud accounting and separate provider/main-model fees. Existing spending reservations and cloud permissions remain authoritative. |
| SC18 | Versioned reader-selection migration distinguishes new first enablement from intentionally empty saved selections. Native reader selection requires current service/reader permission and does not override denials. |
| SC19 | Everyday source/page/worker targets are smaller than the retained deep ceilings. Single-URL/robots/redirect traffic does not consume multiple content-page slots. |
| SC20 | Complete bounded robots acquisition is parsed before model-output truncation, with a 1 MiB document limit and bounded aggregate cache. An incomplete/unparseable policy fails closed. |
| SC21 | Native cached failures preserve typed source HTTP status; cached 404/410 robots responses are treated consistently as missing policy instead of parsed human error text. |
| SC22 | Native policy checks run before each redirected content request. Robots acquisition occurs outside occupied HTTP permits to prevent nested-permit deadlock. |
| SC23 | Requests and policy matching share `GPTMobileCrawler/1.0` and its product token. |
| SC24 | Android and companion robots matching normalize percent-encoded unreserved bytes, preserve reserved octets, handle UTF-8 and specificity, and avoid attacker-controlled regex backtracking. |
| SC25 | Source-origin cooldown and pacing are shared across readers/jobs; typed Retry-After survives durable job resume. Rate limits, authorization/challenge refusals and robots blocks do not trigger reader bypass. |
| SC26 | Final URLs and redirect scope are checked. Only observed seed bare/www canonical redirects may expand scope after protected acquisition. Managed remote readers require a declared contract and matching source/redirect receipt labeled `REMOTE_PROVIDER_ATTESTED`; this is distinct from locally observed enforcement. Explicit direct Jina reads retain an unverified-policy label and cannot serve as managed crawler fallback. |
| SC27 | Selected native reading is tried first; page count does not rotate acquisition into external paid/public-sharing readers. Existing explicit selection and authorization checks remain. |
| SC28 | Robots and redirect requests still consume physical request/byte budgets while remaining distinct from acquired content-page counts. One-page, redirect and hard-budget regressions cover the boundary. |
| SC29 | Shared SafeSearch policy is app-owned, applied to direct and aggregate native/MCP paths, and included in shared-cache identity. Remote schemas cannot forge native enforcement. Extra required MCP arguments cannot bypass filtering; changed native policy refuses stale dispatch. |
| SC30 | Selected independent-provider evidence survives a sibling failure, unsupported strict route or provider cooldown. No new provider is selected or authorized by fallback; same-family DuckDuckGo frontends remain accurately identified. |

## Additional integration corrections found during implementation

- Filter enforcement metadata is stored in typed app-owned tool-definition fields, not untrusted JSON-schema extensions; the strict contract compiler therefore remains unchanged.
- Direct MCP search recognition for filter enforcement is independent of aggregate query-mapping compatibility.
- Shared search identity partitions cached results by saved filter policy so an OFF-to-STRICT change cannot reuse weaker results.
- Provider precheck refusals report filtering as not dispatched, rather than claiming a request applied the parameter.
- Crawler companion declarations use a bounded standard schema annotation that survives the SDK mapper and existing strict validator; no validator relaxation was added.
- Worker/resource queue waits and optional recovery/refill admission are included in the remaining acquisition deadline.
- Explicitly requested source preflight waits for catalog completion inside its existing deadline; unrelated connectors keep their lazy discovery path.
- Effective-policy diagnostics include chat-level tool disablement and translation-only voice restrictions as well as profile settings.
- Recognized access challenges, consent gates and script shells produce typed refusals that stop managed reader fallback; ordinary empty extraction retains permitted fallback.

## Validation

The [evidence directory](evidence/search-crawler-2026-12-14/) contains the executed receipts, source fingerprints, declared host boundaries and test logs. [active-receipts.json](evidence/search-crawler-2026-12-14/active-receipts.json) distinguishes current qualification from retained pre-integration receipts. Final repository/build status is recorded in [validation-summary.json](evidence/search-crawler-2026-12-14/validation-summary.json).

| Executed scope | Result |
| --- | --- |
| Settings/defaults, migration and saved limits | 40 passed |
| Source intent, diagnostics, effective policy and shared filtering identity | 29 passed |
| Native provider requests, filter enforcement, selected fallback and search deadlines | 77 passed |
| Retrieval production owners and partial delivery | 141 passed, including the concurrent routing regressions |
| App-assisted dispatch / reservation prerequisite | 8 passed / 8 passed |
| Tool-budget, projection and recovery contracts | 97 passed, including the concurrent budget changes |
| Answer delivery and requested-task outcome separation | 52 passed |
| Managed crawler acquisition, robots, redirects, cooldown and refusal policy | 102 passed |
| Native reader with real pinned Ktor/OkHttp and local HTTP servers | 18 passed |
| Companion Python | 60 run: 59 passed, 1 optional extractor test skipped |
| Existing criterion/receipt qualification refreshed after the envelope change | 13 passed |
| Canonical repository fast gate | 1,662 run: 1,652 passed, 10 environment-dependent skips; remaining gate checks passed |
| Changed Kotlin formatting | 72 files passed ktlint 1.3.1, including refreshed generated owners |

Some suites share tests and owners; these counts are not an additive distinct-test total. The companion skip is `test_actual_html_worker_preserves_acquisition_identity_and_untrusted_text`: the optional pinned `trafilatura==2.3.1` extractor is not installed in this environment. Its test and dependency requirement remain unchanged.

The normal Android test suite also contains new resolver/preflight, deferred-catalog and direct MCP filter regressions. The focused host ports do not establish Android repository/session/UI integration, Room behavior, a physical Gateway connection, live paid-provider availability, device performance or release qualification. Native HTTP fixture tests exercise real transport against local servers, not external services.

Before the final concurrent integration, local Android compilation reached `:app:kaptGenerateStubsDebugKotlin` and stopped with `java.lang.OutOfMemoryError: Java heap space`. The repository's memory settings were retained. This is a local resource failure, not a passing compilation; the final combined source, Android integration classes and resulting APK still require hosted qualification. Build analytics were disabled using ObjectBox's supported environment setting, which the repository already uses in CI.

The existing intelligence criterion receipt was re-executed when its source fingerprint became stale; its historical receipt was retained with explicit supersession metadata. Missing historical public Git fixtures were restored with exact identity checks instead of changing test pins. The new crawler policy wrapper has a reviewed statistics-coverage row; the coverage checker and repository limits remain intact.

## Provider references checked for parameter mapping

- [DuckDuckGo Safe Search parameters](https://duckduckgo.com/duckduckgo-help-pages/features/safe-search/)
- [Brave Web Search GET reference](https://api-dashboard.search.brave.com/api-reference/web/search/get)
- [Firecrawl Search API](https://docs.firecrawl.dev/api-reference/endpoint/search)
- [Exa Search API](https://exa.ai/docs/reference/search)
- [Perplexity Search API](https://docs.perplexity.ai/api-reference/search-post)

The public references support provider parameter mapping. Local source hashes and executed regression receipts establish implementation evidence; the references do not establish that a live user credential or provider account is currently operational.

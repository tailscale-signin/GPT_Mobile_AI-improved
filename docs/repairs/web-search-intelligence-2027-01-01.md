# Web Search Intelligence 2.0 implementation ledger

## Accepted scope and source

- User: implement the complete Web Search Intelligence 2.0 design; Ultra acquisition is exactly **180 seconds**.
- Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
- Integration target: existing draft PR #4432, `fix/gateway-sleep-aware-readiness-20261231`.
- Isolated working branch: `work/web-search-intelligence-2`.
- Initial implementation head: `a63ead42e7fc0589b6b0f8c0ec2461981b23032a`.
- Main/base: `654d0de2e860e0597dfd079f1f850698c5a9a6bc`.
- Validated integrated source: `2e2a060b5acc7069a000ff50252fbfd40e6590a5`, including the concurrent Intelligence 4.0 changes and Image Studio integration through `fea5cfe82a`. Later remote changes require separate reconciliation evidence.
- Preserve concurrent changes, existing slider identity, source authorization, privacy, cancellation, output reserves and truthful completion.

## Ownership and acceptance

| Requirement | Implementation owner | Acceptance evidence |
|---|---|---|
| Persistent engine and page/reader performance; useful evidence, bounded retention, reset | Search health, search tool, URL reader and performance storage | Restart/decay, relevance-first selection, timeout/cancellation and attribution tests |
| PRO facet coverage; Ultra delegated acquisition; shared evidence and deduplication | App-assisted acquisition, topic plan, work scheduler and Ultra session | Distinct assignment, duplicate coalescing, bounded crawl and retained evidence tests |
| Ultra 180-second window, coherent mode admission and Gateway parity | Intelligence policy and Gateway research policy | Effective window and outer-deadline regressions on both routes |
| Provider-specific controls, honest observability and bounded billing | Search adapters and provider request integration | Real serialization/capability and unsupported-parameter regressions |
| Settings, learned-preference reset, truthful previews and source states | Existing web settings and presentation boundaries | Wired action and existing UI/progress behavior checks |
| Integrated qualification and branch reconciliation | Integration owner | Focused executable tests, generated references, lint and exact-revision CI |

## Implemented behavior

- The accepted Ultra turn owns a **180,000 ms acquisition ceiling**. Search, read and crawl admissions consume the same remaining window; sibling calls cannot renew it. Acquisition can finish early when evidence is sufficient. Synthesis and final delivery remain separate from acquisition.
- Android persists bounded, decaying engine, publisher and reader observations through the existing encrypted state store. It measures useful outcomes separately from empty/irrelevant responses, failures and censored cancellation. Compatible PRO/Ultra history supplies Instant with usefulness priors; mode-specific latency remains separate.
- Learning follows the existing eligible-history/search-reuse preference; this feature does not add a new explicit opt-in. Conversation ownership, current privacy/temporary status, current plugin enablement and settings are checked again at completion. Reset invalidates in-flight learning. Routing records contain opaque identities and coarse contexts, not raw queries, URL queries, credentials or page bodies.
- Schema-admitted provider hints distinguish direct Exa from routed adapters, preserve safe-search constraints, bound context fields and avoid automatically enabling opaque expensive deep modes. Pagination is included before checking mode compatibility.
- Ultra uses explicit topic assignments through the existing authorized acquisition owner. Search and page reads overlap, exact request leases avoid duplicate work, and acquired page text upgrades an earlier preview without inventing additional sources. Shared budgets, reader permissions, cancellation and citation provenance remain authoritative.
- A remaining Ultra evidence gap can use the already admitted crawler for a small, same-policy frontier. This does not enable a reader, cross a robots/access restriction or create fresh time/call/cost budgets.
- Gateway persists an independently scoped performance book in its existing owner-encrypted store and runs bounded logical acquisition assignments without starting additional model instances. Android sends fresh retention controls only through the verified Gateway route; unsupported optional fields are not sent to old hosts.
- Gateway integration retains exact-read and cross-query source reuse, question-ranked passages, the existing pre-draft advisory reviewers and protected final-writer capacity. Network assignments and advisory model reviews have separate progress identities and accounting; an acquisition worker is not reported as an extra model invocation.
- Settings provide a local learned-preference reset and truthful observation status. Existing slider identity, PRO/Ultra styling, live previews and unrelated screens remain unchanged.
- App-authored acquisition events carry a run-scoped assignment identity and monotonic search/read/terminal state. The existing Ultra preview renders concurrent logical retrieval workers separately from actual model invocations. Completed, cancelled and unavailable workers stop animating; ordinary preview summaries remain immutable.

The interactive acquisition policy and automatic source guidance cover all seven slider levels:

| Mode | Shared acquisition ceiling | Suggested sources |
|---|---:|---:|
| Instant | 3 seconds | 1–2 |
| Fast | 6 seconds | 2–4 |
| Medium | 20 seconds | 4–8 |
| High | 30 seconds | 6–12 |
| Extra High | 60 seconds | 10–20 |
| PRO | 120 seconds | 20–40 |
| Ultra | 180 seconds | 40–100 |

Source bands guide fresh automatic research plans; they are not quotas or evidence of completed reads. Explicit source goals and accepted hard budgets remain authoritative. The acquisition ceiling does not delay first useful output or require using the whole window. Existing saved and explicitly admitted standalone crawler contracts remain intact; an interactive child receives the smaller remaining allowance.

## Reused application contracts

The design extends the existing owners instead of creating a second search stack. The following accepted requirements already have implementation owners and are retained through this change:

| Requirement | Retained owner and integration |
|---|---|
| Turn mode snapshot, shared physical call/page allowances, live permission checks | `AdaptiveWebSearch`, the accepted invocation context and existing tool admission; expiry now also withdraws network tools before synthesis |
| Instant bounded hedge, physical attempt settlement, fallback and cache freshness | `MultiEngineSearchTool` and the existing result-reuse policy; learned observations now guide eligible routes without granting access |
| PRO missing facets, corrections, contrary reports and early stopping | `SearchTopicPlan`, `ClaimEvidenceGraph`, `ResearchAcquisitionPlan` and app-assisted research; search/read overlap now preserves their evidence and stop conditions |
| Evidence identities, exact passages, citations and output capacity | `UltraSearchEvidence`, `SearchEvidenceContract` and context admission; page upgrades retain citation positions and preview reuse never claims a new page read |
| Source review, related-origin grouping, dates and partial evidence | Existing `SourceReview` and source drawer; publisher groups remain distinct from proof of independent corroboration |
| Gateway model capacity and selected model identity | Existing inference lifecycle and admission; logical network assignments do not create extra model instances |

The existing search-reuse setting also disables learned routing and retention. Reset clears learned preferences, while real authentication/rate-limit/challenge cooldowns continue to apply. An offline device or a changed network context does not become negative evidence about every remote service.

## Validation status

The following results qualify the stated scopes at integrated source `2e2a060b5acc7069a000ff50252fbfd40e6590a5`. They do not establish full Android, device, deployment or release qualification.

| Check | Observed result | Evidence |
|---|---|---|
| Canonical `bash scripts/validate-local.sh fast` | Exit 0; 1,860 tests reported in 201.339 seconds, `OK (skipped=10)` | `build/web-search-validation/validate-fast-final.log` |
| Maintained acquisition host fixture | Compilation and test exits 0; **313/313** tests, 35.218 seconds | `build/web-search-validation/acquisition-final/receipt.json`, `compile.log` and `junit.log` in the same directory |
| Native URL reader host fixture | Owner/test compilation and test exits 0; **54/54** tests, 11.84 seconds | `/workspace/scratch/61ea8b918d06/read-url-final-integrated/receipt.json`, `compile-owners.log`, `compile-tests.log` and `test.log` |
| Integrated Gateway selection | Exit 0; **307/307** tests, 34.783 seconds | `build/web-search-validation/gateway-final-receipt.json` and `gateway-final.log` |
| Acquisition preview and Gateway activity projection | Compilation and test exits 0; **14/14** tests, 0.183 seconds | `/workspace/scratch/61ea8b918d06/research-assignment-preview-final-host/receipt.json`, `compile.log` and `tests.log` |
| Seven-level source guidance | Compilation and test exits 0; **4/4** tests, 0.035 seconds | `/workspace/scratch/61ea8b918d06/research-source-guidance-final-host/receipt.json`, `compile.log` and `tests.log` |

The canonical fast run passed its architecture/reference, resource, regex and provenance checks. It checked 4,057 literal regex patterns with zero errors, explicitly skipped 286 dynamic patterns, and checked 71 XML files. Its ten test skips remain skips. Fixture messages about instrumentation, artifact verification or required checks are not evidence of a real device run or live PR qualification. JNI preparation and QNN provenance checks do not establish model execution.

The final Gateway run covers acquisition windows, learned performance, assignment delegation, automatic crawling, web intelligence, exclusive tools/contracts/restart, local adapters, automatic mode, reasoning policy/capabilities/restart and exclusive vision. It supersedes the earlier pre-image Gateway result for this integration. Its generated manifest SHA-256 is `5edb574f277d930720f57ea5705c0117d200b4f87f9dd565f0664458f3f73591`.

### Compiled-source fidelity and scope

The host receipts record dependency identities, compiler/test commands, complete source files, extracted declaration bytes and explicit ports separately. Recorded source hashes were compared with the integrated checkout: acquisition has 103 matching whole-file entries and 28 matching declaration-source entries; native reader has 56 and 13; preview has 7 and 4; guidance has 3 and 5. There were no missing paths or hash mismatches. These counts include tests and repeated owners across fixtures. Acquisition and preview receipts retain the earlier checkout HEAD `2058cf26f98257b82d94912b6b594cdaa3cdd93e`; their recorded working-tree hashes, rather than that HEAD alone, bind their executed inputs to the integrated sources.

- Acquisition executes the whole acquisition owner, search adapters, shared request and evidence machinery, bounded crawl planning, assignment ledger and performance policy with explicit transport/Android/storage ports. Some context, serialization and accounting declarations are exact source slices. It does not compile the full application repository, database or production tool-budget implementation.
- Native reader executes the whole `ReadUrlTool` against real Ktor/OkHttp loopback HTTP, including URL/redirect/DNS policy, robots handling, page/request/byte accounting and performance observations. Android HTML/PDF/OCR, private-service authentication, persistence, model invocation and selected admission boundaries use declared ports. The final regression keeps document extraction outside HTML-only learned timeout priors.
- Preview executes the whole assignment projection, task models, privacy gate and Gateway activity parser. Run carriers use exact referenced declarations; Room carriers and the public-text sanitizer use explicit ports. This validates the private-values gate, not credential sanitization, Room persistence, `ApiState` flow integration, Compose rendering or device animation. The corresponding Android tests remain registered for CI.
- Guidance executes the whole effort/allocation/scope owners and four extracted existing regression methods. It verifies the seven accepted source bands, monotonic automatic goals, preserved explicit and legacy source goals, and unchanged optional-reader/gap/first-output guidance. It does not qualify settings persistence, serializer generation, accepted-plan fingerprints or claim verification.

### Concurrent branch reconciliation

Integration commit `6c7d0af3663ee76d4f40650c0846a37ff243d742` preserves the incoming preview and GitHub changes through `c638853b9970694c2d06cf54a63283f88da27561`. Generated inventory conflicts were resolved by running the repository generators against the merged source. The exact scoped-release check passed.

Post-merge comparisons preserve the original execution receipts. All 103 acquisition whole-file hashes and 28 compiled declaration hashes match; only the enclosing `ToolExecutionBudget.kt` container changed outside its compiled `Snapshot` declaration. All 56 native-reader whole files and 13 declaration slices match. Preview and guidance inputs, the 24 recorded Gateway source/test paths and the Gateway manifest also remain unchanged. The comparisons are recorded in `build/web-search-validation/acquisition-postmerge-comparison.json`, `native-reader-postmerge-comparison.json` and `other-fixtures-postmerge-comparison.json`.

These comparisons retain the stated host qualification for the merged acquisition, reader, guidance and projection inputs. They do not extend it to the complete incoming tool-budget implementation, Compose preview rendering or other Android integration. Those remain subject to the existing exact-revision CI gates.

The canonical fast validation was repeated against the reconciled production/test sources at `6c7d0af3663ee76d4f40650c0846a37ff243d742`: exit 0, **1,860 tests reported, 10 skipped**, in 177.248 seconds, with the generated-reference, package, resource and regex checks also passing. A documentation-only commit was made during that run; production and test inputs did not change. See `build/web-search-validation/validate-fast-postmerge.log` and `validate-fast-postmerge-receipt.json`.

The subsequent shared-branch GitHub review UI change at `40ca284c2a27abdecc87457564306587b474c4e2` was also preserved. Comparing all 187 recorded host source paths, declaration containers and manifest inputs against the qualified integration found no changes. `build/web-search-validation/latest-branch-fixture-comparison.json` records that comparison. Generated inventories were refreshed again for the new UI files. The follow-up CI-policy, authority, intelligence, Gateway, generated-reference, resource and regex checks passed; the new tree has 4,058 checked literal regex patterns with zero errors and 71 checked XML files. Full Android qualification of the incoming UI remains with its existing CI gates.

### Authorized-push integration

After explicit push authorization, the shared branch had advanced through `50d7360bcd8456566457c152f0dc4ecfac877079`. Its GitHub evidence, Instant visible-output and legacy-debug backup changes were preserved. The effort controller adds an unused preparation helper without changing acquisition budgets; the compiled chat acquisition slice, both bounded crawler bindings and live retention checks remain intact.

All three maintained acquisition compiler stages were rebuilt successfully against these merged sources. The first test JVM was interrupted by SIGKILL without an assertion failure. A single runtime-only retry used the same verified compiled files, 313 test classes/cases and assertions, and the same 60-second timeout with a 128 MiB test heap and SerialGC. **All 313 tests passed in 28.548 seconds**, exit 0, with no source mismatches. The original interrupted receipt remains at `build/web-search-validation/acquisition-authorized-push/receipt.json`; the successful linked receipt and log are in `build/web-search-validation/acquisition-authorized-push-runtime/`. No Android compiler memory gate was changed.

The native-reader and source-guidance owners differ only by that unused preparation declaration. Removing exactly the addition restores the previously qualified owner hash; neither fixture invokes it, and all remaining whole inputs and compiled slices match. Preview and Gateway inputs are unchanged. `build/web-search-validation/native-reader-authorized-push-comparison.json` records this bounded comparison rather than claiming full-file identity.

The merged CI workflow contains the exact union of all 21 web-search additions and 30 incoming additions: 474 unique selectors. Its success/failure-path regression passed. CI policy, authority, intelligence and Gateway architecture checks passed. The release-scope check identified five omitted incoming backup paths; those exact reviewed filenames were added, preserving all required workflows and qualification disclosures, and the scoped gate passed.

### Android environment result

Initial offline and online attempts using JDK 21, the repository's Gradle 9.8.0 and Android SDK 37 stopped before source compilation at resolution of the pinned Kotlin Gradle plugin 2.4.20. A bounded Gradle help/configuration run subsequently **passed in 59 seconds** using the current environment proxy and a process-scoped copy of the JVM truststore with only environment-provided trusted CAs. Repository dependencies, checksums and trust policy were unchanged.

Full Android compilation and selected test execution remain **not run**. The actual `python3 scripts/check_android_compile_memory.py --large-production` command exited 1 before compiler admission; `build/web-search-validation/android-memory-admission.log` records `status: UNKNOWN` because complete cgroup headroom was not visible. It reported `MemAvailable=2375294976` bytes and `MemTotal=10451402752` bytes against the required `11542724608` bytes (11,008 MiB). The gate refused compilation; no smaller-heap workaround or gate bypass was attempted.

The older auxiliary crawler host fixture reported the same 37 normalized compilation errors on the untouched implementation base and candidate, principally missing Android/MockK integration ports and older owner registrations. This remains a baseline fixture limitation, not a passing result. The maintained acquisition and native-reader results above qualify their stated changed paths independently.

Host tests do not establish measured live-provider latency, phone frame timing, installed Gateway behavior, Windows qualification or publication. The design's latency/cost improvement percentages remain evaluation targets.

### Draft PR integration on January 1, 2027

Recovered the local implementation through `eedc083e9d` and `70c6d49e5a` and reconciled it with PR #4432 through `a809245801d6e085e44728fca8afa190e64b9d88`. GitHub source commit `138f716e095617b3ed70da1c0ce2116842187b5b` contains the integrated Android and Gateway sources. The follow-up manifest binds all 954 packaged entries to that source. The local merge history is separate from the GitHub source commit.

- Preserved the delayed-progress deadline checks, unfinished research objectives, optional photo cancellation, Virtual Assist changes and emulator test time allowances. CI includes both sets of search tests once each.
- `ReadUrlTool` measures fresh reads and scores body relevance against the local question when present. `ResearchAcquisitionPlan` snapshots the order of equally suitable pages and isolates short-lived samples by network. Reset clears both recent and encrypted observations.
- `MultiEngineSearchTool` excludes provider-reported cache hits from timing and checks retention again at completion. Standalone service health is separate from chat preferences. The Gateway keeps the original permission and reset generation when attributing a completed read to an alternate backend.
- Android and Gateway use effort-specific timing. Compatible deeper research can inform usefulness without setting Instant latency. Tests cover provider caches, revocation, unrelated body text, cross-mode timing and late reader completion after reset.

| Local check | Result |
|---|---|
| Search acquisition JVM suite | 332 passed |
| Native URL reader with pinned JVM HTTP dependencies | 55 passed |
| Gateway research and integration selection | 310 passed |
| Assignment preview and Gateway activity projection | 14 passed |
| Seven-mode guidance | 4 passed |
| Kotlin lint on 57 changed files | Passed |
| Repository fast validation during integration | 1,863 tests reported, 10 skipped, exit 0 |

The host suites overlap. All 219 whole-file and declaration-container entries across the four JVM receipts matched the integrated sources, including repeated paths. A missing Python requests dependency was resolved using the project-pinned environment. An earlier acquisition run exposed lost short-term standalone routing. The final run restored the behavior and retained the preflight and physical-slot assertions. Full Android memory admission again returned UNKNOWN on this host, below the required 11,008 MiB. Android CI, physical rendering, installed Windows behavior and live latency remain separate qualifications.

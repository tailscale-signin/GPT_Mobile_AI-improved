# Instant to Ultra diagnostic implementation — 2027-01-01

## Accepted scope and branch

Implement the remaining failures identified in the user's seven-mode diagnostic review: useful answer capacity and supported reasoning controls, bounded and relevant acquisition, optional illustration latency, mobile answer layout, and truthful first-draw diagnostics. Preserve the existing seven-stop slider, Horizon PRO/Ultra presentation, accepted per-run appearance, explicit profile preferences, requested visual answers and unrelated work.

- Repository: `tailscale-signin/GPT_Mobile_AI-improved`.
- Existing draft PR: #4432, `fix/gateway-sleep-aware-readiness-20261231`.
- Initial remote head: `a9f0f97d11f4a6d838e75985111d7bd1d549df51`.
- Reconstruction base after workspace recovery: `1907edba4d402193218cefb5ad050ad922c89ecf`.
- Integrated concurrent head: `9169e07ec4afa790451abe828a92f3fceb6c2e99`.
- Main base: `654d0de2e860e0597dfd079f1f850698c5a9a6bc`.
- Local isolated branch: `work/instant-ultra-diagnostic-fixes`.
- Root owns integration, photo intent/direct-answer routing, generated metadata, validation and publication decisions. Parallel owners cover provider admission, search acquisition and Markdown presentation. No agent writes directly to the shared branch.

The captured build predates multiple fixes already on the PR. Existing Ultra acquisition is 180,000 ms; short-output reasoning guards, scoped evidence reuse, status-date checks, material review selection, bounded review recovery, team previews and Horizon effects are reviewed and retained. This change does not claim to have newly implemented those existing features.

## Implementation and acceptance matrix

| Requirement | Production owners | Focused regression evidence | Status |
| --- | --- | --- | --- |
| Fresh exact OpenRouter alias capabilities survive recognized same-model preferences without granting fallback, unknown preset or host authority | OpenRouterCatalogLimits, OpenRouterTurnReasoning | Catalog freshness, exact alias, explicit On/Off and serialized-control cases | Implemented; provider host passed |
| Intelligence answers and helpers retain useful output capacity within explicit user/provider ceilings | UsefulOutputBudget, ModelRequestPreparation, ModelOutputPreparation, OpenAIAPIImpl | 512/1,024 primary floors, 256/512 helper floors, actual wire-disable receipt, local toggle and context-repair cases | Implemented; pure admission host passed; full network client needs Android compilation |
| Acquisition retains the original deadline through progress suspension, reservations and alternate-reader/topic admission | AdaptiveWebSearch, AppAssistedSearch | Search/page progress suspension cases and prior-code negative control | Implemented; final source binding in evidence summary |
| Fast topic results do not cancel unfinished objectives merely because generic links arrived | MultiEngineSearchTool, ResearchAcquisitionPlan | Slower relevant sibling and passage coverage cases | Implemented; shared search host |
| Instant learns useful page extraction latency only within equal authority/relevance scores | ResearchAcquisitionPlan, AppAssistedSearch | Useful/failed observations, bounded origin-only history, expiry, stable sorting and authority cases | Implemented; shared search host and focused ranking rerun |
| Optional status portraits do not delay direct facts, repeat after cancellation, or grow into unrelated galleries | PhotoIntent, AutomaticEditorialPhotos, ChatRepositoryImpl, AppAssistedSearch | All-seven-mode single-portrait policy, cancellation at trace/progress boundaries, exact-once attempted callback | Implemented; final search and actual-trace hosts passed |
| Visual descriptions retain the bounded illustration completion window and explicit photo requests retain their normal tools | PhotoIntent, AppAssistedSearch, ChatRepositoryImpl | Explicit intent, landmark and slow-within-grace cases | Implemented; final search and actual-trace hosts passed |
| Direct cached status delivery requires a supported full event date; missing/conflicting dates return to the writer | AuthoritativeSearchEvidence, AppAssistedSearch | Dated bodies, title/publication-only dates, missing and conflicting evidence | Implemented; final search host and original cache-replay methods passed |
| Narrow fact/timeline tables remain readable across modes and font scales without destroying comparisons or citations | MarkdownPresentationPolicy, ChatMarkdown | Policy cases plus three new Compose geometry/link/transition tests | Policy host passed; Compose tests added to CI, not executed locally |
| Live trailing top-level headings wait for body content; final output and source offsets remain complete | MarkdownPresentationPolicy, SettledMarkdownRenderer, ChatMarkdown | Real Markdown AST, references, fenced/nested content and live/final cases | Host passed; native rendering remains unqualified |
| Minimal diagnostics retain only actual measured first-text draws, including with verbose capture disabled | RunDiagnosticJournal | Measured/unmeasured, deduplication, private/revoked permission and payload exclusion cases | Scoped journal host passed; physical frame presentation unmeasured |
| Existing all-mode review and empty-output recovery continue to work, including Ultra | IntelligenceExecutionPolicyTest, OutputLimitRecoverySessionTest | Real recovery tests with source-exact classifiers | Final source-bound 376-test host passed |
| Concurrent changes, exact release inventory and generated references stay consistent | Workflow, release scope, architecture/audit generators | Canonical fast validation and staged release-scope validation | Canonical fast and exact staged release-scope validation passed |
| The submitted revision qualifies before merge and publication | Existing required workflows and release policy | Exact-head CI, resulting-main checks and signed artifacts | Pending; no merge/publication claim |

## Design decisions

Reasoning capability is model/transport specific. Fresh exact catalog evidence can qualify controls for the same model; it does not invent unsupported controls or provider limits. A requested disable is distinct from a serialized disable, and neither is proof the backend complied. Explicit low user/provider ceilings remain authoritative. An automatic free-provider context repair cannot silently reinterpret its own reduced cap as a user choice.

The page performance history is process-local, bounded to 128 origins and 20 observations per origin, and expires after five minutes. It stores no query, full URL path or passage. Successful HTTP transport alone is not a useful extraction. Authority, relevance and freshness remain ahead of speed; mutable timing values are snapshotted before sorting.

Optional media owns its lazy worker before trace persistence or progress can suspend. Start and terminal persistence are cancellation-safe, an unsent cancellation is recorded as `dispatched=false`, and the terminal is settled once. Ordinary factual answers can proceed without waiting for an optional portrait. A visual task retains its existing short grace period. The writer receives a truthful attempted/ready distinction and cannot repeat an exhausted optional status-photo attempt.

Mobile layout uses the available message width and font scale. Fact/detail and timeline tables can stack, while numeric/model/product/option comparisons retain columns. All row widths are validated, even when classification samples only the first 13 rows. Existing Markdown annotations, citations, selection offsets and expanded-row state are retained. No new glow, logo, slider, preview animation or image geometry is introduced by this repair.

## Validation and evidence

Receipts, source hashes, declared host substitutions, commands and JUnit logs are preserved under `docs/repairs/evidence/instant-ultra-2027-01-01/`. The validation summary distinguishes final receipts, overlapping reruns, negative controls and unexecuted platform qualification. Original log bytes are preserved in `original-logs.zip`; readable log copies normalize trailing whitespace to satisfy the unchanged repository whitespace gate, with both hashes recorded.

- Provider reasoning/output host: **197 tests passed**, compilation and JUnit exit 0.
- Execution/recovery host: **376 tests passed** against the final frozen source; compilation and JUnit exit 0, `inputs_unchanged=true`. Earlier eight failures were traced to old harness substitutes that always denied stream recovery, omitted `finish_reason=length`, or returned gateway unknown outcomes unchanged. Replacing them with source-exact production declarations resolved all eight without modifying assertions or workflow production behavior.
- Search/acquisition/photo policy host: **278 tests passed** against the final frozen source, including visual-grace, dated replay and exact-once photo attempt refinements. The last fixture correction retained Instant’s intended primary-source projection while requiring both cited publishers in directly replayed dated answers.
- Actual ToolTraceSession photo lifecycle host: **4 tests passed** against the final trace/callback/grace implementation. It mocks the recorder persistence boundary; it does not qualify Room or live media transport.
- Markdown policy, actual parser/renderer and minimal journal host: **47 tests passed** (8 policy, 6 renderer/cache, 33 journal). Three unrelated provider-failure journal cases are explicitly excluded; the full Android suite retains them.
- Two original cache concurrency/expiry methods passed against the final compiled owners. The fixtures now provide a full event date; concurrency, TTL, reauthorization and deeper-mode assertions remain unchanged. A focused ranking rerun also passed **18 tests**, overlapping the final shared suite. Do not add overlapping reruns as unique tests.
- Prior-code negative controls reproduced both defects: Fast dispatched a page reader after expiry, and cancellation during photo-start progress persisted a start without its terminal. Failing control receipts are retained as expected failures.
- Changed-file Kotlin formatting: **35 changed Kotlin files passed** on the integrated tree.

The integrated canonical `bash scripts/validate-local.sh fast` passed with **1,863 reported tests, 10 skip records, no failures and no errors**, plus architecture, generated metadata, dependency, secret, Android regex and resource checks. Full logs and scope are recorded in `evidence/instant-ultra-2027-01-01/integration/`. The first attempt found a stale exact CI-selector expectation and fresh-workspace prerequisites; the expectation gained all 15 newly required classes while retaining strict equality, pinned requests dependencies were installed outside the repository, and 42 missing historical objects were restored and verified from an authorized same-project checkout. After refreshing generated references, the complete canonical run passed. No test or guard was disabled.

The initial workspace killed JVM compilers before tests ran, then went offline and restarted. No test pass is attributed to those attempts. Reconstruction used pinned source and immutable GitHub blob checkpoints. Dependency jars were checked against the repository's verification metadata.

Both unchanged Android compilation memory guards refused to launch full compilation: available memory was below the required 8,960 MiB, and cgroup observations were unavailable (`UNKNOWN`, exit 1). Their receipts are retained. No guard was lowered or bypassed. Host fixtures do not qualify full Android integration, complete OpenAIAPIImpl transport, Room persistence, Compose geometry, physical phone frames, live-provider reasoning compliance, latency, dollar cost or answer-quality gains.

## Metadata and concurrent integration

Concurrent backup and Virtual Assist commits through the integrated head are preserved. The workflow merged without conflicts; only three generated files conflicted and were regenerated from the combined maintained sources.

The architecture feature map was already within 29 bytes of its 512 KiB runtime cap. Four new source/test bindings were added by removing redundant cross-feature navigation references, while preserving every existing unique binding and every invariant. The cap and generator were not relaxed. Regenerate from the integrated tree before validation; retain all concurrent Virtual Assist and backup changes and their release entries.

The early Android regression command includes the new/modified provider, admission, search, photo and presentation classes plus both all-seven-mode policy/recovery classes. Existing full-suite tests, coverage requirements, memory admission and Required verification remain unchanged.

## Merge and publication policy

Recheck remote head/base before integration and use a fast-forward expected-head update. A changed head invalidates previous check evidence. Do not force-push or modify main directly.

The visible main ruleset requires strict current-head `Required verification` and `Analyze (java-kotlin)`. The aggregate rejects missing, failed, skipped or cancelled required jobs. Draft status must be cleared only when the candidate is ready. Publication additionally requires the manifest's resulting-main workflows, exact-revision phone/Windows sign-off, signing continuity, artifact identities and an unused version tag. The legacy branch-protection endpoint was unavailable to the integration; this does not establish absence of additional requirements.

Implementation, scoped tests, integration, merge, publication and installation are separate states. The implementation and source-bound host validation are complete for this submission. Required current-head Android/Compose/CI, resulting-main publication and physical-device qualification remain separate outstanding states.

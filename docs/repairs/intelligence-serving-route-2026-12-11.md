# Serving-route evidence and saved-profile reasoning enrollment

This D16 follow-up makes the existing matched-comparison workflow consume a
bounded serving-provider observation from supported responses. It also lets the
reasoning-repeat action enroll saved-profile runs under their original execution
policy. It does not establish a live matched result or a measured performance
improvement.

The change was developed on `work/intel28-route-evidence` from integrated source
`0fb461a060a9f7f77ca1ad1f67a638ab7f3d4e41`. The attached execution receipts bind
the tested working-tree bytes through file and declaration hashes; that base
commit alone does not identify the changed source.

## Response contract and production wiring

[OpenRouter's response guide](https://learn.openrouter.ai/courses/first-request/read-the-response)
documents the top-level chat response `provider` as the company that served the
request, alongside its `id` and `model`. The provider can differ between requests
for the same model. The implementation accepts this field only when the actual
successful response URL is the HTTPS OpenRouter chat-completions endpoint. It
does not use configured provider preferences as observed serving identity.

[OpenAI's Chat Completions reference](https://developers.openai.com/api/reference/resources/chat/subresources/completions)
defines `system_fingerprint` as backend configuration and `service_tier` as the
processing mode used. Those fields do not supply the serving-provider contract
used here. Direct OpenAI and arbitrary compatible endpoints remain unknown for
this particular matched-serving-provider condition.

The existing JSON and SSE decoders in `OpenAIAPIImpl` pass the decoded response
ID and provider to `ProviderResponseObserver` before emitting timing. A collector
exists per physical HTTP attempt. It retains a bounded provider name and a
SHA-256 response-ID hash, preserves conflicting or invalid metadata across later
chunks, and leaves an absent provider or response ID unknown. No extra generation
lookup or provider request setting is introduced.

`ProviderResponseTiming` carries that observation and the admitted physical
attempt's hash. `BenchmarkCaseExecution` copies both into the per-round timing
receipt. `BenchmarkServingRoutes` then checks those typed receipts against the
sample's admitted physical-request and invocation IDs. Every admitted physical
request and invocation must be covered, every round must be complete, and any
observed header generation ID must agree with the response-body ID. Truncated,
conflicting, foreign-owner, failed, and missing observations cannot establish
complete route coverage. A later successful retry cannot fill an earlier
attempt's missing route evidence.

`BenchmarkComparisonBinding` uses the typed reducer under comparison policy v3.
The settings receipt and configuration UI display its coverage and unknowns.
Imported flat `observedProviderRoute` or `servingProvider` labels are not an
alternate enrollment source. Quick retest uses positive observations to detect a
provider change and invalidates reuse on a route contradiction. A response body
ID also participates in physical-execution deduplication, so repeated receipts
cannot become independent trials merely by changing local admission IDs.

## Reasoning enrollment

`benchmarkReasoningTrial` now uses shared receipt admission without inheriting
the execution-mode comparison's exclusion of `PROFILE_SETTINGS_V1`. Its
population still binds the execution policy: saved-profile, deterministic and
intelligent runs cannot enter one reasoning population simply because their
model names match. Execution-mode comparison continues to exclude saved-profile
policy.

Unpaired reasoning runs are retained with
`PAIRED_REASONING_SETTING_NOT_OBSERVED`. Missing route, model, prompt-cache,
initial-request or reasoning-control evidence remains visible as exclusions.
The workflow does not change the user's saved reasoning setting. Full independent
runs, matching receipts and at least three eligible repetitions per variant
remain necessary before descriptive matched summaries are available.

## Focused execution evidence

| Check | Observed result | Scope |
| --- | --- | --- |
| `benchmark_observability_host.py` | 28 tests passed | Whole production comparison/route/reasoning reducers, selected exact production declarations and explicitly listed envelope ports |
| `benchmark_suite_history_host.py` | 3 tests passed | Actual Suite17/18/19 registry/builders, historical scoreboard behavior and comparison dependency wiring under the recorded host ports |
| ktlint 1.3.1 | Passed for 16 changed or new Kotlin files | Formatting only |

The [evidence directory](evidence/intelligence-serving-route-2026-12-11/) retains
the original compiler logs and source-bound receipts for these runs, plus
the non-mutating lint receipt. Each `junit-output.json` preserves the exact
captured output and its hash; readable text copies remove only trailing empty
lines. Dependency JARs were checked against the existing
pinned SHA-256 manifest before compilation. No binary artifacts are included.
After execution, the recorded source and harness hashes were checked against
the final files.

The behavior regressions include supported versus unsupported response
endpoints, header-only and missing-ID observations, sticky provider/ID conflicts,
forged flat legacy labels, foreign invocation ownership, missing physical
attempts, two attempts sharing an invocation with one unobserved, truncated
timing, changed quick-retest route, saved-profile reasoning enrollment, unpaired
exclusions, policy separation and reused response-body IDs.

These harnesses do not compile or execute the whole Android application,
Compose UI, Ktor dispatch or provider adapters. Their receipts identify the
production declarations and ports used. Integrated Android and repository gates
must be reported separately by the integration owner.

## Remaining qualification boundaries

- No live provider request, matched model experiment or device qualification ran
  for this change. The host tests validate evidence handling and admission, not
  model quality, latency or reasoning effectiveness.
- OpenRouter chat responses without the supported provider/ID metadata remain
  unknown. Responses API routes and custom endpoints are outside this producer's
  contract. An HTTP 200 or configured provider name cannot fill the gap.
- Assisted final-repair receipts currently retain reasoning controls without
  response timing/route observations. Their physical attempts remain in the
  sample's admitted request inventory, so these samples conservatively fail
  complete route coverage. This change does not silently promote them.
- An observed provider name does not identify a hidden model revision or prove
  that requested reasoning controls took effect. Other comparison requirements
  retain their independent evidence and exclusion rules.
- Historical exports are not regraded, rewritten or promoted to current
  execution evidence. Generated repository maps and combined validation are
  maintained by the integration owner after this focused commit is applied.

# Intelligence reasoning, comparison and elapsed evidence

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Parent task: implement the
28-action intelligence audit on the latest PR. This focused work starts at
`9a047fbd45bf6e516af057b07d77a41a2622bd26` on `work/intel28-provider`; integration,
generated maps and release gates belong to the parent branch. No provider model
trial, device run or publication is represented by the host receipts below.

## Implemented behavior

| Action | Implementation and boundary |
| --- | --- |
| D13 | `ReasoningDecisionEvidence` records the resolved Off/Auto/On request, saved Off application, requested task effort and actual serialized controls. Profile settings and per-case receipt UI explain the precedence. Existing dispatcher precedence is unchanged. |
| D14 | Exact OpenRouter catalog observation distinguishes missing/stale catalog, unknown model, custom endpoint, routing override, unsupported control, unknown fallback and intentional default. The receipt binds endpoint digest, configured model, catalog observation/digest, tool schema, tool replay and structured-output shape. Reported model IDs remain separate response evidence. Native DeepSeek is never inferred from an OpenRouter alias. Wire controls are unchanged. |
| D15 | Serialized controls, admission identity, response identity, acknowledged effort and observed token usage are displayed separately. Effective settings remain unverified. Existing owner-matched confirmation and positive reasoning-despite-disable guards are retained. |
| D16 | Existing mode comparison now accepts supported current suites. An explicit controlled reasoning repeat uses the user's already-saved setting and rejects other profile changes. It does not change saved Off. Enrollment fixes the original manifest/seed, build, policy, profile, context and initial wire output/tool/schema shape; observed model, route and cache conditions form separate strata. Three independent repeats are required for medians/p95. Failure counts and exclusion reasons remain visible; uncertain effective On is never claimed. Existing production engineering comparison remains the provider-trial entry point. |
| D17 | Quick retest UI identifies retained source, reused checks, fresh canary, expiry and unknown serving revision. Reuse additionally rejects changed measurement, scoring, fixture-set and fixture-execution policy versions. Existing route/model/settings/build/schema/TTL and contradictory-evidence invalidation remains intact. No reduction in setup time has been measured here. |
| D18 | Quick retest continues to require exact retained schema and new compatible canary evidence. The runtime owner implements compiled-schema cache authorization and serializer identity; this change does not turn cache reuse into probe success. |
| D19 | BatchRunner records monotonic admission, initial checkpoint, preparation, execution boundary, observation, cleanup, result preparation and terminal checkpoint intervals. CaseExecution supplies the exact inner monotonic origin and repair phase in the benchmark-owner commit. Retry intervals keep their actual offset. An interval-union reducer avoids overlap double counting and reports detailed unattributed time, invalid spans, clipping and truncation. Primary duration and first-progress/first-final-byte timing remain separate. |
| D20 | Efficiency shows observed first-pass workflows, additional calls, tokens per explicitly verified workflow step, all-in latency, valid speed case counts and qualified reference throughput together. Output totals already include reasoning tokens. Unknown usage/pricing remain unknown; recovery is not labeled wholly avoidable. |
| D25 | Comparison identities include suite, fixture set, seed, validator, execution policy, measurement/scoring version and installed APK. The former Suite-17-only acceptance/enrollment gates now replay the run's own supported suite. Equal export copies count once; conflicting run copies or shared physical executions cannot create independent observations. Historical grades are unchanged. |
| D26 | Derived evidence scope exposes raw model fixtures, assisted fixtures, additional repairs, bound production orchestration, verified production tasks, device execution proof and unclassified cases separately. Fixture passes cannot establish production, device or release qualification. Installed APK identity is retained. |

## Timing boundary

New terminal samples distinguish `admission_to_before_terminal_checkpoint` from
`admission_to_terminal_checkpoint_return`. The terminal write can contain only the
former; the following retained profile checkpoint persists the duration observed
after that write returns. An interruption before that later checkpoint therefore
keeps the honest earlier bound. The enclosing execution span establishes its
boundary but is excluded from detailed phase attribution, so it cannot conceal
unmeasured provider or tool time. Unknown legacy clock origins are not guessed.
Shared run preparation, final profile persistence and presentation remain in
run-level wall time/bookkeeping and are not silently attributed to the model.

## Validation

`scripts/validation/benchmark_observability_host.py` verifies pinned dependency
hashes, compiles production observability reducers and declaration slices with the
Kotlin serialization plugin, then runs focused JUnit tests. The source manifest
identifies exact working-tree bytes. It exercises real wire receipt parsing,
catalog lookup, profile comparison identity, interval union/timeline, matched
comparison, qualified efficiency and fixture evidence separation.

The host uses explicit Android annotation, DTO/native envelope and unrelated
capability-negotiation boundary ports. It does not replace the production reducers
under test. Native orchestration and device branches fail if called. It does not
qualify full Android/Compose compilation, BatchRunner lifecycle/storage,
ProviderAdapters transport, actual provider compliance or device execution.

The final observed receipt and logs are retained in
`docs/repairs/evidence/intelligence-provider-observability-2026-12-11/`.
The repository Quick retest regression additionally covers the four new policy
invalidation axes; it remains part of the normal Android unit-test gate.

Reproduce the scoped host check with a hash-pinned dependency directory:

```sh
python scripts/validation/benchmark_observability_host.py \
  --repo /absolute/path/to/checkout \
  --out /tmp/benchmark-observability \
  --dependencies /absolute/path/to/pinned-jvm-dependencies
```

Live matched reasoning/provider trials and device qualification require an
authorized configured route and an installed current artifact. Neither was
available for this host run. The implementation prepares and validates those
experiments; no post-change model-quality or latency improvement is claimed.

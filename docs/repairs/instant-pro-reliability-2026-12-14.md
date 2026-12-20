# Five-level chat effort and search reliability

The comparison in build 153 motivates these changes. Its eight runs are historical evidence only. None of the thresholds below are measured device results.

## Accepted defaults for new ordinary turns

| Slider | Persisted ID | Search dispatches | Results | Pages | Working tokens | Output tokens | General calls | Parallel engines | Verification searches |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Instant | INSTANT | 2 | 3 | 1 | 4,096 | 768 | 3 | 1 | 0 |
| Fast | FAST | 3 | 8 | 2 | 8,192 | 1,536 | 5 | 2 | 1 |
| High | BALANCED | 6 | 20 | 5 | 16,384 | 4,096 | 16 | 3 | 1 |
| Extra High | DEEP | 12 | 40 | 12 | 32,768 | 8,192 | 32 | 4 | 2 |
| Pro | PRO | 32 | 100 | 30 | 65,536 | 16,384 | 64 | 6 | 3 |

These are ceilings. A focused lookup can stop after one useful result. Fast runs focused lookups sequentially. A separate reader allowance lets Instant open one page when previews are inadequate. Verification shares the search limit. A successful preview does not automatically establish a fact. Pro seeks distinct publisher groups for material or disputed claims, attempts two independent page reads and targets three reads on broad research requests. A page or provider failure leaves earlier evidence and records unmet requirements. Grouping uses declared origins, domain heuristics and duplicate detection. It cannot establish editorial independence.

Explicit answer length, required history, attachments and project instructions can change the working window and reply ceiling. The accepted route and configured limits still apply. Translation, Combined, GitHub, recovery and delegated stages retain their specialized controls. Existing saved policy identities and explicit reasoning choices are preserved. A fresh slider turn with legacy profile reasoning off uses automatic negotiation. On OpenRouter, request only supported reasoning controls for the selected route. A Boolean-only control cannot establish intensity.

## OpenRouter host selection

For a fixed model on a direct global, EU or US OpenRouter connection, **Follow effort** asks OpenRouter to sort eligible hosts by latency for Instant and price for Pro. With provider fallback enabled, the router may try the next host in that order within the same request. The app omits alternate model IDs for both levels. As of 2026-12-20, an already permitted session identifier is scoped to the effective objective, selected model, region, request role and routing restrictions. Instant and Pro therefore use different explicit affinity keys, while repeated requests with the same objective keep their key. Privacy and the saved session-routing opt-out still suppress that identifier. Region, model ID, price ceilings, privacy restrictions and provider filters stay in force. The other levels retain normal routing.

OpenRouter's [prompt-caching contract](https://openrouter.ai/docs/guides/best-practices/prompt-caching) states that an explicit session ID replaces conversation-message hashing for sticky routing. Omitting the field alone does not reset implicit affinity. The app's scoped key separates its permitted objectives; observed serving-provider and cache receipts are still required to measure the routing result.

A manual provider order or sort, a model routing suffix, a route lock or a specialized translation request takes precedence. Select **Use connection setting** in the profile to clear its sort override. Automatic model aliases, presets and custom gateways do not receive automatic sorting. The request receipt records the requested strategy. Only router telemetry can establish the serving host, actual price or time to first token. A failed stream does not trigger a new paid request as part of this feature.

## Search and evidence lifetime

Health ranking uses recent success, latency and evidence quality. A cold Instant request with a fallback gets 2.1 seconds of a 3.6-second search window. A sole available provider can spend the remaining window. Preflight refusals release unused reservations. A native transport claim, ambiguous cancellation or timeout retains its reservation. An opaque provider can report only its app-visible dispatch. Internal provider requests need independent network observation.

Qualified previews can cross effort levels in the same authorized, non-private chat. Recheck grants, provider configuration and freshness before reuse. Follow-up previews keep the original expiry. Revalidate page access on new reads. Only narrow corroborated status answers can bypass a model in Instant. A detected conflicting report prevents automatic replay.

The run journal stores the selected policy at input and counters at completion, including logical queries, engine evaluations, preflight skips, physical dispatches, uncertain attempts, cache hits and page reads. It distinguishes target, accepted and serialized token limits. The final primary request observation may be absent for early failures and local cache delivery. Provider request receipts retain per-attempt controls. An absent acknowledgement remains unknown.

## Qualification

The in-app effort comparison offers a 30-repeat campaign with all five modes, matched fixtures and randomized blocks. Use **Follow slider for this experiment** to isolate slider effects. This tests model workloads. Live chat search qualification additionally requires separate fresh chat runs and exported run journals.

Generate the schedule and keep the original row order.

```sh
python3 scripts/qualify_adaptive_search.py --plan 153 --repeats 30 > trials.json
```

Use a single build, device, model, profile, permission set and matched network. Keep the prompt identical across each five-level block. Use a simple time-sensitive factual lookup with healthy configured providers, a direct offline question, and a complex material comparison requiring independent sources and substantial supplied context. Start each cold trial in a fresh chat. Immediately repeat each successful lookup in that chat before the evidence expires. Record the reuse run separately. The default plan has 450 cold trials and up to 150 warm probes. Do not discard failures or rerun only slow samples.

Fill the manifest using pseudonymous run and chat identities, the observed model, profile, network and prompt digest, and the fresh-chat and provider-health checks. Copy the transmitted request effort and admitted context from the request and journal. Grade correctness, unsupported verification claims, redundant searches and known-invalid dispatches against the answer, source records and network trace. Do not enter zero for an unobserved counter. Keep credentials and raw prompts out of the manifest.

```sh
python3 scripts/qualify_adaptive_search.py --check trials.json run-journal*.jsonl
```

The evaluator rejects missing, reordered or reused trials, inconsistent policy evidence, unknown dispatches, provider mismatches and failed reuse. It requires measured visible delivery and successful termination. Failed answers stay in the denominator and are excluded from latency medians. The Instant gates are at least 98% correct completion, median completion within six seconds for lookups and three seconds for direct answers, with at most two search dispatches. At 30 trials a single failure misses 98%. Complex Pro trials require readable sources from at least two groups, no unresolved acquisition gaps, and median page depth and admitted context at least twice Instant. These ratios operationalize the requested difference for this benchmark. Correctness and provider validity still require independent review.

The older benchmark_adaptive_search.py summary measures first visible text for smoke testing. Its short-run check cannot establish these acceptance criteria.

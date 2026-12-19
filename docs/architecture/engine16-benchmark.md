# Engine 16 benchmark and Intelligence Health Dashboard

## Reproduce the comparison

Use JDK 21 and Python 3.11 or later. Set `JARS` to the directory containing the Maven artifacts listed in `PINS` in `scripts/validation/gateway_remaining_jvm.py`. The runner checks every dependency digest before compiling either revision. From the candidate checkout run the following commands.

```sh
git worktree add --detach ../engine16-baseline c789d72128322d60c21287f3c7b2351dba159107
python3 -m unittest scripts.tests.test_engine16_benchmark scripts.tests.test_intelligence_range_benchmark
python3 scripts/validation/benchmark_engine16.py \
  --baseline ../engine16-baseline --dependencies "$JARS" --ultra \
  --seed 16 --repeats 100 > engine16-host.json
```

Omit `--ultra` for the five standard levels. Add `--fail-on-regression` to exit unsuccessfully after writing the report if a cohort regresses or misses a correctness check. The output binds the trial order, runner, compiler bridge, source file digests and base commit for each checkout. An edited checkout has `inputs_modified` set. Use the source digests to identify the measured code.

Each build gets 24 warm-ups per level. The measured workload cycles through three synthetic observatory records with unrelated content, an unsuccessful acquisition and a duplicate. Level order is randomized with the same seed. Kotlin runs the production effort budget or adaptive allocator, policy acceptance and restoration, evidence selection and excerpting. ULTRA runs PRO admission with the selected team allocation and the production handoff over two controlled drafts. The host check requires a preserved policy identity, enough allowance for the required tool, the single relevant record and, for ULTRA, the critic label. Host wall time covers those operations inside the JVM. The allocation fields are planned allowances, never billed token usage or actual searches.

## Optional loopback model

The local extraction probe needs a separately installed llama.cpp server and the same pinned SmolLM2-135M-Instruct Q4_0 weights used by the Gateway context qualification. Set `WEIGHTS` to the GGUF file. Run the server in a separate terminal and stop it after benchmarking.

```sh
printf '%s  %s\n' bcc3af2849ad6095af57e9b5cd43775256efdc66e306acb529172f92d0c04b03 "$WEIGHTS" | sha256sum --check -
llama-server --host 127.0.0.1 --port 61424 -m "$WEIGHTS" --alias engine16-local-probe \
  --ctx-size 2048 --parallel 1 --threads 1 --chat-template chatml --no-warmup --no-webui
```

```sh
export ENGINE16_MODEL_PORT=61424 ENGINE16_MODEL=engine16-local-probe
python3 scripts/validation/benchmark_engine16.py \
  --baseline ../engine16-baseline --dependencies "$JARS" --ultra \
  --seed 16 --repeats 3 --adapter scripts/validation/engine16_loopback.py > engine16-model.json
```

The adapter runs the same model for both revisions in randomized paired order, with seed 16, temperature zero and at most 32 output tokens. Each request uses the production-selected packet and an instruction to return only the integer. Time includes launching the adapter process. The measured workload excludes live search, actual dispatch to a team, Android rendering and device lifecycle. A real device or service harness can implement the same executable adapter interface. It receives one JSON request on stdin with the build, effort, repetition, allocation, question, source, packet and instruction. On stdout return one JSON object with a boolean `completed`, an `answer` string on completion and optional `tokens`, `tools`, `successful_tools` and `cause`. Only report measured values. Leave unavailable counters absent. Never write credentials or client data into the report.

The regression check flags a median or p95 increase above 20%, lost correct pairs, lower accuracy or completion, higher tokens per correct response, lower tool success or loss of previously measured coverage. A full sentence containing the expected number still fails the integer-only contract. A separate count of single-number matches helps diagnose formatting. The 3, 7, 13, 25 and 45 second goals refer to simple research at Instant through PRO. ULTRA has no independent time goal. A report with missing quality, token or tool evidence cannot establish the 40,000-token and 98% tool targets. Compare token totals only for identical workloads.

## Monitoring

Open the diagnostics Live tab for Intelligence Health Dashboard 3.0. The panel refreshes every five seconds and respects Pause. It uses up to 512 retained journal events for the selected runs, with separate model activity from the invocation ledger. Unknown outcomes, gaps and uncorrelated tools remain separate. Grouped causes count each affected run once per cause, including later recoveries. Page coverage and token usage measure acquisition and cost, without grading factual accuracy or hidden reasoning.

For eligible short Instant lookups, the existing writer can reduce its optional cap from 256 to 192 tokens after at least five comparable completed runs when at least 80% took more than three seconds. The admission freezes the sample set. Its one-hour lifetime, 16-sample limit, ownership checks, privacy revalidation and invalidation after partial or failed work also govern this adjustment.

## Observations on December 19, 2026

The baseline was the isolated commit shown above. The candidate was an edited worktree on that commit. Its seven input file digests, by filename, began with the following values.

| Kotlin input | SHA-256 prefix |
|---|---|
| AdaptiveIntelligenceController.kt | `4f5fc28c8222` |
| IntelligenceEffort.kt | `c139773cbe8d` |
| IntelligenceExecutionPolicy.kt | `f040ed1f67d9` |
| IntelligenceResearchPacket.kt | `2b8edfe53588` |
| IntelligenceWorkflowSession.kt | `4059c6299dec` |
| DelegationPlan.kt | `e6ad5602ef52` |
| UltraAgentPolicy.kt | `38b8de020918` |

The Linux JVM comparison passed all 600 checkpoint and packet checks per build. Each level had 100 measured trials. The table shows wall-clock milliseconds inside the JVM and planned limits for one simple fixture. Search counts and answer ceilings do not measure usage.

| Level | Median ms before → after | p95 ms before → after | Searches before → after | Answer token ceiling before → after |
|---|---:|---:|---:|---:|
| Instant | 0.273 → 0.268 | 0.460 → 0.552 | 2 → 1 | 768 → 384 |
| Fast | 0.295 → 0.283 | 0.488 → 0.583 | 3 → 1 | 1,536 → 512 |
| High | 0.301 → 0.280 | 0.508 → 0.610 | 6 → 2 | 4,096 → 768 |
| Extra High | 0.304 → 0.287 | 0.524 → 0.852 | 12 → 2 | 8,192 → 1,024 |
| PRO | 0.343 → 0.323 | 0.597 → 0.542 | 32 → 3 | 16,384 → 1,536 |
| ULTRA | 0.353 → 0.355 | 0.589 → 0.724 | 32 → 3 | 16,384 → 1,536 |

The p95 regression gate flagged High (+20.02%), Extra High (+62.47%) and ULTRA (+22.96%). The first implementation of classification had also triggered the median gate at all six levels. After changing to a single scan, all medians were within the tolerance. These submillisecond timings on a shared host vary with workload and JVM warm-up. The remaining tail regressions need an isolated repeat before performance sign-off.

The loopback probe used llama.cpp b13526 with the same seven measured inputs. Per build, the model completed 18 of 18 requests, returned the expected number as its only numeric value in 18 of 18 responses, and followed the integer-only instruction in **0 of 18**. Inspection showed full sentences containing the requested quantity. The initial run and the diagnostic repeat both failed exact scoring. The repeat kept the original prompt, stop rules and exact-answer criterion.

| Loopback probe | Baseline | Candidate |
|---|---:|---:|
| Reported tokens, 18 extractions | 1,432 | 1,433 |
| Median adapter time | 328 ms | 293 ms |
| p95 adapter time | 502 ms | 537 ms |
| Tool dispatches | 0 | 0 |

The exact-answer gate failed on both builds. No tokens-per-correct-answer score or tool success rate can be computed. These trials do not qualify the full research workflow or provide a matched comparison to the historical 95,004-token workload.

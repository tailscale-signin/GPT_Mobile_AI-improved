# Engine 20 qualification record

The [500-row inventory](../architecture/engine20-coverage.csv) binds each requirement to code checkpoint `4240139b3df727145871ab2f65ee12c90fbb9f55`. Its component owner is a repository path. A regression target identifies the relevant test or fixture. A blank target requires an explicit limitation. The inventory covers the code checkpoint, including the concurrent chart changes from `06f3129be`. It does not certify a later branch tip.

| Priority | Focused evidence | Partial | Unverified |
|---|---:|---:|---:|
| P0 | 67 | 49 | 4 |
| P1 | 151 | 149 | 40 |
| P2 | 12 | 21 | 7 |
| Total | 230 | 219 | 51 |

**Focused** means a narrow observation or test addressed the stated behavior, sometimes with isolated platform dependencies. **Partial** records relevant work with a material gap. **Unverified** means that the intended behavior has no demonstrated result here. No row confers full acceptance. Some tests ran before the final changes. A listed source is the location to inspect, even when the requested behavior remains incomplete.

## Reproducing the incident

The input was a description of three receipt shapes. The reconstruction does not claim to recover omitted private log bodies or unknown provider calls. The older recurrence supplied only a stop code.

| Comparison | Baseline | Observed head | Scope |
|---|---|---|---|
| Running build to observed PR | `73e24d7aa4f9358f2b6db43f1078c391c955ed39` | `4263626f7770f9d18bad8aa26762f1bd4316f3aa` | 25 paths by direct Git tree difference |
| Advertised PR base to observed head | `6435462ac6f306d63b720205a9f2aafc33de1e4d` | `4263626f7770f9d18bad8aa26762f1bd4316f3aa` | 8,150 files in the PR comparison |

The installed revision is a generated merge commit. The PR's changed-file count cannot be used as the denominator for the deployment comparison. Neither pair establishes what ran on a phone. The tests leave the 4 MiB inspection bound intact.

- `GitHubAdaptiveReviewTest` starts with an open PR list and metadata without files or checks. It injects the legacy patch request failure, excludes the error cursor and checks the narrower fourth call. A second size refusal reports the saved identities and an unknown count. Missing authority and reconciliation remain blocking.
- `GitHubPinnedRevisionReplayTest` projects changed children from real local Git objects. It injects recursive overflow and uses simulated transport. Six passes produced 14 paths. Ten passes traversed 37 directories and matched all 25 path names, statuses and before/after object IDs. The first nine passes had incomplete coverage. The fixture used 95 simulated GETs. It did not measure network time, device memory or the provider loop.
- `test_gateway_mirror_comparison.py` exercises a separate synthetic 8,150-file Git inventory, including scope, stale continuations, divergent histories and denied access. The Gateway endpoint needs an already authorized mirror. The Android tree fallback does not silently route to this service.

Run from the repository root with pinned dependencies available. The Android commands need JDK 21 and Android SDK 37. The Gateway tests need Git and the repository's Python dependencies.

```sh
python3 -m unittest scripts.tests.test_engine20_coverage scripts.tests.test_engine16_benchmark
python3 -m unittest discover -s gateway/tests -p 'test_gateway_mirror_comparison.py'
./gradlew --offline :app:testDebugUnitTest --tests '*GitHubAdaptiveReviewTest' --tests '*GitHubPinnedRevisionReplayTest' --tests '*GitHubIndependentCriteriaTest'
./gradlew --offline -PgithubAdaptiveReview=false :app:testDebugUnitTest --tests '*GitHubAdaptiveReviewTest'
```

## Six-level comparison

The [host results](evidence/engine20-2026-12-19/matched-host.json) and [loopback results](evidence/engine20-2026-12-19/matched-loopback.json) record the same source hashes. The baseline was `c789d72128322d60c21287f3c7b2351dba159107`, which already had the first opt-in team implementation. See the [benchmark procedure](../architecture/engine16-benchmark.md) for dependencies and the earlier trial.

The JVM exercised admission, checkpoint restoration, packet selection and optional team handoff. Each level had 24 warm-ups and 100 measured trials with seed 16. Both builds passed all 600 fixture checks. These sub-millisecond measurements exclude model inference, tool dispatch and device rendering.

| Level | Median before (ms) | Median after (ms) | p95 before (ms) | p95 after (ms) | Regression flag |
|---|---:|---:|---:|---:|---|
| Instant | 0.279 | 0.258 | 0.400 | 0.758 | p95 |
| Fast | 0.308 | 0.279 | 0.578 | 0.671 | None |
| High | 0.316 | 0.274 | 0.506 | 0.744 | p95 |
| Extra High | 0.297 | 0.274 | 0.729 | 0.679 | None |
| PRO | 0.345 | 0.313 | 0.591 | 0.807 | p95 |
| ULTRA | 0.345 | 0.367 | 0.623 | 0.870 | p95 |

Shared-host contention and the small workload limit timing conclusions. The adapter used a local SmolLM2 135M model on three extraction prompts per level per build. Each build returned the expected number in all 18 replies, but every reply included extra words. Both scored 0/18 under strict formatting. Total tokens were 1,432 and 1,433. The adapter excludes the app's answer correction loop. No live tool ran. Cost per correct answer, tool success and production speed targets remain unknown.

## Operational limits and rollback

- Android comparison recovery defaults on. Rebuild with `-PgithubAdaptiveReview=false` to restore the earlier planner and transport. Leave stored receipts intact. Unverified sources and historical pairs cannot prove a current review.
- Gateway comparison defaults off. Unset `GATEWAY_READ_ONLY_COMPARE` and restart the server to turn the optional endpoint off. Keep authorized jobs and their idempotency keys. Reconcile accepted or ambiguous effects before resuming any write.
- Disable ULTRA in AI Profile Settings to return to single-profile turns. Leave prompt-cache routing off to avoid the optional routing key. Public research reuse is device-local and permission-scoped. Gateway Exclusive is excluded. No server-to-server research database was deployed.
- For suspected storage regressions, stop affected workers, preserve app-private checkpoints, validate journal ownership and restore the most recent readable state using the compatible application version. Never reset a live database to make a test pass.
- Keep the PR in draft until the candidate passes checks, outstanding acceptance gates and signing verification. The Gateway generation checker still reports ten missing scenarios. Exercise Android termination, Windows restart, large live indexing and check inventories, head movement, lost mutation response, rate limits, unavailable protection, continuation and untrusted repository text in controlled environments. No merge, production release or new signing identity is implied.

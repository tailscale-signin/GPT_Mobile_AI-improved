# Android build stability repair — December 14, 2026

Repository: `tailscale-signin/GPT_Mobile_AI-improved`

Target: draft PR #2651, `feature/windows-native-benchmark-kit`

Starting head: `63d8e7312bc5ff8c14c513546b1a7098c91671ee`

Main at intake: `6435462ac6f306d63b720205a9f2aafc33de1e4d`

Concurrent commits `2c29973e2dcd3b784c38e6cd1b64191da2650a61` and `2783894dcf3799999bc65a6829de1ab574455a53` were fetched and preserved before integration. Their benchmark qualification changes remain intact. The overlapping Kotlin formatting fix was identical; a new argument-wrapping violation in the incoming benchmark effort test was also corrected. The two generated inventory conflicts were resolved by regenerating from the combined source tree.

## Observed failures

- [UI Review APK 49300941032](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49300941032): assembly began at 14:34:57 UTC, reached `packageDebug` at 14:54:03, and exhausted its 1,740-second process budget at 15:03:57. DEX preparation and both native runtimes consumed most of the same budget before ZIP packaging began. These console observations establish phase order, not precise individual task execution times.
- [UI Review APK 49307063254](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49307063254): `AgentRunner.processToolCalls` measured 16,446 DEX code units against the unchanged exclusive 16,383-unit limit.
- [Unsigned release 49284230850](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49284230850): the universal APK was 241,312,211 bytes, 139,731 bytes above the 241,172,480-byte budget. Both single-ABI packages passed.
- [PR Validation 49306506363](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49306506363): the early Android suite reported 14 failures in 3,779 tests. The repair distinguishes production protocol defects from fixtures that still described earlier contracts.
- [Kotlin lint 49324975396](https://github.com/tailscale-signin/GPT_Mobile_AI-improved/actions/runs/49324975396): the current head failed argument wrapping in `BenchmarkOutcomePresentationTest`.

## Changes

`AgentRunner.processToolCalls` now delegates deterministic batch preparation and admitted execution to smaller private stages. The ordering of repeat-admission accounting, checkpoint writes, dispatch, observer delivery, uncertain outcomes, cancellation, receipt completion and replay preparation is retained. The refactor adds no retry or exception-swallowing boundary.

The debug DEX audit now includes the runner and extracted classes explicitly. A new `check_project_dex.py` validates the merged D8 inventory and measures the union of the existing debug UI, coordinator, provider and research-dispatch scopes before native compilation. It retains file hashes, errors, large methods and a warning below the hard limit. Unminified dependency/generated initializers retain their existing final R8 audit. The final packaged and all-method optimized checks still run.

UI Review APK, Build Android APK and PR Validation separate DEX preparation, native compilation and APK packaging into bounded processes. Each stage retains timing/cache metrics. Packaging keeps its bounded 4 GiB heap and two-thread common pool; compiler admission and the 8,960 MiB verified-memory requirement are unchanged. UI Review has enough overall job time for its separate review, device-test compilation and benchmark-compilation stages.

The distribution APK workflow lets its active build finish while newer revisions share the pending slot. The two debug artifact workflows can save Gradle state for same-repository PRs in GitHub's isolated PR merge-ref cache. Fork PRs remain read-only. Dependency checksums, wrapper verification and the disabled configuration cache are unchanged. This is Gradle-state reuse, not a claim that CMake outputs are cached or that a warm-run speedup has been measured.

Failed build gates retain any generated APKs in separate `unqualified-*` artifacts bound to the workflow SHA and attempt. They do not acquire release qualification or signing authority. Compiler, DEX, package-size and stage-timing reports are retained independently. Size reports now include exact remaining bytes and flag less than 10 MiB of headroom without changing the pass/fail budgets.

Two issue-report protocol defects are repaired: public Gateway failure reports use the receiver's closed failure-cause fields while retaining wait ownership locally, and causal identity requests the extended readiness contract. Fixture repairs preserve independent source-read budgets, durable selected-analysis evidence, semantic diagnostic pages and exact text continuation, status-only caption observations, explicit execution-limit codes and benchmark evidence policy. Report-draw tests drive a real native capture after Markdown semantics are prepared; suppression, revision and provenance assertions remain.

Generated navigation/source inventories and exact release-scope paths are reconciled, including the previously omitted `BenchmarkToolAssessmentTest.kt`. Package-resource measurements and the final validation record are retained alongside this repair.

## Measured APK resource savings

Five brand drawables now use lossless WebP with the same resource names, density directory, dimensions and decoded source RGBA pixels. The paired resource APKs were compiled and linked using the repository's checksum-verified AAPT2 artifact. Resource IDs and names match.

| Measurement | Bytes |
| --- | ---: |
| Original paired resource APK | 1,522,471 |
| Replacement paired resource APK | 1,169,260 |
| Net saving, including archive/resource-table overhead | 353,211 |
| Historical complete universal APK | 241,312,211 |
| Unchanged complete universal APK budget | 241,172,480 |
| Projected remaining margin on that historical APK | 213,480 |

The projected complete size is an arithmetic estimate, not a measurement of the combined candidate. A complete universal APK must still pass its real size gate. This safe optimization does not establish the recommended 10–15 MiB of headroom. Required native runtimes and supported ABIs are retained. Stronger compression of the mandatory QNN HTP Prepare library produced the same compressed bytes while taking longer, so compression settings were not changed.

The WebP files exactly preserve source RGBA. AAPT2 had previously canonicalized RGB under fully transparent pixels in one PNG; all visible pixels remain identical. [Resource evidence](evidence/build-stability-2026-12-14/lossless-raster-assets.json) records original/replacement hashes, decoded pixels, pinned tool provenance and archive measurements.

## Source-bound runner verification

The same 14 boundary cases pass against both the original and refactored batch methods compiled with pinned Kotlin 2.4.20. The harness uses the actual planners, scheduler, repeat history and dependency reconciliation; physical execution, checkpoint I/O and finalization are explicit boundary ports. It exercises restored decisions, dependency failure, callback ordering, authority invalidation, cancellation, unknown-write retry prevention, concurrent collections and legacy ordering.

| D8 debug measurement | Code units |
| --- | ---: |
| Original `processToolCalls` in the comparison harness | 16,424 |
| Refactored `processToolCalls` in the same harness | 7,448 |
| Extracted `executeAdmittedToolCallBatch` | 2,462 |
| Extracted `prepareToolCallBatch` | 992 |
| Unchanged exclusive hard limit | 16,383 |

The comparison reduces the main method by 8,976 units. The baseline harness differs by 22 units from the historical packaged method (16,446), so these figures establish source-bound improvement and boundary behavior, not a final packaged DEX pass. The final app checker now requires the runner methods to be defined and measures their generated classes as well.

## Executed validation

The canonical `bash scripts/validate-local.sh fast` gate passed on the reconciled branch: **1,660 tests, 10 skipped**. The earlier pre-reconciliation run passed 1,659 tests with the same 10 skips. These are overlapping runs, not additive evidence. The gate also passed repository/CI policy, generated inventories, dependency declarations, Android regex validation, XML resources, icon references and native-asset provenance checks.

Additional focused host runs passed **55 JVM tests**: 23 caption core/availability cases, 26 diagnostic/semantic/graph/checkpoint cases and six Gateway capability evidence cases. The runner comparison separately passed the same 14 boundary cases against each implementation. Those host scopes use explicitly declared ports for unavailable surrounding Android systems. They do not mean that the 14 originally failing application integration tests have executed successfully here.

Pinned ktlint 1.3.1 checks the changed Kotlin source, and actionlint 1.7.7 validates all four modified workflows. The new workflow regression test executes the actual three workflow command blocks through controlled Gradle inputs and verifies that an oversized DEX fails before native compilation or packaging. The production DEX parser, metrics and retry wrappers participate in that check. The 16,383-unit DEX bound, APK budgets and final package gates remain unchanged.

Compact receipts, exact source/tool hashes, qualification limits and reproducible host wrappers are retained in [the evidence directory](evidence/build-stability-2026-12-14/). The host validation receipt records command-level results; failure messages emitted by negative-path tests in the canonical log are expected fixtures, not actual successful Android builds.

## Integration and qualification

One coordinator integrates the separate source owners. Before publication it rereads the shared PR head, preserves concurrent changes and pushes only a fast-forward or expected-head update. A new shared-branch commit requires fresh qualification. This change does not create a second release branch or move the existing PR to an unqualified source.

Host validation, source compilation with explicit boundary fixtures, Android execution and packaged measurements are separate evidence. The editing environment cannot admit full Android compilation through the unchanged memory guard and has no Android SDK. The corrected Android database, Compose, native and complete application suites must run in hosted CI. Host checks and resource measurements do not establish an installable release or the final universal APK margin.

The machine-readable [task checkpoint](build-stability-2026-12-14-task.json) records the final executed checks and remaining qualification. Existing PR, resulting-main, signing, provenance and publication gates remain required.

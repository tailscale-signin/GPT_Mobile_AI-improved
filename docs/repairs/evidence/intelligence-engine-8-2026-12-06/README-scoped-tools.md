# Scoped tool, recovery and provider-health verification

These receipts exercise current production Kotlin on the host JVM. Each receipt records the exact source hashes, compiler/test commands, source slices and boundary ports. The scripts accept `--repo`, `--deps` and `--out`; dependencies and compiled binaries are deliberately excluded. Supply the checksum-verified Kotlin compiler, standard library, serialization, coroutines and JUnit jars recorded in `gradle/verification-metadata.xml` through `--deps`.

| Suite | Passed checks | Scope |
|---|---:|---|
| `tool-contracts` | 37 | Saved queries/views, source pages, exact GitHub schemas, typed query hydration, discovery-result reconciliation, unchanged context-budget thresholds and failure descriptions. Catalog initialization and full facade execution are not executed. |
| `research-diversity` | 12 | Immutable captured-text grouping, source identity/content validation and recovery-procedure qualification. The Android acquisition workflow is not executed. |
| `writer-health` | 11 | Actual denial/cooldown JSON persistence, restart, credential/model changes, expiry, reconciliation exclusions and Combined recovery/fallback classification. Provider calls and the complete Combined workflow are not executed. |
| `source-recovery` | 23 | Actual local-file saved-body loss/restart, immutable source/layout/scope guards and PR health/check selection. Android encryption, live credentials and remote GitHub refetch are not executed. |
| `tool-terminal` | 37 | Whole explanation/diagnostic helpers and terminal Flow behavior through declared ports. Two existing terminal test bodies plus a pending-batch/no-session-reentry case are executed. Partial-report observation parsing, exception/rate-limit/authority classification and Android integration are not executed. |

These are suite execution counts; some helpers appear in more than one suite. They do not represent distinct end-to-end scenarios or a complete Android test run.

## Reproduction

Run the desired suite from a checkout, placing outputs outside the repository:

```bash
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/tool-contracts/build.py --repo "$PWD" --deps /path/to/verified-jars --out /tmp/tool-contracts
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/research-diversity/build.py --repo "$PWD" --deps /path/to/verified-jars --out /tmp/research-diversity
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/writer-health/build.py --repo "$PWD" --deps /path/to/verified-jars --out /tmp/writer-health
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/source-recovery/build.py --repo "$PWD" --deps /path/to/verified-jars --out /tmp/source-recovery
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/tool-terminal/build.py --repo "$PWD" --deps /path/to/verified-jars --out /tmp/tool-terminal
```

## Measured regression boundaries

The ordinary repository-read wire schemas occupy **1,396 estimated tokens**, below the unchanged **1,600** gate. Compact status/read schemas plus discovery occupy **2,024 estimated admission tokens**, below the unchanged **2,766** gate. Typed saved queries remain available through explicit `discover_available_tools` selection with `action=saved_query`; full execution authorization is unchanged.

The research benchmark checks every cumulative count from 1 through 1,000 captured sources using the acquisition fixture's 6,000-character passages. At the original PR head `4ed495a612b2511e0219d045fc58867d4c6d6c00`, the counting loop took **60,820 ms**. Reusing the exact normalized text identity on each immutable capture reduced that loop to **2,303 ms**, with all 1,000 count assertions passing in both runs. This isolates the repeated normalization cost; it does not measure the full research workflow, network, provider or device performance.

```bash
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/research-diversity/benchmark.py --repo "$PWD" --deps /path/to/verified-jars --out /tmp/research-performance --baseline
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/research-diversity/benchmark.py --repo "$PWD" --deps /path/to/verified-jars --out /tmp/research-performance
```

The original nine failed Android test classes require the normal current-head CI run. These host results do not bypass the Android memory gate or establish release readiness. Historical receipts under `intelligence-upgrade-2026-12-06` remain intact; the four affected evidence registry entries now reference current, successful scoped receipts.

## Concurrent branch integration

The remote continuation at `3d898725c214f9ab6c0e33634434d4fffbd2a31d` was preserved when merging the progressive-query and immutable-source-cache changes. Its original receipts remain under `intelligence-completion-2026-12-06`; successful merged-source reruns are recorded separately here.

| Rerun | Passed checks | Scope |
|---|---:|---|
| `continuation-saved-query` | 25 | The remote query/view/schema suite and its existing compact-schema admission assertion, using the merged progressive-query contracts. |
| `continuation-objective` | 31 | Task objective, response-detail and request policies, conversation coverage, and merged failure presentation through the original declared ports. |
| `continuation-provider-exclusions` | 13 | Provider dispatch exclusions, request constraints and objective policy through the original declared ports. |
| `continuation-research` | 29 | Whole research evidence, source-role policy, primary-source preference, freshness, question-scope changes, coverage and temporary task-store behavior. Android AtomicFile and provider dispatch remain unqualified. |

Each `continuation-*/run.py` accepts the same `--repo`, `--deps` and `--out` arguments as the scripts above. These suites overlap; counts must not be added as distinct scenarios. The source-role and freshness changes preserve the immutable text cache: metadata is evaluated separately, and an expired or replaced passage creates a new capture and a new cached identity.

`rebase-historical-evidence.json` retains the exact superseded fast/Gateway records; its replacement links identify their successful integrated reruns. Historical source fingerprints are not presented as current passing evidence.

## Packaged boundary inputs and frozen-policy compatibility

The follow-up at `fa4fbcab32c77da60d5ce806c8b6a0fa54512de1` packages the historical research/voice boundaries in `host-boundary-sources.json`. The current research harness invokes its hash-checking materializer into an isolated output directory, selects only the required research boundaries, and regenerates source slices from current production. The shared archive is unchanged; the original remote receipts remain historical records. The packaged research rerun passed 29 tests.

`continuation-policy-compatibility` records 10 passing checks over actual legacy-v4 serialization, the exact current contract-comparison block, and the selected existing answer/task-policy regressions. Version 4 retains its original serialized bytes and normal response-detail default; changed constraints and unknown newer versions remain rejected. This narrow probe does not compile the complete sealed snapshot owner or qualify `collectionQuorum`, Room recovery, Android execution, or provider behavior. The three new native recovery tests remain pending hosted Android CI.

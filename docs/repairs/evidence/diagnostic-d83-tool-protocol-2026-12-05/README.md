# D11 benchmark tool-protocol evidence

This follow-up starts from the selected PR integration at
`71add40327465982fb0be86d467fee54cd9e1f16` in the GPT-Mobile repository. The working
branch is `fix/d83-readiness-tool-protocol`. Implementation commit `34fdd2a5b`
preserves the existing adapter's observed tool mode in the benchmark's existing
settings records. This directory also retains the subsequent mode-only event
regression and source-bound host evidence.

## Change and result

`benchmarkAdapterSettings` previously dropped `RequestConfigured.toolExecutionMode`.
Consequently, a successful prompt-bridge fixture could retain its answer and tool
results without retaining which protocol had produced them. The existing settings
projection now keeps the closed enum name. `BenchmarkRoundSettingsObservation`
also has an optional typed mode, populated by `BenchmarkCaseExecution` from the
same provider event. Absent observations remain null; model names and successful
tool calls do not establish native calling support.

The collector merges sparse observations within a round. A mode-only observation
does not reset usage, begin another round, erase the configured output cap, or
claim provider confirmation. The real round boundary clears its observation map,
so a later unobserved round cannot inherit the earlier round's mode. Individual
rounds retain changes between native and prompt-bridge execution.

| Qualification | Observed result |
| --- | --- |
| Whole production `BenchmarkRunner`, `BenchmarkCaseExecution`, and settings policy, using the four protocol fixtures and three existing settings fixtures | 7 tests, 0 failures |
| Actual optional observation declaration and enum with Kotlin serialization compiler/runtime | 2 tests, 0 failures |
| Deliberate removal of the production tool-mode projection, running the same seven fixtures | 7 tests, 3 expected failures |
| ktlint 1.3.1 on all five changed Kotlin files, followed by the amended mode-only test | Passed |
| `git diff --check` | Passed |

The negative control removes only the mode projection. It compiles, then loses
the bridge summary, the changed-round summary, and the mode-only settings event.
Its three failures are preserved in `projection-loss-negative/receipt.json`.
The control's nonzero test exit is expected; it is not a production test failure.

The serialization fixtures round-trip every current enum value and read an older
observation without the optional field. They do not invent a protocol for that
historical record. These are software fixtures supplied with provider events,
not real model generations. They do not qualify a physical artifact, device,
native function-call grammar, or prompt template.

## Existing readiness identity and reuse boundaries

No additional qualification cache or benchmark requirement was added. Existing
owners already retain the following identities and refuse incompatible reuse:

| Owner | Existing identity or refusal |
| --- | --- |
| `BenchmarkReadinessRunner` | Executes a fresh `readiness-tools` probe for full qualification and quick retest. A previous tool pass is never copied into a new readiness result. |
| `BenchmarkQuickRetestSource` | Carries schema setup compatibility and output budgets; it has no retained tool-pass field. |
| `benchmarkQuickRetestSource` | Requires the same profile/configuration key, app commit, execution and output policies, suite version, fixture manifest, and complete case manifest. It refuses interrupted, failed, expired, or incompatible sources. |
| `benchmarkSetupBinding` and `BenchmarkBatchRunner.currentSetupBinding` | Bind current configuration, credential generation, app source revision, fixture manifest, and local runtime/device settings. Reuse revalidates this identity before and after fresh probes. |
| `ChatRepositoryImpl.openBenchmarkSession` | Resolves native schema compatibility from the loaded artifact/runtime identity and exact schema/generation policy. Changed loaded LiteRT artifact bytes are refused before generation. |
| `RuntimeEvidenceIdentity` | Includes artifact digest, runtime versions, dispatch library digest, device/firmware, backend/context, and relevant sampler/runtime settings. Packaged model assets are verified. Embedded tokenizer/template bytes are bound through the artifact; source revisions bind app-owned bridge/template and fixture contracts. |
| `RuntimeExecutionReceipt`, `EngineLoadReceipt`, and `GenerationConfigReceipt` | Preserve actual dispatched/terminal observations, artifact digest, runtime revision, and template identity when reported. Unknown template or effective-runtime fields remain unknown. |
| `BenchmarkReadinessReceipt.ready` | Quick retest is not fresh full qualification. Fresh tool success does not become a portable claim about every native protocol, template, artifact, or device. |

Relevant source positions at the recorded integration base are
`BenchmarkReadinessRunner.kt:210`, `BenchmarkQuickRetest.kt:27`,
`BenchmarkQuickRetest.kt:54`, `BenchmarkQuickRetest.kt:80`,
`BenchmarkBatchRunner.kt:1093`, `ChatRepositoryImpl.kt:891`,
`RuntimeEvidenceIdentity.kt:14`, and `RuntimeReceipts.kt:19`.
The source manifests bind tested files to exact content; line numbers are only
navigation hints.

## Reproduction

The focused host recipe adapts the existing checked-in fixture host with explicit
replacement checks. It leaves that older evidence unchanged and selects two
entire current test classes. Its receipt records the inherited recipe and adapted
recipe hashes, source hashes, and boundary-port hashes. The Runner and settings
decision functions are compiled from whole current production files; Android,
network, and native boundaries remain the existing disclosed host ports.

```bash
python3 docs/repairs/evidence/diagnostic-d83-tool-protocol-2026-12-05/protocol-host.py \
  --repo /path/to/repository \
  --tools /path/to/version-matched-kotlin-jars \
  --output /tmp/d83-tool-protocol \
  --negative

python3 docs/repairs/evidence/diagnostic-d83-tool-protocol-2026-12-05/serialization-host.py \
  /path/to/repository /path/to/version-matched-kotlin-jars /tmp/d83-tool-protocol-serialization
```

The observed toolchain is Kotlin 2.4.20, coroutines and serialization 1.11.0, and
JUnit 4.13.2, matching the repository dependency versions. Cached artifact hashes
matched the existing download receipt; that receipt does not claim repository
cryptographic pinning. The compiler classpath excludes unused build-tools API and
daemon artifacts. Dependencies are recorded as artifact/digest rows.

Logs are retained losslessly inside JSON to preserve terminal newlines without
introducing whitespace failures into the repository. One earlier recipe attempt
could not write its output after the scratch volume filled; it supplies no test
claim. The retained seven-test qualification was rerun successfully in a separate
temporary output directory. Full Android compilation, Hilt processing, Room and
transport integration, and physical model/device qualification remain separate
gates.

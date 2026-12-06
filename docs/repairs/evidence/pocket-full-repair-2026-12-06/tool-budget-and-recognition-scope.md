# Tool budget and local recognition verification

Intake revision: `3a45e9e61682704f2ea4fcb0f8bd3f81755d3910`, PR #2651,
`feature/windows-native-benchmark-kit`.

## Repair boundaries

The attached diagnostics contained two ART compiler warnings identifying the
generated `ToolExecutionBudget.bindPrepared/prepareExecution` coroutine as
18,648 instruction units. Execution is now a per-admitted-call owner with
separate dispatch, delivery, exception, cancellation and settlement phases.
The physical authorization/schema check, one-shot dispatch fence, unknown-write
reconciliation and non-cancellable completion remain at the original boundaries.
The packaged DEX checker now covers the budget and all nested/generated classes,
including the old warning's exact class shape. Its 22 unit tests pass.

The same diagnostics contain a local Nemotron recognition attempt with 296 PCM
chunks captured and accepted, zero text callbacks, and `NO_SPEECH` after about
12.5 seconds. They contain no decoder-finish event. Source inspection found that
the silence deadline set a terminal failure before the worker could drain and
finalize the healthy decoder. The deadline now requests end-of-input, drains
accepted PCM, and gives the decoder its final flush before declaring no speech.
Native/capture errors retain their stronger failure classification. The log has
no PCM energy evidence, so it does not establish that speech was present.

## Executed behavior checks

| Scope | Result | Meaning |
| --- | --- | --- |
| Whole `MoonshineVoiceRecognizerTest` against current recognizer | 54 passed | Includes late first transcript, queued PCM drain, empty-speech outcome, native-finalize failure, cancellation, capture and retirement behavior |
| Same recognition tests against intake recognizer | 54 run, 4 failed | The control skips finalization, drops the queued tail and cannot observe finalizer failure; the strengthened empty-turn test also detects the skipped flush |
| Whole `ToolPreparedExecutionLifecycleTest` and `ToolExecutionContractIdentityTest` | 13 passed | Actual prepared execution, concurrent duplicate consumers, queue cancellation, dispatched-write cancellation, authority/schema changes and result/identity retention |
| `scripts.tests.test_chat_method_size` | 22 passed | Packaged DEX selector includes direct, old generated and new nested budget methods, and rejects oversized code bodies |
| ktlint 1.3.1 on the four changed Kotlin source/test files | Passed | Formatting only |

The recognition fixture compiles the complete production recognizer, its local
capture/decoder contracts and production lease, retirement, transcript and
diagnostic policies. The Android `AudioRecord` adapter, JNI/model construction
and report sinks are explicit ports. The native factories throw if reached.

The budget fixture compiles the entire production `ToolExecutionBudget`,
contract/version validation, schema compiler, argument normalization, wire
identity, receipt/failure/reconciliation policies, output bounding and replay
guard. Generic schema admission is an exact source slice. Unrelated GitHub
operations/catalogs, Combined persistence, native transport and statistics
storage are explicit ports; out-of-scope backend entry points fail if reached.
The host pass therefore does not qualify those backend integrations. The broader
authorization and Combined test classes remain selected in early Android CI.

Both scripts hash compiled sources/slices and every port in their receipts.
Every dependency must match its filename and a SHA-256 recorded in the
repository's Gradle verification metadata. No native runtime, microphone,
physical-device accuracy, Android APK, or packaged ART instruction-size result
is claimed by these host tests. The packaged method-size gate must still run
against the Android artifact.

## Reproduction

From the repository root, with the verified Kotlin compiler/runtime, JUnit,
serialization and coroutines jars in `HOST_JARS`, and a writable scratch output
directory:

```bash
python docs/repairs/evidence/pocket-full-repair-2026-12-06/recognition-host.py \
  --tools "$HOST_JARS" --output "$HOST_OUTPUT/recognition"

python docs/repairs/evidence/pocket-full-repair-2026-12-06/recognition-host.py \
  --tools "$HOST_JARS" --output "$HOST_OUTPUT/recognition-baseline" \
  --baseline 3a45e9e61682704f2ea4fcb0f8bd3f81755d3910

python docs/repairs/evidence/pocket-full-repair-2026-12-06/tool-budget-host.py \
  --tools "$HOST_JARS" --output "$HOST_OUTPUT/tool-budget" \
  --extra-jar "$COROUTINES_TEST_JAR"

python -m unittest scripts.tests.test_chat_method_size -q
```

`COROUTINES_TEST_JAR` is `kotlinx-coroutines-test-jvm-1.11.0.jar`; its required
SHA-256 is `d4f7ee71da708af4719dceb6d3200c8f9dc5146ea1a812cb628ed53c64196f96`.
If that jar is already in `HOST_JARS`, omit `--extra-jar`.
The recognition baseline command is expected to exit nonzero after compiling
successfully and reporting the four regression failures.

## Peer review of Pocket caption changes

Read-only review found that terminal alignment retry retains copied PCM only
for one same-generation retry, checks cancellation both before and inside the
worker monitor, and yields to fresher queued windows. Drop, cancellation and
completion still zero owned PCM. Wrapper fallback state is per stream, observes
incoming SDK cues before adding phrase metadata, and preserves estimated versus
acoustic provenance. This is source review, not physical caption qualification.

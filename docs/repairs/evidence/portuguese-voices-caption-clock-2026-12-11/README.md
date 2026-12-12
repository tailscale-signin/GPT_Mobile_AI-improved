# Portuguese voices and caption clock evidence

These receipts describe separate bounded host scopes, with source hashes and
explicit exclusions. They do not qualify a full Android application or a
physical device. Test counts overlap; do not add them as distinct app coverage.

| Artifact | Scope |
| --- | --- |
| `native-legacy.json`, `native-v2.json` | Actual production Java/JNI/ORT CPU synthesis, 24 cases and 179 assertions per generation. |
| `portuguese-adapter.json`, `portuguese-adapter-tests.log` | Final production Kotlin installer/frontend/factory/engine/Sonic scope: 48 JUnit tests and 24 native render cases. |
| `portuguese-replay.json`, `portuguese-replay-tests.log`, `portuguese-replay-negative-control.log` | Five focused replay helper tests pass; the prior selected-pack-only gate fails four controls. Full Compose/lifecycle behavior is outside this scope. |
| `caption-clock.json`, `caption-clock-tests.log` | Final clock, queue and presentation scope, 53 tests passed. Android model/acoustic loading boundaries are declared in the receipt. |
| `caption-clock-negative-control.json`, `caption-clock-negative-control.log` | Compiled original clock fails four of ten new regressions. This failure is intentional evidence of the repaired defect. |
| `playback-protocol.json`, `playback-protocol-tests.log` | One focused current-source test executes current v11 and historical v8/v9/v10 report import/export and qualification decisions. |
| `repository-validation.json`, `fast-gate.log` | Canonical repository gate and final source/lint checks. |

The [frontend parity receipt](../../../audits/portuguese-v2-frontend-parity.json)
binds the pinned publisher corpus, all six resource tables, legacy and new unit
tests, and the complete 13,683-case comparison. The
[model manifest](../../../audits/portuguese-v2-voice-model.json) records the
independently verified download bytes and model/runtime limits.

The native library used here was compiled from the actual
`tiny_voca_portuguese.cpp` translation unit and `tiny_voca_validation.h` using
the pinned ONNX Runtime 1.31.0 headers/library and JDK 21 JNI headers. Other
native backends and the complete Android shared library were outside this
local scope; the existing speech-engine workflow builds the full library and
now runs both Portuguese graph generations.

The adapter uses throwing Android service ports and the real injectable file,
memory and synthesis boundaries. Its source excerpts and hashes identify the
unrelated declarations excluded from host compilation. Native WAV hashes are
retained in receipts; audio files are produced by the runnable harness and
retained as CI artifacts, not committed here.

Display log copies remove only trailing blank lines to satisfy the repository
whitespace rule. Receipts retain the original output where supplied. The
compiler-headroom observation was `UNKNOWN`; no full Android build or device
timing result is inferred from these host scopes.

# Portuguese voices and caption clock accuracy

## Changes

The Portuguese voice selector now includes **Female · F07 · Husky** and
**Male · M02 · Deep**. They use the publisher's tiny-voca PT-PT 2.1 ONNX graph
with per-speaker learned waveform heads and pronuncia-pt 0.4.6, the pairing
published as tiny-voca PT-PT 2.1.1. F3 and M1 retain their original graph,
pronunciation rules and saved voice IDs. There is no silent voice migration.

Each generation has an independently verified optional download. F07/M02
share a 41,293,058-byte pack (39.4 MiB); F3/M1 keep their 21,373,686-byte pack
(20.4 MiB). The selected ordinary or translation voice determines the pack
shown in settings, its download/removal action, factory admission and native
lease. An installed F3/M1 pack cannot make F07/M02 appear ready. A resident
engine can switch between its own two speakers; changing generations opens
the matching verified graph.

Replay controls remain available when a saved Portuguese reply's pack is
installed, even if the currently selected voice belongs to another, missing
pack. Each replay still verifies and opens the exact voice saved with that
reply, so a different installed pack cannot authorize missing speech assets.

The new frontend ports the publisher's contextual vowels, lexical exceptions,
orthographic tables and number handling, while retaining original displayed
text and UTF-8 word spans. Its source tables are preserved and hash checked.
Natura-derived tables retain MPL 1.1; source and model notices remain visible
in the app's licenses screen. The old frontend's phoneme rules are shared
only after model-specific lexical preparation.

The native adapter validates both graph schemas, supplies real Gaussian
oscillator noise for the new graph, and executes its embedded waveform heads.
The new voices keep the model's spectrum; the legacy-only 6 kHz suppression
filter is not applied to them. All voices retain finite/nonconstant waveform
checks, edge ramps, bounded peak gain, native cancellation and duration-to-PCM
validation. Sonic remains the single owner of playback speed and cue remapping.

## Caption timing repair

When Android's `AudioTrack.getTimestamp()` briefly failed, the previous clock
immediately used the consumed playback head. That position can be ahead of
audible output. Since caption progress is intentionally monotonic, the next
correct timestamp could not undo the premature word transition.

`VoicePlaybackClock` now retains a valid timestamp from the same route across
transient probe failures. Malformed and regressive observations cannot replace
it. Retention remains bounded by the existing timestamp age limit, and pause,
refill/interruption and route changes invalidate it. Presentation stays clamped
to the observed head; a stalled track stops caption animation.

The regression fixture reproduces the old behavior: the caption clock moved
to frame 600 while the measured audio anchor indicated frame 200. The fixed
clock holds the correct word and keeps it highlighted through the gap until
the next word starts. Playback protocol **11** prevents older clock results
from being reused as current timing qualification; historical versions remain
readable.

## Verification

The evidence folder records current source hashes and the boundaries of each
scope. Counts overlap and are not a combined total of distinct app tests.

| Scope | Observed result |
| --- | --- |
| Caption clock, queue and presentation | 53 tests passed, including 10 clock regressions and a word-transition integration case. |
| Compiling pre-fix clock control | Four of the ten new clock regressions fail against the original production source. The corrected source passes all ten. |
| Playback report compatibility | One focused production-source test passed for current v11 and historical v8/v9/v10 import/export and qualification. |
| Portuguese frontend, installer, factory and engine | 48 unit tests passed in the integrated host adapter scope. |
| Complete new publisher pronunciation corpus | All 13,683 golden vectors passed: 13,681 nonempty cases match token IDs and lexical stress, and two punctuation-only inputs retain their no-speech result. |
| Production Java → JNI → ONNX Runtime | Each generation passed 24 synthesis cases and 179 assertions, including both speakers, durations, cancellation, reset, reuse and native retirement. |
| Production Kotlin → factory → JNI → Sonic | 24 render cases and 2,539 assertions passed in the final run, including six new-voice cases, separate verified packs, warmup, Unicode/number cue ranges, rate changes and São Miguel controls. |
| Native input and noise boundaries | 36 checks passed, including independently evaluated publisher noise vectors. |
| Native evidence/download validation | Ten Python tests passed, including selected-model pinning and malformed result rejection. |
| Portuguese replay availability | Five focused helper tests passed. The prior selected-pack-only gate fails four of those five controls. Exact saved-voice admission remains independent. |
| Repository validation | The canonical fast gate passed, including 1,415 Python tests with seven skips. All 28 changed Kotlin files passed ktlint 1.3.1. |

The existing speech-engine CI job now runs both model generations against the
production native library and retains their separate audio/receipt artifacts.
The changed Kotlin unit tests remain part of the complete Android test suite.

## Qualification boundaries

Host tests establish the described implementation behavior. They do not measure
physical handset caption error, speaker latency, Bluetooth behavior, subjective
voice preference, thermal behavior, or a complete Android APK. This host's
unchanged production compiler admission requires 8,960 MiB of verified headroom
and returned `UNKNOWN`; that guard was not bypassed.

F07/M02 are mainland Lisbon voices. The existing São Miguel pronunciation
experiment retains its limited final-rhotic rules; neither the new graph nor
its vocabulary establishes an authentic, fully trained Azorean accent.
Native duration captions remain model-derived timings, not independently
human-annotated acoustic boundaries.

The publisher browser's optional multi-pass yes/no question-rise and male
ending reinforcement are not applied by this adapter. Native model pitch is
neutral, and no complete browser-prosody parity claim is made.

## Sources and reproduction

- [Publisher model and release card](https://huggingface.co/joserui/tiny-voca-pt-pt/tree/faba20309ed835125782d9fd72f70de0c0da9a63).
- [Publisher 2.1.1 source](https://github.com/joseruimemory/tiny-voca-pt-pt/tree/fd2e21827959961551d08c158453f70aca65ab57).
- [New model manifest](../audits/portuguese-v2-voice-model.json).
- [Voice installation and behavior](../android/portuguese-android-speech.md).
- [Source-bound host evidence](evidence/portuguese-voices-caption-clock-2026-12-11/README.md).

Run `scripts/run_portuguese_speech_native.py` with `--model-family legacy` and
`--model-family v2` against the production native library and pinned ORT. The
app adapter launcher is `scripts/validation/validate_portuguese_app_adapter.py`;
its optional `--enhanced-model-assets` argument adds the new voices to the
existing Kotlin/native integration scope. The required Android and repository
gates continue to determine whole-application and release qualification.

# Caption source validation and authorized fallback

Base: `a55cedeaccaecaee49dff6c6c5951d7543e5c845` on
`feature/windows-native-benchmark-kit` (PR #2651). The receipts bind the final
working source bytes independently of that historical base.

## Reproduced failure and repair

`VoiceSession.preparePlayback` previously changed its active utterance and range
cursor before checking whether incoming caption metadata could map to the
displayed source. For example, an out-of-bounds `30..33` range after a valid word
cleared the current highlight and advanced the monotonic cursor beyond every
remaining real word. A later unknown segment could similarly prevent the real
segment from advancing. A different string supplied for an already mapped
segment reused its old source offset, and a range splitting a UTF-16 surrogate
pair could replace a valid visible word with a range the UI correctly rejected.
These failures were reproduced through injected callbacks into the complete
production session; they are not observations from a physical speech engine.

The session now validates the index, exact known source, range bounds and UTF-16
boundaries before changing caption state. A failed source lookup is a no-op.
Known queued stream segments cannot be impersonated by an out-of-list index,
even when the supplied string happens to match the visible reply. Genuine silence
clears, later real segments, current-playback acoustic corrections and replay
generation checks remain covered by the full session tests. Rejected callbacks
do not clear a valid word or emit a new stream of diagnostic warnings; accepted
mapping keeps the existing `EXACT_RANGE` diagnostic.

The producer review identified a necessary compatibility boundary:
`VoicePluginAudio` can concatenate streamed text for an authorized Android
fallback. Android then owns its own immutable utterance chunks. Arbitrary caption
text cannot establish that transition. The new optional
`VoiceAudio.bindCaptionSourceReset` callback gives the producer an explicit
notification at the approved handoff. The session resets only that playback's
caption mapping to its original source start. Per-operation native and system
observers reject callbacks from the retired output route, and the producer
rechecks ownership after the reset observer returns so cancellation cannot start
fallback audio afterward.

The callback has a default implementation, so other `VoiceAudio` implementations
retain their existing contract. The existing `canFallback` and strict-local-output
admission conditions remain in force. The native output's prohibition on fallback
after queued audio also remains unchanged. A test deliberately supplies an
approved fallback after a mapped native cue to verify the source handoff under
that stronger callback sequence; it does not authorize actual spoken-audio
replay or establish that the native producer emits that sequence.

## Executed behavior checks

| Source selection | Compilation | JUnit result | Interpretation |
| --- | --- | --- | --- |
| Final working source | Exit 0 | 123/123 passed | Complete selected session, producer-route and presentation suites |
| Historical `VoiceSession`, current producer | Exit 0 | 123 run, 9 expected failures | Rejects old invalid-range/source behavior and missing source reset |
| Historical `VoicePluginAudio`, current session | Exit 0 | 123 run, 4 expected failures | Rejects missing authorized reset, route fencing and cancellation boundary |

The historical session receives only the new optional no-op interface method so
the current producer can compile against it; the historical session's behavioral
bodies remain unchanged. The plugin control substitutes only that complete
historical class. Both use the exact final regression classes. The corresponding
receipts identify the substituted component and all source hashes.

The seven complete classes are `VoiceSessionCaptionValidationTest`,
`VoiceSessionTest`, `VoiceMessageSessionTest`, `VoicePresentationSignalsTest`,
`VoiceCaptionSourceFallbackTest`, `VoicePlaybackStartTest` and
`VoicePluginAudioTest`. The new cases exercise both timed and untimed observers,
nonempty current captions, following valid cues, foreign mapped text including
silence callbacks, supplementary Unicode characters, invalid first/future
segments, legitimate next segments, silence, replay, whole and streamed fallback,
already mapped local captions, strict output settings and stop during reset.

Ktlint passes all five changed Kotlin files. The final current compile produced
no compiler output. The parallel historical controls emitted a JVM temporary
performance-data lock warning; both compiled successfully. That host-process
warning is retained in their compile logs and is not an application warning.

## Reproduce

```bash
python3 docs/repairs/evidence/pocket-enhancement-2026-12-06/session-caption-host.py \
  --repository . --tools /path/to/verified/kotlin-host --output /tmp/caption-current

python3 docs/repairs/evidence/pocket-enhancement-2026-12-06/session-caption-host.py \
  --repository . --tools /path/to/verified/kotlin-host --output /tmp/caption-session-control \
  --baseline a55cedeaccaecaee49dff6c6c5951d7543e5c845

python3 docs/repairs/evidence/pocket-enhancement-2026-12-06/session-caption-host.py \
  --repository . --tools /path/to/verified/kotlin-host --output /tmp/caption-plugin-control \
  --baseline a55cedeaccaecaee49dff6c6c5951d7543e5c845 --baseline-component plugin
```

The host compiles complete production `VoiceSession`, `VoicePluginAudio`, text
mapping and caption presentation model code. The deferred output class and
language/interruption declarations are exact source slices; the Android/native
implementations are outside this boundary. Reporting persistence, Room receiver
DTOs, profile-failure DTOs, unrelated engine evidence and factory markers are
explicit host ports. Dependency bytes must match Gradle's checked-in verification
metadata. No dependency checksum is generated or replaced.

The receipts contain source, slice, port and dependency hashes, timestamps,
commands and exit codes. Stored text logs reduce trailing whitespace to one
terminal newline, while empty compiler output stays empty. Receipts retain both
raw and stored log hashes. Raw runs remain in the scratch host output directory.

This is host behavior qualification. It does not establish a complete Android
build, Compose composition, a physical playback clock, native alignment quality,
device latency, speech speed or voice quality. No PCM, synthesis, pacing or
fallback admission policy was changed by this caption-source repair.

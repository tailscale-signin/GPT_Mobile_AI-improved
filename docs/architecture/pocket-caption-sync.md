# Pocket Caption Sync

Pocket Caption Sync is the first-party caption plugin for Pocket CPU, multilingual CPU and compiled Pocket streaming output. Its plugin ID is `pocket-caption-sync`, plugin version is 1 and playback benchmark protocol is 12. The portable policy lives in `caption-core`; the Android bridge remains beside the existing audio owner in the app. The plugin cannot start, stop, seek, resample or change the speed of audio.

## Ownership and frame contract

`CaptionSession` is the single live caption owner for each Pocket playback. The old `VoicePcmCaptions` presenter remains available to other engines, but Pocket returns through its independent presenter before legacy queue consumption. Every playback, including replay, creates a fresh identity and clock. Cancellation retires the identity, queued delivery and acoustic workers.

The output adapter registers only final PCM after the existing tempo transform and pause trimming. Asynchronous alignment passes through the same retained-frame and exact-source projection maps. The adapter bounds clock positions by frames successfully written to `AudioTrack`, rather than frames generated or waiting in a queue. Accepted frames, finalized PCM, source EOS and hardware drain are distinct observations.

Word identities contain the stream base, segment, visible source range and exact spoken byte span. Several spoken words can therefore map to one displayed number or initialism without overwriting each other's acoustic timing. Source matching validates UTF-16 boundaries; byte offsets belong to the exact UTF-8 input of their synthesis stream.

## Clock and precision

`VoicePlaybackClock.frames` remains a monotonic transport/drain watermark. `captionFrames` is a separate presentation observation with a clock epoch, route epoch, uncertainty and quality. A new valid timestamp may correct a mistaken earlier position in a new epoch. The session retains recovery authority until an actual precise word has been accepted; an intermediate reacquiring snapshot cannot consume it.

The qualities are `ACQUIRING`, `TIMESTAMP_LOCKED`, `HEAD_APPROXIMATE`, `STALLED` and `INVALID`. A consumed-head fallback cannot authorize precise Pocket words. Timestamp expiry withdraws word precision; reacquisition resolves the current word directly. The UI never advances a Sync snapshot using wall time. Its `frameAt` is the observed position, not an independent caption timer.

The presentation states are:

| Precision | Allowed presentation |
| --- | --- |
| `WORD_ALIGNED` | A stable acoustically aligned word supported by the current precise clock. A known natural gap may retain the last supported word. |
| `PHRASE_ONLY` | Subtle emphasis for an exactly owned synthesis phrase. It does not count as an observed word. |
| `TEXT_ONLY` | Static transcript with no invented word progress. |
| `REACQUIRING` | Static presentation while clock or source evidence is re-established. |

SDK estimates are removed before strict playback cue projection, while the acoustic worker retains the original bounded search hints. Malformed or cross-segment estimates therefore cannot abort valid PCM. SDK estimates and model-duration hints cannot become precise Pocket cues. Estimates may help choose an acoustic search neighborhood, but only accepted acoustic output can be published. Positive route calibration is a constant delay; changes create a presentation epoch. An ahead offset cannot move captions into unpresented audio. At the end of a positive-offset stream, a trusted final timestamp can supply a bounded calibrated tail at normal frame rate, capped by finalized PCM and the same route/clock identity; an approximate playback head cannot create this evidence.

Android timestamp semantics are documented in [AudioTrack](https://developer.android.com/reference/android/media/AudioTrack) and [AudioTimestamp](https://developer.android.com/reference/android/media/AudioTimestamp). The interpolation uncertainty is an engineering bound used to degrade presentation; it is not a measured guarantee of speaker or Bluetooth latency.

## Real streaming alignment

The forced-alignment provider declares `OPEN_PREFIX` separately from `COMPLETE_WINDOW`. The JNI CTC path can terminate at legal intermediate target states, so it does not force the complete future text into an incomplete audio buffer. Only complete words behind real right context are returned, except when the exact source and PCM are finalized. Native exhaustive lattice controls check partial text, repeated labels, legal terminal states and cancellation independently of the dynamic-programming implementation.

The JNI streaming check records the first crop 250 ms beyond the first word boundary observed on the complete recording. That boundary selects the crop and does not establish human timing accuracy. The [baseline](../../scripts/testdata/pocket-open-prefix-baseline.json) binds the original 14 first-window results to the model and audio hashes. Each of the nine previously aligned inputs must still align on its first crop.

Regular checks use 250 ms increments of additional real PCM. Before the first accepted word and within the first two seconds, an acoustic rejection can trigger one additional check at the 125 ms midpoint. This requires an idle capture worker and new PCM. A pending word, a busy worker or a stale observation cannot request that retry. A retry leaves the next regular check on its original schedule. The synchronous JNI test records every observation and exercises the idle path for text mismatches. A pending result or text mismatch must expose no cue. The check fails unless the same unfinalized source produces a complete word with 160 ms of real right context before the final known word begins and within the six-second window. The runner reports initial and later successes separately. This measures streaming recovery and does not establish device latency.

Capture maintains a six-second PCM ring and bounded source windows, with actual acoustic anchors. SDK-timed and PCM-only sources both use this path. The worker has one active request and one coalesced pending prefix request. It observes audio reserve, supports cancellation, and retains model/file ownership until native retirement. Completion, discard and buffer-release callbacks run at most once. Metadata callback failure does not fail audio or manufacture native retirement.

The queue-lead deadline is only a scheduling hint. The authoritative late decision happens after source/tempo/trim mapping in the global playback frame domain. An active word whose result arrives late may be acquired once. A word whose entire interval has passed is retained as replay metadata and is never replayed through a live catch-up animation. Loss of a rolling source anchor degrades precision until a new supported acoustic association is available.

Exact-PCM replay cache identity continues to bind text, model/runtime implementation and audio bytes. The forced-alignment runtime identity was advanced for the new prefix algorithm, so earlier timing results are not silently relabelled as current capability.

## Startup, resources and cancellation

One playback can receive at most 250 ms of additional initial caption allowance, only when a usable aligner is already resident and audio has not begun. It is released when acoustic evidence is ready, cancellation occurs or the allowance expires. Repeated reserve checks cannot renew it; cold model loading and mid-stream refills do not receive this allowance. This does not alter the existing audio tempo stage or native admission/memory limits.

Core source/cue histories, PCM capture, pending analysis and UI delivery are bounded independently. A stalled main thread keeps the newest delivery only. Its playback, route and clock identities are checked before delivery. Audio workers never wait for the renderer. Optional analysis needs no microphone or network access, and default evidence contains neither reply text nor PCM.

## Renderer

The existing five-line presentation keeps cached text layout and full transcript accessibility semantics. The active word uses solid emphasis. A supported last word remains visible through a pause; explicit playback completion retains subdued emphasis. Phrase, text and reacquiring states clear live word emphasis, including a phrase beginning before the previously highlighted word.

Line transitions last 140 ms and start without inherited velocity. They do not shorten to match a word deadline. Recovery that skipped more than one line places the current line directly. Reduced motion is immediate. Manual scrolling remains detached until Follow is selected, even at the end of the text. Generation-only text does not drive auto-scroll. Spoken translation uses its exact projected source.

## Evidence and acceptance

Protocol 12 stores optional `captionSync` metrics separately from previous caption receipts: accepted/pre-onset/late/expired acoustic cues, rejected estimates/events/timing, conflicts, clock reacquisitions, skipped historical words, evictions and final/written/presented frames. Provider evidence records `OPEN_PREFIX` or `COMPLETE_WINDOW`. Export/import validates their bounds and preserves unknown legacy fields as unknown. Internal scheduling counters do not establish acoustic accuracy or audible-word coverage.

Required PR and signed-release validation execute `:caption-core:jvmTest` and retain its JUnit XML with existing Android evidence. Portable regression runners in `scripts/validation/pocket_caption_*_host.py` verify cached compiler/test dependency hashes before execution and record actual source hashes plus explicit boundary ports. Native controls are separate from real-model JNI/device measurements.

The physical release targets from the design remain independently measurable targets: median absolute word onset error at most 60 ms, P95 at most 120 ms, pre-onset availability for at least 95% of **all** audible words, and drift of at most 30 ms between the first and last five minutes of a 30-minute run. Denominators must include missing, rejected and late words; testing only accepted cues is insufficient. Test speaker, wired/USB and Bluetooth routes, pause/resume and route changes, 100 replay/cancel cycles, normal and rapid text arrival, UI stalls and sustained thermal load. English, French and Portuguese need their own labelled recordings; mainland and Azorean pronunciation quality is independent from source/timing correctness.

Host tests establish only their recorded software behavior. No host simulation or alignment model score establishes these physical targets, pronunciation quality, battery consumption, GPU/NPU execution or a signed release. Current-head Android checks, post-merge checks, verified signed artifacts and existing scoped release limitations remain mandatory.

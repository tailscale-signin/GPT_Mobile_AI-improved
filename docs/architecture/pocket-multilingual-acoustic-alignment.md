# Pocket multilingual acoustic alignment

## Implemented path

Pocket Multilingual has a separate, verified CPU acoustic model for individual-word captions in every language currently offered by its voice pack: English, French, German, Spanish, Italian, Brazilian Portuguese and Dutch. The same path serves ordinary replies, translated replies, warm voice changes and playback benchmarks. English-only CPU and compiled GPU/NPU Pocket also use this pack when installed; legacy-only English installations retain their existing alignment path. The shared caption configuration keeps the selected pack immutable for a resident engine. A shared-pack readiness change replaces the English factory identity, including during preparation, without changing the selected voice. Alignment remains CPU regardless of the synthesis backend.

The new path aligns the **known text actually sent to synthesis against its generated PCM**. It does not allocate time by character count, replace the source with an ASR transcript, or treat a phrase interval as individual-word evidence. Alignment is optional: a missing pack, denied memory admission, unsupported text, weak acoustic match or invalid result preserves the native synthesis timing where supplied, or an audio-timed whole-phrase caption for cue-less compiled output. Such a fallback is reported separately and cannot qualify individual-word coverage.

This implementation is not a guarantee of flawless acoustic boundaries. Its learned CTC frame intervals are estimates on a 20 ms grid. The source and host checks described below do not measure human-annotated word-boundary error, physical Android audible synchronization, sustained latency, battery use or thermal behavior.

## Model and installation

`PocketForcedAlignmentModelStore` pins the Omnilingual ASR CTC 300M v2 INT8 ONNX weights and their matching character vocabulary. The two files total **328,184,981 bytes**, displayed as approximately **313 MiB**. Both size and SHA-256 must match before the store publishes readiness; model acquisition reuses the existing verified-generation and native-use lease rules. The full immutable identities, publisher audio references and download sources are in `scripts/testdata/pocket-forced-alignment-inputs.json`. Model and dataset attribution is in `docs/licenses/pocket-multilingual-alignment.md`.

Fresh explicit **English only** and **Multiple languages** setup add the alignment pack to the selected recognition and Pocket voice downloads. A version-2 installation identity binds all three packs, including both alignment artifact digests. The persisted `setupForcedAlignment` selection also covers the period before Android schedules the transfer. Restored version-1 jobs, old pending/completed selections and explicit opt-outs retain their accepted identity and byte total. Opening settings never starts a download. Existing users can explicitly add or remove **Pocket word timing** from Setup or Translation languages.

Installation progress, cancellation and retries retain the exact selected plan. The same `LocalVoiceModelStore` directory and revision are used by first-run installation and ordinary settings. Removal cancels the matching combined download when present, waits for its own install owner to retire, and respects a live native-use lease. A failed native close retains that lease and requires recovery instead of deleting mapped weights.

## Text and sample ownership

`PocketCaptionVoicePhraseEngine` preserves the delegate's original synthesis call and continuous incremental input with captions both on and off. Caption processing never withholds PCM, inserts silence, restarts synthesis after a word count, or waits for native word timestamps. SDK timing remains explicitly estimated.

`PocketCaptionCapture` retains a separate rolling copy of at most eight seconds of already-emitted, post-tempo PCM. Completed SDK source windows use up to four central words and bounded known neighbors, with the complete request limited to eight words and 128 characters, without changing the original speech boundaries. Cue-less compiled output keeps its original phrase and submits it after synthesis only when the text/audio fit the same bounds. No invented timing partitions are introduced for oversized or unmatched source.

`PocketCaptionWorker` runs one acoustic job with up to three pending copied windows for shared CTC; legacy alignment keeps one pending window. A newer pending window replaces obsolete pending analysis under backlog; no audio is dropped. Preparation and inference run on a separate CPU caption lane with memory admission. A delayed acoustic result reaches `VoiceCaptionUpdate`, a metadata-only callback whose stream identity, UTF-8 spans and emitted frame bounds are revalidated. The queue refines current/future highlights, preserves already-heard lexical progress and native duration cues, and never replays completed words. Captions-off does not start alignment.

Playback publishes its live queued-audio reserve to this worker. Cold model construction requires enough measured queued audio for its admission reserve while the reply may still produce PCM. After synthesis completes it can also run without that reserve. A temporary text or segment gap is not reply completion. Warm inference needs the speech reserve plus a margin derived from observed alignment work, and yields when the reserve falls. Playback polls repeat native cancellation until the active invocation returns, covering cancellation before JNI publishes its run handle. One-time construction time is kept separate from warm inference cost. Idle ONNX worker pools do not spin.

The PCM producer shares only the brief timeline lookup with caption updates. Caption projection, replacement and observer callbacks run outside its stream monitor. Capture copies PCM in bounded chunks and only copies a cue's UTF-8 span when looking up its text. Live captions-off cancels optional alignment without taking the synthesis-owner monitor or cancelling speech. User recognition/source text remains visible; the preference controls spoken assistant captions only.

For each stream, the wrapper reads the actual delegate's selected synthesis language after voice selection. It resets its status, counters and attempt identity, so a warm transition from English to French or Dutch cannot inherit the preceding language. An unavailable aligner is retried on a later stream after installation or memory recovery.

`PocketForcedCaptionSource` retains immutable UTF-8 source spans. Unicode letters, numbers and combining marks remain valid word content. Internal apostrophes and lexical hyphens retain their display ownership; normalization to NFC and lowercase affects the CTC target labels only. Repeated words retain their order and positions. Unsupported symbols, malformed Unicode, unsupported vocabulary and ambiguous decimal readings decline word alignment rather than inventing a reading after synthesis. Existing pronunciation-to-display projection remains responsible for mapping the already spoken text back to the displayed source.

Alignment receives the actual final 24 kHz PCM after the configured tempo transform. Native bandlimited resampling prepares the 16 kHz model input without changing the source clock. The model's unpadded convolution geometry has a 320-sample hop and 400-sample receptive field; the fixed cell origin is derived from those dimensions. Returned half-open intervals are converted back to the **original input sample domain**, without stretching them to fill phrase duration or appending analysis padding to playback audio.

The CTC dynamic program follows the complete known target sequence, including blank transitions and repeated labels. Target-state occupancy supplies both interval ends. An unconstrained transcription is used only as one rejection signal, never as replacement caption text or timestamp authority. Path gap, token posterior and per-word evidence reject mismatches. These scores are not calibrated probabilities that a boundary is correct.

Streaming analysis windows explicitly identify their copied leading and trailing context in original PCM frames. The forced aligner permits unrelated neighboring speech only inside those bounded edges (at most half a second per edge); it still requires the complete target, exact target order and the unchanged per-word, path-gap and lexical-agreement gates. Complete utterance calls pass zero context and retain their strict whole-audio contract. Without this distinction, the 250 ms speech copied around successive SDK windows was forced into CTC blank states and could make a correctly installed timing pack reject every subsequent window. Repeated complete targets in omitted edge speech remain ambiguous and are rejected. This fixed-context path remains available for complete targets without known neighbors. Rolling windows now carry their exact neighboring source words as described below; model and vocabulary pins are unchanged.

The current rolling path uses `PocketCaptionNeighborhood` to identify complete mandatory target words inside bounded known source. CTC can consume partial known neighboring words at the audio edges, and cannot substitute arbitrary neighboring speech for the target. Ambiguous repeated targets and truncated target boundaries decline word cues. Only target words enter the metadata callback, with their original UTF-8 offsets. Shared English uses the same context policy as multilingual speech.

Accepted acoustic endings correct only subsequent copied search windows, by at most one second. Rejection can expand copied edge context to half a second and include a second known neighbor. An estimated cue, stale result or evicted anchor cannot establish new acoustic progress. Recovery never inserts audio or distributes word times by text length. Runtime `ort1.31-omnilingual-ctc-v2-forced3-known-source` and source policy `pocket-ctc-unicode-source-v2-neighborhood` invalidate earlier implementation qualification. The [December 5 repair](../repairs/pocket-word-timing-2026-12-05.md) records tests and remaining device limits.

The output acknowledges a PCM chunk after recording its source/frame map and before waiting for bounded audio-queue space. That one-shot acknowledgement allows the independent caption worker to analyze the existing PCM lead during queue backpressure; a consumer without the hook acknowledges on successful return. Retired or declined chunks cannot start caption work, and no acoustic callback can precede its source/frame map.

This correction does not delay playback to wait for captions. The first window can still finish after its words are audible when synthesis and alignment have no queued lead; expired words remain expired. Native synthetic-logit controls prove the bounded context contract and frame projection, while full JNI/model, Android and handset timing qualification remain separate requirements.

Kotlin validates result dimensions, finite values, monotonic bounds, complete source coverage, frame geometry and sample-rate correspondence before creating `FORCED_ALIGNMENT` cues. Cues then use the existing retained-PCM, pause, presentation-clock, revision and source-projection pipeline. Caption placement still follows presented audio, not synthesis completion.

## Resource and lifecycle rules

The model uses the already pinned ONNX Runtime CPU implementation. There is no new accelerator selection or claim of GPU/NPU alignment. A conservative admission policy requires 1,536 MiB of observed available memory before loading and 384 MiB before inference with a resident model; low-memory or unavailable observations reject admission. These are reserve policies, not measurements of Android peak allocation. Memory refusal releases a safely retired aligner and preserves phrase captions.

Active alignment has its own cancellation reference, allowing Stop to terminate an ONNX run without waiting on the synthesis lock. Each job captures its own conversation privacy context. Cancellation invalidates pending results; model close waits for the independent acoustic worker to retire without taking the speech inference gate. JNI handles have shared ownership; Java close waits for serialized work to unwind. An uncertain native retirement keeps ownership quarantined. Successful cancellation permits a later healthy stream; an idle cancellation does not poison the next operation.

ONNX session construction has no exposed cancellation handle. An admitted construction can overlap speech or a quickly started next reply until construction returns; it never blocks the PCM callback, but its resource cost still requires device qualification. Legacy Moonshine alignment also lacks native inference cancellation. The scheduling and callback regressions do not establish physical-device freedom from resource contention.

## Observations and compatibility

`VoiceCaptionAlignmentEvidence` is independent of hardware-execution evidence, which may be absent on the CPU MediaPipe path. The output worker samples it on chunks, finalization and asynchronous metadata callbacks. Each callback carries its original attempt evidence even when the next phrase has begun. Provisional phrase spans and dropped analysis remain visible; a refinement cannot retroactively establish that an earlier word was displayed with acoustic timing. A bounded attempt ledger retains implementation/model/language, observed status, aligned-word and fallback-segment counts and elapsed time. It exports no private text, recognized words or audio.

Playback protocol 10 qualifies the live-reserve policy and uses Unicode source-manifest version 2. Protocols 8 and 9 retain their Unicode manifest identity but remain historical. Protocol 7 and earlier retain their exact historical ASCII manifest/hash reconstruction; importing older reports cannot acquire current qualification. Reports separately count forced alignment, old ASR alignment, SDK/native timing and phrase cues. An installed model or a status receipt alone cannot manufacture word coverage or measured acoustic accuracy. Benchmark continuation verifies the shared pack for both CPU Pocket variants and compiled English Pocket; a busy optional download is explicitly unverified and cannot block on its transfer lock or qualify a saved profile.

## Continuity regression scope

The caption continuity regression suite stalls model preparation, inference, caption observers and SDK timestamp publication while checking that original PCM and the next synthesis input continue. It also covers live reserve preemption, text gaps, captions-off during speech, bounded analysis backlog, late source-watermark corrections, quiet-pause transforms, cancellation races, per-job privacy and native lease retirement. The current capture policy is `pocket-playback-pcm-v10-known-source`, invalidating earlier capture profiles while retaining the current native-entry and speech-reserve scheduling rules. Previous acoustic-model receipts remain historical model evidence, not qualification of the new concurrency or physical handset rhythm.

## Verification and repeatable native checks

The host acoustic suite uses two public FLEURS recordings per supported language with independently supplied publisher transcripts. These are 14 recordings, not manually annotated word-boundary fixtures. The production JNI/model has accepted all 14 references and rejected deliberately substituted words, unrelated text, noise and silence. Additional controls check fixed silence shifts, 24-to-16 kHz conversion back to the input domain, warm multilingual reuse, active cancellation recovery and closed handles. Portable CTC controls compare the dynamic program with exhaustive independent path enumeration.

The committed repeatable path is:

```bash
python scripts/prepare_pocket_alignment_inputs.py --output-dir /path/to/inputs
python scripts/run_pocket_alignment_native.py \
  --inputs /path/to/inputs \
  --native-library-dir /path/to/built/jni \
  --ort /path/to/verified/ort \
  --jdk /path/to/jdk21 \
  --output /path/to/receipts
```

The downloader independently verifies selected WAV members and the exact publisher transcript files. It streams only the required part of each immutable archive and does not claim to hash an unread whole archive. The runner checks all input identities, executes with checked JNI, records the actual library and source identities, and fails if a required case fails. Invalid prerequisites remove prior success receipts before returning. The existing speech-engine CI runs this path after building the real shared library.

The host build uses `BUILD_TESTING=ON` and supplies `pocket_resample_fixture`
beside `libtimed_kokoro.so`. This fixture helper is excluded from Android builds.
It prepares the exact 16 kHz analysis PCM for a retained 24 kHz float32 input
with the pinned filter configuration. Adjacent production JNI calls must then
preserve the exact 3/2 original-domain conversion for every token and displayed
word. Negative controls require rejection of missing scaling, double scaling
and clipping at the shorter analysis length. Fixed-logit C++ cases independently
check sample coordinates and clipping without another model inference.

Original 16 kHz audio and audio that has passed through upsampling and filtering
can produce different learned acoustic paths. The runner retains those timing
differences separately from the exact projection check, along with both paired
PCM files and their hashes. Paired analysis PCM does not establish bitwise model
emission equality or human-annotated word-boundary accuracy.

CI also installs the existing hash-pinned Pocket SDK into a dedicated environment and runs `scripts/capture_pocket_alignment_fixtures.py`. It captures two fixed source phrases per language as actual 24 kHz float PCM, preserving the SDK sample bits without trimming, normalization, resampling or ASR-derived reference text. A bounded child process owns synthesis and is retired on cancellation or timeout. The manifest binds all 14 WAV hashes, exact source phrases and voices, model revision and native SDK identity. The native runner's `--generated-audio` option validates this manifest and aligns these recordings alongside the independent FLEURS references, retaining their different transcript origins. The CI step requires successful inference; a blocked capture cannot qualify or silently skip it.

The current local host lacks `/sys/devices/system/cpu/possible`, which the published SDK requires. The capture attempt stopped before importing native code or downloading its model and records `BLOCKED` with `inference_executed: false`. Therefore, actual Pocket-generated corpus qualification remains pending CI. Controlled capture-integrity tests establish byte preservation, manifest rejection and process retirement, not successful speech synthesis.

The actual Kotlin source parser, production JNI, frame mapping, quiet-pause trim and caption queue also pass all 14 public references, producing 139 word cues. That run uses one resident model and checks lease release and source/model/library identities before and after execution. Its references have no human word-boundary annotations.

Focused Kotlin, playback, Compose, preference and installer suites cover the corresponding application boundaries. Their receipts are separate from native acoustic execution and from a complete Android build. The unchanged Android compiler memory preflight cannot establish sufficient headroom on this host, so full application compilation and Android execution remain CI requirements.

Source-bound evidence:

- [Native model and controls](../audits/pocket-multilingual-acoustic-native.json).
- [Kotlin-to-native caption integration and capture controls](../audits/pocket-multilingual-caption-integration.json).
- [Setup, installer, metrics and Compose boundaries](../repairs/pocket-multilingual-setup-and-evidence-2026-11-28.json).
- [Backend, translation dialog and output-worker integration](../repairs/pocket-multilingual-integration-2026-11-28.json).
- [Task and publication checkpoint](../repairs/pocket-multilingual-acoustic-alignment-2026-11-28-task.json).

# Pocket multilingual acoustic alignment

## Implemented path

Pocket Multilingual now has a separate, verified CPU acoustic model for individual-word captions in every language currently offered by its voice pack: English, French, German, Spanish, Italian, Brazilian Portuguese and Dutch. The same path serves ordinary replies, translated replies, warm voice changes and playback benchmarks. English-only Pocket and its compiled GPU/NPU routes retain their existing English alignment pack.

The new path aligns the **known text actually sent to synthesis against its generated PCM**. It does not allocate time by character count, replace the source with an ASR transcript, or treat a phrase interval as individual-word evidence. Alignment is optional: a missing pack, denied memory admission, unsupported text, weak acoustic match or invalid result preserves the native synthesis timing where supplied, or an audio-timed whole-phrase caption for cue-less compiled output. Such a fallback is reported separately and cannot qualify individual-word coverage.

This implementation is not a guarantee of flawless acoustic boundaries. Its learned CTC frame intervals are estimates on a 20 ms grid. The source and host checks described below do not measure human-annotated word-boundary error, physical Android audible synchronization, sustained latency, battery use or thermal behavior.

## Model and installation

`PocketForcedAlignmentModelStore` pins the Omnilingual ASR CTC 300M v2 INT8 ONNX weights and their matching character vocabulary. The two files total **328,184,981 bytes**, displayed as approximately **313 MiB**. Both size and SHA-256 must match before the store publishes readiness; model acquisition reuses the existing verified-generation and native-use lease rules. The full immutable identities, publisher audio references and download sources are in `scripts/testdata/pocket-forced-alignment-inputs.json`. Model and dataset attribution is in `docs/licenses/pocket-multilingual-alignment.md`.

Fresh explicit **Multiple languages** setup adds the alignment pack to the selected Nemotron CPU and Pocket Multilingual voice downloads. A version-2 installation identity binds all three packs, including both alignment artifact digests. The persisted `setupForcedAlignment` selection also covers the period before Android schedules the transfer. Restored version-1 jobs and old pending/completed selections retain their original two-pack identity and byte total. Opening settings never starts a download. Existing users can explicitly add or remove the alignment pack from voice settings or Translation languages.

Installation progress, cancellation and retries retain the exact selected plan. The same `LocalVoiceModelStore` directory and revision are used by first-run installation and ordinary settings. Removal cancels the matching combined download when present, waits for its own install owner to retire, and respects a live native-use lease. A failed native close retains that lease and requires recovery instead of deleting mapped weights.

## Text and sample ownership

`PocketCaptionVoicePhraseEngine` preserves the delegate's original synthesis call and continuous incremental input with captions both on and off. Caption processing never withholds PCM, inserts silence, restarts synthesis after a word count, or waits for native word timestamps. SDK timing remains explicitly estimated.

`PocketCaptionCapture` retains a separate rolling copy of at most eight seconds of already-emitted, post-tempo PCM. Completed SDK source windows of up to eight words and 128 characters can be refined without changing the original speech boundaries. Cue-less compiled output keeps its original phrase and submits it after synthesis only when the text/audio fit the same bounds. No invented timing partitions are introduced for oversized or unmatched source.

`PocketCaptionWorker` runs one acoustic job with one pending copied window. A newer pending window replaces obsolete pending analysis under backlog; no audio is dropped. Preparation and inference run on a separate CPU caption lane with memory admission. A delayed acoustic result reaches `VoiceCaptionUpdate`, a metadata-only callback whose stream identity, UTF-8 spans and emitted frame bounds are revalidated. The queue refines current/future highlights, preserves already-heard lexical progress and native duration cues, and never replays completed words. Captions-off does not start alignment.

For each stream, the wrapper reads the actual delegate's selected synthesis language after voice selection. It resets its status, counters and attempt identity, so a warm transition from English to French or Dutch cannot inherit the preceding language. An unavailable aligner is retried on a later stream after installation or memory recovery.

`PocketForcedCaptionSource` retains immutable UTF-8 source spans. Unicode letters, numbers and combining marks remain valid word content. Internal apostrophes and lexical hyphens retain their display ownership; normalization to NFC and lowercase affects the CTC target labels only. Repeated words retain their order and positions. Unsupported symbols, malformed Unicode, unsupported vocabulary and ambiguous decimal readings decline word alignment rather than inventing a reading after synthesis. Existing pronunciation-to-display projection remains responsible for mapping the already spoken text back to the displayed source.

Alignment receives the actual final 24 kHz PCM after the configured tempo transform. Native bandlimited resampling prepares the 16 kHz model input without changing the source clock. The model's unpadded convolution geometry has a 320-sample hop and 400-sample receptive field; the fixed cell origin is derived from those dimensions. Returned half-open intervals are converted back to the **original input sample domain**, without stretching them to fill phrase duration or appending analysis padding to playback audio.

The CTC dynamic program follows the complete known target sequence, including blank transitions and repeated labels. Target-state occupancy supplies both interval ends. An unconstrained transcription is used only as one rejection signal, never as replacement caption text or timestamp authority. Path gap, token posterior and per-word evidence reject mismatches. These scores are not calibrated probabilities that a boundary is correct.

Kotlin validates result dimensions, finite values, monotonic bounds, complete source coverage, frame geometry and sample-rate correspondence before creating `FORCED_ALIGNMENT` cues. Cues then use the existing retained-PCM, pause, presentation-clock, revision and source-projection pipeline. Caption placement still follows presented audio, not synthesis completion.

## Resource and lifecycle rules

The model uses the already pinned ONNX Runtime CPU implementation. There is no new accelerator selection or claim of GPU/NPU alignment. A conservative admission policy requires 1,536 MiB of observed available memory before loading and 384 MiB before inference with a resident model; low-memory or unavailable observations reject admission. These are reserve policies, not measurements of Android peak allocation. Memory refusal releases a safely retired aligner and preserves phrase captions.

Active alignment has its own cancellation reference, allowing Stop to terminate an ONNX run without waiting on the synthesis lock. Each job captures its own conversation privacy context. Cancellation invalidates pending results; model close waits for the independent acoustic worker to retire without taking the speech inference gate. JNI handles have shared ownership; Java close waits for serialized work to unwind. An uncertain native retirement keeps ownership quarantined. Successful cancellation permits a later healthy stream; an idle cancellation does not poison the next operation.

## Observations and compatibility

`VoiceCaptionAlignmentEvidence` is independent of hardware-execution evidence, which may be absent on the CPU MediaPipe path. The output worker samples it on chunks, finalization and asynchronous metadata callbacks. Each callback carries its original attempt evidence even when the next phrase has begun. Provisional phrase spans and dropped analysis remain visible; a refinement cannot retroactively establish that an earlier word was displayed with acoustic timing. A bounded attempt ledger retains implementation/model/language, observed status, aligned-word and fallback-segment counts and elapsed time. It exports no private text, recognized words or audio.

Playback protocol 9 qualifies the asynchronous continuity contract and uses Unicode source-manifest version 2. Protocol 8 retains its Unicode manifest identity but remains historical. Protocol 7 and earlier retain their exact historical ASCII manifest/hash reconstruction; importing older reports cannot acquire current qualification. Reports separately count forced alignment, old ASR alignment, SDK/native timing and phrase cues. An installed model or a status receipt alone cannot manufacture word coverage or measured acoustic accuracy.

## Continuity regression scope

The caption continuity regression suite stalls model preparation, inference and SDK timestamp publication while checking that original PCM and the next synthesis input continue. It also covers bounded analysis backlog, late source-watermark corrections, quiet-pause transforms, cancellation, per-job privacy and native lease retirement. The current implementation ID is `pocket-audio-first-v3`, invalidating earlier buffered-path benchmark continuation. Previous acoustic-model receipts remain historical model evidence, not qualification of the new concurrency or physical handset rhythm.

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

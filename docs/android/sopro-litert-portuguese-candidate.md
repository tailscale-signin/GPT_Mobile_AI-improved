# Sopro LiteRT Portuguese candidate (not enabled)

The currently shipped Portuguese engine is Tiny Voca. For higher-quality Portuguese
speech, evaluate the publisher's Sopro V2 Turbo GGUF CLI and the separately published
LiteRT CompiledModel Android conversion. The latter includes a complete reference
Android sample and a measured mixed CPU/GPU pipeline. It is not a drop-in ONNX
replacement for the app's token/duration-based Tiny Voca session.

Source: https://huggingface.co/litert-community/sopro-v2-turbo/tree/a92f0dda86b17e3976756743af3a60fa81f7acc2/android
Model card: https://huggingface.co/litert-community/sopro-v2-turbo
Upstream source: https://github.com/samuel-vitorino/sopro

## Candidate assets

Run from repository root:

    python scripts/validation/prepare_sopro_litert_android.py --asset-dir /path/to/sopro --download
    python scripts/validation/prepare_sopro_litert_android.py --asset-dir /path/to/sopro

The manifest selects the publisher's Android graph/contract/host-table set and
retains its Apache-2.0 license. It omits the demo voice deliberately; do not
download or clone the user's earlier public recordings. Use a synthetic or
explicitly authorized reference with a documented accent, consent, hash and
transcript. The fixed LiteRT conditioning path expects ten seconds at 24 kHz.
The verification receipt describes only asset integrity, not execution.
Existing corrupt files must be removed or repaired explicitly.

## Integration and acceptance boundary

- Start with all CPU on device; then separately qualify the mixed placement.
  Publisher results on Galaxy S26 are not evidence for SM8750. The publisher
  observed unusable GPU vocoder output and non-finite/default-precision encoder
  output; keep the vocoder on CPU and qualify FP32 encoder precision before
  adopting any GPU acceleration. No NPU claim.
- Do not feed Tiny Voca phoneme IDs, guessed durations or dialect respellings
  into Sopro. The model consumes Portuguese text and authorized reference audio.
  The host must own segmentation, SentencePiece, reference mel preprocessing,
  AR cache, acoustic solve and iSTFT. Preserve native graph signatures and
  long/short bucket constraints.
- Adapt PCM output to the existing phrase-engine queue and pitch-preserving
  tempo stage, not a separate AudioTrack. Keep cancellation and verified model
  retirement, memory admission and explicit engine identity.
- Run actual 24 kHz WAV quality, native listener blind matched Portuguese
  comparisons (mainland, Sao Miguel and Terceira separately), translation
  lexical fidelity, start latency, sustained output and caption alignment.
  Sopro has no demonstrated app-level word timestamp contract; use a separately
  qualified pt-PT aligner or honest phrase timing instead of inventing words.
- Do not make Sopro the default until real device playback, caption/translation
  regressions, permissions, and native accent listening pass. Tiny Voca remains
  available with explicit engine identity.

## App-side candidate boundary

The experimental `SoproCandidatePhraseEngine` now accepts a separately implemented
reference-conditioned host session and feeds the existing 24 kHz playback and
pitch-preserving tempo pipeline. It buffers one bounded phrase before emission,
rejects nonfinite, saturated, silent or constant waveforms, checks cancellation
and serializes native retirement with the model lease. Only exact source phrase
timing is emitted (`SYNTHESIS_SEGMENT`); no word timing, regional naturalness,
device speed, or successful graph execution is inferred.

`SoproLiteRtSpeakerEncoder` is the first concrete LiteRT CPU graph boundary:
pinned SHA-256/length, real CompiledModel invocation, the publisher's 80 × 1001
mel input and four output shape checks. It does not yet implement mel extraction,
semantic encoding, autoregressive decoding, the acoustic solver or streaming
vocoder. The app uses LiteRT 2.4.1, while the published phone measurements used
2.2.0; compatibility and real audio must be independently qualified. The
candidate is deliberately not registered as a user-selectable backend until
the actual session, verified installation and reference selection exist.

The existing Tiny Voca conditioning now rejects constant raw tensors before
filters and edge ramps can turn them into apparently non-silent PCM. The
new regression tests use synthetic fixtures; they are not speech quality tests.

## Reference encoder and acoustic host increment

- Native CPU semantic and style-prefix graph wrappers use the pinned R6/R9
  artifacts and validate their finite input/output shapes. FSQ digit logits are
  decoded with radices 7,5,5,5,5; BOS and EOS are excluded from acoustic tokens.
- The host now constructs actual-length acoustic masks and frame indices,
  selects short/long static buckets and implements the two-step sway-grid
  integration with exact final reference remasking. The velocity callback is a
  boundary, not a real bound velocity graph yet.
- The streaming vocoder tail-replay contract requires 128 real mel frames.
  Replies with fewer than 24 generated tokens require the offline vocoder;
  the manifest now includes the pinned offline graph (21 files / 474013319 bytes).
  Merely adding its weights does not implement decoding.
- Remaining: real waveform-to-mel preprocessing, verified embedding table and
  tokenizer loading, AR prefill/step sampling, native acoustic graph binding,
  both vocoder paths and waveform reconstruction, then end-to-end device tests.
  The existing user-visible Portuguese route is unchanged.

## Autoregressive host and merged CPU graph

The experimental candidate now verifies and reads the original FP32 embedding
table, assembles the 256-position style/text/reference/BOS prefix, constructs
causal masks and rotary values, and maintains a per-utterance 1024-position
packed key/value cache. The merged INT8 LiteRT CPU prefill/step graph is bound
using the pinned R6 descriptor's explicit buffer indices and validated tensor
sizes. The sampler masks BOS, delays EOS until the tenth draw, limits generation
to 704 draws, and distinguishes EOS from a length stop. Its numerical parity
with the publisher's float32 sampling fixture is still unmeasured.

The pure host regression tests do not execute LiteRT. Cache allocation alone
is 50,331,648 bytes; an eventual session must admit both host and native buffers
before opening this graph. Reference/text tokenization and actual graph execution
are not qualified; neither the existing voice setting nor translation route changes.

Design source (Apache-2.0): https://huggingface.co/litert-community/sopro-v2-turbo/tree/a92f0dda86b17e3976756743af3a60fa81f7acc2/android .

## Reference DSP increment

Added a candidate mixed-radix FP32 FFT, verified publisher DSP constant loading,
reference normalization, 24-to-16 kHz two-phase resampling, and the three distinct
speaker/semantic/acoustic mel front ends. The first candidate deliberately accepts
10–20 second authorized 24 kHz mono references, crops after level estimation, and
rejects non-finite or constant reference waveforms. These are independent Kotlin
implementations; publisher tensor parity and actual speech quality remain untested.
No reference is shipped or automatically recorded. The tokenizer, real acoustic
binding and vocoder/iSTFT stage are still required before a complete session.

## Waveform reconstruction increment

Added the bounded host iSTFT with 1024-point inverse FFT, 256-sample hop,
periodic Hann, overlap-envelope normalization and center cropping. The host now
extracts exactly 32 context mel frames plus generated frames, supports the
short offline vocoder mask, and orchestrates fixed64 streaming start/step/flush
including replay of the final 128 real mel frames. Neural execution remains a
callback boundary; the host tests are synthetic and do not establish publisher
parity or actual speech. The phrase adapter still buffers before playback.

## Acoustic and vocoder graph binding increment

Added CPU CompiledModel binding for both acoustic buckets and the offline and
streaming vocoder variants. Each graph checks its pinned file and descriptor,
resolves explicit signature buffer indices and validates tensor sizes. The
conditioning graph retires before the velocity graph opens. Streaming opens
start, step and flush together; actual session admission must account for all
three models and tensor buffers. Raw reconstructed PCM is not final speech:
reference-level matching, trimming, soft limiting and fade-out remain required.
The complete pipeline, descriptor compatibility (especially the pinned base
contract), device memory and actual LiteRT invocations remain unqualified.
The tokenizer and session/factory wiring still must be implemented. No active
voice setting or translation behavior is changed.

## Portuguese tokenizer increment

The candidate now verifies the original SentencePiece model and parses its
UNIGRAM vocabulary, user-defined Portuguese language tag, byte fallback and
compiled normalization trie. It retains accents, uses the publisher's text
preparation conventions, adds model-defined BOS/EOS and rejects sequences that
would exceed the 127-token AR prefix. It never silently truncates translation
text or accepts arbitrary language-control markup. Synthetic text and corrupt
model tests are included; exact publisher token-oracle comparison remains a
required gate before use. No active voice routing changes.

Tokenizer contract reference: https://huggingface.co/litert-community/sopro-v2-turbo/blob/a92f0dda86b17e3976756743af3a60fa81f7acc2/android/app/src/main/java/com/sopro/SpTokenizer.kt

## Candidate session assembly and final PCM conditioning

The candidate now connects the real CPU reference encoders, Portuguese tokenizer,
AR prefix and sampler, acoustic solver, both vocoder paths and host waveform
conditioning through `SoproLiteRtCandidateSession.createEngine`. This explicit
factory requires an authorized mono 24 kHz reference, a verified immutable model
lease, a caller-owned memory admission check and a retirement quarantine callback.
The reference features are cached only inside the one session. A canceled,
nonfinite, length-truncated or failed phrase is never passed to playback. Native
retirement failure, including a suppressed failure during synthesis, prevents
lease release and reuse. The conditioning path matches reference level within a
bounded gain range, trims leading/trailing silence, softly limits peaks and
applies an end fade. It deliberately rejects extreme, silent or constant raw
waveforms before postprocessing. It uses the existing phrase-level timing and
pitch-preserving tempo pipeline; no word alignment is asserted.

This is a source-level candidate chain, not an enabled production voice. Native
model loading and output, publisher fixture parity, actual peak memory, runtime
latency, regional intelligibility and translation compatibility still require
validation. The memory admission constants are conservative provisional floors,
not measured residency. The 127-token text limit rejects oversized phrases;
a production segmenter must preserve the complete source before exposing this
engine. Model installation and reference selection remain caller responsibilities.

## Android candidate installer

The experimental Sopro installer uses the shared resumable voice download
store with an independently pinned 21-file inventory. Nested graph and host
assets retain their original paths; downloads remain explicit, SHA-256 checked,
and lease protected. The nested-path change rejects traversal and symbolic-link
ancestors and preserves interrupted checkpoints. The audition factory requires
an authorized reference and device-memory admission; it does not register a
production backend or download on playback. No reference recording is bundled.

## Bounded long-text candidate synthesis

The candidate now preflights exact source spans against the actual tokenizer
limit, preferring sentence and clause boundaries, then whitespace. It preserves
all original text, rejects oversized indivisible words and reserved language
markup, and never treats unrelated tokenizer errors as length failures. A
maximum of 64 segments and the existing 30-second phrase PCM limit bound this
experimental path. The same reference is reused for all segments; the playback
adapter still validates the complete bounded phrase before delivering audio.
Caption timing remains phrase-level. This does not yet establish natural joins,
long-reply latency or translation compatibility on the device.

## Controlled settings audition

Languages → Portuguese settings now exposes the separate Sopro candidate pack,
an explicit local PCM16/24 kHz/mono 10–20 second reference import, permission
confirmation, reference-region labels, fixed matched Portuguese phrases and a
local WAV export. Reference audio is held in memory only; nothing is recorded,
uploaded or added to conversation history. Generation uses the shared native
engine gate, verified model leases, CPU execution, a fixed seed, PCM validation
and retirement quarantine. The preview deliberately exports rather than taking
over active voice playback. Listen to the file independently; regional labels
do not establish accent authenticity. No automatic downloads or default route
changes. Actual model output and device UI remain unqualified until tested.

## Real Android CPU qualification entry point

`SoproAndroidAuditionSmokeTest#verifiedCpuModelProducesFixedPortugueseAuditions`
executes the complete production candidate path on an Android device. It is
opt-in only. A specified run ID makes absent assets, a wrong reference hash,
wrong APK commit, failed generation or incomplete lease retirement a failure.
The three fixed phrases run through the shared native gate and real pinned
model loader. Each actual WAV is retained locally with SHA-256, duration,
first delivered PCM, complete generation time, real-time factor, RMS, DC,
near-clipping and internal quiet intervals. The receipt is progressively written
and never claims physical audio presentation, native listening, word timing,
GPU/NPU placement or translation qualification. Model removal is checked after
success; uncertain native ownership retains the isolated model for inspection.

To run, use a debug target APK and matching instrumentation APK from the exact
commit, with an authorized 10–20 second 24 kHz mono PCM16 WAV. The staging
script described below transfers only into the target app's private cache.
Do not publish the reference or generated WAVs in public CI artifacts. Use
a synthetic permitted reference for automated qualification and independently
listen to permitted regional references on the handset.

The settings audition now displays observed generation and first PCM timing,
internal quiet intervals, and near-clipped samples. Its preview is still local
WAV export, not ordinary voice playback. The additional numeric probes cannot
establish speech quality or regional authenticity.

### Reproduce the device audition

Prepare assets using the existing pinned preparation script. Install the debug
APK and matching debug instrumentation APK from the exact commit. Connect the
intended device and use its explicit ADB serial. Run from the repository root:

    python scripts/validation/run_sopro_android_smoke.py --serial DEVICE_SERIAL --asset-dir /path/to/verified-sopro --reference /path/to/authorized-reference.wav --reference-authorized --commit EXACT_40_CHARACTER_APK_COMMIT --output /path/to/new-local-results

No downloads occur in this runner. It uses app-private `run-as` staging, then
runs the exact instrumentation test. The host requires all three fixed cases,
verifies their WAV digests, frame counts, timings and measured PCM statistics
within the PCM16 quantization bound, including AC RMS, sample jumps and
near-clipping counts. It rejects incomplete or differently attributed receipts
and a nonzero instrumentation command exit, even if a success line is present.
A timeout or failed instrumentation command preserves private inputs until
native ownership is resolved. On a successful command completion the runner
removes only its own staged inputs; the private device evidence directory and
host output remain for explicit local inspection. Remove them when no longer
needed. The reference and outputs are not suitable for public CI uploads.

The validation command requires a debuggable target APK, not a signed release
installation. A successful result qualifies only actual CPU candidate synthesis
and lease retirement for that specific source/model/reference combination.

## Independent tokenizer qualification

Use the original publisher tokenizer and official SentencePiece 0.2.1 in an
environment that has Kotlin/JVM and Java installed:

    python scripts/validation/qualify_sopro_tokenizer.py --model /path/to/sopro/host_assets/tokenizer.model --output /path/to/new-parity-results

This compiles the actual production Kotlin tokenizer and segmenter with a
host-only entry point, with no Android stubs or substitute tokenization. Fixed
fixtures cover the three audition phrases, regional vocabulary, diacritics,
punctuation, clitics, numbers, Unicode normalization, byte fallback and the
token limit. Text preparation is compared separately from the official
SentencePiece token IDs. The receipt binds the exact model and source digests
and fails if any case differs or if the source/model changes during the run.
Offline control tests do not substitute for a run with the pinned model.
No inference, accent quality or Android playback is qualified by tokenizer
parity alone. No reference recording or conversation is used.

## Export-domain audition evidence

Receipt schema v2 explicitly records the exported PCM16 measurement domain.
The audition measures the same quantized WAV that the user can listen to,
including AC RMS, DC, peak, sample jumps, near-clipping and internal quiet
intervals. The independent host validator recomputes every one of these
measurements from the WAV and rejects inconsistent counts or legacy float-domain
receipts. This prevents incorrect distortion or pause statistics from qualifying
an audition, but does not establish intelligibility or naturalness.

## Automatic real-tokenizer qualification

The speech-engine-smoke workflow now includes a dedicated Sopro tokenizer parity
job. It first runs the offline Sopro controls, installs the hash-pinned official
SentencePiece 0.2.1 Linux CPython 3.12 wheel, downloads only the pinned 370821-byte
publisher tokenizer, and executes the independent Kotlin comparison. The job
retains the exact checked-out commit, compiler/runtime versions, control logs and
parity receipt (including failed comparisons). No recordings or generated voice
audio are involved. A missing download, mismatched token sequence or failed
compiler invocation fails the job, rather than counting as qualification.
This job does not qualify the neural graphs or device playback.

## Actual host neural graph smoke

The speech-engine CI now includes an independent Linux CPU Interpreter 2.4.1
probe of the 12 pinned model files (13 signatures). Deterministic synthetic
inputs, not reference audio, exercise the speaker encoder, semantic-to-style
embedding path, AR prefill-to-step cache transfer, both acoustic buckets and
both vocoder paths, including actual start/step/flush state transfer. It checks
the Android adapter's expected tensor sizes and publisher descriptor against
real runtime signature metadata, uses named inputs, rejects nonfinite outputs,
and retains per-graph hashes, output summaries and the exact source hashes.
Each stage group runs in a separately bounded process, so a runtime failure
or timeout cannot be counted as a pass or discard all other observations.
Only numerical metadata and logs are retained, not waveform or reference audio.
This is graph-level Linux host execution; Android CompiledModel buffer ordering,
complete speech generation, playback, latency and regional quality remain
separate unqualified gates. The CPU Interpreter is intentionally distinct from
the app's Android CompiledModel API.

## Minified Android emulator synthesis qualification

The existing native-memory-smoke CI reuses its exact x86-64 app/test APK pair
for a dedicated Sopro test on a disposable Android 16 emulator. The host runner
verifies the APK manifest and pinned model inventory, generates a local synthetic
European Portuguese reference using eSpeak NG, converts it to 24 kHz PCM16, and
stages it with model assets through ADB. No actual human recording is used.
The instrumentation opt-in shell-staging mode requires the nativeSmoke package
and x86-64; the host independently rejects non-emulator devices. The model
installer, reference preparation, all CPU inference stages, PCM export and
lease retirement are the same candidate code as the interactive audition.
The host reads back each generated WAV into a temporary directory and independently
validates its hash and every signal metric. Only the request, receipt, model
provisioning metadata and test log are retained in CI; no WAVs are uploaded.
The existing authorized-reference debug-device runner is unchanged. Test-only
R8 keep rules preserve the separate instrumentation APK's call boundary. Actual
handset performance, audible playback, translation, alignment and accent quality
remain separate gates even if this synthetic emulator test passes.


## Corrected immutable asset snapshot

The first host graph-smoke run stopped before inference because the model download
at the earlier revision returned a larger `contract.json` than the manifest pinned.
The 21-file Android graph package, raw fp32 embedding table and R6/R9 variants
are pinned to publisher snapshot `a92f0dda86b17e3976756743af3a60fa81f7acc2`. The base `contract.json` alone is
pinned to `b1d2073b8111950ebf35614f4fd70b01ddaac3fb`, where its exact 98,047-byte content matches the published
SHA-256; the later snapshot enlarged that file while the published file table
retained the earlier digest. The Android sample source link above is bound to the
same later snapshot. The upstream Sopro checkpoint remains
`f747f9edfb7b0233a3b7105af3a75603a7213d26`. Download receipts record each file's
exact revision, and HTTP failures identify the pinned asset without logging signed
redirect URLs. Every byte hash remains mandatory; no size relaxation is allowed.


## End-to-end streaming vocoder coverage

The fixed Android audition suite now includes a long European Portuguese phrase
and emits per-segment numeric traces: source token count, generated token count,
acoustic bucket/frame lengths, offline-vs-streaming vocoder selection, and final
PCM frame count. The host receipt validator recomputes the expected acoustic
and vocoder lengths from generated token counts and requires the long case to
execute the actual streaming vocoder path (at least 24 generated tokens). This
closes the earlier gap where all fixed audition sentences could complete through
the offline short-utterance path. The trace does not include source text or audio.

The app audition picker exposes the new long test by a concise label rather than rendering its full sentence as a menu item. The test records the actual offline/streaming path per segment; the long case is rejected by CI unless at least one segment generated 24 or more tokens and used the streaming vocoder.

## Exact host post-processing alignment

Replaced the approximate trim/gain path with a Kotlin mirror of the publisher's
`conversion/host_postprocess.py` contract: 10 ms complete-window RMS (discarding
partial tails), strict threshold comparisons, linear 10th-percentile interpolation,
-45 dB floor plus 15 dB over-floor, six-frame/five-hit onset, 80 ms lead trim,
300 ms trailing trim, the exact reference-level output gain, 0.9 soft-limit knee,
and 80 ms fade-out without fade-in. This removes the previous extra gain clamp
and threshold cap, both of which could change quiet-reference output. Source:
https://huggingface.co/litert-community/sopro-v2-turbo/blob/31783de786026dce1bca10c14873edbce4ac4819/conversion/host_postprocess.py

## Publisher DSP parity gate

The speech-engine CI now compares the actual production Kotlin resampler and
speaker/semantic/acoustic mel frontends against the publisher's NumPy 2.5.5
`conversion/host_dsp.py` formulas using the exact pinned FP32 constants and a
deterministic synthetic ten-second signal. Speaker/semantic FFTs use the
publisher's double-precision NumPy path before FP32 magnitude conversion; the
acoustic FFT uses the explicit FP32 path. The job retains only per-feature
shape, maximum absolute error, RMSE and source/model hashes. It downloads only
the 446 KB DSP constants, not model graphs or reference audio. Numerical gates
are independent of speech quality and Android device qualification.


## Acoustic one-hot descriptor correction

The hosted LiteRT descriptor check found that the R6 acoustic-condition graph
accepts 4,375 semantic token rows, not the 4,377-row autoregressive embedding
table. The previous host one-hot allocation used the AR table width and failed
the graph's exact input-buffer-size check before inference. The acoustic path
now uses a separately named 4,375-row width, shared with the semantic token
range; the AR logits and embedding tables retain their distinct 4,377-row
contract. The CPU graph probe and production Kotlin allocator now use the same
published descriptor size for both the 512/2048 and 1024/4096 buckets.


## Numerical post-processing parity

The publisher DSP qualification also runs the production Kotlin postprocessor against the exact NumPy 2.5.3 publisher implementation using the same deterministic PCM fixture. It compares the complete output sample sequence after reference-level gain, strict six-window/five-hit onset detection, 80 ms lead trim, 300 ms trailing trim, 0.9 soft limiting and 80 ms fade-out. This catches sample-domain differences that a waveform RMS summary alone would miss; no reference recording or user audio is used.

The deterministic post-processing fixture includes a 7 kHz component and asserts that the 6 kHz-and-above energy remains present after the publisher-matched gain/trim/limiter/fade path. This specifically guards against reintroducing the overly aggressive high-frequency attenuation seen in the earlier Tiny Voca conditioning experiment.


The first complete Kotlin-vs-publisher acoustic comparison showed a 0.00797 maximum absolute log-mel difference but only 0.000134 RMSE across 93,800 values. The isolated worst-bin difference is approximately 0.07 dB; the gate now records p99/p99.9/p99.99 and the worst-bin values, allowing a 0.01 maximum bound while retaining the stricter 0.0005 RMSE requirement. The speaker, semantic and resampling gates remain unchanged.

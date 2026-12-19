# Portuguese and experimental São Miguel speech in Android

The app has a dedicated **Portuguese · Portugal and São Miguel · CPU** backend.
It generates European Portuguese speech locally with four designed voices:
**Female · F07 · Husky**, **Male · M02 · Deep**, and the retained
**Female · F3** and **Male · M1**. The same backend serves ordinary voice replies
and the Portuguese destination of paired translation. It is independent of the
older desktop Piper bridge and does not need reference recordings to run.

The São Miguel option changes a supported subset of pronunciation. It is
**experimental**, with no claim of a complete or native-listener-qualified
Azorean accent. The base acoustic model describes Lisbon Portuguese. Its
53-symbol vocabulary has neither `[y]` nor `[ø]`, so characteristic rounded front
vowels cannot be implemented faithfully with these assets.

## Use it in the app

1. Open voice mode and its language/settings controls. Select **Portuguese
   (Portugal)** for replies or for one side of a translation pair.
2. Choose a voice and select **Download Portuguese voices**. F07/M02 share the
   new optional 41,293,058-byte pack (about 39.4 MiB); F3/M1 retain their original
   21,373,686-byte pack (about 20.4 MiB). Wait for **Voice pack installed and verified**
   for that selected voice. Installing one generation does not make the other ready.
3. Enable spoken output. An existing
   explicit text-only preference remains text-only until you change it.
4. For the regional pronunciation, choose **Azores → São Miguel** and select
   **Mainland**, **Light**, or **Expanded**. Other islands retain their selected
   regional text preference and use the base Portuguese speech pronunciation.
5. For paired translation, select the source side or use the existing language
   detection flow. The Portuguese destination uses its captured Portuguese
   voice/profile; the reverse destination retains its own compatible voice.

Speech synthesis is local after installation. A fully offline conversation also
requires an installed local AI model and supported local speech recognition.
Selecting these voices does not change the microphone's CPU/NPU preference or
turn a remote language-model conversation into an offline one.

## Pronunciation scope

Written replies retain normal Portuguese spelling. The local frontend expands
numbers, applies stress, lexical exceptions and contextual consonant rules,
then supplies phoneme IDs to the model. Regional rules modify this phoneme plan,
not the displayed text.

| Choice | Stored strength | Implemented behavior |
| --- | --- | --- |
| Mainland | `0` | Publisher's European Portuguese phoneme plan. |
| Light | `0.5` | Final rhotic deletion in the final-stressed words `comer` and `passear`. |
| Expanded | `1` | Final rhotic deletion for final-stressed words whose phoneme plan ends in a supported rhotic. |

Arbitrary restored strengths are normalized to `0..1` and use the same discrete
coverage bins in the frontend and UI: below `0.25`, `0.25..<0.75`, and `0.75..1`.
This is a rule-coverage choice, not continuous learned accent interpolation.
Rules only run for **Azores + São Miguel**; mainland, unspecified and other-island
profiles retain the base phoneme plan. Regional rules do not change the selected
speaker or model pitch. They do not implement a full island-specific cadence.

The expanded final-R experiment follows the Azorean oxytone description in
[Henriques (2021), printed page 527](https://www.revistaconfluencia.org.br/rc/article/download/507/299/2137).
That source does not establish that every São Miguel speaker uses the rule in
all contexts. No unsupported vowel is replaced by an approximate spelling and
presented as a measured native pronunciation.

## Model and frontend

### New F07 and M02 voices

F07 and M02 use the publisher's **tiny-voca PT-PT 2.1.1** release: the 2.1
ONNX weights, per-speaker learned waveform heads, and the 0.4.6 pronunciation
frontend. Both are designed Lisbon Portuguese voices. They are separately
selectable speakers, and do not replace a saved F3/M1 identity.

- Model revision: `faba20309ed835125782d9fd72f70de0c0da9a63`.
- Model file: `onnx/tiny-voca-pt-pt-2.1.onnx`, 41,277,639 bytes.
- ONNX SHA-256: `5e535a01cd7690cd7525e408257f6e304b9f0506705ba201f92c4331f584209a`.
- Frontend source: [`fd2e21827959961551d08c158453f70aca65ab57`](https://github.com/joseruimemory/tiny-voca-pt-pt/tree/fd2e21827959961551d08c158453f70aca65ab57), pronuncia-pt 0.4.6.
- Source spelling tables remain byte-for-byte pinned. Natura-derived spelling
  data uses MPL 1.1; the model, code and other tables retain their publisher's
  Apache 2.0 notices. Both notices are available in the app's licenses screen.
- The native adapter supplies the publisher's Gaussian oscillator-noise input
  and runs the embedded waveform heads. Playback speed remains owned by Sonic.
  The publisher browser's optional multi-pass question-rise and male-ending
  reinforcement are not applied; this implementation uses neutral model pitch.

The new frontend includes context-sensitive pronunciation of words such as
`molho`, `colher` and `sede`, and the publisher's updated spelling and vowel
tables. It retains the original displayed word ranges for captions, including
number expansions and Unicode accents. Saved F3/M1 replies continue through
their original frontend and model. The existing São Miguel experiment is
available for all four voices, with the same limited scope described above.

### Retained F3 and M1 voices

- Publisher: [tiny-voca-pt-pt](https://huggingface.co/joserui/tiny-voca-pt-pt).
- Model revision: `9d547821151d1f009eada6f49b5be73af77ae245`.
- ONNX SHA-256: `bf12f20419b6485d986063348c497ad99bc0bf3d64339c8429e3c078ed0abf88`.
- Full Kotlin port of `pronuncia-pt` 0.2.0 from
  [source revision `744e42406fd481fbe61f3b67bf8012a7d29cb57a`](https://github.com/joseruimemory/tiny-voca-pt-pt/tree/744e42406fd481fbe61f3b67bf8012a7d29cb57a),
  including 164 lexical exceptions and 514 measured open-vowel entries.
- Runtime: existing app ONNX Runtime 1.31.0, explicit CPU session, 1–4 threads.
- Output: 24 kHz mono float PCM and actual per-token duration frames.
- License: Apache 2.0; publisher LICENSE and NOTICE are retained in app assets
  and exposed by the existing licenses screen.

The publisher describes designed voices rather than speaker clones. The
user's videos and uploads were not used to condition or train this model. The
[model audit](../audits/portuguese-android-speech-model.json) records immutable
asset sizes, publisher identities, license sources and implementation bounds.

## Installation and inference lifecycle

`PortugueseSpeechModelStore` uses one existing verified-download store per model
generation. It checks all three pinned files before that generation's readiness, installs atomically, supports
explicit cancellation/removal, and holds a verified asset lease while a native
session is alive. Inspecting a missing pack or trying to speak does not silently
download it. Shared leases prevent removal of an active model; corruption or
same-length replacement invalidates readiness.

The factory checks memory before loading and currently requires at least
384 MiB of reported available memory when Android supplies that measurement.
This is a conservative admission threshold, not a measured peak-RSS claim.
Native resources retire before their file lease. A failed native retirement
retains ownership and blocks reuse instead of deleting live assets.

The exported model accepts up to 512 tokens. The app uses a smaller admission
limit of **128 tokens per inference**, splitting at complete word/punctuation
boundaries. Number expansions retain one original word span. Oversize indivisible
words fail explicitly; text is never truncated. Every native duration vector is
validated against the exact token count and returned sample count before audio
is emitted. Output is finite, non-silent, normalized as necessary, and bounded
by the existing stream limits.

The backend streams bounded phrase output into the existing ordered playback
queue. It does not claim an incremental text-input API. Cancellation reaches the
native in-flight operation and remains sticky until explicit reset. Stop, close,
failed initialization, warmup and retained-model reuse follow the existing
conversation lifecycle. The configured CPU thread count is part of model
residency; changing it opens a matching session.

## Captions, tempo and saved replies

Caption ranges map the original UTF-8 text through number expansion and phoneme
planning. Per-token durations returned by the speech model determine word spans;
the app validates every span against the returned PCM. These are **model-derived
durations**, not independently measured acoustic word boundaries. No recognition
pass is required during synthesis for this backend.

Synthesis always uses neutral model speed and pitch. The existing Sonic tempo
processor is the single playback-rate owner and remaps caption times together
with audio. Neither the frontend nor the model also multiplies the rate.

At request acceptance the app captures the exact Portuguese voice, explicit
output mode, region, island, strength and translation source where applicable.
These travel through the existing durable request/timeline JSON and are used
for replay after settings changes or restart. A legacy reply without captured
Portuguese speech metadata remains unknown/text-only; replay does not borrow
today's accent or a Brazilian voice. Missing packs or explicit text-only output
leave a readable answer and do not open an unrelated synthesis factory.

Performance and issue-report exports distinguish the Portuguese CPU backend from
MediaPipe, Pocket and Kokoro. They retain bounded numeric observations and closed
identities. Successful CPU audio generation is not an accelerator-kernel profile.
The reporting service negotiates the new Portuguese enum capability explicitly.

## Verification and remaining qualification

The [December 11 update](../repairs/portuguese-voices-caption-clock-2026-12-11.md)
records current dual-generation source-bound tests, full v2 pronunciation parity
and the caption clock repair. The following counts describe the retained
**November 28 baseline** and do not qualify later changed source by themselves:

- The native Java → JNI → ORT test generated **24 WAV files across both voices**
  and passed **179 assertions**, including cancellation, reset, reuse and active
  close. A separate native boundary fixture passed **30 Release-mode checks**.
- The actual Kotlin factory → verified installer → frontend → engine → JNI →
  Sonic path passed **14 scenarios with all checks passing**, including both voices,
  `0.75x`/`1x`/`1.5x` tempo, regional controls, Unicode/number spans, multiple model
  chunks, warmup, cancellation/reset and model-lease removal.
- **28 focused Kotlin unit tests** cover frontend, engine, factory and installation
  behavior. The frontend matches all **632 publisher golden vectors** and
  **13,582 publisher training sentences** for token IDs and stress.
- **305 app integration test executions** cover conversation ownership, the full
  backend ViewModel, playback routing, real Compose settings/presentation, durable
  queue/timeline metadata and exact main-screen metadata functions.
- **103 telemetry and benchmark-boundary tests**, **9 closed execution-diagnostic
  tests**, and **239 reporting contract/readiness/HTTP tests** preserve accurate
  backend identity and receiver compatibility.
- The existing required native smoke CI job now executes the production JNI with
  the immutable model, checks evidence completeness and retains audio/timings.

Source-bound evidence is retained in
[the native receipt](../audits/portuguese-native-speech-validation-2026-11-28.json),
[frontend receipt](../audits/portuguese-frontend-validation-2026-11-28.json), and
[app-adapter receipt](../audits/portuguese-app-adapter-validation-2026-11-28.json).
The [app-routing evidence](../repairs/evidence/azorean-android-speech-2026-11-28/app-routing/README.md)
records each tested scope, source identity and host boundary.
Portable host checks use explicit Android boundary ports and do not establish a
complete Android APK build, physical-device AudioTrack behavior, microphone
accuracy, phone memory/thermal performance, or native accent preference.

Local full Android compilation remains subject to the repository's unchanged
8,960 MiB verified-headroom gate. An insufficient/unknown host memory result is
not overridden. The full Android build and device qualification remain separate
release gates. The task record identifies the checks run for the published tree.

The vocoder samples noise, so repeated unchanged input can yield different WAV
hashes while preserving the same duration vector. Control tests compare exact
phoneme/stress plans and model durations; they do not incorrectly require
byte-identical audio.

See the [desktop Piper experiment](azorean-dialect-bridge.md) for its separate
paired-listening workflow, and [Portugal/Azores identity](../architecture/azorean-portuguese.md)
for language and recognition-routing contracts.

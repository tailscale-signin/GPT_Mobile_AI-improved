# Portuguese custom voice candidates on CPU

`scripts/pocket_portuguese_voice.py` is an executable, offline generation and
listening-review workflow for a **user-supplied recording with permission for
voice conditioning**. It uses Pocket TTS's Portuguese model and exports its
reusable upstream voice state plus review WAVs. It does not install a voice in
Android or change the Gateway speech route.

For the user's three supplied video references, begin with the
[reviewed local excerpt workflow](azorean-video-reference-workflow.md). It prepares
an explicitly selected original-audio interval, records its provenance, and passes
that provenance to `generate --reference-provenance`. It does not infer speaker
permission, a verified transcript or accent quality from a public video link.

The initial listening target is **São Miguel / Micaelense, including the user's
chosen diaspora references**. `pt-PT`, `PT-20` and the island are requested
regional metadata. They are not a measured property of the model's output.
Pocket's Portuguese language support and reference conditioning do not establish
Azorean pronunciation, naturalness or speaker similarity. A candidate remains
unqualified until real listeners evaluate it; this tool has no automatic
"qualified" or "passed" result.

## Verified upstream boundary

The implementation targets [Pocket TTS 4.0.1, commit
`a922b912dfa366975294afb568d815b305acde5d`](https://github.com/kyutai-labs/pocket-tts/tree/a922b912dfa366975294afb568d815b305acde5d).
Its [Portuguese configuration](https://github.com/kyutai-labs/pocket-tts/blob/a922b912dfa366975294afb568d815b305acde5d/pocket_tts/config/portuguese.yaml)
pins a six-layer Portuguese checkpoint and tokenizer. The verified Python wheel
is `pocket_tts-4.0.1-py3-none-any.whl`, SHA-256
`a6baf5fd9195399a632d7ef1cb75d4ee772b8d3534c85b90164b39c687a69961`.
The tool also checks the installed Portuguese configuration's SHA-256 before
using it.

The [upstream model API](https://github.com/kyutai-labs/pocket-tts/blob/a922b912dfa366975294afb568d815b305acde5d/pocket_tts/models/tts_model.py)
provides `TTSModel.load_model(config=...)`,
`get_state_for_audio_prompt(...)` and `generate_audio_stream(...,
copy_state=True, stop=...)`. The [voice-state exporter](https://github.com/kyutai-labs/pocket-tts/blob/a922b912dfa366975294afb568d815b305acde5d/pocket_tts/models/model_state.py)
provides `export_model_state(state, destination)`. The workflow exports and then
reloads this state before generating the review clips. Each sentence starts
from a copy of that same state.

Pocket normally permits a no-cloning checkpoint fallback when cloning weights
cannot be loaded. This workflow removes that path and rejects a zeroed reference
encoder. A missing, wrong or unavailable asset is an error. It selects CPU
explicitly, checks model and output tensor placement, and uses local paths with
Hugging Face offline mode. It never chooses an accelerator or a hosted model.

## 1. Prepare a separate CPU environment

The provided lock is for **CPython 3.12, Linux x86_64, glibc 2.28 or newer**.
It pins the complete resolved dependency set, including the CPU-only PyTorch
2.9.1 wheel. Official wheel URLs and publisher SHA-256 values are retained in
[`pocket-portuguese-voice-python.json`](../audits/pocket-portuguese-voice-python.json).
Resolution and publisher metadata were checked; installing the large Torch wheel
and executing the real checkpoint were not performed during this change.

```bash
python3.12 -m venv /path/to/private/pocket-pt-env
/path/to/private/pocket-pt-env/bin/python -m pip install \
  --require-hashes --only-binary=:all: \
  -r scripts/requirements-pocket-portuguese-voice.txt
```

The dependency installation and separately obtaining the authorized model assets
need network access. All four workflow commands below operate on local files.
Other operating systems need their own separately reviewed wheel lock; do not
remove hash verification or substitute a GPU package to satisfy this lock.

## 2. Obtain and pin the authorized local model

Use the [official gated model repository](https://huggingface.co/kyutai/pocket-tts)
with its terms accepted by the operator. The cloning checkpoint is distinct
from the ungated `pocket-tts-without-voice-cloning` checkpoint. The tokenizer is
public and can come from the latter repository.

| Asset | Official source | Pinned revision | Expected file |
| --- | --- | --- | --- |
| Cloning checkpoint | `kyutai/pocket-tts` | `3e82814a68665eec246ff649b14c71331f955c06` | `languages/portuguese/model.safetensors`, 219,029,196 bytes |
| Tokenizer | `kyutai/pocket-tts-without-voice-cloning` | `4e1e0a3e611c51c0b4ed8174fc10f32a54644303` | `languages/portuguese/tokenizer.json` |

The tokenizer SHA-256 is
`b33e269f7f042a763080d71ba087d74d2f6759674b238a723c028e436b1a25ab`.
The gated checkpoint's publisher digest was not independently available during
this implementation. Supply and retain the SHA-256 of the exact local file
obtained from the pinned official revision. The receipt labels this as an
**operator-supplied pin**, rather than claiming independent publisher digest
verification.

After obtaining those files locally, inspect the checkpoint digest:

```bash
sha256sum /path/to/private/upstream/model.safetensors
```

Stage a portable model folder using that digest:

```bash
/path/to/private/pocket-pt-env/bin/python scripts/pocket_portuguese_voice.py prepare-model \
  --weights /path/to/private/upstream/model.safetensors \
  --weights-sha256 YOUR_RECORDED_64_CHARACTER_SHA256 \
  --tokenizer /path/to/private/upstream/tokenizer.json \
  --output /path/to/private/pocket-portuguese-model
```

This copies the two assets, verifies their sizes/digests, creates a local-only
configuration, and writes `model.json`. It does not contact Hugging Face or
substitute another model. An existing output directory is never reused.

## 3. Supply the reference and review sentences

Use one consenting speaker's natural **spoken**, unsung Portuguese recording,
preferably with the intended island and diaspora characteristics. Prepare a
clean mono, 24 kHz, 16-bit PCM WAV lasting **2–30 seconds**. The tool rejects
stereo, other sample rates, digital silence and excessive duration; it does not
silently crop or resample the reference. Pocket itself can end its conditioning
input at a pause, as implemented by its reference encoder. Keep the original
recording and its permission documentation under the operator's control.

Create a consent receipt associated with the exact WAV's SHA-256:

```json
{
  "schemaVersion": 1,
  "consentId": "permission-001",
  "speakerId": "speaker-001",
  "referenceSha256": "REPLACE_WITH_THE_REFERENCE_WAV_SHA256",
  "allowVoiceCloning": true,
  "allowCandidateEvaluation": true,
  "allowVoiceStateExport": true
}
```

Those booleans record the operator's supplied permission; software cannot verify
the speaker's identity or the underlying agreement. Use pseudonymous IDs. The
exported candidate includes the receipt's digest and IDs, not the full consent
document or a retained copy of the reference recording. The voice state itself
still represents the speaker, so keep it private unless sharing is authorized.

Create a UTF-8 TSV with exactly `id` and `text` columns. IDs must contain only
lowercase ASCII letters, digits, `_` or `-`. Use 1–100 sentences, each no longer
than 500 characters. These illustrative sentences are a format example, not a
validated dialect test corpus:

```text
id	text
01	Bom dia. O café está pronto.
02	Amanhã vamos à Ribeira Quente.
03	Pode repetir a última pergunta, por favor?
```

Use real tab characters between columns. For a useful study, include ordinary
conversation, locally relevant names and vocabulary, questions, numbers and
longer sentences selected with native speakers. Keep the same exact texts across
the baseline and candidate. Do not infer quality from the model recognizing a
place name or from one successful sentence.

## 4. Generate and inspect a candidate

```bash
/path/to/private/pocket-pt-env/bin/python scripts/pocket_portuguese_voice.py generate \
  --model /path/to/private/pocket-portuguese-model \
  --reference /path/to/private/consented-reference.wav \
  --consent /path/to/private/consent.json \
  --corpus /path/to/private/sentences.tsv \
  --voice-id speaker-001-prototype-a \
  --island sao-miguel \
  --threads 2 --seed 20261128 --temperature 0.3 \
  --output /path/to/private/candidate-a
```

The default target is `sao-miguel`. Other explicitly selectable island IDs are
`santa-maria`, `terceira`, `graciosa`, `sao-jorge`, `pico`, `faial`, `flores` and
`corvo`. Selecting an island only changes the declared evaluation target; it
does not switch or retrain the Portuguese model.

A successful candidate contains:

- `voice.safetensors`: the exported upstream reference-conditioning state.
- One 24 kHz mono PCM16 WAV per corpus ID.
- `candidate.json`: model/checkpoint/tokenizer identities, code and runtime
  versions, reference and consent digests, exact requested text, voice and island
  metadata, per-clip seed/frame count/digest, and measured host generation time.

The writer preserves every emitted audio frame in order. It does not wait for
captions, append a pause, change speed or resample the output. Float samples are
converted to PCM16; values outside `[-1, 1]` are clipped and their count and
pre-conversion peak are reported. Review excessive clipping before using a
candidate. First-chunk time and real-time factor describe this CPU host run,
not Android latency or acoustic quality. The seed is recorded for repeatability
within a matching environment; bit-identical output across all CPUs and library
versions is not promised.

The default limit is 60 seconds of generated audio and a cooperative 300-second
CPU deadline per sentence. `--max-seconds` and `--timeout` can be set within the
documented CLI bounds. A timeout, invalid sample, changed source file or partial
failure discards the entire staged candidate. No partial clip is presented as a
complete success. A process killed by the operating system can leave a hidden
temporary sibling directory, but never a completed `candidate.json` at the
requested output path. No hard real-time cancellation claim is made for a hung
native operation.

## 5. Compare with a real baseline

Prepare baseline WAVs with the **same names and exact spoken texts** as the
candidate. They may be captured from an existing supported voice or a prior
authorized candidate. Both sets must be mono PCM16 at 24 kHz. Preserve the real
source's model/runtime receipt separately; the review tool records the supplied
baseline identity and hashes the actual audio, but cannot prove which model
spoke an arbitrary imported WAV.

Provide a baseline identity JSON with these five fields:

```json
{
  "engine": "ACTUAL_ENGINE_AND_RUNTIME_VERSION",
  "modelId": "ACTUAL_MODEL_ID",
  "modelRevision": "ACTUAL_IMMUTABLE_REVISION_OR_MODEL_DIGEST",
  "voiceId": "ACTUAL_VOICE_ID",
  "rights": "ACTUAL_PERMISSION_OR_LICENSE_REFERENCE"
}
```

```bash
python scripts/pocket_portuguese_voice.py prepare-review \
  --candidate /path/to/private/candidate-a \
  --baseline-wavs /path/to/private/baseline-wavs \
  --baseline-identity /path/to/private/baseline.json \
  --listeners 3 --output /path/to/private/listening-review
```

The tool randomizes and renames both arms for each listener, rebuilds WAV headers
to omit source metadata, and produces one `ratings.csv` and instructions file
per listener. Give each listener only their `listener-...` directory. Keep
`coordinator.json` with the organizer so the comparison remains blind. Nothing
is uploaded or sent automatically.

Listeners rate intelligibility and naturalness from 1–5. A listener familiar
with the target island can also rate island resemblance from 1–5; other
listeners enter `NA`. Familiarity is explicit and must remain consistent for
that listener. All four answer cells remain blank for an unreviewed clip.

```bash
python scripts/pocket_portuguese_voice.py score-review \
  /path/to/private/listening-review
```

Scoring checks the manifest, listener, text and audio identities, rejects mixed
or edited sheets and duplicate/missing rows, and reports completed/missing
judgments and descriptive averages separately for each arm. Averages include
only supplied judgments; island scores include only self-reported familiar
listeners. A small or incomplete study is not silently promoted to a qualified
accent. The existing English `voice_listening_trial.py` / `listening-v1` contract
is unchanged.

## The user's listening references

These are **source discoveries for a later human listening comparison**. The
implementation did not download, listen to, transcribe, train on, or encode
their audio:

- [Jorge Ferreira interview, Lusopress, 9 May 2024](https://lusopress.tv/2024/05/09/jorge-ferreira-o-sonho-americano-do-musico-acoriano/):
  the page describes a São Miguel–United States background.
- [Jorge Ferreira interview, Onda Livre, 8 November 2024](https://ondalivrefm.net/2024/11/08/entrevista-a-jorge-ferreira/):
  a spoken interview reference linked by the publisher.
- [Tony de Melo of Starlight, Camões TV](https://camoestv.com/sentir-pensar-e-agir/tony-de-melo/):
  the page describes Ribeira Quente, São Miguel, and a Canadian diaspora context.

The band reference is represented by its identified interview speaker, not by
assuming every member has one accent. Biography and membership identify useful
listening leads; they do not measure a person's current speech or establish a
universal Azorean accent. The two diaspora contexts can differ. These names are
not voice preset IDs and do not grant recording or cloning rights. Use a
separately supplied, appropriately permitted recording as the actual reference.

The subsequent user-selected YouTube sources and creator-caption research are
recorded separately in the [video reference guide](azorean-video-reference-workflow.md)
and [source catalogue](../audits/azorean-video-reference-sources.json). Their source
metadata and the third video's captions were inspected; their audio could not be
retrieved in that run. No full transcript or media payload is bundled.

## Android and Gateway handoff

The app's current [Pocket LiteRT bundle at its pinned
revision](https://huggingface.co/litert-community/pocket-tts/blob/00c866f2397788f514ab6bbcb931be22afc3b58f/README.md)
documents embedded conditioning and `voiceId`/`locale` selection. Its Portuguese
voice is `rafael` with `pt-BR`. `MediaPipeSpeechTask` passes those bundled IDs;
the current Android adapter exposes no WAV or upstream `.safetensors` voice
state import. The publisher mentions `litert-torch` conversion but supplies no
verified custom Portuguese voice packaging recipe in that pinned card.

Consequently, `voice.safetensors` is a usable **upstream Pocket export**, not a
`.litertlm` file or an Android-ready voice pack. Its state is tied to the exact
checkpoint and architecture that produced it. Relabeling a Brazilian voice as
Azorean, renaming the exported file, or placing it beside the existing bundle
does not establish compatibility.

The concrete next integration work, after choosing a candidate, is to obtain or
implement a matching Portuguese LiteRT conversion/bundling recipe that embeds
the correct state, then produce an immutable package with model/tokenizer/voice
identities and rights. Verify the actual resulting bundle with the app's pinned
MediaPipe runtime on CPU: enumerate the new voice, synthesize the same review
texts, compare pronunciation and output integrity, and exercise continuous
playback, cancellation and captions without adding audio waits. Only that
executed evidence can justify a supported app voice entry. The candidate
manifest deliberately says `androidImportCompatible: false`.

The installed Gateway speech contract is the existing timed English Kokoro
protocol. This file-generation tool does not register a service or overload that
contract with Portuguese text or custom voice tensors. A later Gateway speech
provider would require its own explicit protocol and compatibility work.

## Validation and evidence limit

Run the focused host regressions with:

```bash
python -m unittest scripts.tests.test_pocket_portuguese_voice -v
```

They exercise the real orchestration, WAV writer, staged files, hash binding,
consent checks, deadlines and review scoring with an injected model boundary.
Additional adapter checks bind the documented upstream API, CPU selection,
export/reload and zeroed-encoder rejection. Synthetic test PCM is labeled test
data and is never delivered as a speaker recording. No consented recording or
authorized cloning checkpoint was provided for this implementation run, so
actual generated speech, native-speaker scores and Android custom-voice
compatibility remain **not evaluated**.

## Tugão in Pocket Streaming Seven Languages on Android

Choose **Portuguese (Portugal)** for mainland speech. Choose **Portuguese · Azores**
and **São Miguel** to apply the experimental pronunciation profile. Both use the same
Tugão recording provided to the Open Home Foundation. Brazil retains Rafael.
The regional model downloads with the seven-language package. An existing installation
can add Tugão from the reply-language settings without downloading the base model again.

Tugão uses a Portuguese Pocket ONNX export with a matching reference encoder, a
24 kHz mono reference, and the CPU runtime already linked into the app. The model
files are pinned by revision, length and SHA-256 in `PocketPortugal.kt`. The
attribution and recording provenance are in `assets/licenses/pocket-portugal-NOTICE.txt`.
The reference is included in the app. Playback runs locally.

Pocket reads complete Portuguese words in both regional profiles. The Azores
profile expands regional abbreviations, and personal pronunciations take precedence.
The recording is mainland Portuguese. A native São Miguel speaker has yet to be qualified. For a host JNI smoke test, run `PocketPortugalSpeechHostIntegration` with the
downloaded Portuguese graph directory and bundled PCM reference as its two arguments.


### December 2026 streaming comparison

The Android Pocket renderer now decodes each block as soon as the next latent is available.
It follows Kyutai's six-frame minimum before accepting an end-of-speech signal. This also
avoids a frame-zero stop signal leaving the old renderer running to its maximum length.
Model weights and the installed Tugão reference stay compatible.

For comparison, the Sopro V2 Turbo F16 GGUF at `c12d0dc7c4a33b3cb6ea3d11ceb70bc60c7c6312`
ran in audio.cpp v0.9.7 CPU streaming mode with the same European Portuguese reference.
On five fixed sentences, independent Portuguese transcription recovered the Ponta Delgada
sentence and the beginning of the sentence about João. It misread “autocarro” and “São Miguel”.
Switching the existing Pocket flow and decoder to FP32, or switching the language model to
FP32 as well, did not reliably recover omitted words. These host comparisons do not establish
native-speaker preference, Android output quality, or São Miguel accent fidelity.

- [Pocket upstream generation](https://github.com/kyutai-labs/pocket-tts/blob/main/pocket_tts/models/tts_model.py)
- [Sopro V2 Turbo](https://huggingface.co/samuel-vitorino/sopro-v2-turbo)
- [Sopro Android conversion](https://huggingface.co/litert-community/sopro-v2-turbo)
- [Kokoro European Portuguese with the Lisbon TugaPhone frontend](https://huggingface.co/logus2k/kokoro_tts_eu_pt)

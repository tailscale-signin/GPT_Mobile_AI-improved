# Develop a Portuguese voice from the supplied accent references

The six user-selected videos are registered in the current
[`azorean-video-reference-sources.json`](../audits/azorean-video-reference-sources.json).
They have a local excerpt-preparation path into the existing
[CPU Pocket candidate workflow](pocket-portuguese-custom-voice.md).
The later [experimental dialect bridge](azorean-dialect-bridge.md) uses the
same sources as research references for controlled pronunciation experiments.

## Initial three-source inspection checkpoint

| Source | Recorded duration | Development use |
| --- | --- | --- |
| [Açoriano legendado — Guilherme Freire](https://www.youtube.com/watch?v=u7efyRaaTUU) | 1:00 | The uploader identifies Rabo de Peixe. Keep the uploader separate from the interview speaker; check the original audio and speaker turns. |
| [Azores Conversation — SavioVideo](https://www.youtube.com/watch?v=IeVHjELjR9s) | 4:46 | A conversational reference. Its title and description do not establish the speaker's island or identity. |
| [Sotaque e expressões dos AÇORES - São Miguel — Portuguese With Leo](https://www.youtube.com/watch?v=6IqeBcjK_fk) | 18:11 | The creator's Portuguese captions provide useful listening topics and distinguish the guest from the host. |

Official YouTube metadata was retrieved for all three sources. The third video's
creator-provided `pt-PT` captions were also read. Its 2:27 accent chapter and
the discussion around 3:16–4:43 identify questions to investigate: vowel changes
in different stress positions, nasal endings and infinitive-final R. Guest
corrections to the host's explanations should remain visible in the review.
These are caption-derived listening topics, not measured pronunciation rules.
The catalogue records the caption digest without distributing the full transcript.

At that initial checkpoint, original audio was **not retrieved or listened to**.
The ordinary media request returned HTTP 403. No selected speech interval,
phonetic measurement, trained model or generated Azorean voice was established
by that inspection. Later analysis of separately supplied media is a separate
observation; private recordings and transcripts are not included in this guide.
Chapter timestamps above are research leads with multiple speakers, not approved
conditioning excerpts.

The first video's retrieved player exposed an automatic English dub as the
default audio. Its platform locale label also did not agree with the uploader's
regional description. Review the original track explicitly; a platform label
does not determine the speaker's Portuguese variety.

The expanded catalogue also includes the Rabo de Peixe fisherman video,
Victor Rui Dores's explanation and demonstrations, and the Ribeira Quente
report. The [bridge guide](azorean-dialect-bridge.md#reference-scope) records their
separate roles. Use the current catalogue when preparing a new reference;
an incomplete older catalogue is rejected rather than silently supplemented.
Previously prepared references retain their recorded catalogue identity.

## 1. Prepare a listening review

Obtain a local copy of the original recording that you can use for this purpose.
The importer accepts local audio/video files and runs offline. It requires
Python 3.11 or newer and an installed FFmpeg/ffprobe pair on `PATH`; it does not
require Torch, a GPU, Pocket model weights or an Android device.

Create a review template for exactly that local file:

```bash
python scripts/azorean_voice_reference.py review-template \
  --input /path/to/original-recording.mp4 \
  --source-video-id 6IqeBcjK_fk \
  --output /path/to/private/review.json
```

The template supplies the file's SHA-256. It deliberately leaves offsets and
audio selection blank, and listening declarations false. After listening, fill:

- `startSeconds` and `endSeconds`: one continuous **2–30 second** interval of
  ordinary unsung speech, beginning and ending cleanly. Use the local media
  presentation clock relative to its container start. The importer records the
  audio/container origins and rounds to the nearest 24 kHz frame; it does not
  assume that a delayed audio track begins when the video does.
- `audioStream` and `channel`: explicit zero-based audio-stream and channel
  indices. The selected channel is kept alone, rather than mixed with another.
- `speakerId` and `reviewerId`: pseudonymous identifiers for one speaker and the
  person who reviewed the excerpt.
- `originalAudio`, `speechOnly`, `singleSpeaker` and `noMusic`: true only after
  confirming each property for that exact interval and track.
- `targetIsland`: the requested evaluation target, normally `sao-miguel`.
  Selecting it does not establish where the speaker is from.
- `transcript`: leave null unless a person has checked the words against the
  audio. A supplied transcript uses `{ "text": "...", "verification":
  "human-checked", "verifierId": "listener-001" }` with ordinary orthography.

The two people in the Leo episode must have separate references. Do not combine
their turns into one voice, infer a clean segment from a chapter marker, or
copy automatic/displayed captions into a verified transcript. Software records
the reviewer's declarations; it cannot verify their listening or identity.

## 2. Produce the exact reference WAV

```bash
python scripts/azorean_voice_reference.py prepare-reference \
  --input /path/to/original-recording.mp4 \
  --review /path/to/private/review.json \
  --output /path/to/private/reference-a

python scripts/azorean_voice_reference.py check /path/to/private/reference-a
```

The importer selects the declared stream and channel, resamples to 24 kHz,
trims the selected frame window and writes mono PCM16. It does not apply noise
removal, pitch changes, speed changes, normalization or speaker separation.
Source, review and catalogue identities are checked across processing. Invalid,
silent, incomplete or out-of-range audio fails without publishing a completed
reference directory. An existing destination is never overwritten.

The output contains:

| File | Purpose |
| --- | --- |
| `reference.wav` | The exact reviewed excerpt in Pocket's required format. |
| `reference.json` | Source URL, original-file digest, selected interval/stream/channel, resulting frame count, review declaration, converter identity and requested regional target. |
| `consent.template.json` | A digest-bound permission template whose three permission booleans start **false**. |

The receipt records the operator's association between a local file and a video.
It does not independently prove that the file came from that URL. It retains
no absolute source path or copy of the complete original recording. The prepared
WAV itself still contains the speaker's voice and should be handled accordingly.

## 3. Generate a separately permitted candidate

Reference preparation is useful for accent research independently of voice
conditioning. Generating a speaker-conditioned candidate requires the existing
project's affirmative permission receipt for that exact WAV and a locally
available Portuguese cloning checkpoint. The template is not a grant of
permission. Populate a separate `consent.json` only from permission actually
held for conditioning, candidate evaluation and voice-state export.

After the [existing pinned CPU environment and model preparation](pocket-portuguese-custom-voice.md)
are complete, run:

```bash
python scripts/pocket_portuguese_voice.py generate \
  --model /path/to/private/pocket-portuguese-model \
  --reference /path/to/private/reference-a/reference.wav \
  --reference-provenance /path/to/private/reference-a/reference.json \
  --consent /path/to/private/consent.json \
  --corpus docs/benchmarks/azorean-voice-starter-sentences.tsv \
  --voice-id speaker-001-prototype-a \
  --island sao-miguel \
  --output /path/to/private/candidate-a
```

The optional `--reference-provenance` binds the candidate to the original source,
reviewed interval, audio digest, speaker and island target. Mismatches are rejected
before loading a model; input changes during generation discard the staged
candidate. The candidate retains a compact summary without copying the full
review or transcript. Existing manually prepared references remain supported.

The 24 [starter sentences](../benchmarks/azorean-voice-starter-sentences.tsv) are
original illustrative prompts, not quotations, a transcription of these videos,
or a validated dialect corpus. They cover conversation, questions, stress
contexts, nasal endings, infinitives, place names, numbers and a longer utterance.
Use the same exact text for a baseline and a candidate. Ask native listeners to
revise the coverage; do not change caption spelling to imitate an accent.

The existing blinded `prepare-review` and `score-review` commands remain the next
step. They measure supplied listener judgments. Neither source captions, a
successful export nor an island label qualifies accent authenticity.

## Integration boundary and verification

This change prepares references and connects their provenance to upstream Pocket
generation. Its export is still not an Android LiteRT voice pack. No new phone
voice preset, microphone route or CPU/NPU selection is introduced by this work.
Android bundling, actual candidate synthesis and native-listener assessment remain
separate development work.

Run the focused regressions with:

```bash
python -m unittest scripts.tests.test_azorean_voice_reference \
  scripts.tests.test_pocket_portuguese_voice \
  scripts.tests.test_azorean_asr_evaluation -v
```

Reference tests run actual FFmpeg on explicitly synthetic PCM fixtures and
exercise selection, resampling, truncation, invalid media, input changes,
permission templates and cleanup. Candidate tests exercise the production
orchestration with an injected model boundary. They do not establish audible
quality or execute the real Portuguese checkpoint. Environments without FFmpeg
report the affected real-conversion tests as skipped.

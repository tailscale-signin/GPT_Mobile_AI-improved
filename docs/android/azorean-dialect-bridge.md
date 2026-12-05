# Experimental São Miguel pronunciation bridge

This workflow makes controlled pronunciation experiments audible using a
published European Portuguese Piper voice on CPU. It keeps ordinary Portuguese
text intact, changes only explicitly selected phoneme sequences, generates
matched baseline and candidate WAV files, and prepares a blinded listening
comparison. The requested São Miguel target remains **experimental**.

The base model supplies the speaker. The reference videos guide research and
listening questions; the bridge does not encode their speakers or use their
recordings for synthesis. No model training is performed. A successful render
establishes that the selected phonemes ran through the recorded model, not that
the result has an authentic or natural Azorean accent.

For speech inside the Android app, see [Portuguese and experimental São Miguel
speech](portuguese-android-speech.md). That implementation uses the separate
two-voice tiny-voca model and a complete local frontend; the Piper artifacts in
this document remain controlled desktop experiments.

## Reference scope

The [public source catalogue](../audits/azorean-video-reference-sources.json)
contains six independently identified sources. A source's subject, uploader,
speaker, island, locality and speech style are different observations.

| Source | Appropriate use | Evidence limit |
| --- | --- | --- |
| [Açoriano legendado](https://www.youtube.com/watch?v=u7efyRaaTUU) | Source-described Rabo de Peixe speech and subtitle-assisted transcript review. | Uploader and interview speaker are separate. Displayed subtitles require checking against original speech. |
| [Azores Conversation](https://www.youtube.com/watch?v=IeVHjELjR9s) | Conversational comparison. | Island and speaker origins remain unresolved. A possible São Jorge comparison lead is unconfirmed and must not become a São Miguel label. |
| [São Miguel accent and expressions — Portuguese With Leo](https://www.youtube.com/watch?v=6IqeBcjK_fk) | Contextual vocabulary and pronunciation-review questions. | Keep host and guest separate. Creator captions are textual evidence, not phonetic measurements. |
| [Rabo de Peixe fisherman](https://www.youtube.com/watch?v=hNpAJm2lhWA) | Recognition comparison and manual transcript review. | The title describes a locality; it does not authenticate the speaker's origin. Failed recognition does not establish human unintelligibility. |
| [Victor Rui Dores — Pronúncias dos Açores](https://www.youtube.com/watch?v=7BTcK35UI38) | Explanation and performed comparisons between island varieties. | Label demonstrations as demonstrations. One demonstrator is not an independently sampled population of native speakers for nine islands. |
| [Ribeira Quente report](https://www.youtube.com/watch?v=LqAg6ZNUzIM) | Selecting separately labelled narration, interviews and other speech styles. | Uploader AZORES credits RTP Açores. The programme's subject does not establish every speaker's locality or accent. |

The catalogue's historical audio-access fields describe public metadata
retrieval. They do not report later private-upload analysis. Recordings,
private transcripts, uploaded-file identities and listener judgments are not
committed with these source descriptions.

In the Leo episode, creator captions around **3:16–4:43** qualify descriptions
of vowels by stress and include a correction of the host's nasal-vowel
characterization at approximately **3:59–4:07**. Keep those corrections when
designing tests. Chapter boundaries and caption times are research leads;
they are not verified single-speaker segments or exact acoustic boundaries.

## How the bridge works

1. Read original `id`/`text` sentences and a versioned regional profile.
2. Produce the baseline phonemes with the same pt-PT frontend used by the
   selected Piper voice.
3. Match only the profile's declared lexical and phoneme contexts. Record
   applicable changes without rewriting the display text.
4. Validate the resulting phonemes against the actual model configuration and
   retained publisher coverage evidence.
5. Synthesize both arms with the same immutable model and speaker on CPU.
6. Bind the text, profile, model, runtime settings and resulting audio identities
   in a comparison manifest.
7. Randomize the paired audio for independent human listening.

The compiler is [`azorean_pronunciation_profile.py`](../../scripts/azorean_pronunciation_profile.py).
Its `load_profile` and `plan_sentence` APIs keep profile validation and contextual
planning independent of the synthesis adapter. Unmatched words retain the
baseline pronunciation. Source references identify the reason to investigate a
rule; they do not establish that the rule is correct for every speaker.

The targeted word's tokens must also match its independent backend
pronunciation exactly. If surrounding words change those tokens, the compiler
requires an explicit alignment review. The front-vowel probe uses **“Visitei as
Furnas, provei uma uva.”** as a controlled punctuation context. Replacing the
comma with a following “e” changes the backend's word-final tokens for “Furnas”
and fails that alignment check. The implementation does not claim to handle
arbitrary surrounding contexts or to infer a local pronunciation from that
backend behavior.

### Two explicit experiment profiles

[`azorean-sao-miguel-experimental.json`](../voice/azorean-sao-miguel-experimental.json)
starts with a limited final-R experiment in declared contexts. It is a small
pronunciation comparison, not a complete São Miguel accent model. Judge each
rendered example for intelligibility, naturalness and the intended regional
resemblance before extending its coverage.

[`azorean-sao-miguel-front-vowels-research.json`](../voice/azorean-sao-miguel-front-vowels-research.json)
keeps front-vowel research separate. The pinned model has a token ID for `y`,
but the publisher's phoneme-count record reports **zero training occurrences**
for that phoneme. A token ID is therefore insufficient evidence to admit the
experiment on this voice. All selected sentences are checked before rendering;
if an affected sentence introduces this unsupported phoneme, the entire trial
is rejected without publishing a partial comparison. A profile that matches no
front-vowel words cannot establish front-vowel coverage. The sound is not
silently replaced with another phoneme or disguised through text spelling.

The neutral experiment controls begin at `lengthScale: 1.0` and
`sentenceSilenceSeconds: 0.2`. These values are not measured Azorean cadence.
Keep baseline and candidate controls visible in the manifest when testing any
later prosody change.

## 1. Prepare an isolated CPU runtime

The dependency lock targets **CPython 3.12, Linux x86_64 and glibc 2.28 or newer**.
It includes `piper-tts` 1.8.0 and CPU ONNX Runtime. Other operating systems need
a separately reviewed lock; this environment receipt does not qualify a Windows
installation or Android runtime.

```bash
python3.12 -m venv /path/to/private/azorean-bridge-env
/path/to/private/azorean-bridge-env/bin/python -m pip install \
  --require-hashes --only-binary=:all: \
  -r scripts/requirements-azorean-dialect-bridge.txt

/path/to/private/azorean-bridge-env/bin/python scripts/azorean_dialect_bridge.py prepare \
  --runtime-dir /path/to/private/azorean-bridge-runtime
```

Preparation obtains the public pinned **pt_PT-tugão-medium** model and its
associated configuration and model card. The pinned revision is
`7d1912925c997866f80a3948d2122926c87a6058`. Exact publisher identities and the
dependency receipt are in
[`azorean-dialect-bridge-runtime.json`](../audits/azorean-dialect-bridge-runtime.json).
Retain the model card and its terms with the assets. Dependency installation and
model preparation need network access; subsequent generation uses the local
verified runtime.

## 2. Generate a matched comparison

Begin with the [six bridge sentences](../benchmarks/azorean-bridge-sentences.tsv),
which include the selected infinitives, unchanged controls, a word-boundary
check and a front-vowel research example. The [original starter
sentences](../benchmarks/azorean-voice-starter-sentences.tsv) offer wider contextual
coverage. You can also supply a UTF-8 TSV with exactly `id` and `text` columns.
These are illustrative prompts, not transcriptions of the reference videos or a
validated dialect corpus. Keep text identical across both arms and preserve
ordinary Portuguese spelling.

```bash
/path/to/private/azorean-bridge-env/bin/python scripts/azorean_dialect_bridge.py generate \
  --runtime-dir /path/to/private/azorean-bridge-runtime \
  --profile docs/voice/azorean-sao-miguel-experimental.json \
  --sentences docs/benchmarks/azorean-bridge-sentences.tsv \
  --acknowledge-experimental \
  --output /path/to/private/sao-miguel-comparison
```

The acknowledgement records selection of an experimental route. It does not
qualify the accent or approve a speaker-conditioned voice. This bridge takes no
reference recording as input.

The runtime selects the CPU provider explicitly. Both arms retain the same base
model/speaker and output-gain setting; stochastic noise controls are set to zero
and the ONNX Runtime seed is recorded before model loading. The first baseline
is repeated and must match exactly; an unchanged control must also produce
identical audio across arms. Failure stops publication. Successful equality is
recorded as a local repeatability observation, not a guarantee across platforms
or library versions.

A completed comparison contains:

| Artifact | Meaning |
| --- | --- |
| `manifest.json` | Model/runtime/profile/text/audio identities, experiment settings and unqualified status. |
| `profile.json` | The exact profile supplied for this comparison. |
| `corpus.tsv` | The exact input corpus; `selectedSentenceIds` in the manifest identifies the rendered subset. |
| `runtime-audit.json` | The retained publisher/model/dependency audit for the run. |
| `audio/<id>.baseline.wav` | The selected pt-PT model with baseline pronunciation. |
| `audio/<id>.candidate.wav` | The same model with the admitted contextual profile. |

Preserve the whole comparison folder. Use a new output directory for a new
profile or sentence set rather than relabelling an existing run. Changes to
source evidence, model coverage or a profile need a new generated comparison;
historical listener judgments do not automatically qualify the changed output.

## 3. Prepare and score a blinded listening comparison

```bash
python scripts/azorean_bridge_evaluation.py prepare \
  --comparison /path/to/private/sao-miguel-comparison \
  --listeners 3 \
  --output /path/to/private/sao-miguel-listening

python scripts/azorean_bridge_evaluation.py score \
  /path/to/private/sao-miguel-listening
```

Preparation accepts 1–100 matching sentence pairs and 1–20 listeners. Each pair
must contain mono PCM16 files at the same sample rate, with the declared text
and complete matching file identities. The evaluator accepts rates from
8–96 kHz and clips up to 120 seconds; these bounds are not a synthesis-quality
target.

Each `listener-<id>` directory contains a manifest, instructions, paired renamed
WAVs and `ratings.csv`. Give each listener only that directory. Keep
`coordinator.json` private to the organizer because it records the hidden arm
assignments. Rebuilding the WAV headers omits source metadata, and the listener
manifest does not expose model/profile or baseline/candidate labels.

Listeners enter:

- **Intelligibility** and **naturalness**, 1–5 for each arm.
- **Target-accent resemblance**, 1–5 only when familiar with the target island;
  otherwise `NA`. Familiarity is explicit and consistent for each listener.
- **Voice-identity preservation**, a paired 1–5 judgment or `NA` when they cannot
  assess it. This is a listener judgment, not an automatic identity score.

Blank, partial or invalid responses cannot become successful evaluations or
contribute invented scores. Scoring reports completion and missing coverage
alongside descriptive values. Missing requested dimensions keep the review
incomplete. Even a fully completed review retains **not established;
descriptive human ratings only** as its qualification status.

## Separate recording and app integration work

Use the [reference-preparation workflow](azorean-video-reference-workflow.md)
when a reviewed local excerpt is needed for research or the separately permitted
Pocket workflow. It now accepts all six source IDs. Source/video associations,
speaker declarations and permission receipts remain distinct; extending the
catalogue does not grant training or voice-conditioning rights.

The paired Piper WAVs are desktop experiment artifacts. They are not Android
LiteRT packs, a new app voice entry, or an implementation of the app's timed
streaming-speech protocol. The existing Android pt-PT/pt-BR distinction,
text-only behavior for unavailable voices and CPU/NPU admission remain unchanged.

An app integration requires its own supported model/runtime adapter, packaging,
voice identity, download integrity, continuous playback, cancellation and
caption-timeline verification. Native listeners and physical devices must then
evaluate the resulting app output. File generation alone does not establish
naturalness, artist similarity, accent authenticity, speaker preservation or
handset performance.

## Verification

The [recorded CPU execution](../audits/azorean-dialect-bridge-validation-2026-11-28.json)
produced six baseline/candidate pairs: three examples changed and three controls
remained byte-identical. The repeated first baseline also matched exactly. The
separate front-vowel run was rejected before publishing output because `y` had
no reported training occurrences. A three-listener review was prepared with
18 expected pair judgments; none have been supplied, so every score remains
unset. This receipt establishes execution and artifact consistency, not a
qualified São Miguel accent.

Run the focused source, compiler, runtime and evaluator regressions, followed by
the repository's canonical host validation:

```bash
python -m unittest scripts.tests.test_azorean_voice_reference \
  scripts.tests.test_azorean_pronunciation_profile \
  scripts.tests.test_azorean_dialect_bridge \
  scripts.tests.test_azorean_bridge_evaluation -v
bash scripts/validate-local.sh fast
```

Test PCM and injected model boundaries remain synthetic fixtures. Actual Piper
execution must be recorded separately with the generated comparison's identities.
Neither kind of execution replaces acoustic or native-listener qualification.

# Supplied Azorean Portuguese ASR evaluation

`scripts/azorean_asr_evaluation.py` validates a local recording manifest and
scores supplied terminal recognition results. It does not run a recognizer,
download recordings, identify speakers, or grant acoustic/hardware qualification.
No Azorean recordings or measured model results ship with this tool.

The initial target is São Miguel/Micaelense, including separately declared
diaspora speakers. All nine islands remain separate cohorts: `sao-miguel`,
`santa-maria`, `terceira`, `graciosa`, `sao-jorge`, `pico`, `faial`, `flores`,
and `corvo`. Use `unspecified` when the supplied recording has no confirmed
island label. Speaker context is `local`, `diaspora`, or `unspecified`.
Record voluntarily supplied labels; do not infer pronunciation from a biography,
birthplace, artist name, or an external identity search. Accent references are
not evaluation recordings or listening observations.

## Prepare permission and reference records

Use recordings whose applicable permission covers this ASR evaluation and the
reference transcripts. Store a permission/consent/license record locally and
record its exact SHA-256. The tool checks that file and the explicit
`allowAsrEvaluation` declaration, not the legal sufficiency or authenticity of
the grant. Evaluation permission does not imply training, redistribution,
commercial-use, or voice-cloning permission.

Use pseudonymous speaker/reviewer IDs. Have a reviewer verify the ordinary
Portuguese orthographic transcript against the audio, retaining regional words
and actual disfluencies. Unchecked model output is not a reference. Keep private
audio, transcripts, permissions, and execution logs outside the repository.

Audio must be mono, uncompressed PCM16 WAV at 16 kHz, greater than zero and at
most 300 seconds per clip. Convert deliberately before hashing and preserve the
original separately. Truncated and all-zero samples are rejected; that check
does not establish that an otherwise valid recording is human speech.

## Corpus manifest, version 1

Paths are relative to the manifest directory. Symlinks, absolute paths, path
traversal, duplicate audio/clip IDs, and speaker overlap between `train`,
`development`, and `evaluation` splits are rejected. Split checks cover the
declared corpus only, not an external model's unknown training history. At least
one evaluation clip is required; only that split is scored.

The following is a schema example, **not a runnable corpus**. Replace every
placeholder with supplied files, real declarations, and exact lowercase hashes.

```json
{
  "schemaVersion": 1,
  "corpusId": "micaelense-pilot-v1",
  "languageTag": "pt-PT",
  "subdivision": "PT-20",
  "targetIsland": "sao-miguel",
  "permissions": [
    {
      "id": "permission-001",
      "document": "permissions/permission-001.pdf",
      "sha256": "REPLACE_WITH_EXACT_SHA256",
      "allowAsrEvaluation": true
    }
  ],
  "clips": [
    {
      "id": "clip-001",
      "audio": "audio/clip-001.wav",
      "audioSha256": "REPLACE_WITH_EXACT_SHA256",
      "transcript": "transcripts/clip-001.txt",
      "transcriptSha256": "REPLACE_WITH_EXACT_SHA256",
      "speakerId": "speaker-001",
      "island": "sao-miguel",
      "speakerContext": "diaspora",
      "split": "evaluation",
      "recordingOrigin": "human-recording",
      "transcriptOrigin": "human-verified",
      "reviewerId": "reviewer-001",
      "permissionId": "permission-001"
    }
  ]
}
```

All clips for one speaker retain the same split, island, context and permission
record. Use identifiers of up to 80 letters, digits, dots, hyphens or underscores;
the first character must be a letter or digit. The validator accepts at most
10,000 clips, 8 MiB JSON, 2 MiB per permission/evidence document, and 16,384 Unicode
characters per reference or hypothesis. Duplicate JSON fields are invalid.

```bash
python3 scripts/azorean_asr_evaluation.py validate \
  --manifest /private/pilot/corpus.json \
  --output /private/pilot/input-report.json
```

The report includes exact manifest identity, actual recording/speaker/split
counts and unrepresented islands. Validating the manifest performs no recognition
and does not verify the declared island, human origin or reviewer identity.

## Identity-bound results

Make one results file per actual run and processor. Keep the model's engine
locale `pt-PT`; a `pt-BR` result cannot substitute for it. Select either `CPU` or
`NPU`. A missing or failed selected NPU route is recorded as failed/unexecuted;
it cannot become a CPU result under the same run.

`modelSha256` and `runtimeSha256` identify the exact model/runtime artifacts or
their immutable aggregate manifests, as recorded by the supplying runner.
`sourceRevision` is a full 40- or 64-character Git object identity. Retain a
nonempty execution evidence file with those identities and the original run
observations. The scorer verifies its hash and record bindings; it does not
interpret arbitrary logs as proof of actual provider execution. Physical NPU
claims still need the application's observed-provider evidence. Model/runtime
hashes remain the runner's declarations; this tool does not load those binaries
or authenticate the runner.

```json
{
  "schemaVersion": 1,
  "corpusId": "micaelense-pilot-v1",
  "manifestSha256": "EXACT_SHA256_OF_CORPUS_JSON_BYTES",
  "run": {
    "id": "run-001",
    "languageTag": "pt-PT",
    "processor": "NPU",
    "modelId": "selected-model",
    "modelSha256": "EXACT_MODEL_OR_MODEL_MANIFEST_SHA256",
    "runtimeId": "selected-runtime",
    "runtimeSha256": "EXACT_RUNTIME_OR_RUNTIME_MANIFEST_SHA256",
    "sourceRevision": "FULL_GIT_OBJECT_ID",
    "deviceId": "device-001",
    "evidence": "evidence/run-001.json",
    "evidenceSha256": "EXACT_EXECUTION_EVIDENCE_SHA256"
  },
  "observations": [
    {
      "clipId": "clip-001",
      "runId": "run-001",
      "audioSha256": "SAME_AUDIO_SHA256_AS_CORPUS",
      "transcriptSha256": "SAME_TRANSCRIPT_SHA256_AS_CORPUS",
      "languageTag": "pt-PT",
      "processor": "NPU",
      "modelSha256": "SAME_MODEL_SHA256_AS_RUN",
      "runtimeSha256": "SAME_RUNTIME_SHA256_AS_RUN",
      "evidenceSha256": "SAME_EXECUTION_EVIDENCE_SHA256_AS_RUN",
      "status": "completed",
      "isFinal": true,
      "text": "REPLACE_WITH_ACTUAL_TERMINAL_RECOGNITION_TEXT"
    }
  ]
}
```

For `failed`, `cancelled`, or `skipped`, replace `isFinal` and `text` with a
bounded identifier `failureCode`. Keep the exact input/run bindings. `processor`
is the selected processor or `NOT_EXECUTED` when no processor executed. Omit an
unobserved clip; it becomes `missing`. Duplicate, unknown, training-split, stale
run, mismatched artifact, changed-locale and nonterminal observations are rejected.

```bash
python3 scripts/azorean_asr_evaluation.py score \
  --manifest /private/pilot/corpus.json \
  --results /private/pilot/results.json \
  --output /private/pilot/score.json
```

## Interpret the report

WER is total unit-cost word insertions/deletions/substitutions divided by total
reference words **for completed observations**. CER uses the same edit distance
over their normalized characters. Normalization applies NFC and case folding,
preserves accents, normalizes internal apostrophes, and ignores other punctuation.
Hyphens separate words; CER removes the spaces between words. No accent stripping,
number expansion or dialect-word substitution is applied. Rates are fractions,
can exceed 1 through insertions, and are reference-weighted rather than a mean
of clip percentages. The report names this normalization version.

Overall, per-island and per-context summaries include all five status counts,
clip coverage, reference-word coverage, supplied/scored speaker counts and the
scored denominators. Missing or
failed clips never acquire invented transcripts/errors. With no completed clips,
error counts and rates are `null`. A completed, explicitly terminal empty
transcript counts as deletions. A low WER with low coverage is a partial result;
there is no pass threshold or automatic qualification flag. Unrepresented islands
remain explicit, and the target label cannot supply missing measurements.

Reports retain input/result/evidence/model/runtime hashes but omit transcript
text, permission contents and execution-log contents. Review pseudonymous IDs
before sharing. An explicit output is written atomically and cannot overwrite an
input/evidence path. Exit 0 means the supplied files were valid and a report was
produced, including partial runs; exit 2 means rejection. A rejected call does not
replace an existing report, so check exit status and the report's exact identities.

Host regressions use temporary fabricated format controls and invented test
declarations. They test parsing, ownership and arithmetic; they provide no human
recordings, ASR execution, accent accuracy, live microphone, timing, or hardware
measurements.

```bash
python3 -m unittest discover -s scripts/tests -p test_azorean_asr_evaluation.py -v
```

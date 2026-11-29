#!/usr/bin/env python3
"""Validate supplied Azorean recordings and score identity-bound Portuguese ASR results."""

import argparse
from collections import Counter, defaultdict
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import sys
import tempfile
import unicodedata
import wave


SCHEMA_VERSION = 1
LANGUAGE = "pt-PT"
SUBDIVISION = "PT-20"
ISLANDS = frozenset(("sao-miguel", "santa-maria", "terceira", "graciosa", "sao-jorge",
                     "pico", "faial", "flores", "corvo", "unspecified"))
CONTEXTS = frozenset(("local", "diaspora", "unspecified"))
SPLITS = frozenset(("train", "development", "evaluation"))
PROCESSORS = frozenset(("CPU", "NPU"))
STATUSES = ("completed", "failed", "cancelled", "skipped", "missing")
MAX_JSON_BYTES = 8 * 1024 * 1024
MAX_DOCUMENT_BYTES = 2 * 1024 * 1024
MAX_CLIPS = 10_000
MAX_TEXT_CHARACTERS = 16_384
SAMPLE_RATE = 16_000
MAX_AUDIO_FRAMES = SAMPLE_RATE * 300
MAX_AUDIO_BYTES = MAX_AUDIO_FRAMES * 2 + 65_536
IDENTIFIER = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,79}\Z")
DIGEST = re.compile(r"[0-9a-f]{64}\Z")
REVISION = re.compile(r"(?:[0-9a-f]{40}|[0-9a-f]{64})\Z")
NORMALIZATION = "NFC_CASEFOLD_UNICODE_WORDS_INTERNAL_APOSTROPHES_CER_WITHOUT_SPACES_V1"


def _require(condition, message):
    if not condition:
        raise ValueError(message)


def _object(value, fields, name):
    _require(isinstance(value, dict) and set(value) == set(fields), name + " fields differ from schema")


def _identifier(value, name):
    _require(isinstance(value, str) and IDENTIFIER.fullmatch(value) is not None, "Invalid " + name)


def _digest(value, name):
    _require(isinstance(value, str) and DIGEST.fullmatch(value) is not None, "Invalid " + name)


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        _require(key not in result, "Duplicate JSON field")
        result[key] = value
    return result


def _invalid_constant(_):
    raise ValueError("Non-finite JSON number")


def _read_bytes(path, maximum):
    _require(path.is_file(), "Required input is not a regular file: " + path.name)
    with path.open("rb") as source:
        data = source.read(maximum + 1)
    _require(len(data) <= maximum, "Input exceeds its byte limit: " + path.name)
    return data


def _json(path):
    raw = _read_bytes(path, MAX_JSON_BYTES)
    try:
        value = json.loads(raw.decode("utf-8"), object_pairs_hook=_unique_object, parse_constant=_invalid_constant)
    except (UnicodeError, json.JSONDecodeError) as failure:
        raise ValueError("Input is not valid UTF-8 JSON: " + path.name) from failure
    return value, hashlib.sha256(raw).hexdigest()


def _local_file(root, relative):
    _require(isinstance(relative, str) and relative and "\\" not in relative, "Expected a relative input path")
    path = PurePosixPath(relative)
    _require(not path.is_absolute() and all(part not in (".", "..") for part in relative.split("/")) and
             all(relative.split("/")), "Input path must stay within its manifest directory")
    candidate = root
    for part in path.parts:
        candidate /= part
        _require(not candidate.is_symlink(), "Symlink inputs are not supported")
    resolved = candidate.resolve()
    _require(resolved.is_relative_to(root), "Input path escapes its manifest directory")
    return resolved


def _verified_file(root, relative, digest, maximum, protected):
    _digest(digest, "input SHA-256")
    path = _local_file(root, relative)
    raw = _read_bytes(path, maximum)
    _require(raw, "Input must not be empty: " + path.name)
    _require(hashlib.sha256(raw).hexdigest() == digest, "Input SHA-256 mismatch: " + path.name)
    protected.add(path)
    return raw


def words(text):
    """Keep Portuguese diacritics; ignore case/punctuation and normalize internal apostrophes."""
    normalized = unicodedata.normalize("NFC", unicodedata.normalize("NFC", text).casefold())
    normalized = normalized.translate(str.maketrans({"’": "'", "‘": "'", "ʼ": "'"}))
    result, current = [], []
    for index, char in enumerate(normalized):
        category = unicodedata.category(char)[0]
        if category in ("L", "N") or category == "M" and current:
            current.append(char)
        elif char == "'" and current and index + 1 < len(normalized) and unicodedata.category(normalized[index + 1])[0] in ("L", "N"):
            current.append(char)
        elif current:
            result.append("".join(current))
            current = []
    if current:
        result.append("".join(current))
    return result


def _text(value, name, allow_empty=False):
    _require(isinstance(value, str) and len(value) <= MAX_TEXT_CHARACTERS, "Invalid or overlong " + name)
    _require(all(unicodedata.category(char) not in ("Cc", "Cs") or char in "\n\r\t" for char in value),
             "Control or surrogate character in " + name)
    tokens = words(value)
    _require(allow_empty or tokens, name + " must contain reference words")
    return tokens


def edit_distance(reference, hypothesis):
    """Exact unit-cost Levenshtein distance using bounded-width integer bit vectors."""
    if len(reference) > len(hypothesis):
        reference, hypothesis = hypothesis, reference
    if not reference:
        return len(hypothesis)
    equality = {}
    for index, token in enumerate(reference):
        equality[token] = equality.get(token, 0) | (1 << index)
    positive, negative, distance = ~0, 0, len(reference)
    high = 1 << (len(reference) - 1)
    for token in hypothesis:
        equal = equality.get(token, 0)
        vertical = equal | negative
        horizontal = (((equal & positive) + positive) ^ positive) | equal
        positive_horizontal = negative | ~(horizontal | positive)
        negative_horizontal = positive & horizontal
        if positive_horizontal & high:
            distance += 1
        elif negative_horizontal & high:
            distance -= 1
        positive_horizontal = (positive_horizontal << 1) | 1
        negative_horizontal <<= 1
        positive = negative_horizontal | ~(vertical | positive_horizontal)
        negative = positive_horizontal & vertical
    return distance


def _audio_frames(raw):
    try:
        with wave.open(io.BytesIO(raw), "rb") as audio:
            _require((audio.getnchannels(), audio.getsampwidth(), audio.getframerate(), audio.getcomptype()) ==
                     (1, 2, SAMPLE_RATE, "NONE"), "Audio must be mono PCM16 WAV at 16000 Hz")
            frames = audio.getnframes()
            _require(0 < frames <= MAX_AUDIO_FRAMES, "Audio duration must be greater than zero and at most 300 seconds")
            samples = audio.readframes(frames)
            _require(len(samples) == frames * 2, "Truncated audio samples")
            _require(any(samples), "All-zero audio cannot accompany a speech reference")
            return frames
    except (wave.Error, EOFError) as failure:
        raise ValueError("Invalid PCM WAV") from failure


class _Corpus:
    def __init__(self, path):
        self.path = Path(path).resolve()
        self.root = self.path.parent
        self.document, self.sha256 = _json(self.path)
        self.protected = {self.path}
        document = self.document
        _object(document, ("schemaVersion", "corpusId", "languageTag", "subdivision", "targetIsland", "permissions", "clips"), "Corpus")
        _require(type(document["schemaVersion"]) is int and document["schemaVersion"] == SCHEMA_VERSION, "Unsupported corpus schema")
        _identifier(document["corpusId"], "corpus ID")
        _require(document["languageTag"] == LANGUAGE and document["subdivision"] == SUBDIVISION,
                 "Corpus must retain pt-PT and PT-20")
        _require(document["targetIsland"] in ISLANDS, "Unknown target island")
        permissions = document["permissions"]
        _require(isinstance(permissions, list) and 0 < len(permissions) <= MAX_CLIPS, "Expected bounded permission records")
        permission_ids = set()
        for permission in permissions:
            _object(permission, ("id", "document", "sha256", "allowAsrEvaluation"), "Permission")
            _identifier(permission["id"], "permission ID")
            _require(permission["id"] not in permission_ids, "Duplicate permission ID")
            permission_ids.add(permission["id"])
            _require(permission["allowAsrEvaluation"] is True, "ASR evaluation permission must be explicitly declared")
            _verified_file(self.root, permission["document"], permission["sha256"], MAX_DOCUMENT_BYTES, self.protected)
        clips = document["clips"]
        _require(isinstance(clips, list) and 0 < len(clips) <= MAX_CLIPS, "Expected bounded nonempty clips")
        self.clips = {}
        speakers, audio_hashes = {}, set()
        fields = ("id", "audio", "audioSha256", "transcript", "transcriptSha256", "speakerId", "island",
                  "speakerContext", "split", "recordingOrigin", "transcriptOrigin", "reviewerId", "permissionId")
        for clip in clips:
            _object(clip, fields, "Clip")
            for name in ("id", "speakerId", "reviewerId", "permissionId"):
                _identifier(clip[name], name)
            _require(clip["id"] not in self.clips, "Duplicate clip ID")
            _require(clip["island"] in ISLANDS and clip["speakerContext"] in CONTEXTS, "Unknown island or speaker context")
            _require(clip["split"] in SPLITS, "Unknown corpus split")
            _require(clip["permissionId"] in permission_ids, "Missing declared permission record")
            _require(clip["recordingOrigin"] == "human-recording", "Evaluation requires declared human recordings, not synthetic controls")
            _require(clip["transcriptOrigin"] == "human-verified", "Reference must be declared human-verified")
            speaker = (clip["split"], clip["island"], clip["speakerContext"], clip["permissionId"])
            previous = speakers.setdefault(clip["speakerId"], speaker)
            _require(previous[0] == speaker[0], "Speaker overlap across train/development/evaluation splits")
            _require(previous[1:] == speaker[1:], "Inconsistent metadata for the same pseudonymous speaker")
            _digest(clip["audioSha256"], "audio SHA-256")
            _require(clip["audioSha256"] not in audio_hashes, "Duplicate audio cannot count as another clip")
            audio_hashes.add(clip["audioSha256"])
            raw = _verified_file(self.root, clip["audio"], clip["audioSha256"], MAX_AUDIO_BYTES, self.protected)
            frames = _audio_frames(raw)
            reference = _verified_file(self.root, clip["transcript"], clip["transcriptSha256"], MAX_TEXT_CHARACTERS * 4, self.protected)
            try:
                reference = reference.decode("utf-8")
            except UnicodeError as failure:
                raise ValueError("Reference is not valid UTF-8") from failure
            tokens = _text(reference, "reference transcript")
            self.clips[clip["id"]] = dict(clip, frames=frames, words=tokens, characters="".join(tokens))
        _require(any(clip["split"] == "evaluation" for clip in clips), "Corpus has no evaluation clips")

    def summary(self):
        clips = list(self.clips.values())
        evaluation = [clip for clip in clips if clip["split"] == "evaluation"]
        return dict(schemaVersion=SCHEMA_VERSION, corpusId=self.document["corpusId"], manifestSha256=self.sha256,
                    languageTag=LANGUAGE, subdivision=SUBDIVISION, targetIsland=self.document["targetIsland"],
                    scope="INPUT_INTEGRITY_AND_DECLARED_PROVENANCE_ONLY_NO_RECOGNITION_OR_RIGHTS_DETERMINATION",
                    clips=len(clips), evaluationClips=len(evaluation), speakers=len({clip["speakerId"] for clip in clips}),
                    splitCounts=dict(Counter(clip["split"] for clip in clips)),
                    evaluationIslandCounts=dict(Counter(clip["island"] for clip in evaluation)),
                    unrepresentedIslands=sorted(ISLANDS - {"unspecified"} - {clip["island"] for clip in evaluation}),
                    evaluationContextCounts=dict(Counter(clip["speakerContext"] for clip in evaluation)),
                    permissionRecords=len(self.document["permissions"]),
                    evaluationAudioSeconds=sum(clip["frames"] for clip in evaluation) / SAMPLE_RATE)


def validate_manifest(path):
    return _Corpus(path).summary()


def _metrics(rows):
    completed = [row for row in rows if row["status"] == "completed"]
    reference_words = sum(row["referenceWords"] for row in rows)
    scored_words = sum(row["referenceWords"] for row in completed)
    scored_characters = sum(row["referenceCharacters"] for row in completed)
    word_errors = sum(row["wordErrors"] for row in completed) if completed else None
    character_errors = sum(row["characterErrors"] for row in completed) if completed else None
    return dict(clips=len(rows), speakers=len({row["speakerId"] for row in rows}),
                scoredSpeakers=len({row["speakerId"] for row in completed}),
                statuses={status: sum(row["status"] == status for row in rows) for status in STATUSES},
                clipCoverage=len(completed) / len(rows), referenceWordCoverage=scored_words / reference_words,
                evaluationReferenceWords=reference_words, scoredReferenceWords=scored_words,
                scoredReferenceCharacters=scored_characters, wordErrors=word_errors, characterErrors=character_errors,
                wordErrorRate=word_errors / scored_words if scored_words else None,
                characterErrorRate=character_errors / scored_characters if scored_characters else None)


def _score(corpus, result_path):
    result_path = Path(result_path).resolve()
    document, result_sha256 = _json(result_path)
    corpus.protected.add(result_path)
    _object(document, ("schemaVersion", "corpusId", "manifestSha256", "run", "observations"), "Results")
    _require(type(document["schemaVersion"]) is int and document["schemaVersion"] == SCHEMA_VERSION, "Unsupported results schema")
    _require(document["corpusId"] == corpus.document["corpusId"] and document["manifestSha256"] == corpus.sha256,
             "Results do not belong to the exact corpus manifest")
    run = document["run"]
    _object(run, ("id", "languageTag", "processor", "modelId", "modelSha256", "runtimeId", "runtimeSha256",
                  "sourceRevision", "deviceId", "evidence", "evidenceSha256"), "Run")
    for name in ("id", "modelId", "runtimeId", "deviceId"):
        _identifier(run[name], name)
    for name in ("modelSha256", "runtimeSha256"):
        _digest(run[name], name)
    _require(run["languageTag"] == LANGUAGE and run["processor"] in PROCESSORS, "Run must select pt-PT and one CPU or NPU processor")
    _require(isinstance(run["sourceRevision"], str) and REVISION.fullmatch(run["sourceRevision"]) is not None,
             "Run requires an immutable source revision")
    _verified_file(result_path.parent, run["evidence"], run["evidenceSha256"], MAX_DOCUMENT_BYTES, corpus.protected)
    observations = document["observations"]
    _require(isinstance(observations, list) and len(observations) <= MAX_CLIPS, "Expected bounded observations")
    observed = {}
    identity_fields = ("clipId", "runId", "audioSha256", "transcriptSha256", "languageTag", "processor",
                       "modelSha256", "runtimeSha256", "evidenceSha256", "status")
    for observation in observations:
        _require(isinstance(observation, dict), "Observation must be an object")
        status = observation.get("status")
        _require(status in STATUSES[:-1], "Unknown observation status; omit missing observations")
        _object(observation, (*identity_fields, "isFinal", "text") if status == "completed" else (*identity_fields, "failureCode"), "Observation")
        clip_id = observation["clipId"]
        _identifier(clip_id, "observation clip ID")
        _require(clip_id not in observed, "Duplicate observation")
        _require(observation["runId"] == run["id"], "Observation belongs to another run")
        clip = corpus.clips.get(clip_id)
        _require(clip is not None and clip["split"] == "evaluation", "Observation is not an evaluation clip")
        for field in ("audioSha256", "transcriptSha256"):
            _require(observation[field] == clip[field], "Observation input identity mismatch")
        for field in ("languageTag", "modelSha256", "runtimeSha256", "evidenceSha256"):
            _require(observation[field] == run[field], "Observation run identity mismatch")
        _require(observation["processor"] == run["processor"] or status != "completed" and observation["processor"] == "NOT_EXECUTED",
                 "Observation processor differs; CPU/NPU substitution is forbidden")
        if status == "completed":
            _require(observation["isFinal"] is True, "Only terminal recognition results can be scored")
            hypothesis = _text(observation["text"], "hypothesis", allow_empty=True)
            observed[clip_id] = dict(status=status, wordErrors=edit_distance(clip["words"], hypothesis),
                                     characterErrors=edit_distance(clip["characters"], "".join(hypothesis)))
        else:
            _identifier(observation["failureCode"], "failure code")
            observed[clip_id] = dict(status=status, wordErrors=None, characterErrors=None)
    rows = []
    for clip in corpus.clips.values():
        if clip["split"] == "evaluation":
            rows.append(dict(clipId=clip["id"], speakerId=clip["speakerId"], island=clip["island"],
                             speakerContext=clip["speakerContext"], referenceWords=len(clip["words"]),
                             referenceCharacters=len(clip["characters"]),
                             **observed.get(clip["id"], dict(status="missing", wordErrors=None, characterErrors=None))))
    islands, contexts = defaultdict(list), defaultdict(list)
    for row in rows:
        islands[row["island"]].append(row)
        contexts[row["speakerContext"]].append(row)
    # No transcript, permission document or device log is copied into the summary.
    return dict(schemaVersion=SCHEMA_VERSION, corpusId=corpus.document["corpusId"], manifestSha256=corpus.sha256,
                resultsSha256=result_sha256, languageTag=LANGUAGE, subdivision=SUBDIVISION,
                targetIsland=corpus.document["targetIsland"], normalization=NORMALIZATION,
                scope="SUPPLIED_TERMINAL_RESULTS_ONLY_NO_LIVE_MICROPHONE_ACCENT_OR_HARDWARE_QUALIFICATION",
                identity={key: value for key, value in run.items() if key != "evidence"},
                overall=_metrics(rows), byIsland={key: _metrics(value) for key, value in sorted(islands.items())},
                unrepresentedIslands=sorted(ISLANDS - {"unspecified"} - islands.keys()),
                bySpeakerContext={key: _metrics(value) for key, value in sorted(contexts.items())}, clips=rows)


def score_results(manifest, results):
    return _score(_Corpus(manifest), results)


def _write_report(report, output, protected):
    serialized = json.dumps(report, ensure_ascii=False, indent=2, allow_nan=False) + "\n"
    if output is None:
        print(serialized, end="")
        return
    target = Path(output)
    _require(not target.is_symlink(), "Report cannot replace a symlink")
    target = target.resolve()
    _require(target not in protected, "Report cannot overwrite an input or evidence file")
    _require(target.parent.is_dir(), "Report output directory must already exist")
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=target.parent, prefix=".asr-report-", delete=False) as stream:
            temporary = Path(stream.name)
            stream.write(serialized)
        os.replace(temporary, target)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    subcommands = parser.add_subparsers(dest="command", required=True)
    for command in ("validate", "score"):
        subparser = subcommands.add_parser(command)
        subparser.add_argument("--manifest", type=Path, required=True)
        subparser.add_argument("--output", type=Path, help="Optional atomic JSON report; defaults to stdout")
        if command == "score":
            subparser.add_argument("--results", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        corpus = _Corpus(args.manifest)
        report = corpus.summary() if args.command == "validate" else _score(corpus, args.results)
        _write_report(report, args.output, corpus.protected)
        return 0
    except (OSError, ValueError, TypeError) as failure:
        print("Evaluation input rejected: " + str(failure), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

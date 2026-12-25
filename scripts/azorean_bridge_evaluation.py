#!/usr/bin/env python3
"""Prepare private paired listening reviews of an experimental dialect bridge.

All scores come from explicit human entries. This tool never qualifies an accent
or produces an automatic speaker-identity score.
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
from pathlib import Path, PurePosixPath
import random
import re
import sys
import uuid
import wave

try:
    from scripts.pocket_portuguese_voice import (
        ISLANDS, digest_value, read_json, require, sha256, staged_output, unique_object, valid_id, write_json,
    )
except ModuleNotFoundError:
    from pocket_portuguese_voice import (
        ISLANDS, digest_value, read_json, require, sha256, staged_output, unique_object, valid_id, write_json,
    )


IDENTITY_FIELDS = ("trial_id", "listener_id", "manifest_sha256", "pair_id", "text")
ANSWER_FIELDS = (
    "target_familiarity", "a_intelligibility", "a_naturalness", "a_target_accent",
    "b_intelligibility", "b_naturalness", "b_target_accent", "voice_identity_preservation",
)
RATING_FIELDS = IDENTITY_FIELDS + ANSWER_FIELDS
ARMS = ("baseline", "candidate")
METRICS = ("intelligibility", "naturalness", "target_accent")
MAX_WAV_BYTES = 24 * 1024 * 1024
SENTENCE_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}\Z")


def text_hash(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def checked_file(folder, record, expected_name, limit=MAX_WAV_BYTES):
    require(isinstance(record, dict) and record.get("file") == expected_name, "Unexpected artifact path")
    relative = PurePosixPath(expected_name)
    require(not relative.is_absolute() and relative.as_posix() == expected_name
            and all(part not in (".", "..") for part in relative.parts) and "\\" not in expected_name,
            "Artifact path must be a bounded relative path")
    path = Path(folder)
    require(not path.is_symlink(), "Artifact directory must not be a symlink")
    for part in relative.parts:
        path = path / part
        require(not path.is_symlink(), "Artifact symlinks are not accepted")
    require(path.is_file() and 0 < path.stat().st_size <= limit, "Missing or oversized artifact")
    require(digest_value(record.get("sha256")) and sha256(path) == record["sha256"], "Artifact digest mismatch")
    return path


def inspect_wav(path):
    try:
        with wave.open(str(path), "rb") as recording:
            rate, frames = recording.getframerate(), recording.getnframes()
            require(recording.getnchannels() == 1 and recording.getsampwidth() == 2
                    and recording.getcomptype() == "NONE", "Review audio must be mono PCM16 WAV")
            require(8000 <= rate <= 96000 and 0 < frames <= rate * 120, "Invalid review audio rate or duration")
            require(len(recording.readframes(frames)) == frames * 2, "Truncated review audio")
        return {"sampleRateHz": rate, "frames": frames, "durationSeconds": frames / rate}
    except (EOFError, wave.Error) as error:
        raise ValueError("Invalid PCM WAV") from error


def checked_comparison(folder):
    folder = Path(folder)
    manifest_path = folder / "manifest.json"
    require(not manifest_path.is_symlink(), "Manifest symlinks are not accepted")
    manifest = read_json(manifest_path)
    require(manifest.get("schemaVersion") == 1 and manifest.get("kind") == "azorean-dialect-bridge-trial",
            "Unknown dialect bridge comparison")
    qualification = manifest.get("qualification", {})
    require(qualification.get("experimental") is True and qualification.get("authenticAccentValidated") is False
            and qualification.get("androidImportReady") is False, "Comparison qualification label changed")
    model, profile, corpus = (manifest.get(key, {}) for key in ("model", "profile", "corpus"))
    require(all(isinstance(model.get(key), str) and 0 < len(model[key]) <= 200 for key in ("id", "revision"))
            and all(digest_value(model.get(key)) for key in ("onnxSha256", "configSha256")), "Missing model identity")
    require(isinstance(profile.get("id"), str) and 0 < len(profile["id"]) <= 200
            and profile.get("targetIsland") in ISLANDS, "Missing dialect profile identity")
    profile_path = checked_file(folder, profile, "profile.json", 2 * 1024 * 1024)
    profile_source = read_json(profile_path)
    require(profile_source.get("id") == profile["id"] and profile_source.get("targetIsland") == profile["targetIsland"],
            "Profile identity or target island differs from its source")
    corpus_path = checked_file(folder, corpus, "corpus.tsv", 256 * 1024)
    with corpus_path.open(encoding="utf-8", newline="") as source:
        reader = csv.DictReader(source, delimiter="\t")
        require(reader.fieldnames == ["id", "text"], "Corpus columns must be id and text")
        rows = list(reader)
    require(1 <= len(rows) <= 100 and all(set(row) == {"id", "text"} and isinstance(row["id"], str)
            and SENTENCE_ID.fullmatch(row["id"]) and isinstance(row["text"], str)
            and 0 < len(row["text"]) <= 1000 and row["text"] == row["text"].strip()
            and not any(ord(c) < 32 for c in row["text"]) and "[[" not in row["text"] and "]]" not in row["text"]
            for row in rows), "Invalid review corpus")
    texts = {row["id"]: row["text"] for row in rows}
    require(len(texts) == len(rows), "Duplicate corpus sentence")
    selected = corpus.get("selectedSentenceIds", list(texts))
    require(isinstance(selected, list) and 1 <= len(selected) <= 100
            and all(isinstance(identifier, str) and identifier in texts for identifier in selected)
            and len(set(selected)) == len(selected), "Invalid selected sentence subset")
    items = manifest.get("items")
    require(isinstance(items, list) and [item.get("id") for item in items] == selected, "Comparison and selected corpus coverage differ")
    seen = set()
    for item in items:
        identifier = item.get("id")
        require(identifier in texts and identifier not in seen and item.get("text") == texts[identifier]
                and item.get("textSha256") == text_hash(texts[identifier]), "Sentence identity or text differs")
        seen.add(identifier)
        rates = set()
        for arm in ARMS:
            record = item.get(arm)
            path = checked_file(folder, record, f"audio/{identifier}.{arm}.wav")
            info = inspect_wav(path)
            require(all(info[key] == record.get(key) for key in info), "Audio metadata differs from actual PCM")
            rates.add(info["sampleRateHz"])
        require(len(rates) == 1, "Paired audio sample rates differ")
    return manifest


def copy_audio(source, destination):
    """Drop WAV metadata so filenames and ancillary tags do not reveal an arm."""
    inspect_wav(source)
    with wave.open(str(source), "rb") as recording, wave.open(str(destination), "wb") as output:
        output.setparams(recording.getparams())
        output.writeframes(recording.readframes(recording.getnframes()))


def listener_manifest(coordinator, listener, digest):
    return {"schemaVersion": 1, "kind": "blind-azorean-bridge-listening-review", "trialId": coordinator["trialId"],
            "listenerId": listener, "manifestSha256": digest, "targetIsland": coordinator["targetIsland"],
            "pairs": [{"pairId": item["pairId"], "text": item["text"],
                       **{label: {key: item[label][key] for key in ("file", "sha256")} for label in ("a", "b")}}
                      for item in coordinator["assignments"] if item["listenerId"] == listener]}


def prepare_review(args):
    folder = Path(args.comparison)
    source_digest = sha256(folder / "manifest.json")
    source = checked_comparison(folder)
    require(isinstance(args.listeners, int) and 1 <= args.listeners <= 20, "Use 1–20 listeners")
    target = source["profile"]["targetIsland"]
    with staged_output(args.output) as stage:
        trial_id = uuid.uuid4().hex
        listeners = [uuid.uuid4().hex for _ in range(args.listeners)]
        assignments = []
        for listener in listeners:
            listener_folder = stage / f"listener-{listener}"
            listener_folder.mkdir()
            choices = list(source["items"])
            random.SystemRandom().shuffle(choices)
            for index, item in enumerate(choices, 1):
                pair_id = f"{index:03}"
                arms = list(ARMS)
                random.SystemRandom().shuffle(arms)
                assignment = {"listenerId": listener, "pairId": pair_id, "sentenceId": item["id"],
                              "text": item["text"], "textSha256": item["textSha256"]}
                for label, arm in zip(("a", "b"), arms):
                    record = item[arm]
                    audio = checked_file(folder, record, f'audio/{item["id"]}.{arm}.wav')
                    name = f"{pair_id}-{label}.wav"
                    copy_audio(audio, listener_folder / name)
                    require(sha256(audio) == record["sha256"], "Source audio changed while copying")
                    assignment[label] = {"arm": arm, "file": name, "sha256": sha256(listener_folder / name),
                                         "sourceSha256": record["sha256"]}
                assignments.append(assignment)
        snapshots = {}
        for key, original, copied in (("manifest", "manifest.json", "source_manifest.json"),
                                      ("profile", "profile.json", "source_profile.json"),
                                      ("corpus", "corpus.tsv", "source_corpus.tsv")):
            expected = source_digest if key == "manifest" else source[key]["sha256"]
            require(sha256(folder / original) == expected, "Source identity changed during preparation")
            (stage / copied).write_bytes((folder / original).read_bytes())
            require(sha256(stage / copied) == expected, "Source snapshot changed during preparation")
            snapshots[key] = {"file": copied, "sha256": expected}
        coordinator = {"schemaVersion": 1, "kind": "azorean-bridge-listening-review", "trialId": trial_id,
                       "targetIsland": target, "listenerIds": listeners, "sources": snapshots,
                       "model": source["model"], "profile": source["profile"], "assignments": assignments,
                       "qualification": "not established; descriptive human ratings only"}
        write_json(stage / "coordinator.json", coordinator)
        digest = sha256(stage / "coordinator.json")
        for listener in listeners:
            listener_folder = stage / f"listener-{listener}"
            pairs = [item for item in assignments if item["listenerId"] == listener]
            write_json(listener_folder / "manifest.json", listener_manifest(coordinator, listener, digest))
            with (listener_folder / "ratings.csv").open("w", encoding="utf-8", newline="") as output:
                writer = csv.writer(output)
                writer.writerow(RATING_FIELDS)
                writer.writerows((trial_id, listener, digest, item["pairId"], item["text"], *("" for _ in ANSWER_FIELDS))
                                 for item in pairs)
            (listener_folder / "instructions.txt").write_text(
                f"Target: {target}. These are experimental synthetic samples, with identities hidden.\n"
                "Listen to both A and B. Rate each arm's intelligibility and naturalness from 1 (poor) to 5 (excellent).\n"
                "Set target_familiarity to yes or no consistently. Rate target_accent 1–5 only if familiar with the target variety; otherwise enter NA.\n"
                "Rate voice_identity_preservation across the pair: 1 means clearly different speakers, 5 means the same speaker identity. Focus on voice identity rather than accent; use NA if unable to judge.\n"
                "Leave all eight answer cells blank for an unreviewed pair. Partial, missing or invalid entries remain incomplete. Keep all identifiers and text unchanged.\n"
                "Share only this listener directory. The coordinator file and source snapshots reveal the comparison.\n",
                encoding="utf-8")
    return {"trialId": trial_id, "listeners": len(listeners), "pairsPerListener": len(source["items"]),
            "manifestSha256": digest, "qualification": coordinator["qualification"]}


def checked_review(folder):
    coordinator_path = folder / "coordinator.json"
    require(coordinator_path.is_file() and not coordinator_path.is_symlink() and coordinator_path.stat().st_size <= 8 * 1024 * 1024,
            "Missing or oversized coordinator manifest")
    manifest = json.loads(coordinator_path.read_bytes(), object_pairs_hook=unique_object,
                          parse_constant=lambda value: (_ for _ in ()).throw(ValueError(f"Invalid JSON number: {value}")))
    require(manifest.get("schemaVersion") == 1 and manifest.get("kind") == "azorean-bridge-listening-review"
            and valid_id(manifest.get("trialId")) and manifest.get("targetIsland") in ISLANDS, "Unknown listening review")
    for key, name in (("manifest", "source_manifest.json"), ("profile", "source_profile.json"), ("corpus", "source_corpus.tsv")):
        checked_file(folder, manifest.get("sources", {}).get(key), name, 2 * 1024 * 1024)
    source = read_json(folder / "source_manifest.json")
    profile_source = read_json(folder / "source_profile.json")
    require(source.get("kind") == "azorean-dialect-bridge-trial"
            and source.get("model") == manifest.get("model") and source.get("profile") == manifest.get("profile")
            and source["profile"]["targetIsland"] == manifest["targetIsland"]
            and source["profile"]["sha256"] == manifest["sources"]["profile"]["sha256"]
            and source["corpus"]["sha256"] == manifest["sources"]["corpus"]["sha256"], "Review source identity differs")
    require(profile_source.get("id") == manifest["profile"]["id"]
            and profile_source.get("targetIsland") == manifest["targetIsland"], "Review target differs from source profile")
    sentences = {item["id"]: item for item in source.get("items", [])}
    require(1 <= len(sentences) <= 100 and len(sentences) == len(source["items"]), "Invalid source sentence coverage")
    listeners = manifest.get("listenerIds")
    require(isinstance(listeners, list) and 1 <= len(listeners) <= 20
            and all(valid_id(x) for x in listeners) and len(set(listeners)) == len(listeners), "Invalid listeners")
    assignments = manifest.get("assignments")
    require(isinstance(assignments, list) and len(assignments) == len(sentences) * len(listeners), "Incomplete paired assignments")
    expected, seen_sentences = {}, set()
    for item in assignments:
        key = (item.get("listenerId"), item.get("pairId"))
        sentence = sentences.get(item.get("sentenceId"))
        require(key[0] in listeners and isinstance(key[1], str) and re.fullmatch(r"[0-9]{3}", key[1])
                and key not in expected and sentence is not None
                and (key[0], item["sentenceId"]) not in seen_sentences, "Invalid or duplicate pair")
        require(item.get("text") == sentence["text"] and item.get("textSha256") == text_hash(sentence["text"]), "Pair text changed")
        require({item.get(label, {}).get("arm") for label in ("a", "b")} == set(ARMS), "Pair does not contain both arms")
        for label in ("a", "b"):
            record = item[label]
            require(record.get("sourceSha256") == sentence[record["arm"]]["sha256"], "Pair arm source differs")
            path = checked_file(folder / f"listener-{key[0]}", record, f"{key[1]}-{label}.wav")
            require(inspect_wav(path) == {k: sentence[record["arm"]][k] for k in ("sampleRateHz", "frames", "durationSeconds")},
                    "Blind audio metrics changed")
        seen_sentences.add((key[0], item["sentenceId"]))
        expected[key] = item
    digest = sha256(coordinator_path)
    for listener in listeners:
        public_path = folder / f"listener-{listener}" / "manifest.json"
        require(not public_path.is_symlink() and read_json(public_path) == listener_manifest(manifest, listener, digest),
                "Listener manifest or displayed text changed")
    return manifest, expected


def answer_status(row):
    values = {key: row.get(key, "").strip() if isinstance(row.get(key, ""), str) else "" for key in ANSWER_FIELDS}
    if not any(values.values()):
        return "missing", values
    if not all(values.values()):
        return "incomplete", values
    score = lambda value: value in {"1", "2", "3", "4", "5"}
    familiar = values["target_familiarity"]
    valid = familiar in ("yes", "no") and all(score(values[f"{arm}_{metric}"]) for arm in ("a", "b") for metric in ("intelligibility", "naturalness"))
    valid = valid and all(score(values[f"{arm}_target_accent"]) if familiar == "yes" else values[f"{arm}_target_accent"] == "NA" for arm in ("a", "b"))
    valid = valid and (score(values["voice_identity_preservation"]) or values["voice_identity_preservation"] == "NA")
    return ("completed" if valid else "invalid"), values


def score_review(folder):
    folder = Path(folder)
    manifest, expected = checked_review(folder)
    digest = sha256(folder / "coordinator.json")
    counts = {status: 0 for status in ("completed", "missing", "incomplete", "invalid")}
    scores = {arm: {metric: [] for metric in METRICS} for arm in ARMS}
    identities, details = [], []
    for listener in manifest["listenerIds"]:
        path = folder / f"listener-{listener}" / "ratings.csv"
        require(not path.is_symlink(), "Rating symlinks are not accepted")
        rows = {}
        if path.exists():
            require(path.is_file() and path.stat().st_size <= 512 * 1024, "Oversized rating sheet")
            with path.open(encoding="utf-8", newline="") as source:
                reader = csv.DictReader(source)
                require(reader.fieldnames == list(RATING_FIELDS), "Rating columns changed")
                for row in reader:
                    key = (listener, row.get("pair_id"))
                    require(set(row) == set(RATING_FIELDS) and key in expected and key not in rows, "Unexpected or duplicate rating")
                    require(row["trial_id"] == manifest["trialId"] and row["listener_id"] == listener
                            and row["manifest_sha256"] == digest and row["text"] == expected[key]["text"], "Rating identity or text changed")
                    rows[key] = row
        familiarities = {row["target_familiarity"].strip() for row in rows.values() if row.get("target_familiarity") and row["target_familiarity"].strip() in ("yes", "no")}
        for key, item in expected.items():
            if key[0] != listener:
                continue
            status, values = answer_status(rows.get(key, {}))
            if len(familiarities) > 1 and status != "missing":
                status = "invalid"
            counts[status] += 1
            details.append({"listenerId": listener, "pairId": key[1], "status": status})
            if status != "completed":
                continue
            for label in ("a", "b"):
                for metric in METRICS:
                    value = values[f"{label}_{metric}"]
                    if value != "NA":
                        scores[item[label]["arm"]][metric].append(int(value))
            if values["voice_identity_preservation"] != "NA":
                identities.append(int(values["voice_identity_preservation"]))
    describe = lambda values: {"count": len(values), "mean": sum(values) / len(values) if values else None}
    total = len(expected)
    all_dimensions = counts["completed"] == total and len(identities) == total and all(len(scores[arm]["target_accent"]) == total for arm in ARMS)
    return {"schemaVersion": 1, "trialId": manifest["trialId"], "manifestSha256": digest,
            "sourceManifestSha256": manifest["sources"]["manifest"]["sha256"], "targetIsland": manifest["targetIsland"],
            "status": "complete" if all_dimensions else "incomplete", "coverage": {"expectedPairs": total, **counts},
            "scores": {arm: {metric: describe(values) for metric, values in metrics.items()} for arm, metrics in scores.items()},
            "voiceIdentityPreservation": describe(identities), "pairStatus": details,
            "qualification": "not established; descriptive human ratings only"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    prepare = commands.add_parser("prepare", help="Create private paired listening sheets")
    prepare.add_argument("--comparison", type=Path, required=True)
    prepare.add_argument("--listeners", type=int, default=3)
    prepare.add_argument("--output", type=Path, required=True)
    score = commands.add_parser("score", help="Summarize explicit ratings without qualifying the voice")
    score.add_argument("folder", type=Path)
    args = parser.parse_args()
    try:
        result = prepare_review(args) if args.command == "prepare" else score_review(args.folder)
        print(json.dumps(result, indent=2, ensure_ascii=False, allow_nan=False))
    except (ValueError, OSError, KeyError, TypeError, csv.Error, json.JSONDecodeError) as error:
        print(f"Review failed: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

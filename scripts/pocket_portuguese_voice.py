#!/usr/bin/env python3
"""Offline CPU Pocket Portuguese voice candidates and blinded listening review.

No recordings, weights, services, accelerator routes, or Android voice imports
are downloaded/selected here. See docs/android/pocket-portuguese-custom-voice.md.
"""

from __future__ import annotations

import argparse
from array import array
from contextlib import contextmanager
import csv
import hashlib
import importlib.metadata
import json
import math
import os
from pathlib import Path
import platform
import random
import re
import shutil
import sys
import tempfile
import threading
import time
import uuid
import wave


VERSION = "4.0.1"
UPSTREAM_COMMIT = "a922b912dfa366975294afb568d815b305acde5d"
CONFIG_SHA256 = "80e1ad86c2e6e1ae0ba979cebc0c9b9964f2e976c9774ebe4df9cabf85787399"
MODEL_REVISION = "3e82814a68665eec246ff649b14c71331f955c06"
MODEL_BYTES = 219_029_196
TOKENIZER_REVISION = "4e1e0a3e611c51c0b4ed8174fc10f32a54644303"
TOKENIZER_SHA256 = "b33e269f7f042a763080d71ba087d74d2f6759674b238a723c028e436b1a25ab"
SAMPLE_RATE = 24_000
MAX_JSON_BYTES = 2 * 1024 * 1024
LOADED_TOOL_SHA256 = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
ISLANDS = ("sao-miguel", "santa-maria", "terceira", "graciosa", "sao-jorge", "pico", "faial", "flores", "corvo")
RATING_FIELDS = ("trial_id", "listener_id", "manifest_sha256", "clip", "text", "island_familiarity", "intelligibility", "naturalness", "island_resemblance")
LISTENING_REFERENCES = [
    {"person": "Jorge Ferreira", "url": "https://lusopress.tv/2024/05/09/jorge-ferreira-o-sonho-americano-do-musico-acoriano/"},
    {"person": "Jorge Ferreira", "url": "https://ondalivrefm.net/2024/11/08/entrevista-a-jorge-ferreira/"},
    {"person": "Tony de Melo (Starlight)", "url": "https://camoestv.com/sentir-pensar-e-agir/tony-de-melo/"},
    {"title": "Açoriano legendado", "url": "https://www.youtube.com/watch?v=u7efyRaaTUU"},
    {"title": "Azores Conversation", "url": "https://www.youtube.com/watch?v=IeVHjELjR9s"},
    {"title": "Sotaque e expressões dos AÇORES - São Miguel", "url": "https://www.youtube.com/watch?v=6IqeBcjK_fk"},
]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha256(path):
    with Path(path).open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def json_bytes(value):
    return (json.dumps(value, indent=2, ensure_ascii=False, allow_nan=False) + "\n").encode("utf-8")


def write_json(path, value):
    Path(path).write_bytes(json_bytes(value))


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate JSON field: {key}")
        result[key] = value
    return result


def read_json(path):
    path = Path(path)
    require(path.is_file() and path.stat().st_size <= MAX_JSON_BYTES, "Missing or oversized JSON input")
    return json.loads(path.read_bytes(), object_pairs_hook=unique_object,
                      parse_constant=lambda value: (_ for _ in ()).throw(ValueError(f"Invalid JSON number: {value}")))


def valid_id(value):
    return isinstance(value, str) and re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,63}", value) is not None


def digest_value(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) is not None


def file_identity(path, name=None):
    path = Path(path)
    require(path.is_file(), f"Missing local file: {path.name}")
    return {"file": name or path.name, "bytes": path.stat().st_size, "sha256": sha256(path)}


def checked_file(folder, record):
    require(isinstance(record, dict) and isinstance(record.get("file"), str), "Missing artifact identity")
    name = record["file"]
    require(Path(name).name == name and name not in (".", ".."), "Artifact path must be a file name")
    path = Path(folder) / name
    require(not path.is_symlink(), "Artifact symlinks are not accepted")
    require(file_identity(path) == {key: record.get(key) for key in ("file", "bytes", "sha256")}, f"Artifact identity mismatch: {name}")
    return path


@contextmanager
def staged_output(destination):
    destination = Path(destination)
    require(not destination.exists() and not destination.is_symlink(), "Output already exists; choose a new directory")
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = Path(tempfile.mkdtemp(prefix=f".{destination.name}-", dir=destination.parent))
    try:
        yield temporary
        require(not destination.exists() and not destination.is_symlink(), "Output appeared during generation")
        temporary.rename(destination)
    finally:
        if temporary.exists():
            shutil.rmtree(temporary)


def installed_config():
    """Read the verified wheel's config without importing Torch or the model."""
    try:
        distribution = importlib.metadata.distribution("pocket-tts")
    except importlib.metadata.PackageNotFoundError as error:
        raise ValueError("Install the pinned CPU environment before preparing a model") from error
    require(distribution.version == VERSION, f"This workflow requires pocket-tts {VERSION}")
    path = Path(distribution.locate_file("pocket_tts/config/portuguese.yaml"))
    require(sha256(path) == CONFIG_SHA256, "Installed Portuguese config differs from the verified release")
    import yaml
    config = yaml.safe_load(path.read_text(encoding="utf-8"))
    # Remove upstream's ungated-model fallback: a missing cloning checkpoint is an error.
    config["weights_path"] = "model.safetensors"
    config["weights_path_without_voice_cloning"] = None
    config["flow_lm"]["lookup_table"]["tokenizer_path"] = "tokenizer.json"
    return config


def prepare_model(args):
    config = installed_config()
    require(digest_value(args.weights_sha256), "Provide the SHA-256 of your locally obtained cloning checkpoint")
    require(args.weights.is_file() and args.weights.stat().st_size == MODEL_BYTES, "Unexpected Portuguese cloning checkpoint size")
    require(sha256(args.weights) == args.weights_sha256, "Cloning checkpoint does not match the supplied SHA-256")
    require(sha256(args.tokenizer) == TOKENIZER_SHA256, "Tokenizer does not match the pinned Portuguese tokenizer")
    with staged_output(args.output) as stage:
        shutil.copyfile(args.weights, stage / "model.safetensors")
        shutil.copyfile(args.tokenizer, stage / "tokenizer.json")
        require(sha256(stage / "model.safetensors") == args.weights_sha256, "Checkpoint changed while being copied")
        require(sha256(stage / "tokenizer.json") == TOKENIZER_SHA256, "Tokenizer changed while being copied")
        write_json(stage / "portuguese.yaml", config)  # JSON is also valid YAML.
        manifest = {
            "schemaVersion": 1, "kind": "pocket-portuguese-model", "modelLanguage": "portuguese",
            "pocketVersion": VERSION, "upstreamCodeRevision": UPSTREAM_COMMIT, "sourceConfigSha256": CONFIG_SHA256,
            "weights": {**file_identity(stage / "model.safetensors"), "repository": "kyutai/pocket-tts",
                        "revision": MODEL_REVISION, "sourcePath": "languages/portuguese/model.safetensors",
                        "digestAuthority": "operator-supplied pin; publisher digest not independently verified"},
            "tokenizer": {**file_identity(stage / "tokenizer.json"), "repository": "kyutai/pocket-tts-without-voice-cloning",
                          "revision": TOKENIZER_REVISION, "sourcePath": "languages/portuguese/tokenizer.json"},
            "config": file_identity(stage / "portuguese.yaml"),
        }
        write_json(stage / "model.json", manifest)
    return manifest


def load_model_bundle(folder):
    manifest = read_json(Path(folder) / "model.json")
    require(manifest.get("schemaVersion") == 1 and manifest.get("kind") == "pocket-portuguese-model", "Unknown model bundle")
    require(manifest.get("pocketVersion") == VERSION and manifest.get("upstreamCodeRevision") == UPSTREAM_COMMIT
            and manifest.get("sourceConfigSha256") == CONFIG_SHA256, "Model bundle release differs from this workflow")
    weights = checked_file(folder, manifest["weights"])
    tokenizer = checked_file(folder, manifest["tokenizer"])
    config_path = checked_file(folder, manifest["config"])
    require(weights.name == "model.safetensors" and weights.stat().st_size == MODEL_BYTES, "Unexpected cloning checkpoint")
    require(tokenizer.name == "tokenizer.json" and sha256(tokenizer) == TOKENIZER_SHA256, "Unexpected tokenizer")
    require(manifest["weights"].get("repository") == "kyutai/pocket-tts" and manifest["weights"].get("revision") == MODEL_REVISION,
            "Cloning checkpoint source identity changed")
    config = read_json(config_path)
    require(config == installed_config(), "Prepared config differs from the pinned Portuguese architecture")
    config["weights_path"] = str(weights.resolve())
    config["flow_lm"]["lookup_table"]["tokenizer_path"] = str(tokenizer.resolve())
    return manifest, config


def read_corpus(path):
    require(Path(path).is_file() and Path(path).stat().st_size <= 128 * 1024, "Missing or oversized corpus")
    with Path(path).open(encoding="utf-8", newline="") as source:
        reader = csv.DictReader(source, delimiter="\t")
        require(reader.fieldnames == ["id", "text"], "Corpus columns must be id and text, separated by a tab")
        rows = list(reader)
    require(1 <= len(rows) <= 100, "Use between 1 and 100 review sentences")
    seen = set()
    for row in rows:
        require(set(row) == {"id", "text"} and valid_id(row["id"]) and row["id"] not in seen, "Invalid or duplicate corpus ID")
        text = row["text"]
        require(isinstance(text, str) and 1 <= len(text.strip()) <= 500 and all(ord(char) >= 32 for char in text), "Invalid review sentence")
        seen.add(row["id"])
    return rows


def inspect_wav(path, reference=False):
    with wave.open(str(path), "rb") as source:
        require(source.getparams()[:3] == (1, 2, SAMPLE_RATE) and source.getcomptype() == "NONE", "Audio must be mono PCM16 WAV at 24000 Hz")
        frames = source.getnframes()
        require(0 < frames <= SAMPLE_RATE * (30 if reference else 90), "Audio duration exceeds the review bound")
        require(not reference or frames >= SAMPLE_RATE * 2, "Use at least two seconds of reference speech")
        pcm = source.readframes(frames + 1)
        require(len(pcm) == frames * 2, "Truncated WAV data")
    samples = array("h", pcm)
    if sys.byteorder != "little":
        samples.byteswap()
    require(any(samples), "Audio contains only digital silence")
    return {"frames": frames, "sampleRateHz": SAMPLE_RATE, "durationSeconds": frames / SAMPLE_RATE}


def validate_consent(path, reference_sha):
    consent = read_json(path)
    fields = {"schemaVersion", "consentId", "speakerId", "referenceSha256", "allowVoiceCloning", "allowCandidateEvaluation", "allowVoiceStateExport"}
    require(set(consent) == fields and consent["schemaVersion"] == 1, "Unknown consent record")
    require(valid_id(consent["consentId"]) and valid_id(consent["speakerId"]), "Consent and speaker IDs must be pseudonymous identifiers")
    require(consent["referenceSha256"] == reference_sha, "Consent does not identify this recording")
    require(all(consent[field] is True for field in ("allowVoiceCloning", "allowCandidateEvaluation", "allowVoiceStateExport")),
            "This workflow requires permission for cloning, evaluation and voice-state export")
    return consent


def load_reference_provenance(path, reference, speaker_id):
    """Load the optional excerpt provenance without importing a speech model."""
    if __package__:
        from .azorean_voice_reference import validate_reference_provenance
    else:
        try:
            from azorean_voice_reference import validate_reference_provenance
        except ModuleNotFoundError as error:
            if error.name != "azorean_voice_reference":
                raise
            from scripts.azorean_voice_reference import validate_reference_provenance
    return validate_reference_provenance(path, reference, speaker_id)


@contextmanager
def offline_cpu_environment():
    values = {"HF_HUB_OFFLINE": "1", "HF_HUB_DISABLE_TELEMETRY": "1", "TRANSFORMERS_OFFLINE": "1",
              "CUDA_VISIBLE_DEVICES": "", "HIP_VISIBLE_DEVICES": "", "POCKET_TTS_SAVE_WEIGHTS": "0", "DEBUG_MIMI": "0"}
    previous = {key: os.environ.get(key) for key in values}
    os.environ.update(values)
    try:
        yield
    finally:
        for key, value in previous.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value


class PocketCpuRuntime:
    """The real, pinned upstream API. Tests inject only this model boundary."""

    def __init__(self, config_path, threads, temperature):
        import torch
        from pocket_tts import TTSModel, export_model_state
        require(importlib.metadata.version("pocket-tts") == VERSION, "Pocket runtime version changed")
        torch.set_num_threads(threads)  # Pocket's import sets this to one; apply after import.
        torch.set_default_device("cpu")
        self.torch = torch
        self.export = export_model_state
        self.model = TTSModel.load_model(config=str(config_path), temp=temperature, quantize=False)
        self.model.eval()
        require(self.model.has_voice_cloning, "The loaded checkpoint cannot encode reference speech")
        require(self.model.sample_rate == SAMPLE_RATE and str(self.model.device) == "cpu", "Expected CPU Pocket at 24000 Hz")
        require(all(parameter.device.type == "cpu" for parameter in self.model.parameters()), "A model parameter is not on CPU")
        require(any(torch.count_nonzero(parameter).item() for parameter in self.model.mimi.encoder.parameters()),
                "The reference encoder is zeroed; use the authorized voice-cloning checkpoint")
        self.versions = {name: importlib.metadata.version(name) for name in ("pocket-tts", "torch", "numpy", "safetensors", "tokenizers", "scipy", "PyYAML")}

    def prepare_voice(self, reference, destination):
        state = self.model.get_state_for_audio_prompt(reference, truncate=False)
        self.export(state, str(destination))
        # Exercise the artifact that will be handed off, not only the in-memory encoding.
        return self.model.get_state_for_audio_prompt(destination)

    def stream(self, state, text, seed, stop):
        self.torch.manual_seed(seed)
        iterator = self.model.generate_audio_stream(state, text, copy_state=True, stop=stop)
        try:
            for chunk in iterator:
                require(chunk.device.type == "cpu" and chunk.ndim == 1, "Expected one-dimensional CPU audio")
                yield chunk.detach().numpy().tolist()
        finally:
            iterator.close()


def write_stream(path, chunks, stop, max_seconds):
    frames = clipped = 0
    peak = 0.0
    started = time.monotonic()
    first_chunk = None
    with wave.open(str(path), "wb") as output:
        output.setparams((1, 2, SAMPLE_RATE, 0, "NONE", "not compressed"))
        for chunk in chunks:
            require(not stop.is_set(), "Generation exceeded its deadline")
            require(frames + len(chunk) <= SAMPLE_RATE * max_seconds, "Generation exceeded its audio-duration bound")
            if len(chunk) and first_chunk is None:
                first_chunk = time.monotonic() - started
            pcm = array("h")
            for sample in chunk:
                require(math.isfinite(sample), "Model emitted non-finite audio")
                peak = max(peak, abs(sample))
                clipped += int(abs(sample) > 1)
                pcm.append(round(max(-1, min(1, sample)) * 32767))
            if sys.byteorder != "little":
                pcm.byteswap()
            output.writeframesraw(pcm.tobytes())
            frames += len(chunk)
    require(not stop.is_set(), "Generation exceeded its deadline")
    require(frames > 0, "Model emitted no audio")
    elapsed = time.monotonic() - started
    return {"frames": frames, "sampleRateHz": SAMPLE_RATE, "durationSeconds": frames / SAMPLE_RATE,
            "generationSeconds": elapsed, "firstChunkSeconds": first_chunk, "realTimeFactor": elapsed / (frames / SAMPLE_RATE),
            "peakBeforePcm16": peak, "clippedSamples": clipped}


def generate(args, runtime_factory=PocketCpuRuntime):
    require(sha256(Path(__file__)) == LOADED_TOOL_SHA256, "Workflow source changed after it was loaded; restart generation")
    require(valid_id(args.voice_id) and args.island in ISLANDS, "Invalid candidate voice or island ID")
    require(1 <= args.threads <= 16 and 0 <= args.seed < 2**31 and 0 <= args.temperature <= 1, "Invalid CPU generation settings")
    require(1 <= args.max_seconds <= 90 and 1 <= args.timeout <= 1800, "Invalid generation bounds")
    provenance_path = getattr(args, "reference_provenance", None)
    input_paths = [args.model / "model.json", args.corpus, args.consent]
    if provenance_path is not None:
        input_paths.append(provenance_path)
    input_hashes = {path: sha256(path) for path in input_paths}
    rows = read_corpus(args.corpus)
    reference = file_identity(args.reference)
    reference.update(inspect_wav(args.reference, reference=True))
    consent = validate_consent(args.consent, reference["sha256"])
    provenance = None
    if provenance_path is not None:
        provenance = load_reference_provenance(provenance_path, args.reference, consent["speakerId"])
        require(provenance["targetIsland"] == args.island, "Reference provenance target differs from the requested island")
        require(provenance["recordSha256"] == input_hashes[provenance_path], "Reference provenance changed before generation")
    model_manifest, config = load_model_bundle(args.model)
    with staged_output(args.output) as stage:
        conditioning = stage / "conditioning.wav"
        shutil.copyfile(args.reference, conditioning)
        require(sha256(conditioning) == reference["sha256"], "Reference changed while being copied")
        config_path = stage / "runtime.yaml"
        write_json(config_path, config)
        with offline_cpu_environment():
            runtime = runtime_factory(config_path, args.threads, args.temperature)
            state = runtime.prepare_voice(conditioning, stage / "voice.safetensors")
            clips = []
            for index, row in enumerate(rows):
                stop = threading.Event()
                timer = threading.Timer(args.timeout, stop.set)
                timer.daemon = True
                iterator = runtime.stream(state, row["text"], args.seed + index, stop)
                timer.start()
                try:
                    path = stage / f'{row["id"]}.wav'
                    metrics = write_stream(path, iterator, stop, args.max_seconds)
                    inspect_wav(path)
                    clips.append({**row, **file_identity(path), **metrics, "seed": args.seed + index})
                finally:
                    timer.cancel()
                    stop.set()
                    iterator.close()
            versions = runtime.versions
        conditioning.unlink()
        config_path.unlink()
        require(sha256(Path(__file__)) == LOADED_TOOL_SHA256, "Workflow source changed during generation")
        require(all(sha256(path) == digest for path, digest in input_hashes.items()), "An input manifest changed during generation")
        if provenance_path is not None:
            require(load_reference_provenance(provenance_path, args.reference, consent["speakerId"]) == provenance,
                    "Reference provenance or audio changed during generation")
        for record in (model_manifest["weights"], model_manifest["tokenizer"], model_manifest["config"]):
            checked_file(args.model, record)
        manifest = {
            "schemaVersion": 1, "kind": "pocket-portuguese-candidate", "candidateId": uuid.uuid4().hex,
            "voiceId": args.voice_id, "languageTag": "pt-PT", "subdivision": "PT-20", "targetIsland": args.island,
            "accentStatus": "requested listening target; not acoustically qualified",
            "execution": {"device": "CPU", "threads": args.threads, "temperature": args.temperature, "quantized": False,
                          "runtimeVersions": versions, "python": platform.python_version(), "machine": platform.machine()},
            "source": {"toolSha256": LOADED_TOOL_SHA256, "modelManifestSha256": input_hashes[args.model / "model.json"],
                       "model": model_manifest, "corpusSha256": input_hashes[args.corpus]},
            "reference": {key: value for key, value in reference.items() if key != "file"},
            "consent": {"consentId": consent["consentId"], "speakerId": consent["speakerId"], "recordSha256": input_hashes[args.consent]},
            "voiceState": file_identity(stage / "voice.safetensors"), "clips": clips,
            "androidImportCompatible": False, "acousticQualification": "not evaluated",
            "listeningReferences": {"status": "reference leads; source metadata and caption research are not acoustic qualification",
                                    "use": "a linked video is not a voice preset; conditioning requires separately reviewed local audio and permission",
                                    "sources": LISTENING_REFERENCES},
        }
        if provenance is not None:
            manifest["referenceProvenance"] = provenance
        write_json(stage / "candidate.json", manifest)
    return manifest


def checked_candidate(folder):
    manifest = read_json(Path(folder) / "candidate.json")
    require(manifest.get("schemaVersion") == 1 and manifest.get("kind") == "pocket-portuguese-candidate", "Unknown candidate bundle")
    require(manifest.get("targetIsland") in ISLANDS and valid_id(manifest.get("candidateId")), "Invalid candidate identity")
    require(manifest.get("androidImportCompatible") is False and manifest.get("acousticQualification") == "not evaluated", "Candidate qualification label changed")
    provenance = manifest.get("referenceProvenance")
    if provenance is not None:
        require(isinstance(provenance, dict) and digest_value(provenance.get("recordSha256"))
                and provenance.get("referenceSha256") == manifest.get("reference", {}).get("sha256")
                and provenance.get("speakerId") == manifest.get("consent", {}).get("speakerId")
                and provenance.get("targetIsland") == manifest.get("targetIsland"), "Candidate reference provenance identity mismatch")
    checked_file(folder, manifest["voiceState"])
    clips = manifest.get("clips")
    require(isinstance(clips, list) and 1 <= len(clips) <= 100, "Invalid candidate clip list")
    seen = set()
    for clip in clips:
        require(valid_id(clip.get("id")) and clip["id"] not in seen and clip.get("file") == f'{clip["id"]}.wav', "Invalid candidate clip identity")
        path = checked_file(folder, clip)
        info = inspect_wav(path)
        require(all(info[key] == clip.get(key) for key in info), "Candidate audio metrics differ from the WAV")
        require(isinstance(clip.get("text"), str) and clip["text"].strip(), "Candidate clip is missing its transcript")
        seen.add(clip["id"])
    return manifest


def copy_audio(source, destination):
    """Rebuild the WAV header so a blind clip cannot retain source metadata."""
    inspect_wav(source)
    with wave.open(str(source), "rb") as recording, wave.open(str(destination), "wb") as output:
        output.setparams(recording.getparams())
        output.writeframes(recording.readframes(recording.getnframes()))


def prepare_review(args):
    candidate_digest = sha256(args.candidate / "candidate.json")
    baseline_digest = sha256(args.baseline_identity)
    candidate = checked_candidate(args.candidate)
    require(1 <= args.listeners <= 20, "Use 1 to 20 separately identified listeners")
    baseline = read_json(args.baseline_identity)
    required = {"engine", "modelId", "modelRevision", "voiceId", "rights"}
    require(set(baseline) == required and all(isinstance(value, str) and 0 < len(value.strip()) <= 500 for value in baseline.values()),
            "Baseline identity requires engine, modelId, modelRevision, voiceId and rights")
    baseline_clips = {}
    for clip in candidate["clips"]:
        path = args.baseline_wavs / clip["file"]
        inspect_wav(path)
        baseline_clips[clip["id"]] = file_identity(path)
    with staged_output(args.output) as stage:
        trial_id = uuid.uuid4().hex
        listeners = [uuid.uuid4().hex for _ in range(args.listeners)]
        assignments = []
        for listener in listeners:
            folder = stage / f"listener-{listener}"
            folder.mkdir()
            choices = [(arm, clip) for clip in candidate["clips"] for arm in ("baseline", "candidate")]
            random.SystemRandom().shuffle(choices)
            for index, (arm, clip) in enumerate(choices):
                file_name = f"{index + 1:03}.wav"
                source = (args.candidate if arm == "candidate" else args.baseline_wavs) / clip["file"]
                expected = clip if arm == "candidate" else baseline_clips[clip["id"]]
                require(sha256(source) == expected["sha256"], "Review audio changed while being copied")
                copy_audio(source, folder / file_name)
                require(sha256(source) == expected["sha256"], "Review audio changed while being copied")
                assignments.append({"listenerId": listener, "clip": file_name, "arm": arm, "sentenceId": clip["id"],
                                    "text": clip["text"], "audioSha256": sha256(folder / file_name)})
        require(sha256(args.candidate / "candidate.json") == candidate_digest and sha256(args.baseline_identity) == baseline_digest,
                "Review source identity changed while preparing clips")
        manifest = {"schemaVersion": 1, "kind": "portuguese-listening-review", "trialId": trial_id,
                    "listenerIds": listeners, "targetIsland": candidate["targetIsland"],
                    "candidateId": candidate["candidateId"], "candidateManifestSha256": candidate_digest,
                    "baseline": baseline, "baselineIdentitySha256": baseline_digest,
                    "baselineClips": baseline_clips, "assignments": assignments,
                    "qualificationPolicy": "descriptive listener evidence only; no automatic qualification"}
        write_json(stage / "coordinator.json", manifest)
        digest = sha256(stage / "coordinator.json")
        for listener in listeners:
            with (stage / f"listener-{listener}" / "ratings.csv").open("w", encoding="utf-8", newline="") as output:
                writer = csv.writer(output)
                writer.writerow(RATING_FIELDS)
                writer.writerows((trial_id, listener, digest, item["clip"], item["text"], "", "", "", "")
                                 for item in assignments if item["listenerId"] == listener)
            (stage / f"listener-{listener}" / "instructions.txt").write_text(
                f"Target island: {candidate['targetIsland']}. These are unqualified synthetic voice candidates.\n"
                "Listen before comparing the displayed sentence. Rate intelligibility and naturalness from 1 (poor) to 5 (excellent).\n"
                "Set island_familiarity to yes or no consistently. Rate island_resemblance 1–5 only if familiar; otherwise enter NA.\n"
                "Leave all four answer cells blank for an unreviewed clip. Keep identifiers, clip names and text unchanged.\n",
                encoding="utf-8")
    return manifest


def score_review(folder):
    folder = Path(folder)
    manifest = read_json(folder / "coordinator.json")
    require(manifest.get("schemaVersion") == 1 and manifest.get("kind") == "portuguese-listening-review", "Unknown review manifest")
    require(valid_id(manifest.get("trialId")) and manifest.get("targetIsland") in ISLANDS, "Invalid review identity")
    listeners = manifest.get("listenerIds")
    require(isinstance(listeners, list) and 1 <= len(listeners) <= 20 and len(set(listeners)) == len(listeners)
            and all(valid_id(listener) for listener in listeners), "Invalid listener identities")
    assignments = manifest.get("assignments")
    require(isinstance(assignments, list) and 2 <= len(assignments) <= 4000, "Invalid review assignment count")
    expected = {}
    for item in assignments:
        require(item.get("listenerId") in listeners and item.get("arm") in ("baseline", "candidate")
                and valid_id(item.get("sentenceId")) and re.fullmatch(r"[0-9]{3}\.wav", item.get("clip", ""))
                and digest_value(item.get("audioSha256")), "Invalid review assignment")
        key = (item["listenerId"], item["clip"])
        require(key not in expected, "Duplicate review assignment")
        expected[key] = item
        path = folder / f'listener-{item["listenerId"]}' / item["clip"]
        require(not path.is_symlink() and sha256(path) == item["audioSha256"], "Blind review audio changed")
    sentence_ids = set(manifest.get("baselineClips", {}))
    require(1 <= len(sentence_ids) <= 100, "Missing review corpus identity")
    for listener in listeners:
        selections = [(item["arm"], item["sentenceId"]) for item in assignments if item["listenerId"] == listener]
        require(len(selections) == len(sentence_ids) * 2 and set(selections) == {(arm, sentence) for arm in ("baseline", "candidate") for sentence in sentence_ids},
                "Review does not contain both arms for every listener and sentence")
    digest = sha256(folder / "coordinator.json")
    scores = {arm: {"completed": 0, "missing": 0, "intelligibility": [], "naturalness": [], "islandResemblance": []} for arm in ("baseline", "candidate")}
    familiarity = {}
    for listener in listeners:
        path = folder / f"listener-{listener}" / "ratings.csv"
        require(path.is_file() and path.stat().st_size <= 256 * 1024, "Missing or oversized rating sheet")
        with path.open(encoding="utf-8", newline="") as source:
            reader = csv.DictReader(source)
            require(reader.fieldnames == list(RATING_FIELDS), "Rating columns changed")
            rows = list(reader)
        seen = set()
        for row in rows:
            key = (listener, row.get("clip"))
            require(set(row) == set(RATING_FIELDS) and key in expected and key not in seen, "Unexpected or duplicate rating")
            item = expected[key]
            require(row["trial_id"] == manifest["trialId"] and row["listener_id"] == listener
                    and row["manifest_sha256"] == digest and row["text"] == item["text"], "Rating sheet belongs to a different trial or has altered text")
            seen.add(key)
            arm = scores[item["arm"]]
            answers = [row[field] for field in RATING_FIELDS[5:]]
            if all(value == "" for value in answers):
                arm["missing"] += 1
                continue
            require(row["island_familiarity"] in ("yes", "no") and row["intelligibility"] in "12345"
                    and len(row["intelligibility"]) == 1 and row["naturalness"] in "12345" and len(row["naturalness"]) == 1,
                    "Fill all rating cells with the documented values, or leave all four blank")
            require(familiarity.setdefault(listener, row["island_familiarity"]) == row["island_familiarity"], "Listener familiarity changed within one review")
            resemblance = row["island_resemblance"]
            require((row["island_familiarity"] == "no" and resemblance == "NA")
                    or (row["island_familiarity"] == "yes" and resemblance in "12345" and len(resemblance) == 1), "Island resemblance requires a familiar listener; otherwise use NA")
            arm["completed"] += 1
            arm["intelligibility"].append(int(row["intelligibility"]))
            arm["naturalness"].append(int(row["naturalness"]))
            if resemblance != "NA":
                arm["islandResemblance"].append(int(resemblance))
        require(seen == {key for key in expected if key[0] == listener}, "Missing rows in rating sheet")
    for arm in scores.values():
        for metric in ("intelligibility", "naturalness", "islandResemblance"):
            values = arm[metric]
            arm[metric] = {"count": len(values), "mean": sum(values) / len(values) if values else None}
    return {"trialId": manifest["trialId"], "manifestSha256": digest, "targetIsland": manifest["targetIsland"],
            "listenersWithCompletedRatings": len(familiarity), "scores": scores,
            "qualification": "not established; descriptive listening evidence only"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    prepare = commands.add_parser("prepare-model", help="Stage already obtained local Portuguese model assets; never download")
    prepare.add_argument("--weights", type=Path, required=True)
    prepare.add_argument("--weights-sha256", required=True)
    prepare.add_argument("--tokenizer", type=Path, required=True)
    prepare.add_argument("--output", type=Path, required=True)
    generation = commands.add_parser("generate", help="Create an unqualified CPU voice candidate from a consented recording")
    for name in ("model", "reference", "consent", "corpus", "output"):
        generation.add_argument(f"--{name}", type=Path, required=True)
    generation.add_argument("--reference-provenance", type=Path,
                            help="Optional prepared reference.json; bind its source, reviewed excerpt and speaker to this candidate")
    generation.add_argument("--voice-id", required=True)
    generation.add_argument("--island", choices=ISLANDS, default="sao-miguel")
    generation.add_argument("--threads", type=int, default=2)
    generation.add_argument("--seed", type=int, default=20261128)
    generation.add_argument("--temperature", type=float, default=0.3)
    generation.add_argument("--max-seconds", type=int, default=60)
    generation.add_argument("--timeout", type=int, default=300, help="Cooperative per-sentence CPU timeout in seconds")
    review = commands.add_parser("prepare-review", help="Blind a real baseline WAV set and a candidate for listeners")
    for name in ("candidate", "baseline-wavs", "baseline-identity", "output"):
        review.add_argument(f"--{name}", type=Path, required=True)
    review.add_argument("--listeners", type=int, default=3)
    scoring = commands.add_parser("score-review", help="Check exact clip/sheet identities and summarize supplied judgments")
    scoring.add_argument("folder", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "prepare-model":
            result = prepare_model(args)
        elif args.command == "generate":
            result = generate(args)
        elif args.command == "prepare-review":
            result = prepare_review(args)
        else:
            result = score_review(args.folder)
        print(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False))
    except (ValueError, OSError, RuntimeError, wave.Error, KeyError, TypeError) as error:
        parser.exit(2, f"{error}\n")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Offline CPU experiment: paired pt-PT baseline and reviewed phoneme edits.

This developer tool does not create an Android voice pack or authenticate an
Azorean accent. It uses no uploaded recordings and has no voice-cloning input.
Only ``prepare`` accesses the network; ``generate`` verifies local pinned assets.
"""

from __future__ import annotations

import argparse
import array
from collections import Counter
import csv
from datetime import datetime, timezone
import hashlib
from importlib import metadata
import io
import json
import math
import os
from pathlib import Path
import platform
import re
import sys
import tempfile
import time
from typing import Any, Callable
import urllib.parse
import urllib.request
import wave


ROOT = Path(__file__).resolve().parents[1]
AUDIT_PATH = ROOT / "docs/audits/azorean-dialect-bridge-runtime.json"
DEFAULT_PROFILE = ROOT / "docs/voice/azorean-sao-miguel-experimental.json"
DEFAULT_CORPUS = ROOT / "docs/benchmarks/azorean-bridge-sentences.tsv"
DEFAULT_SEED = 20261128
MAX_INPUT_BYTES = 256 * 1024
MAX_ITEMS = 100
MAX_TEXT_CHARS = 1000
MAX_PHONEMES = 2048
MAX_AUDIO_SECONDS = 60
ID_PATTERN = re.compile(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}\Z")
HASH_PATTERN = re.compile(r"[a-f0-9]{64}\Z")
BASELINE_PROSODY = {"lengthScale": 1.0, "sentenceSilenceSeconds": 0.2}


class BridgeError(ValueError):
    """Invalid or unsupported trial; no partial output is published."""


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def bounded_bytes(path: Path, limit: int = MAX_INPUT_BYTES) -> bytes:
    if path.is_symlink() or not path.is_file() or path.stat().st_size > limit:
        raise BridgeError(f"Expected a regular file of at most {limit} bytes: {path}")
    with path.open("rb") as source:
        data = source.read(limit + 1)
    if len(data) > limit:
        raise BridgeError(f"File exceeds the byte limit: {path}")
    return data


def write_json(path: Path, value: Any) -> None:
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def load_audit(path: Path = AUDIT_PATH) -> dict[str, Any]:
    audit = json.loads(bounded_bytes(path))
    if audit.get("schemaVersion") != 1 or audit.get("kind") != "azorean-dialect-bridge-runtime-audit":
        raise BridgeError("Unsupported bridge runtime audit")
    model = audit.get("model", {})
    if model.get("locale") != "pt-PT" or model.get("speakerCount") != 1:
        raise BridgeError("The bridge requires the audited single-speaker pt-PT model")
    revision = model.get("revision", "")
    if not re.fullmatch(r"[a-f0-9]{40}", revision):
        raise BridgeError("Model revision must be an immutable commit")
    assets = model.get("assets", [])
    if len(assets) != 3 or len({a.get("file") for a in assets}) != 3:
        raise BridgeError("Expected three unique pinned model assets")
    for asset in assets:
        name = asset.get("file", "")
        parsed = urllib.parse.urlsplit(asset.get("url", ""))
        if (not name or Path(name).name != name or name in {".", ".."}
                or not HASH_PATTERN.fullmatch(asset.get("sha256", ""))
                or type(asset.get("bytes")) is not int or not 0 < asset["bytes"] <= 128 * 1024 * 1024
                or parsed.scheme != "https" or parsed.hostname != "huggingface.co"
                or parsed.username or parsed.password or parsed.query or parsed.fragment
                or not parsed.path.startswith(f"/rhasspy/piper-voices/resolve/{revision}/")):
            raise BridgeError("Invalid pinned asset identity or publisher URL")
    if {model.get("onnxFile"), model.get("configFile"), "MODEL_CARD"} != {a["file"] for a in assets}:
        raise BridgeError("Model files are not bound to the pinned asset inventory")
    return audit


def verify_asset(path: Path, asset: dict[str, Any]) -> dict[str, Any]:
    if path.is_symlink() or not path.is_file():
        raise BridgeError(f"Missing regular pinned asset: {path.name}; run prepare first")
    if path.stat().st_size != asset["bytes"] or sha256_file(path) != asset["sha256"]:
        raise BridgeError(f"Pinned asset identity mismatch: {path.name}")
    return {"file": path.name, "bytes": asset["bytes"], "sha256": asset["sha256"]}


def verify_assets(runtime_dir: Path, audit: dict[str, Any]) -> list[dict[str, Any]]:
    return [verify_asset(runtime_dir / "model" / asset["file"], asset) for asset in audit["model"]["assets"]]


def prepare_runtime(runtime_dir: Path, audit: dict[str, Any] | None = None) -> dict[str, Any]:
    """Fetch only the published, pinned model assets; never install executable code."""
    audit = audit or load_audit()
    model_dir = runtime_dir / "model"
    model_dir.mkdir(parents=True, exist_ok=True)
    for asset in audit["model"]["assets"]:
        target = model_dir / asset["file"]
        if target.exists() or target.is_symlink():
            verify_asset(target, asset)
            continue
        descriptor, temporary_name = tempfile.mkstemp(prefix=".bridge-download-", dir=model_dir)
        temporary = Path(temporary_name)
        try:
            deadline = time.monotonic() + 300
            request = urllib.request.Request(asset["url"], headers={"User-Agent": "azorean-dialect-bridge/1"})
            with os.fdopen(descriptor, "wb") as output, urllib.request.urlopen(request, timeout=30) as response:
                if urllib.parse.urlsplit(response.url).scheme != "https":
                    raise BridgeError("Model download redirected away from HTTPS")
                size = 0
                while chunk := response.read(1024 * 1024):
                    size += len(chunk)
                    if size > asset["bytes"] or time.monotonic() > deadline:
                        raise BridgeError("Model download exceeded its size or time bound")
                    output.write(chunk)
            verify_asset(temporary, asset)
            if target.exists() or target.is_symlink():
                raise BridgeError("Asset destination appeared during download")
            temporary.rename(target)
        finally:
            temporary.unlink(missing_ok=True)
    receipt = {
        "schemaVersion": 1,
        "kind": "azorean-dialect-bridge-preparation",
        "modelId": audit["model"]["id"],
        "revision": audit["model"]["revision"],
        "assets": verify_assets(runtime_dir, audit),
        "runtimePackagesInstalledByThisCommand": False,
        "networkUse": "Public pinned model assets only; no user recordings",
    }
    write_json(runtime_dir / "prepare.json", receipt)
    return receipt


def read_corpus_bytes(data: bytes) -> list[dict[str, str]]:
    try:
        reader = csv.DictReader(io.StringIO(data.decode("utf-8")), delimiter="\t")
        if reader.fieldnames != ["id", "text"]:
            raise BridgeError("Corpus must be a UTF-8 TSV with exactly id and text columns")
        rows: list[dict[str, str]] = []
        identifiers: set[str] = set()
        for row in reader:
            identifier, text = row.get("id"), row.get("text")
            if set(row) != {"id", "text"} or not isinstance(identifier, str) or not ID_PATTERN.fullmatch(identifier):
                raise BridgeError("Invalid corpus row or safe sentence id")
            if identifier in identifiers:
                raise BridgeError(f"Duplicate sentence id: {identifier}")
            if (not isinstance(text, str) or not 0 < len(text) <= MAX_TEXT_CHARS
                    or text != text.strip() or any(ord(c) < 32 for c in text)
                    or "[[" in text or "]]" in text):
                raise BridgeError(f"Expected ordinary bounded Portuguese text: {identifier}")
            identifiers.add(identifier)
            rows.append({"id": identifier, "text": text})
            if len(rows) > MAX_ITEMS:
                raise BridgeError(f"Corpus exceeds {MAX_ITEMS} rows")
    except (UnicodeError, csv.Error) as error:
        raise BridgeError("Invalid UTF-8 TSV corpus") from error
    if not rows:
        raise BridgeError("Corpus must contain at least one sentence")
    return rows


def validate_model_config(config: dict[str, Any], audit: dict[str, Any]) -> None:
    if (config.get("language", {}).get("code") != "pt_PT"
            or config.get("espeak", {}).get("voice") != "pt"
            or config.get("num_speakers") != 1
            or config.get("audio", {}).get("sample_rate") != audit["model"]["sampleRateHz"]):
        raise BridgeError("Model config does not match the audited single-speaker mainland pt-PT base")


def phoneme_coverage(plan: dict[str, Any], config: dict[str, Any]) -> dict[str, Any]:
    """Never let Piper's unknown-symbol fallback silently remove a target sound."""
    inventory = config.get("phoneme_id_map", {})
    counts = config.get("phoneme_counts", {})
    arms: dict[str, Counter[str]] = {}
    for arm, key in (("baseline", "baselinePhonemeSentences"), ("candidate", "adaptedPhonemeSentences")):
        sentences = plan.get(key)
        if not isinstance(sentences, list) or not 0 < len(sentences) <= 32:
            raise BridgeError("Invalid bounded phoneme sentence list")
        flattened: list[str] = []
        for sentence in sentences:
            if not isinstance(sentence, list) or not sentence or any(not isinstance(p, str) or not p for p in sentence):
                raise BridgeError("Invalid phoneme sequence")
            flattened.extend(sentence)
        if len(flattened) > MAX_PHONEMES:
            raise BridgeError("Sentence phoneme limit exceeded")
        unknown = sorted(set(flattened) - set(inventory))
        if unknown:
            raise BridgeError(f"{arm} contains unmapped phonemes: {unknown}")
        for symbol in set(flattened):
            identifiers = inventory[symbol]
            if (not isinstance(identifiers, list) or not identifiers
                    or any(type(i) is not int or not 0 <= i < config["num_symbols"] for i in identifiers)):
                raise BridgeError(f"Invalid phoneme ids for {symbol!r}")
        arms[arm] = Counter(flattened)
    # A target phone already present elsewhere in the baseline must not bypass
    # its support gate. Bind the check to every rule output, not just set/count
    # differences between the two finished sequences.
    rule_outputs: Counter[str] = Counter()
    for event in plan.get("appliedRules", []):
        for change in event.get("changes", []):
            outputs = change.get("to")
            if not isinstance(outputs, list) or any(not isinstance(p, str) or p not in inventory for p in outputs):
                raise BridgeError("Invalid rule-output phoneme evidence")
            rule_outputs.update(outputs)
    introduced = (arms["candidate"] - arms["baseline"]) | rule_outputs
    unobserved = sorted(symbol for symbol in introduced if not isinstance(counts.get(symbol), int) or counts[symbol] <= 0)
    if unobserved:
        raise BridgeError(f"Candidate introduces phonemes without positive reported training occurrences: {unobserved}")
    return {
        "allSymbolsMapped": True,
        "introducedSymbols": [{"symbol": p, "introducedOccurrences": introduced[p], "reportedTrainingOccurrences": counts[p]} for p in sorted(introduced)],
        "baselineSymbolsWithoutReportedTrainingOccurrences": sorted(p for p in arms["baseline"] if counts.get(p, 0) <= 0),
        "learnedTargetPronunciationValidated": False,
        "evidence": "Pinned publisher phoneme_counts; occurrence is not acoustic qualification",
    }


def validate_prosody(value: Any) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise BridgeError("Missing candidate prosody settings")
    for key, minimum, maximum in (("lengthScale", 0.7, 1.4), ("sentenceSilenceSeconds", 0.0, 1.0)):
        number = value.get(key)
        if isinstance(number, bool) or not isinstance(number, (int, float)) or not math.isfinite(number) or not minimum <= number <= maximum:
            raise BridgeError(f"Invalid bounded prosody setting: {key}")
    return value


def installed_versions(audit: dict[str, Any]) -> dict[str, str]:
    versions: dict[str, str] = {}
    for package in audit["packages"]:
        try:
            actual = metadata.version(package["name"])
        except metadata.PackageNotFoundError as error:
            raise BridgeError("Install the hashed bridge requirements in an isolated environment first") from error
        if actual != package["version"]:
            raise BridgeError(f"Package version mismatch: {package['name']} expected {package['version']}, found {actual}")
        versions[package["name"]] = actual
    return versions


class PiperRuntime:
    """The only model-executing boundary; public phoneme-id API, CPU only."""

    def __init__(self, runtime_dir: Path, config: dict[str, Any], audit: dict[str, Any], seed: int, threads: int):
        self.versions = installed_versions(audit)
        import onnxruntime
        from piper.config import PiperConfig
        from piper.voice import PiperVoice

        onnxruntime.set_seed(seed)
        options = onnxruntime.SessionOptions()
        options.intra_op_num_threads = threads
        options.inter_op_num_threads = 1
        options.execution_mode = onnxruntime.ExecutionMode.ORT_SEQUENTIAL
        self.voice = PiperVoice(
            session=onnxruntime.InferenceSession(
                str(runtime_dir / "model" / audit["model"]["onnxFile"]),
                sess_options=options,
                providers=["CPUExecutionProvider"],
            ),
            config=PiperConfig.from_dict(config),
            download_dir=runtime_dir,
        )
        if self.voice.session.get_providers() != ["CPUExecutionProvider"]:
            raise BridgeError("Unexpected inference provider")
        self.sample_rate = self.voice.config.sample_rate

    def phonemize(self, text: str) -> list[list[str]]:
        return self.voice.phonemize(text)

    def synthesize(self, sentences: list[list[str]], prosody: dict[str, Any]) -> list[float]:
        import numpy as np
        from piper.config import SynthesisConfig

        configuration = SynthesisConfig(
            speaker_id=0,
            length_scale=float(prosody["lengthScale"]),
            noise_scale=0.0,
            noise_w_scale=0.0,
            normalize_audio=False,
            volume=1.0,
        )
        result: list[float] = []
        silence = round(self.sample_rate * prosody["sentenceSilenceSeconds"])
        for index, phonemes in enumerate(sentences):
            ids = self.voice.phonemes_to_ids(phonemes)
            raw = np.asarray(self.voice.phoneme_ids_to_audio(ids, configuration))
            if raw.ndim != 1 or not 0 < raw.size <= self.sample_rate * MAX_AUDIO_SECONDS or not np.isfinite(raw).all():
                raise BridgeError("Model produced invalid or excessive audio")
            if index:
                result.extend([0.0] * silence)
            result.extend(raw.tolist())
            if len(result) > self.sample_rate * MAX_AUDIO_SECONDS:
                raise BridgeError("Generated sentence exceeded the duration limit")
        return result


def write_pcm(path: Path, samples: list[float], sample_rate: int, gain: float) -> dict[str, Any]:
    values = array.array("h", (round(max(-1.0, min(1.0, sample * gain)) * 32767) for sample in samples))
    if sys.byteorder != "little":
        values.byteswap()
    with wave.open(str(path), "wb") as output:
        output.setnchannels(1)
        output.setsampwidth(2)
        output.setframerate(sample_rate)
        output.writeframes(values.tobytes())
    return {
        "file": f"audio/{path.name}",
        "sha256": sha256_file(path),
        "sampleRateHz": sample_rate,
        "frames": len(samples),
        "durationSeconds": len(samples) / sample_rate,
        "channels": 1,
        "sampleWidthBytes": 2,
    }


def load_compiler() -> Any:
    if __package__:
        from . import azorean_pronunciation_profile
    else:
        import azorean_pronunciation_profile
    return azorean_pronunciation_profile


def generate_trial(
    runtime_dir: Path,
    profile_path: Path,
    corpus_path: Path,
    output: Path,
    *,
    acknowledge_experimental: bool = False,
    limit: int | None = None,
    seed: int = DEFAULT_SEED,
    threads: int = 2,
    audit: dict[str, Any] | None = None,
    runtime_factory: Callable[..., Any] = PiperRuntime,
    compiler: Any = None,
) -> dict[str, Any]:
    if not acknowledge_experimental:
        raise BridgeError("Pass --acknowledge-experimental; generated audio is not an authenticated Azorean voice")
    if type(seed) is not int or not 0 <= seed < 2**32 or type(threads) is not int or not 1 <= threads <= 8:
        raise BridgeError("Expected seed in 0..2^32-1 and 1..8 CPU threads")
    if limit is not None and (type(limit) is not int or not 1 <= limit <= MAX_ITEMS):
        raise BridgeError(f"Limit must be between 1 and {MAX_ITEMS}")
    if output.exists() or output.is_symlink():
        raise BridgeError("Output already exists; use a new trial directory")
    audit = audit or load_audit()
    audit_bytes = bounded_bytes(AUDIT_PATH)
    assets = verify_assets(runtime_dir, audit)
    config_path = runtime_dir / "model" / audit["model"]["configFile"]
    config = json.loads(bounded_bytes(config_path))
    validate_model_config(config, audit)
    profile_bytes = bounded_bytes(profile_path)
    corpus_bytes = bounded_bytes(corpus_path)
    rows = read_corpus_bytes(corpus_bytes)
    if limit is not None:
        rows = rows[:limit]
    compiler = compiler or load_compiler()
    compiler_path = Path(compiler.__file__) if getattr(compiler, "__file__", None) else None
    source_hashes = {
        "runtimeScript": sha256_file(Path(__file__)),
        "profileCompiler": sha256_file(compiler_path) if compiler_path else None,
    }
    profile = compiler.load_profile(profile_path)
    runtime = runtime_factory(runtime_dir, config, audit, seed, threads)
    if runtime.sample_rate != audit["model"]["sampleRateHz"]:
        raise BridgeError("Runtime sample rate differs from the pinned model")
    plans: list[dict[str, Any]] = []
    for row in rows:
        plan = compiler.plan_sentence(row["text"], profile, runtime.phonemize)
        if plan.get("displayText") != row["text"]:
            raise BridgeError("Profile compiler changed the normal display text")
        plan["coverage"] = phoneme_coverage(plan, config)
        validate_prosody(plan.get("prosody"))
        plans.append(plan)
    output.parent.mkdir(parents=True, exist_ok=True)
    started = time.monotonic()
    with tempfile.TemporaryDirectory(prefix=f".{output.name}-", dir=output.parent) as temporary:
        stage = Path(temporary)
        (stage / "audio").mkdir()
        (stage / "profile.json").write_bytes(profile_bytes)
        (stage / "corpus.tsv").write_bytes(corpus_bytes)
        (stage / "runtime-audit.json").write_bytes(audit_bytes)
        items: list[dict[str, Any]] = []
        repeat_equal = False
        for index, (row, plan) in enumerate(zip(rows, plans)):
            baseline = runtime.synthesize(plan["baselinePhonemeSentences"], BASELINE_PROSODY)
            if index == 0:
                repeated = runtime.synthesize(plan["baselinePhonemeSentences"], BASELINE_PROSODY)
                repeat_equal = baseline == repeated
                if not repeat_equal:
                    raise BridgeError("Repeated baseline differed despite zero noise; no matched trial published")
            candidate = runtime.synthesize(plan["adaptedPhonemeSentences"], plan["prosody"])
            for audio in (baseline, candidate):
                if not 0 < len(audio) <= runtime.sample_rate * MAX_AUDIO_SECONDS or any(not math.isfinite(v) for v in audio):
                    raise BridgeError("Invalid bounded audio from runtime")
            baseline_peak = max(abs(v) for v in baseline)
            candidate_peak = max(abs(v) for v in candidate)
            if min(baseline_peak, candidate_peak) < 1e-6:
                raise BridgeError("Runtime produced silent or effectively silent audio")
            same_inputs = (plan["baselinePhonemeSentences"] == plan["adaptedPhonemeSentences"]
                           and all(plan["prosody"][key] == value for key, value in BASELINE_PROSODY.items()))
            if same_inputs and baseline != candidate:
                raise BridgeError("Unchanged control yielded different audio")
            gain = min(1.0, 0.95 / max(baseline_peak, candidate_peak))
            baseline_meta = write_pcm(stage / "audio" / f"{row['id']}.baseline.wav", baseline, runtime.sample_rate, gain)
            candidate_meta = write_pcm(stage / "audio" / f"{row['id']}.candidate.wav", candidate, runtime.sample_rate, gain)
            items.append({
                "id": row["id"], "text": row["text"], "textSha256": sha256_bytes(row["text"].encode("utf-8")),
                "baseline": baseline_meta, "candidate": candidate_meta,
                "baselinePhonemeSentences": plan["baselinePhonemeSentences"],
                "adaptedPhonemeSentences": plan["adaptedPhonemeSentences"],
                "appliedRules": plan["appliedRules"], "prosody": plan["prosody"],
                "phonemeCoverage": plan["coverage"], "matchedGain": gain,
                "unchangedControl": same_inputs, "audioBytesEqual": baseline_meta["sha256"] == candidate_meta["sha256"],
            })
        if bounded_bytes(profile_path) != profile_bytes or bounded_bytes(corpus_path) != corpus_bytes or bounded_bytes(AUDIT_PATH) != audit_bytes:
            raise BridgeError("Profile, corpus or runtime audit changed during generation")
        if (sha256_file(Path(__file__)) != source_hashes["runtimeScript"]
                or compiler_path and sha256_file(compiler_path) != source_hashes["profileCompiler"]):
            raise BridgeError("Runtime or profile compiler source changed during generation")
        verify_assets(runtime_dir, audit)
        model = audit["model"]
        manifest = {
            "schemaVersion": 1, "kind": "azorean-dialect-bridge-trial",
            "createdAtUtc": datetime.now(timezone.utc).isoformat(),
            "qualification": {"experimental": True, "authenticAccentValidated": False, "androidImportReady": False, "voiceIdentityPreservationValidated": False, "trainedAccentModel": False},
            "model": {"id": model["id"], "revision": model["revision"], "onnxSha256": next(a["sha256"] for a in assets if a["file"] == model["onnxFile"]), "configSha256": next(a["sha256"] for a in assets if a["file"] == model["configFile"]), "locale": "pt-PT", "speakerId": 0, "sameModelAndSpeakerAcrossArms": True},
            "profile": {"id": profile["id"], "targetIsland": profile["targetIsland"], "file": "profile.json", "sha256": sha256_bytes(profile_bytes)},
            "corpus": {"file": "corpus.tsv", "sha256": sha256_bytes(corpus_bytes), "selectedSentenceIds": [r["id"] for r in rows]},
            "runtime": {"packages": runtime.versions, "provider": "CPUExecutionProvider", "python": platform.python_version(), "platform": platform.platform(), "threads": threads, "seed": seed, "seedMethod": "onnxruntime.set_seed before session construction", "noiseScale": 0.0, "noiseWidthScale": 0.0, "firstBaselineRepeatedExactly": repeat_equal, "crossPlatformDeterminismClaimed": False, "baselineProsody": BASELINE_PROSODY, "elapsedSeconds": time.monotonic() - started, "auditFile": "runtime-audit.json", "auditSha256": sha256_bytes(audit_bytes)},
            "sourceHashes": source_hashes,
            "items": items,
            "limits": ["An audible phoneme edit is not acoustic authentication of São Miguel Portuguese.", "Same speaker/model parameters do not prove perceived voice identity is preserved.", "The selected model has no positive reported y training count; an enabled front-vowel rule introducing y is rejected.", "No uploaded audio is loaded, cloned or sent to a service. No Android voice package is produced."],
        }
        write_json(stage / "manifest.json", manifest)
        if output.exists() or output.is_symlink():
            raise BridgeError("Output destination appeared during generation")
        stage.rename(output)
    return manifest


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    prepare = sub.add_parser("prepare", help="Download and verify only the public pinned model assets")
    prepare.add_argument("--runtime-dir", required=True, type=Path)
    check = sub.add_parser("check", help="Verify pinned model assets offline")
    check.add_argument("--runtime-dir", required=True, type=Path)
    generate = sub.add_parser("generate", help="Generate an experimental paired CPU listening trial offline")
    generate.add_argument("--runtime-dir", required=True, type=Path)
    generate.add_argument("--profile", type=Path, default=DEFAULT_PROFILE)
    generate.add_argument("--sentences", type=Path, default=DEFAULT_CORPUS)
    generate.add_argument("--output", required=True, type=Path)
    generate.add_argument("--limit", type=int)
    generate.add_argument("--seed", type=int, default=DEFAULT_SEED)
    generate.add_argument("--threads", type=int, default=2)
    generate.add_argument("--acknowledge-experimental", action="store_true")
    args = parser.parse_args(argv)
    try:
        if args.command == "prepare":
            result = prepare_runtime(args.runtime_dir)
        elif args.command == "check":
            audit = load_audit()
            result = {"kind": "azorean-dialect-bridge-local-check", "assets": verify_assets(args.runtime_dir, audit)}
        else:
            manifest = generate_trial(args.runtime_dir, args.profile, args.sentences, args.output, acknowledge_experimental=args.acknowledge_experimental, limit=args.limit, seed=args.seed, threads=args.threads)
            result = {"manifest": str(args.output / "manifest.json"), "sentenceCount": len(manifest["items"]), "changedSentenceCount": sum(bool(i["appliedRules"]) for i in manifest["items"]), "qualification": manifest["qualification"]}
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except (BridgeError, ValueError, OSError, ImportError) as error:
        print(f"Bridge failed: {error}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

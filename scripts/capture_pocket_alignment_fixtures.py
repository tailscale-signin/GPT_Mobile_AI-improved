#!/usr/bin/env python3
"""Capture fixed public Pocket Multilingual PCM for the real native alignment gate.

Run in the same dedicated, hash-pinned CPython 3.12 environment as
smoke_mediapipe_speech.py. The parent validates the published runtime prerequisites
before importing native code and supervises a separate bounded SDK worker. These
recordings are actual CPU SDK output, not recognized or reconstructed references.
"""

from __future__ import annotations

import argparse
import collections
from contextlib import closing
import datetime as dt
import math
import os
from pathlib import Path
import shutil
import signal
import struct
import subprocess
import sys
import tempfile
import threading
import unicodedata

import smoke_mediapipe_speech as smoke


SCHEMA = "pocket-generated-alignment-fixtures-v1"
SAMPLE_RATE = 24_000
MAX_FRAMES = SAMPLE_RATE * 8
MAX_PACKETS = 512
MODEL = smoke.MODELS["pocket-multilingual"]
FIXTURES = (
    {"language": "en_us", "voice": "azelma", "text": "the morning light fills the quiet room"},
    {"language": "en_us", "voice": "azelma", "text": "please bring the blue book tomorrow"},
    {"language": "fr_fr", "voice": "estelle", "text": "le café chaud est prêt ce matin"},
    {"language": "fr_fr", "voice": "estelle", "text": "la lumière entre doucement dans la chambre"},
    {"language": "de_de", "voice": "juergen", "text": "der warme kaffee steht auf dem tisch"},
    {"language": "de_de", "voice": "juergen", "text": "die kinder spielen heute draußen im garten"},
    {"language": "es_419", "voice": "lola", "text": "el café caliente está sobre la mesa"},
    {"language": "es_419", "voice": "lola", "text": "los niños juegan tranquilos en el jardín"},
    {"language": "it_it", "voice": "giovanni", "text": "il caffè caldo è pronto questa mattina"},
    {"language": "it_it", "voice": "giovanni", "text": "la luce entra piano nella stanza"},
    {"language": "pt_br", "voice": "rafael", "text": "o café quente está pronto nesta manhã"},
    {"language": "pt_br", "voice": "rafael", "text": "as crianças brincam felizes no jardim"},
    {"language": "nl_nl", "voice": "daan", "text": "de warme koffie staat op de tafel"},
    {"language": "nl_nl", "voice": "daan", "text": "de kinderen spelen rustig in de tuin"},
)


def fixture_name(index: int) -> str:
    fixture = FIXTURES[index]
    ordinal = sum(previous["language"] == fixture["language"] for previous in FIXTURES[:index]) + 1
    return f'{fixture["language"]}-{ordinal}.wav'


def base_manifest() -> dict:
    return {
        "schema": SCHEMA,
        "source_sha256": smoke.sha256(Path(__file__).resolve()),
        "speech_model_sha256": MODEL["sha256"],
        "speech_model_revision": MODEL["revision"],
        "sdk_version": smoke.RUNTIME_VERSION,
        "sdk_native_sha256": smoke.NATIVE_LIBRARY_SHA256,
        "created_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "recordings": [],
    }


def validate_pcm(data: bytes, frames: int) -> None:
    smoke.require(type(frames) is int and 0 < frames <= MAX_FRAMES, "Generated PCM exceeds the bounded phrase duration")
    smoke.require(len(data) == frames * 4, "Generated float PCM byte count differs from its frames")
    audible = False
    for (sample,) in struct.iter_unpack("<f", data):
        smoke.require(math.isfinite(sample), "Generated PCM contains nonfinite samples")
        audible |= abs(sample) >= 1e-5
    smoke.require(audible, "Generated PCM contains no audible samples")


def write_float_wav(path: Path, data: bytes, frames: int) -> None:
    """Preserve the exact SDK float bits; no normalization, trimming, padding or resampling."""
    validate_pcm(data, frames)
    smoke.require(not path.is_symlink(), "Generated WAV destination must not be a symlink")
    # WAVE_FORMAT_IEEE_FLOAT with a fact frame count; all values are little-endian.
    fmt = struct.pack("<HHIIHHH", 3, 1, SAMPLE_RATE, SAMPLE_RATE * 4, 4, 32, 0)
    chunks = b"fmt " + struct.pack("<I", len(fmt)) + fmt
    chunks += b"fact" + struct.pack("<II", 4, frames)
    chunks += b"data" + struct.pack("<I", len(data)) + data
    wave = b"RIFF" + struct.pack("<I", 4 + len(chunks)) + b"WAVE" + chunks
    staged = None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent, prefix=path.name + ".", suffix=".part", delete=False) as output:
            staged = Path(output.name)
            output.write(wave)
            output.flush()
            os.fsync(output.fileno())
        staged.replace(path)
    finally:
        if staged is not None:
            staged.unlink(missing_ok=True)


def inspect_wav(path: Path) -> tuple[int, int]:
    smoke.require(path.is_file() and not path.is_symlink(), "Generated WAV must be a regular file")
    smoke.require(44 <= path.stat().st_size <= MAX_FRAMES * 4 + 256, "Generated WAV byte length is invalid")
    data = path.read_bytes()
    smoke.require(data[:4] == b"RIFF" and data[8:12] == b"WAVE" and struct.unpack_from("<I", data, 4)[0] + 8 == len(data), "Generated WAV has an invalid RIFF boundary")
    offset = 12
    audio = None
    metadata = None
    fact = None
    while offset + 8 <= len(data):
        tag, size = struct.unpack_from("<4sI", data, offset)
        end = offset + 8 + size
        smoke.require(end <= len(data), "Generated WAV has a truncated chunk")
        if tag == b"fmt ":
            smoke.require(metadata is None and size >= 16, "Generated WAV has invalid format metadata")
            metadata = struct.unpack_from("<HHIIHH", data, offset + 8)
        elif tag == b"fact":
            smoke.require(fact is None and size == 4, "Generated WAV has invalid fact metadata")
            fact = struct.unpack_from("<I", data, offset + 8)[0]
        elif tag == b"data":
            smoke.require(audio is None, "Generated WAV has duplicate PCM chunks")
            audio = data[offset + 8:end]
        offset = end + size % 2
    smoke.require(offset == len(data) and metadata == (3, 1, SAMPLE_RATE, SAMPLE_RATE * 4, 4, 32), "Generated WAV is not mono 24 kHz float PCM")
    smoke.require(audio is not None and len(audio) % 4 == 0, "Generated WAV has no complete float PCM")
    frames = len(audio) // 4
    smoke.require(fact == frames, "Generated WAV fact count differs from its PCM")
    validate_pcm(audio, frames)
    return SAMPLE_RATE, frames


def collect_fixture(task, fixture: dict) -> tuple[bytes, int]:
    smoke.require(sys.byteorder == "little", "Pinned SDK capture requires a little-endian host")
    audio = bytearray()
    frames = 0
    final = False
    locale = fixture["language"].split("_", 1)[0]
    with closing(smoke.input_chunks(task, fixture["text"], incremental=False, evidence={}, voice_id=fixture["voice"], locale=locale)) as stream:
        for index, chunk in enumerate(stream):
            smoke.require(index < MAX_PACKETS and not final, "Generated stream exceeded its packet/final boundary")
            smoke.require(chunk.sample_rate_hz == SAMPLE_RATE, "Generated stream is not 24 kHz PCM")
            samples = memoryview(chunk.samples)
            smoke.require(samples.ndim == 1 and samples.itemsize == 4 and samples.format in ("f", "<f", "=f", "@f"), "Generated stream is not mono float32 PCM")
            count = samples.nbytes // 4
            smoke.require(frames + count <= MAX_FRAMES, "Generated PCM exceeds the bounded phrase duration")
            audio.extend(samples.tobytes())
            frames += count
            final = bool(chunk.is_final)
    smoke.require(final, "Generated stream did not report its final packet")
    result = bytes(audio)
    validate_pcm(result, frames)
    return result, frames


def validate_manifest(directory: Path, manifest: dict) -> list[dict]:
    """The native gate can reuse this without importing or initializing the SDK."""
    smoke.require(isinstance(manifest, dict), "Generated fixture manifest must be an object")
    expected = base_manifest()
    for key in ("schema", "source_sha256", "speech_model_sha256", "speech_model_revision", "sdk_version", "sdk_native_sha256"):
        smoke.require(manifest.get(key) == expected[key], f"Generated fixture identity mismatch: {key}")
    smoke.require(manifest.get("status") == "COMPLETE" and manifest.get("inference_executed") is True, "Generated fixture capture is incomplete")
    rows = manifest.get("recordings")
    smoke.require(isinstance(rows, list) and len(rows) == len(FIXTURES), "Generated fixture count differs from the declared corpus")
    digests = set()
    for index, (row, fixture) in enumerate(zip(rows, FIXTURES)):
        smoke.require(isinstance(row, dict) and all(row.get(key) == fixture[key] for key in ("language", "voice", "text")), "Generated transcript/voice differs from the fixed public source")
        name = fixture_name(index)
        smoke.require(row.get("file") == name, "Generated fixture filename is not its declared basename")
        path = directory / name
        rate, frames = inspect_wav(path)
        smoke.require(type(row.get("bytes")) is int and row["bytes"] == path.stat().st_size, "Generated WAV byte length differs from the manifest")
        digest = smoke.sha256(path)
        smoke.require(row.get("sha256") == digest and digest not in digests, "Generated WAV digest is invalid or duplicated")
        digests.add(digest)
        smoke.require(type(row.get("sample_rate")) is int and row["sample_rate"] == rate and type(row.get("sample_frames")) is int and row["sample_frames"] == frames, "Generated WAV sample domain differs from the manifest")
    return rows


def worker(args, manifest: dict) -> None:
    host = smoke.prerequisites()
    model_file = args.model_dir / MODEL["file_name"]
    smoke.require(model_file.is_file() and not model_file.is_symlink() and model_file.stat().st_size == MODEL["bytes"] and smoke.sha256(model_file) == MODEL["sha256"], "Worker model failed immutable verification")
    smoke.require(shutil.disk_usage(model_file.parent).free >= MODEL["bytes"] * 4, "Not enough space for bounded SDK unpacking/cache")
    from mediapipe.tasks.python.audio.text_to_speech import TextToSpeech, TextToSpeechOptions
    from mediapipe.tasks.python.core.base_options import BaseOptions

    cache = model_file.parent / "pocket-alignment-fixture-cache"
    cache.mkdir(exist_ok=True)
    options = TextToSpeechOptions(base_options=BaseOptions(model_asset_path=str(model_file), delegate=BaseOptions.Delegate.CPU),
                                  default_voice_id=MODEL["voice"], speaking_rate=1.0, target_bucket=0, cache_dir=str(cache))
    recordings = []
    with TextToSpeech.create_from_options(options) as task:
        available = {voice.voice_id for voice in task.list_voices()}
        smoke.require({fixture["voice"] for fixture in FIXTURES} <= available, "Pinned model is missing a declared capture voice")
        for index, fixture in enumerate(FIXTURES):
            smoke.require(unicodedata.normalize("NFC", fixture["text"]) == fixture["text"] and 2 <= len(fixture["text"].split()) <= 8 and len(fixture["text"]) <= 128 and all(character.isalpha() or character == " " for character in fixture["text"]), "Capture source exceeds the bounded phrase policy")
            audio, frames = collect_fixture(task, fixture)
            path = args.output_dir / fixture_name(index)
            write_float_wav(path, audio, frames)
            recordings.append(fixture | {"file": path.name, "bytes": path.stat().st_size, "sha256": smoke.sha256(path), "sample_rate": SAMPLE_RATE, "sample_frames": frames})
            print(f"CAPTURED {fixture['language']} {fixture['voice']} {frames} frames", flush=True)
    complete = manifest | {"status": "COMPLETE", "inference_executed": True, "host": host, "recordings": recordings}
    validate_manifest(args.output_dir, complete)
    smoke.write_json(args.output_dir / "manifest.json", complete)


def run_worker(args, manifest: dict) -> int:
    command = [sys.executable, str(Path(__file__).resolve()), "--model-dir", str(args.model_dir), "--output-dir", str(args.output_dir), "--timeout", str(args.timeout), "--worker"]
    tail = collections.deque(maxlen=64)
    process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True)

    def drain() -> None:
        try:
            for line in iter(lambda: process.stdout.readline(8192), b""):
                tail.append(line.decode("utf-8", errors="replace"))
        except (OSError, ValueError):
            pass

    def stop() -> int:
        if process.poll() is None:
            try:
                os.killpg(process.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
        try:
            return process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            return process.wait(timeout=10)

    reader = threading.Thread(target=drain, daemon=True)
    reader.start()
    timed_out = False
    try:
        try:
            code = process.wait(timeout=args.timeout)
        except subprocess.TimeoutExpired:
            timed_out = True
            code = stop()
        except BaseException:
            stop()
            raise
    finally:
        reader.join(timeout=10)
        process.stdout.close()
    log = "".join(tail)
    (args.output_dir / "capture.log").write_text(log, encoding="utf-8")
    if code != 0 or timed_out:
        smoke.write_json(args.output_dir / "manifest.json", manifest | {"status": "FAILED", "inference_executed": None, "native_process_exit": code, "timed_out": timed_out, "diagnostic_tail": log[-8192:]})
        return 1
    import json
    validate_manifest(args.output_dir, json.loads((args.output_dir / "manifest.json").read_text(encoding="utf-8")))
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model-dir", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--timeout", type=int, default=900)
    parser.add_argument("--worker", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()
    if not 30 <= args.timeout <= 1800:
        parser.error("--timeout must be between 30 and 1800 seconds")
    args.model_dir = args.model_dir.resolve()
    args.output_dir = args.output_dir.resolve()
    args.output_dir.mkdir(parents=True, exist_ok=True)
    manifest = base_manifest()
    worker_started = args.worker
    try:
        smoke.verify_catalog(MODEL)
        if args.worker:
            worker(args, manifest)
        else:
            # Fail closed before any SDK import, model download or previous COMPLETE receipt reuse.
            smoke.write_json(args.output_dir / "manifest.json", manifest | {"status": "PREPARING", "inference_executed": False})
            smoke.prerequisites()
            smoke.provision_model(MODEL, args.model_dir)
            worker_started = True
            return run_worker(args, manifest)
        return 0
    except (Exception, KeyboardInterrupt) as failure:
        smoke.write_json(args.output_dir / "manifest.json", manifest | {"status": "FAILED" if worker_started else "BLOCKED", "inference_executed": None if worker_started else False, "error_type": type(failure).__name__, "error": str(failure)[:4096]})
        return 1 if worker_started else 2


if __name__ == "__main__":
    raise SystemExit(main())

#!/usr/bin/env python3
"""Offline candidate audition; never declares a synthetic voice natural or Android-qualified.

Use an explicitly prepared synthetic/licensed reference (5-20 s), local audio.cpp CLI,
and the publisher-pinned GGUF. No app conversations, downloads, or network services.
See https://github.com/0xShug0/audio.cpp/blob/main/docs/models/sopro_tts.md
"""
import argparse
import array
import hashlib
import json
import math
from pathlib import Path
import subprocess
import sys
import time
import wave

MODEL_REVISION = "c12d0dc7c4a33b3cb6ea3d11ceb70bc60c7c6312"
MODEL_SHA256 = "4cbf818ee5e86952ac125d1a0645e7d7b03fcbdfb8fc87ad2076597bd2a700ee"
MODEL_BYTES = 317653216
MODEL_URL = ("https://huggingface.co/samuel-vitorino/sopro-v2-turbo/resolve/"
             + MODEL_REVISION + "/sopro-v2-turbo-f16.gguf")
PROMPTS = {
    "short": "Sim. Claro que sim!",
    "numbers": "Encontramo-nos às oito e meia, no dia vinte e três de junho.",
    "regional": "Vamos à Ribeira Grande, depois passamos pela Lagoa e pelas Furnas.",
    "statement": "Olá! Hoje vamos passear pelas Furnas e comer pão com queijo.",
    "question": "Queres vir comigo amanhã? A que horas nos encontramos?",
    "conversation": "Pois, está bem. Se tiveres tempo, podemos conversar um bocadinho.",
    "long": "Bom dia. Está um dia bonito em São Miguel. Vamos até ao mar, "
            "depois passamos pelo jardim e voltamos para casa antes do jantar.",
}


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def pcm_metrics(path):
    with wave.open(str(path), "rb") as reader:
        if (reader.getnchannels(), reader.getsampwidth(), reader.getframerate()) != (1, 2, 24000):
            raise ValueError("Expected 24 kHz mono PCM16 WAV")
        frames = reader.getnframes()
        if not 1 <= frames <= 24000 * 120:
            raise ValueError("Unexpected PCM length")
        data = array.array("h", reader.readframes(frames))
    if sys.byteorder != "little":
        data.byteswap()
    if len(data) != frames:
        raise ValueError("Truncated PCM")
    mean = sum(data) / frames / 32768.0
    rms = math.sqrt(sum((sample / 32768.0) ** 2 for sample in data) / frames)
    ac_rms = math.sqrt(max(0.0, rms * rms - mean * mean))
    if ac_rms < 1e-5:
        raise ValueError("Silent or constant PCM")
    # Quiet runs are diagnostic only: natural punctuation and expressive pauses
    # must not fail a quality gate. Measure 20 ms windows without resetting PCM.
    windows = []
    for start in range(0, frames, 480):
        block = data[start:start + 480]
        energy = sum((sample / 32768.0) ** 2 for sample in block) / len(block)
        windows.append((energy < 10 ** -5, len(block)))
    active = [i for i, (quiet, _) in enumerate(windows) if not quiet]
    longest_internal = current = 0
    if active:
        for quiet, count in windows[active[0]:active[-1] + 1]:
            current = current + count if quiet else 0
            longest_internal = max(longest_internal, current)
    return {
        "frames": frames, "duration_seconds": frames / 24000,
        "rms": rms, "ac_rms": ac_rms, "dc_offset": mean,
        "quiet_fraction": sum(count for quiet, count in windows if quiet) / frames,
        "longest_internal_quiet_seconds": longest_internal / 24000,
        "peak": max(abs(sample) for sample in data) / 32768,
        "max_sample_jump": max((abs(a - b) for a, b in zip(data, data[1:])), default=0) / 32768,
        "clipped_fraction": sum(abs(sample) >= 32767 for sample in data) / frames,
        "sha256": digest(path),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cli", type=Path, required=True)
    parser.add_argument("--cli-sha256", required=True)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--reference", type=Path, required=True)
    parser.add_argument("--reference-sha256", required=True)
    parser.add_argument("--synthetic-reference", action="store_true",
                        help="Confirm a fictional synthetic voice reference with permission to reuse")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--threads", type=int, default=4, choices=range(1, 9))
    parser.add_argument("--mode", choices=("offline", "streaming", "both"), default="offline")
    args = parser.parse_args()
    if not args.synthetic_reference:
        parser.error("A permitted synthetic voice reference is required")
    if (args.model.stat().st_size != MODEL_BYTES or digest(args.model) != MODEL_SHA256):
        raise ValueError("Sopro GGUF does not match the publisher-pinned artifact")
    if digest(args.cli) != args.cli_sha256 or digest(args.reference) != args.reference_sha256:
        raise ValueError("CLI or reference hash mismatch")
    reference = pcm_metrics(args.reference)
    if not 5 <= reference["duration_seconds"] <= 20:
        raise ValueError("Reference must be 5-20 seconds")
    args.output.mkdir(parents=True, exist_ok=False)
    modes = ("offline", "streaming") if args.mode == "both" else (args.mode,)
    receipt = {
        "schema": "portuguese-sopro-audition-v2", "candidate_only": True,
        "model_revision": MODEL_REVISION, "model_sha256": MODEL_SHA256,
        "cli_sha256": args.cli_sha256, "reference_sha256": args.reference_sha256,
        "backend_requested": "cpu", "threads": args.threads, "mode": args.mode,
        "seed": 1729, "expected_cases": len(PROMPTS) * 2 * len(modes),
        "quality_metrics_are_proxies": True,
        "native_listener_validation": "NOT_PERFORMED", "android_playback": "NOT_TESTED",
        "cases": [],
    }
    try:
        for mode, (name, prompt), steps in (
                (mode, item, steps) for mode in modes
                for item in PROMPTS.items() for steps in (2, 8)):
            case = f"{name}-steps{steps}" if len(modes) == 1 else f"{mode}-{name}-steps{steps}"
            wav = args.output / (case + ".wav")
            command = [
                str(args.cli.resolve()), "--task", "tts", "--family", "sopro_tts",
                "--model", str(args.model.resolve()), "--backend", "cpu",
                "--threads", str(args.threads), "--mode", mode, "--text", prompt,
                "--voice-ref", str(args.reference.resolve()),
                "--request-option", "language=pt", "--request-option", f"num_inference_steps={steps}",
                "--request-option", "seed=1729", "--request-option", "max_duration_sec=30",
                "--out", str(wav.resolve()), "--metrics",
            ]
            started = time.monotonic()
            try:
                with (args.output / (case + ".log")).open("w", encoding="utf-8") as log:
                    subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=180)
                elapsed = time.monotonic() - started
                result = pcm_metrics(wav)
                result.update({"id": case, "steps": steps, "wav": wav.name,
                               "mode": mode, "prompt": prompt,
                               "elapsed_seconds_including_model_load": elapsed,
                               "rtf_including_model_load": elapsed / result["duration_seconds"]})
                receipt["cases"].append(result)
            except Exception:
                receipt["failed_case"] = case
                raise
    finally:
        receipt["completed"] = len(receipt["cases"]) == receipt["expected_cases"]
        (args.output / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print("Audio generated; blind listening and Android qualification are still required.")


if __name__ == "__main__":
    main()

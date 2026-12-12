#!/usr/bin/env python3
"""Require actual Portuguese Java/JNI synthesis, timing and cancellation on pinned CPU assets."""

import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import tempfile
import urllib.request
import wave


ROOT = Path(__file__).resolve().parents[1]
MODEL = {
    "repository": "joserui/tiny-voca-pt-pt",
    "revision": "9d547821151d1f009eada6f49b5be73af77ae245",
    "path": "onnx/model.onnx",
    "bytes": 21368660,
    "sha256": "bf12f20419b6485d986063348c497ad99bc0bf3d64339c8429e3c078ed0abf88",
}
MODEL["url"] = f"https://huggingface.co/{MODEL['repository']}/resolve/{MODEL['revision']}/{MODEL['path']}"
MODEL_V2 = {
    "repository": "joserui/tiny-voca-pt-pt",
    "revision": "faba20309ed835125782d9fd72f70de0c0da9a63",
    "path": "onnx/tiny-voca-pt-pt-2.1.onnx",
    "bytes": 41277639,
    "sha256": "5e535a01cd7690cd7525e408257f6e304b9f0506705ba201f92c4331f584209a",
}
MODEL_V2["url"] = f"https://huggingface.co/{MODEL_V2['repository']}/resolve/{MODEL_V2['revision']}/{MODEL_V2['path']}"
MODELS = {"legacy": MODEL, "v2": MODEL_V2}
ORT_VERSION = "1.31.0"
ORT_BYTES = 33681529
ORT_SHA256 = "61a8998759a71ac0af7ab504e4f0b4e09766d9051c32d4b1e9b6e619a46313bd"
ORT_ARCHIVE_SHA256 = "c29ac82b45d958bbff08bc3d36057403831916b43a3475da24152bf6a11a6f86"
FIXTURE = ROOT / "local-kokoro-runtime/src/testHost/tiny_voca_portuguese_cases.tsv"
BASES = ("comer", "passear", "combined", "control", "front_vowels", "word_boundary")
CONTROLS = ("control", "front_vowels", "word_boundary")
EXPECTED = {(base + "_" + arm, voice) for base in BASES for arm in ("baseline", "candidate") for voice in (0, 1)}
SOURCES = [ROOT / path for path in (
    "local-kokoro-runtime/src/main/java/dev/melo/kokoro/TinyVocaPortuguese.java",
    "local-kokoro-runtime/src/test/java/dev/melo/kokoro/TinyVocaPortugueseHostIntegration.java",
    "local-kokoro-runtime/src/main/cpp/tiny_voca_portuguese.cpp",
    "local-kokoro-runtime/src/main/cpp/tiny_voca_validation.h",
    "local-kokoro-runtime/src/main/cpp/tiny_voca_validation_test.cpp",
    "local-kokoro-runtime/src/main/cpp/CMakeLists.txt",
    "local-kokoro-runtime/consumer-rules.pro",
    "local-kokoro-runtime/src/testHost/tiny_voca_portuguese_cases.tsv",
    "scripts/run_portuguese_speech_native.py",
)]


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify(path, size, sha256):
    if path.is_symlink() or not path.is_file() or path.stat().st_size != size or digest(path) != sha256:
        raise ValueError("Portuguese qualification input differs from its pinned size or SHA-256: " + path.name)
    return path.resolve()


def download_model(path, model=MODEL):
    request = urllib.request.Request(model["url"], headers={"User-Agent": "GPT-Mobile-Portuguese-Native-Qualification/2"})
    with urllib.request.urlopen(request, timeout=60) as response, path.open("xb") as output:
        total = 0
        while chunk := response.read(1024 * 1024):
            total += len(chunk)
            if total > model["bytes"]:
                raise ValueError("Portuguese model download exceeded its pinned byte count")
            output.write(chunk)
    return verify(path, model["bytes"], model["sha256"])


def read_fixture(path):
    records = {}
    for line in path.read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        fields = line.split("\t")
        if len(fields) != 4 or not re.fullmatch(r"[a-z_]+", fields[0]):
            raise ValueError("Invalid Portuguese native fixture row")
        identity = (fields[0], int(fields[1]))
        tokens, stress = [tuple(int(value) for value in field.split(",")) for field in fields[2:]]
        if identity not in EXPECTED or identity in records or len(tokens) != len(stress) or not 3 <= len(tokens) <= 128:
            raise ValueError("Duplicated, missing, unbounded or unknown Portuguese native fixture")
        records[identity] = (tokens, stress)
    if set(records) != EXPECTED:
        raise ValueError("All six Portuguese baselines/candidates and both voices are required")
    for base in BASES:
        for arm in ("baseline", "candidate"):
            if records[(base + "_" + arm, 0)] != records[(base + "_" + arm, 1)]:
                raise ValueError("The two Portuguese voices must receive the same frontend plans")
        unchanged = records[(base + "_baseline", 0)] == records[(base + "_candidate", 0)]
        if unchanged != (base in CONTROLS):
            raise ValueError("Portuguese changed and unchanged frontend controls differ from their fixture roles")
    return records


def validate_results(log, audio_directory, fixtures):
    if len(log.encode()) > 128 * 1024:
        raise ValueError("Native Portuguese output exceeds its qualification log bound")
    entries = [json.loads(line) for line in log.splitlines() if line.strip()]
    if len(entries) != len(EXPECTED) + 1:
        raise ValueError("Native Portuguese output is incomplete or contains unexpected records")
    summary = entries[-1]
    if summary != {"scope": "actual_java_jni_ort_cpu", "cases": 24, "checks": 179,
                   "status": "passed", "androidDeviceQualified": False}:
        raise ValueError("Actual JNI qualification did not finish every required check")
    records = {}
    for record in entries[:-1]:
        identity = (record.get("case"), record.get("voice"))
        if identity not in fixtures or identity in records:
            raise ValueError("Native Portuguese output contains an unexpected or duplicated identity")
        tokens, _ = fixtures[identity]
        filename = f"{identity[0]}-voice-{identity[1]}.wav"
        frames, durations = record.get("frames"), record.get("durations")
        if (record.get("file") != filename or record.get("tokens") != len(tokens) or
                type(frames) is not int or not 0 < frames <= 3000 * 256 or
                not isinstance(durations, list) or len(durations) != len(tokens) or
                any(type(value) is not int or not 0 <= value <= 400 for value in durations) or
                any(duration == 0 for token, duration in zip(tokens, durations) if token >= 17) or
                record.get("durationFrames") != sum(durations) or sum(durations) * 256 != frames):
            raise ValueError("Native Portuguese output does not preserve its actual model duration domain")
        gain, micros = record.get("gain"), record.get("inferenceMicros")
        if (not isinstance(gain, (int, float)) or not math.isfinite(gain) or not 0 < gain <= 1 or
                type(micros) is not int or micros < 0):
            raise ValueError("Invalid native Portuguese gain or inference observation")
        path = verify(audio_directory / filename, 44 + frames * 2, record.get("sha256"))
        with wave.open(str(path), "rb") as audio:
            if (audio.getnchannels(), audio.getsampwidth(), audio.getframerate(), audio.getnframes(), audio.getcomptype()) != (
                    1, 2, 24000, frames, "NONE"):
                raise ValueError("Native Portuguese WAV does not preserve its PCM sample domain")
            if not any(audio.readframes(frames)):
                raise ValueError("Native Portuguese WAV is silent")
        records[identity] = record
    if set(records) != EXPECTED or {path.name for path in audio_directory.iterdir()} != {record["file"] for record in records.values()}:
        raise ValueError("Native Portuguese WAV identities are incomplete or unexpected")
    for base in CONTROLS:
        for voice in (0, 1):
            if records[(base + "_baseline", voice)]["durations"] != records[(base + "_candidate", voice)]["durations"]:
                raise ValueError("Unchanged Portuguese control plans changed their predicted durations")
    for base in BASES:
        for arm in ("baseline", "candidate"):
            if records[(base + "_" + arm, 0)]["sha256"] == records[(base + "_" + arm, 1)]["sha256"]:
                raise ValueError("The two actual Portuguese voice outputs are identical")
    return entries[:-1], summary


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--native-library-dir", type=Path, required=True)
    parser.add_argument("--ort", type=Path, required=True)
    parser.add_argument("--jdk", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True, help="New evidence directory; existing directories are rejected")
    parser.add_argument("--model", type=Path, help="Previously downloaded pinned model; otherwise download the immutable revision")
    parser.add_argument("--model-family", choices=tuple(MODELS), default="legacy", help="Select the exact legacy F3/M1 or v2 F07/M02 model pin")
    args = parser.parse_args()
    selected_model = MODELS[args.model_family]
    if args.output.exists() or args.output.is_symlink():
        raise ValueError("Native Portuguese evidence output must be a new directory")
    library = args.native_library_dir / "libtimed_kokoro.so"
    if library.is_symlink() or not library.is_file():
        raise ValueError("The built production JNI library is required")
    library = library.resolve()
    ort = verify(args.ort / "lib/libonnxruntime.so", ORT_BYTES, ORT_SHA256)
    if (args.ort / "VERSION_NUMBER").read_text().strip() != ORT_VERSION:
        raise ValueError("The production ONNX Runtime version differs from the pinned CPU runtime")
    fixtures = read_fixture(FIXTURE)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    stage = Path(tempfile.mkdtemp(prefix=args.output.name + ".", dir=args.output.parent)).resolve()
    receipt = {
        "schema": "portuguese-native-speech-validation-v1",
        "scope": "actual production Java/JNI CPU inference; no Android device or accent listening qualification",
        "status": "RUNNING",
        "model": selected_model,
        "modelFamily": args.model_family,
        "voices": ["F3", "M1"] if args.model_family == "legacy" else ["F07", "M02"],
        "prosody": "neutral native model pitch; v2 learned wave heads enabled; external publisher question-rise/boost not applied",
        "runtime": {"version": ORT_VERSION, "sha256": ORT_SHA256, "bytes": ORT_BYTES,
                    "publisherArchiveSha256": ORT_ARCHIVE_SHA256, "provider": "CPUExecutionProvider"},
        "nativeLibrarySha256": digest(library),
        "toolchainSha256": {name: digest(args.jdk / "bin" / name) for name in ("java", "javac")},
        "jdkReleaseSha256": digest(args.jdk / "release"),
        "sourceSha256": {str(path.relative_to(ROOT)): digest(path) for path in SOURCES},
        "fixtureSha256": digest(FIXTURE),
        "frontendControls": {"changed": [base for base in BASES if base not in CONTROLS],
                             "unchanged": list(CONTROLS), "bothVoices": [0, 1]},
        "controlPcmExpectation": "The model vocoder samples noise. Unchanged plans must preserve all token durations; PCM hashes need not match.",
        "compileExit": None,
        "nativeExit": None,
    }
    temporary_model = stage / "model.onnx"
    try:
        model = verify(args.model, selected_model["bytes"], selected_model["sha256"]) if args.model else download_model(temporary_model, selected_model)
        classes = stage / "classes"
        classes.mkdir()
        with (stage / "javac.log").open("w") as log:
            result = subprocess.run([str(args.jdk / "bin/javac"), "-d", str(classes), str(SOURCES[0]), str(SOURCES[1])],
                                    stdout=log, stderr=subprocess.STDOUT, timeout=60)
        receipt["compileExit"] = result.returncode
        if result.returncode:
            raise RuntimeError("Portuguese JNI integration sources did not compile; inspect javac.log")
        environment = os.environ.copy()
        environment["LD_LIBRARY_PATH"] = str(ort.parent) + os.pathsep + environment.get("LD_LIBRARY_PATH", "")
        command = [str(args.jdk / "bin/java"), "-Xcheck:jni", "-Xmx256m", "-Djava.library.path=" + str(library.parent),
                   "-cp", str(classes), "dev.melo.kokoro.TinyVocaPortugueseHostIntegration", str(model), str(FIXTURE), str(stage / "audio")]
        with (stage / "native.jsonl").open("w") as output, (stage / "native.log").open("w") as error:
            result = subprocess.run(command, stdout=output, stderr=error, env=environment, timeout=120)
        receipt["nativeExit"] = result.returncode
        if result.returncode:
            raise RuntimeError("Actual Portuguese JNI qualification failed; inspect native.log")
        if (stage / "native.log").read_text().strip():
            raise RuntimeError("Actual Portuguese JNI emitted unexpected diagnostics; inspect native.log")
        records, summary = validate_results((stage / "native.jsonl").read_text(), stage / "audio", fixtures)
        receipt["records"], receipt["summary"] = records, summary
        receipt["status"] = "COMPLETE"
    finally:
        temporary_model.unlink(missing_ok=True)
        receipt["sourceMismatches"] = [str(path.relative_to(ROOT)) for path in SOURCES
                                      if digest(path) != receipt["sourceSha256"][str(path.relative_to(ROOT))]]
        receipt["nativeLibraryChanged"] = digest(library) != receipt["nativeLibrarySha256"]
        if receipt["status"] != "COMPLETE" or receipt["sourceMismatches"] or receipt["nativeLibraryChanged"]:
            receipt["status"] = "FAILED"
        (stage / "source-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
        stage.rename(args.output)
    if receipt["status"] != "COMPLETE":
        raise RuntimeError("Portuguese qualification inputs changed while execution was in progress")
    print(json.dumps({"execution": receipt["status"], **receipt["summary"]}))


if __name__ == "__main__":
    main()

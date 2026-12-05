#!/usr/bin/env python3
"""Exercise the production CTC JNI library against pinned, independently transcribed audio."""

import argparse
import json
import os
from pathlib import Path
import subprocess

from prepare_pocket_alignment_inputs import MANIFEST, ROOT, digest, verified


def generated_fixtures(directory):
    # Importing the capture contract performs no SDK work or network access.
    import capture_pocket_alignment_fixtures as capture

    manifest = directory / "manifest.json"
    if not manifest.is_file() or manifest.is_symlink() or manifest.stat().st_size > 128 * 1024:
        raise ValueError("Missing or oversized Pocket audio capture manifest")
    return capture.validate_manifest(directory, json.loads(manifest.read_text()))


def validate_acoustic_receipt(acoustic, expected_audio, model_sha256, vocabulary_sha256):
    observations = acoustic.get("records", [])
    if (len(observations) != len(expected_audio) or
            {record["wav"]: record["wavSha256"] for record in observations} != expected_audio or
            any(record["result"]["status"] != "ALIGNED" for record in observations) or
            acoustic.get("modelSha256") != model_sha256 or
            acoustic.get("vocabularySha256") != vocabulary_sha256):
        raise RuntimeError("Native output did not retain every verified input identity and alignment")
    rolling = acoustic.get("rollingNeighborhoods", [])
    shifts_by_source = {name: set() for name in expected_audio}
    identities = set()
    if not isinstance(rolling, list) or not rolling:
        raise RuntimeError("Native output omitted known-source rolling-window qualification")
    for window in rolling:
        try:
            source = window["sourceWav"]
            start, end = window["sourceStartFrame"], window["sourceEndFrame"]
            first, last = window["firstRequiredSourceWord"], window["endRequiredSourceWord"]
            words, shift = window["knownSourceWords"], window["windowShiftFrames"]
            result = window["result"]
            rate = result["inputRate"]
            integers = (start, end, first, last, words, shift, rate, result["inputFrames"])
            identity = (source, first, last, shift)
            if (source not in expected_audio or any(type(value) is not int for value in integers) or
                    start < 0 or end <= start or first < 1 or last - first < 2 or
                    words != last - first + 2 or words > 8 or rate not in (16000, 24000) or
                    abs(shift) != rate // 50 or result["inputFrames"] != end - start or
                    result["inputFrames"] > rate * 8 or result.get("status") != "ALIGNED" or
                    identity in identities):
                raise RuntimeError("Native output has invalid or duplicated known-source rolling evidence")
            identities.add(identity)
            shifts_by_source[source].add(-1 if shift < 0 else 1)
        except (KeyError, TypeError, AttributeError) as failure:
            raise RuntimeError("Native output has malformed known-source rolling evidence") from failure
    if any(shifts != {-1, 1} for shifts in shifts_by_source.values()):
        raise RuntimeError("Native output did not qualify both edge perturbations for every source")
    projection = acoustic.get("sourceDomainProjection", [])
    if len(projection) != 1 or projection[0].get("basis") != "PAIRED_ANALYSIS_PCM" or projection[0].get("modelEmissionsCompared") is not False:
        raise RuntimeError("Native output did not retain the paired analysis PCM projection evidence")
    checks = ("exactTokenProjection", "exactDisplayedWordProjection", "missingScalingRejected",
              "analysisDomainClippingRejected", "doubleScalingRejected")
    if any(projection[0].get(key) is not True for key in checks):
        raise RuntimeError("Native output did not prove exact original-domain projection and negative controls")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inputs", type=Path, required=True)
    parser.add_argument("--native-library-dir", type=Path, required=True)
    parser.add_argument("--ort", type=Path, required=True)
    parser.add_argument("--jdk", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--generated-audio", type=Path, help="Also align the actual pinned Pocket SDK's fixed public source phrases")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    # A rejected prerequisite must not leave an older COMPLETE result in a reused directory.
    for name in ("source-receipt.json", "acoustic-receipt.json"):
        (args.output / name).unlink(missing_ok=True)
    spec = json.loads(MANIFEST.read_text())
    library = args.native_library_dir.resolve() / "libtimed_kokoro.so"
    resampler = args.native_library_dir.resolve() / "pocket_resample_fixture"
    ort = args.ort.resolve() / "lib/libonnxruntime.so"
    if not library.is_file() or not ort.is_file() or not resampler.is_file():
        raise ValueError("The built production JNI, host resampling fixture and pinned ONNX runtime libraries are required")
    for model in spec["models"]["files"]:
        if not verified(args.inputs / "model" / model["name"], model["bytes"], model["sha256"]):
            raise ValueError("Native test model does not match the production manifest")
    fixture_args = []
    expected_audio = {}
    reference_origins = {}
    for language in spec["dataset"]["languages"]:
        for record in language["recordings"]:
            wav = (args.inputs / "fixtures" / record["file"]).resolve()
            if not verified(wav, record["bytes"], record["sha256"]):
                raise ValueError("Native test audio does not match the publisher fixture")
            fixture_args.extend([language["language"], str(wav), record["text"]])
            expected_audio[wav.name] = record["sha256"]
            reference_origins[wav.name] = "FLEURS publisher transcript"
    generated = generated_fixtures(args.generated_audio) if args.generated_audio else []
    for record in generated:
        wav = (args.generated_audio / record["file"]).resolve()
        if wav.name in expected_audio:
            raise ValueError("Generated and publisher fixture identities overlap")
        fixture_args.extend([record["language"], str(wav), record["text"]])
        expected_audio[wav.name] = record["sha256"]
        reference_origins[wav.name] = "Fixed source phrase supplied to the real Pocket SDK"
    java = ROOT / "local-kokoro-runtime/src/main/java/dev/melo/kokoro/PocketForcedAlignment.java"
    test = ROOT / "local-kokoro-runtime/src/test/java/dev/melo/kokoro/PocketForcedAlignmentNativeIntegration.java"
    sources = [java, test]
    sources += [ROOT / "local-kokoro-runtime/src/main/cpp" / name for name in [
        "pocket_forced_alignment.cpp", "pocket_ctc_alignment.h", "pocket_ctc_alignment_test.cpp", "pocket_resample_fixture.cpp",
        "streaming_asr_dependencies.json", "CMakeLists.txt"
    ]]
    sources += [Path(__file__).resolve(), ROOT / "scripts/prepare_pocket_alignment_inputs.py"]
    if generated:
        sources += [ROOT / "scripts/capture_pocket_alignment_fixtures.py", ROOT / "scripts/smoke_mediapipe_speech.py"]
    classes = args.output.resolve() / "classes"
    classes.mkdir(exist_ok=True)
    environment = os.environ.copy()
    environment["LD_LIBRARY_PATH"] = str(ort.parent) + ":" + environment.get("LD_LIBRARY_PATH", "")
    receipt = {
        "scope": "real CPU production JNI and verified reference PCM; no Android or annotated boundary-accuracy qualification",
        "status": "RUNNING",
        "source_sha256": {str(path.relative_to(ROOT)): digest(path) for path in sources},
        "inputs_manifest_sha256": digest(MANIFEST),
        "native_library_sha256": digest(library),
        "resample_fixture_sha256": digest(resampler),
        "resampling_contract": {"input_rate": 24000, "analysis_rate": 16000, "cutoff_hz": 7920,
                                "filter_zeros": 6, "flush": True, "encoding": "float32LE",
                                "dependency": "kaldi-native-fbank-core from streaming_asr_dependencies.json",
                                "model_emissions_compared": False},
        "ort_library_sha256": digest(ort),
        "reference_count": len(fixture_args) // 3,
        "publisher_reference_count": sum(len(language["recordings"]) for language in spec["dataset"]["languages"]),
        "pocket_generated_reference_count": len(generated),
        "generated_manifest_sha256": digest(args.generated_audio / "manifest.json") if generated else None,
        "reference_origins": reference_origins,
        "audio_sha256": expected_audio,
        "languages": [language["language"] for language in spec["dataset"]["languages"]],
        "compile_exit": None,
        "native_exit": None
    }
    try:
        with (args.output / "javac.log").open("w") as log:
            compilation = subprocess.run([str(args.jdk / "bin/javac"), "-d", str(classes), str(java), str(test)],
                                         stdout=log, stderr=subprocess.STDOUT, timeout=60)
        receipt["compile_exit"] = compilation.returncode
        if compilation.returncode:
            raise RuntimeError("Acoustic JNI integration source did not compile; inspect javac.log")
        command = [str(args.jdk / "bin/java"), "-Xcheck:jni", "-Xmx384m", "-Djava.library.path=" + str(library.parent),
                   "-Dpocket.alignment.resampleFixture=" + str(resampler),
                   "-cp", str(classes), "dev.melo.kokoro.PocketForcedAlignmentNativeIntegration",
                   str((args.inputs / "model/model.int8.onnx").resolve()), str((args.inputs / "model/tokens.txt").resolve()),
                   str((args.output / "acoustic-receipt.json").resolve()), *fixture_args]
        with (args.output / "native.log").open("w") as log:
            result = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, env=environment, timeout=360)
        receipt["native_exit"] = result.returncode
        print((args.output / "native.log").read_text(), end="")
        if result.returncode:
            raise RuntimeError("Acoustic JNI regression failed; inspect native.log and acoustic-receipt.json")
        acoustic = json.loads((args.output / "acoustic-receipt.json").read_text())
        validate_acoustic_receipt(acoustic, expected_audio, spec["models"]["files"][0]["sha256"], spec["models"]["files"][1]["sha256"])
        projection = acoustic["sourceDomainProjection"][0]
        for key, name in [("inputPcmSha256", "comparison-24k.f32"), ("analysisPcmSha256", "comparison-analysis16k.f32")]:
            if projection.get(key) != digest(args.output / name):
                raise RuntimeError("Paired analysis PCM evidence changed after native execution")
        receipt["status"] = "COMPLETE"
    finally:
        receipt["source_mismatches"] = [str(path.relative_to(ROOT)) for path in sources if digest(path) != receipt["source_sha256"][str(path.relative_to(ROOT))]]
        if receipt["status"] != "COMPLETE" or receipt["source_mismatches"]:
            receipt["status"] = "FAILED"
        (args.output / "source-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    if receipt["source_mismatches"]:
        raise RuntimeError("Native regression source changed while the test was running")


if __name__ == "__main__":
    main()

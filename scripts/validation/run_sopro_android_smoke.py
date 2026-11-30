#!/usr/bin/env python3
"""Run the real Sopro CPU audition on an explicitly selected local Android device.

Requires already-installed matching debug target/test APKs, verified candidate
assets, and an authorized reference. Never downloads or uploads audio.
"""
import argparse
import array
import hashlib
import json
import math
from pathlib import Path
import re
import shlex
import subprocess
import sys
import uuid
import wave

import prepare_sopro_litert_android as assets

CASE_IDS = ("short", "regional", "conversation", "streaming")
TEST = ("dev.chungjungsoo.gptmobile.data.voice.SoproAndroidAuditionSmokeTest"
        "#verifiedCpuModelProducesFixedPortugueseAuditions")


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read_pcm(path, minimum, maximum):
    if path.is_symlink() or not path.is_file() or path.stat().st_size > maximum * 2 + 65536:
        raise ValueError("Invalid or oversized PCM WAV")
    with wave.open(str(path), "rb") as wav:
        frames = wav.getnframes()
        if (wav.getnchannels(), wav.getsampwidth(), wav.getframerate(), wav.getcomptype()) != (1, 2, 24000, "NONE"):
            raise ValueError("Expected mono 24 kHz PCM16 WAV")
        if not minimum <= frames <= maximum:
            raise ValueError("WAV duration outside the expected range")
        samples = array.array("h", wav.readframes(frames))
    if sys.byteorder != "little":
        samples.byteswap()
    if len(samples) != frames or max(samples) == min(samples):
        raise ValueError("Truncated or constant PCM")
    return samples


def measure_exported_pcm(pcm):
    """Independent observations on exactly the exported signed PCM16 samples."""
    frames = len(pcm)
    if not 1 <= frames <= 720000:
        raise ValueError("Invalid exported frame count")
    scale = 32768
    peak = max(abs(sample) for sample in pcm) / scale
    mean = sum(pcm) / frames / scale
    power = sum(sample * sample for sample in pcm) / frames / (scale * scale)
    ac = math.sqrt(max(0., power - mean * mean))
    if peak >= 1 or ac < 1e-5:
        raise ValueError("Invalid exported signal")
    jump = max((abs(pcm[i] - pcm[i - 1]) for i in range(1, frames)), default=0) / scale
    voiced = False
    pending = total = longest = 0
    for start in range(0, frames, 480):
        block = pcm[start:start + 480]
        quiet = math.sqrt(sum(sample * sample for sample in block) / len(block)) / scale < .00316227766
        if quiet:
            if voiced:
                pending += len(block)
        else:
            if voiced:
                total += pending
                longest = max(longest, pending)
            voiced = True
            pending = 0
    return {
        "rms": math.sqrt(power), "ac_rms": ac, "dc": mean, "peak": peak,
        "max_sample_jump": jump,
        "near_clipped_frames": sum(abs(sample) / scale >= .999 for sample in pcm),
        "internal_quiet_frames": total,
        "longest_internal_quiet_frames": longest,
    }


def validate_receipt(output, run_id, commit, reference_hash):
    receipt = json.loads((output / "receipt.json").read_text(encoding="utf-8"))
    expected = {
        "schema": "sopro-android-audition-smoke-v2",
        "signal_domain": "exported_pcm16",
        "scope": "actual_android_candidate_cpu_inference",
        "status": "PASSED",
        "run_id": run_id,
        "app_commit": commit,
        "model_revision": assets.REVISION,
        "expected_asset_bytes": 474013319,
        "reference_sha256": reference_hash,
        "asset_integrity": "VERIFIED",
        "requested_backend": "CPU",
        "kernel_placement": "NOT_MEASURED",
        "physical_playback": "NOT_TESTED",
        "translation": "NOT_TESTED",
        "word_alignment": "NOT_TESTED",
        "native_listener": "NOT_TESTED",
        "sample_rate_hz": 24000,
        "model_retired": True,
    }
    for key, value in expected.items():
        if type(receipt.get(key)) is not type(value) or receipt[key] != value:
            raise ValueError("Receipt identity or qualification mismatch: " + key)
    cases = receipt.get("cases")
    if not isinstance(cases, list) or [case.get("id") for case in cases] != list(CASE_IDS):
        raise ValueError("Incomplete or unexpected audition cases")
    for case in cases:
        name = case["id"] + ".wav"
        path = output / name
        if case.get("file") != name or path.is_symlink() or not path.is_file():
            raise ValueError("Unexpected or missing audition WAV")
        frames = case.get("frames")
        elapsed = case.get("elapsed_ms")
        first = case.get("first_pcm_ms")
        if any(type(value) is not int for value in (frames, elapsed, first)):
            raise ValueError("Invalid frame or timing measurement")
        if not 1 <= frames <= 720000 or not 0 <= first <= elapsed:
            raise ValueError("Frame or timing measurement outside expected bounds")
        if path.stat().st_size != 44 + frames * 2 or case.get("bytes") != path.stat().st_size or case.get("sha256") != sha256(path):
            raise ValueError("WAV size or digest mismatch")
        pcm = read_pcm(path, frames, frames)
        for key in ("rms", "ac_rms", "dc", "peak", "max_sample_jump", "real_time_factor"):
            value = case.get(key)
            if type(value) not in (int, float) or not math.isfinite(value):
                raise ValueError("Invalid signal measurement: " + key)
        if not 1e-5 <= case["ac_rms"] <= 1 or not 0 < case["peak"] < 1:
            raise ValueError("Invalid measured waveform")
        if not math.isclose(case["real_time_factor"], elapsed * 24 / frames, rel_tol=1e-9, abs_tol=1e-9):
            raise ValueError("Inconsistent real-time factor")
        if case.get("duration_ms") != frames * 1000 // 24000:
            raise ValueError("Inconsistent duration")
        traces = case.get("segment_trace")
        if not isinstance(traces, list) or not traces or len(traces) > 64:
            raise ValueError("Missing or oversized synthesis segment trace")
        for index, trace in enumerate(traces):
            integer_fields = (
                "segment_index", "text_token_count", "generated_token_count",
                "acoustic_frame_capacity", "acoustic_valid_frames",
                "vocoder_mel_frames", "output_frames",
            )
            if any(type(trace.get(field)) is not int for field in integer_fields):
                raise ValueError("Invalid synthesis trace integer")
            generated = trace["generated_token_count"]
            valid = 938 + 4 * generated
            mel_frames = 32 + 4 * generated
            expected_bucket = 2048 if generated <= 277 else 4096
            expected_vocoder = "OFFLINE" if mel_frames < 128 else "STREAMING"
            if (trace["segment_index"] != index or not 1 <= trace["text_token_count"] <= 127
                    or not 1 <= generated <= 704
                    or trace["acoustic_valid_frames"] != valid
                    or trace["acoustic_frame_capacity"] != expected_bucket
                    or trace["vocoder_mel_frames"] != mel_frames
                    or trace["vocoder_path"] != expected_vocoder
                    or not 1 <= trace["output_frames"] <= generated * 1024):
                raise ValueError("Synthesis trace violates the pinned Sopro frame contract")
        if case["id"] == "streaming" and not any(
                trace["vocoder_path"] == "STREAMING" and trace["generated_token_count"] >= 24
                for trace in traces):
            raise ValueError("Long audition did not execute the streaming vocoder path")
        observed = measure_exported_pcm(pcm)
        for key, value in observed.items():
            claimed = case.get(key)
            if type(value) is int:
                if type(claimed) is not int or claimed != value:
                    raise ValueError("Signal frame counts do not match exported PCM: " + key)
            elif not math.isclose(claimed, value, rel_tol=1e-8, abs_tol=1e-8):
                raise ValueError("Signal measurements do not match exported PCM: " + key)
    return receipt


def require_successful_instrumentation(log, exit_code):
    if exit_code != 0 or not re.search(rb"(?m)^OK \(1 test\)\r?$", log):
        raise RuntimeError("Instrumentation did not report one passing test with a successful exit")


class Device:
    def __init__(self, adb, serial, package):
        if not serial or serial.startswith("-"):
            raise ValueError("Specify the exact ADB device serial")
        if not re.fullmatch(r"[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+", package):
            raise ValueError("Invalid Android application ID")
        self.command = [adb, "-s", serial]
        self.package = package

    def shell(self, command, stdin=None, timeout=120):
        return subprocess.run(self.command + ["shell", "-T", command], stdin=stdin,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              check=True, timeout=timeout).stdout

    def private(self, *args, stdin=None, timeout=120):
        return self.shell(shlex.join(["run-as", self.package, *args]), stdin=stdin, timeout=timeout)

    def push_private(self, path, remote):
        self.private("mkdir", "-p", str(Path(remote).parent).replace("\\", "/"))
        with path.open("rb") as stream:
            self.private("sh", "-c", "umask 077; cat > " + shlex.quote(remote), stdin=stream, timeout=300)

    def pull_private(self, remote, output):
        # exec-out preserves binary WAV bytes without a terminal or newline conversion.
        result = subprocess.run(self.command + ["exec-out", shlex.join(["run-as", self.package, "cat", remote])],
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=120)
        output.write_bytes(result.stdout)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--package", default="dev.melo.gptmobile.improved")
    parser.add_argument("--runner", help="Override the matching test APK instrumentation component")
    parser.add_argument("--asset-dir", required=True, type=Path)
    parser.add_argument("--reference", required=True, type=Path)
    parser.add_argument("--reference-authorized", action="store_true", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}", args.commit):
        parser.error("--commit must identify the exact APK source commit")
    runner = args.runner or args.package + ".test/androidx.test.runner.AndroidJUnitRunner"
    if not re.fullmatch(r"[A-Za-z0-9_.]+/[A-Za-z0-9_.]+", runner):
        parser.error("Invalid instrumentation component")
    manifest = assets.validate_manifest(json.loads(assets.MANIFEST.read_text(encoding="utf-8")))
    for entry in manifest:
        assets.stage(args.asset_dir, entry, download=False)
    if args.reference.stat().st_size > 1048576:
        parser.error("Reference exceeds the device WAV import limit")
    read_pcm(args.reference, 240000, 480000)
    reference_hash = sha256(args.reference)
    device = Device(args.adb, args.serial, args.package)
    device.private("id")
    run_id = str(uuid.uuid4())
    input_dir = "cache/sopro-smoke-input/" + run_id
    result_dir = "files/sopro-smoke/" + run_id
    args.output.mkdir(parents=True, exist_ok=False)
    (args.output / "request.json").write_text(json.dumps({
        "run_id": run_id, "app_commit": args.commit, "model_revision": assets.REVISION,
        "reference_sha256": reference_hash, "requested_backend": "CPU",
    }, indent=2) + "\n", encoding="utf-8")
    device.private("mkdir", "-p", "cache/sopro-smoke-input")
    device.private("mkdir", input_dir)
    safe_cleanup = True
    try:
        for entry in manifest:
            path = assets.destination(args.asset_dir, entry["file"])
            device.push_private(path, input_dir + "/" + entry["file"])
        device.push_private(args.reference, input_dir + "/reference.wav")
        command = ["am", "instrument", "-w", "-r", "-e", "class", TEST,
                   "-e", "soproSmokeRunId", run_id,
                   "-e", "soproSmokeCommit", args.commit,
                   "-e", "soproSmokeReferenceAuthorized", "true",
                   "-e", "soproSmokeReferenceSha256", reference_hash, runner]
        safe_cleanup = False
        exit_code = 0
        try:
            log = device.shell(shlex.join(command), timeout=1900)
            safe_cleanup = True
        except subprocess.CalledProcessError as error:
            log = error.stdout or b""
            exit_code = error.returncode
            # A failed transport/command does not prove the native owner
            # has retired. Retain private inputs just as on a timeout.
        except subprocess.TimeoutExpired as error:
            (args.output / "instrumentation.log").write_bytes(error.stdout or b"")
            raise RuntimeError("Device test timed out; private inputs retained until the native owner retires") from error
        (args.output / "instrumentation.log").write_bytes(log)
        device.pull_private(result_dir + "/receipt.json", args.output / "receipt.json")
        receipt = json.loads((args.output / "receipt.json").read_text(encoding="utf-8"))
        # Read only fixed names; partial failures retain their available local evidence.
        observed = {case.get("id") for case in receipt.get("cases", [])}
        for case in CASE_IDS:
            if case in observed:
                device.pull_private(result_dir + "/" + case + ".wav", args.output / (case + ".wav"))
        validate_receipt(args.output, run_id, args.commit, reference_hash)
        require_successful_instrumentation(log, exit_code)
        print("Three actual Android CPU audition WAVs verified. Accent, listening, playback and translation remain untested.")
    finally:
        if safe_cleanup:
            device.private("rm", "-rf", input_dir)
        print("Device evidence directory: " + result_dir)


if __name__ == "__main__":
    main()

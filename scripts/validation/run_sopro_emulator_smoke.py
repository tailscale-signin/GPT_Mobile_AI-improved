#!/usr/bin/env python3
"""Run the exact minified Android Sopro audition on a disposable x86-64 emulator.

No human recordings or user-provided audio are accepted. Only a local, synthetic
eSpeak NG reference is generated. WAVs are checked in a temporary directory;
only bounded receipts and logs belong in the CI evidence directory.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
import uuid
import wave

import prepare_sopro_litert_android as assets
import run_sopro_android_smoke as smoke

PACKAGE = "dev.melo.gptmobile.improved.nativesmoke"
RUNNER = PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"
REFERENCE_TEXT = (
    "Hoje é um dia bonito. Vamos conversar em português. "
    "Amanhã vamos passear pela cidade e visitar os nossos amigos. "
    "À tarde vamos tomar um café e falar sobre a viagem. "
    "O mar está calmo e o céu está azul."
)


def synthetic_reference(directory):
    original = directory / "espeak.wav"
    output = directory / "reference.wav"
    subprocess.run(["espeak-ng", "-v", "pt", "-s", "150", "-w", str(original),
                    REFERENCE_TEXT], check=True, timeout=30)
    # Resample and cap at 15 seconds. Never pad an inadequate fixture with silence.
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-i", str(original),
                    "-t", "15", "-ar", "24000", "-ac", "1", "-c:a", "pcm_s16le",
                    str(output)], check=True, timeout=30)
    smoke.read_pcm(output, 240000, 480000)
    with wave.open(str(output), "rb") as data:
        count = data.getnframes()
    return output, {
        "kind": "SYNTHETIC_CI",
        "generator": subprocess.check_output(["espeak-ng", "--version"], text=True).strip(),
        "voice": "pt",
        "frames": count,
        "sha256": smoke.sha256(output),
    }


def verify_apks(directory, commit):
    manifest_file = directory / "manifest.json"
    if not manifest_file.is_file() or manifest_file.is_symlink() or manifest_file.stat().st_size > 65536:
        raise ValueError("Missing APK manifest")
    manifest = json.loads(manifest_file.read_text(encoding="utf-8"))
    if manifest.get("schema") != "native-smoke-apks-v1" or manifest.get("source_revision") != commit:
        raise ValueError("APK checkout identity mismatch")
    apks = manifest.get("apks", {})
    if set(apks) != {"app-x86_64.apk", "test.apk"}:
        raise ValueError("Expected one matching minified x86-64 APK pair")
    for name, entry in apks.items():
        file = directory / name
        if (file.is_symlink() or not file.is_file() or type(entry.get("bytes")) is not int
                or file.stat().st_size != entry["bytes"] or smoke.sha256(file) != entry.get("sha256")):
            raise ValueError("APK size or digest mismatch: " + name)
    return manifest


def require_emulator(serial, adb):
    if not re.fullmatch(r"emulator-[0-9]+", serial):
        raise ValueError("Only an explicit disposable emulator serial is accepted")
    command = [adb, "-s", serial]
    for prop, expected in (("ro.kernel.qemu", "1"), ("ro.product.cpu.abi", "x86_64")):
        value = subprocess.check_output(command + ["shell", "getprop", prop], text=True, timeout=15).strip()
        if value != expected:
            raise ValueError("Sopro CI requires a disposable x86-64 emulator")
    return command


def write_json(path, data):
    path.write_text(json.dumps(data, indent=2, allow_nan=False) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk-dir", type=Path, required=True)
    parser.add_argument("--asset-dir", type=Path, required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}", args.commit):
        parser.error("Expected exact checked-out source commit")
    apks = verify_apks(args.apk_dir, args.commit)
    entries = assets.validate_manifest(json.loads(assets.MANIFEST.read_text(encoding="utf-8")))
    for entry in entries:
        assets.stage(args.asset_dir, entry, download=False)
    adb = require_emulator(args.serial, args.adb)
    args.output.mkdir(parents=True, exist_ok=True)
    run_id = str(uuid.uuid4())
    remote = "/data/local/tmp/sopro-smoke/" + run_id
    request = {"schema": "sopro-emulator-request-v1", "run_id": run_id,
               "app_commit": args.commit, "apks": apks,
               "model_revision": assets.REVISION, "status": "STARTED"}

    def run(*parts, timeout=120, check=True):
        return subprocess.run(adb + list(parts), stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              timeout=timeout, check=check)

    def shell(*parts, timeout=120, check=True):
        return run("shell", "-T", shlex.join(parts), timeout=timeout, check=check)

    with tempfile.TemporaryDirectory(prefix="sopro-emulator-") as folder:
        private = Path(folder)
        reference, reference_info = synthetic_reference(private)
        request["reference"] = reference_info
        write_json(args.output / "request.json", request)
        cleanup_allowed = True
        try:
            for name in ("app-x86_64.apk", "test.apk"):
                run("install", "-r", str(args.apk_dir / name), timeout=300)
            shell("mkdir", "-p", remote + "/input", remote + "/output")
            for entry in entries:
                name = entry["file"]
                target = remote + "/input/" + name
                shell("mkdir", "-p", str(Path(target).parent))
                run("push", str(assets.destination(args.asset_dir, name)), target, timeout=300)
            run("push", str(reference), remote + "/input/reference.wav", timeout=60)
            cleanup_allowed = False
            command = ("am", "instrument", "-w", "-r", "-e", "class", smoke.TEST,
                       "-e", "soproSmokeRunId", run_id, "-e", "soproSmokeCommit", args.commit,
                       "-e", "soproSmokeReferenceAuthorized", "true",
                       "-e", "soproSmokeShellSynthetic", "true",
                       "-e", "soproSmokeReferenceSha256", reference_info["sha256"], RUNNER)
            try:
                process = shell(*command, timeout=1900, check=False)
                log = process.stdout
                exit_code = process.returncode
            except subprocess.TimeoutExpired as exc:
                (args.output / "instrumentation.log").write_bytes(exc.stdout or b"")
                raise RuntimeError("Sopro instrumentation timed out; no qualification") from exc
            (args.output / "instrumentation.log").write_bytes(log)
            receipt_path = private / "receipt.json"
            pull = run("pull", remote + "/output/receipt.json", str(receipt_path), check=False)
            if pull.returncode != 0 or not receipt_path.is_file() or receipt_path.stat().st_size > 65536:
                raise RuntimeError("Missing bounded Android receipt")
            receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
            write_json(args.output / "receipt.json", receipt)
            if receipt.get("reference_kind") != "SYNTHETIC_CI" or receipt.get("abi") != "x86_64":
                raise ValueError("Wrong synthetic emulator evidence identity")
            smoke.require_successful_instrumentation(log, exit_code)
            for name in smoke.CASE_IDS:
                run("pull", remote + "/output/" + name + ".wav", str(private / (name + ".wav")))
            smoke.validate_receipt(private, run_id, args.commit, reference_info["sha256"])
            cleanup_allowed = True
            request["status"] = "PASSED"
            write_json(args.output / "request.json", request)
            print("Three actual minified Android emulator Sopro auditions verified. No listening or handset qualification.")
        except Exception as exc:
            request["status"] = "FAILED"
            request["failure_type"] = type(exc).__name__
            write_json(args.output / "request.json", request)
            raise
        finally:
            # Only clean our own staging directory after the native owner has
            # ended or before instrumentation began. Failed emulators are disposable.
            if cleanup_allowed:
                shell("rm", "-rf", remote, check=False)


if __name__ == "__main__":
    main()

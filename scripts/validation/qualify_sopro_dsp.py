#!/usr/bin/env python3
"""Compare production Kotlin Sopro DSP with the publisher's NumPy host_dsp contract."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

import numpy as np
import prepare_sopro_litert_android as assets

ROOT = Path(__file__).resolve().parents[2]
VOICE = ROOT / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice"
SOURCES = (
    VOICE / "SoproReferenceFft.kt",
    VOICE / "SoproReferenceDsp.kt",
    VOICE / "SoproPcmPostprocess.kt",
    VOICE / "SoproHostContract.kt",
    VOICE / "SoproVocoderHost.kt",
    ROOT / "scripts/validation/SoproDspOracle.kt",
)
CONSTANTS = "host_assets/dsp_constants_fp32.bin"
CONSTANTS_BYTES = 446224
CONSTANTS_SHA256 = "d52b5b6dacba6ba21a6e0d44578575211f13d0711bbebeb5c06e0c6656ede574"
TOLERANCES = {
    "wav16": (2e-5, 2e-6),
    "speaker": (2e-3, 2e-4),
    "semantic": (2e-3, 2e-4),
    "acoustic": (1e-2, 5e-4),
    "postprocess": (2e-5, 2e-6),
}


def sha(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def constants(raw):
    def floats(offset, count):
        return np.frombuffer(raw, dtype="<f4", count=count, offset=offset).copy()
    return {
        "speaker_window": floats(0, 400),
        "speaker_melbank": floats(1_600, 513 * 80).reshape(513, 80),
        "semantic_window": floats(165_760, 400),
        "semantic_melbank": floats(167_360, 201 * 80).reshape(201, 80),
        "acoustic_window": floats(231_680, 1_024),
        "acoustic_melbank": floats(235_776, 513 * 100).reshape(513, 100),
        "resample_kernel": floats(445_120, 46).reshape(2, 23),
        "resample_width": np.frombuffer(raw, dtype="<i4", count=1, offset=445_312)[0],
        "mel_mean": floats(445_376, 100),
        "mel_std": floats(445_824, 100),
    }


def publisher_resample(x, c):
    x = np.asarray(x, dtype=np.float32).reshape(1, -1)
    width = int(c["resample_width"])
    kernel = c["resample_kernel"]
    if x.shape[-1] == 0:
        raise ValueError("Empty resample input")
    target = (2 * x.shape[-1] + 2) // 3
    phase_windows = (target + 1) // 2
    last_window_end = (phase_windows - 1) * 3 + kernel.shape[-1]
    required_right = max(0, last_window_end - x.shape[-1] - width)
    padded = np.pad(x, ((0, 0), (width, max(width + 3, required_right))))
    windows = np.lib.stride_tricks.sliding_window_view(padded, kernel.shape[-1], axis=-1)[:, ::3, :]
    y = np.einsum("btk,pk->btp", windows, kernel, optimize=True).reshape(x.shape[0], -1)
    return np.ascontiguousarray(y[:, :target], dtype=np.float32).reshape(-1)


def publisher_mel(wav, kind, c):
    x = np.asarray(wav, dtype=np.float32).reshape(1, -1)
    if kind == "speaker":
        nfft, hop, power = 1024, 160, 2
    elif kind == "semantic":
        nfft, hop, power = 400, 160, 2
    elif kind == "acoustic":
        nfft, hop, power = 1024, 256, 1
    else:
        raise ValueError(kind)
    frames = (x.shape[-1] + hop - 1) // hop
    if kind == "semantic":
        x = np.pad(x, ((0, 0), (0, nfft)))
    x = np.pad(x, ((0, 0), (nfft // 2, nfft // 2)), mode="reflect")
    blocks = np.lib.stride_tricks.sliding_window_view(x, nfft, axis=-1)[:, ::hop]
    window = c[kind + "_window"]
    if window.size < nfft:
        left = (nfft - window.size) // 2
        window = np.pad(window, (left, nfft - window.size - left))
    if kind == "acoustic":
        spectrum = np.fft.rfft(blocks * window, axis=-1, norm="forward") * np.float32(nfft)
    else:
        spectrum = np.fft.rfft(blocks * window, axis=-1)
    magnitude = np.abs(spectrum).astype(np.float32)
    if power == 2:
        magnitude = magnitude * magnitude
    mel = np.matmul(magnitude, c[kind + "_melbank"]).transpose(0, 2, 1)
    if kind == "speaker":
        z = np.log(np.maximum(mel, np.float32(1e-5)))
        delta = z - z.mean(axis=1, keepdims=True)
        result = delta / np.sqrt((delta * delta).mean(axis=1, keepdims=True) + np.float32(1e-5))
    elif kind == "semantic":
        z = np.log10(np.maximum(mel[:, :, :frames + 2], np.float32(1e-10)))
        result = (np.maximum(z, z.max(axis=(1, 2), keepdims=True) - np.float32(8)) + np.float32(4)) / np.float32(4)
    else:
        result = np.log(np.maximum(mel, np.float32(1e-7)))
    return np.ascontiguousarray(result.reshape(-1), dtype=np.float32)


def fixture():
    time = np.arange(240_000, dtype=np.float32) / np.float32(24_000)
    return (
        np.float32(.12) * np.sin(np.float32(2 * np.pi * 220) * time)
        + np.float32(.06) * np.sin(np.float32(2 * np.pi * 440) * time)
        + np.float32(.03) * np.sin(np.float32(2 * np.pi * 880) * time)
        + np.float32(.015) * np.sin(np.float32(2 * np.pi * 3_200) * time)
    ).astype(np.float32)


def postprocess_fixture():
    indices = np.arange(48_000, dtype=np.int64)
    time = indices.astype(np.float32) / np.float32(24_000)
    active = ((indices >= 12_000) & (indices < 21_600)) | ((indices >= 22_080) & (indices < 28_800))
    raw = np.zeros(48_000, dtype=np.float32)
    raw[active] = (
        np.float32(1.45) * np.sin(np.float32(2 * np.pi * 220) * time[active])
        + np.float32(.30) * np.sin(np.float32(2 * np.pi * 440) * time[active])
        + np.float32(.18) * np.sin(np.float32(2 * np.pi * 7_000) * time[active])
    ).astype(np.float32)
    return raw


def publisher_postprocess(raw, reference_level_db):
    x = np.asarray(raw, dtype=np.float32).reshape(-1)
    gain = 10.0 ** ((-23.0 - float(reference_level_db)) / 20.0)
    gained = x * np.float32(gain)

    def short_rms(wav):
        window = 240
        frames = wav.size // window
        rows = wav[:frames * window].reshape(frames, window)
        return np.sqrt(np.mean(rows * rows, axis=-1, dtype=np.float32)), window

    def threshold(rms):
        value = 10.0 ** (-45.0 / 20.0)
        if rms.size >= 30:
            value = max(value, float(np.quantile(rms, .1, method="linear")) * 10.0 ** (15.0 / 20.0))
        return value

    rms, window = short_rms(gained)
    onset = None
    if gained.size >= window * 6:
        above = (rms > threshold(rms)).astype(np.int32)
        hits = np.flatnonzero(np.lib.stride_tricks.sliding_window_view(above, 6).sum(axis=-1) >= 5)
        if hits.size:
            onset = int(hits[0]) * window
    cut = 0
    if onset is not None:
        cut = max(onset - 1_920, 0)
        cut = min(cut, max(0, onset - 480))
    leading = gained[cut:]
    rms, window = short_rms(leading)
    end = leading.size
    if leading.size >= window:
        above = np.flatnonzero(rms > threshold(rms))
        if above.size:
            end = min(leading.size, (int(above[-1]) + 1) * window + 7_200)
    trimmed = leading[:end]
    knee = np.float32(.9)
    magnitude = np.abs(trimmed)
    over = knee + np.float32(1 - knee) * np.tanh((magnitude - knee) / np.float32(1 - knee))
    limited = np.where(magnitude > knee, np.sign(trimmed) * over, trimmed).astype(np.float32)
    fade = 1_920
    if limited.size <= 2 * fade:
        return limited
    result = limited.copy()
    ramp = np.linspace(0, 1, fade, dtype=np.float32)
    result[-fade:] *= ramp[::-1]
    return result


def compare(name, expected, actual):
    if expected.shape != actual.shape:
        raise ValueError(f"{name} shape mismatch: {expected.shape} != {actual.shape}")
    delta = np.abs(expected.astype(np.float64) - actual.astype(np.float64))
    max_abs = float(delta.max(initial=0.0))
    rmse = float(np.sqrt(np.mean(delta * delta)))
    max_index = int(delta.argmax()) if delta.size else 0
    p99, p999, p9999 = (float(value) for value in np.quantile(delta, (.99, .999, .9999)))
    max_limit, rmse_limit = TOLERANCES[name]
    result = {
        "name": name,
        "elements": int(expected.size),
        "max_abs": max_abs,
        "rmse": rmse,
        "p99_abs": p99,
        "p999_abs": p999,
        "p9999_abs": p9999,
        "max_abs_index": max_index,
        "expected_at_max": float(expected.reshape(-1)[max_index]),
        "actual_at_max": float(actual.reshape(-1)[max_index]),
        "max_abs_limit": max_limit,
        "rmse_limit": rmse_limit,
        "passed": max_abs <= max_limit and rmse <= rmse_limit,
    }
    if name == "acoustic":
        result["max_abs_log_mel_db_equivalent"] = max_abs * (20.0 / np.log(10.0))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--asset-dir", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--kotlinc", default="kotlinc")
    parser.add_argument("--java", default="java")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    entries = assets.validate_manifest(json.loads(assets.MANIFEST.read_text(encoding="utf-8")))
    entry, = [item for item in entries if item["file"] == CONSTANTS]
    if (entry["bytes"], entry["sha256"]) != (CONSTANTS_BYTES, CONSTANTS_SHA256):
        raise ValueError("Manifest DSP constant identity mismatch")
    assets.stage(args.asset_dir, entry, download=False)
    constants_path = assets.destination(args.asset_dir, CONSTANTS)
    raw = constants_path.read_bytes()
    if len(raw) != CONSTANTS_BYTES or hashlib.sha256(raw).hexdigest() != CONSTANTS_SHA256:
        raise ValueError("Publisher DSP constants failed integrity verification")
    c = constants(raw)
    source_hashes = {str(path.relative_to(ROOT)): sha(path) for path in SOURCES}
    source_hashes[str(Path(__file__).resolve().relative_to(ROOT))] = sha(Path(__file__).resolve())
    receipt = {
        "schema": "sopro-dsp-parity-v1", "status": "FAILED",
        "scope": "production_kotlin_vs_publisher_numpy_host_dsp",
        "model_revision": assets.REVISION, "constants_sha256": CONSTANTS_SHA256,
        "numpy_version": np.__version__, "source_sha256": source_hashes,
        "physical_device": "NOT_TESTED", "speech_quality": "NOT_TESTED", "features": [],
    }
    try:
        pcm = fixture()
        raw_postprocess = postprocess_fixture()
        with tempfile.TemporaryDirectory(prefix="sopro-dsp-") as directory:
            work = Path(directory)
            pcm_path = work / "normalized_reference.f32"
            pcm.astype("<f4", copy=False).tofile(pcm_path)
            raw_path = work / "postprocess_input.f32"
            raw_postprocess.astype("<f4", copy=False).tofile(raw_path)
            jar = work / "oracle.jar"
            subprocess.run([args.kotlinc, *map(str, SOURCES), "-include-runtime", "-d", str(jar)],
                           check=True, timeout=180, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            subprocess.run(
                [args.java, "-jar", str(jar), str(constants_path.resolve()), str(pcm_path), str(work), str(raw_path)],
                check=True,
                timeout=120,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
            )
            wav16 = publisher_resample(pcm, c)
            expected = {
                "wav16": wav16,
                "speaker": publisher_mel(wav16, "speaker", c),
                "semantic": publisher_mel(wav16, "semantic", c),
                "acoustic": ((publisher_mel(pcm, "acoustic", c).reshape(100, 938) - c["mel_mean"][:, None]) / c["mel_std"][:, None]).reshape(-1),
                "postprocess": publisher_postprocess(raw_postprocess, -19.8),
            }
            for name, reference in expected.items():
                actual = np.fromfile(work / (name + ".f32"), dtype="<f4")
                receipt["features"].append(compare(name, reference, actual))
            if any(not feature["passed"] for feature in receipt["features"]):
                raise ValueError("Kotlin DSP differs from the publisher host frontend")
            if any(sha(ROOT / path) != digest for path, digest in source_hashes.items()):
                raise ValueError("Source changed during DSP qualification")
            receipt["status"] = "PASSED"
    finally:
        (args.output / "receipt.json").write_text(json.dumps(receipt, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print("Kotlin Sopro frontend and post-processing match the publisher's NumPy DSP.")


if __name__ == "__main__":
    main()

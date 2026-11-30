"""Offline receipt validation controls; no Android device or model needed."""
import copy
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import wave

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/validation"))
import run_sopro_android_smoke as smoke


class SoproAndroidSmokeReceiptTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.output = Path(temporary.name)
        self.run_id = "00000000-0000-0000-0000-000000000001"
        self.commit = "a" * 40
        self.reference = "b" * 64
        cases = []
        cases = []
        for name in smoke.CASE_IDS:
            path = self.output / (name + ".wav")
            frames = 48000 if name == "streaming" else 4800
            generated = 48 if name == "streaming" else 5
            trace = {
                "segment_index": 0,
                "text_token_count": 8,
                "generated_token_count": generated,
                "acoustic_frame_capacity": 2048,
                "acoustic_valid_frames": 938 + 4 * generated,
                "vocoder_path": "STREAMING" if name == "streaming" else "OFFLINE",
                "vocoder_mel_frames": 32 + 4 * generated,
                "output_frames": frames,
            }
            with wave.open(str(path), "wb") as wav:
                wav.setnchannels(1)
                wav.setsampwidth(2)
                wav.setframerate(24000)
                wav.writeframes(bytes((0, 32, 0, 224)) * (frames // 2))
            cases.append({
                "id": name, "file": path.name, "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                "bytes": path.stat().st_size, "frames": frames, "duration_ms": frames * 1000 // 24000,
                "elapsed_ms": 400, "first_pcm_ms": 350, "real_time_factor": 400 * 24 / frames,
                "rms": .25, "ac_rms": .25, "dc": 0., "peak": .25,
                "max_sample_jump": .5, "near_clipped_frames": 0,
                "internal_quiet_frames": 0, "longest_internal_quiet_frames": 0,
                "segment_trace": [trace],
            })
        self.receipt = {
            "schema": "sopro-android-audition-smoke-v2", "signal_domain": "exported_pcm16",
            "scope": "actual_android_candidate_cpu_inference",
            "status": "PASSED", "run_id": self.run_id, "app_commit": self.commit,
            "model_revision": smoke.assets.REVISION, "expected_asset_bytes": 474013319,
            "reference_sha256": self.reference, "asset_integrity": "VERIFIED",
            "requested_backend": "CPU", "kernel_placement": "NOT_MEASURED",
            "physical_playback": "NOT_TESTED", "translation": "NOT_TESTED",
            "word_alignment": "NOT_TESTED", "native_listener": "NOT_TESTED",
            "sample_rate_hz": 24000, "model_retired": True, "cases": cases,
        }

    def validate(self, receipt):
        (self.output / "receipt.json").write_text(json.dumps(receipt), encoding="utf-8")
        return smoke.validate_receipt(self.output, self.run_id, self.commit, self.reference)

    def test_complete_numeric_fixture(self):
        self.assertEqual(self.receipt, self.validate(self.receipt))

    def test_rejects_incomplete_or_misattributed_receipts(self):
        for key, value in (("status", "FAILED"), ("app_commit", "c" * 40),
                           ("reference_sha256", "d" * 64), ("model_retired", False),
                           ("native_listener", "PASSED"), ("kernel_placement", "GPU")):
            with self.subTest(key=key):
                damaged = dict(self.receipt, **{key: value})
                with self.assertRaises(ValueError):
                    self.validate(damaged)
        for cases in (self.receipt["cases"][:2], self.receipt["cases"] * 2):
            with self.assertRaises(ValueError):
                self.validate(dict(self.receipt, cases=cases))

    def test_streaming_case_requires_real_streaming_vocoder_trace(self):
        self.validate(self.receipt)
        for damaged_trace in (
            dict(self.receipt["cases"][-1]["segment_trace"][0], vocoder_path="OFFLINE"),
            dict(self.receipt["cases"][-1]["segment_trace"][0], generated_token_count=23,
                 vocoder_mel_frames=124, vocoder_path="OFFLINE", acoustic_valid_frames=1030,
                 output_frames=23520),
            dict(self.receipt["cases"][-1]["segment_trace"][0], acoustic_frame_capacity=4096),
        ):
            damaged = copy.deepcopy(self.receipt)
            damaged["cases"][-1]["segment_trace"] = [damaged_trace]
            with self.assertRaises(ValueError):
                self.validate(damaged)

    def test_rejects_invalid_timings_signal_and_path(self):
        for key, value in (("first_pcm_ms", 401), ("real_time_factor", 99),
                           ("rms", .5), ("peak", float("nan")), ("ac_rms", .1),
                           ("max_sample_jump", .2), ("near_clipped_frames", 1),
                           ("internal_quiet_frames", 480), ("longest_internal_quiet_frames", 480),
                           ("internal_quiet_frames", 4801), ("file", "../short.wav")):
            with self.subTest(key=key):
                damaged = copy.deepcopy(self.receipt)
                damaged["cases"][0][key] = value
                with self.assertRaises(ValueError):
                    self.validate(damaged)

    def test_instrumentation_requires_successful_exit_and_exact_pass_line(self):
        smoke.require_successful_instrumentation(b"Time: 1.0\n\nOK (1 test)\n", 0)
        smoke.require_successful_instrumentation(b"OK (1 test)\r\n", 0)
        for log, exit_code in (
            (b"OK (1 test)\n", 1),
            (b"OK (1 test)\n", -1),
            (b"Not OK (1 test)\n", 0),
            (b"OK (2 tests)\n", 0),
            (b"FAILURES!!!\n", 0),
        ):
            with self.subTest(log=log, exit_code=exit_code), self.assertRaises(RuntimeError):
                smoke.require_successful_instrumentation(log, exit_code)

    def test_internal_quiet_measurement_ignores_edges_and_counts_separate_runs(self):
        voice = [8192, -8192] * 240
        quiet = [0] * 480
        pcm = quiet + voice + quiet * 2 + voice + quiet + voice + quiet * 3
        result = smoke.measure_exported_pcm(pcm)
        self.assertEqual(1440, result["internal_quiet_frames"])
        self.assertEqual(960, result["longest_internal_quiet_frames"])
        self.assertEqual(.5, result["max_sample_jump"])

    def test_exported_full_scale_or_constant_is_not_qualified(self):
        for pcm in ([-32768, 16384], [32767] * 480, [0] * 480):
            with self.subTest(pcm=pcm[:2]), self.assertRaises(ValueError):
                smoke.measure_exported_pcm(pcm)

    def test_rejects_legacy_float_signal_receipt(self):
        with self.assertRaises(ValueError):
            self.validate(dict(self.receipt, schema="sopro-android-audition-smoke-v1"))

    def test_rejects_changed_export(self):
        path = self.output / "short.wav"
        data = bytearray(path.read_bytes())
        data[-1] ^= 1
        path.write_bytes(data)
        with self.assertRaises(ValueError):
            self.validate(self.receipt)


if __name__ == "__main__":
    unittest.main()

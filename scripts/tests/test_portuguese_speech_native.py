"""Reject incomplete or mismatched evidence before qualifying Portuguese native speech."""

import copy
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import wave


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("portuguese_native", ROOT / "scripts/run_portuguese_speech_native.py")
NATIVE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(NATIVE)


class PortugueseSpeechNativeEvidenceTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.audio = self.root / "audio"
        self.audio.mkdir()
        self.fixtures = NATIVE.read_fixture(NATIVE.FIXTURE)
        self.entries = []
        for identity, (tokens, _) in self.fixtures.items():
            durations = [2 if token >= 17 else 0 for token in tokens]
            frames = sum(durations) * 256
            filename = f"{identity[0]}-voice-{identity[1]}.wav"
            path = self.audio / filename
            with wave.open(str(path), "wb") as output:
                output.setnchannels(1)
                output.setsampwidth(2)
                output.setframerate(24000)
                output.writeframes(bytes((identity[1] + 1, 0)) * frames)
            self.entries.append({
                "case": identity[0], "voice": identity[1], "file": filename,
                "sha256": NATIVE.digest(path), "frames": frames, "tokens": len(tokens),
                "durations": durations, "durationFrames": sum(durations),
                "gain": 1.0, "inferenceMicros": 1,
            })
        self.entries.append({"scope": "actual_java_jni_ort_cpu", "cases": 24, "checks": 179,
                             "status": "passed", "androidDeviceQualified": False})

    def validate(self, entries=None):
        return NATIVE.validate_results("\n".join(json.dumps(row) for row in (entries or self.entries)), self.audio, self.fixtures)

    def test_complete_fixture_identity_duration_domain_and_unchanged_controls(self):
        records, summary = self.validate()
        self.assertEqual(24, len(records))
        self.assertEqual(179, summary["checks"])
        self.assertEqual({0, 1}, {row["voice"] for row in records})

    def test_missing_duplicate_unknown_and_unfinished_outputs_fail(self):
        for operation in (lambda rows: rows.pop(0), lambda rows: rows.__setitem__(1, rows[0]),
                          lambda rows: rows[0].update(case="unreviewed"),
                          lambda rows: rows[-1].update(status="running"),
                          lambda rows: rows[-1].update(checks=178)):
            with self.subTest(operation=operation):
                rows = copy.deepcopy(self.entries)
                operation(rows)
                with self.assertRaises(ValueError):
                    self.validate(rows)

    def test_token_timing_and_gain_corruption_fails(self):
        for field, value in (("frames", 1), ("tokens", 2), ("durations", [1]),
                             ("durationFrames", 3001), ("gain", 1.1), ("gain", float("nan")),
                             ("inferenceMicros", -1), ("file", "../other.wav")):
            with self.subTest(field=field, value=value):
                rows = copy.deepcopy(self.entries)
                rows[0][field] = value
                with self.assertRaises(ValueError):
                    self.validate(rows)

    def test_changed_wav_or_runtime_pin_is_rejected(self):
        path = self.audio / self.entries[0]["file"]
        expected = NATIVE.digest(path)
        data = path.read_bytes()
        path.write_bytes(data[:-1] + bytes([data[-1] ^ 1]))
        with self.assertRaises(ValueError):
            NATIVE.verify(path, len(data), expected)
        with self.assertRaises(ValueError):
            self.validate()

    def test_unexpected_audio_and_wrong_sample_rate_are_rejected(self):
        extra = self.audio / "unexpected.wav"
        extra.write_bytes(b"unreviewed")
        with self.assertRaises(ValueError):
            self.validate()
        extra.unlink()
        row = self.entries[0]
        path = self.audio / row["file"]
        with wave.open(str(path), "wb") as output:
            output.setnchannels(1)
            output.setsampwidth(2)
            output.setframerate(22050)
            output.writeframes(bytes((1, 0)) * row["frames"])
        row["sha256"] = NATIVE.digest(path)
        with self.assertRaises(ValueError):
            self.validate()

    def test_symlink_and_size_drift_are_rejected(self):
        path = self.audio / self.entries[0]["file"]
        link = self.root / "link.wav"
        link.symlink_to(path)
        with self.assertRaises(ValueError):
            NATIVE.verify(link, path.stat().st_size, NATIVE.digest(path))
        with self.assertRaises(ValueError):
            NATIVE.verify(path, path.stat().st_size + 1, NATIVE.digest(path))

    def test_missing_and_duplicated_frontend_rows_are_rejected(self):
        source = NATIVE.FIXTURE.read_text().splitlines()
        path = self.root / "cases.tsv"
        for lines in (source[:-1], source + [source[-1]]):
            path.write_text("\n".join(lines))
            with self.assertRaises(ValueError):
                NATIVE.read_fixture(path)

    def test_unchanged_controls_compare_durations_not_random_pcm(self):
        baseline = next(row for row in self.entries[:-1] if row["case"] == "control_baseline" and row["voice"] == 0)
        candidate = next(row for row in self.entries[:-1] if row["case"] == "control_candidate" and row["voice"] == 0)
        path = self.audio / candidate["file"]
        data = bytearray(path.read_bytes())
        data[-1] ^= 1
        path.write_bytes(data)
        candidate["sha256"] = NATIVE.digest(path)
        self.assertNotEqual(baseline["sha256"], candidate["sha256"])
        self.validate()
        # Keep the total duration and WAV identity valid, but move a frame to a
        # different token. Only the unchanged-control timing check should fail.
        positive = [index for index, duration in enumerate(candidate["durations"]) if duration]
        candidate["durations"][positive[0]] += 1
        candidate["durations"][positive[-1]] -= 1
        with self.assertRaises(ValueError):
            self.validate()


if __name__ == "__main__":
    unittest.main()

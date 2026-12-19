"""PCM audition controls: synthesized fixtures only, not listener qualification."""
import array
import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest
import wave

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "sopro_benchmark", ROOT / "scripts/validation/benchmark_sopro_portuguese.py")
BENCH = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BENCH)


class SoproBenchmarkPcmTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "audio.wav"

    def write(self, samples, rate=24000):
        data = array.array("h", samples)
        if sys.byteorder != "little":
            data.byteswap()
        with wave.open(str(self.path), "wb") as stream:
            stream.setnchannels(1)
            stream.setsampwidth(2)
            stream.setframerate(rate)
            stream.writeframes(data.tobytes())

    def test_silent_and_constant_pcm_are_rejected(self):
        for sample in (0, 10000, -10000):
            with self.subTest(sample=sample):
                self.write([sample] * 480)
                with self.assertRaisesRegex(ValueError, "Silent or constant"):
                    BENCH.pcm_metrics(self.path)

    def test_internal_pause_separate_from_leading_trailing_silence(self):
        voiced = [1000, -1000] * 240
        self.write([0] * 480 + voiced + [0] * 960 + voiced + [0] * 1440)
        metrics = BENCH.pcm_metrics(self.path)
        self.assertAlmostEqual(0.04, metrics["longest_internal_quiet_seconds"])
        self.assertAlmostEqual(0.75, metrics["quiet_fraction"])
        self.assertEqual(0, metrics["dc_offset"])
        self.assertGreater(metrics["ac_rms"], 0)

    def test_clipping_is_reported_not_confused_with_naturalness(self):
        self.write([32767, -32768] * 240)
        metrics = BENCH.pcm_metrics(self.path)
        self.assertEqual(1.0, metrics["clipped_fraction"])
        self.assertGreater(metrics["max_sample_jump"], 1.9)

    def test_wrong_sample_rate_rejected(self):
        self.write([1000, -1000] * 240, rate=16000)
        with self.assertRaisesRegex(ValueError, "24 kHz"):
            BENCH.pcm_metrics(self.path)


if __name__ == "__main__":
    unittest.main()

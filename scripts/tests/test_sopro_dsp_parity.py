"""Offline checks for the Sopro DSP parity harness."""
from pathlib import Path
import importlib.util
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/validation"))
SPEC = importlib.util.spec_from_file_location("sopro_dsp", ROOT / "scripts/validation/qualify_sopro_dsp.py")
DSP = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(DSP)


class SoproDspParityControls(unittest.TestCase):
    def test_publisher_constant_offsets_and_shapes(self):
        import numpy as np
        import struct
        raw = bytearray(DSP.CONSTANTS_BYTES)
        struct.pack_into("<i", raw, 445312, 9)
        arrays = DSP.constants(raw)
        self.assertEqual((400,), arrays["speaker_window"].shape)
        self.assertEqual((513, 80), arrays["speaker_melbank"].shape)
        self.assertEqual((400,), arrays["semantic_window"].shape)
        self.assertEqual((201, 80), arrays["semantic_melbank"].shape)
        self.assertEqual((1024,), arrays["acoustic_window"].shape)
        self.assertEqual((513, 100), arrays["acoustic_melbank"].shape)
        self.assertEqual((2, 23), arrays["resample_kernel"].shape)
        self.assertEqual(9, arrays["resample_width"])
        self.assertEqual((100,), arrays["mel_mean"].shape)
        self.assertEqual((100,), arrays["mel_std"].shape)

    def test_resample_is_fixed_length_and_finite(self):
        import numpy as np
        c = {"resample_width": 9, "resample_kernel": np.ones((2, 23), dtype=np.float32) / 23}
        result = DSP.publisher_resample(DSP.fixture(), c)
        self.assertEqual(160000, result.size)
        self.assertTrue(np.isfinite(result).all())

    def test_mel_frontends_have_publisher_frame_shapes(self):
        import numpy as np
        c = {
            "speaker_window": np.ones(400, dtype=np.float32),
            "speaker_melbank": np.ones((513, 80), dtype=np.float32) / 513,
            "semantic_window": np.ones(400, dtype=np.float32),
            "semantic_melbank": np.ones((201, 80), dtype=np.float32) / 201,
            "acoustic_window": np.ones(1024, dtype=np.float32),
            "acoustic_melbank": np.ones((513, 100), dtype=np.float32) / 513,
        }
        wav16 = np.ones(160000, dtype=np.float32) * .1
        wav24 = np.ones(240000, dtype=np.float32) * .1
        self.assertEqual(80 * 1001, DSP.publisher_mel(wav16, "speaker", c).size)
        self.assertEqual(80 * 1002, DSP.publisher_mel(wav16, "semantic", c).size)
        self.assertEqual(100 * 938, DSP.publisher_mel(wav24, "acoustic", c).size)

    def test_publisher_postprocess_fixture_trims_and_fades(self):
        import numpy as np
        result = DSP.publisher_postprocess(DSP.postprocess_fixture(), -19.8)
        self.assertGreater(result.size, 0)
        self.assertLess(float(np.max(np.abs(result))), 1.0)
        self.assertEqual(0.0, float(result[-1]))
        frequencies = np.fft.rfftfreq(result.size, d=1 / 24_000)
        power = np.abs(np.fft.rfft(result)) ** 2
        high_band_ratio = float(power[frequencies >= 6_000].sum() / power.sum())
        self.assertGreater(high_band_ratio, .005)
        self.assertTrue(np.isfinite(result).all())

    def test_feature_comparison_reports_bounded_errors(self):
        import numpy as np
        expected = np.array([1, 2, 3], dtype=np.float32)
        self.assertTrue(DSP.compare("wav16", expected, expected.copy())["passed"])
        self.assertFalse(DSP.compare("wav16", expected, expected + .1)["passed"])


if __name__ == "__main__":
    unittest.main()

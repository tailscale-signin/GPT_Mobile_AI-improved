"""Offline controls for the independent tokenizer qualification runner."""
from pathlib import Path
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/validation"))
import qualify_sopro_tokenizer as oracle


class TokenizerOracleTest(unittest.TestCase):
    def test_fixture_coverage_and_unicode_round_trip(self):
        self.assertEqual(len(oracle.CASES), len({case[0] for case in oracle.CASES}))
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "cases.tsv"
            oracle.write_cases(path)
            self.assertEqual([(name, text) for name, text, _ in oracle.CASES],
                             [(name, oracle.decode(text)) for name, text in
                              (line.split("\t") for line in path.read_text(encoding="utf-8").splitlines())])

    def lines(self):
        return [name + "\t" + oracle.b64(prepared) + "\t1,7,2"
                for name, _, prepared in oracle.CASES]

    def test_output_requires_complete_ordered_unique_cases(self):
        lines = self.lines()
        self.assertEqual(len(oracle.CASES), len(oracle.parse_output("\n".join(lines))))
        for damaged in (lines[:-1], lines + lines[:1], lines[::-1],
                        [lines[0].rsplit("\t", 1)[0] + "\t8192"] + lines[1:]):
            with self.subTest(damaged=damaged[:1]), self.assertRaises(ValueError):
                oracle.parse_output("\n".join(damaged))

    def test_compares_preparation_and_tokens_independently(self):
        class FixtureProcessor:
            def encode(self, text, **kwargs):
                assert text.startswith(oracle.TAG + " ")
                assert kwargs == {"out_type": int, "add_bos": True, "add_eos": True}
                return [1, 7, 2]

        rows = oracle.parse_output("\n".join(self.lines()))
        self.assertTrue(all(case["passed"] for case in oracle.compare(rows, FixtureProcessor())))
        rows["short"] = ("Wrong preparation", [1, 7, 2])
        rows["regional"] = (rows["regional"][0], [1, 8, 2])
        cases = {case["id"]: case for case in oracle.compare(rows, FixtureProcessor())}
        self.assertFalse(cases["short"]["prepared_match"])
        self.assertTrue(cases["short"]["token_match"])
        self.assertTrue(cases["regional"]["prepared_match"])
        self.assertFalse(cases["regional"]["token_match"])

    def test_wrong_model_rejected_even_at_expected_length(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "tokenizer.model"
            path.write_bytes(bytes(oracle.MODEL_BYTES))
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                oracle.check_model(path)

    def test_token_limit_is_an_explicit_outcome(self):
        class TooLong:
            def encode(self, text, **kwargs):
                return [1] * 128
        self.assertEqual("LIMIT", oracle.expected_tokens(TooLong(), "Olá."))


if __name__ == "__main__":
    unittest.main()

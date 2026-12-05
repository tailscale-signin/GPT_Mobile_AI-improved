import hashlib
import importlib.util
from pathlib import Path
import re
import tempfile
import tomllib
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("gitleaks_public_labels", ROOT / "scripts/test_gitleaks_model_pin.py")
PINS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PINS)


class GitleaksMethodLabelTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.inputs = {path: (ROOT / path).read_text(encoding="utf-8") for path in (
            PINS.CONTEXT_ESTIMATE_SOURCE_PATH, PINS.CONTEXT_ESTIMATE_BENCHMARK_PATH,
            PINS.CONTEXT_ESTIMATE_EVIDENCE_PATH,
        )}
        cls.alternate = hashlib.sha256(b"unapproved approximation label fixture").hexdigest()

    def cases(self, changes=None):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for path, raw in (self.inputs | (changes or {})).items():
                target = root / path
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(raw, encoding="utf-8")
            with mock.patch.object(PINS, "ROOT", root):
                return PINS.context_estimate_declaration_cases(self.alternate)

    def test_current_provenance_supplies_exact_and_adversarial_scanner_controls(self):
        cases = self.cases()
        self.assertEqual(10, len(cases))
        self.assertEqual(10, len({case[0] for case in cases}))
        self.assertTrue(all(case[1] == PINS.CONTEXT_ESTIMATE_EVIDENCE_PATH for case in cases
                            if not case[0].endswith("_different_path")))
        self.assertEqual([0, 1, 1, 1, 1, 1, 1, 1, 2, 2], [case[3] for case in cases])
        self.assertEqual(3, next(case for case in cases if case[0].endswith("_secret_after"))[4])

    def test_source_constant_and_benchmark_projection_drift_fail_closed(self):
        field = "token_estimate_method"
        public_method = "UTF8_BYTES_DIVIDED_BY_FOUR"
        source = self.inputs[PINS.CONTEXT_ESTIMATE_SOURCE_PATH]
        benchmark = self.inputs[PINS.CONTEXT_ESTIMATE_BENCHMARK_PATH]
        changes = (
            {PINS.CONTEXT_ESTIMATE_SOURCE_PATH: source.replace(public_method, self.alternate)},
            {PINS.CONTEXT_ESTIMATE_SOURCE_PATH: source.replace(repr(public_method), "request['api_key']")},
            {PINS.CONTEXT_ESTIMATE_SOURCE_PATH: source.replace(repr(field), repr("other_method"))},
            {PINS.CONTEXT_ESTIMATE_BENCHMARK_PATH: benchmark.replace("selected[" + repr(field) + "]",
                                                                    repr(public_method))},
        )
        for changed in changes:
            with self.subTest(path=next(iter(changed))):
                with self.assertRaisesRegex(ValueError, "context_estimate_public_source_contract"):
                    self.cases(changed)

    def test_changed_missing_duplicate_or_surrounded_fixture_label_fails_closed(self):
        path = PINS.CONTEXT_ESTIMATE_EVIDENCE_PATH
        raw = self.inputs[path]
        exact = self.cases()[0][2]
        variants = (
            raw.replace("UTF8_BYTES_DIVIDED_BY_FOUR", self.alternate),
            raw.replace(exact + "\n", ""),
            raw.replace(exact, exact + "\n" + exact),
            raw.replace(exact, '      "extra": true, ' + exact.lstrip()),
            raw.replace(exact, exact + ' "extra": true,'),
            raw.replace("SYNTHETIC_OFFLINE_FIXTURE", "OTHER_EVIDENCE"),
        )
        for index, changed in enumerate(variants):
            with self.subTest(variant=index):
                with self.assertRaises((ValueError, KeyError)):
                    self.cases({path: changed})

    def test_exception_requires_exact_path_field_value_and_complete_line(self):
        config = tomllib.loads((ROOT / ".gitleaks.toml").read_text(encoding="utf-8"))
        self.assertIs(config["extend"]["useDefault"], True)
        rule = next(rule for rule in config["rules"] if rule["id"] == "generic-api-key")
        exact = self.cases()[0]
        matching = [entry for entry in rule["allowlists"]
                    if any(re.search(pattern, exact[1]) for pattern in entry.get("paths", []))
                    and any(re.search(pattern, exact[2]) for pattern in entry.get("regexes", []))]
        self.assertEqual(1, len(matching))
        entry = matching[0]
        self.assertEqual("AND", entry["condition"])
        self.assertEqual("line", entry["regexTarget"])
        self.assertEqual(["^docs/repairs/adaptive-evidence-execution-fixture\\.json$"], entry["paths"])
        self.assertEqual(1, len(entry["regexes"]))
        for case in self.cases()[1:]:
            with self.subTest(case=case[0]):
                self.assertFalse(any(re.search(pattern, case[1]) for pattern in entry["paths"])
                                 and any(re.search(pattern, case[2]) for pattern in entry["regexes"]))


if __name__ == "__main__":
    unittest.main()

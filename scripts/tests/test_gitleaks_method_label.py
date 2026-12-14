import hashlib
import importlib.util
import json
from pathlib import Path
import re
import subprocess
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


class GitleaksCurrentArchitecturePinTest(unittest.TestCase):
    def setUp(self):
        self.pins = PINS._architecture_pins
        self.alternate = hashlib.sha256(b"unapproved current architecture fixture").hexdigest()

    def test_current_pin_supplies_exact_and_six_adversarial_controls(self):
        cases = self.pins.current_evidence_declaration_cases(PINS.verified_public_object, self.alternate)
        self.assertEqual(7, len(cases))
        self.assertEqual(7, len({case[0] for case in cases}))
        self.assertEqual([0, 1, 1, 1, 1, 1, 1], [case[3] for case in cases])
        self.assertEqual(3, next(case for case in cases if case[0].endswith("_next_line"))[4])
        self.assertEqual({"exact", "path", "value", "field", "same_line", "next_line", "previous_line"},
                         {case[0].removeprefix("architecture_current_evidence_0_") for case in cases})

    def test_changed_or_unavailable_immutable_preimage_cannot_generate_controls(self):
        _path, blob, _digest = self.pins.CURRENT_EVIDENCE_PINS[0]
        original = PINS.verified_public_object(blob, "blob")
        with self.assertRaisesRegex(ValueError, "architecture_current_source_checksum_provenance"):
            self.pins.current_evidence_declaration_cases(lambda identity, kind: original + b"\n", self.alternate)
        unavailable = mock.Mock(side_effect=FileNotFoundError("immutable source unavailable"))
        with self.assertRaises(FileNotFoundError):
            self.pins.current_evidence_declaration_cases(unavailable, self.alternate)
        unavailable.assert_called_once_with(blob, "blob")

    def test_current_exception_requires_exact_inventory_match_field_and_value(self):
        config = tomllib.loads((ROOT / ".gitleaks.toml").read_text(encoding="utf-8"))
        self.assertIs(config["extend"]["useDefault"], True)
        rule = next(rule for rule in config["rules"] if rule["id"] == "generic-api-key")
        path, _blob, digest = self.pins.CURRENT_EVIDENCE_PINS[0]
        field = Path(path).name
        exact_match = field + '\": \"' + digest + '\"'
        matching = [entry for entry in rule["allowlists"]
                    if any(re.search(pattern, self.pins.EVIDENCE) for pattern in entry.get("paths", []))
                    and any(re.search(pattern, exact_match) for pattern in entry.get("regexes", []))]
        self.assertEqual(1, len(matching))
        entry = matching[0]
        self.assertEqual("AND", entry["condition"])
        self.assertEqual("match", entry["regexTarget"])
        self.assertEqual([r"^docs/architecture/intelligence\-upgrade\.json$"], entry["paths"])
        pattern = next(pattern for pattern in entry["regexes"] if re.search(pattern, exact_match))
        for changed in (exact_match.replace(digest, self.alternate), exact_match.replace(field, "api_key"),
                        "other_" + exact_match, exact_match + "_other"):
            self.assertIsNone(re.search(pattern, changed))
        for changed_path in ("other/intelligence-upgrade.json", self.pins.EVIDENCE + ".other"):
            self.assertFalse(any(re.search(pattern, changed_path) for pattern in entry["paths"]))

    def test_integrity_fixture_retains_original_provenance_and_imports_new_source(self):
        objects = PINS.architecture_history_fixture_objects()
        _path, blob, digest = self.pins.CURRENT_EVIDENCE_PINS[0]
        self.assertIn(blob, objects)
        self.assertEqual(digest, hashlib.sha256(objects[blob]).hexdigest())
        self.assertEqual(13, len(self.pins.MANIFEST_PINS) + len(self.pins.EVIDENCE_PINS))


class GitleaksRelease153PinTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.objects = PINS.release_153_history_objects()
        cls.identities = {name: identity for name, _path, identity, _size in PINS.RELEASE_153_PUBLIC_INPUTS}
        cls.alternate = hashlib.sha256(b"unapproved release 153 credential-shaped value").hexdigest()

    def cases(self, changes=None):
        objects = self.objects | {self.identities[name]: raw for name, raw in (changes or {}).items()}
        with mock.patch.object(PINS, "release_153_history_objects", return_value=objects):
            return PINS.release_153_declaration_cases(self.alternate)

    def test_five_frozen_declarations_each_have_nine_adversarial_controls(self):
        cases = self.cases()
        self.assertEqual(50, len(cases))
        self.assertEqual(50, len({case[0] for case in cases}))
        for start in range(0, 50, 10):
            self.assertEqual([0, 1, 1, 1, 1, 1, 1, 1, 2, 2], [case[3] for case in cases[start:start + 10]])

    def test_new_exceptions_require_exact_path_field_value_and_whole_line(self):
        config = tomllib.loads((ROOT / ".gitleaks.toml").read_text())
        self.assertIs(config["extend"]["useDefault"], True)
        rule = next(row for row in config["rules"] if row["id"] == "generic-api-key")
        cases = self.cases()
        for start in range(0, 50, 10):
            exact = cases[start]
            entries = [row for row in rule["allowlists"]
                       if any(re.search(pattern, exact[1]) for pattern in row.get("paths", []))
                       and any(re.search(pattern, exact[2]) for pattern in row.get("regexes", []))]
            self.assertEqual(1, len(entries))
            entry = entries[0]
            self.assertEqual(("AND", "line", 1, 1),
                             (entry["condition"], entry["regexTarget"], len(entry["paths"]), len(entry["regexes"])))
            for case in cases[start + 1:start + 10]:
                with self.subTest(case=case[0]):
                    self.assertFalse(re.search(entry["paths"][0], case[1])
                                     and re.search(entry["regexes"][0], case[2]))

    def test_diagnostic_label_and_failure_identity_consumer_drift_fail_closed(self):
        source = self.objects[self.identities["crawler"]]
        reader = self.objects[self.identities["failure_reader"]]
        fixture = json.loads(self.objects[self.identities["failure_fixture"]])
        fixture["runs"][0]["failures"][0]["category"] = "transport"
        variants = (
            {"crawler": source.replace(b"utf8_bytes_plus_fixed_framing_upper_bound", self.alternate.encode())},
            {"failure_reader": reader.replace(b'failure_keys.add(failure["key"])', b'headers.add(failure["key"])')},
            {"failure_fixture": json.dumps(fixture).encode()},
        )
        for changes in variants:
            with self.subTest(input=next(iter(changes))), self.assertRaises(ValueError):
                self.cases(changes)

    def test_archived_value_must_bind_to_its_exact_receipt_and_hash_producer(self):
        archive = self.objects[self.identities["archive"]]
        receipt = json.loads(self.objects[self.identities["receipt"]])
        receipt["source_hashes"]["gateway/v14/repository_provider_access.py"] = self.alternate
        runner = self.objects[self.identities["receipt_runner"]]
        variants = (
            {"archive": archive.replace(b'"previous_executions"', b'"unverified_current"')},
            {"receipt": json.dumps(receipt).encode()},
            {"receipt_runner": runner.replace(b"hashlib.sha256(path.read_bytes()).hexdigest()", b"str(path)")},
        )
        for changes in variants:
            with self.subTest(input=next(iter(changes))), self.assertRaises(ValueError):
                self.cases(changes)

    def test_registered_large_archive_requires_its_exact_size_and_git_identity(self):
        identity = self.identities["archive"]
        raw = self.objects[identity]
        self.assertGreater(len(raw), 2 * 1024 * 1024)
        self.assertEqual(len(raw), PINS.RELEASE_153_OBJECT_SIZES[identity])
        with mock.patch.object(PINS.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, raw[:-1], b"")):
            with self.assertRaisesRegex(ValueError, "public_reference_object_identity"):
                PINS.verified_public_object(identity, "blob")


if __name__ == "__main__":
    unittest.main()

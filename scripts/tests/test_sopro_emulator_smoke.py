"""Host-side Sopro emulator safeguards. No ADB, model download or audio synthesis."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "validation"))
import run_sopro_emulator_smoke as emulator


class SoproEmulatorSmokeControls(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.commit = "a" * 40
        entries = {}
        for name in ("app-x86_64.apk", "test.apk"):
            content = name.encode()
            (self.root / name).write_bytes(content)
            entries[name] = {"bytes": len(content), "sha256": hashlib.sha256(content).hexdigest()}
        self.manifest = {"schema": "native-smoke-apks-v1",
                         "source_revision": self.commit, "apks": entries}
        self.write_manifest()

    def write_manifest(self):
        (self.root / "manifest.json").write_text(json.dumps(self.manifest), encoding="utf-8")

    def test_matching_apk_pair_and_exact_commit_required(self):
        self.assertEqual(self.manifest, emulator.verify_apks(self.root, self.commit))
        with self.assertRaises(ValueError):
            emulator.verify_apks(self.root, "b" * 40)
        path = self.root / "test.apk"
        path.write_bytes(b"X" * path.stat().st_size)
        with self.assertRaisesRegex(ValueError, "digest mismatch"):
            emulator.verify_apks(self.root, self.commit)

    def test_manifest_must_identify_exact_pair(self):
        self.manifest["apks"]["extra.apk"] = self.manifest["apks"]["test.apk"]
        self.write_manifest()
        with self.assertRaises(ValueError):
            emulator.verify_apks(self.root, self.commit)

    def test_physical_device_never_receives_adb_commands(self):
        with patch.object(emulator.subprocess, "check_output") as execute:
            for serial in ("phone123", "-s", "192.168.1.5:5555", "emulator-abc"):
                with self.subTest(serial=serial), self.assertRaises(ValueError):
                    emulator.require_emulator(serial, "adb")
            execute.assert_not_called()

    def test_emulator_must_report_qemu_and_x86_64(self):
        for values in (["0"], ["1", "arm64-v8a"]):
            with patch.object(emulator.subprocess, "check_output", side_effect=values):
                with self.assertRaises(ValueError):
                    emulator.require_emulator("emulator-5554", "adb")
        with patch.object(emulator.subprocess, "check_output", side_effect=["1\n", "x86_64\n"]):
            self.assertEqual(["adb", "-s", "emulator-5554"],
                             emulator.require_emulator("emulator-5554", "adb"))


if __name__ == "__main__":
    unittest.main()

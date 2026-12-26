import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import benchmark
import build
import device_smoke
import release_catalog
import release_evidence
import install


class ReleaseTests(unittest.TestCase):
    def test_native_image_ownership(self):
        self.assertEqual(build.owner("lib/arm64-v8a/libgptmobile_diffusion.so"), "images")

    def test_profile_rebuilt_for_rewritten_apk(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            staging, base = root / "staging.apk", root / "base.apk"
            with ZipFile(staging, "w") as apk:
                apk.writestr("assets/dexopt/baseline.prof", b"old")
            with ZipFile(base, "w") as apk:
                apk.writestr("classes.dex", b"dex")
            calls = []

            def profgen(*args):
                calls.append(args)
                output = Path(args[args.index("--output") + 1])
                if args[1] == "bin":
                    output.write_bytes(b"pro\x00" + b"x" * 20)
                    Path(args[args.index("--output-meta") + 1]).write_bytes(b"prm\x00" + b"x" * 20)
                else:
                    output.write_text("Lexample/Test;\n")

            with patch.object(build, "run", side_effect=profgen):
                build.restore_profile(staging, base, root, "profgen")
            self.assertEqual([call[1] for call in calls], ["dumpProfile", "bin", "dumpProfile"])
            self.assertEqual(calls[1][calls[1].index("--apk") + 1], base)
            with ZipFile(base) as apk:
                self.assertTrue(apk.read("assets/dexopt/baseline.prof").startswith(b"pro\x00"))
                self.assertTrue(apk.read("assets/dexopt/baseline.profm").startswith(b"prm\x00"))

    def test_catalog_requires_pinned_signer(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "catalog.json").write_text(json.dumps({"package": "test", "version": 1}))
            for module in build.MODULES:
                (root / (module + ".apk")).write_bytes(module.encode())
            signer = "a" * 64
            with patch.object(release_evidence.subprocess, "check_output", return_value=f"Signer #1 certificate SHA-256 digest: {signer}"):
                catalog = release_catalog.catalog(root, signer, "apksigner")
                self.assertEqual(set(catalog["modules"]), set(build.MODULES) - {"base"})
                with self.assertRaises(ValueError):
                    release_catalog.catalog(root, "b" * 64, "apksigner")

    def test_apksigner_37_repeated_schemes_are_one_identity_but_other_signers_fail(self):
        base = "package: name='test' versionCode='2' versionName='1.0'"
        split = base + " split='local'"
        cert = "V2 Signer: certificate SHA-256 digest: " + "a" * 64
        schemes = cert + "\n" + cert.replace("V2", "V3.0")
        with patch.object(install.subprocess, "check_output") as output:
            apks = [Path("base.apk"), Path("local.apk")]
            output.side_effect = [base, schemes, split, cert]
            install.verify(apks, "test", 2)
            output.side_effect = [base, schemes, split, cert[:-1] + "b"]
            self.assertRaises(ValueError, install.verify, apks, "test", 2)
            output.side_effect = [base, schemes, split, "Source Stamp Signer: certificate SHA-256 digest: " + "a" * 64]
            self.assertRaises(ValueError, install.verify, apks, "test", 2)

    def test_answer_receipt_rejects_missing_and_invalid_values(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "answer.json"
            path.write_text(json.dumps({"schema": "engine21.delivery.v1", "first_answer_ms": 42}))
            self.assertEqual(benchmark.answer_receipt(path)["firstAnswerMs"], 42)
            path.write_text(json.dumps({"schema": "engine21.delivery.v1", "first_answer_ms": -1}))
            with self.assertRaises(ValueError):
                benchmark.answer_receipt(path)

    def test_storage_report_rejects_wrong_package(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "storage.json"
            path.write_text(json.dumps({"schema": 1, "package": "one", "privateBytes": 1, "externalBytes": 2, "nativeBytes": 3}))
            self.assertEqual(benchmark.storage_report(path, "one")["privateBytes"], 1)
            with self.assertRaises(ValueError):
                benchmark.storage_report(path, "two")


    def test_stable_cold_launch_requires_the_same_process_after_startup(self):
        replies = ["app/.Main", "Status: ok\nLaunchState: COLD", "123", "123"]
        with patch.object(device_smoke, "adb", side_effect=replies) as adb, patch.object(device_smoke.time, "sleep"):
            device_smoke.require_stable_launch("app")
            self.assertEqual(adb.call_count, 4)
        replies[-1] = "456"
        with patch.object(device_smoke, "adb", side_effect=replies), patch.object(device_smoke.time, "sleep"):
            with self.assertRaisesRegex(ValueError, "did not survive"):
                device_smoke.require_stable_launch("app")


if __name__ == "__main__":
    unittest.main()

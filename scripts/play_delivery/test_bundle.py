import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from check_bundle import check


class BundleTests(unittest.TestCase):
    def bundle(self, names):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        path = Path(directory.name) / "test.aab"
        with ZipFile(path, "w") as bundle:
            for name in names:
                bundle.writestr(name, b"test")
        return path

    def test_accepts_on_demand_payload(self):
        self.assertEqual(check(self.bundle([
            "images/manifest/AndroidManifest.xml",
            "images/lib/arm64-v8a/libgptmobile_diffusion.so",
        ])), 1)

    def test_rejects_base_payload(self):
        with self.assertRaises(ValueError):
            check(self.bundle([
                "images/manifest/AndroidManifest.xml",
                "images/lib/arm64-v8a/libgptmobile_diffusion.so",
                "base/lib/arm64-v8a/libgptmobile_diffusion.so",
            ]))

    def test_rejects_missing_feature(self):
        with self.assertRaises(ValueError):
            check(self.bundle(["base/manifest/AndroidManifest.xml"]))

    def test_requires_arm64(self):
        with self.assertRaises(ValueError):
            check(self.bundle([
                "images/manifest/AndroidManifest.xml",
                "images/lib/x86_64/libgptmobile_diffusion.so",
            ]))

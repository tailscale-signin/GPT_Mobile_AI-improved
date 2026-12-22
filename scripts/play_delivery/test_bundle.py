import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from check_bundle import MODULES, check


class BundleTests(unittest.TestCase):
    def entries(self):
        return ([f"{module}/manifest/AndroidManifest.xml" for module in MODULES] + [
            "images/lib/arm64-v8a/libgptmobile_diffusion.so",
            "local/lib/arm64-v8a/libgptmobile_gguf.so",
            "compute/lib/arm64-v8a/libLiteRt.so",
            "voice/lib/arm64-v8a/libtimed_kokoro.so",
            "speech/lib/arm64-v8a/libmediapipe_tasks_jni.so",
            "maps/lib/arm64-v8a/libmaplibre.so",
            "memory/assets/memory/universal_sentence_encoder.tflite",
            "voice/assets/voice/language_detector.tflite",
            "documents/dex/classes.dex",
        ])

    def bundle(self, names):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        path = Path(directory.name) / "test.aab"
        with ZipFile(path, "w") as bundle:
            for name in names:
                bundle.writestr(name, b"test")
        return path

    def test_accepts_feature_payloads(self):
        self.assertEqual(check(self.bundle(self.entries())), 8)

    def test_rejects_base_payload(self):
        with self.assertRaises(ValueError):
            check(self.bundle(self.entries() + ["base/lib/arm64-v8a/libgptmobile_diffusion.so"]))

    def test_rejects_missing_feature(self):
        with self.assertRaises(ValueError):
            check(self.bundle(["base/manifest/AndroidManifest.xml"]))

    def test_requires_document_code(self):
        with self.assertRaises(ValueError):
            check(self.bundle([name for name in self.entries() if not name.startswith("documents/dex/")]))

    def test_rejects_base_model(self):
        with self.assertRaises(ValueError):
            check(self.bundle(self.entries() + ["base/assets/memory/universal_sentence_encoder.tflite"]))

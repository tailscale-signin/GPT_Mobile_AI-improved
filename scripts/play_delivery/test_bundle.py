import re
import struct
import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile

from check_bundle import MODULES, ROOT, check

HAS_CODE = "{http://schemas.android.com/apk/res/android}hasCode"


class BundleTests(unittest.TestCase):
    def entries(self):
        native = [f"base/lib/{abi}/{library}" for abi in ("arm64-v8a", "x86_64")
                  for library in ("libnexus_photo_ocr.so",)]
        return ([f"{module}/manifest/AndroidManifest.xml" for module in MODULES] + native + [
            "base/assets/ocr/PP-OCRv6_det_tiny.onnx",
            "base/assets/ocr/PP-OCRv6_rec_tiny.onnx",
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
                if name.startswith("base/assets/ocr/"):
                    bundle.write(ROOT / "app/src/main" / name.removeprefix("base/"), name)
                elif name.startswith("base/lib/"):
                    machine = 183 if "/arm64-v8a/" in name else 62
                    header = b"\x7fELF\x02\x01".ljust(18, b"\0") + struct.pack("<H", machine)
                    bundle.writestr(name, header.ljust(64, b"\0"))
                else:
                    bundle.writestr(name, b"test")
        return path

    def test_only_modules_without_code_say_so(self):
        # The packaging tool refuses a module without code that does not declare it. A module that
        # declares it and has code would install, and Android would never load that code.
        for module in sorted(MODULES):
            with self.subTest(module=module):
                root = ROOT / module
                sources = [path for path in (root / "src").rglob("*") if path.suffix in {".kt", ".java"}]
                block = re.search(r"(?ms)^dependencies \{(.*?)^\}", (root / "build.gradle.kts").read_text()).group(1)
                libraries = re.findall(r"(?m)^    implementation\((?!project\(\":app\"\)\))", block)
                manifest = (root / "src/main/AndroidManifest.xml").read_text()
                declared = ElementTree.fromstring(manifest).find("application")
                without_code = declared is not None and declared.get(HAS_CODE) == "false"
                self.assertEqual(not sources and not libraries, without_code)
        self.assertNotIn("hasCode", (ROOT / "app/src/main/AndroidManifest.xml").read_text())

    def test_accepts_feature_payloads(self):
        self.assertEqual(check(self.bundle(self.entries())), 8)

    def test_ocr_is_present_only_in_base(self):
        entries = self.entries()
        for name in entries:
            if name.startswith("base/"):
                with self.subTest(missing=name), self.assertRaisesRegex(ValueError, "base OCR"):
                    check(self.bundle([path for path in entries if path != name]))
                with self.subTest(duplicate=name), self.assertRaisesRegex(ValueError, "Misplaced"):
                    check(self.bundle(entries + [name.replace("base/", "voice/")]))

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

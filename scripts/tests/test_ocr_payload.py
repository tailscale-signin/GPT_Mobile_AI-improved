"""Check the base OCR contract for split and universal APKs without running recognition."""
from io import BytesIO
from pathlib import Path
import struct
import sys
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from check_ocr_payload import check_ocr_payload


class OcrPayloadTests(unittest.TestCase):
    def setUp(self):
        self.assets = {
            "assets/ocr/" + name: (ROOT / "app/src/main/assets/ocr" / name).read_bytes()
            for name in ("PP-OCRv6_det_tiny.onnx", "PP-OCRv6_rec_tiny.onnx")
        }

    def check(self, abis, omit=None, replacement=None):
        entries = dict(self.assets)
        for abi in abis:
            machine = {"arm64-v8a": 183, "x86_64": 62}[abi]
            header = b"\x7fELF\x02\x01".ljust(18, b"\0") + struct.pack("<H", machine)
            for library in ("libnexus_photo_ocr.so",):
                entries[f"lib/{abi}/{library}"] = header.ljust(64, b"\0")
        if omit:
            del entries[omit]
        if replacement:
            entries.update(replacement)
        buffer = BytesIO()
        with ZipFile(buffer, "w") as apk:
            for name, data in entries.items():
                apk.writestr(name, data)
        with ZipFile(buffer) as apk:
            check_ocr_payload(apk, abis)

    def test_requires_bridge_for_every_packaged_abi(self):
        for abis in (("arm64-v8a",), ("x86_64",), ("arm64-v8a", "x86_64")):
            self.check(abis)
            for abi in abis:
                for library in ("libnexus_photo_ocr.so",):
                    with self.subTest(abis=abis, abi=abi, library=library), self.assertRaisesRegex(ValueError, "Missing base OCR library"):
                        self.check(abis, omit=f"lib/{abi}/{library}")

    def test_invalid_library_and_same_size_model_substitution_fail(self):
        with self.assertRaisesRegex(ValueError, "Invalid OCR library"):
            self.check(("x86_64",), replacement={"lib/x86_64/libnexus_photo_ocr.so": bytes(64)})
        for name, data in self.assets.items():
            with self.subTest(model=name), self.assertRaisesRegex(ValueError, "changed base OCR model"):
                self.check(("arm64-v8a",), replacement={name: bytes(len(data))})

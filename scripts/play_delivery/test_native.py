import json
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from extract_native import extract, owner

RULES = json.loads((Path(__file__).resolve().parents[2] / "gradle/play-native-ownership.json").read_text())


class NativeTests(unittest.TestCase):
    def test_ownership(self):
        self.assertEqual(owner("libgptmobile_gguf.so", RULES), "local")
        self.assertEqual(owner("libmediapipe_tasks_jni.so", RULES), "speech")
        self.assertIsNone(owner("libc++_shared.so", RULES))
        self.assertIsNone(owner("libnexus_photo_ocr.so", RULES))
        self.assertEqual(owner("libonnxruntime.so", RULES), "voice")
        with self.assertRaises(ValueError):
            owner("libx.so", {"a": ["lib*"], "b": ["libx*"]})

    def test_extracts_only_owned_libraries(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            archive = root / "test.aar"
            with ZipFile(archive, "w") as source:
                source.writestr("jni/arm64-v8a/libtimed_kokoro.so", b"voice")
                source.writestr("jni/arm64-v8a/libmaplibre.so", b"map")
                source.writestr("jni/arm64-v8a/libQnnDspTest.so", b"excluded")
                source.writestr("jni/../../escape.so", b"unsafe")
            self.assertEqual(extract("voice", root / "out", RULES, [archive]), 1)
            self.assertEqual((root / "out/arm64-v8a/libtimed_kokoro.so").read_bytes(), b"voice")
            self.assertFalse((root / "out/arm64-v8a/libmaplibre.so").exists())

    def test_rejects_conflicting_libraries(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            archives = []
            for index in range(2):
                archive = root / f"{index}.aar"
                with ZipFile(archive, "w") as source:
                    source.writestr("jni/arm64-v8a/libtimed_kokoro.so", bytes([index]))
                archives.append(archive)
            with self.assertRaises(ValueError):
                extract("voice", root / "out", RULES, archives)

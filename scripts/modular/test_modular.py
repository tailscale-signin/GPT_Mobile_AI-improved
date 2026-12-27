import itertools
import unittest
from build import owner, skip, PLUGINS
from install import selection


class ModularTest(unittest.TestCase):
    def test_default(self):
        self.assertEqual(selection([], [], []), ["base"])

    def test_all_selections_and_upgrades(self):
        for size in range(7):
            for plugins in itertools.combinations(PLUGINS, size):
                selected = selection([], plugins, [])
                self.assertEqual(set(selected) & PLUGINS.keys(), set(plugins))
                self.assertEqual("compute" in selected, bool(set(plugins) & {"voice", "local"}))
                self.assertEqual("speech" in selected, bool(set(plugins) & {"voice", "memory"}))
                self.assertEqual(selection(selected, [], []), selected)
                self.assertEqual(selection(selected, [], plugins), ["base"])

    def test_shared_libraries(self):
        self.assertEqual(selection(["base", "compute", "speech", "voice", "memory"], [], ["voice"]),
                         ["base", "speech", "memory"])
        with self.assertRaises(ValueError):
            selection(["base", "config.arm64_v8a"], [], [])

    def test_routing(self):
        for library, module in {
            "QnnHtp": "compute", "LiteRt": "compute", "litertlm_jni": "local",
            "gptmobile_gguf": "local", "timed_kokoro": "voice", "moonshine": "voice",
            "moonshine-jni": "voice", "onnxruntime_providers_qnn": "voice",
            "onnxruntime": "voice", "nexus_photo_ocr": "base",
            "mediapipe_tasks_audio_jni": "voice", "mediapipe_tasks_jni": "speech",
            "maplibre": "maps", "objectbox-jni": "base"
        }.items():
            self.assertEqual(owner("lib/arm64-v8a/lib" + library + ".so"), module)
        self.assertEqual(owner("assets/ocr/PP-OCRv6_det_tiny.onnx"), "base")
        self.assertEqual(owner("assets/memory/encoder.tflite"), "memory")
        self.assertEqual(owner("assets/voice/model.ksm"), "voice")
        self.assertEqual(owner("assets/com/tom_roush/pdfbox/resources/font"), "documents")
        self.assertTrue(skip("META-INF/CERT.RSA"))
        self.assertTrue(skip("classes12.dex"))
        self.assertFalse(skip("META-INF/services/provider"))

"""Synthetic companion contract tests. No SDK, native compilation or device required."""
import hashlib
import io
import json
import struct
import unittest
from unittest.mock import patch
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED

import companion_payload as gate


def library(abi):
    machine = {"arm64-v8a": 183, "x86_64": 62}[abi]
    return b"\x7fELF\x02\x01\x01".ljust(16, b"\0") + struct.pack("<HH", 3, machine) + bytes(44)


def archive(entries, compressed=None):
    buffer = io.BytesIO()
    with ZipFile(buffer, "w") as apk:
        for path, data in entries.items():
            apk.writestr(path, data, ZIP_DEFLATED if path == compressed else ZIP_STORED)
    return buffer


def fixture(kind):
    files = {"AndroidManifest.xml": b"manifest", "classes.dex": b"code"}
    for name, pins in gate.requirements(kind).items():
        files[name] = b"vendor" if pins else library(name.split("/")[1])
    return files


class CompanionPayloadTest(unittest.TestCase):
    def test_each_required_file_is_mandatory(self):
        for kind in ("local", "voice", "memory"):
            files = fixture(kind)
            for name in files:
                with self.subTest(kind=kind, name=name), self.assertRaises(ValueError) as failure:
                    gate.validate(kind, archive({n: data for n, data in files.items() if n != name}))
                self.assertIn("Missing required payload", str(failure.exception))
                self.assertIn(name, str(failure.exception))

    def test_independent_runtime_boundaries(self):
        local = gate.requirements("local")
        self.assertIn("lib/arm64-v8a/libgptmobile_gguf.so", local)
        self.assertIn("lib/arm64-v8a/liblitertlm_jni.so", local)
        self.assertIn("lib/arm64-v8a/libLiteRtDispatch_Qualcomm.so", local)
        self.assertIn("lib/arm64-v8a/libQnnHtpPrepare.so", local)
        self.assertIn("assets/local-runtime-native-libraries.json", local)
        for version in (73, 75, 79, 81):
            for part in ("Stub", "Skel"):
                self.assertIn(f"lib/arm64-v8a/libQnnHtpV{version}{part}.so", local)
        voice = gate.requirements("voice")
        memory = gate.requirements("memory")
        for abi in ("arm64-v8a", "x86_64"):
            for name in ("timed_kokoro", "moonshine-jni", "moonshine", "onnxruntime"):
                self.assertIn(f"lib/{abi}/lib{name}.so", voice)
            self.assertIn(f"lib/{abi}/libmediapipe_tasks_jni.so", memory)
        self.assertIn("assets/memory/universal_sentence_encoder.tflite", memory)
        self.assertTrue(set(local).isdisjoint(voice))
        self.assertTrue(set(memory).isdisjoint(voice))

    def test_vendor_replacement_fails_despite_matching_name(self):
        for kind in ("local", "voice"):
            with self.subTest(kind=kind), self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                gate.validate(kind, archive(fixture(kind)))

    def test_complete_voice_fixture_and_wrong_abi(self):
        files = fixture("voice")
        pins = {name: (hashlib.sha256(files[name]).hexdigest(),) if required else ()
                for name, required in gate.requirements("voice").items()}
        with patch.object(gate, "requirements", return_value=pins):
            self.assertEqual(gate.validate("voice", archive(files))["checked"], sorted(pins))
            files["lib/x86_64/libtimed_kokoro.so"] = library("arm64-v8a")
            with self.assertRaisesRegex(ValueError, "wrong ABI"):
                gate.validate("voice", archive(files))

    def test_rejects_empty_gguf_engine(self):
        files = fixture("local")
        files["lib/arm64-v8a/libgptmobile_gguf.so"] = b""
        with self.assertRaisesRegex(ValueError, "Invalid shared library"):
            gate.validate("local", archive(files))

    def test_model_must_be_pinned_and_uncompressed(self):
        model = json.loads(gate.MODEL.read_bytes())["memory"]
        path = "assets/memory/" + model["filename"]
        files = fixture("memory")
        files[path] = bytes(model["bytes"])
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            gate.validate("memory", archive(files))
        with self.assertRaisesRegex(ValueError, "uncompressed"):
            gate.validate("memory", archive(files, compressed=path))

    def test_memory_rejects_text_generator(self):
        files = fixture("memory")
        files["lib/arm64-v8a/libmediapipe_tasks_textgenai_jni.so"] = b"unused"
        with self.assertRaisesRegex(ValueError, "unused text generation"):
            gate.validate("memory", archive(files))

    def test_duplicate_entry_is_ambiguous(self):
        files = fixture("memory")
        apk = archive(files)
        with self.assertWarns(UserWarning), ZipFile(apk, "a") as output:
            output.writestr("classes.dex", b"shadow")
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            gate.validate("memory", apk)

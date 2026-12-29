"""Full-model CI preparation rejects ambiguous, incomplete and unpinned inputs."""
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import stat
import sys
import tempfile
import unittest
from unittest.mock import patch
import warnings
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import prepare_kokoro_native_host as host


class NativeHostInputsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.output = self.root / "output"
        self.output.mkdir()

    def ort(self, *, version="1.31.0", omit=None, extra=()):
        archive = self.root / "ort.zip"
        names = ["VERSION_NUMBER", "include/onnxruntime_c_api.h", "include/onnxruntime_cxx_api.h",
                 "include/onnxruntime_cxx_inline.h", "include/onnxruntime_ep_c_api.h", "lib/libonnxruntime.so"]
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(archive, "w") as package:
                for name in names:
                    if name != omit:
                        package.writestr(host.ORT_ROOT + "/" + name, version if name == "VERSION_NUMBER" else "fixture")
                for name, mode in extra:
                    member = zipfile.ZipInfo(name)
                    member.external_attr = mode << 16
                    package.writestr(member, "fixture")
        host.extract_ort(archive, self.output)

    def test_model_uses_only_exact_publisher_snapshot_and_production_pins(self):
        expected = {"model.int8.onnx", "voices.bin", "tokens.txt", "lexicon-us-en.txt", "lexicon-gb-en.txt", "LICENSE"}
        base = "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2/"
        with patch.object(host, "checked_download") as download:
            host.prepare_model(self.output)
        self.assertEqual(expected, {call.args[1].name for call in download.call_args_list})
        self.assertEqual(len(expected), download.call_count)
        for call in download.call_args_list:
            record, path = call.args
            self.assertEqual(self.output, path.parent)
            self.assertEqual(base + path.name, record["url"])
            self.assertEqual(host.MODEL_FILES[path.name]["bytes"], record["bytes"])
            self.assertRegex(record["sha256"], r"^[0-9a-f]{64}$")
            self.assertEqual(host.MODEL_FILES[path.name]["sha256"], record["sha256"])

    def test_model_rejects_traversal_before_download(self):
        for name in ("../model", "/model", "subdir/model", "subdir\\model", "."):
            with self.subTest(name=name), patch.object(host, "MODEL_FILES", {name: {}}), \
                    patch.object(host, "checked_download") as download:
                with self.assertRaisesRegex(ValueError, "Unsafe"):
                    host.prepare_model(self.output)
                download.assert_not_called()

    def test_model_size_or_hash_failure_discards_all_staged_inputs(self):
        # Run the real model transfer verifier after a first successful file.
        pins = {name: {"bytes": 4, "sha256": hashlib.sha256(b"GOOD").hexdigest()}
                for name in ("model.int8.onnx", "voices.bin")}
        checked_download = host.checked_download

        def download(record, target):
            if target.parent.name == "pack":
                return checked_download(record, target)
            target.write_bytes(b"fixture archive")
            return target

        for data, error in ((b"GOOD!", "exceeds"), (b"GOO", "mismatch"), (b"BAD!", "mismatch")):
            def response(url):
                stream = io.BytesIO(b"GOOD" if url.endswith("/model.int8.onnx") else data)
                stream.geturl = lambda: url
                return stream

            destination = self.root / "prepared"
            with self.subTest(data=data), patch.object(host, "MODEL_FILES", pins), \
                    patch.object(host, "checked_download", side_effect=download), \
                    patch("build_qualcomm_dispatch_candidate.open_pinned_download", side_effect=response) as network, \
                    patch.object(host, "native_preparer"), patch.object(host, "prepare_asr"), \
                    patch.object(host, "extract_ort"), patch.object(host, "prepare_qnn") as qnn:
                with self.assertRaisesRegex(ValueError, error):
                    host.prepare(destination)
                self.assertEqual(2, network.call_count)
                qnn.assert_not_called()
                self.assertFalse(destination.exists())
                self.assertFalse(list(self.root.glob(".kokoro-native-*")))

    def test_ort_requires_real_header_library_and_matching_version_inventory(self):
        self.ort()
        self.assertEqual("1.31.0", (self.output / "VERSION_NUMBER").read_text())
        for options in ({"omit": "lib/libonnxruntime.so"}, {"version": "1.28.0"}):
            with self.subTest(options=options), tempfile.TemporaryDirectory(dir=self.root) as output:
                self.output = Path(output)
                with self.assertRaisesRegex(ValueError, "incomplete or mismatched"):
                    self.ort(**options)

    def test_ort_duplicate_symlink_and_path_traversal_are_rejected(self):
        entries = [(host.ORT_ROOT + "/lib/libonnxruntime.so", stat.S_IFREG),
                   (host.ORT_ROOT + "/include/linked.h", stat.S_IFLNK),
                   (host.ORT_ROOT + "/../escape", stat.S_IFREG)]
        for entry in entries:
            with self.subTest(entry=entry), tempfile.TemporaryDirectory(dir=self.root) as output:
                self.output = Path(output)
                with self.assertRaisesRegex(ValueError, "Invalid or duplicate|Unsafe"):
                    self.ort(extra=[entry])

    def test_failed_download_does_not_publish_partial_input_directory(self):
        destination = self.root / "prepared"
        def fail(record, path):
            path.write_bytes(b"partial")
            raise ValueError("download mismatch")
        with patch.object(host, "checked_download", side_effect=fail):
            with self.assertRaisesRegex(ValueError, "download mismatch"):
                host.prepare(destination)
        self.assertFalse(destination.exists())
        self.assertFalse(list(self.root.glob(".kokoro-native-*")))

    def test_asr_headers_use_the_sdk_manifest_instead_of_the_host_wheel_manifest(self):
        class SdkReached(Exception):
            pass

        approved = json.loads((host.ROOT / "docs/audits/qualcomm-dispatch-inputs.json").read_text())
        publisher = json.loads(host.QNN_HOST_MANIFEST.read_text())
        self.assertNotIn("dispatchBuild", publisher)
        self.assertEqual(publisher["publisherSha256"], publisher["downloadedSha256"])

        def inspect_manifest(output, manifest):
            self.assertEqual(host.QNN_SDK_MANIFEST, manifest)
            self.assertNotEqual(host.QNN_HOST_MANIFEST, manifest)
            sdk = json.loads(manifest.read_text())
            self.assertEqual(approved["qairtSdkVersion"], sdk["dispatchBuild"]["qairtSdkVersion"])
            self.assertEqual(approved["qnnHeadersSha256"], sdk["qairtSdk"]["qnnHeadersSha256"])
            raise SdkReached()

        destination = self.root / "prepared"
        with patch.object(host, "checked_download"), patch.object(host, "native_preparer") as native:
            native.return_value.prepare.side_effect = inspect_manifest
            with self.assertRaises(SdkReached):
                host.prepare(destination)
        self.assertFalse(destination.exists())
        self.assertFalse(list(self.root.glob(".kokoro-native-*")))

    def test_host_preparation_routes_sdk_headers_and_host_libraries_to_their_own_manifests(self):
        native = host.native_preparer()
        actual_header_spec = importlib.util.spec_from_file_location(
            "actual_asr_qnn_headers", native.HERE / "prepare_asr_qnn_headers.py")
        actual_headers = importlib.util.module_from_spec(actual_header_spec)
        actual_header_spec.loader.exec_module(actual_headers)
        sdk_manifest = host.ROOT / "docs/audits/qnn-runtime-candidate.json"
        sdk = json.loads(sdk_manifest.read_text())
        observed_headers, observed_libraries = [], []

        def prepare_headers(manifest, output):
            record = json.loads(manifest.read_text())
            self.assertEqual(record["dispatchBuild"]["qnnHeadersSha256"], record["qairtSdk"]["qnnHeadersSha256"])
            observed_headers.append((manifest, output.name))

        class HeaderBoundary:
            def create_module(self, spec):
                return None

            def exec_module(self, module):
                module.sdk_manifest = actual_headers.sdk_manifest
                module.prepare = prepare_headers

        header_spec = importlib.util.spec_from_loader("asr_qnn_headers", HeaderBoundary())

        def download(record, target):
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(b"archive boundary fixture")
            return target

        def prepare_libraries(manifest, output):
            record = json.loads(manifest.read_text())
            self.assertEqual(record["publisherSha256"], record["downloadedSha256"])
            observed_libraries.append(manifest)

        destination = self.root / "prepared"
        # Exercise the actual host orchestrator and ASR dependency preparer.
        # Only archive/network and SDK extraction boundaries are replaced.
        with patch.object(host, "native_preparer", return_value=native), \
                patch.object(host, "checked_download", side_effect=download), \
                patch.object(native, "checked_download", side_effect=download), \
                patch.object(native.importlib.util, "spec_from_file_location", return_value=header_spec), \
                patch.object(host, "prepare_asr"), \
                patch.object(host, "extract_ort"), \
                patch.object(host, "prepare_qnn", side_effect=prepare_libraries):
            host.prepare(destination)
        self.assertEqual([(sdk_manifest, "asr-qairt-" + sdk["dispatchBuild"]["qairtSdkVersion"])], observed_headers)
        self.assertEqual([host.QNN_HOST_MANIFEST], observed_libraries)
        self.assertNotEqual(sdk_manifest, host.QNN_HOST_MANIFEST)
        receipt = json.loads((destination / "inputs.json").read_text())
        self.assertEqual({"repository": host.MODEL_REPOSITORY, "commit": host.MODEL_COMMIT}, receipt["model"])
        self.assertEqual(host.MODEL_FILES, receipt["modelFiles"])
        self.assertEqual(set(host.MODEL_FILES), {p.name for p in (destination / "pack").iterdir()})
        self.assertEqual(host.digest(host.QNN_HOST_MANIFEST), receipt["qnnPublisherManifestSha256"])
        self.assertEqual(host.digest(sdk_manifest), receipt["qnnSdkManifestSha256"])
        self.assertFalse(receipt["modelExecuted"])
        self.assertFalse(receipt["physicalDeviceQualified"])

    def test_host_pins_remain_the_actual_production_native_and_model_inputs(self):
        cmake = (host.ROOT / "local-kokoro-runtime/src/main/cpp/CMakeLists.txt").read_text()
        for record in host.DEPENDENCIES:
            for key in ("url", "file", "sha256"):
                self.assertIn(record[key], cmake)
        model_source = (host.ROOT / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/KokoroModelPack.kt").read_text()
        variant_source = (host.ROOT / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/KokoroModelVariant.kt").read_text()
        self.assertIn(host.MODEL_COMMIT, variant_source)
        self.assertIn(host.MODEL_REPOSITORY.split("/")[-1], variant_source)
        for record in host.MODEL_FILES.values():
            self.assertIn(record["sha256"], model_source)
            self.assertIn(f'{record["bytes"]:_}', model_source + variant_source)
        self.assertIn(f'{sum(record["bytes"] for record in host.MODEL_FILES.values()):_}', model_source)

    def test_full_native_context_execution_is_a_required_workflow_job(self):
        workflow = (host.ROOT / ".github/workflows/speech-engine-smoke.yml").read_text()
        job = workflow.split("  native_context:\n", 1)[1].split("  checkpoint:\n", 1)[0]
        self.assertIn("kokoro_native_profile_lifecycle.py", job)
        self.assertIn("--qnn-version 2.8.0", job)
        self.assertIn("--pack", job)
        self.assertNotIn("continue-on-error", job)
        self.assertNotIn("    if:", job.split("    steps:", 1)[0])
        runner = (host.ROOT / "local-kokoro-runtime/src/testHost/kokoro_native_profile_lifecycle.py").read_text()
        self.assertIn('results["context_roundtrip"] = run(', runner)
        self.assertIn('"dev.melo.kokoro.KokoroNativeContextIntegration"', runner)
        self.assertIn("all(code == 0 for code in results.values())", runner)


if __name__ == "__main__":
    unittest.main()

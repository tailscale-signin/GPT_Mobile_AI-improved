from contextlib import redirect_stderr, redirect_stdout
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import check_mediapipe_android_smoke as smoke


RUN_ID = "12345678-1234-4234-9234-123456789abc"
SOURCE = "b" * 40


def word_coverage(words=12):
    return {
        "measurement_scope": "SOURCE_WORD_SPANS_ONLY", "timing_provenance": "SDK_ESTIMATED",
        "acoustic_alignment": "NOT_MEASURED", "expected_words": words, "covered_words": words,
        "individually_timed_words": words, "grouped_word_spans": 0, "partial_word_spans": 0,
        "provisional_word_spans": 0, "complete": True,
    }


def caption_publication(frames=72000, words=12):
    return {
        "measurement_scope": "SDK_PACKET_PUBLICATION_ONLY", "caption_staging_enabled": True,
        "first_cue_count": words, "first_cues_before_pcm": True, "pcm_frames": frames,
        "acoustic_alignment": "NOT_MEASURED",
    }


def native_receipt(engine="phonon", run_id=RUN_ID, abi="x86_64", delegate="CPU"):
    model = smoke.MODELS[engine]
    receipt = {
        "schema": "mediapipe-android-jni-smoke-v3",
        "scope": "android_jni_checkpoint_smoke",
        "status": "passed",
        "engine": engine.upper().replace("-", "_"),
        "available_voice_ids": model["required_voices"],
        "runtime": "mediapipe-tasks-audio-1.2.3",
        "run_id": run_id,
        "model_sha256": model["sha256"],
        "model_bytes": model["bytes"],
        "requested_delegate": delegate,
        "sample_rate_hz": 24000,
        "utf8_estimated_cue_observed": True,
        "caption_word_coverage": word_coverage(),
        "recovered_caption_word_coverage": word_coverage(),
        "caption_publication": caption_publication(),
        "recovered_caption_publication": caption_publication(),
        "abis": abi,
        "frames": 72000,
        "recovered_frames": 72000,
        "emitted_chunks": 3,
        "prepare_ms": 1000,
        "first_pcm_ms": 200,
        "cancel_before_first_read": "end_of_stream",
        "cancel_after_first_chunk": "native_cancelled",
        "incremental_stream": incremental_receipt(),
        "incremental_stream_after_cancellation": incremental_receipt(),
        "incremental_cancel_before_first_read": "end_of_stream",
        "incremental_cancel_while_waiting_for_text": {
            "outcome": "native_cancelled", "input_open_at_cancel": True,
            "finish_input_calls": 0, "first_pcm_observed": True,
            "input_owner_retired": True, "stream_closed": True, "total_ms": 500,
        },
    }
    if engine == "kokoro":
        receipt["configured_backend"] = f"LITERT_KOKORO_{delegate}"
        receipt["french_preview_frames"] = 12000
        receipt["french_preview"] = {
            "voice_id": "ff_siwis", "frames": 12000, "first_pcm_ms": 120, "rms": .1,
            "peak": .8, "clipped_samples": 0, "non_silent_samples": 11600,
            "caption_word_coverage": word_coverage(8),
            "caption_publication": caption_publication(12000, 8),
        }
        receipt["application_playback"] = {
            "requested_delegate": delegate, "kernel_placement": "unreported_by_task",
            "voice_id": "af_heart", "speaking_rate": 1, "first_audio_track_write_ms": 200,
            "first_presented_audio_ms": 240, "clock_basis": "audio_timestamp",
            "presented_before_last_text": True, "pronunciation_reached_sdk": True,
            "source_caption_ranges_presented": True, "finish_input_calls": 1, "stream_closed": True,
        }
    if engine == "pocket-multilingual":
        receipt["french_preview_frames"] = 12000
        receipt["french_preview"] = {
            "voice_id": "estelle", "frames": 12000, "first_pcm_ms": 120, "rms": .1,
            "peak": .8, "clipped_samples": 0, "non_silent_samples": 11600,
            "caption_word_coverage": word_coverage(8),
            "caption_publication": caption_publication(12000, 8),
        }
    return receipt


def incremental_receipt():
    return {
        "input_mode": "incremental", "input_utf8_bytes": len(smoke.FIXTURE.encode("utf-8")),
        "input_sha256": hashlib.sha256(smoke.FIXTURE.encode("utf-8")).hexdigest(),
        "text_delta_count": 2, "finish_input_calls": 1,
        "first_pcm_before_finish_input": True, "full_input_cues_observed": True,
        "caption_word_coverage": word_coverage(),
        "caption_publication": caption_publication(),
        "stream_closed": True, "frames": 72000, "emitted_chunks": 3, "first_pcm_ms": 200,
    }


def packets(receipt, *, code=0):
    identity = f"INSTRUMENTATION_STATUS: class={smoke.TEST_CLASS}\nINSTRUMENTATION_STATUS: test={smoke.TEST_METHOD}\n"
    return (
        identity + "INSTRUMENTATION_STATUS_CODE: 1\n"
        + smoke.RECEIPT_PREFIX + json.dumps(receipt) + "\nINSTRUMENTATION_STATUS_CODE: 2\n"
        + identity + f"INSTRUMENTATION_STATUS_CODE: {code}\n"
        + "INSTRUMENTATION_CODE: -1\n"
    )


def fixture(directory, engine="phonon", source=SOURCE, abi="x86_64", delegate="CPU"):
    apks = directory / "apks"
    apks.mkdir()
    manifest = {"schema": "native-smoke-apks-v1", "source_revision": source, "apks": {}}
    # Controlled binary identities test the transport gate, not APK execution.
    for name in (f"app-{abi}.apk", "test.apk"):
        data = ("fixture-" + name).encode()
        (apks / name).write_bytes(data)
        manifest["apks"][name] = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
    (apks / "manifest.json").write_text(json.dumps(manifest))
    evidence = directory / "evidence"
    evidence.mkdir()
    provisioning = {
        "schema": "mediapipe-speech-checkpoint-smoke-v1",
        "engine": engine,
        "runtime_version": "1.2.3",
        "model": smoke.MODELS[engine],
        "status": "model_verified",
        "inference_executed": False,
    }
    (evidence / "provisioning.json").write_text(json.dumps(provisioning))
    (evidence / "instrumentation.txt").write_text(packets(native_receipt(engine, abi=abi, delegate=delegate)))
    return apks, evidence


class MediaPipeAndroidReceiptTest(unittest.TestCase):
    def test_enabled_captions_require_first_metadata_before_its_pcm_without_acoustic_claims(self):
        receipt = native_receipt("pocket")
        for label in ("caption_publication", "recovered_caption_publication"):
            missing = dict(receipt)
            del missing[label]
            with self.subTest(label=label), self.assertRaisesRegex(ValueError, "Missing enabled caption"):
                smoke.check_receipt(missing, "pocket", RUN_ID)
            for field, value in (("caption_staging_enabled", False), ("first_cues_before_pcm", False),
                                 ("pcm_frames", 1), ("acoustic_alignment", "VERIFIED"),
                                 ("first_cue_count", 0), ("first_cue_count", True)):
                changed = receipt | {label: receipt[label] | {field: value}}
                with self.subTest(label=label, field=field, value=value), self.assertRaises(ValueError):
                    smoke.check_receipt(changed, "pocket", RUN_ID)
        for label in ("incremental_stream", "incremental_stream_after_cancellation"):
            changed = receipt | {label: receipt[label] | {"caption_publication": None}}
            with self.subTest(label=label), self.assertRaisesRegex(ValueError, "Missing enabled caption"):
                smoke.check_receipt(changed, "pocket", RUN_ID)
        multilingual = native_receipt("pocket-multilingual")
        changed = multilingual | {"french_preview": multilingual["french_preview"] | {"caption_publication": None}}
        with self.assertRaisesRegex(ValueError, "Missing enabled caption"):
            smoke.check_receipt(changed, "pocket-multilingual", RUN_ID)

    def test_first_and_last_cues_cannot_qualify_missing_middle_or_grouped_words(self):
        receipt = native_receipt("pocket")
        for key in ("caption_word_coverage", "recovered_caption_word_coverage"):
            for changes in ({"individually_timed_words": 2, "covered_words": 2},
                            {"grouped_word_spans": 1}, {"partial_word_spans": 1},
                            {"provisional_word_spans": 1}, {"expected_words": 2},
                            {"complete": False}, {"individually_timed_words": True}):
                with self.subTest(key=key, changes=changes), self.assertRaisesRegex(ValueError, "Source word coverage"):
                    smoke.check_receipt(receipt | {key: receipt[key] | changes}, "pocket", RUN_ID)
        for key in ("incremental_stream", "incremental_stream_after_cancellation"):
            changed = receipt[key] | {"caption_word_coverage": word_coverage() | {"individually_timed_words": 2}}
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "Source word coverage"):
                smoke.check_receipt(receipt | {key: changed}, "pocket", RUN_ID)

    def test_missing_word_coverage_and_acoustic_claims_fail_the_structural_smoke_gate(self):
        receipt = native_receipt("pocket-multilingual")
        smoke.check_receipt(receipt, "pocket-multilingual", RUN_ID)
        with self.assertRaisesRegex(ValueError, "schema"):
            smoke.check_receipt(receipt | {"schema": "mediapipe-android-jni-smoke-v2"}, "pocket-multilingual", RUN_ID)
        for field, value in (("acoustic_alignment", "PERFECT"), ("timing_provenance", "ACOUSTIC_MEASURED"),
                             ("measurement_scope", "ACOUSTIC_WORD_ALIGNMENT")):
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, "Source word coverage"):
                smoke.check_receipt(receipt | {"caption_word_coverage": word_coverage() | {field: value}}, "pocket-multilingual", RUN_ID)
        for field in word_coverage():
            coverage = word_coverage()
            del coverage[field]
            with self.subTest(missing=field), self.assertRaisesRegex(ValueError, "Source word coverage"):
                smoke.check_receipt(receipt | {"caption_word_coverage": coverage}, "pocket-multilingual", RUN_ID)
        for coverage in (None, word_coverage(8) | {"individually_timed_words": 7}):
            with self.subTest(french=coverage), self.assertRaises(ValueError):
                smoke.check_receipt(receipt | {"french_preview": receipt["french_preview"] | {"caption_word_coverage": coverage}}, "pocket-multilingual", RUN_ID)

    def test_multilingual_requires_every_advertised_voice_and_the_actual_french_voice(self):
        receipt = native_receipt("pocket-multilingual")
        smoke.check_receipt(receipt, "pocket-multilingual", RUN_ID)
        for changes in ({"available_voice_ids": ["alba"]}, {"available_voice_ids": None},
                        {"french_preview": {**receipt["french_preview"], "voice_id": "ff_siwis"}},
                        {"requested_delegate": "GPU"}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                smoke.check_receipt(receipt | changes, "pocket-multilingual", RUN_ID)


    def test_kokoro_requires_playback_head_progress_before_second_text_and_original_caption_ranges(self):
        receipt = native_receipt("kokoro")
        smoke.check_receipt(receipt, "kokoro", RUN_ID)
        for key, invalid in (
            ("first_audio_track_write_ms", -1), ("first_presented_audio_ms", 199),
            ("clock_basis", "queued"), ("presented_before_last_text", False),
            ("pronunciation_reached_sdk", False), ("source_caption_ranges_presented", False),
            ("speaking_rate", 1.25), ("stream_closed", False),
        ):
            with self.subTest(key=key), self.assertRaises(ValueError):
                smoke.check_receipt({**receipt, "application_playback": {**receipt["application_playback"], key: invalid}}, "kokoro", RUN_ID)
        del receipt["application_playback"]
        with self.assertRaises(ValueError):
            smoke.check_receipt(receipt, "kokoro", RUN_ID)

    def test_requested_accelerator_requires_matching_app_playback_and_valid_french_pcm(self):
        for delegate in ("GPU", "NPU"):
            receipt = native_receipt("kokoro", abi="arm64-v8a", delegate=delegate)
            smoke.check_receipt(receipt, "kokoro", RUN_ID, "arm64-v8a", delegate)
            for field, value in (("requested_delegate", "CPU"), ("configured_backend", "LITERT_KOKORO_CPU"),
                                 ("abis", "x86_64"), ("french_preview", None), ("french_preview_frames", 1)):
                with self.subTest(delegate=delegate, field=field), self.assertRaises(ValueError):
                    smoke.check_receipt(receipt | {field: value}, "kokoro", RUN_ID, "arm64-v8a", delegate)
            for field, value in (("voice_id", "af_heart"), ("clipped_samples", 1), ("non_silent_samples", 0),
                                 ("peak", 1.2), ("rms", float("nan")), ("first_pcm_ms", -1)):
                with self.subTest(delegate=delegate, field=field), self.assertRaises(ValueError):
                    bad = receipt | {"french_preview": receipt["french_preview"] | {field: value}}
                    smoke.check_receipt(bad, "kokoro", RUN_ID, "arm64-v8a", delegate)
            for field, value in (("requested_delegate", "CPU"), ("kernel_placement", "hardware_verified")):
                with self.subTest(delegate=delegate, field=field), self.assertRaises(ValueError):
                    bad = receipt | {"application_playback": receipt["application_playback"] | {field: value}}
                    smoke.check_receipt(bad, "kokoro", RUN_ID, "arm64-v8a", delegate)

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.apks, self.evidence = fixture(self.directory)
        self.output = self.evidence / "instrumentation.txt"

    def check(self, content, engine="phonon"):
        self.output.write_text(content)
        with redirect_stdout(io.StringIO()):
            return smoke.check_results(self.output, engine, RUN_ID)

    def test_each_engine_requires_its_named_test_and_exact_checkpoint(self):
        for engine in ("kokoro", "phonon", "pocket", "pocket-multilingual"):
            with self.subTest(engine=engine):
                self.assertEqual(engine.upper().replace("-", "_"), self.check(packets(native_receipt(engine)), engine)["engine"])
        self.check(packets(native_receipt()).replace("\n", "\r\n"))

    def test_empty_skipped_aborted_and_incomplete_tests_cannot_pass(self):
        valid = packets(native_receipt())
        invalid = [
            "INSTRUMENTATION_CODE: -1\n",
            valid.replace(smoke.TEST_METHOD, "anotherTest"),
            valid.replace("INSTRUMENTATION_STATUS_CODE: 0", "INSTRUMENTATION_STATUS_CODE: -4"),
            valid.replace("INSTRUMENTATION_STATUS_CODE: 0", "INSTRUMENTATION_STATUS_CODE: -2"),
            valid.replace("INSTRUMENTATION_CODE: -1\n", ""),
            valid + "INSTRUMENTATION_ABORTED: Native process crashed\n",
            valid + "INSTRUMENTATION_CODE: -1\n",
        ]
        for content in invalid:
            with self.subTest(content=content), self.assertRaises(ValueError):
                self.check(content)

    def test_missing_duplicate_and_malformed_native_receipts_cannot_pass(self):
        valid = packets(native_receipt())
        line = next(line for line in valid.splitlines() if line.startswith(smoke.RECEIPT_PREFIX))
        invalid = [
            valid.replace(line + "\n", ""),
            valid.replace(line, line + "\n" + line),
            valid.replace(line, smoke.RECEIPT_PREFIX + "{bad"),
            valid.replace(line, smoke.RECEIPT_PREFIX + '{"status":"passed","status":"failed"}'),
            valid.replace(line, smoke.RECEIPT_PREFIX + '{"first_pcm_ms":NaN}'),
        ]
        for content in invalid:
            with self.subTest(content=content), self.assertRaises(ValueError):
                self.check(content)

    def test_wrong_identity_or_missing_pcm_cancellation_recovery_evidence_fails(self):
        changes = {
            "schema": "mediapipe-android-jni-smoke-v1",
            "run_id": "87654321-1234-4234-9234-123456789abc",
            "engine": "KOKORO",
            "runtime": "different-runtime",
            "model_sha256": "0" * 64,
            "model_bytes": 1,
            "requested_delegate": "GPU",
            "sample_rate_hz": 16000,
            "utf8_estimated_cue_observed": False,
            "abis": "arm64-v8a",
            "frames": 0,
            "recovered_frames": 0,
            "emitted_chunks": 0,
            "prepare_ms": -1,
            "first_pcm_ms": True,
            "cancel_before_first_read": "failed",
            "cancel_after_first_chunk": "unrelated_native_error",
            "incremental_cancel_before_first_read": "unrelated_native_error",
        }
        for key, value in changes.items():
            with self.subTest(field=key), self.assertRaises(ValueError):
                self.check(packets(native_receipt() | {key: value}))
        for key in native_receipt():
            changed = native_receipt()
            del changed[key]
            with self.subTest(missing=key), self.assertRaises(ValueError):
                self.check(packets(changed))

    def test_provisioning_requires_verified_pinned_model_without_inference_claim(self):
        path = self.evidence / "provisioning.json"
        valid = json.loads(path.read_text())
        smoke.verify_provisioning(path, "phonon")
        for field, value in (("engine", "kokoro"), ("status", "passed"), ("inference_executed", True), ("model", {})):
            path.write_text(json.dumps(valid | {field: value}))
            with self.subTest(field=field), self.assertRaises((ValueError, RuntimeError)):
                smoke.verify_provisioning(path, "phonon")

    def test_apks_are_bound_to_source_size_and_content_before_installation(self):
        smoke.verify_apks(self.apks, SOURCE)
        with self.assertRaisesRegex(ValueError, "source commit"):
            smoke.verify_apks(self.apks, "c" * 40)
        path = self.apks / "app-x86_64.apk"
        original = path.read_bytes()
        path.write_bytes(b"x" * len(original))
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            smoke.verify_apks(self.apks, SOURCE)
        path.write_bytes(original + b"x")
        with self.assertRaisesRegex(ValueError, "size"):
            smoke.verify_apks(self.apks, SOURCE)

    def test_incremental_and_recovery_require_real_input_order_full_text_and_retirement(self):
        changes = {
            "input_mode": "single_input", "input_utf8_bytes": 1,
            "input_sha256": "0" * 64, "text_delta_count": 1, "finish_input_calls": 0,
            "first_pcm_before_finish_input": False, "full_input_cues_observed": False,
            "stream_closed": False, "frames": 0, "emitted_chunks": 0, "first_pcm_ms": -1,
        }
        for label in ("incremental_stream", "incremental_stream_after_cancellation"):
            for key, value in changes.items():
                receipt = native_receipt()
                receipt[label][key] = value
                with self.subTest(stream=label, field=key), self.assertRaises(ValueError):
                    self.check(packets(receipt))
            for key in incremental_receipt():
                receipt = native_receipt()
                del receipt[label][key]
                with self.subTest(stream=label, missing=key), self.assertRaises(ValueError):
                    self.check(packets(receipt))

    def test_open_input_cancellation_requires_unfinished_input_and_both_retired_owners(self):
        changes = {
            "outcome": "unrelated_error", "input_open_at_cancel": False,
            "finish_input_calls": 1, "first_pcm_observed": False,
            "input_owner_retired": False, "stream_closed": False, "total_ms": 300_001,
        }
        for key, value in changes.items():
            receipt = native_receipt()
            receipt["incremental_cancel_while_waiting_for_text"][key] = value
            with self.subTest(field=key), self.assertRaises(ValueError):
                self.check(packets(receipt))
        for key in changes:
            receipt = native_receipt()
            del receipt["incremental_cancel_while_waiting_for_text"][key]
            with self.subTest(missing=key), self.assertRaises(ValueError):
                self.check(packets(receipt))

    def run_checker(self, process_exit=0):
        arguments = [
            "--engine", "phonon", "--instrumentation-output", str(self.output),
            "--provisioning-receipt", str(self.evidence / "provisioning.json"),
            "--apk-dir", str(self.apks), "--source-revision", SOURCE, "--run-id", RUN_ID,
            "--process-exit", str(process_exit), "--status-output", str(self.evidence / "status.json"),
        ]
        with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            return smoke.main(arguments)

    def test_failed_process_or_missing_output_replaces_prior_success(self):
        status = self.evidence / "status.json"
        self.assertEqual(0, self.run_checker())
        self.assertEqual("PASSED", json.loads(status.read_text())["status"])
        self.assertEqual(1, self.run_checker(process_exit=124))
        failed = json.loads(status.read_text())
        self.assertEqual("NOT_VERIFIED", failed["status"])
        self.assertNotIn("native_receipt", failed)
        self.assertEqual(0, self.run_checker())
        self.output.unlink()
        self.assertEqual(1, self.run_checker())
        self.assertEqual("NOT_VERIFIED", json.loads(status.read_text())["status"])


class MediaPipeAndroidRunnerTest(unittest.TestCase):
    def run_fixture(self, *, engine="phonon", skipped=False, native_exit=0, abi="x86_64", delegate="CPU"):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        directory = Path(temporary.name)
        revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        apks, evidence = fixture(directory, engine, revision, abi, delegate)
        models, binary = directory / "models", directory / "bin"
        models.mkdir()
        binary.mkdir()
        (models / smoke.MODELS[engine]["file_name"]).write_bytes(b"device hashing belongs to the real JNI test")
        adb = binary / "adb"
        adb.write_text(f"#!{sys.executable}\n" + textwrap.dedent('''\
            import json, os, sys
            from pathlib import Path
            arguments = sys.argv[1:]
            with Path(os.environ["SMOKE_TEST_ADB_CALLS"]).open("a") as log:
                log.write(json.dumps(arguments) + "\\n")
            if arguments[:3] == ["shell", "am", "instrument"]:
                options = {arguments[i + 1]: arguments[i + 2] for i, item in enumerate(arguments) if item == "-e"}
                expected = os.environ["SMOKE_TEST_IDENTITY"]
                assert options["class"] == expected
                assert options["mediapipeSmokeEngine"] == os.environ["SMOKE_TEST_ENGINE"]
                receipt = json.loads(os.environ["SMOKE_TEST_RECEIPT"])
                assert options["mediapipeSmokeDelegate"] == receipt["requested_delegate"]
                assert options["mediapipeSmokeIsolatedModel"] == "true"
                receipt["run_id"] = options["mediapipeSmokeRunId"]
                owner, method = expected.split("#")
                identity = f"INSTRUMENTATION_STATUS: class={owner}\\nINSTRUMENTATION_STATUS: test={method}\\n"
                print(identity + "INSTRUMENTATION_STATUS_CODE: 1")
                print("INSTRUMENTATION_STATUS: mediapipe_smoke_evidence=" + json.dumps(receipt))
                print("INSTRUMENTATION_STATUS_CODE: 2")
                code = -4 if os.environ["SMOKE_TEST_SKIPPED"] == "true" else 0
                print(identity + f"INSTRUMENTATION_STATUS_CODE: {code}")
                print("INSTRUMENTATION_CODE: -1")
                raise SystemExit(int(os.environ["SMOKE_TEST_NATIVE_EXIT"]))
            print("Controlled adb boundary")
            '''))
        adb.chmod(0o755)
        calls = directory / "adb-calls.jsonl"
        environment = dict(
            os.environ,
            PATH=str(binary) + os.pathsep + os.environ["PATH"],
            MEDIAPIPE_SMOKE_MODEL_DIR=str(models), MEDIAPIPE_SMOKE_APK_DIR=str(apks),
            MEDIAPIPE_SMOKE_EVIDENCE_DIR=str(evidence), SMOKE_TEST_ADB_CALLS=str(calls),
            SMOKE_TEST_IDENTITY=smoke.TEST_CLASS + "#" + smoke.TEST_METHOD,
            MEDIAPIPE_SMOKE_ABI=abi, SMOKE_TEST_ENGINE=engine,
            SMOKE_TEST_RECEIPT=json.dumps(native_receipt(engine, abi=abi, delegate=delegate)),
            SMOKE_TEST_SKIPPED=str(skipped).lower(), SMOKE_TEST_NATIVE_EXIT=str(native_exit),
        )
        result = subprocess.run(["bash", "scripts/run_mediapipe_android_smoke.sh", engine, delegate], cwd=ROOT,
                                env=environment, text=True, capture_output=True, timeout=15)
        return result, evidence, [json.loads(line) for line in calls.read_text().splitlines()]

    def test_actual_runner_selects_each_named_engine_and_collects_bound_evidence(self):
        for engine in ("kokoro", "phonon", "pocket", "pocket-multilingual"):
            with self.subTest(engine=engine):
                result, evidence, calls = self.run_fixture(engine=engine)
                self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                status = json.loads((evidence / "status.json").read_text())
                invocation = json.loads((evidence / "invocation.json").read_text())
                self.assertEqual("PASSED", status["status"])
                self.assertEqual(engine.upper().replace("-", "_"), status["native_receipt"]["engine"])
                self.assertEqual(invocation["run_id"], status["native_receipt"]["run_id"])
                self.assertNotEqual(RUN_ID, invocation["run_id"])
                self.assertTrue(any(call[:3] == ["shell", "am", "force-stop"] for call in calls))
                self.assertTrue(any(call[:3] == ["shell", "rm", "-f"] for call in calls))

    def test_arm64_runner_passes_the_requested_delegate_from_install_through_output_verification(self):
        for delegate in ("GPU", "NPU"):
            with self.subTest(delegate=delegate):
                result, evidence, calls = self.run_fixture(engine="kokoro", abi="arm64-v8a", delegate=delegate)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertTrue(any(call[:2] == ["install", "-r"] and call[-1].endswith("/app-arm64-v8a.apk") for call in calls))
                status = json.loads((evidence / "status.json").read_text())
                self.assertEqual("PASSED", status["status"])
                self.assertEqual(f"android_arm64-v8a_{delegate.lower()}_jni_checkpoint_smoke", status["scope"])
                self.assertEqual(delegate, status["native_receipt"]["application_playback"]["requested_delegate"])
                pushed = next(call[-1] for call in calls if call[0] == "push")
                self.assertEqual(Path(pushed).parent.name, status["run_id"])
                self.assertFalse(any(call[0] == "logcat" for call in calls))

    def test_skips_and_nonzero_adb_exit_fail_even_with_success_shaped_receipt(self):
        for options in ({"skipped": True}, {"native_exit": 124}):
            with self.subTest(options=options):
                result, evidence, _ = self.run_fixture(**options)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual("NOT_VERIFIED", json.loads((evidence / "status.json").read_text())["status"])

    def test_manual_workflow_stages_a_separate_verified_arm64_pair_from_the_same_build(self):
        workflow = (ROOT / ".github/workflows/native-memory-smoke.yml").read_text()
        step = workflow.split("      - name: Stage one verified APK pair for every speech engine", 1)[1]
        command = textwrap.dedent(step.split("        run: |\n", 1)[1].split("      - name:", 1)[0])
        git_dir = subprocess.check_output(["git", "rev-parse", "--absolute-git-dir"], cwd=ROOT, text=True).strip()
        revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        mapping_bytes = b"dev.example.NativeSmoke -> a:\n    void run() -> a\n"
        for event in ("pull_request", "workflow_dispatch"):
            for mapping_present in (True, False):
                with self.subTest(event=event, mapping_present=mapping_present), tempfile.TemporaryDirectory() as directory:
                    build = Path(directory, "app/build")
                    root = build / "outputs/apk"
                    for name in ("nativeSmoke/app-x86_64.apk", "nativeSmoke/app-arm64-v8a.apk", "androidTest/nativeSmoke/instrumentation.apk"):
                        source = root / name
                        source.parent.mkdir(parents=True, exist_ok=True)
                        source.write_bytes(name.encode())
                    # The minified build supplies one mapping for both ABI packages.
                    mapping = build / "outputs/mapping/nativeSmoke/mapping.txt"
                    if mapping_present:
                        mapping.parent.mkdir(parents=True, exist_ok=True)
                        mapping.write_bytes(mapping_bytes)
                    result = subprocess.run(["bash", "-eu", "-c", command], cwd=directory,
                                            env={**os.environ, "GIT_DIR": git_dir, "GITHUB_EVENT_NAME": event},
                                            text=True, capture_output=True)
                    if not mapping_present:
                        self.assertNotEqual(0, result.returncode)
                        self.assertIn("Missing nativeSmoke R8 mapping", result.stderr)
                        self.assertFalse(any(build.glob("native-smoke-apks*/manifest.json")))
                        continue
                    self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                    outputs = {"x86_64": build / "native-smoke-apks"}
                    arm = build / "native-smoke-apks-arm64"
                    if event == "workflow_dispatch":
                        outputs["arm64-v8a"] = arm
                    else:
                        self.assertFalse(arm.exists())
                    for abi, output in outputs.items():
                        manifest = smoke.verify_apks(output, revision, abi)
                        self.assertEqual(mapping_bytes, (output / "mapping.txt").read_bytes())
                        self.assertEqual({"bytes": len(mapping_bytes), "sha256": hashlib.sha256(mapping_bytes).hexdigest()},
                                         manifest["mapping"])

    def test_workflow_sets_runner_paths_before_the_speech_artifact_download(self):
        workflow = (ROOT / ".github/workflows/native-memory-smoke.yml").read_text()
        speech = workflow.split("\n  speech:\n", 1)[1]
        job, steps = speech.split("    steps:\n", 1)
        self.assertNotIn("runner.", job, "Runner context is unavailable in job-level env")
        before_download, download = steps.split("      - name: Retrieve the verified APKs", 1)
        setup = before_download.split("      - name: Set speech smoke staging paths\n", 1)[1]
        command = textwrap.dedent(setup.split("        run: |\n", 1)[1])

        with tempfile.TemporaryDirectory(prefix="speech runner ") as directory:
            env_file = Path(directory) / "job env"
            env_file.write_text("EXISTING=preserved\n")
            subprocess.run(["bash", "-eu", "-c", command], check=True,
                           env={**os.environ, "RUNNER_TEMP": directory, "GITHUB_ENV": str(env_file)})
            values = dict(line.split("=", 1) for line in env_file.read_text().splitlines())
            self.assertEqual({
                "EXISTING": "preserved",
                "MEDIAPIPE_SMOKE_MODEL_DIR": str(Path(directory) / "mediapipe-speech-models"),
                "MEDIAPIPE_SMOKE_APK_DIR": str(Path(directory) / "native-smoke-apks"),
            }, values)
        self.assertIn("path: ${{ env.MEDIAPIPE_SMOKE_APK_DIR }}", download)
        self.assertIn('--model-dir "$MEDIAPIPE_SMOKE_MODEL_DIR"', download)

    def test_ci_reuses_one_minified_build_and_runs_exact_main_and_four_engines(self):
        workflow = (ROOT / ".github/workflows/native-memory-smoke.yml").read_text()
        self.assertRegex(workflow, r"on:\n  push:\n    branches: \[main\]")
        self.assertIn("engine: [kokoro, phonon, pocket, pocket-multilingual]", workflow)
        self.assertIn("fail-fast: false", workflow)
        self.assertIn("needs: smoke", workflow)
        self.assertEqual(1, workflow.count(":app:minifyNativeSmokeWithR8"))
        self.assertLess(workflow.index("python3 scripts/check_mediapipe_jni.py"), workflow.index("name: Share the single minified"))
        self.assertIn("digest-mismatch: error", workflow)
        self.assertIn("--download-only", workflow)
        test = (ROOT / "app/src/androidTest/kotlin/dev/chungjungsoo/gptmobile/data/voice/MediaPipeSpeechNativeSmokeTest.kt").read_text()
        self.assertRegex(test, r"@Test\(timeout = 300_000\)\s+fun " + smoke.TEST_METHOD)
        keeps = (ROOT / "app/native-smoke-test-rules.pro").read_text()
        self.assertIn("-keep class " + smoke.TEST_CLASS + " { *; }", keeps)


if __name__ == "__main__":
    unittest.main()

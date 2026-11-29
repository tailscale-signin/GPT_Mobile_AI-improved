"""File/PCM/consent/review regressions; synthetic fixtures are not voice evidence."""

import copy
import csv
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import MagicMock, patch
import wave


SPEC = importlib.util.spec_from_file_location("pocket_portuguese_voice", Path(__file__).resolve().parents[1] / "pocket_portuguese_voice.py")
voice = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(voice)


class FixtureRuntime:
    """Model boundary only. These samples and bytes are never claimed as speech."""

    instances = []
    versions = {"fixture": "synthetic model boundary; not acoustic qualification"}

    def __init__(self, config_path, threads, temperature):
        self.config = voice.read_json(config_path)
        self.settings = (threads, temperature)
        self.environment = {key: os.environ.get(key) for key in ("HF_HUB_OFFLINE", "CUDA_VISIBLE_DEVICES", "DEBUG_MIMI")}
        self.calls = []
        self.instances.append(self)

    def prepare_voice(self, reference, destination):
        self.reference_sha = voice.sha256(reference)
        destination.write_bytes(b"synthetic-export-boundary-fixture")
        return "exported-reference-state"

    def stream(self, state, text, seed, stop):
        self.calls.append((state, text, seed, stop))
        yield [-1.2, -0.1, 0, 0.25, 1.2]
        yield [0.2] * 30


class PocketPortugueseVoiceTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="pocket-portuguese-unit-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.weights = self.root / "input.safetensors"
        self.weights.write_bytes(b"model-boundary-fixture")
        self.tokenizer = self.root / "tokenizer.json"
        self.tokenizer.write_bytes(b"tokenizer-boundary-fixture")
        self.template = {"weights_path": "model.safetensors", "weights_path_without_voice_cloning": None,
                         "flow_lm": {"lookup_table": {"tokenizer_path": "tokenizer.json"}}, "mimi": {"sample_rate": 24000}}
        for target, value in (("MODEL_BYTES", self.weights.stat().st_size), ("TOKENIZER_SHA256", voice.sha256(self.tokenizer))):
            modifier = patch.object(voice, target, value)
            modifier.start()
            self.addCleanup(modifier.stop)
        modifier = patch.object(voice, "installed_config", side_effect=lambda: copy.deepcopy(self.template))
        modifier.start()
        self.addCleanup(modifier.stop)
        self.model = self.root / "model"
        self.prepare_args = SimpleNamespace(weights=self.weights, weights_sha256=voice.sha256(self.weights),
                                            tokenizer=self.tokenizer, output=self.model)
        voice.prepare_model(self.prepare_args)
        self.reference = self.root / "consented-reference.wav"
        self.wav(self.reference, frames=48000)
        self.consent = self.root / "consent.json"
        voice.write_json(self.consent, {"schemaVersion": 1, "consentId": "permission-01", "speakerId": "speaker-01",
                                       "referenceSha256": voice.sha256(self.reference), "allowVoiceCloning": True,
                                       "allowCandidateEvaluation": True, "allowVoiceStateExport": True})
        self.corpus = self.root / "sentences.tsv"
        self.corpus.write_text("id\ttext\n01\tO café está pronto.\n02\tAmanhã vou à Ribeira Quente.\n", encoding="utf-8")
        self.args = SimpleNamespace(model=self.model, reference=self.reference, consent=self.consent, corpus=self.corpus,
                                    output=self.root / "candidate", voice_id="speaker-01-prototype", island="sao-miguel",
                                    threads=2, seed=19, temperature=0.3, max_seconds=60, timeout=10)
        FixtureRuntime.instances = []

    def wav(self, path, frames=35, channels=1):
        with wave.open(str(path), "wb") as output:
            output.setparams((channels, 2, 24000, 0, "NONE", "not compressed"))
            output.writeframes(b"\x10\x01" * frames * channels)

    def generate(self, runtime=FixtureRuntime):
        return voice.generate(self.args, runtime)

    def prepared_reference(self):
        if not shutil.which("ffmpeg") or not shutil.which("ffprobe"):
            self.skipTest("FFmpeg/ffprobe are required for real reference preparation")
        from scripts import azorean_voice_reference as intake
        review = self.root / "source-review.json"
        voice.write_json(review, {
            "schemaVersion": 1, "sourceVideoId": "6IqeBcjK_fk", "sourceSha256": voice.sha256(self.reference),
            "startSeconds": 0, "endSeconds": 2, "audioStream": 0, "channel": 0,
            "speakerId": "speaker-01", "reviewerId": "fixture-reviewer", "originalAudio": True,
            "speechOnly": True, "singleSpeaker": True, "noMusic": True, "targetIsland": "sao-miguel",
            "transcript": {"text": "Synthetic test declaration; not a real recording or transcript.",
                           "verification": "human-checked", "verifierId": "fixture-reviewer"},
        })
        folder = self.root / "prepared-reference"
        manifest = intake.prepare_reference(SimpleNamespace(input=self.reference, review=review,
            catalog=intake.DEFAULT_CATALOG, output=folder, timeout=10))
        self.args.reference = folder / "reference.wav"
        self.args.reference_provenance = folder / "reference.json"
        consent = voice.read_json(self.consent)
        consent["referenceSha256"] = voice.sha256(self.args.reference)
        voice.write_json(self.consent, consent)
        return folder, manifest

    def review(self, output="review", listeners=2):
        if not self.args.output.exists():
            self.generate()
        baseline = self.root / "baseline"
        baseline.mkdir(exist_ok=True)
        for identifier in ("01", "02"):
            self.wav(baseline / f"{identifier}.wav")
        identity = self.root / "baseline.json"
        voice.write_json(identity, {"engine": "test-only fixture", "modelId": "no-real-model", "modelRevision": "unit-fixture",
                                   "voiceId": "no-real-speaker", "rights": "synthetic non-speech test samples"})
        folder = self.root / output
        manifest = voice.prepare_review(SimpleNamespace(candidate=self.args.output, baseline_wavs=baseline,
                                                        baseline_identity=identity, output=folder, listeners=listeners))
        return folder, manifest

    def rows(self, folder, listener):
        path = folder / f"listener-{listener}" / "ratings.csv"
        with path.open(encoding="utf-8", newline="") as source:
            return list(csv.DictReader(source))

    def write_rows(self, folder, listener, rows):
        path = folder / f"listener-{listener}" / "ratings.csv"
        with path.open("w", encoding="utf-8", newline="") as output:
            writer = csv.DictWriter(output, fieldnames=voice.RATING_FIELDS)
            writer.writeheader()
            writer.writerows(rows)

    def rebind_manifest(self, folder, manifest):
        voice.write_json(folder / "coordinator.json", manifest)
        digest = voice.sha256(folder / "coordinator.json")
        for listener in manifest["listenerIds"]:
            rows = self.rows(folder, listener)
            for row in rows:
                row["manifest_sha256"] = digest
            self.write_rows(folder, listener, rows)

    def test_generate_preserves_all_stream_frames_and_exports_identities_without_reference_copy(self):
        receipt = self.generate()
        runtime = FixtureRuntime.instances[0]
        self.assertEqual(runtime.settings, (2, 0.3))
        self.assertEqual(runtime.environment, {"HF_HUB_OFFLINE": "1", "CUDA_VISIBLE_DEVICES": "", "DEBUG_MIMI": "0"})
        self.assertIsNone(runtime.config["weights_path_without_voice_cloning"])
        self.assertTrue(Path(runtime.config["weights_path"]).is_absolute())
        self.assertEqual([item[2] for item in runtime.calls], [19, 20])
        self.assertEqual([item[0] for item in runtime.calls], ["exported-reference-state"] * 2)
        self.assertEqual(runtime.reference_sha, voice.sha256(self.reference))
        self.assertEqual([clip["frames"] for clip in receipt["clips"]], [35, 35])
        self.assertEqual([clip["clippedSamples"] for clip in receipt["clips"]], [2, 2])
        with wave.open(str(self.args.output / "01.wav"), "rb") as audio:
            self.assertEqual(audio.getnframes(), 35)
            self.assertEqual(audio.readframes(5), b"\x01\x80\x33\xf3\x00\x00\x00\x20\xff\x7f")
        self.assertFalse((self.args.output / "conditioning.wav").exists())
        self.assertFalse((self.args.output / "runtime.yaml").exists())
        self.assertNotIn(str(self.reference), (self.args.output / "candidate.json").read_text())
        self.assertFalse(receipt["androidImportCompatible"])
        self.assertEqual(receipt["acousticQualification"], "not evaluated")
        self.assertEqual(voice.checked_candidate(self.args.output)["candidateId"], receipt["candidateId"])

    def test_missing_or_mismatched_consent_stops_before_loading_a_model(self):
        original = voice.read_json(self.consent)
        for field, value in (("allowVoiceCloning", False), ("allowVoiceStateExport", False), ("referenceSha256", "0" * 64)):
            with self.subTest(field=field):
                voice.write_json(self.consent, {**original, field: value})
                with self.assertRaises(ValueError):
                    self.generate()
                self.assertEqual(FixtureRuntime.instances, [])
                self.assertFalse(self.args.output.exists())

    def test_prepared_source_and_excerpt_reach_candidate_without_full_review_or_transcript(self):
        folder, source = self.prepared_reference()
        receipt = self.generate()
        provenance = receipt["referenceProvenance"]
        self.assertEqual(provenance["source"], source["source"])
        self.assertEqual(provenance["excerpt"], source["excerpt"])
        self.assertEqual(provenance["recordSha256"], voice.sha256(folder / "reference.json"))
        self.assertEqual(provenance["referenceSha256"], receipt["reference"]["sha256"])
        self.assertEqual(provenance["speakerId"], receipt["consent"]["speakerId"])
        self.assertEqual(provenance["targetIsland"], receipt["targetIsland"])
        self.assertNotIn("transcript", json.dumps(provenance))
        self.assertNotIn(str(self.root), json.dumps(provenance))
        self.assertFalse(receipt["androidImportCompatible"])
        self.assertEqual(voice.checked_candidate(self.args.output)["referenceProvenance"], provenance)

    def test_reference_preparation_template_cannot_authorize_generation(self):
        folder, _ = self.prepared_reference()
        self.args.consent = folder / "consent.template.json"
        with patch.object(voice, "load_model_bundle") as loader:
            with self.assertRaisesRegex(ValueError, "permission"):
                self.generate()
        loader.assert_not_called()
        self.assertEqual(FixtureRuntime.instances, [])
        self.assertFalse(self.args.output.exists())

    def test_provenance_speaker_island_and_audio_must_match_before_model_load(self):
        folder, _ = self.prepared_reference()
        consent = voice.read_json(self.consent)
        for mismatch in ("speaker", "island", "audio"):
            with self.subTest(mismatch=mismatch):
                voice.write_json(self.consent, consent)
                self.args.island = "sao-miguel"
                self.args.reference = folder / "reference.wav"
                if mismatch == "speaker":
                    voice.write_json(self.consent, {**consent, "speakerId": "another-speaker"})
                elif mismatch == "island":
                    self.args.island = "faial"
                else:
                    changed = self.root / "different-reference.wav"
                    self.wav(changed, frames=48001)
                    self.args.reference = changed
                    voice.write_json(self.consent, {**consent, "referenceSha256": voice.sha256(changed)})
                with patch.object(voice, "load_model_bundle") as loader:
                    with self.assertRaises(ValueError):
                        self.generate()
                loader.assert_not_called()
                self.assertEqual(FixtureRuntime.instances, [])
                self.assertFalse(self.args.output.exists())

    def test_source_provenance_changed_during_generation_discards_staged_output(self):
        self.prepared_reference()
        provenance = self.args.reference_provenance
        class Changed(FixtureRuntime):
            def stream(self, *args):
                provenance.write_bytes(provenance.read_bytes() + b" ")
                yield [0.2] * 10
        with self.assertRaisesRegex(ValueError, "input manifest changed"):
            self.generate(Changed)
        self.assertFalse(self.args.output.exists())
        self.assertEqual(list(self.root.glob(".candidate-*")), [])

    def test_prepared_reference_changed_during_generation_discards_staged_output(self):
        self.prepared_reference()
        reference = self.args.reference
        class Changed(FixtureRuntime):
            def stream(self, *args):
                reference.write_bytes(reference.read_bytes() + b"changed")
                yield [0.2] * 10
        with self.assertRaisesRegex(ValueError, "identity mismatch"):
            self.generate(Changed)
        self.assertFalse(self.args.output.exists())

    def test_candidate_rejects_detached_reference_provenance(self):
        self.prepared_reference()
        original = self.generate()
        for key, value in (("targetIsland", "faial"), ("speakerId", "someone-else"), ("referenceSha256", "0" * 64)):
            with self.subTest(key=key):
                receipt = copy.deepcopy(original)
                receipt["referenceProvenance"][key] = value
                voice.write_json(self.args.output / "candidate.json", receipt)
                with self.assertRaisesRegex(ValueError, "provenance identity mismatch"):
                    voice.checked_candidate(self.args.output)

    def test_model_and_tokenizer_bytes_are_checked_before_generation(self):
        (self.model / "model.safetensors").write_bytes(b"changed model bytes")
        with self.assertRaisesRegex(ValueError, "identity mismatch"):
            self.generate()
        self.assertEqual(FixtureRuntime.instances, [])

    def test_changed_config_cannot_enable_network_or_an_ungated_fallback(self):
        path = self.model / "portuguese.yaml"
        config = voice.read_json(path)
        config["weights_path_without_voice_cloning"] = "hf://unapproved/fallback/model.safetensors"
        voice.write_json(path, config)
        manifest = voice.read_json(self.model / "model.json")
        manifest["config"] = voice.file_identity(path)
        voice.write_json(self.model / "model.json", manifest)
        with self.assertRaisesRegex(ValueError, "pinned Portuguese architecture"):
            self.generate()

    def test_prepare_rejects_wrong_pin_and_preserves_existing_output(self):
        self.prepare_args.output = self.root / "bad-model"
        self.prepare_args.weights_sha256 = "a" * 64
        with self.assertRaisesRegex(ValueError, "supplied SHA"):
            voice.prepare_model(self.prepare_args)
        self.assertFalse(self.prepare_args.output.exists())
        self.args.output.mkdir()
        marker = self.args.output / "my-file"
        marker.write_text("keep")
        with self.assertRaisesRegex(ValueError, "already exists"):
            self.generate()
        self.assertEqual(marker.read_text(), "keep")

    def test_failure_after_partial_audio_discards_the_entire_candidate(self):
        class Broken(FixtureRuntime):
            def stream(self, *args):
                yield [0.2] * 10
                raise RuntimeError("model failure")
        with self.assertRaisesRegex(RuntimeError, "model failure"):
            self.generate(Broken)
        self.assertFalse(self.args.output.exists())
        self.assertEqual(list(self.root.glob(".candidate-*")), [])

    def test_cooperative_deadline_cannot_be_mistaken_for_complete_audio(self):
        class Interrupted(FixtureRuntime):
            def stream(self, state, text, seed, stop):
                yield [0.2] * 10
                stop.set()
        with self.assertRaisesRegex(ValueError, "deadline"):
            self.generate(Interrupted)
        self.assertFalse(self.args.output.exists())

    def test_nonfinite_or_oversized_audio_is_rejected_without_truncation(self):
        for samples, reason in (([float("nan")], "non-finite"), ([0.2] * 24001, "duration bound")):
            with self.subTest(reason=reason):
                class Invalid(FixtureRuntime):
                    def stream(self, *args):
                        yield samples
                self.args.max_seconds = 1
                with self.assertRaisesRegex(ValueError, reason):
                    self.generate(Invalid)
                self.assertFalse(self.args.output.exists())

    def test_changed_transcript_during_generation_cannot_get_a_new_receipt_identity(self):
        corpus = self.corpus
        class Changed(FixtureRuntime):
            def stream(self, *args):
                corpus.write_text("id\ttext\n03\tOutra frase.\n")
                yield [0.2] * 10
        with self.assertRaisesRegex(ValueError, "input manifest changed"):
            self.generate(Changed)
        self.assertFalse(self.args.output.exists())

    def test_changed_workflow_source_cannot_be_attributed_to_already_loaded_code(self):
        source = self.root / "workflow.py"
        source.write_bytes(Path(voice.__file__).read_bytes())
        class Changed(FixtureRuntime):
            def stream(self, *args):
                source.write_text("different code")
                yield [0.2] * 10
        with patch.object(voice, "__file__", str(source)):
            with self.assertRaisesRegex(ValueError, "Workflow source changed during"):
                self.generate(Changed)
        self.assertFalse(self.args.output.exists())

    def test_reference_format_duration_and_silence_are_validated(self):
        for frames, channels in ((100, 1), (48000, 2), (720001, 1)):
            with self.subTest(frames=frames, channels=channels):
                self.wav(self.reference, frames, channels)
                with self.assertRaises(ValueError):
                    voice.inspect_wav(self.reference, reference=True)
        with wave.open(str(self.reference), "wb") as audio:
            audio.setparams((1, 2, 24000, 0, "NONE", "not compressed"))
            audio.writeframes(bytes(96000))
        with self.assertRaisesRegex(ValueError, "digital silence"):
            voice.inspect_wav(self.reference, reference=True)

    def test_corpus_ids_and_unicode_text_are_bound_without_path_traversal(self):
        self.assertEqual(voice.read_corpus(self.corpus)[1]["text"], "Amanhã vou à Ribeira Quente.")
        for content in ("id\ttext\n../escape\tOi\n", "id\ttext\n01\tOi\n01\tOutra\n", "id\ttext\n01\t\n"):
            self.corpus.write_text(content)
            with self.assertRaises(ValueError):
                voice.read_corpus(self.corpus)

    def test_offline_environment_is_restored_after_failure(self):
        with patch.dict(os.environ, {"CUDA_VISIBLE_DEVICES": "existing-user-setting", "HF_HUB_OFFLINE": "0"}):
            with self.assertRaises(RuntimeError), voice.offline_cpu_environment():
                self.assertEqual(os.environ["CUDA_VISIBLE_DEVICES"], "")
                raise RuntimeError("stop")
            self.assertEqual(os.environ["CUDA_VISIBLE_DEVICES"], "existing-user-setting")
            self.assertEqual(os.environ["HF_HUB_OFFLINE"], "0")

    def test_review_preserves_blinding_and_reports_missing_judgments(self):
        folder, manifest = self.review()
        self.assertEqual(len(manifest["assignments"]), 8)
        for listener in manifest["listenerIds"]:
            text = (folder / f"listener-{listener}" / "ratings.csv").read_text()
            self.assertNotIn("test-only fixture", text)
            self.assertNotIn("speaker-01-prototype", text)
        result = voice.score_review(folder)
        for arm in result["scores"].values():
            self.assertEqual((arm["completed"], arm["missing"]), (0, 4))
            self.assertIsNone(arm["intelligibility"]["mean"])
        self.assertNotIn("passed", result)

    def test_review_summarizes_only_completed_and_target_familiar_ratings(self):
        folder, manifest = self.review()
        for index, listener in enumerate(manifest["listenerIds"]):
            rows = self.rows(folder, listener)
            for row in rows:
                row.update(island_familiarity="yes" if index == 0 else "no", intelligibility="4", naturalness="3",
                           island_resemblance="2" if index == 0 else "NA")
            self.write_rows(folder, listener, rows)
        result = voice.score_review(folder)
        self.assertEqual(result["listenersWithCompletedRatings"], 2)
        for arm in result["scores"].values():
            self.assertEqual((arm["completed"], arm["missing"]), (4, 0))
            self.assertEqual(arm["islandResemblance"], {"count": 2, "mean": 2.0})
            self.assertEqual(arm["naturalness"]["mean"], 3.0)
        self.assertTrue(result["qualification"].startswith("not established"))

    def test_review_rejects_stale_sheets_changed_text_and_duplicate_rows(self):
        folder, manifest = self.review()
        listener = manifest["listenerIds"][0]
        original = self.rows(folder, listener)
        alterations = (("manifest_sha256", "0" * 64), ("listener_id", "someone-else"), ("text", "Changed text"))
        for field, value in alterations:
            with self.subTest(field=field):
                rows = copy.deepcopy(original)
                rows[0][field] = value
                self.write_rows(folder, listener, rows)
                with self.assertRaisesRegex(ValueError, "different trial"):
                    voice.score_review(folder)
        self.write_rows(folder, listener, original + [original[0]])
        with self.assertRaisesRegex(ValueError, "duplicate rating"):
            voice.score_review(folder)

    def test_review_rejects_tampered_pcm_and_candidate_state(self):
        folder, manifest = self.review()
        item = manifest["assignments"][0]
        path = folder / f'listener-{item["listenerId"]}' / item["clip"]
        path.write_bytes(path.read_bytes() + b"changed")
        with self.assertRaisesRegex(ValueError, "audio changed"):
            voice.score_review(folder)
        (self.args.output / "voice.safetensors").write_bytes(b"changed state")
        with self.assertRaisesRegex(ValueError, "identity mismatch"):
            voice.checked_candidate(self.args.output)

    def test_review_requires_complete_cells_and_honest_island_familiarity(self):
        folder, manifest = self.review()
        listener = manifest["listenerIds"][0]
        original = self.rows(folder, listener)
        for fields in ({"intelligibility": "5"}, {"island_familiarity": "no", "intelligibility": "5", "naturalness": "5", "island_resemblance": "5"}):
            rows = copy.deepcopy(original)
            rows[0].update(fields)
            self.write_rows(folder, listener, rows)
            with self.assertRaises(ValueError):
                voice.score_review(folder)

    def test_missing_or_duplicate_assignments_fail_even_with_rebound_digest(self):
        folder, manifest = self.review()
        manifest["assignments"].pop()
        self.rebind_manifest(folder, manifest)
        with self.assertRaisesRegex(ValueError, "both arms"):
            voice.score_review(folder)

    def test_duplicate_json_fields_fail_before_use(self):
        self.consent.write_text('{"schemaVersion": 1, "schemaVersion": 1}')
        with self.assertRaisesRegex(ValueError, "Duplicate JSON"):
            self.generate()

    def test_real_adapter_contract_uses_cpu_local_config_and_reloads_exported_voice(self):
        torch = SimpleNamespace(set_num_threads=MagicMock(), set_default_device=MagicMock(),
                                count_nonzero=MagicMock(return_value=SimpleNamespace(item=lambda: 1)), manual_seed=MagicMock())
        parameter = SimpleNamespace(device=SimpleNamespace(type="cpu"))
        chunk = SimpleNamespace(device=SimpleNamespace(type="cpu"), ndim=1)
        chunk.detach = lambda: chunk
        chunk.numpy = lambda: SimpleNamespace(tolist=lambda: [-0.5, 0.5])
        model = SimpleNamespace(eval=MagicMock(), has_voice_cloning=True, sample_rate=24000, device="cpu",
                                parameters=lambda: iter([parameter]), mimi=SimpleNamespace(encoder=SimpleNamespace(parameters=lambda: iter([parameter]))),
                                get_state_for_audio_prompt=MagicMock(side_effect=["encoded-state", "reloaded-state"]),
                                generate_audio_stream=MagicMock(side_effect=lambda *args, **kwargs: iter([chunk])))
        # The upstream generator has close(); keep that contract in the boundary double.
        def chunks(*args, **kwargs):
            yield chunk
        model.generate_audio_stream.side_effect = chunks
        loader = MagicMock(return_value=model)
        export = MagicMock()
        pocket = SimpleNamespace(TTSModel=SimpleNamespace(load_model=loader), export_model_state=export)
        with patch.dict(sys.modules, {"torch": torch, "pocket_tts": pocket}), patch.object(voice.importlib.metadata, "version", return_value=voice.VERSION):
            runtime = voice.PocketCpuRuntime(self.model / "portuguese.yaml", 2, 0.3)
            exported = self.root / "state.safetensors"
            state = runtime.prepare_voice(self.reference, exported)
            stop = threading.Event()
            self.assertEqual(list(runtime.stream(state, "Olá.", 42, stop)), [[-0.5, 0.5]])
        torch.set_default_device.assert_called_once_with("cpu")
        torch.set_num_threads.assert_called_once_with(2)
        loader.assert_called_once_with(config=str(self.model / "portuguese.yaml"), temp=0.3, quantize=False)
        self.assertEqual(state, "reloaded-state")
        export.assert_called_once_with("encoded-state", str(exported))
        self.assertEqual(model.get_state_for_audio_prompt.call_args_list[0].kwargs, {"truncate": False})
        self.assertEqual(model.get_state_for_audio_prompt.call_args_list[1].args, (exported,))
        model.generate_audio_stream.assert_called_once_with("reloaded-state", "Olá.", copy_state=True, stop=stop)
        self.assertFalse(stop.is_set())  # Exhaustion is not a timeout/cancel result.

    def test_real_adapter_rejects_zeroed_ungated_encoder_without_retry(self):
        torch = SimpleNamespace(set_num_threads=MagicMock(), set_default_device=MagicMock(),
                                count_nonzero=lambda parameter: SimpleNamespace(item=lambda: 0))
        parameter = SimpleNamespace(device=SimpleNamespace(type="cpu"))
        model = SimpleNamespace(eval=MagicMock(), has_voice_cloning=True, sample_rate=24000, device="cpu",
                                parameters=lambda: iter([parameter]), mimi=SimpleNamespace(encoder=SimpleNamespace(parameters=lambda: iter([parameter]))))
        loader = MagicMock(return_value=model)
        pocket = SimpleNamespace(TTSModel=SimpleNamespace(load_model=loader), export_model_state=MagicMock())
        with patch.dict(sys.modules, {"torch": torch, "pocket_tts": pocket}), patch.object(voice.importlib.metadata, "version", return_value=voice.VERSION):
            with self.assertRaisesRegex(ValueError, "encoder is zeroed"):
                voice.PocketCpuRuntime(self.model / "portuguese.yaml", 2, 0.3)
        self.assertEqual(loader.call_count, 1)


if __name__ == "__main__":
    unittest.main()

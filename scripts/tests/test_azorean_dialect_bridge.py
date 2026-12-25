"""Runtime behavior checks with tiny synthetic fixtures, never accent evidence."""

import copy
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import wave

from scripts import azorean_dialect_bridge as bridge


class FixtureCompiler:
    """Only the adapter boundary is replaced; profile behavior has its own tests."""

    @staticmethod
    def load_profile(path):
        return json.loads(path.read_text(encoding="utf-8"))

    @staticmethod
    def plan_sentence(text, profile, phonemize):
        baseline = phonemize(text)
        candidate = copy.deepcopy(baseline)
        changes = []
        if text == "Quero comer.":
            candidate[0].remove("ɾ")
            changes = [{"from": "ɾ", "to": []}]
        elif text == "Furnas.":
            candidate[0][0] = "y"
            changes = [{"from": "u", "to": ["y"]}]
        return {
            "displayText": text,
            "baselinePhonemeSentences": baseline,
            "adaptedPhonemeSentences": candidate,
            "appliedRules": [{"ruleId": "fixture", "changes": changes}] if changes else [],
            "prosody": {**bridge.BASELINE_PROSODY, "evidenceStatus": "neutral_pending_listening"},
        }


class FixtureRuntime:
    """Deterministic, non-speech samples test matched controls and output binding."""

    def __init__(self, runtime_dir, config, audit, seed, threads):
        self.sample_rate = config["audio"]["sample_rate"]
        self.versions = {"synthetic-fixture": "not-a-speech-model"}
        self.calls = []

    def phonemize(self, text):
        return [["u", "ɾ", "."]] if text == "Quero comer." else [["u", "."]]

    def synthesize(self, sentences, prosody):
        self.calls.append((copy.deepcopy(sentences), dict(prosody)))
        amplitude = 0.3 if "ɾ" in sentences[0] else 0.6
        return [amplitude, -amplitude] * 256


class AzoreanDialectBridgeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.runtime_dir = self.root / "runtime"
        model_dir = self.runtime_dir / "model"
        model_dir.mkdir(parents=True)
        self.config = {
            "language": {"code": "pt_PT"}, "espeak": {"voice": "pt"},
            "num_speakers": 1, "num_symbols": 8, "audio": {"sample_rate": 22050},
            "phoneme_id_map": {"_": [0], "^": [1], "$": [2], "u": [3], "ɾ": [4], ".": [5], "y": [6], "eɪ": [7]},
            "phoneme_counts": {"u": 100, "ɾ": 90, ".": 30, "eɪ": 20},
        }
        revision = "a" * 40
        asset_bytes = {
            "fixture.onnx": b"synthetic fixture; never an executable model",
            "fixture.onnx.json": (json.dumps(self.config) + "\n").encode(),
            "MODEL_CARD": b"Synthetic fixture with no speaker or accent evidence.\n",
        }
        assets = []
        for name, data in asset_bytes.items():
            (model_dir / name).write_bytes(data)
            assets.append({"file": name, "sha256": bridge.sha256_bytes(data), "bytes": len(data),
                           "url": f"https://huggingface.co/rhasspy/piper-voices/resolve/{revision}/{name}"})
        self.audit = {
            "schemaVersion": 1, "kind": "azorean-dialect-bridge-runtime-audit", "packages": [],
            "model": {"id": "synthetic-fixture", "locale": "pt-PT", "speakerCount": 1,
                      "sampleRateHz": 22050, "revision": revision, "onnxFile": "fixture.onnx",
                      "configFile": "fixture.onnx.json", "assets": assets},
        }
        self.audit_path = self.root / "audit.json"
        bridge.write_json(self.audit_path, self.audit)
        self.audit_patch = patch.object(bridge, "AUDIT_PATH", self.audit_path)
        self.audit_patch.start()
        self.addCleanup(self.audit_patch.stop)
        self.profile = self.root / "profile.json"
        self.profile.write_text('{"id":"fixture-only","targetIsland":"sao-miguel"}\n', encoding="utf-8")
        self.corpus = self.root / "corpus.tsv"
        self.corpus.write_text("id\ttext\nchanged\tQuero comer.\ncontrol\tBom dia.\n", encoding="utf-8")
        self.output = self.root / "trial"

    def generate(self, **kwargs):
        return bridge.generate_trial(
            self.runtime_dir, self.profile, self.corpus, self.output,
            acknowledge_experimental=kwargs.pop("acknowledge_experimental", True),
            audit=self.audit, compiler=kwargs.pop("compiler", FixtureCompiler),
            runtime_factory=kwargs.pop("runtime_factory", FixtureRuntime), **kwargs,
        )

    def assert_unpublished(self):
        self.assertFalse(self.output.exists())
        self.assertEqual(list(self.root.glob(".trial-*")), [])

    def test_pair_has_real_pcm_metadata_exact_text_and_source_hashes(self):
        manifest = self.generate()
        self.assertEqual((self.output / "profile.json").read_bytes(), self.profile.read_bytes())
        self.assertEqual((self.output / "corpus.tsv").read_bytes(), self.corpus.read_bytes())
        self.assertEqual(manifest["profile"]["sha256"], bridge.sha256_file(self.profile))
        self.assertEqual(manifest["corpus"]["selectedSentenceIds"], ["changed", "control"])
        self.assertEqual(manifest["runtime"]["auditSha256"], bridge.sha256_file(self.output / "runtime-audit.json"))
        self.assertTrue(manifest["runtime"]["firstBaselineRepeatedExactly"])
        self.assertFalse(manifest["runtime"]["crossPlatformDeterminismClaimed"])
        self.assertFalse(manifest["qualification"]["authenticAccentValidated"])
        self.assertFalse(manifest["qualification"]["voiceIdentityPreservationValidated"])
        self.assertFalse(manifest["qualification"]["androidImportReady"])
        self.assertFalse(manifest["items"][0]["audioBytesEqual"])
        self.assertTrue(manifest["items"][1]["unchangedControl"])
        self.assertTrue(manifest["items"][1]["audioBytesEqual"])
        for item in manifest["items"]:
            self.assertEqual(item["textSha256"], bridge.sha256_bytes(item["text"].encode("utf-8")))
            for arm in ("baseline", "candidate"):
                entry = item[arm]
                path = self.output / entry["file"]
                self.assertEqual(entry["sha256"], bridge.sha256_file(path))
                with wave.open(str(path), "rb") as audio:
                    self.assertEqual((audio.getnchannels(), audio.getsampwidth(), audio.getframerate()), (1, 2, 22050))
                    self.assertEqual(entry["frames"], audio.getnframes())
                    self.assertEqual(entry["durationSeconds"], audio.getnframes() / audio.getframerate())

    def test_limit_keeps_full_corpus_bytes_and_declares_selected_subset(self):
        manifest = self.generate(limit=1)
        self.assertEqual(len(manifest["items"]), 1)
        self.assertEqual(manifest["corpus"]["selectedSentenceIds"], ["changed"])
        self.assertEqual((self.output / "corpus.tsv").read_bytes(), self.corpus.read_bytes())

    def test_acknowledgement_is_required_before_model_execution(self):
        factory = SimpleNamespace()
        with self.assertRaisesRegex(bridge.BridgeError, "acknowledge-experimental"):
            self.generate(acknowledge_experimental=False, runtime_factory=factory)
        self.assert_unpublished()

    def test_mutated_model_is_rejected_before_loading(self):
        (self.runtime_dir / "model/fixture.onnx").write_bytes(b"changed")
        with self.assertRaisesRegex(bridge.BridgeError, "identity mismatch"):
            self.generate(runtime_factory=None)
        self.assert_unpublished()

    def test_symlink_asset_is_not_followed(self):
        asset = self.runtime_dir / "model/fixture.onnx"
        copied = self.root / "outside.onnx"
        copied.write_bytes(asset.read_bytes())
        asset.unlink()
        asset.symlink_to(copied)
        with self.assertRaisesRegex(bridge.BridgeError, "regular pinned asset"):
            bridge.verify_assets(self.runtime_dir, self.audit)

    def test_prepare_reuses_verified_assets_without_network(self):
        with patch.object(bridge.urllib.request, "urlopen", side_effect=AssertionError("Network must not be used")):
            receipt = bridge.prepare_runtime(self.runtime_dir, self.audit)
        self.assertFalse(receipt["runtimePackagesInstalledByThisCommand"])
        self.assertEqual(len(receipt["assets"]), 3)

    def test_audit_rejects_mutable_revision_untrusted_host_and_path_traversal(self):
        for field, value in (("revision", "main"), ("url", "http://huggingface.co/example"),
                             ("url", "https://other.example/model"), ("file", "../outside.onnx")):
            with self.subTest(field=field, value=value):
                changed = copy.deepcopy(self.audit)
                if field == "revision":
                    changed["model"][field] = value
                else:
                    changed["model"]["assets"][0][field] = value
                bridge.write_json(self.audit_path, changed)
                with self.assertRaises(bridge.BridgeError):
                    bridge.load_audit(self.audit_path)

    def test_unknown_phone_fails_instead_of_silent_piper_drop(self):
        plan = FixtureCompiler.plan_sentence("Bom dia.", {}, lambda text: [["u", "not-mapped"]])
        with self.assertRaisesRegex(bridge.BridgeError, "unmapped phonemes"):
            bridge.phoneme_coverage(plan, self.config)

    def test_atomic_diphthong_is_preserved_as_one_mapped_token(self):
        plan = FixtureCompiler.plan_sentence("Bom dia.", {}, lambda text: [["eɪ", "."]])
        coverage = bridge.phoneme_coverage(plan, self.config)
        self.assertTrue(coverage["allSymbolsMapped"])
        self.assertEqual(coverage["introducedSymbols"], [])

    def test_vocab_presence_without_training_count_blocks_all_selected_output(self):
        self.corpus.write_text("id\ttext\nchanged\tQuero comer.\nfront\tFurnas.\n", encoding="utf-8")
        with patch.object(FixtureRuntime, "synthesize", side_effect=AssertionError("All plans must preflight first")):
            with self.assertRaisesRegex(bridge.BridgeError, "without positive reported training occurrences"):
                self.generate()
        self.assert_unpublished()

    def test_rule_output_gate_cannot_be_bypassed_by_existing_baseline_y(self):
        plan = {
            "baselinePhonemeSentences": [["y", "u"]],
            "adaptedPhonemeSentences": [["u", "y"]],
            "appliedRules": [{"changes": [{"from": "u", "to": ["y"]}]}],
        }
        with self.assertRaisesRegex(bridge.BridgeError, "without positive reported training occurrences"):
            bridge.phoneme_coverage(plan, self.config)

    def test_unchanged_baseline_zero_count_phone_is_recorded_not_authenticated(self):
        plan = {
            "baselinePhonemeSentences": [["y", "."]],
            "adaptedPhonemeSentences": [["y", "."]], "appliedRules": [],
        }
        coverage = bridge.phoneme_coverage(plan, self.config)
        self.assertEqual(coverage["baselineSymbolsWithoutReportedTrainingOccurrences"], ["y"])
        self.assertFalse(coverage["learnedTargetPronunciationValidated"])

    def test_failed_repeat_never_publishes_partial_output(self):
        class DriftingRuntime(FixtureRuntime):
            def synthesize(self, sentences, prosody):
                samples = super().synthesize(sentences, prosody)
                samples[0] += len(self.calls) / 100
                return samples
        with self.assertRaisesRegex(bridge.BridgeError, "Repeated baseline differed"):
            self.generate(runtime_factory=DriftingRuntime)
        self.assert_unpublished()

    def test_unchanged_control_must_match_after_successful_repeat(self):
        self.corpus.write_text("id\ttext\ncontrol\tBom dia.\n", encoding="utf-8")
        class DriftingControl(FixtureRuntime):
            def synthesize(self, sentences, prosody):
                samples = super().synthesize(sentences, prosody)
                if len(self.calls) == 3:
                    samples[0] += 0.1
                return samples
        with self.assertRaisesRegex(bridge.BridgeError, "Unchanged control yielded different audio"):
            self.generate(runtime_factory=DriftingControl)
        self.assert_unpublished()

    def test_late_input_mutation_invalidates_staged_output(self):
        corpus = self.corpus
        class MutatingRuntime(FixtureRuntime):
            def synthesize(self, sentences, prosody):
                samples = super().synthesize(sentences, prosody)
                if len(self.calls) == 3:
                    corpus.write_text("id\ttext\nother\tChanged.\n", encoding="utf-8")
                return samples
        with self.assertRaisesRegex(bridge.BridgeError, "changed during generation"):
            self.generate(runtime_factory=MutatingRuntime)
        self.assert_unpublished()

    def test_runtime_failure_after_one_pair_leaves_no_partial_trial(self):
        class FailingRuntime(FixtureRuntime):
            def synthesize(self, sentences, prosody):
                if len(self.calls) == 3:
                    raise bridge.BridgeError("Synthetic runtime failure")
                return super().synthesize(sentences, prosody)
        with self.assertRaisesRegex(bridge.BridgeError, "Synthetic runtime failure"):
            self.generate(runtime_factory=FailingRuntime)
        self.assert_unpublished()

    def test_silence_and_invalid_prosody_are_rejected(self):
        class SilentRuntime(FixtureRuntime):
            def synthesize(self, sentences, prosody):
                return [0.0] * 512
        with self.assertRaisesRegex(bridge.BridgeError, "silent"):
            self.generate(runtime_factory=SilentRuntime)
        self.assert_unpublished()
        for value in (float("nan"), True, 0.01, 50):
            with self.subTest(value=value), self.assertRaises(bridge.BridgeError):
                bridge.validate_prosody({"lengthScale": value, "sentenceSilenceSeconds": 0.2})

    def test_corpus_rejects_injection_unsafe_ids_duplicate_ids_and_extra_columns(self):
        for data in (
            "id\ttext\n../escape\tOlá.\n", "id\ttext\nx\tOlá.\nx\tOlá.\n",
            "id\ttext\nx\t[[y]].\n", "id\ttext\tx\nx\tOlá.\tvalue\n",
        ):
            with self.subTest(data=data), self.assertRaises(bridge.BridgeError):
                bridge.read_corpus_bytes(data.encode("utf-8"))

    def test_existing_output_is_never_overwritten(self):
        self.output.mkdir()
        sentinel = self.output / "review.txt"
        sentinel.write_text("Keep this previous trial.")
        with self.assertRaisesRegex(bridge.BridgeError, "Output already exists"):
            self.generate()
        self.assertEqual(sentinel.read_text(), "Keep this previous trial.")


if __name__ == "__main__":
    unittest.main()

"""Behavior checks using synthetic PCM, never real dialect or speaker evidence."""

from argparse import Namespace
from array import array
import csv
import json
from pathlib import Path
import tempfile
import unittest
import wave

from scripts import azorean_bridge_evaluation as evaluation


class AzoreanBridgeEvaluationTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.comparison = self.root / "comparison"
        (self.comparison / "audio").mkdir(parents=True)
        (self.comparison / "profile.json").write_text('{"id":"test-profile","targetIsland":"sao-miguel"}\n')
        with (self.comparison / "corpus.tsv").open("w", encoding="utf-8", newline="") as output:
            writer = csv.writer(output, delimiter="\t")
            writer.writerow(("id", "text"))
            writer.writerows((("first", "Bom dia."), ("second", "Amanhã vamos passear.")))
        self.manifest = {
            "schemaVersion": 1, "kind": "azorean-dialect-bridge-trial",
            "qualification": {"experimental": True, "authenticAccentValidated": False, "androidImportReady": False},
            "model": {"id": "synthetic-fixture-not-a-voice", "revision": "test-revision", "onnxSha256": "1" * 64, "configSha256": "2" * 64},
            "profile": {"id": "test-profile", "targetIsland": "sao-miguel", "file": "profile.json", "sha256": evaluation.sha256(self.comparison / "profile.json")},
            "corpus": {"file": "corpus.tsv", "sha256": evaluation.sha256(self.comparison / "corpus.tsv")},
            "items": [],
        }
        for identifier, text in (("first", "Bom dia."), ("second", "Amanhã vamos passear.")):
            item = {"id": identifier, "text": text, "textSha256": evaluation.text_hash(text)}
            for index, arm in enumerate(evaluation.ARMS):
                name = f"audio/{identifier}.{arm}.wav"
                path = self.comparison / name
                with wave.open(str(path), "wb") as output:
                    output.setnchannels(1)
                    output.setsampwidth(2)
                    output.setframerate(22050)
                    output.writeframes(array("h", [1000 + index, -1000 - index] * 1102).tobytes())
                item[arm] = {"file": name, "sha256": evaluation.sha256(path), **evaluation.inspect_wav(path)}
            self.manifest["items"].append(item)
        self.save_manifest()

    def save_manifest(self):
        evaluation.write_json(self.comparison / "manifest.json", self.manifest)

    def prepare(self, listeners=1):
        folder = self.root / "review"
        evaluation.prepare_review(Namespace(comparison=self.comparison, output=folder, listeners=listeners))
        return folder, evaluation.read_json(folder / "coordinator.json")

    def ratings(self, folder, coordinator, listener=0):
        path = folder / f'listener-{coordinator["listenerIds"][listener]}' / "ratings.csv"
        with path.open(encoding="utf-8", newline="") as source:
            return path, list(csv.DictReader(source))

    def save_ratings(self, path, rows):
        with path.open("w", encoding="utf-8", newline="") as output:
            writer = csv.DictWriter(output, fieldnames=evaluation.RATING_FIELDS)
            writer.writeheader()
            writer.writerows(rows)

    def answer(self, row, familiar="yes", identity="4"):
        row.update({"target_familiarity": familiar, "a_intelligibility": "5", "a_naturalness": "4",
                    "a_target_accent": "3" if familiar == "yes" else "NA", "b_intelligibility": "2",
                    "b_naturalness": "3", "b_target_accent": "4" if familiar == "yes" else "NA",
                    "voice_identity_preservation": identity})

    def test_blank_review_is_incomplete_and_never_invents_scores(self):
        folder, coordinator = self.prepare(listeners=2)
        result = evaluation.score_review(folder)
        self.assertEqual(result["status"], "incomplete")
        self.assertEqual(result["coverage"], {"expectedPairs": 4, "completed": 0, "missing": 4, "incomplete": 0, "invalid": 0})
        self.assertIsNone(result["scores"]["candidate"]["target_accent"]["mean"])
        self.assertEqual(result["voiceIdentityPreservation"], {"count": 0, "mean": None})
        for listener in coordinator["listenerIds"]:
            public = (folder / f"listener-{listener}" / "manifest.json").read_text()
            self.assertNotIn('"baseline"', public)
            self.assertNotIn('"candidate"', public)
            self.assertNotIn("synthetic-fixture-not-a-voice", public)

    def test_completed_scores_follow_private_randomized_assignment(self):
        folder, coordinator = self.prepare()
        path, rows = self.ratings(folder, coordinator)
        expected = {arm: [] for arm in evaluation.ARMS}
        for row in rows:
            self.answer(row)
            assignment = next(item for item in coordinator["assignments"] if item["pairId"] == row["pair_id"])
            expected[assignment["a"]["arm"]].append(5)
            expected[assignment["b"]["arm"]].append(2)
        self.save_ratings(path, rows)
        result = evaluation.score_review(folder)
        self.assertEqual(result["status"], "complete")
        self.assertEqual(result["voiceIdentityPreservation"], {"count": 2, "mean": 4.0})
        for arm in evaluation.ARMS:
            self.assertEqual(result["scores"][arm]["intelligibility"]["mean"], sum(expected[arm]) / 2)
        self.assertEqual(result["qualification"], "not established; descriptive human ratings only")

    def test_partial_and_invalid_rows_are_excluded_from_means(self):
        folder, coordinator = self.prepare()
        path, rows = self.ratings(folder, coordinator)
        rows[0]["a_intelligibility"] = "5"
        self.answer(rows[1])
        rows[1]["voice_identity_preservation"] = "6"
        self.save_ratings(path, rows)
        result = evaluation.score_review(folder)
        self.assertEqual(result["status"], "incomplete")
        self.assertEqual(result["coverage"]["incomplete"], 1)
        self.assertEqual(result["coverage"]["invalid"], 1)
        self.assertEqual(result["scores"]["baseline"]["intelligibility"]["count"], 0)

    def test_missing_sheet_and_missing_row_remain_missing(self):
        folder, coordinator = self.prepare(listeners=2)
        path, rows = self.ratings(folder, coordinator)
        self.answer(rows[0])
        self.save_ratings(path, rows[:1])
        other, _ = self.ratings(folder, coordinator, 1)
        other.unlink()
        result = evaluation.score_review(folder)
        self.assertEqual(result["coverage"]["missing"], 3)
        self.assertEqual(result["coverage"]["completed"], 1)
        self.assertEqual(result["status"], "incomplete")

    def test_unfamiliar_and_unable_to_judge_are_not_scored(self):
        folder, coordinator = self.prepare()
        path, rows = self.ratings(folder, coordinator)
        for row in rows:
            self.answer(row, familiar="no", identity="NA")
        self.save_ratings(path, rows)
        result = evaluation.score_review(folder)
        self.assertEqual(result["coverage"]["completed"], 2)
        self.assertEqual(result["status"], "incomplete")
        self.assertEqual(result["scores"]["candidate"]["target_accent"], {"count": 0, "mean": None})
        self.assertEqual(result["voiceIdentityPreservation"]["count"], 0)

    def test_inconsistent_familiarity_invalidates_listener_responses(self):
        folder, coordinator = self.prepare()
        path, rows = self.ratings(folder, coordinator)
        self.answer(rows[0])
        self.answer(rows[1], familiar="no")
        self.save_ratings(path, rows)
        result = evaluation.score_review(folder)
        self.assertEqual(result["coverage"]["invalid"], 2)
        self.assertEqual(result["coverage"]["completed"], 0)

    def test_foreign_trial_altered_text_and_duplicate_ratings_fail_closed(self):
        folder, coordinator = self.prepare()
        path, original = self.ratings(folder, coordinator)
        for mutation in ("trial_id", "text", "duplicate"):
            with self.subTest(mutation=mutation):
                rows = [dict(row) for row in original]
                if mutation == "duplicate":
                    rows.append(dict(rows[0]))
                else:
                    rows[0][mutation] = "changed"
                self.save_ratings(path, rows)
                with self.assertRaises(ValueError):
                    evaluation.score_review(folder)

    def test_changed_review_audio_or_source_snapshot_is_rejected(self):
        folder, coordinator = self.prepare()
        item = coordinator["assignments"][0]
        audio = folder / f'listener-{item["listenerId"]}' / item["a"]["file"]
        original = audio.read_bytes()
        audio.write_bytes(original[:-2] + b"\x00\x00")
        with self.assertRaises(ValueError):
            evaluation.score_review(folder)
        audio.write_bytes(original)
        (folder / "source_profile.json").write_text("{}")
        with self.assertRaises(ValueError):
            evaluation.score_review(folder)

    def test_listener_manifest_text_change_is_rejected(self):
        folder, coordinator = self.prepare()
        path = folder / f'listener-{coordinator["listenerIds"][0]}' / "manifest.json"
        public = evaluation.read_json(path)
        public["pairs"][0]["text"] = "Different displayed sentence."
        evaluation.write_json(path, public)
        with self.assertRaises(ValueError):
            evaluation.score_review(folder)

    def test_largest_supported_review_can_be_read_back(self):
        template = self.manifest["items"][0]
        audio_bytes = {arm: (self.comparison / template[arm]["file"]).read_bytes() for arm in evaluation.ARMS}
        self.manifest["items"] = []
        text = "Á" * 499 + "."
        with (self.comparison / "corpus.tsv").open("w", encoding="utf-8", newline="") as output:
            writer = csv.writer(output, delimiter="\t")
            writer.writerow(("id", "text"))
            for index in range(100):
                identifier = f"sentence-{index}"
                writer.writerow((identifier, text))
                item = {"id": identifier, "text": text, "textSha256": evaluation.text_hash(text)}
                for arm in evaluation.ARMS:
                    record = dict(template[arm], file=f"audio/{identifier}.{arm}.wav")
                    (self.comparison / record["file"]).write_bytes(audio_bytes[arm])
                    item[arm] = record
                self.manifest["items"].append(item)
        self.manifest["corpus"]["sha256"] = evaluation.sha256(self.comparison / "corpus.tsv")
        self.save_manifest()
        folder = self.root / "review"
        evaluation.prepare_review(Namespace(comparison=self.comparison, output=folder, listeners=20))
        self.assertGreater((folder / "coordinator.json").stat().st_size, 2 * 1024 * 1024)
        result = evaluation.score_review(folder)
        self.assertEqual(result["coverage"]["expectedPairs"], 2000)
        self.assertEqual(result["coverage"]["missing"], 2000)

    def test_corpus_text_or_profile_hash_changes_reject_before_output(self):
        self.manifest["items"][0]["text"] = "Different sentence."
        self.manifest["items"][0]["textSha256"] = evaluation.text_hash("Different sentence.")
        self.save_manifest()
        with self.assertRaises(ValueError):
            self.prepare()
        self.assertFalse((self.root / "review").exists())

    def test_declared_subset_keeps_full_corpus_and_only_reviews_selected_items(self):
        self.manifest["corpus"]["selectedSentenceIds"] = ["second"]
        self.manifest["items"] = self.manifest["items"][1:]
        self.save_manifest()
        folder, coordinator = self.prepare()
        self.assertEqual(len(coordinator["assignments"]), 1)
        self.assertEqual((folder / "source_corpus.tsv").read_bytes(), (self.comparison / "corpus.tsv").read_bytes())
        self.assertEqual(evaluation.score_review(folder)["coverage"]["expectedPairs"], 1)

    def test_missing_or_duplicate_subset_entries_are_rejected(self):
        for selected in (["first"], ["first", "first"], ["first", "unknown"]):
            with self.subTest(selected=selected):
                self.manifest["corpus"]["selectedSentenceIds"] = selected
                self.save_manifest()
                with self.assertRaises(ValueError):
                    self.prepare()

    def test_runtime_safe_uppercase_id_and_1000_character_text_are_supported(self):
        self.manifest["items"] = self.manifest["items"][:1]
        item = self.manifest["items"][0]
        text = "Á" * 999 + "."
        item.update(id="Sentence_A", text=text, textSha256=evaluation.text_hash(text))
        for arm in evaluation.ARMS:
            original = self.comparison / item[arm]["file"]
            item[arm]["file"] = f"audio/Sentence_A.{arm}.wav"
            original.rename(self.comparison / item[arm]["file"])
        with (self.comparison / "corpus.tsv").open("w", encoding="utf-8", newline="") as output:
            writer = csv.writer(output, delimiter="\t")
            writer.writerows((("id", "text"), ("Sentence_A", text)))
        self.manifest["corpus"]["sha256"] = evaluation.sha256(self.comparison / "corpus.tsv")
        self.save_manifest()
        folder, _ = self.prepare()
        self.assertEqual(evaluation.score_review(folder)["coverage"]["expectedPairs"], 1)

    def test_qualification_upgrade_is_rejected(self):
        self.manifest["qualification"]["authenticAccentValidated"] = True
        self.save_manifest()
        with self.assertRaises(ValueError):
            self.prepare()

    def test_profile_id_and_target_must_match_hashed_source(self):
        for key, value in (("id", "other-profile"), ("targetIsland", "terceira")):
            with self.subTest(key=key):
                original = self.manifest["profile"][key]
                self.manifest["profile"][key] = value
                self.save_manifest()
                with self.assertRaisesRegex(ValueError, "Profile identity or target island"):
                    self.prepare()
                self.manifest["profile"][key] = original

    def test_scoring_rechecks_target_against_source_profile(self):
        folder, coordinator = self.prepare()
        source_path = folder / "source_manifest.json"
        source = evaluation.read_json(source_path)
        source["profile"]["targetIsland"] = "terceira"
        evaluation.write_json(source_path, source)
        coordinator["profile"]["targetIsland"] = "terceira"
        coordinator["targetIsland"] = "terceira"
        coordinator["sources"]["manifest"]["sha256"] = evaluation.sha256(source_path)
        evaluation.write_json(folder / "coordinator.json", coordinator)
        with self.assertRaisesRegex(ValueError, "Review target differs"):
            evaluation.score_review(folder)

    def test_source_audio_path_and_symlink_are_rejected(self):
        record = self.manifest["items"][0]["baseline"]
        original_name = record["file"]
        record["file"] = "audio/../first.baseline.wav"
        self.save_manifest()
        with self.assertRaises(ValueError):
            self.prepare()
        record["file"] = original_name
        path = self.comparison / original_name
        target = self.root / "elsewhere.wav"
        path.rename(target)
        path.symlink_to(target)
        self.save_manifest()
        with self.assertRaises(ValueError):
            self.prepare()

    def test_preparation_is_staged_and_cannot_overwrite_existing_review(self):
        self.prepare()
        with self.assertRaises(ValueError):
            self.prepare()
        self.assertFalse(list(self.root.glob(".review-*")))


if __name__ == "__main__":
    unittest.main()

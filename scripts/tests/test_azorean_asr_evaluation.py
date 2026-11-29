"""Format/scorer controls only: no recorded speakers, native ASR or acoustic qualification."""

import contextlib
import copy
import hashlib
import importlib.util
import io
import itertools
import json
from pathlib import Path
import struct
import tempfile
import unittest
import wave


SPEC = importlib.util.spec_from_file_location("azorean_asr_evaluation", Path(__file__).resolve().parents[1] / "azorean_asr_evaluation.py")
evaluation = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(evaluation)


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def independent_distance(reference, hypothesis):
    previous = list(range(len(hypothesis) + 1))
    for row, expected in enumerate(reference, 1):
        current = [row]
        for column, actual in enumerate(hypothesis, 1):
            current.append(min(previous[column] + 1, current[-1] + 1,
                               previous[column - 1] + (expected != actual)))
        previous = current
    return previous[-1]


class AzoreanAsrEvaluationTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="azorean-asr-contract-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.manifest = self.root / "corpus.json"
        self.results = self.root / "results.json"
        # Fabricated bytes and permission declarations exercise parser contracts only.
        # They are never bundled as recordings or represented as human/model evidence.
        permission = b"FORMAT CONTROL ONLY. This is not a real speaker's permission."
        (self.root / "permission.txt").write_bytes(permission)
        self.document = dict(schemaVersion=1, corpusId="format-control", languageTag="pt-PT", subdivision="PT-20",
                             targetIsland="sao-miguel",
                             permissions=[dict(id="permission-control", document="permission.txt", sha256=digest(permission), allowAsrEvaluation=True)],
                             clips=[])
        for index, (name, text, island, speaker_context) in enumerate((
                ("a", "São Miguel tem mar.", "sao-miguel", "local"),
                ("b", "Ação rápida", "sao-miguel", "diaspora"),
                ("c", "Onde fica a Ribeira Quente?", "terceira", "local"),
                ("d", "Bom dia", "terceira", "unspecified"))):
            audio = self._wav(index)
            transcript = text.encode("utf-8")
            (self.root / (name + ".wav")).write_bytes(audio)
            (self.root / (name + ".txt")).write_bytes(transcript)
            self.document["clips"].append(dict(id=name, audio=name + ".wav", audioSha256=digest(audio),
                                                transcript=name + ".txt", transcriptSha256=digest(transcript),
                                                speakerId="speaker-" + name, island=island, speakerContext=speaker_context,
                                                split="evaluation", recordingOrigin="human-recording", transcriptOrigin="human-verified",
                                                reviewerId="reviewer-control", permissionId="permission-control"))
        self._save_manifest()
        evidence = b"CONTRACT CONTROL: no recognizer or device executed."
        (self.root / "run-evidence.json").write_bytes(evidence)
        self.result = dict(schemaVersion=1, corpusId=self.document["corpusId"], manifestSha256=digest(self.manifest.read_bytes()),
                           run=dict(id="run-a", languageTag="pt-PT", processor="NPU", modelId="model-control",
                                    modelSha256="a" * 64, runtimeId="runtime-control", runtimeSha256="b" * 64,
                                    sourceRevision="c" * 40, deviceId="device-control", evidence="run-evidence.json",
                                    evidenceSha256=digest(evidence)), observations=[])

    def _wav(self, seed=0, rate=16000, channels=1, silent=False):
        buffer = io.BytesIO()
        with wave.open(buffer, "wb") as output:
            output.setparams((channels, 2, rate, 0, "NONE", "not compressed"))
            output.writeframes(struct.pack("<h", 0 if silent else 500 + seed) * (160 + seed) * channels)
        return buffer.getvalue()

    def _save_manifest(self):
        self.manifest.write_text(json.dumps(self.document, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    def _save_results(self):
        self.results.write_text(json.dumps(self.result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    def _observation(self, clip_id, text=None, status="completed"):
        clip = next(clip for clip in self.document["clips"] if clip["id"] == clip_id)
        run = self.result["run"]
        row = dict(clipId=clip_id, runId=run["id"], audioSha256=clip["audioSha256"], transcriptSha256=clip["transcriptSha256"],
                   languageTag=run["languageTag"], processor=run["processor"], modelSha256=run["modelSha256"],
                   runtimeSha256=run["runtimeSha256"], evidenceSha256=run["evidenceSha256"], status=status)
        if status == "completed":
            row.update(isFinal=True, text=(self.root / clip["transcript"]).read_text() if text is None else text)
        else:
            row.update(processor="NOT_EXECUTED", failureCode="CONTROL_" + status.upper())
        return row

    def _score(self):
        self._save_results()
        return evaluation.score_results(self.manifest, self.results)

    def test_manifest_reports_only_supplied_counts_and_keeps_all_islands_and_diaspora_distinct(self):
        summary = evaluation.validate_manifest(self.manifest)
        self.assertEqual(summary["evaluationIslandCounts"], {"sao-miguel": 2, "terceira": 2})
        self.assertEqual(summary["evaluationContextCounts"], {"local": 2, "diaspora": 1, "unspecified": 1})
        self.assertEqual(summary["speakers"], 4)
        self.assertEqual(summary["manifestSha256"], digest(self.manifest.read_bytes()))
        self.assertEqual(set(summary["unrepresentedIslands"]), evaluation.ISLANDS - {"sao-miguel", "terceira", "unspecified"})
        self.assertNotIn("qualified", summary)
        for island in evaluation.ISLANDS:
            with self.subTest(island=island):
                self.document["clips"][0]["island"] = island
                self._save_manifest()
                self.assertIn(island, evaluation.validate_manifest(self.manifest)["evaluationIslandCounts"])

    def test_audio_transcript_permission_and_run_evidence_require_exact_bytes(self):
        self.result["observations"] = [self._observation("a")]
        self._save_results()
        for filename in ("a.wav", "a.txt", "permission.txt", "run-evidence.json"):
            path = self.root / filename
            original = path.read_bytes()
            with self.subTest(file=filename):
                path.write_bytes(original + b"changed")
                with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                    evaluation.score_results(self.manifest, self.results)
                path.write_bytes(original)
        self.document["permissions"][0]["allowAsrEvaluation"] = False
        self._save_manifest()
        with self.assertRaisesRegex(ValueError, "permission"):
            evaluation.validate_manifest(self.manifest)

    def test_rejects_nonhuman_unreviewed_unknown_duplicate_and_cross_split_inputs(self):
        original = copy.deepcopy(self.document)
        cases = (
            ("synthetic", lambda d: d["clips"][0].update(recordingOrigin="synthetic-control")),
            ("unchecked transcript", lambda d: d["clips"][0].update(transcriptOrigin="model-output")),
            ("unknown island", lambda d: d["clips"][0].update(island="one-azorean-accent")),
            ("wrong locale", lambda d: d.update(languageTag="pt-BR")),
            ("duplicate clip", lambda d: d["clips"].append(copy.deepcopy(d["clips"][0]))),
            ("duplicate audio", lambda d: d["clips"][1].update(audio=d["clips"][0]["audio"], audioSha256=d["clips"][0]["audioSha256"])),
            ("split leak", lambda d: d["clips"][1].update(speakerId=d["clips"][0]["speakerId"], split="train")),
            ("metadata conflict", lambda d: d["clips"][1].update(speakerId=d["clips"][0]["speakerId"])),
            ("no evaluation", lambda d: [clip.update(split="train") for clip in d["clips"]]),
            ("missing permission", lambda d: d["clips"][0].update(permissionId="absent")),
            ("speaker identifier", lambda d: d["clips"][0].update(speakerId="")),
        )
        for name, change in cases:
            with self.subTest(case=name):
                self.document = copy.deepcopy(original)
                change(self.document)
                self._save_manifest()
                with self.assertRaises(ValueError):
                    evaluation.validate_manifest(self.manifest)

    def test_validates_pcm_format_full_payload_and_bounded_local_paths(self):
        original = copy.deepcopy(self.document)
        clip = self.document["clips"][0]
        for audio in (self._wav(rate=24000), self._wav(channels=2), self._wav(silent=True), self._wav()[:-2], b"not a wave"):
            with self.subTest(prefix=audio[:16]):
                (self.root / "a.wav").write_bytes(audio)
                clip["audioSha256"] = digest(audio)
                self._save_manifest()
                with self.assertRaises(ValueError):
                    evaluation.validate_manifest(self.manifest)
        (self.root / "a.wav").write_bytes(self._wav())
        for relative in ("../a.wav", "/a.wav", "folder/../a.wav", "./a.wav", "a\\b.wav", "folder//a.wav"):
            self.document = copy.deepcopy(original)
            self.document["clips"][0]["audio"] = relative
            self._save_manifest()
            with self.subTest(path=relative), self.assertRaises(ValueError):
                evaluation.validate_manifest(self.manifest)
        self.document = copy.deepcopy(original)
        (self.root / "linked.wav").symlink_to(self.root / "a.wav")
        self.document["clips"][0]["audio"] = "linked.wav"
        self._save_manifest()
        with self.assertRaisesRegex(ValueError, "Symlink"):
            evaluation.validate_manifest(self.manifest)

    def test_unicode_scores_preserve_accents_and_use_reference_weighted_denominators(self):
        self.result["observations"] = [self._observation("a", "SA\u0303O MIGUEL tem o mar!"),
                                       self._observation("b", "ação lenta"), self._observation("c", status="failed")]
        report = self._score()
        overall = report["overall"]
        self.assertEqual(overall["statuses"], dict(completed=2, failed=1, cancelled=0, skipped=0, missing=1))
        self.assertEqual(overall["scoredReferenceWords"], 6)
        self.assertEqual(overall["evaluationReferenceWords"], 13)
        self.assertEqual(overall["wordErrors"], 2)
        self.assertAlmostEqual(overall["wordErrorRate"], 2 / 6)
        self.assertAlmostEqual(overall["referenceWordCoverage"], 6 / 13)
        self.assertEqual(overall["clipCoverage"], .5)
        self.assertEqual(report["byIsland"]["terceira"]["wordErrorRate"], None)
        expected_characters = independent_distance("sãomigueltemmar", "sãomigueltemomar") + independent_distance("açãorápida", "açãolenta")
        self.assertEqual(overall["characterErrors"], expected_characters)
        self.assertEqual(evaluation.words("SA\u0303O, d’água — São-Miguel"), ["são", "d'água", "são", "miguel"])
        self.assertNotEqual(evaluation.words("São"), evaluation.words("Sao"))
        self.assertNotIn('"text":', json.dumps(report))
        self.assertNotIn("qualified", report)

    def test_no_completed_observations_remain_unmeasured_and_empty_terminal_text_counts_deletions(self):
        self.result["observations"] = [self._observation("a", status="failed"), self._observation("b", status="cancelled"),
                                       self._observation("c", status="skipped")]
        report = self._score()
        self.assertEqual(report["overall"]["statuses"], dict(completed=0, failed=1, cancelled=1, skipped=1, missing=1))
        for name in ("wordErrors", "characterErrors", "wordErrorRate", "characterErrorRate"):
            self.assertIsNone(report["overall"][name])
        self.result["observations"] = [self._observation("a", "")]
        report = self._score()
        self.assertEqual(report["overall"]["wordErrorRate"], 1)
        self.assertEqual(report["overall"]["characterErrorRate"], 1)
        self.assertEqual(report["overall"]["statuses"]["completed"], 1)

    def test_results_cannot_mix_manifests_runs_locales_models_processors_or_nonterminal_text(self):
        self.result["observations"] = [self._observation("a")]
        original = copy.deepcopy(self.result)
        mutations = [
            ("manifestSha256", "f" * 64), ("corpusId", "another-corpus"), ("schemaVersion", True),
            ("run.languageTag", "pt-BR"), ("run.processor", "GPU"), ("run.sourceRevision", "mutable-main"),
            ("row.runId", "previous-run"), ("row.audioSha256", "d" * 64), ("row.transcriptSha256", "d" * 64),
            ("row.languageTag", "pt-BR"), ("row.processor", "CPU"), ("row.modelSha256", "d" * 64),
            ("row.runtimeSha256", "d" * 64), ("row.evidenceSha256", "d" * 64), ("row.isFinal", False),
            ("row.isFinal", 1), ("row.clipId", "absent"), ("row.status", "missing"), ("row.text", "\ud800")]
        for field, value in mutations:
            self.result = copy.deepcopy(original)
            target = self.result
            if field.startswith("run."):
                target = target["run"]
            elif field.startswith("row."):
                target = target["observations"][0]
            target[field.rsplit(".", 1)[-1]] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                # ASCII escaping permits a deliberately malformed surrogate in JSON.
                self.results.write_text(json.dumps(self.result), encoding="utf-8")
                evaluation.score_results(self.manifest, self.results)
        self.result = copy.deepcopy(original)
        self.result["observations"].append(copy.deepcopy(self.result["observations"][0]))
        with self.assertRaisesRegex(ValueError, "Duplicate observation"):
            self._score()
        self.result = copy.deepcopy(original)
        self.document["clips"][0]["split"] = "train"
        self._save_manifest()
        self.result["manifestSha256"] = digest(self.manifest.read_bytes())
        with self.assertRaisesRegex(ValueError, "not an evaluation clip"):
            self._score()

    def test_successful_cpu_run_retains_cpu_and_failed_npu_never_becomes_cpu_success(self):
        self.result["run"]["processor"] = "CPU"
        self.result["observations"] = [self._observation("a")]
        self.assertEqual(self._score()["identity"]["processor"], "CPU")
        self.result["run"]["processor"] = "NPU"
        self.result["observations"] = [self._observation("a", status="failed")]
        self.result["observations"][0]["processor"] = "CPU"
        with self.assertRaisesRegex(ValueError, "substitution"):
            self._score()

    def test_distance_matches_independent_dynamic_program_for_words_and_characters(self):
        sequences = [tuple(value) for length in range(4) for value in itertools.product(("a", "ç", "ão"), repeat=length)]
        for reference in sequences:
            for hypothesis in sequences:
                self.assertEqual(evaluation.edit_distance(reference, hypothesis), independent_distance(reference, hypothesis))
        self.assertEqual(evaluation.edit_distance("a" * 1000 + "ç", "a" * 1000 + "c"), 1)
        self.assertEqual(evaluation.edit_distance([], ["um", "dois"]), 2)

    def test_cli_writes_no_private_text_and_cannot_replace_any_input_or_accept_duplicate_json_fields(self):
        self.result["observations"] = [self._observation("a")]
        self._save_results()
        output = self.root / "report.json"
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(evaluation.main(["score", "--manifest", str(self.manifest), "--results", str(self.results), "--output", str(output)]), 0)
            for path in (self.manifest, self.results, self.root / "a.wav", self.root / "a.txt", self.root / "permission.txt", self.root / "run-evidence.json"):
                before = path.read_bytes()
                self.assertEqual(evaluation.main(["score", "--manifest", str(self.manifest), "--results", str(self.results), "--output", str(path)]), 2)
                self.assertEqual(path.read_bytes(), before)
        report = json.loads(output.read_text())
        self.assertEqual(report["resultsSha256"], digest(self.results.read_bytes()))
        self.assertNotIn("São Miguel tem mar", output.read_text())
        self.assertNotIn("FORMAT CONTROL", output.read_text())
        self.assertEqual(list(self.root.glob(".asr-report-*")), [])
        self.manifest.write_bytes(b'{"schemaVersion":1,' + self.manifest.read_bytes()[1:])
        with self.assertRaisesRegex(ValueError, "Duplicate JSON field"):
            evaluation.validate_manifest(self.manifest)


if __name__ == "__main__":
    unittest.main()

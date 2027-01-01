import hashlib
import io
import json
import unittest
from zipfile import ZipFile

from scripts.benchmark_editorial_answers import benchmark, links


class EditorialBenchmarkTest(unittest.TestCase):
    def evaluate(self, logs=(), incomplete=False):
        def record(**fields):
            return json.dumps({"fields": fields})

        answer = record(current_run_id="r1", timeline=[{"type": "NOTICE", "content": "Ultra mode · 8 sources"}],
                        content="[A](https://a.example/1) [A](https://www.a.example/2)")
        digest = hashlib.sha256(answer.encode()).hexdigest()
        parts = [json.dumps({"kind": "diagnostic_record_chunk", "recordSha256": digest, "chunkCount": 2,
                             "chunkIndex": i, "content": value}) for i, value in enumerate((answer[:7], answer[7:]))]
        storage = io.BytesIO()
        with ZipFile(storage, "w") as archive:
            archive.writestr("conversation.jsonl", "\n".join(parts[:1] if incomplete else parts[::-1]))
            archive.writestr("runs.jsonl", record(run_id="r1", started_at=1, completed_at=72, status="COMPLETED"))
            archive.writestr("recent-app-logs.jsonl", "\n".join(json.dumps({"line": line}) for line in logs))
            archive.writestr("tool-receipts.jsonl", "\n".join(
                record(run_id="r1", tool_name="read_url", status=status)
                for status in ["COMPLETED"] * 3 + ["FAILED"]))
        with ZipFile(storage) as archive:
            return list(benchmark(archive))[0]

    def test_read_success_does_not_prove_display(self):
        report = self.evaluate(["PREVIEW_DECODED · surface=editorial_hero · run=r1",
                                "PREVIEW_DRAWN_IN_VIEWPORT · surface=thumbnail · run=r1",
                                "BLOCK_DRAWN_IN_VIEWPORT · run=r2 · kind=FACT"])
        self.assertIsNone(report["viewport_receipts"])
        self.assertTrue(report["review_source_diversity"])
        self.assertFalse(report["within_target"])
        self.assertEqual((3, 4), (report["reads"], report["attempts"]))
        self.assertNotIn("a.example", json.dumps(report))

    def test_correlate_visible_components(self):
        report = self.evaluate(["PREVIEW_DRAWN_IN_VIEWPORT · surface=editorial_hero · run=r1",
                                "BLOCK_DRAWN_IN_VIEWPORT · run=r1 · kind=TIMELINE"] * 2)
        self.assertEqual(["PHOTO", "TIMELINE"], report["viewport_receipts"])

    def test_incomplete_answers_are_not_scored(self):
        with self.assertRaises(ValueError):
            self.evaluate(incomplete=True)

    def test_exclude_images_and_invalid_urls(self):
        self.assertFalse(links("![Image](https://example.org/img) [bad](https://[) [x](https://user@example.org/)"))

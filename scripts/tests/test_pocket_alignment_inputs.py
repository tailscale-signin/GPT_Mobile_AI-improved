"""Selected public audio and model inputs must retain their published identities."""

import hashlib
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import prepare_pocket_alignment_inputs as inputs


class PocketAlignmentInputsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def test_model_download_requires_exact_size_hash_and_reuses_verified_bytes(self):
        target = self.root / "model.onnx"
        body = b"verified weights"
        digest = hashlib.sha256(body).hexdigest()
        calls = []

        def source(url, **unused):
            calls.append(url)
            return io.BytesIO(body)

        inputs.fetch("https://models.example/model", target, len(body), digest, source)
        inputs.fetch("https://models.example/model", target, len(body), digest, source)
        self.assertEqual(1, len(calls))
        self.assertEqual(body, target.read_bytes())
        for corrupt in (b"short", body + b"extra", b"bad-----weights"):
            target.unlink(missing_ok=True)
            with self.subTest(corrupt=corrupt), self.assertRaises(ValueError):
                inputs.fetch("https://models.example/model", target, len(body), digest, lambda *a, **k: io.BytesIO(corrupt))
            self.assertFalse(target.exists())
            self.assertFalse(list(self.root.glob("*.part")))

    def fixture(self, body=b"wave", kind=tarfile.REGTYPE, name="test/reference.wav"):
        stream = io.BytesIO()
        with tarfile.open(fileobj=stream, mode="w:gz") as archive:
            entry = tarfile.TarInfo(name)
            entry.type = kind
            entry.size = len(body) if kind == tarfile.REGTYPE else 0
            entry.linkname = "/outside"
            archive.addfile(entry, io.BytesIO(body) if kind == tarfile.REGTYPE else None)
        data = stream.getvalue()
        record = {"archive_url": "https://models.example/audio", "archive_bytes": len(data), "recordings": [
            {"file": "language-reference.wav", "archive_member": "test/reference.wav", "bytes": 4, "sha256": hashlib.sha256(b"wave").hexdigest()}
        ]}
        return record, lambda *a, **k: io.BytesIO(data)

    def test_selective_archive_reads_verify_bytes_and_never_extract_arbitrary_paths(self):
        record, source = self.fixture()
        inputs.fetch_recordings(record, self.root, source)
        self.assertEqual(b"wave", (self.root / "language-reference.wav").read_bytes())
        self.assertEqual(["language-reference.wav"], [p.name for p in self.root.iterdir()])
        # A previously verified member does not reopen the network archive.
        inputs.fetch_recordings(record, self.root, lambda *a, **k: self.fail("Unexpected download"))

    def test_corrupt_missing_or_linked_member_is_rejected_without_partial_fixture(self):
        for options in ({"body": b"evil"}, {"kind": tarfile.SYMTYPE}, {"name": "../reference.wav"}):
            with self.subTest(options=options), self.assertRaises(ValueError):
                record, source = self.fixture(**options)
                inputs.fetch_recordings(record, self.root, source)
            self.assertEqual([], list(self.root.iterdir()))

    def test_fixture_destination_cannot_escape_output_directory(self):
        record, source = self.fixture()
        record["recordings"][0]["file"] = "../escape.wav"
        with self.assertRaisesRegex(ValueError, "basename"):
            inputs.fetch_recordings(record, self.root, source)

    def test_bounded_archive_rejects_excess_bytes(self):
        source = inputs.BoundedArchive(io.BytesIO(b"12345"), 4)
        self.assertEqual(b"12", source.read(2))
        with self.assertRaisesRegex(ValueError, "transfer size"):
            source.read(3)

    def test_publisher_transcript_must_match_both_raw_and_normalized_text(self):
        body = '1\treference.wav\tL’été.\tl’été\tl | é\t16000\tFEMALE\n'.encode()
        record = {"transcript_url": "https://models.example/test.tsv", "transcript_sha256": hashlib.sha256(body).hexdigest(), "recordings": [
            {"archive_member": "test/reference.wav", "raw_text": "L’été.", "text": "l’été"}
        ]}
        inputs.verify_transcripts(record, lambda *a, **k: io.BytesIO(body))
        record["recordings"][0]["text"] = "invented recognition"
        with self.assertRaisesRegex(ValueError, "publisher reference"):
            inputs.verify_transcripts(record, lambda *a, **k: io.BytesIO(body))

    def test_manifest_contains_every_language_independent_audio_pins_and_explicit_limits(self):
        spec = json.loads(inputs.MANIFEST.read_text())
        self.assertEqual({"en_us", "fr_fr", "de_de", "es_419", "it_it", "pt_br", "nl_nl"}, {x["language"] for x in spec["dataset"]["languages"]})
        self.assertEqual(328_184_981, sum(x["bytes"] for x in spec["models"]["files"]))
        for language in spec["dataset"]["languages"]:
            self.assertIn(spec["dataset"]["revision"], language["archive_url"])
            self.assertEqual(2, len(language["recordings"]))
            for recording in language["recordings"]:
                self.assertEqual(64, len(recording["sha256"]))
                self.assertEqual(16000, recording["sample_rate"])
                self.assertLessEqual(recording["sample_frames"], 8 * 16000)
                self.assertTrue(recording["text"])
        self.assertIn("no manually annotated word boundaries", spec["purpose"])


if __name__ == "__main__":
    unittest.main()

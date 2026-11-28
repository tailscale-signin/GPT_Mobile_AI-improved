"""Integrity and worker-boundary tests; controlled PCM is not real speech evidence."""

import array
import collections
import copy
import io
import json
from pathlib import Path
import signal
import struct
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unicodedata
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import capture_pocket_alignment_fixtures as capture


class FixtureIntegrityTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.directory = Path(self.temporary.name)

    def tearDown(self):
        self.temporary.cleanup()

    def manifest(self):
        records = []
        for index, fixture in enumerate(capture.FIXTURES):
            path = self.directory / capture.fixture_name(index)
            pcm = struct.pack("<4f", .1 + index / 100, -.2, .05, 0.0)
            capture.write_float_wav(path, pcm, 4)
            records.append(fixture | {"file": path.name, "bytes": path.stat().st_size, "sha256": capture.smoke.sha256(path), "sample_rate": 24_000, "sample_frames": 4})
        return capture.base_manifest() | {"status": "COMPLETE", "inference_executed": True, "recordings": records}

    def test_declared_public_sources_cover_all_seven_actual_voices_twice(self):
        counts = collections.Counter(row["language"] for row in capture.FIXTURES)
        self.assertEqual({"en_us": 2, "fr_fr": 2, "de_de": 2, "es_419": 2, "it_it": 2, "pt_br": 2, "nl_nl": 2}, counts)
        self.assertEqual({"azelma", "estelle", "juergen", "lola", "giovanni", "rafael", "daan"}, {row["voice"] for row in capture.FIXTURES})
        self.assertEqual(14, len({row["text"] for row in capture.FIXTURES}))
        self.assertTrue({row["voice"] for row in capture.FIXTURES} <= set(capture.MODEL["required_voices"]))
        capture.smoke.verify_catalog(capture.MODEL)
        for fixture in capture.FIXTURES:
            text = fixture["text"]
            self.assertEqual(text, unicodedata.normalize("NFC", text))
            self.assertTrue(2 <= len(text.split()) <= 8 and len(text) <= 128)
            self.assertTrue(all(character.isalpha() or character == " " for character in text))

    def test_float_wav_preserves_every_owned_sample_bit_and_declares_the_exact_frame_count(self):
        path = self.directory / "owned.wav"
        pcm = struct.pack("<5f", 0.1234567, -0.8765432, 0.0, -0.0, 1.01)
        capture.write_float_wav(path, pcm, 5)
        self.assertEqual((24_000, 5), capture.inspect_wav(path))
        data = path.read_bytes()
        position = data.index(b"data")
        self.assertEqual(len(pcm), struct.unpack_from("<I", data, position + 4)[0])
        self.assertEqual(pcm, data[position + 8:])

    def test_empty_silent_nonfinite_and_oversized_pcm_cannot_be_published(self):
        invalid = [(b"", 0), (struct.pack("<f", 0.0), 1), (struct.pack("<f", float("nan")), 1), (struct.pack("<f", float("inf")), 1), (b"", capture.MAX_FRAMES + 1), (struct.pack("<f", .1), 2)]
        for data, frames in invalid:
            path = self.directory / "invalid.wav"
            with self.assertRaises(RuntimeError):
                capture.write_float_wav(path, data, frames)
            self.assertFalse(path.exists())

    def test_complete_manifest_is_bound_to_exact_files_fixed_sources_and_runtime(self):
        manifest = self.manifest()
        self.assertEqual(14, len(capture.validate_manifest(self.directory, manifest)))
        for key in ("source_sha256", "speech_model_sha256", "speech_model_revision", "sdk_version", "sdk_native_sha256"):
            changed = copy.deepcopy(manifest)
            changed[key] = "unverified"
            with self.assertRaisesRegex(RuntimeError, "identity mismatch"):
                capture.validate_manifest(self.directory, changed)

    def test_recognized_or_reordered_transcripts_and_unsafe_filenames_are_rejected(self):
        manifest = self.manifest()
        mutations = [
            lambda rows: rows[0].update(text="an ASR guess"),
            lambda rows: rows[0].update(voice="alba"),
            lambda rows: rows.reverse(),
            lambda rows: rows[0].update(file="../outside.wav"),
            lambda rows: rows.pop(),
        ]
        for mutate in mutations:
            changed = copy.deepcopy(manifest)
            mutate(changed["recordings"])
            with self.assertRaises(RuntimeError):
                capture.validate_manifest(self.directory, changed)

    def test_tampered_wav_or_sample_domain_cannot_reuse_a_complete_receipt(self):
        manifest = self.manifest()
        for key, value in [("bytes", 1), ("sha256", "0" * 64), ("sample_frames", 5), ("sample_rate", 16_000)]:
            changed = copy.deepcopy(manifest)
            changed["recordings"][0][key] = value
            with self.assertRaises(RuntimeError):
                capture.validate_manifest(self.directory, changed)
        path = self.directory / manifest["recordings"][0]["file"]
        data = bytearray(path.read_bytes())
        struct.pack_into("<I", data, 24, 16_000)
        path.write_bytes(data)
        manifest["recordings"][0]["sha256"] = capture.smoke.sha256(path)
        with self.assertRaisesRegex(RuntimeError, "mono 24 kHz"):
            capture.validate_manifest(self.directory, manifest)

    def test_symlinks_and_duplicate_audio_are_not_accepted_as_distinct_recordings(self):
        manifest = self.manifest()
        first = self.directory / manifest["recordings"][0]["file"]
        second = self.directory / manifest["recordings"][1]["file"]
        second.write_bytes(first.read_bytes())
        manifest["recordings"][1]["sha256"] = capture.smoke.sha256(second)
        with self.assertRaisesRegex(RuntimeError, "duplicated"):
            capture.validate_manifest(self.directory, manifest)
        second.unlink()
        second.symlink_to(first)
        with self.assertRaisesRegex(RuntimeError, "regular file"):
            capture.validate_manifest(self.directory, manifest)


class ControlledTask:
    def __init__(self, chunks):
        self.chunks = chunks
        self.selection = None
        self.closed = False

    def open_stream(self, **selection):
        self.selection = selection
        return self

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.closed = True

    def __iter__(self):
        return iter(self.chunks)


def chunk(samples=(.1, -.2), *, final=True, rate=24_000):
    return SimpleNamespace(samples=array.array("f", samples), is_final=final, sample_rate_hz=rate, word_timestamps="untrusted SDK estimates are deliberately ignored")


class CaptureBoundaryTest(unittest.TestCase):
    def test_exact_source_voice_and_locale_own_the_captured_float_pcm(self):
        task = ControlledTask([chunk(final=False), chunk((.3,), final=True)])
        fixture = capture.FIXTURES[2]
        pcm, frames = capture.collect_fixture(task, fixture)
        self.assertEqual(3, frames)
        self.assertEqual(struct.pack("<3f", .1, -.2, .3), pcm)
        self.assertEqual({"initial_text": fixture["text"], "voice_id": "estelle", "locale": "fr", "finish_input": True}, task.selection)
        self.assertTrue(task.closed)

    def test_incomplete_invalid_or_unbounded_streams_close_without_publishing_pcm(self):
        cases = [
            [chunk(final=False)],
            [chunk(rate=16_000)],
            [chunk(), chunk()],
            [chunk((float("nan"),))],
            [chunk((0.0,))],
            [chunk((), final=False)] * (capture.MAX_PACKETS + 1),
            [chunk((.1,) * (capture.MAX_FRAMES + 1))],
        ]
        for chunks in cases:
            task = ControlledTask(chunks)
            with self.assertRaises(RuntimeError):
                capture.collect_fixture(task, capture.FIXTURES[0])
            self.assertTrue(task.closed)

    def test_missing_runtime_prerequisite_replaces_stale_success_before_download_or_native_work(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            (directory / "manifest.json").write_text('{"status":"COMPLETE"}')
            arguments = ["capture", "--model-dir", str(directory / "models"), "--output-dir", str(directory)]
            with patch.object(sys, "argv", arguments), patch.object(capture.smoke, "prerequisites", side_effect=RuntimeError("CPU topology missing")), patch.object(capture.smoke, "provision_model") as provision, patch.object(capture, "run_worker") as worker:
                self.assertEqual(2, capture.main())
            provision.assert_not_called()
            worker.assert_not_called()
            receipt = json.loads((directory / "manifest.json").read_text())
            self.assertEqual("BLOCKED", receipt["status"])
            self.assertIs(False, receipt["inference_executed"])
            self.assertEqual([], receipt["recordings"])

    def test_worker_deadline_terminates_and_then_kills_a_stuck_native_process_group(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            process = Mock(pid=1234, stdout=io.BytesIO(b"controlled native log\n"))
            process.poll.return_value = None
            process.wait.side_effect = [subprocess.TimeoutExpired("worker", 30), subprocess.TimeoutExpired("worker", 10), -9]
            args = SimpleNamespace(model_dir=directory, output_dir=directory, timeout=30)
            with patch.object(capture.subprocess, "Popen", return_value=process), patch.object(capture.os, "killpg") as kill:
                self.assertEqual(1, capture.run_worker(args, capture.base_manifest()))
            self.assertEqual([(1234, signal.SIGTERM), (1234, signal.SIGKILL)], [call.args for call in kill.call_args_list])
            receipt = json.loads((directory / "manifest.json").read_text())
            self.assertEqual("FAILED", receipt["status"])
            self.assertTrue(receipt["timed_out"])
            self.assertIsNone(receipt["inference_executed"])
            self.assertTrue(process.stdout.closed)

    def test_parent_interruption_retires_its_worker_before_propagating(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            process = Mock(pid=1234, stdout=io.BytesIO())
            process.poll.return_value = None
            process.wait.side_effect = [KeyboardInterrupt(), -15]
            args = SimpleNamespace(model_dir=directory, output_dir=directory, timeout=30)
            with patch.object(capture.subprocess, "Popen", return_value=process), patch.object(capture.os, "killpg") as kill:
                with self.assertRaises(KeyboardInterrupt):
                    capture.run_worker(args, capture.base_manifest())
            kill.assert_called_once_with(1234, signal.SIGTERM)
            self.assertTrue(process.stdout.closed)


if __name__ == "__main__":
    unittest.main()

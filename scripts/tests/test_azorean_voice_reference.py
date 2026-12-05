"""Reference preparation tests use synthetic PCM, never authentic speaker evidence."""

from array import array
import copy
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import wave

from scripts import azorean_voice_reference as reference


MEDIA_AVAILABLE = bool(shutil.which("ffmpeg") and shutil.which("ffprobe"))


class AzoreanVoiceReferenceTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="azorean-reference-unit-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.source = self.root / "synthetic input.wav"
        self.make_wave(self.source)
        self.catalog = self.root / "catalog.json"
        reference.write_json(self.catalog, {"schemaVersion": 1, "sources": [
            {"videoId": video, "url": reference.canonical_url(video), "rights": {"voiceConditioning": "not-established"}}
            for video in reference.VIDEO_IDS
        ]})
        self.review_path = self.root / "review.json"
        self.review = {
            "schemaVersion": 1, "sourceVideoId": reference.VIDEO_IDS[0], "sourceSha256": reference.sha256(self.source),
            "startSeconds": 1, "endSeconds": 3, "audioStream": 0, "channel": 1,
            "speakerId": "synthetic-speaker-01", "reviewerId": "synthetic-reviewer-01",
            "originalAudio": True, "speechOnly": True, "singleSpeaker": True, "noMusic": True,
            "transcript": None, "targetIsland": "sao-miguel",
        }
        reference.write_json(self.review_path, self.review)
        self.args = SimpleNamespace(input=self.source, review=self.review_path, catalog=self.catalog,
                                    output=self.root / "prepared", timeout=20)

    def make_wave(self, path, rate=24000, silence=False):
        samples = array("h")
        for second in range(4):
            pair = (0, 0) if silence else ((100, -100) if second in (0, 3) else (1000, -2000))
            samples.extend(pair * rate)
        if sys.byteorder != "little":
            samples.byteswap()
        with wave.open(str(path), "wb") as output:
            output.setparams((2, 2, rate, 0, "NONE", "not compressed"))
            output.writeframes(samples.tobytes())

    def make_delayed_video(self, origin=0):
        audio = self.root / "timestamp-blocks.wav"
        samples = array("h")
        for value in range(1000, 7000, 1000):
            samples.extend([value] * 24000)
        if sys.byteorder != "little":
            samples.byteswap()
        with wave.open(str(audio), "wb") as output:
            output.setparams((1, 2, 24000, 0, "NONE", "not compressed"))
            output.writeframes(samples.tobytes())
        media = self.root / "delayed.mkv"
        subprocess.run([shutil.which("ffmpeg"), "-nostdin", "-v", "error", "-n",
                        "-f", "lavfi", "-i", "color=size=16x16:rate=1:duration=8",
                        "-itsoffset", "2", "-i", str(audio), "-map", "0:v:0", "-map", "1:a:0",
                        "-c:v", "ffv1", "-c:a", "pcm_s16le", "-output_ts_offset", str(origin), str(media)],
                       check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=20)
        self.args.input = media
        return reference.sha256(media)

    def update_review(self, **changes):
        record = {**self.review, **changes}
        reference.write_json(self.review_path, record)
        return record

    def prepare(self):
        return reference.prepare_reference(self.args)

    def assert_uncompleted(self):
        self.assertFalse(self.args.output.exists())
        self.assertEqual(list(self.root.glob(".prepared-*")), [])

    def test_template_binds_source_and_requires_explicit_review_without_overwrite(self):
        target = self.root / "blank.json"
        args = SimpleNamespace(input=self.source, catalog=self.catalog, source_video_id=reference.VIDEO_IDS[1], output=target)
        result = reference.review_template(args)
        self.assertEqual(result["sourceSha256"], reference.sha256(self.source))
        self.assertEqual(result["sourceVideoId"], reference.VIDEO_IDS[1])
        for key in ("startSeconds", "endSeconds", "audioStream", "channel", "transcript"):
            self.assertIsNone(result[key])
        for key in ("originalAudio", "speechOnly", "singleSpeaker", "noMusic"):
            self.assertIs(result[key], False)
        with self.assertRaises(ValueError):
            reference.validate_review(result)
        retained = target.read_bytes()
        with self.assertRaises(FileExistsError):
            reference.review_template(args)
        self.assertEqual(target.read_bytes(), retained)

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for added-source integration")
    def test_added_sources_reach_prepared_provenance_without_inventing_speaker_permissions(self):
        for video in ("hNpAJm2lhWA", "7BTcK35UI38", "LqAg6ZNUzIM"):
            with self.subTest(video=video):
                target = self.root / f"{video}-review.json"
                template = reference.review_template(SimpleNamespace(input=self.source, catalog=reference.DEFAULT_CATALOG,
                    source_video_id=video, output=target))
                self.assertEqual(template["sourceVideoId"], video)
                self.assertFalse(template["singleSpeaker"])
                review = {**self.review, "sourceVideoId": video, "targetIsland": "terceira"}
                reference.write_json(target, review)
                self.args.review = target
                self.args.catalog = reference.DEFAULT_CATALOG
                self.args.output = self.root / f"prepared-{video}"
                result = self.prepare()
                provenance = reference.validate_reference_provenance(self.args.output / "reference.json",
                    self.args.output / "reference.wav", review["speakerId"])
                self.assertEqual(provenance["source"]["videoId"], video)
                self.assertEqual(provenance["source"]["url"], f"https://www.youtube.com/watch?v={video}")
                self.assertEqual(provenance["targetIsland"], "terceira")  # Explicit evaluation target, not inferred origin.
                self.assertEqual(result["voiceConditioningPermission"], "not established")
                permission = reference.read_json(self.args.output / "consent.template.json")
                for field in ("allowVoiceCloning", "allowCandidateEvaluation", "allowVoiceStateExport"):
                    self.assertFalse(permission[field])

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for PCM conversion")
    def test_real_media_selects_only_the_requested_channel_and_frame_window(self):
        result = self.prepare()
        with wave.open(str(self.args.output / "reference.wav"), "rb") as source:
            self.assertEqual(source.getparams()[:3], (1, 2, 24000))
            self.assertEqual(source.getnframes(), 48000)
            self.assertEqual(source.readframes(48001), b"\x30\xf8" * 48000)
        self.assertEqual(reference.checked_reference(self.args.output), result)
        self.assertEqual(result["source"]["url"], reference.canonical_url(reference.VIDEO_IDS[0]))
        self.assertEqual(result["source"]["file"]["sha256"], self.review["sourceSha256"])
        self.assertEqual(result["excerpt"]["channel"], 1)
        self.assertEqual(result["excerpt"]["startFrame24k"], 24000)
        self.assertEqual(result["excerpt"]["endFrame24k"], 72000)
        self.assertEqual({p.name for p in self.args.output.iterdir()}, {"reference.wav", "reference.json", "consent.template.json"})
        self.assertNotIn(str(self.root), (self.args.output / "reference.json").read_text())

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for resampling")
    def test_real_resampling_preserves_duration_and_records_source_rate(self):
        self.make_wave(self.source, rate=48000)
        self.update_review(sourceSha256=reference.sha256(self.source))
        result = self.prepare()
        self.assertEqual(result["reference"]["frames"], 48000)
        self.assertEqual(result["excerpt"]["sourceSampleRateHz"], 48000)
        self.assertEqual(result["reference"]["sampleRateHz"], 24000)

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for source timestamp controls")
    def test_delayed_audio_rejects_missing_media_time_and_selects_the_requested_video_window(self):
        digest = self.make_delayed_video()
        self.update_review(sourceSha256=digest, channel=0, startSeconds=1, endSeconds=3)
        with self.assertRaises(ValueError):
            self.prepare()
        self.assert_uncompleted()
        self.update_review(sourceSha256=digest, channel=0, startSeconds=3, endSeconds=5)
        result = self.prepare()
        with wave.open(str(self.args.output / "reference.wav"), "rb") as audio:
            self.assertEqual(audio.getnframes(), 48000)
            self.assertEqual(audio.readframes(24000), b"\xd0\x07" * 24000)
            self.assertEqual(audio.readframes(24000), b"\xb8\x0b" * 24000)
        clock = result["excerpt"]["clock"]
        self.assertEqual(clock["basis"], "media-presentation-relative-to-format-start")
        self.assertEqual(float(clock["formatStartTimeSeconds"]), 0)
        self.assertEqual(float(clock["streamStartTimeSeconds"]), 2)
        self.assertEqual(clock["mediaOriginFrame24k"], 0)

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for source timestamp controls")
    def test_nonzero_container_start_is_normalized_without_removing_the_audio_delay(self):
        digest = self.make_delayed_video(origin=100)
        self.update_review(sourceSha256=digest, channel=0, startSeconds=3, endSeconds=5)
        result = self.prepare()
        with wave.open(str(self.args.output / "reference.wav"), "rb") as audio:
            self.assertEqual(audio.getnframes(), 48000)
            self.assertEqual(audio.readframes(24000), b"\xd0\x07" * 24000)
            self.assertEqual(audio.readframes(24000), b"\xb8\x0b" * 24000)
        clock = result["excerpt"]["clock"]
        self.assertEqual(float(clock["formatStartTimeSeconds"]), 100)
        self.assertEqual(float(clock["streamStartTimeSeconds"]), 102)
        self.assertEqual(clock["mediaOriginFrame24k"], 2400000)
        self.assertEqual(reference.checked_reference(self.args.output), result)

    def test_source_clock_rejects_ambiguous_or_invalid_origins(self):
        for format_start, stream_start in ((None, "2.000000"), ("NaN", "0.0"), ("inf", "0.0"),
                                          ("0.0", "nan"), (True, "0.0"), ("1000000001", None)):
            with self.subTest(format_start=format_start, stream_start=stream_start):
                with self.assertRaises(ValueError):
                    reference.source_clock(format_start, stream_start)
        clock = reference.source_clock(None, None)
        self.assertEqual(clock["mediaOriginFrame24k"], 0)
        self.assertEqual(clock["originEvidence"], "zero for untimestamped input")

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for provenance tests")
    def test_permission_template_cannot_be_used_as_a_conditioning_receipt(self):
        result = self.prepare()
        from scripts.pocket_portuguese_voice import validate_consent
        path = self.args.output / "consent.template.json"
        consent = reference.read_json(path)
        self.assertEqual(consent["referenceSha256"], result["reference"]["sha256"])
        for key in ("allowVoiceCloning", "allowCandidateEvaluation", "allowVoiceStateExport"):
            self.assertIs(consent[key], False)
        with self.assertRaisesRegex(ValueError, "permission"):
            validate_consent(path, result["reference"]["sha256"])
        self.assertFalse(result["androidImportCompatible"])
        self.assertEqual(result["acousticQualification"], "not evaluated")

    def test_mismatched_source_digest_rejects_before_media_execution(self):
        self.update_review(sourceSha256="0" * 64)
        with patch.object(reference, "run_media") as media:
            with self.assertRaisesRegex(ValueError, "this local source"):
                self.prepare()
        media.assert_not_called()
        self.assert_uncompleted()

    def test_unknown_duplicate_or_mismatched_catalogue_sources_are_rejected(self):
        original = reference.read_json(self.catalog)
        for change in ("duplicate", "unknown", "url"):
            with self.subTest(change=change):
                catalog = copy.deepcopy(original)
                if change == "duplicate":
                    catalog["sources"][1] = catalog["sources"][0]
                elif change == "unknown":
                    catalog["sources"][0]["videoId"] = "other-source"
                else:
                    catalog["sources"][0]["url"] = "https://example.invalid/audio"
                reference.write_json(self.catalog, catalog)
                with self.assertRaises(ValueError):
                    reference.checked_catalog(self.catalog)

    def test_incomplete_older_source_catalogue_requires_explicit_refresh(self):
        catalog = reference.read_json(self.catalog)
        catalog["sources"] = catalog["sources"][:3]
        reference.write_json(self.catalog, catalog)
        with self.assertRaisesRegex(ValueError, "current shipped catalogue"):
            reference.checked_catalog(self.catalog)

    def test_review_rejects_unreviewed_dubbed_sung_mixed_and_music_samples(self):
        for key in ("originalAudio", "speechOnly", "singleSpeaker", "noMusic"):
            for value in (False, "true", 1):
                with self.subTest(key=key, value=value):
                    self.update_review(**{key: value})
                    with patch.object(reference, "run_media") as media:
                        with self.assertRaisesRegex(ValueError, "original, unsung speech"):
                            self.prepare()
                        media.assert_not_called()
        self.assert_uncompleted()

    def test_invalid_review_offsets_and_types_are_rejected(self):
        for changes in ({"startSeconds": -1}, {"endSeconds": 1}, {"endSeconds": 100},
                        {"startSeconds": None}, {"startSeconds": True}, {"endSeconds": float("inf")},
                        {"endSeconds": 10**400}, {"channel": -1}, {"audioStream": True},
                        {"channel": "1"}, {"schemaVersion": True}, {"targetIsland": "canada"}):
            with self.subTest(changes=changes):
                with self.assertRaises(ValueError):
                    reference.validate_review({**self.review, **changes})

    def test_caption_text_needs_separate_manual_verification(self):
        for status in ("automatic", "youtube-subtitles", "unknown"):
            with self.assertRaisesRegex(ValueError, "manually checked"):
                reference.validate_review({**self.review, "transcript": {
                    "text": "Synthetic transcript only.", "verification": status, "verifierId": "reviewer-01"}})
        transcript = {"text": "Amanhã vou à Ribeira Quente.", "verification": "human-checked", "verifierId": "reviewer-01"}
        self.assertEqual(reference.validate_review({**self.review, "transcript": transcript})["transcript"], transcript)
        self.assertIsNone(reference.validate_review(self.review)["transcript"])

    def test_extra_or_duplicate_review_fields_are_rejected(self):
        self.update_review(allowVoiceCloning=True)
        with self.assertRaisesRegex(ValueError, "Unknown review"):
            self.prepare()
        self.review_path.write_text('{"schemaVersion":1,"schemaVersion":1}')
        with self.assertRaisesRegex(ValueError, "Duplicate JSON"):
            self.prepare()

    def test_nonlocal_symlink_empty_and_oversized_inputs_are_rejected(self):
        with self.assertRaises(ValueError):
            reference.local_input("https://www.youtube.com/watch?v=u7efyRaaTUU", 1024)
        link = self.root / "linked.wav"
        link.symlink_to(self.source)
        with self.assertRaisesRegex(ValueError, "local regular file"):
            reference.local_input(link, reference.MAX_INPUT_BYTES)
        empty = self.root / "empty.wav"
        empty.touch()
        with self.assertRaisesRegex(ValueError, "empty"):
            reference.local_input(empty, 1024)
        with patch.object(reference, "MAX_INPUT_BYTES", 8):
            with self.assertRaisesRegex(ValueError, "byte bound"):
                self.prepare()

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for invalid-media controls")
    def test_source_without_selected_stream_or_channel_cannot_be_prepared(self):
        for changes in ({"audioStream": 1}, {"channel": 2}):
            self.update_review(**changes)
            with self.assertRaises(ValueError):
                self.prepare()
            self.assert_uncompleted()

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for invalid-media controls")
    def test_out_of_source_window_is_not_padded_into_a_valid_reference(self):
        self.update_review(startSeconds=3, endSeconds=5)
        with self.assertRaises(ValueError):
            self.prepare()
        self.assert_uncompleted()

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for invalid-media controls")
    def test_silence_is_rejected_and_staging_removed(self):
        self.make_wave(self.source, silence=True)
        self.update_review(sourceSha256=reference.sha256(self.source))
        with self.assertRaisesRegex(ValueError, "digital silence"):
            self.prepare()
        self.assert_uncompleted()

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for invalid-media controls")
    def test_truncated_source_does_not_produce_a_success_receipt(self):
        data = self.source.read_bytes()
        self.source.write_bytes(data[:len(data) // 2])
        self.update_review(sourceSha256=reference.sha256(self.source))
        with self.assertRaises(ValueError):
            self.prepare()
        self.assert_uncompleted()

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for atomicity tests")
    def test_changed_source_during_conversion_discards_the_output(self):
        real = reference.run_media
        def run(command, timeout):
            result = real(command, timeout)
            if str(command[-1]).endswith("reference.wav"):
                self.source.write_bytes(self.source.read_bytes() + b"changed")
            return result
        with patch.object(reference, "run_media", side_effect=run):
            with self.assertRaisesRegex(ValueError, "Source changed"):
                self.prepare()
        self.assert_uncompleted()

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for atomicity tests")
    def test_changed_review_or_catalogue_discards_the_output(self):
        real = reference.run_media
        for target in (self.review_path, self.catalog):
            original = target.read_bytes()
            def run(command, timeout):
                result = real(command, timeout)
                if str(command[-1]).endswith("reference.wav"):
                    target.write_bytes(original + b"\n")
                return result
            with patch.object(reference, "run_media", side_effect=run):
                with self.assertRaisesRegex(ValueError, "Review or catalogue changed"):
                    self.prepare()
            self.assert_uncompleted()
            target.write_bytes(original)

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for atomicity tests")
    def test_timeout_and_decoder_failure_leave_no_complete_reference(self):
        real = reference.subprocess.run
        for failure in ("timeout", "decode"):
            def run(command, **kwargs):
                if str(command[-1]).endswith("reference.wav"):
                    Path(command[-1]).write_bytes(b"partial")
                    if failure == "timeout":
                        raise subprocess.TimeoutExpired(command, 1)
                    return subprocess.CompletedProcess(command, 1, b"", b"fixture decoder failure")
                return real(command, **kwargs)
            with patch.object(reference.subprocess, "run", side_effect=run):
                with self.assertRaisesRegex(ValueError, "timed out|processing failed"):
                    self.prepare()
            self.assert_uncompleted()

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for provenance tests")
    def test_changed_reference_bytes_are_rejected(self):
        self.prepare()
        audio = self.args.output / "reference.wav"
        data = bytearray(audio.read_bytes())
        data[-1] ^= 1
        audio.write_bytes(data)
        with self.assertRaisesRegex(ValueError, "identity mismatch"):
            reference.checked_reference(self.args.output)

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for provenance tests")
    def test_source_window_speaker_review_or_processing_cannot_be_relabelled(self):
        original = self.prepare()
        for change in ("url", "window", "clock", "speaker", "review", "filter", "permission", "frames"):
            with self.subTest(change=change):
                record = copy.deepcopy(original)
                if change == "url": record["source"]["url"] = reference.canonical_url(reference.VIDEO_IDS[1])
                elif change == "window": record["excerpt"]["startSeconds"] = 0
                elif change == "clock": record["excerpt"]["clock"]["mediaOriginFrame24k"] = 24000
                elif change == "speaker": record["speakerId"] = "someone-else"
                elif change == "review": record["review"]["declaration"]["reviewerId"] = "someone-else"
                elif change == "filter": record["processing"]["filter"] = "atempo=1.5"
                elif change == "permission": record["voiceConditioningPermission"] = "granted"
                else: record["reference"]["frames"] += 1
                reference.write_json(self.args.output / "reference.json", record)
                with self.assertRaises(ValueError):
                    reference.checked_reference(self.args.output)

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for provenance tests")
    def test_generation_provenance_accepts_exact_copy_and_rejects_wrong_speaker_or_audio(self):
        prepared = self.prepare()
        path = self.args.output / "reference.json"
        copied = self.root / "copied.wav"
        shutil.copyfile(self.args.output / "reference.wav", copied)
        result = reference.validate_reference_provenance(path, copied, self.review["speakerId"])
        self.assertEqual(result["recordSha256"], reference.sha256(path))
        self.assertEqual(result["referenceSha256"], prepared["reference"]["sha256"])
        self.assertEqual(result["targetIsland"], "sao-miguel")
        with self.assertRaisesRegex(ValueError, "speaker differs"):
            reference.validate_reference_provenance(path, copied, "another-speaker")
        copied.write_bytes(copied.read_bytes() + b"changed")
        with self.assertRaisesRegex(ValueError, "conditioning audio"):
            reference.validate_reference_provenance(path, copied, self.review["speakerId"])

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for command-boundary test")
    def test_actual_commands_disable_network_formats_and_preserve_explicit_selection(self):
        real = reference.subprocess.run
        with patch.object(reference.subprocess, "run", wraps=real) as execute:
            self.prepare()
        media_commands = [call.args[0] for call in execute.call_args_list if "-protocol_whitelist" in call.args[0]]
        self.assertEqual(len(media_commands), 2)
        for command in media_commands:
            self.assertEqual(command[command.index("-protocol_whitelist") + 1], "file")
            formats = command[command.index("-format_whitelist") + 1]
            self.assertNotIn("hls", formats)
            self.assertNotIn("concat", formats)
        ffmpeg = media_commands[-1]
        self.assertEqual(ffmpeg[ffmpeg.index("-map") + 1], "0:a:0")
        self.assertIn("pan=mono|c0=c1", ffmpeg[ffmpeg.index("-af") + 1])
        self.assertNotIn("loudnorm", ffmpeg[ffmpeg.index("-af") + 1])
        self.assertNotIn("atempo", ffmpeg[ffmpeg.index("-af") + 1])
        self.assertTrue(all(call.kwargs.get("shell", False) is False for call in execute.call_args_list))

    @unittest.skipUnless(MEDIA_AVAILABLE, "Real local FFmpeg is required for overwrite test")
    def test_existing_destination_is_preserved(self):
        self.args.output.mkdir()
        kept = self.args.output / "keep.txt"
        kept.write_text("keep")
        with self.assertRaisesRegex(ValueError, "Output already exists"):
            self.prepare()
        self.assertEqual(kept.read_text(), "keep")
        self.assertEqual(list(self.args.output.iterdir()), [kept])


if __name__ == "__main__":
    unittest.main()

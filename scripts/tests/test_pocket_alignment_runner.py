"""Reject unbound native output and unverified generated-audio inputs."""

import copy
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import capture_pocket_alignment_fixtures as capture
import run_pocket_alignment_native as runner


class NativeReceiptTest(unittest.TestCase):
    def test_exact_complete_acoustic_output_is_accepted(self):
        runner.validate_acoustic_receipt(self.receipt(), {"source.wav": "audio"}, "model", "vocabulary")

    @staticmethod
    def receipt():
        return {"modelSha256": "model", "vocabularySha256": "vocabulary", "records": [
            {"wav": "source.wav", "wavSha256": "audio", "result": {"status": "ALIGNED"}}
        ], "rollingNeighborhoods": [
            {"sourceWav": "source.wav", "sourceStartFrame": 400, "sourceEndFrame": 16000,
             "firstRequiredSourceWord": 1, "endRequiredSourceWord": 3, "knownSourceWords": 4,
             "windowShiftFrames": shift,
             "result": {"status": "ALIGNED", "inputRate": 16000, "inputFrames": 15600}}
            for shift in (-320, 320)
        ], "sourceDomainProjection": [{"basis": "PAIRED_ANALYSIS_PCM", "modelEmissionsCompared": False,
            "exactTokenProjection": True, "exactDisplayedWordProjection": True, "missingScalingRejected": True,
            "analysisDomainClippingRejected": True, "doubleScalingRejected": True}]}

    def test_whole_utterance_only_or_unbound_rolling_results_cannot_qualify(self):
        mutations = [
            lambda value: value.pop("rollingNeighborhoods"),
            lambda value: value["rollingNeighborhoods"].clear(),
            lambda value: value["rollingNeighborhoods"].pop(),
            lambda value: value["rollingNeighborhoods"].append(copy.deepcopy(value["rollingNeighborhoods"][0])),
            lambda value: value["rollingNeighborhoods"][0].update(sourceWav="unbound.wav"),
            lambda value: value["rollingNeighborhoods"][0].update(windowShiftFrames=0),
            lambda value: value["rollingNeighborhoods"][0].update(sourceStartFrame=True),
            lambda value: value["rollingNeighborhoods"][0].update(knownSourceWords=9),
            lambda value: value["rollingNeighborhoods"][0].update(firstRequiredSourceWord=0),
            lambda value: value["rollingNeighborhoods"][0]["result"].update(inputFrames=15601),
            lambda value: value["rollingNeighborhoods"][0]["result"].update(status="TEXT_MISMATCH"),
        ]
        for mutate in mutations:
            receipt = self.receipt()
            mutate(receipt)
            with self.assertRaises(RuntimeError):
                runner.validate_acoustic_receipt(receipt, {"source.wav": "audio"}, "model", "vocabulary")

    def test_missing_duplicate_changed_or_rejected_record_cannot_qualify(self):
        mutations = [
            lambda value: value.update(modelSha256="other"),
            lambda value: value.update(vocabularySha256="other"),
            lambda value: value["records"].clear(),
            lambda value: value["records"].append(copy.deepcopy(value["records"][0])),
            lambda value: value["records"][0].update(wav="other.wav"),
            lambda value: value["records"][0].update(wavSha256="other"),
            lambda value: value["records"][0]["result"].update(status="TEXT_MISMATCH"),
        ]
        for mutate in mutations:
            receipt = self.receipt()
            mutate(receipt)
            with self.assertRaises(RuntimeError):
                runner.validate_acoustic_receipt(receipt, {"source.wav": "audio"}, "model", "vocabulary")

    def test_missing_partial_or_relabelled_projection_cannot_qualify(self):
        mutations = [
            lambda value: value.pop("sourceDomainProjection"),
            lambda value: value["sourceDomainProjection"].clear(),
            lambda value: value["sourceDomainProjection"].append(copy.deepcopy(value["sourceDomainProjection"][0])),
            lambda value: value["sourceDomainProjection"][0].update(basis="DIFFERENT_WAVEFORMS"),
            lambda value: value["sourceDomainProjection"][0].update(modelEmissionsCompared=True),
        ]
        for key in ("exactTokenProjection", "exactDisplayedWordProjection", "missingScalingRejected",
                    "analysisDomainClippingRejected", "doubleScalingRejected"):
            mutations.append(lambda value, key=key: value["sourceDomainProjection"][0].pop(key))
            mutations.append(lambda value, key=key: value["sourceDomainProjection"][0].update({key: False}))
            mutations.append(lambda value, key=key: value["sourceDomainProjection"][0].update({key: 1}))
        for mutate in mutations:
            receipt = self.receipt()
            mutate(receipt)
            with self.assertRaises(RuntimeError):
                runner.validate_acoustic_receipt(receipt, {"source.wav": "audio"}, "model", "vocabulary")

    def test_generated_manifest_uses_exact_capture_contract_without_native_execution(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            records = []
            for index, fixture in enumerate(capture.FIXTURES):
                path = directory / capture.fixture_name(index)
                capture.write_float_wav(path, struct.pack("<f", .1 + index / 100), 1)
                records.append(fixture | {"file": path.name, "bytes": path.stat().st_size,
                                          "sha256": capture.smoke.sha256(path), "sample_rate": 24_000, "sample_frames": 1})
            manifest = capture.base_manifest() | {"status": "COMPLETE", "inference_executed": True, "recordings": records}
            path = directory / "manifest.json"
            path.write_text(json.dumps(manifest))
            self.assertEqual(records, runner.generated_fixtures(directory))
            manifest["inference_executed"] = False
            path.write_text(json.dumps(manifest))
            with self.assertRaisesRegex(RuntimeError, "incomplete"):
                runner.generated_fixtures(directory)
            path.write_bytes(b" " * (128 * 1024 + 1))
            with self.assertRaisesRegex(ValueError, "oversized"):
                runner.generated_fixtures(directory)
            path.unlink()
            path.symlink_to(directory / records[0]["file"])
            with self.assertRaisesRegex(ValueError, "oversized"):
                runner.generated_fixtures(directory)


if __name__ == "__main__":
    unittest.main()

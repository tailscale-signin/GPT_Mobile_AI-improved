"""Reject unbound native output and unverified generated-audio inputs."""

import copy
import hashlib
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
    SOURCE_TEXT = "before center target after"

    @classmethod
    def validate(cls, receipt, source_text=SOURCE_TEXT, frames=24000, rate=16000, origin="pocket_generated"):
        runner.validate_acoustic_receipt(receipt, {"source.wav": "audio"}, "model", "vocabulary",
                                         {"source.wav": {"text": source_text, "sample_frames": frames,
                                                         "sample_rate": rate, "origin": origin}})

    def test_exact_complete_acoustic_output_is_accepted(self):
        self.validate(self.receipt())

    @staticmethod
    def result(frames, status="ALIGNED", required=("center", "target")):
        starts = [(index + 1) * 100 for index in range(len(" ".join(required)))]
        ends = [value + 50 for value in starts]
        offset, words = 0, []
        for word in required:
            words.append({"word": word, "startFrame": starts[offset], "endFrame": ends[offset + len(word) - 1]})
            offset += len(word) + 1
        return {"name": "rolling_known_source", "status": status, "inputRate": 16000,
                "inputFrames": frames, "analysisFrames": frames, "emissionFrames": (frames - 400) // 320 + 1,
                "pathScore": -.2, "pathGap": .1, "textAgreement": 1., "minimumWordScore": .8,
                "inferenceMicros": 20, "alignmentMicros": 10,
                "tokenStarts": starts if status == "ALIGNED" else [],
                "tokenEnds": ends if status == "ALIGNED" else [],
                "tokenScores": [.8] * len(starts) if status == "ALIGNED" else [],
                "words": words if status == "ALIGNED" else []}

    @classmethod
    def source_result(cls, words, frames):
        result = cls.result(frames, required=[word["word"] for word in words])
        starts, ends = [], []
        for index, word in enumerate(words):
            if index:
                gap_start, gap_end = words[index - 1]["endFrame"], word["startFrame"]
                starts.append(gap_start + (gap_end - gap_start) // 3)
                ends.append(gap_start + (gap_end - gap_start) * 2 // 3)
            count, begin, end = len(word["word"]), word["startFrame"], word["endFrame"]
            starts.extend(begin + (end - begin) * token // count for token in range(count))
            ends.extend(begin + (end - begin) * (token + 1) // count for token in range(count))
        result.update(name="provided_reference", tokenStarts=starts, tokenEnds=ends, words=copy.deepcopy(words))
        return result

    @classmethod
    def receipt(cls, with_retry=False):
        def attempt(start, end, status):
            return {"sourceWavSha256": "audio",
                    "knownSourceSha256": hashlib.sha256(b"before center target after").hexdigest(),
                    "requiredSourceSha256": hashlib.sha256(b"center target").hexdigest(),
                    "firstRequiredSourceWord": 1, "endRequiredSourceWord": 3,
                    "sourceStartFrame": start, "sourceEndFrame": end,
                    "result": cls.result(end - start, status)}
        rolling = []
        for shift in (-320, 320):
            initial_start, initial_end = 4000 + shift, 20000 + shift
            start = max(0, initial_start - 8000) if with_retry else initial_start
            end = min(24000, initial_end + 8000) if with_retry else initial_end
            initial = attempt(initial_start, initial_end, "TEXT_MISMATCH" if with_retry else "ALIGNED")
            retry = attempt(start, end, "ALIGNED") if with_retry else None
            rolling.append({"sourceWav": "source.wav", "sourceStartFrame": start, "sourceEndFrame": end,
                            "probeScope": "CONTROLLED_BOUNDED_CONTEXT", "productionSameTargetRecovery": False,
                            "retryPolicy": "FIXED_EXTRA_CONTEXT_500MS",
                            "initialSourceStartFrame": initial_start, "initialSourceEndFrame": initial_end,
                            "contextExpansionFrames": max(initial_start - start, end - initial_end),
                            "firstRequiredSourceWord": 1, "endRequiredSourceWord": 3, "knownSourceWords": 4,
                            "windowShiftFrames": shift, "initialAttempt": initial, "retryAttempt": retry,
                            "qualificationScope": "CROPPED_KNOWN_SOURCE", "sealedReconciliationId": None,
                            "result": copy.deepcopy((retry or initial)["result"])})
        return {"modelSha256": "model", "vocabularySha256": "vocabulary", "records": [
            {"wav": "source.wav", "wavSha256": "audio", "reference": cls.SOURCE_TEXT, "result": cls.source_result([
                 {"word": "before", "startFrame": 2000, "endFrame": 6000},
                 {"word": "center", "startFrame": 7000, "endFrame": 11000},
                 {"word": "target", "startFrame": 12000, "endFrame": 16000},
                 {"word": "after", "startFrame": 18000, "endFrame": 22000}], 24000)}
        ], "rollingNeighborhoods": rolling, "sealedReconciliations": [], "openPrefixControls": [cls.prefix()],
            "sourceDomainProjection": [{"basis": "PAIRED_ANALYSIS_PCM", "modelEmissionsCompared": False,
            "exactTokenProjection": True, "exactDisplayedWordProjection": True, "missingScalingRejected": True,
            "analysisDomainClippingRejected": True, "doubleScalingRejected": True}]}

    @classmethod
    def prefix(cls, frames=10000, status="ALIGNED", source=SOURCE_TEXT):
        result = cls.result(frames, status=status, required=(source.split()[0],))
        result.update(name="open_prefix_partial_pcm")
        return {"wav": "source.wav", "sourceWavSha256": "audio", "knownSource": source,
                "cropBasis": "COMPLETE_ALIGNMENT_CONTROL_NOT_GROUND_TRUTH", "sourceStartFrame": 0,
                "sourceEndFrame": frames, "finalSource": False, "result": result}

    def test_streaming_prefix_recovery_requires_more_pcm_before_the_last_word(self):
        for status in ("PREFIX_PENDING", "TEXT_MISMATCH"):
            receipt = self.receipt()
            receipt["openPrefixControls"] = [self.prefix(status=status)]
            if status == "TEXT_MISMATCH":
                receipt["openPrefixControls"].append(self.prefix(10320, "TEXT_MISMATCH"))
            receipt["openPrefixControls"].append(self.prefix(14000))
            before = copy.deepcopy(receipt)
            self.validate(receipt)
            self.assertEqual(before, receipt)
            with self.assertRaisesRegex(RuntimeError, "first-window alignment regressed"):
                runner.validate_open_prefixes(receipt, {"source.wav": receipt["records"][0]},
                    {"source.wav": "audio"}, {"source.wav": {"initial_prefix_status": "ALIGNED"}})

    def test_encoder_frame_retry_cannot_skip_or_shift_a_regular_poll(self):
        sequence = [self.prefix(status="PREFIX_PENDING"), self.prefix(14000, "TEXT_MISMATCH"), self.prefix(14320)]
        receipt = self.receipt()
        receipt["openPrefixControls"] = sequence
        self.validate(receipt)
        for records in (
                [self.prefix(status="PREFIX_PENDING"), self.prefix(12000)],
                [self.prefix(status="TEXT_MISMATCH"), self.prefix(14000)],
                [self.prefix(status="TEXT_MISMATCH"), self.prefix(10320, "TEXT_MISMATCH"), self.prefix(16000)],
                sequence[:2] + [self.prefix(14320, "TEXT_MISMATCH")],
                sequence[:2] + [self.prefix(14319)],
                sequence[:2] + [self.prefix(16000)]):
            receipt["openPrefixControls"] = records
            with self.assertRaises(RuntimeError):
                self.validate(receipt)

    def test_streaming_prefix_rejects_missing_and_misattributed_or_unstable_evidence(self):
        for mutate in (
            lambda a: a.clear(),
            lambda a: a.pop(0),
            lambda a: a.pop(),
            lambda a: a[0].update(sourceWavSha256="changed"),
            lambda a: a[0].update(sourceStartFrame=1),
            lambda a: a[1].update(finalSource=True),
            lambda a: a[1].update(knownSource="another source"),
            lambda a: a[1].update(sourceEndFrame=18000),
            lambda a: a[0]["result"].update(status="NATIVE_ERROR"),
            lambda a: a[0]["result"].update(tokenStarts=[1]),
            lambda a: a[1]["result"].update(minimumWordScore=.004),
            lambda a: a[1]["result"]["words"][0].update(word="center"),
            lambda a: a[1]["result"]["tokenEnds"].__setitem__(-1, 13000),
            lambda a: a.insert(0, self.prefix()),
            lambda a: a.append(self.prefix(18000)),
        ):
            receipt = self.receipt()
            attempts = [self.prefix(status="PREFIX_PENDING"), self.prefix(14000)]
            mutate(attempts)
            receipt["openPrefixControls"] = attempts
            with self.subTest(mutate=mutate), self.assertRaises(RuntimeError):
                self.validate(receipt)
        receipt = self.receipt()
        del receipt["openPrefixControls"]
        with self.assertRaisesRegex(RuntimeError, "Missing open prefix"):
            self.validate(receipt)

    def test_streaming_prefix_enforces_right_context_and_cannot_use_full_source(self):
        receipt = self.receipt()
        result = receipt["openPrefixControls"][0]["result"]
        result["tokenEnds"][-1] = result["words"][0]["endFrame"] = 7441
        with self.assertRaisesRegex(RuntimeError, "guarded words"):
            self.validate(receipt)
        receipt["openPrefixControls"] = [self.prefix(status="TEXT_MISMATCH"),
            self.prefix(10320, "TEXT_MISMATCH"), self.prefix(14000, "PREFIX_PENDING"), self.prefix(18000)]
        with self.assertRaisesRegex(RuntimeError, "schedule"):
            self.validate(receipt)
        baseline = json.loads(runner.MANIFEST.with_name("pocket-open-prefix-baseline.json").read_text())
        manifest = json.loads(runner.MANIFEST.read_text())
        self.assertEqual(manifest["models"]["files"][0]["sha256"], baseline["model_sha256"])
        self.assertEqual({r["sha256"] for lang in manifest["dataset"]["languages"] for r in lang["recordings"]},
                         set(baseline["initial_status_by_audio_sha256"]))
        self.assertEqual(9, list(baseline["initial_status_by_audio_sha256"].values()).count("ALIGNED"))

    def test_context_retry_preserves_initial_rejection_and_strict_final_alignment(self):
        receipt = self.receipt(with_retry=True)
        before = copy.deepcopy(receipt)
        self.validate(receipt)
        self.assertEqual(before, receipt)
        for window in receipt["rollingNeighborhoods"]:
            self.assertEqual("TEXT_MISMATCH", window["initialAttempt"]["result"]["status"])
            self.assertEqual(.1, window["initialAttempt"]["result"]["pathGap"])
            self.assertEqual([], window["initialAttempt"]["result"]["words"])
            self.assertEqual("ALIGNED", window["retryAttempt"]["result"]["status"])

    def test_context_probe_cannot_drop_relabel_or_forge_either_attempt(self):
        mutations = [
            lambda window: window.pop("initialAttempt"),
            lambda window: window.pop("retryAttempt"),
            lambda window: window.update(retryAttempt=None),
            lambda window: window.update(initialAttempt=copy.deepcopy(window["retryAttempt"])),
            lambda window: window.update(probeScope="PRODUCTION_RECOVERY"),
            lambda window: window.update(retryPolicy="MODEL_SELECTED_ENDPOINTS"),
            lambda window: window.update(productionSameTargetRecovery=True),
            lambda window: window["initialAttempt"].update(sourceWavSha256="other"),
            lambda window: window["retryAttempt"].update(sourceWavSha256="other"),
            lambda window: window["retryAttempt"].update(knownSourceSha256="other"),
            lambda window: window["retryAttempt"].update(requiredSourceSha256="other"),
            lambda window: window["retryAttempt"].update(firstRequiredSourceWord=True),
            lambda window: window["retryAttempt"].update(endRequiredSourceWord=4),
            lambda window: window["initialAttempt"].update(sourceStartFrame=0),
            lambda window: window["retryAttempt"].update(sourceEndFrame=window["sourceEndFrame"] + 1),
            lambda window: window["initialAttempt"]["result"].pop("pathScore"),
            lambda window: window["initialAttempt"]["result"].update(name="sealed_complete_source"),
            lambda window: window["initialAttempt"]["result"].update(textAgreement=float("nan")),
            lambda window: window["retryAttempt"]["result"].update(minimumWordScore=float("inf")),
            lambda window: window["initialAttempt"]["result"].update(words=[{"word": "candidate"}]),
            lambda window: window["retryAttempt"]["result"]["words"][0].update(word="other"),
            lambda window: window["initialAttempt"]["result"].update(inputFrames=1),
            lambda window: window["retryAttempt"]["result"]["tokenStarts"].__setitem__(0, -1),
            lambda window: window["result"].update(pathGap=.2),
            lambda window: window["result"].update(status="TEXT_MISMATCH"),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                receipt = self.receipt(with_retry=True)
                mutate(receipt["rollingNeighborhoods"][0])
                with self.assertRaises(RuntimeError):
                    self.validate(receipt)

    def test_context_probe_enforces_original_crop_and_fixed_bounded_expansion(self):
        mutations = [
            lambda window: window.update(initialSourceStartFrame=window["initialSourceStartFrame"] - 1),
            lambda window: window.update(initialSourceEndFrame=window["initialSourceEndFrame"] + 1),
            lambda window: window.update(sourceStartFrame=window["initialSourceStartFrame"] + 1),
            lambda window: window.update(sourceEndFrame=24001),
            lambda window: window.update(sourceStartFrame=0, contextExpansionFrames=window["initialSourceStartFrame"]),
            lambda window: window.update(contextExpansionFrames=2001),
            lambda window: window.update(contextExpansionFrames=True),
            lambda window: window.update(contextExpansionFrames=8001),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                receipt = self.receipt(with_retry=True)
                mutate(receipt["rollingNeighborhoods"][0])
                with self.assertRaises(RuntimeError):
                    self.validate(receipt)
        receipt = self.receipt(with_retry=True)
        window = receipt["rollingNeighborhoods"][0]
        start, end = 2000, 22000
        result = self.result(end - start)
        window.update(sourceStartFrame=start, sourceEndFrame=end,
                      contextExpansionFrames=max(window["initialSourceStartFrame"] - start,
                                                 end - window["initialSourceEndFrame"]), result=result)
        window["retryAttempt"].update(sourceStartFrame=start, sourceEndFrame=end, result=copy.deepcopy(result))
        with self.assertRaisesRegex(RuntimeError, "fixed extra-context policy"):
            self.validate(receipt)

    def test_successful_initial_attempt_cannot_invent_a_retry(self):
        receipt = self.receipt()
        window = receipt["rollingNeighborhoods"][0]
        window["retryAttempt"] = copy.deepcopy(window["initialAttempt"])
        with self.assertRaises(RuntimeError):
            self.validate(receipt)

    def test_self_consistent_retry_cannot_add_more_than_half_a_second_at_an_edge(self):
        receipt = self.receipt(with_retry=True)
        receipt["records"][0]["result"].update(inputFrames=40000, analysisFrames=40000, emissionFrames=124)
        window = receipt["rollingNeighborhoods"][0]
        end = window["initialSourceEndFrame"] + 8001
        window.update(sourceEndFrame=end, contextExpansionFrames=8001)
        result = self.result(end - window["sourceStartFrame"])
        window["retryAttempt"].update(sourceEndFrame=end, result=copy.deepcopy(result))
        window["result"] = result
        with self.assertRaisesRegex(RuntimeError, "extra context budget"):
            self.validate(receipt, frames=40000)

    def test_both_shifts_of_one_group_cannot_hide_an_omitted_second_target_group(self):
        receipt = self.receipt()
        names = ["before", "center", "target", "after", "four", "five", "six"]
        whole = [{"word": word, "startFrame": 2000 + index * 4000, "endFrame": 4000 + index * 4000}
                 for index, word in enumerate(names)]
        receipt["records"][0].update(reference=" ".join(names), result=self.source_result(whole, 40000))
        windows = []
        for first, last in [(1, 5), (4, 6)]:
            for shift in (-320, 320):
                start = 3000 + (first - 1) * 4000 + shift
                end = 3000 + last * 4000 + shift
                result = self.result(end - start, required=names[first:last])
                attempt = {"sourceWavSha256": "audio",
                           "knownSourceSha256": hashlib.sha256(" ".join(names[first - 1:last + 1]).encode()).hexdigest(),
                           "requiredSourceSha256": hashlib.sha256(" ".join(names[first:last]).encode()).hexdigest(),
                           "firstRequiredSourceWord": first, "endRequiredSourceWord": last,
                           "sourceStartFrame": start, "sourceEndFrame": end, "result": copy.deepcopy(result)}
                window = copy.deepcopy(receipt["rollingNeighborhoods"][0])
                window.update(sourceStartFrame=start, sourceEndFrame=end, initialSourceStartFrame=start,
                              initialSourceEndFrame=end, firstRequiredSourceWord=first, endRequiredSourceWord=last,
                              knownSourceWords=last - first + 2, windowShiftFrames=shift,
                              initialAttempt=attempt, result=result)
                windows.append(window)
        receipt["rollingNeighborhoods"] = windows
        receipt["openPrefixControls"] = [self.prefix(8000, source=" ".join(names))]
        self.validate(receipt, source_text=" ".join(names), frames=40000)
        receipt["rollingNeighborhoods"] = windows[:2]
        with self.assertRaisesRegex(RuntimeError, "planned known-source context cases"):
            self.validate(receipt, source_text=" ".join(names), frames=40000)

    @classmethod
    def sealed_receipt(cls):
        receipt = cls.receipt(with_retry=True)
        words = cls.SOURCE_TEXT.split()
        for window in receipt["rollingNeighborhoods"]:
            rejected = cls.result(window["sourceEndFrame"] - window["sourceStartFrame"], "TEXT_MISMATCH")
            rejected.update(pathGap=.7, minimumWordScore=.001)
            window["retryAttempt"]["result"] = copy.deepcopy(rejected)
            window.update(result=rejected, qualificationScope="SEALED_COMPLETE_SOURCE_RECONCILIATION",
                          sealedReconciliationId="sealed:source.wav")
        aligned = copy.deepcopy(receipt["records"][0]["result"])
        aligned["name"] = "sealed_complete_source"
        changed = list(words)
        changed[1] = "banana"
        wrong = cls.result(24000, "TEXT_MISMATCH", changed)
        wrong.update(name="sealed_mandatory_word_substitution", minimumWordScore=.001)
        receipt["sealedReconciliations"] = [{
            "id": "sealed:source.wav", "scope": "SEALED_COMPLETE_SOURCE_RECONCILIATION",
            "sourceWav": "source.wav", "sourceWavSha256": "audio",
            "sourceTextSha256": hashlib.sha256(cls.SOURCE_TEXT.encode()).hexdigest(),
            "sealed": True, "completeSourceRetained": True, "sourceTruncated": False,
            "executedAfterCropRejection": True, "executionCount": 1,
            "alignmentMode": "ALL_SOURCE_WORDS_MANDATORY", "leadingContextFrames": 0, "trailingContextFrames": 0,
            "sourceStartFrame": 0, "sourceEndFrame": 24000, "sourceWords": len(words),
            "sourceUtf16Characters": len(cls.SOURCE_TEXT), "sourceTokens": len(cls.SOURCE_TEXT),
            "firstRequiredSourceWord": 0, "endRequiredSourceWord": len(words), "result": aligned,
            "wrongMandatoryWordControl": {"sourceWordIndex": 1, "replacementWord": "banana",
                "changedSourceTextSha256": hashlib.sha256(" ".join(changed).encode()).hexdigest(), "result": wrong}}]
        return receipt

    def test_separate_once_only_sealed_alignment_covers_failed_crops_without_relabelling_them(self):
        receipt = self.sealed_receipt()
        before = copy.deepcopy(receipt)
        self.validate(receipt)
        self.assertEqual(before, receipt)
        self.assertEqual(1, len(receipt["sealedReconciliations"]))
        for window in receipt["rollingNeighborhoods"]:
            self.assertEqual("TEXT_MISMATCH", window["initialAttempt"]["result"]["status"])
            self.assertEqual("TEXT_MISMATCH", window["retryAttempt"]["result"]["status"])
            self.assertEqual("TEXT_MISMATCH", window["result"]["status"])
            self.assertEqual([], window["result"]["words"])
            self.assertEqual("sealed:source.wav", window["sealedReconciliationId"])
        sealed = receipt["sealedReconciliations"][0]
        self.assertEqual(self.SOURCE_TEXT.split(), [word["word"] for word in sealed["result"]["words"]])
        self.assertEqual("TEXT_MISMATCH", sealed["wrongMandatoryWordControl"]["result"]["status"])

    def test_sealed_reconciliation_cannot_hide_failed_missing_repeated_or_unreferenced_execution(self):
        mutations = [
            lambda receipt: receipt.pop("sealedReconciliations"),
            lambda receipt: receipt["sealedReconciliations"].clear(),
            lambda receipt: receipt["sealedReconciliations"].append(copy.deepcopy(receipt["sealedReconciliations"][0])),
            lambda receipt: receipt["rollingNeighborhoods"][0].update(sealedReconciliationId="other"),
            lambda receipt: receipt["rollingNeighborhoods"][0].pop("sealedReconciliationId"),
            lambda receipt: receipt["rollingNeighborhoods"][0].update(qualificationScope="CROPPED_KNOWN_SOURCE"),
            lambda receipt: receipt["rollingNeighborhoods"][0].update(result=copy.deepcopy(receipt["sealedReconciliations"][0]["result"])),
            lambda receipt: receipt.update(rollingNeighborhoods=self.receipt()["rollingNeighborhoods"]),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                receipt = self.sealed_receipt()
                mutate(receipt)
                with self.assertRaises(RuntimeError):
                    self.validate(receipt)

    def test_sealed_alignment_requires_complete_owned_source_limits_identity_and_all_mandatory_words(self):
        mutations = [
            lambda sealed: sealed.update(id="other"),
            lambda sealed: sealed.update(scope="CROPPED_KNOWN_SOURCE"),
            lambda sealed: sealed.update(sourceWav="foreign.wav"),
            lambda sealed: sealed.update(sourceWavSha256="other"),
            lambda sealed: sealed.update(sourceTextSha256="other"),
            lambda sealed: sealed.update(sealed=False),
            lambda sealed: sealed.update(completeSourceRetained=False),
            lambda sealed: sealed.update(sourceTruncated=True),
            lambda sealed: sealed.update(executedAfterCropRejection=False),
            lambda sealed: sealed.update(executionCount=2),
            lambda sealed: sealed.update(executionCount=True),
            lambda sealed: sealed.update(alignmentMode="OPTIONAL_EDGE_SOURCE"),
            lambda sealed: sealed.update(leadingContextFrames=1),
            lambda sealed: sealed.update(trailingContextFrames=1),
            lambda sealed: sealed.update(sourceStartFrame=1),
            lambda sealed: sealed.update(sourceEndFrame=23999),
            lambda sealed: sealed.update(sourceWords=9),
            lambda sealed: sealed.update(sourceUtf16Characters=129),
            lambda sealed: sealed.update(sourceTokens=513),
            lambda sealed: sealed.update(firstRequiredSourceWord=1),
            lambda sealed: sealed.update(endRequiredSourceWord=3),
            lambda sealed: sealed["result"].update(name="provided_reference"),
            lambda sealed: sealed["result"].update(status="TEXT_MISMATCH"),
            lambda sealed: sealed["result"].update(minimumWordScore=.001),
            lambda sealed: sealed["result"].update(textAgreement=.54),
            lambda sealed: sealed["result"].update(pathGap=.51),
            lambda sealed: sealed["result"]["words"][0].update(startFrame=2001),
            lambda sealed: sealed["result"]["tokenStarts"].pop(),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                receipt = self.sealed_receipt()
                mutate(receipt["sealedReconciliations"][0])
                with self.assertRaises(RuntimeError):
                    self.validate(receipt)

    def test_externally_pinned_transcript_and_pcm_domain_reject_self_consistent_observed_forgeries(self):
        receipt = self.receipt()
        forged = self.SOURCE_TEXT.replace("before", "forged")
        receipt["records"][0]["reference"] = forged
        receipt["records"][0]["result"]["words"][0]["word"] = "forged"
        for window in receipt["rollingNeighborhoods"]:
            window["initialAttempt"]["knownSourceSha256"] = hashlib.sha256(forged.encode()).hexdigest()
        with self.assertRaisesRegex(RuntimeError, "externally pinned source transcript"):
            self.validate(receipt)
        receipt["records"][0]["reference"] = self.SOURCE_TEXT
        with self.assertRaisesRegex(RuntimeError, "changed or omitted target evidence"):
            self.validate(receipt)
        receipt = self.sealed_receipt()
        receipt["records"][0]["result"].update(inputFrames=25000, analysisFrames=25000, emissionFrames=77)
        sealed = receipt["sealedReconciliations"][0]
        sealed["sourceEndFrame"] = 25000
        for result in (sealed["result"], sealed["wrongMandatoryWordControl"]["result"]):
            result.update(inputFrames=25000, analysisFrames=25000, emissionFrames=77)
        with self.assertRaisesRegex(RuntimeError, "observed domain"):
            self.validate(receipt)

    def test_sealed_policy_rejects_actual_overlong_word_character_utf16_and_pcm_sources(self):
        cases = [(["word"] * 9, 40000), (["a" * 130, "b", "c", "d"], 40000),
                 (["\U0001f600" * 65, "b", "c", "d"], 40000), (self.SOURCE_TEXT.split(), 128001)]
        for names, frames in cases:
            with self.subTest(words=len(names), characters=len(" ".join(names)), frames=frames):
                receipt = self.sealed_receipt()
                text = " ".join(names)
                words = [{"word": word, "startFrame": 1000 + index * 4000, "endFrame": 4000 + index * 4000}
                         for index, word in enumerate(names)]
                receipt["records"][0].update(reference=text, result=self.source_result(words, frames))
                with self.assertRaisesRegex(RuntimeError, "admission limits|bounded PCM domain"):
                    self.validate(receipt, source_text=text, frames=frames)
        receipt = self.sealed_receipt()
        padded = " " * 140 + self.SOURCE_TEXT
        receipt["records"][0]["reference"] = padded
        with self.assertRaisesRegex(RuntimeError, "admission limits"):
            self.validate(receipt, source_text=padded)

    def test_sealed_mandatory_word_control_cannot_be_missing_rebound_or_accepted(self):
        mutations = [
            lambda sealed: sealed.pop("wrongMandatoryWordControl"),
            lambda sealed: sealed["wrongMandatoryWordControl"].update(sourceWordIndex=True),
            lambda sealed: sealed["wrongMandatoryWordControl"].update(sourceWordIndex=4),
            lambda sealed: sealed["wrongMandatoryWordControl"].update(replacementWord="center"),
            lambda sealed: sealed["wrongMandatoryWordControl"].update(changedSourceTextSha256=sealed["sourceTextSha256"]),
            lambda sealed: sealed["wrongMandatoryWordControl"]["result"].update(name="provided_reference"),
            lambda sealed: sealed["wrongMandatoryWordControl"]["result"].update(status="ALIGNED"),
            lambda sealed: sealed["wrongMandatoryWordControl"]["result"].update(words=[{"word": "candidate"}]),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                receipt = self.sealed_receipt()
                mutate(receipt["sealedReconciliations"][0])
                with self.assertRaises(RuntimeError):
                    self.validate(receipt)

    def test_only_acoustic_rejections_can_reference_an_aligned_sealed_source(self):
        for status in ("TEXT_MISMATCH", "NO_PATH", "BOUNDARY_TRUNCATED"):
            with self.subTest(allowed=status):
                receipt = self.sealed_receipt()
                window = receipt["rollingNeighborhoods"][0]
                window["retryAttempt"]["result"]["status"] = status
                window["result"]["status"] = status
                self.validate(receipt)
        for status in ("INVALID_TARGET", "INVALID_AUDIO", "SILENCE", "AUDIO_LIMIT",
                       "CAPTION_ALIGNMENT_NATIVE_FAILURE", "ABI_ERROR", "UNKNOWN"):
            with self.subTest(forbidden=status):
                receipt = self.sealed_receipt()
                window = receipt["rollingNeighborhoods"][0]
                window["retryAttempt"]["result"]["status"] = status
                window["result"]["status"] = status
                with self.assertRaisesRegex(RuntimeError, "Non-acoustic crop rejection"):
                    self.validate(receipt)
        receipt = self.receipt(with_retry=True)
        receipt["rollingNeighborhoods"][0]["initialAttempt"]["result"]["status"] = "SILENCE"
        with self.assertRaisesRegex(RuntimeError, "Non-acoustic crop rejection"):
            self.validate(receipt)

    def test_trusted_publisher_origin_preserves_original_cropped_positives_without_fallback(self):
        self.validate(self.receipt(), origin="publisher")
        with self.assertRaisesRegex(RuntimeError, "original cropped positives"):
            self.validate(self.receipt(with_retry=True), origin="publisher")
        receipt = self.sealed_receipt()
        receipt["records"][0]["origin"] = "pocket_generated"
        with self.assertRaisesRegex(RuntimeError, "Publisher-reference .*cropped positives"):
            self.validate(receipt, origin="publisher")
        self.validate(receipt, origin="pocket_generated")
        with self.assertRaisesRegex(RuntimeError, "trusted fixture origin"):
            self.validate(receipt, origin="unknown")
        with self.assertRaisesRegex(RuntimeError, "trusted fixture origin"):
            runner.validate_acoustic_receipt(receipt, {"source.wav": "audio"}, "model", "vocabulary",
                                             {"source.wav": {"text": self.SOURCE_TEXT,
                                                             "sample_frames": 24000, "sample_rate": 16000}})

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
                self.validate(receipt)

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
                self.validate(receipt)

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
                self.validate(receipt)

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

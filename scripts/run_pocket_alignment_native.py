#!/usr/bin/env python3
"""Exercise the production CTC JNI library against pinned, independently transcribed audio."""

import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import unicodedata

from prepare_pocket_alignment_inputs import MANIFEST, ROOT, digest, verified

ACOUSTIC_REJECTIONS = frozenset(("TEXT_MISMATCH", "NO_PATH", "BOUNDARY_TRUNCATED"))


def generated_fixtures(directory):
    # Importing the capture contract performs no SDK work or network access.
    import capture_pocket_alignment_fixtures as capture

    manifest = directory / "manifest.json"
    if not manifest.is_file() or manifest.is_symlink() or manifest.stat().st_size > 128 * 1024:
        raise ValueError("Missing or oversized Pocket audio capture manifest")
    return capture.validate_manifest(directory, json.loads(manifest.read_text()))


def normalized_source_words(text):
    """Mirror fixture target normalization while keeping the external transcript authoritative."""
    if not isinstance(text, str) or not text:
        raise RuntimeError("Missing externally pinned source text")
    normalized = unicodedata.normalize("NFC", text.lower()).replace("\u2019", "'")
    normalized = normalized.strip("".join(chr(value) for value in range(33)))
    words = re.split(r"\s+", normalized, flags=re.ASCII)
    if not words or any(not word for word in words):
        raise RuntimeError("Empty externally pinned source text")
    return words


def validate_native_result(result, required, frames, rate):
    """Validate both rejected observations and complete accepted mandatory-token ownership."""
    if type(frames) is not int or type(rate) is not int or rate not in (16000, 24000) or not 0 < frames <= rate * 8:
        raise RuntimeError("Native result lost its bounded PCM domain")
    integers = ("inputRate", "inputFrames", "analysisFrames", "emissionFrames", "inferenceMicros", "alignmentMicros")
    scores = ("pathScore", "pathGap", "textAgreement", "minimumWordScore")
    analysis = (frames * 16000 + rate - 1) // rate
    if (any(type(result.get(key)) is not int or result[key] < 0 for key in integers) or
            result["inputRate"] != rate or result["inputFrames"] != frames or
            result["analysisFrames"] != analysis or result["emissionFrames"] != (analysis - 400) // 320 + 1 or
            any(type(result.get(key)) not in (int, float) or not math.isfinite(result[key]) for key in scores) or
            result["pathGap"] < 0 or not 0 <= result["textAgreement"] <= 1 or
            not 0 <= result["minimumWordScore"] <= 1 or
            not isinstance(result.get("status"), str) or not result["status"]):
        raise RuntimeError("Native context attempt omitted or changed its observed domain or scores")
    arrays = [result[key] for key in ("tokenStarts", "tokenEnds", "tokenScores", "words")]
    if any(not isinstance(value, list) for value in arrays):
        raise RuntimeError("Native context attempt omitted its accepted or rejected span evidence")
    starts, ends, token_scores, words = arrays
    if result["status"] != "ALIGNED":
        if any(arrays):
            raise RuntimeError("Rejected native context attempt exposed candidate intervals")
        return result
    if result["textAgreement"] < .55 or result["pathGap"] > .50 or result["minimumWordScore"] < .005:
        raise RuntimeError("Aligned native result contradicts its acoustic admission scores")
    count = len(" ".join(required))
    if (any(len(value) != count for value in (starts, ends, token_scores)) or
            [word["word"] for word in words] != required):
        raise RuntimeError("Aligned native context attempt changed or omitted target evidence")
    previous = 0
    for begin, finish, score in zip(starts, ends, token_scores):
        if (type(begin) is not int or type(finish) is not int or begin < previous or
                finish <= begin or finish > frames or type(score) not in (int, float) or
                not math.isfinite(score) or not 0 <= score <= 1):
            raise RuntimeError("Native context attempt has invalid accepted intervals")
        previous = finish
    previous, token = 0, 0
    for word in words:
        begin, finish = word["startFrame"], word["endFrame"]
        if (type(begin) is not int or type(finish) is not int or begin < previous or
                finish <= begin or finish > frames or begin != starts[token] or
                finish != ends[token + len(word["word"]) - 1]):
            raise RuntimeError("Native context attempt has invalid target word intervals")
        previous = finish
        token += len(word["word"]) + 1
    return result


def validate_context_attempt(attempt, audio_sha256, source_words, first, last, start, end, rate):
    """Keep each observed native result bound to the same immutable source and target."""
    known = " ".join(source_words[first - 1:last + 1])
    required = source_words[first:last]
    expected = {
        "sourceWavSha256": audio_sha256,
        "knownSourceSha256": hashlib.sha256(known.encode()).hexdigest(),
        "requiredSourceSha256": hashlib.sha256(" ".join(required).encode()).hexdigest(),
        "firstRequiredSourceWord": first, "endRequiredSourceWord": last,
        "sourceStartFrame": start, "sourceEndFrame": end,
    }
    if (not isinstance(attempt, dict) or any(attempt.get(key) != value for key, value in expected.items()) or
            any(type(attempt.get(key)) is not int for key in
                ("firstRequiredSourceWord", "endRequiredSourceWord", "sourceStartFrame", "sourceEndFrame"))):
        raise RuntimeError("Native context attempt changed its source, target or PCM ownership")
    if attempt["result"].get("name") != "rolling_known_source":
        raise RuntimeError("Native crop outcome was relabelled as a different alignment scope")
    if attempt["result"].get("status") not in ACOUSTIC_REJECTIONS | {"ALIGNED"}:
        raise RuntimeError("Non-acoustic crop rejection cannot qualify through context or sealed reconciliation")
    return validate_native_result(attempt["result"], required, end - start, rate)


def validate_context_probe(window, observation, audio_sha256):
    """A fixed extra-context stress probe is separate from sealed-source reconciliation."""
    source = observation["result"]
    source_frames, rate = source["inputFrames"], source["inputRate"]
    first, last = window["firstRequiredSourceWord"], window["endRequiredSourceWord"]
    shift = window["windowShiftFrames"]
    words = source["words"]
    if (window.get("probeScope") != "CONTROLLED_BOUNDED_CONTEXT" or
            window.get("retryPolicy") != "FIXED_EXTRA_CONTEXT_500MS" or
            window.get("productionSameTargetRecovery") is not False or
            type(source_frames) is not int or source_frames <= 0 or type(rate) is not int or
            rate not in (16000, 24000) or last >= len(words)):
        raise RuntimeError("Native context probe lost its source bounds or qualification scope")
    for word in words:
        begin, end = word["startFrame"], word["endFrame"]
        if (type(begin) is not int or type(end) is not int or not 0 <= begin < end <= source_frames or
                not isinstance(word["word"], str) or not word["word"]):
            raise RuntimeError("Native context probe has invalid full-source word ownership")
    before, after = words[first - 1], words[last]
    initial_start = max(0, min((before["startFrame"] + before["endFrame"]) // 2 + shift,
                               words[first]["startFrame"] - rate // 100))
    initial_end = min(source_frames, max((after["startFrame"] + after["endFrame"]) // 2 + shift,
                                        words[last - 1]["endFrame"] + rate // 100))
    if (type(window.get("initialSourceStartFrame")) is not int or
            type(window.get("initialSourceEndFrame")) is not int or
            window["initialSourceStartFrame"] != initial_start or window["initialSourceEndFrame"] != initial_end or
            not 0 <= initial_start < initial_end <= source_frames or initial_end - initial_start > rate * 8):
        raise RuntimeError("Native context probe changed or omitted its original crop")
    source_words = [word["word"] for word in words]
    initial = validate_context_attempt(window["initialAttempt"], audio_sha256, source_words,
                                       first, last, initial_start, initial_end, rate)
    start, end = window["sourceStartFrame"], window["sourceEndFrame"]
    if "retryAttempt" not in window:
        raise RuntimeError("Native context probe omitted its retry disposition")
    retry = window["retryAttempt"]
    expansion = max(initial_start - start, end - initial_end)
    if (type(window.get("contextExpansionFrames")) is not int or window["contextExpansionFrames"] != expansion or
            not 0 <= start <= initial_start < initial_end <= end <= source_frames or
            initial_start - start > rate // 2 or end - initial_end > rate // 2):
        raise RuntimeError("Native context probe exceeded or misreported its extra context budget")
    if retry is None:
        if expansion != 0 or initial["status"] != "ALIGNED" or window["result"] != initial:
            raise RuntimeError("Native context probe discarded its original outcome without an observed retry")
    else:
        expected_start = max(0, min(initial_start, initial_start - rate // 2))
        expected_end = min(source_frames, max(initial_end, initial_end + rate // 2))
        if (initial["status"] == "ALIGNED" or expansion <= 0 or start != expected_start or end != expected_end):
            raise RuntimeError("Native context retry changed its fixed extra-context policy")
        final = validate_context_attempt(retry, audio_sha256, source_words, first, last, start, end, rate)
        if window["result"] != final:
            raise RuntimeError("Native context probe final result does not match its retained retry")


def validate_sealed_reconciliations(acoustic, observations, expected_audio, expected_sources):
    """A separate once-only execution qualifies the complete sealed source, never a relabelled crop."""
    entries = acoustic.get("sealedReconciliations")
    if not isinstance(entries, list):
        raise RuntimeError("Native output omitted its sealed-source reconciliation disposition")
    reconciliations, sources = {}, set()
    for entry in entries:
        source = entry["sourceWav"]
        if source not in observations or source in sources:
            raise RuntimeError("Sealed source reconciliation is unbound or repeated")
        if expected_sources[source]["origin"] != "pocket_generated":
            raise RuntimeError("Publisher-reference cropped positives cannot use sealed reconciliation")
        observation = observations[source]["result"]
        source_text = expected_sources[source]["text"]
        words = normalized_source_words(source_text)
        text = " ".join(words)
        utf16 = len(source_text.encode("utf-16-le")) // 2
        frames, rate = observation["inputFrames"], observation["inputRate"]
        if len(words) > 8 or utf16 > 128 or len(text) > 512 or frames > rate * 8:
            raise RuntimeError("Sealed source is outside the complete-phrase admission limits")
        expected = {
            "id": "sealed:" + source, "scope": "SEALED_COMPLETE_SOURCE_RECONCILIATION",
            "sourceWavSha256": expected_audio[source],
            "sourceTextSha256": hashlib.sha256(text.encode()).hexdigest(),
            "sealed": True, "completeSourceRetained": True, "sourceTruncated": False,
            "executedAfterCropRejection": True, "executionCount": 1,
            "alignmentMode": "ALL_SOURCE_WORDS_MANDATORY",
            "leadingContextFrames": 0, "trailingContextFrames": 0,
            "sourceStartFrame": 0, "sourceEndFrame": frames,
            "sourceWords": len(words), "sourceUtf16Characters": utf16, "sourceTokens": len(text),
            "firstRequiredSourceWord": 0, "endRequiredSourceWord": len(words),
        }
        if any(type(entry.get(key)) is not type(value) or entry[key] != value for key, value in expected.items()):
            raise RuntimeError("Sealed reconciliation changed its complete source, mandatory target or execution contract")
        result = validate_native_result(entry["result"], words, frames, rate)
        if result["status"] != "ALIGNED" or result["name"] != "sealed_complete_source":
            raise RuntimeError("Sealed reconciliation did not execute a complete aligned mandatory source")
        control = entry["wrongMandatoryWordControl"]
        changed_index = control["sourceWordIndex"]
        if type(changed_index) is not int or not 0 <= changed_index < len(words):
            raise RuntimeError("Sealed reconciliation omitted its mandatory-word negative control")
        changed = list(words)
        changed[changed_index] = "coconut" if words[changed_index] == "banana" else "banana"
        if (control["replacementWord"] != changed[changed_index] or
                control["changedSourceTextSha256"] != hashlib.sha256(" ".join(changed).encode()).hexdigest()):
            raise RuntimeError("Sealed reconciliation changed its mandatory-word negative-control source")
        wrong = validate_native_result(control["result"], changed, frames, rate)
        if wrong["status"] != "TEXT_MISMATCH" or wrong["name"] != "sealed_mandatory_word_substitution":
            raise RuntimeError("Sealed reconciliation accepted or omitted its wrong mandatory-word control")
        sources.add(source)
        reconciliations[entry["id"]] = entry
    return reconciliations


def validate_open_prefixes(acoustic, sources, expected_audio, expected_sources):
    """Require the actual non-final sequence, including every withheld attempt."""
    controls = acoustic.get("openPrefixControls")
    if not isinstance(controls, list):
        raise RuntimeError("Missing open prefix observations")
    grouped = {}
    for attempt in controls:
        name = attempt["wav"]
        if name not in sources:
            raise RuntimeError("Unknown open prefix source")
        grouped.setdefault(name, []).append(attempt)
    recovered = initial = 0
    for name, source in sources.items():
        complete = source["result"]
        rate = complete["inputRate"]
        words = complete["words"][:8]
        step = rate // 4
        first = words[0]["endFrame"] + step
        limit = min(complete["inputFrames"] - 1, 6 * rate, words[-1]["startFrame"] - 1)
        attempts = grouped.get(name, [])
        if len(words) < 2 or first > limit:
            if attempts or expected_sources[name].get("initial_prefix_status"):
                raise RuntimeError("Open prefix has no valid partial window")
            continue
        if not attempts:
            raise RuntimeError("Missing eligible open prefix source")
        known = [item["word"] for item in words]
        regular = frames = first
        for index, attempt in enumerate(attempts):
            result = attempt["result"]
            if (attempt.get("sourceWavSha256") != expected_audio[name] or
                    attempt.get("knownSource") != " ".join(known) or
                    attempt.get("cropBasis") != "COMPLETE_ALIGNMENT_CONTROL_NOT_GROUND_TRUTH" or
                    type(attempt.get("sourceStartFrame")) is not int or attempt["sourceStartFrame"] != 0 or
                    type(attempt.get("sourceEndFrame")) is not int or attempt["sourceEndFrame"] != frames or
                    frames > limit or attempt.get("finalSource") is not False or
                    result.get("name") != "open_prefix_partial_pcm"):
                raise RuntimeError("Open prefix changed the source, schedule or real audio bounds")
            count = len(result["words"])
            validate_native_result(result, known[:count], frames, rate)
            if result["status"] == "ALIGNED":
                if (index != len(attempts) - 1 or not 0 < count < len(known) or
                        result["tokenEnds"][-1] > frames - rate * 160 // 1000):
                    raise RuntimeError("Open prefix lacks complete guarded words or continued after success")
                if index:
                    recovered += 1
                else:
                    initial += 1
            elif (result["status"] not in {"PREFIX_PENDING", "TEXT_MISMATCH"} or index == len(attempts) - 1):
                raise RuntimeError("Unresolved or non-acoustic open prefix failure")
            # Match the capture's single 20 ms encoder-frame retry, without
            # moving its regular quarter-second observations.
            retry = regular + rate // 50
            if frames == regular and result["status"] == "TEXT_MISMATCH" and retry <= 2 * rate:
                frames = retry
            else:
                regular += step
                frames = regular
        if expected_sources[name].get("initial_prefix_status") == "ALIGNED" and len(attempts) != 1:
            raise RuntimeError("Publisher first-window alignment regressed")
    return {"first_window_aligned": initial, "aligned_after_more_pcm": recovered, "observations": len(controls)}


def validate_acoustic_receipt(acoustic, expected_audio, model_sha256, vocabulary_sha256, expected_sources):
    try:
        return _validate_acoustic_receipt(acoustic, expected_audio, model_sha256, vocabulary_sha256, expected_sources)
    except (KeyError, TypeError, AttributeError, IndexError, ValueError) as failure:
        raise RuntimeError("Native output has malformed source-bound acoustic evidence") from failure


def _validate_acoustic_receipt(acoustic, expected_audio, model_sha256, vocabulary_sha256, expected_sources):
    observations = acoustic.get("records", [])
    if (not isinstance(expected_sources, dict) or set(expected_sources) != set(expected_audio) or
            len(observations) != len(expected_audio) or
            {record["wav"]: record["wavSha256"] for record in observations} != expected_audio or
            any(record["result"]["status"] != "ALIGNED" for record in observations) or
            acoustic.get("modelSha256") != model_sha256 or
            acoustic.get("vocabularySha256") != vocabulary_sha256):
        raise RuntimeError("Native output did not retain every verified input identity and alignment")
    rolling = acoustic.get("rollingNeighborhoods", [])
    source_records = {record["wav"]: record for record in observations}
    for name, observation in source_records.items():
        pinned = expected_sources[name]
        if pinned.get("origin") not in ("publisher", "pocket_generated"):
            raise RuntimeError("Native qualification has no trusted fixture origin")
        words = normalized_source_words(pinned["text"])
        if observation.get("reference") != pinned["text"]:
            raise RuntimeError("Native output changed the externally pinned source transcript")
        result = observation["result"]
        if result.get("name") != "provided_reference":
            raise RuntimeError("Native output relabelled its independent full-source observation")
        validate_native_result(result, words, pinned["sample_frames"], pinned["sample_rate"])
    reconciliations = validate_sealed_reconciliations(acoustic, source_records, expected_audio, expected_sources)
    used_reconciliations = set()
    shifts_by_source = {name: set() for name in expected_audio}
    identities = set()
    if not isinstance(rolling, list) or not rolling:
        raise RuntimeError("Native output omitted known-source rolling-window qualification")
    for window in rolling:
        try:
            source = window["sourceWav"]
            start, end = window["sourceStartFrame"], window["sourceEndFrame"]
            first, last = window["firstRequiredSourceWord"], window["endRequiredSourceWord"]
            words, shift = window["knownSourceWords"], window["windowShiftFrames"]
            result = window["result"]
            rate = result["inputRate"]
            integers = (start, end, first, last, words, shift, rate, result["inputFrames"])
            identity = (source, first, last, shift)
            if (source not in expected_audio or any(type(value) is not int for value in integers) or
                    start < 0 or end <= start or first < 1 or last - first < 2 or
                    words != last - first + 2 or words > 8 or rate not in (16000, 24000) or
                    abs(shift) != rate // 50 or result["inputFrames"] != end - start or
                    result["inputFrames"] > rate * 8 or
                    identity in identities):
                raise RuntimeError("Native output has invalid or duplicated known-source rolling evidence")
            identities.add(identity)
            shifts_by_source[source].add(-1 if shift < 0 else 1)
            validate_context_probe(window, source_records[source], expected_audio[source])
            if (expected_sources[source]["origin"] == "publisher" and
                    (window["initialAttempt"]["result"]["status"] != "ALIGNED" or result["status"] != "ALIGNED")):
                raise RuntimeError("Publisher-reference original cropped positives must remain aligned")
            if result["status"] == "ALIGNED":
                if (window.get("qualificationScope") != "CROPPED_KNOWN_SOURCE" or
                        "sealedReconciliationId" not in window or window["sealedReconciliationId"] is not None):
                    raise RuntimeError("Aligned crop was relabelled as sealed reconciliation")
            else:
                sealed_id = window.get("sealedReconciliationId")
                sealed = reconciliations.get(sealed_id)
                if (window.get("qualificationScope") != "SEALED_COMPLETE_SOURCE_RECONCILIATION" or
                        sealed is None or sealed["sourceWav"] != source):
                    raise RuntimeError("Rejected crop has no complete aligned source reconciliation")
                required = normalized_source_words(expected_sources[source]["text"])[first:last]
                covered = sealed["result"]["words"][first:last]
                if [word["word"] for word in covered] != required or len(covered) != last - first:
                    raise RuntimeError("Sealed reconciliation omitted the original mandatory source target")
                used_reconciliations.add(sealed_id)
        except (KeyError, TypeError, AttributeError, IndexError, ValueError) as failure:
            raise RuntimeError("Native output has malformed known-source rolling evidence") from failure
    if any(shifts != {-1, 1} for shifts in shifts_by_source.values()):
        raise RuntimeError("Native output did not qualify both edge perturbations for every source")
    planned = set()
    for name, observation in source_records.items():
        rate, words = observation["result"]["inputRate"], observation["result"]["words"]
        for group in range(2):
            first = 1 + group * 3
            last = min(len(words) - 1, first + 4)
            if last - first >= 2:
                planned.update((name, first, last, shift) for shift in (-rate // 50, rate // 50))
    if identities != planned:
        raise RuntimeError("Native output omitted or added planned known-source context cases")
    if used_reconciliations != set(reconciliations):
        raise RuntimeError("Sealed reconciliation has no rejected source case or was not actually referenced")
    projection = acoustic.get("sourceDomainProjection", [])
    if len(projection) != 1 or projection[0].get("basis") != "PAIRED_ANALYSIS_PCM" or projection[0].get("modelEmissionsCompared") is not False:
        raise RuntimeError("Native output did not retain the paired analysis PCM projection evidence")
    checks = ("exactTokenProjection", "exactDisplayedWordProjection", "missingScalingRejected",
              "analysisDomainClippingRejected", "doubleScalingRejected")
    if any(projection[0].get(key) is not True for key in checks):
        raise RuntimeError("Native output did not prove exact original-domain projection and negative controls")
    return validate_open_prefixes(acoustic, source_records, expected_audio, expected_sources)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inputs", type=Path, required=True)
    parser.add_argument("--native-library-dir", type=Path, required=True)
    parser.add_argument("--ort", type=Path, required=True)
    parser.add_argument("--jdk", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--generated-audio", type=Path, help="Also align the actual pinned Pocket SDK's fixed public source phrases")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    # A rejected prerequisite must not leave an older COMPLETE result in a reused directory.
    for name in ("source-receipt.json", "acoustic-receipt.json"):
        (args.output / name).unlink(missing_ok=True)
    spec = json.loads(MANIFEST.read_text())
    library = args.native_library_dir.resolve() / "libtimed_kokoro.so"
    resampler = args.native_library_dir.resolve() / "pocket_resample_fixture"
    ort = args.ort.resolve() / "lib/libonnxruntime.so"
    if not library.is_file() or not ort.is_file() or not resampler.is_file():
        raise ValueError("The built production JNI, host resampling fixture and pinned ONNX runtime libraries are required")
    for model in spec["models"]["files"]:
        if not verified(args.inputs / "model" / model["name"], model["bytes"], model["sha256"]):
            raise ValueError("Native test model does not match the production manifest")
    baseline_path = MANIFEST.with_name("pocket-open-prefix-baseline.json")
    baseline = json.loads(baseline_path.read_text())
    initial_status = baseline["initial_status_by_audio_sha256"]
    if (baseline["model_sha256"] != spec["models"]["files"][0]["sha256"] or
            set(initial_status) != {r["sha256"] for lang in spec["dataset"]["languages"] for r in lang["recordings"]} or
            any(status not in {"ALIGNED", "PREFIX_PENDING", "TEXT_MISMATCH"} for status in initial_status.values())):
        raise RuntimeError("Open prefix baseline differs from the pinned model or recordings")
    fixture_args = []
    expected_audio = {}
    expected_sources = {}
    reference_origins = {}
    for language in spec["dataset"]["languages"]:
        for record in language["recordings"]:
            wav = (args.inputs / "fixtures" / record["file"]).resolve()
            if not verified(wav, record["bytes"], record["sha256"]):
                raise ValueError("Native test audio does not match the publisher fixture")
            fixture_args.extend([language["language"], str(wav), record["text"]])
            expected_audio[wav.name] = record["sha256"]
            expected_sources[wav.name] = {key: record[key] for key in ("text", "sample_rate", "sample_frames")}
            expected_sources[wav.name]["origin"] = "publisher"
            expected_sources[wav.name]["initial_prefix_status"] = initial_status[record["sha256"]]
            reference_origins[wav.name] = "FLEURS publisher transcript"
    generated = generated_fixtures(args.generated_audio) if args.generated_audio else []
    for record in generated:
        wav = (args.generated_audio / record["file"]).resolve()
        if wav.name in expected_audio:
            raise ValueError("Generated and publisher fixture identities overlap")
        fixture_args.extend([record["language"], str(wav), record["text"]])
        expected_audio[wav.name] = record["sha256"]
        expected_sources[wav.name] = {key: record[key] for key in ("text", "sample_rate", "sample_frames")}
        expected_sources[wav.name]["origin"] = "pocket_generated"
        reference_origins[wav.name] = "Fixed source phrase supplied to the real Pocket SDK"
    java = ROOT / "local-kokoro-runtime/src/main/java/dev/melo/kokoro/PocketForcedAlignment.java"
    test = ROOT / "local-kokoro-runtime/src/test/java/dev/melo/kokoro/PocketForcedAlignmentNativeIntegration.java"
    sources = [java, test, baseline_path]
    sources += [ROOT / "local-kokoro-runtime/src/main/cpp" / name for name in [
        "pocket_forced_alignment.cpp", "pocket_ctc_alignment.h", "pocket_ctc_alignment_test.cpp", "pocket_resample_fixture.cpp",
        "streaming_asr_dependencies.json", "CMakeLists.txt"
    ]]
    sources += [Path(__file__).resolve(), ROOT / "scripts/prepare_pocket_alignment_inputs.py"]
    if generated:
        sources += [ROOT / "scripts/capture_pocket_alignment_fixtures.py", ROOT / "scripts/smoke_mediapipe_speech.py"]
    classes = args.output.resolve() / "classes"
    classes.mkdir(exist_ok=True)
    environment = os.environ.copy()
    environment["LD_LIBRARY_PATH"] = str(ort.parent) + ":" + environment.get("LD_LIBRARY_PATH", "")
    receipt = {
        "scope": "real CPU production JNI and verified reference PCM; no Android or annotated boundary-accuracy qualification",
        "status": "RUNNING",
        "source_sha256": {str(path.relative_to(ROOT)): digest(path) for path in sources},
        "inputs_manifest_sha256": digest(MANIFEST),
        "native_library_sha256": digest(library),
        "resample_fixture_sha256": digest(resampler),
        "resampling_contract": {"input_rate": 24000, "analysis_rate": 16000, "cutoff_hz": 7920,
                                "filter_zeros": 6, "flush": True, "encoding": "float32LE",
                                "dependency": "kaldi-native-fbank-core from streaming_asr_dependencies.json",
                                "model_emissions_compared": False},
        "ort_library_sha256": digest(ort),
        "reference_count": len(fixture_args) // 3,
        "publisher_reference_count": sum(len(language["recordings"]) for language in spec["dataset"]["languages"]),
        "pocket_generated_reference_count": len(generated),
        "generated_manifest_sha256": digest(args.generated_audio / "manifest.json") if generated else None,
        "reference_origins": reference_origins,
        "audio_sha256": expected_audio,
        "source_text_sha256": {name: hashlib.sha256(" ".join(normalized_source_words(source["text"])).encode()).hexdigest()
                               for name, source in expected_sources.items()},
        "source_domains": {name: {key: source[key] for key in ("sample_rate", "sample_frames")}
                           for name, source in expected_sources.items()},
        "fixture_origins": {name: source["origin"] for name, source in expected_sources.items()},
        "languages": [language["language"] for language in spec["dataset"]["languages"]],
        "compile_exit": None,
        "native_exit": None
    }
    try:
        with (args.output / "javac.log").open("w") as log:
            compilation = subprocess.run([str(args.jdk / "bin/javac"), "-d", str(classes), str(java), str(test)],
                                         stdout=log, stderr=subprocess.STDOUT, timeout=60)
        receipt["compile_exit"] = compilation.returncode
        if compilation.returncode:
            raise RuntimeError("Acoustic JNI integration source did not compile; inspect javac.log")
        command = [str(args.jdk / "bin/java"), "-Xcheck:jni", "-Xmx384m", "-Djava.library.path=" + str(library.parent),
                   "-Dpocket.alignment.resampleFixture=" + str(resampler),
                   "-cp", str(classes), "dev.melo.kokoro.PocketForcedAlignmentNativeIntegration",
                   str((args.inputs / "model/model.int8.onnx").resolve()), str((args.inputs / "model/tokens.txt").resolve()),
                   str((args.output / "acoustic-receipt.json").resolve()), *fixture_args]
        with (args.output / "native.log").open("w") as log:
            result = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, env=environment, timeout=360)
        receipt["native_exit"] = result.returncode
        print((args.output / "native.log").read_text(), end="")
        if result.returncode:
            raise RuntimeError("Acoustic JNI regression failed; inspect native.log and acoustic-receipt.json")
        acoustic = json.loads((args.output / "acoustic-receipt.json").read_text())
        receipt["open_prefix"] = validate_acoustic_receipt(
            acoustic, expected_audio, spec["models"]["files"][0]["sha256"],
            spec["models"]["files"][1]["sha256"], expected_sources)
        projection = acoustic["sourceDomainProjection"][0]
        for key, name in [("inputPcmSha256", "comparison-24k.f32"), ("analysisPcmSha256", "comparison-analysis16k.f32")]:
            if projection.get(key) != digest(args.output / name):
                raise RuntimeError("Paired analysis PCM evidence changed after native execution")
        receipt["status"] = "COMPLETE"
    finally:
        receipt["source_mismatches"] = [str(path.relative_to(ROOT)) for path in sources if digest(path) != receipt["source_sha256"][str(path.relative_to(ROOT))]]
        if receipt["status"] != "COMPLETE" or receipt["source_mismatches"]:
            receipt["status"] = "FAILED"
        (args.output / "source-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    if receipt["source_mismatches"]:
        raise RuntimeError("Native regression source changed while the test was running")


if __name__ == "__main__":
    main()

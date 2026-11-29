#!/usr/bin/env python3
"""Prepare reviewed local excerpts for the requested Azorean voice references.

This offline tool does not download videos, identify speakers, transcribe speech,
verify listening declarations, grant cloning rights or install an Android voice.
"""

from __future__ import annotations

import argparse
from decimal import Decimal, InvalidOperation
import hashlib
import json
import math
from pathlib import Path
import re
import shutil
import subprocess
import wave

if __package__:
    from .pocket_portuguese_voice import (
        ISLANDS, SAMPLE_RATE, checked_file, digest_value, file_identity, inspect_wav,
        json_bytes, read_json, require, sha256, staged_output, valid_id, write_json,
    )
else:
    from pocket_portuguese_voice import (
        ISLANDS, SAMPLE_RATE, checked_file, digest_value, file_identity, inspect_wav,
        json_bytes, read_json, require, sha256, staged_output, valid_id, write_json,
    )


VIDEO_IDS = ("u7efyRaaTUU", "IeVHjELjR9s", "6IqeBcjK_fk", "hNpAJm2lhWA", "7BTcK35UI38", "LqAg6ZNUzIM")
DEFAULT_CATALOG = Path(__file__).resolve().parents[1] / "docs/audits/azorean-video-reference-sources.json"
MAX_INPUT_BYTES = 2 * 1024**3
MAX_END_SECONDS = 3600
MAX_OUTPUT_BYTES = SAMPLE_RATE * 30 * 2 + 4096
FORMATS = "wav,mp3,mov,matroska,webm,ogg,flac,aac"
OPERATIONS = ["select one audio stream", "select one channel without mixing", "resample to 24000 Hz",
              "normalize presentation timestamps to the media origin", "trim requested timestamp window", "encode PCM16 WAV"]
LOADED_TOOL_SHA256 = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
REVIEW_FIELDS = {
    "schemaVersion", "sourceVideoId", "sourceSha256", "startSeconds", "endSeconds",
    "audioStream", "channel", "speakerId", "reviewerId", "originalAudio", "speechOnly",
    "singleSpeaker", "noMusic", "transcript", "targetIsland",
}


def canonical_url(video_id):
    require(video_id in VIDEO_IDS, "Choose one of the requested source videos in the current catalogue")
    return f"https://www.youtube.com/watch?v={video_id}"


def local_input(path, limit):
    path = Path(path)
    require(not path.is_symlink() and path.is_file(), "Input must be a local regular file, not a URL or symlink")
    require(0 < path.stat().st_size <= limit, "Input is empty or exceeds the byte bound")
    return path


def identity_without_name(path):
    return {key: value for key, value in file_identity(path).items() if key != "file"}


def checked_catalog(path):
    local_input(path, 2 * 1024**2)
    catalog = read_json(path)
    require(isinstance(catalog, dict) and type(catalog.get("schemaVersion")) is int and catalog["schemaVersion"] == 1,
            "Unknown source catalogue schema")
    sources = catalog.get("sources")
    require(isinstance(sources, list) and len(sources) == len(VIDEO_IDS),
            "Catalogue must contain every requested source; use the current shipped catalogue")
    by_id = {}
    for source in sources:
        require(isinstance(source, dict), "Invalid source entry")
        identifier = source.get("videoId")
        url = canonical_url(identifier)
        require(identifier not in by_id, "Duplicate source video")
        require(source.get("url") in (url, f"https://youtu.be/{identifier}"), "Source URL does not match the requested video")
        by_id[identifier] = source
    require(set(by_id) == set(VIDEO_IDS), "Catalogue source identity changed")
    return by_id


def finite_number(value):
    try:
        return type(value) in (int, float) and math.isfinite(value)
    except OverflowError:
        return False


def validate_review(review):
    require(isinstance(review, dict) and set(review) == REVIEW_FIELDS and type(review["schemaVersion"]) is int
            and review["schemaVersion"] == 1, "Unknown review record")
    canonical_url(review["sourceVideoId"])
    require(digest_value(review["sourceSha256"]), "Review must identify the exact local source SHA-256")
    start, end = review["startSeconds"], review["endSeconds"]
    require(finite_number(start) and finite_number(end) and 0 <= start < end <= MAX_END_SECONDS,
            "Choose finite ordered offsets within the first hour")
    require(2 <= end - start <= 30, "Choose between 2 and 30 seconds of reference speech")
    for key in ("audioStream", "channel"):
        require(type(review[key]) is int and 0 <= review[key] <= 31, "Choose an explicit audio stream and channel from 0 to 31")
    require(valid_id(review["speakerId"]) and valid_id(review["reviewerId"]), "Speaker and reviewer IDs must be pseudonymous identifiers")
    require(all(review[key] is True for key in ("originalAudio", "speechOnly", "singleSpeaker", "noMusic")),
            "Review must confirm original, unsung speech from one speaker without music")
    require(review["targetIsland"] in ISLANDS, "Unknown target island; this is a requested target, not an acoustic finding")
    transcript = review["transcript"]
    if transcript is not None:
        require(isinstance(transcript, dict) and set(transcript) == {"text", "verification", "verifierId"}, "Unknown transcript record")
        require(transcript["verification"] == "human-checked" and valid_id(transcript["verifierId"]),
                "A supplied transcript must be manually checked; automatic or displayed captions are not ground truth")
        text = transcript["text"]
        require(isinstance(text, str) and 1 <= len(text.strip()) <= 2000 and all(ord(char) >= 32 for char in text),
                "Invalid orthographic transcript")
    return review


def frame_window(review):
    # Frame bounds state exactly what was selected after resampling. They need not
    # coincide with a compressed packet or a human-annotated speech boundary.
    start = round(review["startSeconds"] * SAMPLE_RATE)
    end = round(review["endSeconds"] * SAMPLE_RATE)
    require(2 * SAMPLE_RATE <= end - start <= 30 * SAMPLE_RATE, "Reference frame window exceeds the duration bound")
    return start, end


def filter_for(review, clock):
    start_frame, end_frame = frame_window(review)
    return (f'pan=mono|c0=c{review["channel"]},aresample={SAMPLE_RATE},'
            f'asettb=1/{SAMPLE_RATE},asetpts=PTS-({clock["mediaOriginFrame24k"]}),'
            f"atrim=start_pts={start_frame}:end_pts={end_frame},asetpts=PTS-STARTPTS")


def observed_start(value):
    if value is None or value == "N/A":
        return None
    require(isinstance(value, str) and len(value) <= 32 and re.fullmatch(r"-?\d+(\.\d+)?", value),
            "Source start timestamp is invalid; provide a media file with a defined clock")
    try:
        timestamp = Decimal(value)
    except InvalidOperation as error:
        raise ValueError("Source start timestamp is invalid") from error
    require(timestamp.is_finite() and abs(timestamp) <= Decimal("1000000000"), "Source start timestamp exceeds its bound")
    return value


def source_clock(format_start, stream_start):
    format_start = observed_start(format_start)
    stream_start = observed_start(stream_start)
    # Untimestamped audio (for example PCM WAV) is decoded from zero. A track
    # with an explicit nonzero start but no container origin is ambiguous.
    require(format_start is not None or stream_start is None or Decimal(stream_start) == 0,
            "Container start timestamp is unavailable; provide media with a known presentation origin")
    origin = Decimal(format_start) if format_start is not None else Decimal(0)
    return {"basis": "media-presentation-relative-to-format-start", "formatStartTimeSeconds": format_start,
            "streamStartTimeSeconds": stream_start, "mediaOriginFrame24k": int(round(origin * SAMPLE_RATE)),
            "originEvidence": "probed format start_time" if format_start is not None else "zero for untimestamped input"}


def review_template(args):
    source = local_input(args.input, MAX_INPUT_BYTES)
    checked_catalog(args.catalog)
    canonical_url(args.source_video_id)
    record = {
        "schemaVersion": 1, "sourceVideoId": args.source_video_id, "sourceSha256": sha256(source),
        "startSeconds": None, "endSeconds": None, "audioStream": None, "channel": None,
        "speakerId": "speaker-01", "reviewerId": "reviewer-01", "originalAudio": False,
        "speechOnly": False, "singleSpeaker": False, "noMusic": False, "transcript": None,
        "targetIsland": "sao-miguel",
    }
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    # Exclusive creation also rejects a symlink and a concurrently created file.
    with output.open("xb") as destination:
        destination.write(json_bytes(record))
    return record


def run_media(command, timeout):
    try:
        result = subprocess.run(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, timeout=timeout, check=False)
    except subprocess.TimeoutExpired as error:
        raise ValueError("Local media processing timed out; no reference was completed") from error
    require(result.returncode == 0, "Local media processing failed; check the selected stream, channel and source integrity")
    require(len(result.stdout) <= 1024**2, "Media metadata exceeds its byte bound")
    return result.stdout


def media_stream(path, ordinal, channel, timeout):
    ffprobe = shutil.which("ffprobe")
    require(ffprobe is not None, "Install FFmpeg and ffprobe to prepare a local reference")
    raw = run_media([ffprobe, "-v", "error", "-protocol_whitelist", "file", "-format_whitelist", FORMATS,
                     "-select_streams", "a", "-show_entries", "stream=index,channels,sample_rate,start_time:format=start_time",
                     "-of", "json", str(path.resolve())], min(timeout, 30))
    metadata = json.loads(raw)
    streams = metadata.get("streams")
    require(isinstance(streams, list) and ordinal < len(streams), "Selected audio stream is unavailable")
    stream = streams[ordinal]
    channels = stream.get("channels")
    rate = int(stream.get("sample_rate", 0))
    require(type(channels) is int and channel < channels <= 32 and 8000 <= rate <= 384000,
            "Selected audio channel or source sample rate is unsupported")
    require(type(stream.get("index")) is int and 0 <= stream["index"], "Invalid selected stream identity")
    format_metadata = metadata.get("format", {})
    require(isinstance(format_metadata, dict), "Invalid source media format metadata")
    return {"streamIndex": stream["index"], "sourceChannels": channels, "sourceSampleRateHz": rate,
            "clock": source_clock(format_metadata.get("start_time"), stream.get("start_time"))}


def prepare_reference(args):
    source = local_input(args.input, MAX_INPUT_BYTES)
    review_path = local_input(args.review, 2 * 1024**2)
    catalog_path = local_input(args.catalog, 2 * 1024**2)
    require(type(args.timeout) is int and 1 <= args.timeout <= 300, "Media timeout must be between 1 and 300 seconds")
    require(sha256(__file__) == LOADED_TOOL_SHA256, "Reference tool source changed after loading")
    catalog_sha = sha256(catalog_path)
    review_sha = sha256(review_path)
    catalog = checked_catalog(catalog_path)
    review = validate_review(read_json(review_path))
    source_identity = identity_without_name(source)
    require(source_identity["sha256"] == review["sourceSha256"], "Review does not identify this local source")
    selected = catalog[review["sourceVideoId"]]
    # Canonical URL is taken from the requested catalogue; never a local filename
    # or an untrusted URL accepted as an ffmpeg input.
    source_url = canonical_url(selected["videoId"])
    ffmpeg = shutil.which("ffmpeg")
    require(ffmpeg is not None, "Install FFmpeg and ffprobe to prepare a local reference")
    ffmpeg_version = run_media([ffmpeg, "-version"], min(args.timeout, 30)).decode("utf-8", errors="replace").splitlines()[0][:512]
    stream = media_stream(source, review["audioStream"], review["channel"], args.timeout)
    start_frame, end_frame = frame_window(review)
    expected_frames = end_frame - start_frame
    filters = filter_for(review, stream["clock"])
    with staged_output(args.output) as stage:
        output = stage / "reference.wav"
        run_media([ffmpeg, "-nostdin", "-hide_banner", "-v", "error", "-xerror", "-n", "-copyts",
                   "-protocol_whitelist", "file", "-format_whitelist", FORMATS, "-err_detect", "explode",
                   "-i", str(source.resolve()), "-map", f'0:a:{review["audioStream"]}',
                   "-vn", "-sn", "-dn", "-af", filters, "-t", str(expected_frames / SAMPLE_RATE),
                   "-c:a", "pcm_s16le", "-ar", str(SAMPLE_RATE), "-ac", "1", "-map_metadata", "-1",
                   "-fflags", "+bitexact", "-flags:a", "+bitexact", "-f", "wav", str(output.resolve())], args.timeout)
        local_input(output, MAX_OUTPUT_BYTES)
        info = inspect_wav(output, reference=True)
        require(info["frames"] == expected_frames, "Source is truncated or does not cover the complete requested window")
        require(identity_without_name(source) == source_identity, "Source changed during reference preparation")
        require(sha256(review_path) == review_sha and sha256(catalog_path) == catalog_sha,
                "Review or catalogue changed during reference preparation")
        require(sha256(__file__) == LOADED_TOOL_SHA256, "Reference tool source changed during preparation")
        declaration_sha = hashlib.sha256(json_bytes(review)).hexdigest()
        manifest = {
            "schemaVersion": 1, "kind": "azorean-voice-reference", "targetLanguage": "pt-PT",
            "targetRegion": "PT-20", "targetIsland": review["targetIsland"], "speakerId": review["speakerId"],
            "source": {"videoId": selected["videoId"], "url": source_url, "file": source_identity},
            "sourceCatalogSha256": catalog_sha,
            "excerpt": {"startSeconds": review["startSeconds"], "endSeconds": review["endSeconds"],
                        "startFrame24k": start_frame, "endFrame24k": end_frame,
                        "audioStream": review["audioStream"], "channel": review["channel"], **stream},
            "reference": {**file_identity(output), **info},
            "review": {"inputSha256": review_sha, "declarationSha256": declaration_sha, "declaration": review},
            "processing": {"toolSha256": LOADED_TOOL_SHA256, "ffmpegVersion": ffmpeg_version,
                           "filter": filters, "operations": OPERATIONS},
            "voiceConditioningPermission": "not established", "acousticQualification": "not evaluated",
            "androidImportCompatible": False,
        }
        write_json(stage / "reference.json", manifest)
        write_json(stage / "consent.template.json", {
            "schemaVersion": 1, "consentId": "permission-required", "speakerId": review["speakerId"],
            "referenceSha256": manifest["reference"]["sha256"], "allowVoiceCloning": False,
            "allowCandidateEvaluation": False, "allowVoiceStateExport": False,
        })
        checked_reference(stage)
    return manifest


def checked_reference(folder):
    folder = Path(folder)
    path = local_input(folder / "reference.json", 2 * 1024**2)
    manifest = read_json(path)
    require(isinstance(manifest, dict) and type(manifest.get("schemaVersion")) is int
            and manifest["schemaVersion"] == 1 and manifest.get("kind") == "azorean-voice-reference", "Unknown reference bundle")
    require(manifest.get("voiceConditioningPermission") == "not established" and manifest.get("acousticQualification") == "not evaluated"
            and manifest.get("androidImportCompatible") is False, "Reference qualification or permission was changed")
    review_record = manifest.get("review")
    require(isinstance(review_record, dict), "Missing listening review")
    review = validate_review(review_record.get("declaration"))
    require(digest_value(review_record.get("inputSha256"))
            and review_record.get("declarationSha256") == hashlib.sha256(json_bytes(review)).hexdigest(), "Review identity mismatch")
    require(manifest.get("speakerId") == review["speakerId"] and manifest.get("targetIsland") == review["targetIsland"]
            and manifest.get("targetLanguage") == "pt-PT" and manifest.get("targetRegion") == "PT-20", "Reference target or speaker changed")
    source = manifest.get("source")
    require(isinstance(source, dict) and source.get("videoId") == review["sourceVideoId"]
            and source.get("url") == canonical_url(review["sourceVideoId"]), "Reference source identity mismatch")
    identity = source.get("file")
    require(isinstance(identity, dict) and set(identity) == {"bytes", "sha256"}
            and identity["sha256"] == review["sourceSha256"] and type(identity["bytes"]) is int
            and 0 < identity["bytes"] <= MAX_INPUT_BYTES, "Invalid original source identity")
    require(digest_value(manifest.get("sourceCatalogSha256")), "Missing source catalogue identity")
    excerpt = manifest.get("excerpt")
    start_frame, end_frame = frame_window(review)
    require(isinstance(excerpt, dict) and all(excerpt.get(key) == review[key] for key in ("startSeconds", "endSeconds", "audioStream", "channel"))
            and excerpt.get("startFrame24k") == start_frame and excerpt.get("endFrame24k") == end_frame, "Reference excerpt changed")
    require(type(excerpt.get("streamIndex")) is int and excerpt["streamIndex"] >= 0
            and type(excerpt.get("sourceChannels")) is int and review["channel"] < excerpt["sourceChannels"] <= 32
            and type(excerpt.get("sourceSampleRateHz")) is int and 8000 <= excerpt["sourceSampleRateHz"] <= 384000,
            "Invalid source audio properties")
    clock = excerpt.get("clock")
    require(isinstance(clock, dict) and clock == source_clock(clock.get("formatStartTimeSeconds"), clock.get("streamStartTimeSeconds")),
            "Reference media clock identity changed")
    reference = manifest.get("reference")
    require(isinstance(reference, dict) and reference.get("file") == "reference.wav", "Unknown prepared audio artifact")
    local_input(folder / "reference.wav", MAX_OUTPUT_BYTES)
    audio = checked_file(folder, reference)
    info = inspect_wav(audio, reference=True)
    require(info["frames"] == end_frame - start_frame and all(reference.get(key) == value for key, value in info.items()),
            "Prepared reference audio does not match the selected frame window")
    processing = manifest.get("processing")
    require(isinstance(processing, dict) and digest_value(processing.get("toolSha256"))
            and processing.get("filter") == filter_for(review, clock) and processing.get("operations") == OPERATIONS
            and isinstance(processing.get("ffmpegVersion"), str) and 1 <= len(processing["ffmpegVersion"]) <= 512,
            "Reference processing identity changed")
    return manifest


def validate_reference_provenance(path, reference_path, speaker_id):
    """Verify an optional generation input; this does not replace speaker consent."""
    path = Path(path)
    require(path.name == "reference.json", "Use the prepared reference.json provenance record")
    before = sha256(local_input(path, 2 * 1024**2))
    manifest = checked_reference(path.parent)
    require(manifest["speakerId"] == speaker_id, "Reference provenance speaker differs from the permission receipt")
    reference_path = local_input(reference_path, MAX_OUTPUT_BYTES)
    expected = {key: manifest["reference"][key] for key in ("bytes", "sha256")}
    require(identity_without_name(reference_path) == expected, "Reference provenance does not identify the conditioning audio")
    require(sha256(path) == before, "Reference provenance changed while being checked")
    return {"recordSha256": before, "targetIsland": manifest["targetIsland"], "speakerId": speaker_id,
            "source": manifest["source"], "excerpt": manifest["excerpt"],
            "referenceSha256": expected["sha256"], "reviewSha256": manifest["review"]["declarationSha256"],
            "sourceCatalogSha256": manifest["sourceCatalogSha256"],
            "qualification": "operator-reviewed reference; accent and permissions are not independently verified"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    template = commands.add_parser("review-template", help="Create an unreviewed JSON template bound to one local media file")
    for name in ("input", "output"):
        template.add_argument(f"--{name}", type=Path, required=True)
    template.add_argument("--source-video-id", choices=VIDEO_IDS, required=True)
    template.add_argument("--catalog", type=Path, default=DEFAULT_CATALOG)
    prepare = commands.add_parser("prepare-reference", help="Prepare one reviewed excerpt from already obtained local media")
    for name in ("input", "review", "output"):
        prepare.add_argument(f"--{name}", type=Path, required=True)
    prepare.add_argument("--catalog", type=Path, default=DEFAULT_CATALOG)
    prepare.add_argument("--timeout", type=int, default=120)
    check = commands.add_parser("check", help="Verify a prepared reference and its source/review/audio bindings")
    check.add_argument("folder", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "review-template":
            result = review_template(args)
        elif args.command == "prepare-reference":
            result = prepare_reference(args)
        else:
            result = checked_reference(args.folder)
        print(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False))
    except (ValueError, OSError, RuntimeError, wave.Error, KeyError, TypeError) as error:
        parser.exit(2, f"{error}\n")


if __name__ == "__main__":
    main()

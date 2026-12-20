#!/usr/bin/env python3
"""Run the real portable caption renderer models without an Android/Compose runtime.

Cached compiler and JUnit jars must match Gradle's verification metadata. The
only boundary types are recognition state holders; VoiceState, language identity
and cue provenance are exact excerpts from production. This does not measure device audio timing or
compile the Compose view. A receipt binds every compiled source and test.
"""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import xml.etree.ElementTree as ET


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tools", type=Path, required=True)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    output = args.output or Path(tempfile.mkdtemp(prefix="pocket-caption-renderer-"))
    output.mkdir(parents=True, exist_ok=True)
    classes = output / "classes"
    classes.mkdir(exist_ok=True)
    metadata = root / "gradle/verification-metadata.xml"
    artifacts = ET.parse(metadata).findall(".//{*}artifact")
    names = [
        "kotlin-compiler-embeddable-2.4.20.jar",
        "kotlin-script-runtime-2.4.20.jar",
        "kotlin-stdlib-2.4.20.jar",
        "kotlin-reflect-1.6.10.jar",
        "kotlinx-coroutines-core-jvm-1.11.0.jar",
        "kotlinx-serialization-core-jvm-1.11.0.jar",
        "annotations-23.0.0.jar",
        "junit-4.13.2.jar",
        "hamcrest-core-1.3.jar",
    ]
    jars = [args.tools / name for name in names]
    verified = {}
    for jar in jars:
        value = digest(jar)
        approved = {
            entry.attrib["value"]
            for artifact in artifacts
            if artifact.attrib.get("name") == jar.name
            for entry in artifact.findall("{*}sha256")
        }
        if value not in approved:
            raise RuntimeError("Unverified cached jar: " + jar.name)
        verified[jar.name] = value

    voice = root / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice"
    ui = root / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice"
    tests = root / "app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice"
    production = [
        voice / (name + ".kt")
        for name in [
            "VoiceCaptureRecovery", "VoiceCaptureFailure", "VoiceMicrophoneLease", "VoiceCaptionTiming",
            "VoiceSpeechText",
            "ReasoningTagScanner",
            "VoicePronunciationOverrides",
            "VoicePronunciationLocales",
            "LocalizedVoiceReadings",
            "VoicePortugueseProfile",
        ]
    ]
    production += [
        ui / (name + ".kt")
        for name in ["VoiceCaption", "VoiceCaptionMotion", "VoiceCaptionLine", "VoiceCaptionLayoutCache"]
    ]
    production += [root / "caption-core/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/caption/CaptionIdentity.kt"]
    production += [root / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/BackgroundPreparationSignal.kt"]
    suites = ["VoiceCaptionTest", "VoiceCaptionMotionTest", "VoiceCaptionLayoutCacheTest"]
    sources = production + [tests / (name + ".kt") for name in suites]
    source_hashes = {str(path.relative_to(root)): digest(path) for path in sources}

    session_file = voice / "VoiceSession.kt"
    session = session_file.read_text()
    state = session[session.index("enum class VoicePhase"):session.index("internal enum class VoiceMicrophoneAction")]
    state_file = output / "VoiceStateBoundary.kt"
    state_file.write_text(
        "package dev.chungjungsoo.gptmobile.data.voice\n" + state
        + "\nclass VoiceRecognitionTranscript\nclass VoiceRecognitionLanguage\n"
    )
    engine_file = voice / "VoicePhraseEngine.kt"
    provenance = next(line for line in engine_file.read_text().splitlines() if line.startswith("enum class VoiceWordCueProvenance "))
    provenance_file = output / "VoiceWordCueProvenance.kt"
    provenance_file.write_text("package dev.chungjungsoo.gptmobile.data.voice\n" + provenance + "\n")
    language_file = voice / "VoiceLanguageIdentity.kt"
    language_excerpt = output / "VoiceLanguageIdentity.kt"
    language_excerpt.write_text(language_file.read_text().split("/** Catalog availability")[0])
    excerpts = {str(path.relative_to(root)): digest(path) for path in [session_file, engine_file, language_file]}
    boundaries = [state_file, provenance_file, language_excerpt]
    sources += boundaries
    classpath = ":".join(map(str, jars + [classes]))
    compiled = subprocess.run(
        [
            "java", "-Xmx640m", "-cp", classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
            "-jvm-target", "17", "-classpath", classpath, "-d", str(classes),
            *map(str, sources),
        ],
        capture_output=True, text=True, check=False,
    )
    (output / "compile.log").write_text(compiled.stdout + compiled.stderr)
    print("compile exit", compiled.returncode, flush=True)
    result = None
    if compiled.returncode == 0:
        result = subprocess.run(
            [
                "java", "-Xmx256m", "-cp", classpath, "org.junit.runner.JUnitCore",
                *("dev.chungjungsoo.gptmobile.presentation.ui.voice." + suite for suite in suites),
            ],
            capture_output=True, text=True, check=False,
        )
        (output / "tests.log").write_text(result.stdout + result.stderr)
        print(result.stdout + result.stderr, flush=True)
    else:
        print(compiled.stdout + compiled.stderr, flush=True)
    mismatches = [path for path, value in source_hashes.items() if digest(root / path) != value]
    receipt = {
        "scope": "Whole portable renderer, timing, source projection and source layout models; exact VoiceState, language identity and provenance excerpts. Recognition holders are unexercised boundary types. No Compose build, AudioTrack execution or physical-device accuracy claim.",
        "tests": suites,
        "compile_exit": compiled.returncode,
        "test_exit": result.returncode if result is not None else None,
        "source_sha256": source_hashes,
        "source_mismatches": mismatches,
        "excerpt_origins": excerpts,
        "boundary_sha256": {path.name: digest(path) for path in boundaries},
        "toolchain_sha256": verified,
        "verification_metadata_sha256": digest(metadata),
        "harness_sha256": digest(Path(__file__)),
        "worktree_head": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
    }
    (output / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print("Receipt:", output / "receipt.json", flush=True)
    return compiled.returncode or (result.returncode if result is not None else 1) or bool(mismatches)


if __name__ == "__main__":
    raise SystemExit(main())

#!/usr/bin/env python3
"""Run current caption measurement, benchmark export and protocol regression suites.

Uses the source-bound compiler pipeline from pocket_caption_session_host.py.
All benchmark behavior and complete test classes are production sources.
Native Java wrappers compile unchanged but their models/JNI are not loaded.
Only exact model constants, asset/language declarations and speechChunks helpers are extracted.
"""

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
from datetime import datetime, timezone
import xml.etree.ElementTree as ET


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repository", type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument("--tools", type=Path, required=True)
parser.add_argument("--output", type=Path, required=True)
args = parser.parse_args()
root = args.repository.resolve()
out = args.output.resolve()
out.mkdir(parents=True, exist_ok=True)
sources = out / "sources"
sources.mkdir(exist_ok=True)
for stale in sources.glob("*.kt"):
    stale.unlink()
for stale in ["compile.log", "junit.log", "receipt.json", "tests.jar"]:
    (out / stale).unlink(missing_ok=True)

started = datetime.now(timezone.utc).isoformat()
harness_hash = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
repository_head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
production = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/"
tests = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/"
source_hashes = {}
slice_hashes = {}
port_hashes = {}


def read(path):
    data = (root / path).read_bytes()
    source_hashes[path] = hashlib.sha256(data).hexdigest()
    return data.decode()


def add(path, transform=None):
    content = read(path)
    output = transform(content) if transform else content
    (sources / Path(path).name).write_text(output)
    if transform:
        slice_hashes[path] = hashlib.sha256(output.encode()).hexdigest()


def port(name, content):
    (sources / name).write_text(content)
    port_hashes[name] = hashlib.sha256(content.encode()).hexdigest()


for name in [
    'KokoroModelVariant',
    'KokoroPcmBatches',
    'KokoroPhrasePlan',
    'KokoroSpeechText',
    'KokoroVoice',
    'LocalizedVoiceReadings',
    'MediaPipeKokoroBucket',
    'MediaPipeSpeechCatalog',
    'PocketCaptionTiming',
    'PocketCaptionWorkState',
    'ReasoningTagScanner',
    'VoiceBackendAudioAdmission',
    'VoiceCaptionSyncMetrics',
    'VoiceCaptionTiming',
    'VoiceCpuCalibrationProtocol',
    'VoiceCpuSchedulingPolicy',
    'VoiceExportJsonWriter',
    'VoiceIncrementalTextMap',
    'VoiceLiveCaptionHealth',
    'VoiceNativeEngineGate',
    'VoicePcmCaptions',
    'VoicePhraseBoundaries',
    'VoicePhraseEngine',
    'VoicePlaybackControl',
    'VoicePortugueseProfile',
    'VoicePronunciationLocales',
    'VoicePronunciationOverrides',
    'VoiceSilentWarmup',
    'VoiceSpeechAudioReference',
    'VoiceSpeechBackend',
    'VoiceSpeechBenchmark',
    'VoiceSpeechBenchmarkEnergy',
    'VoiceSpeechBenchmarkEnergyExport',
    'VoiceSpeechBenchmarkEngine',
    'VoiceSpeechBenchmarkExport',
    'VoiceSpeechBenchmarkRunner',
    'VoiceSpeechBenchmarkWatchdog',
    'VoiceSpeechBuffer',
    'VoiceSpeechEngineBenchmarkExport',
    'VoiceSpeechEngineBenchmarkResult',
    'VoiceSpeechEnginePcmMeasurement',
    'VoiceSpeechExecutionEvidence',
    'VoiceSpeechJoinTracker',
    'VoiceSpeechPlaybackProtocol',
    'VoiceSpeechPlaybackResult',
    'VoiceSpeechSustainedSeries',
    'VoiceSpeechText',
    'VoiceSpeechWorkload',
    'VoiceSpokenLead',
    'VoiceStreamDeliveryCadence',
    'VoiceStreamFrames', 'VoiceStreamPause',
    'VoiceStreamingComparison',
    'VoiceStreamingComparisonExport',
    'VoiceStreamingPhrasePlan',
    'VoiceSynthesisFeedback',
    'VoiceTempoProcessor',
    'VoiceTimelineTransform',
    'PocketCaptionSync',
    'VoicePlaybackClock',
]:
    add(production + "data/voice/" + name + ".kt")
for path in sorted((root / "caption-core/src/commonMain").rglob("*.kt")):
    add(str(path.relative_to(root)))
add(production + "data/voice/VoiceLanguageIdentity.kt", lambda text: text[:text.index("internal object VoiceReplyLanguages")])
add(production + "data/voice/KokoroModelPack.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\ninternal object KokoroModelPack {\n" + "\n".join(
        line for line in text.splitlines() if line.strip().startswith("const val ")
    ) + "\n}\n")

add(production + "data/voice/VoiceWorkloadRecommendation.kt")
add(production + "data/localruntime/OptimizationWorkload.kt")
add(production + "data/diagnostics/BackgroundPreparationSignal.kt")
add(tests + "VoiceSpeechAudioTestFixtures.kt")
add(production + "data/voice/VoiceSession.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\n" + text[text.index("internal fun speechChunks("):])
add(production + "data/voice/LocalVoiceModelStore.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\n" + next(
        line for line in text.splitlines() if line.startswith("internal data class LocalVoiceAsset(")
    ) + "\n")

test_names = ["VoiceSpeechPlaybackMeasurementTest", "VoiceSpeechBenchmarkEvidenceExportTest", "VoiceSpeechPlaybackProtocolTest"]
for name in test_names:
    add(tests + name + ".kt")

# Compile unchanged Java wrappers. Nested evidence DTO construction does not
# initialize the native-owning outer classes. Native use fails without a library.
java_paths = [
    "local-kokoro-runtime/src/main/java/dev/melo/kokoro/TimedKokoro.java",
    "local-kokoro-runtime/src/main/java/dev/melo/kokoro/KokoroFrontend.java",
    "app/src/main/java/dev/chungjungsoo/gptmobile/data/voice/Sonic.java",
]
java_sources = []
for path in java_paths:
    target = sources / Path(path).name
    target.write_text(read(path))
    java_sources.append(target)
java_classes = out / "java-classes"
if java_classes.exists():
    shutil.rmtree(java_classes)
java_classes.mkdir()
java_command = ["java", "com.sun.tools.javac.Main", "-d", str(java_classes), *map(str, java_sources)]
java_result = subprocess.run(java_command, capture_output=True, text=True)
(out / "javac.log").write_text(java_result.stdout + java_result.stderr)
if java_result.returncode:
    raise SystemExit(java_result.stdout + java_result.stderr)

# A fixed compiler dependency list deliberately excludes standalone ktlint.jar.
# Every included jar still has to match its own Gradle verification entry.
jar_names = [
    "kotlin-compiler-embeddable-2.4.20.jar",
    "kotlin-script-runtime-2.4.20.jar",
    "kotlin-stdlib-2.4.20.jar",
    "kotlin-reflect-1.6.10.jar",
    "kotlinx-coroutines-core-jvm-1.11.0.jar",
    "kotlinx-coroutines-test-jvm-1.11.0.jar",
    "kotlinx-serialization-core-jvm-1.11.0.jar",
    "kotlinx-serialization-json-jvm-1.11.0.jar",
    "annotations-23.0.0.jar",
    "junit-4.13.2.jar",
    "hamcrest-core-1.3.jar",
]
jars = [args.tools / name for name in jar_names]
metadata = root / "gradle/verification-metadata.xml"
metadata_hash = hashlib.sha256(metadata.read_bytes()).hexdigest()
checksums = ET.parse(metadata).getroot()
allowed = {}
for artifact in (node for node in checksums.iter() if node.tag.split("}")[-1] == "artifact"):
    allowed.setdefault(artifact.attrib["name"], set()).update(
        node.attrib["value"] for node in artifact if node.tag.split("}")[-1] == "sha256"
    )
jar_hashes = {}
for jar in jars:
    digest = hashlib.sha256(jar.read_bytes()).hexdigest()
    if digest not in allowed.get(jar.name, set()):
        raise SystemExit("Unverified dependency: " + jar.name)
    jar_hashes[jar.name] = digest
classpath = ":".join(map(str, jars + [java_classes]))
compiler = [
    "java", "-Xmx640m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
    "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
    "-d", str(out / "tests.jar"), *map(str, sorted(sources.glob("*.kt"))),
]
compiled = subprocess.run(compiler, text=True, capture_output=True)
(out / "compile.log").write_text(compiled.stdout + compiled.stderr)
test_command = [
    "java", "-ea", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + classpath,
    "org.junit.runner.JUnitCore", *["dev.chungjungsoo.gptmobile.data.voice." + name for name in test_names],
]
result = subprocess.run(test_command, text=True, capture_output=True) if compiled.returncode == 0 else None
test_output = result.stdout + result.stderr if result else "Tests not run: compilation failed.\n"
(out / "junit.log").write_text(test_output)
passed = re.search(r"OK \((\d+) tests?\)", test_output)
mismatches = [path for path, value in source_hashes.items() if hashlib.sha256((root / path).read_bytes()).hexdigest() != value]
if hashlib.sha256(metadata.read_bytes()).hexdigest() != metadata_hash:
    mismatches.append("gradle/verification-metadata.xml")
if hashlib.sha256(Path(__file__).read_bytes()).hexdigest() != harness_hash:
    mismatches.append(str(Path(__file__).resolve().relative_to(root)))
(out / "receipt.json").write_text(json.dumps({
    "started_at_utc": started,
    "finished_at_utc": datetime.now(timezone.utc).isoformat(),
    "repository_head": repository_head,
    "harness_sha256": harness_hash,
    "verification_metadata_sha256": metadata_hash,
    "source_mismatches": mismatches,
    "dependency_sha256": jar_hashes,
    "source_sha256": source_hashes,
    "slice_sha256": slice_hashes,
    "port_sha256": port_hashes,
    "compile_command": compiler,
    "test_command": test_command,
    "compile_exit": compiled.returncode,
    "test_exit": result.returncode if result else None,
    "passed_test_count": int(passed.group(1)) if passed else None,
    "tests": test_names,
    "java_compile_command": java_command,
    "java_compile_exit": java_result.returncode,
    "scope": "Whole current benchmark configuration, measurement, export/parser, protocol, runner and portable dependencies with three complete regression suites. Whole Java TimedKokoro/KokoroFrontend/Sonic compile unchanged; only native DTO constructors and constants are exercised, no JNI/model is loaded. Model pack constants, asset/language declarations and speechChunks helpers are exact source excerpts. No Android/AudioTrack, inference, full APK, physical audio, provider quality or device qualification.",
}, indent=2) + "\n")
print(compiled.stdout + compiled.stderr if compiled.returncode else test_output)
print("Receipt:", out / "receipt.json")
if mismatches:
    print("Sources changed during validation:", ", ".join(mismatches))
sys.exit(compiled.returncode or (result.returncode if result else 1) or bool(mismatches))

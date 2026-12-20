#!/usr/bin/env python3
"""Run current VoiceSession and caption regressions on verified cached host jars.

This derives from the immutable December 6 session-caption-host reproduction.
It compiles whole production session, caption, and playback receipt helpers with
complete test classes. Explicit platform/persistence/reporting boundaries do not
qualify Android audio, native engines, storage, or physical-device synchronization.
"""

import argparse
import ast
import hashlib
import json
from pathlib import Path
import re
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
    "VoiceSession", "VoiceSpeechBuffer", "VoiceSpeechText", "ReasoningTagScanner",
    "VoiceSpokenLead", "VoicePhraseBoundaries", "VoicePronunciationOverrides",
    "VoicePronunciationLocales", "VoicePortugueseProfile", "LocalizedVoiceReadings", "VoiceCaptionTiming",
    "VoicePresentationSignals", "VoicePlaybackFailure", "VoiceCaptureRecovery", "VoiceCaptureFailure",
    "AndroidRecognitionFailure", "VoiceTurnAdmission", "VoiceSynthesisFeedback",
    "VoiceStreamDeliveryCadence", "KokoroPcmBatches", "VoiceCpuSchedulingPolicy",
    "VoicePerformanceHistory", "VoiceReplyFailureDiagnostics", "VoiceAdmissionFailureDiagnostics",
    "VoiceSpeechJoinTracker", "VoiceRecognitionInput", "VoiceListeningPolicy",
    "VoiceCaptureFeedback", "VoiceRecognitionTranscript", "VoiceDiagnosticTrace", "VoiceMicrophoneLease", "VoiceMessagePlayback",
    "VoicePluginAudio", "KokoroVoice", "VoiceRecognitionBackend", "VoiceSpeechVolume",
    "VoiceCaptionSyncProjection", "VoicePlaybackProgress", "VoicePlaybackReceipt",
    "KokoroSpeechText", "KokoroPhrasePlan", "SpeechLanguages", "VoiceRecognitionModel",
]:
    add(production + "data/voice/" + name + ".kt")
for path in sorted((root / "caption-core/src/commonMain").rglob("*.kt")):
    add(str(path.relative_to(root)))
add(production + "data/conversation/ConversationSubject.kt")
add(production + "data/diagnostics/VoiceExecutionDiagnostics.kt")
add(production + "data/diagnostics/BackgroundPreparationSignal.kt")
add(production + "presentation/ui/voice/VoiceCaption.kt")
add(production + "data/voice/VoiceLanguageIdentity.kt", lambda text: text[:text.index("internal object VoiceReplyLanguages")])

test_names = [
    "VoiceSessionCaptionValidationTest", "VoiceSessionTest",
    "VoiceMessageSessionTest", "VoicePresentationSignalsTest",
    "VoiceCaptionSourceFallbackTest", "VoicePlaybackStartTest", "VoicePluginAudioTest",
    "VoiceCaptionSyncProjectionTest", "VoicePlaybackProgressTest",
]
for name in test_names:
    add(tests + name + ".kt")

# Exact declarations from files whose native/platform implementation is not invoked.
add(production + "data/voice/VoiceThinkingCue.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\n" + next(
        line for line in text.splitlines() if line.startswith("internal data class VoiceThinkingCue")
    ) + "\n")
add(production + "data/voice/VoicePhraseEngine.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\n" + "\n".join(
        line for line in text.splitlines()
        if line.startswith("internal const val VOICE_PCM_SAMPLE_RATE") or line.startswith("enum class VoiceWordCueProvenance")
    ) + "\n")
add(production + "data/voice/KokoroVoiceOutput.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\n" + text[
        text.index("internal class DeferredKokoroOutput("):text.index("/** The synthesis worker owns the JNI model.")
    ])
add(production + "data/voice/VoiceInterruptionMonitor.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\nimport kotlinx.coroutines.flow.StateFlow\n" + text[
        text.index("internal enum class VoiceInterruptionStatus"):text.index("/** Sustained speech-like activity")
    ])
add(production + "data/voice/VoicePcmCaptions.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\n" + next(
        line for line in text.splitlines() if line.startswith("internal typealias SpokenRangeObserver")
    ) + "\n")
add(production + "data/voice/KokoroModelPack.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.voice\ninternal object KokoroModelPack {\n" + "\n".join(
        line for line in text.splitlines() if "const val US_LEXICON =" in line or "const val GB_LEXICON =" in line
    ) + "\n}\n")

# Reporting persistence and unrelated model evidence are explicit external ports.
helper = "docs/repairs/evidence/azorean-android-speech-2026-11-28/app-routing/build-core.py"
for node in ast.parse(read(helper)).body:
    if (
        isinstance(node, ast.Assign)
        and isinstance(node.targets[0], ast.Subscript)
        and isinstance(node.targets[0].value, ast.Name)
        and node.targets[0].value.id == "ports"
        and ast.literal_eval(node.targets[0].slice) == "ReportingPorts.kt"
    ):
        port("ReportingPorts.kt", ast.literal_eval(node.value))
        break
else:
    raise SystemExit("Reporting port declaration not found")
# The session consumes only the existing failure DTO constructor and acceptance
# enum. Keep those exact declarations; classification/serialization is not run.
add(production + "data/agent/ProfileFailureRecord.kt", lambda text:
    "package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.Serializable\nimport kotlinx.serialization.json.JsonObject\n" +
    text[text.index("@Serializable\ndata class ProfileFailureRecord("):text.index(") {\n", text.index("data class ProfileFailureRecord(")) + 1] + "\n" +
    next(line for line in text.splitlines() if line.startswith("enum class RemoteRequestAcceptance ")) + "\n")
port("PersistencePorts.kt", """package dev.chungjungsoo.gptmobile.data.database.entity
data class AgentRun(val runId: String, val chatId: Int, val userMessageId: Int, val assistantMessageId: Int, val profileUid: String)
data class MessageV2(val id: Int, val chatId: Int, val currentRunId: String?)
""")
port("AudioManager.kt", """package android.media
object AudioManager { const val MODE_NORMAL = 0; const val MODE_RINGTONE = 1; const val MODE_IN_CALL = 2; const val MODE_IN_COMMUNICATION = 3 }
""")
port("VoiceModelEvidencePorts.kt", """package dev.chungjungsoo.gptmobile.data.voice
internal class VoiceSpeechExecutionEvidence
internal class VoiceLiveCaptionHealthSnapshot
internal interface VoicePhraseEngineFactory
internal object TimedKokoroPhraseEngineFactory : VoicePhraseEngineFactory
internal object MediaPipeSpeechVoices { fun forVoice(id: String): SpeechLanguage? = error("SDK voice catalogue is outside host caption fixture") }
""")
port("MoonshineJniConstants.kt", """package ai.moonshine.voice
object JNI { const val MOONSHINE_MODEL_ARCH_TINY_STREAMING = 1; const val MOONSHINE_MODEL_ARCH_SMALL_STREAMING = 2; const val MOONSHINE_MODEL_ARCH_MEDIUM_STREAMING = 3 }
""")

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
classpath = ":".join(map(str, jars))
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
    "scope": "Complete current VoiceSession, VoicePluginAudio, portable caption core, source projection, playback progress/receipt helpers, text mapping, presentation model, diagnostics policy and nine complete test classes with injected fake audio. Exact DeferredKokoroOutput, VoiceLanguageIdentity, interruption interfaces and ProfileFailureRecord DTO declarations exclude native/platform implementations and unrelated classification. Native-file DTO/constant declarations are sliced. Reporting persistence sinks and Room holders are explicit host ports; their backing services are not run. Model-evidence types and engine factory markers are unexercised ports. No native engine, Android audio, Compose composition, full APK, database persistence or physical-device qualification.",
}, indent=2) + "\n")
print(compiled.stdout + compiled.stderr if compiled.returncode else test_output)
print("Receipt:", out / "receipt.json")
if mismatches:
    print("Sources changed during validation:", ", ".join(mismatches))
sys.exit(compiled.returncode or (result.returncode if result else 1) or bool(mismatches))

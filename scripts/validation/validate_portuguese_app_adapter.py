#!/usr/bin/env python3
"""Compile production Portuguese speech sources and run host unit/JNI integration checks.

Requires an existing Gradle dependency cache, JDK 21, the separately built production
TinyVoca host JNI library, and the three publisher-pinned model assets. No downloads,
Android service emulation, or replacement synthesis implementation are performed.
"""

import argparse
import base64
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys


KOTLIN_VERSION = "2.4.20"
DEPENDENCIES = [
    ("org.jetbrains.kotlin", "kotlin-stdlib", KOTLIN_VERSION),
    ("org.jetbrains.kotlinx", "kotlinx-serialization-core-jvm", "1.11.0"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.11.0"),
    ("junit", "junit", "4.13.2"),
    ("org.hamcrest", "hamcrest-core", "1.3"),
    ("org.jetbrains", "annotations", "23.0.0"),
    ("org.apache.commons", "commons-compress", "1.28.0")
]
SOURCE_NAMES = [
    "PortugueseSpeechFrontend.kt", "PortugueseSpeechPhonology.kt", "PortugueseSpeechText.kt",
    "PortugueseSpeechLexicon.kt", "VoicePortugueseProfile.kt", "PortugueseSpeechCatalog.kt",
    "PortugueseSpeechPhonologyV2.kt", "PortugueseSpeechV2Context.kt", "PortugueseSpeechV2Lexicon.kt",
    "PortugueseSpeechModelStore.kt", "PortugueseSpeechSession.kt", "PortugueseSpeechDurations.kt",
    "PortugueseVoicePhraseEngine.kt", "PortugueseVoicePhraseEngineFactory.kt", "VoicePhraseEngine.kt",
    "VoiceTempoProcessor.kt", "VoiceTimelineTransform.kt", "VoiceStreamFrames.kt",
    "VoiceIncrementalTextMap.kt", "MediaPipeKokoroBucket.kt", "VoiceSpeechBackend.kt",
    "LocalVoiceModelStore.kt", "VoiceInstallObservation.kt", "KokoroModelPack.kt",
    "KokoroModelVariant.kt", "VoiceSilentWarmup.kt", "PocketCaptionWorkState.kt",
    "VoicePronunciationOverrides.kt", "VoicePronunciationLocales.kt", "LocalizedVoiceReadings.kt"
]
TEST_NAMES = [
    "PortugueseSpeechFrontendTest.kt", "PortugueseSpeechGoldenVectors.kt",
    "PortugueseSpeechModelStoreTest.kt", "PortugueseVoicePhraseEngineTest.kt",
    "PortugueseVoicePhraseEngineFactoryTest.kt", "PortugueseSpeechFrontendV2Test.kt"
]
EXCERPTS = [
    ("SpeechLanguages.kt", "/** Voice IDs"),
    ("VoiceSpeechExecutionEvidence.kt", "/** Never reads"),
    ("VoiceStreamingPhrasePlan.kt", "/** Natural SDK"),
    ("VoiceLanguageIdentity.kt", "/** Catalog availability")
]
UPSTREAM_COMMIT = "744e42406fd481fbe61f3b67bf8012a7d29cb57a"
UPSTREAM_HASHES = {
    "pronuncia-pt/pronuncia_pt/__init__.py": "79a97dd3faa7d441a8a8fd4d261290496d584df654a198fa1662e38dcc587fa5",
    "pronuncia-pt/pronuncia_pt/numeros.py": "f24cbf63e6d3ac485f630557c082c780edb11f3d8ca7ef3da63f2b17f148c08b",
    "pronuncia-pt/pronuncia_pt/abertas.txt": "690a3c5ab1f19ae51752113f772ded0d0eed2de4e4a0aea2d46b2bdc86b4e982",
    "src/tiny_voca/text.py": "93d5781c43c59ecfd3160c19fd2b85f0c5afc7f745c9cd01816baab0b96305ea",
    "docs/test/vectores.json": "c9be7fa4c809f60a628c2effd81ac1738e48315142620a67745909af649656a3",
    "pt-pt/frases-pt-pt.txt": "288f8fd77f5d63d5494ffbfebae7ebd9976ba648504eb89035b80f3ad10a3949"
}


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jdk-home", required=True, type=Path)
    parser.add_argument("--native-dir", required=True, type=Path)
    parser.add_argument("--ort-lib-dir", required=True, type=Path)
    parser.add_argument("--model-assets", required=True, type=Path)
    parser.add_argument("--enhanced-model-assets", type=Path, help="Optional separately pinned F07/M02 graph, config and model card")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--gradle-cache", type=Path, default=Path.home() / ".gradle/caches/modules-2/files-2.1")
    parser.add_argument("--dependency-dir", type=Path, help="Optional flat directory of matching dependency JARs")
    parser.add_argument("--skip-native", action="store_true")
    parser.add_argument("--upstream-dir", type=Path, help="Optional exact pinned tiny-voca source for all 632 + 13,582 parity comparisons")
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[2]
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    ports = output / "ports"
    classes = output / "classes"
    ports.mkdir(exist_ok=True)
    classes.mkdir(exist_ok=True)
    source_dir = repo / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice"
    test_dir = repo / "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice"

    def artifact(group, module, version):
        if args.dependency_dir:
            candidate = args.dependency_dir / f"{module}-{version}.jar"
            if candidate.is_file():
                return candidate
        matches = list((args.gradle_cache / group / module / version).glob("*/*.jar"))
        if len(matches) != 1:
            raise RuntimeError(f"Need exactly one cached {group}:{module}:{version} JAR")
        return matches[0]

    def run(command, log, env=None):
        completed = subprocess.run([str(item) for item in command], text=True, capture_output=True, env=env, timeout=900)
        (output / log).write_text(completed.stdout + completed.stderr)
        print(completed.stdout + completed.stderr, end="", flush=True)
        completed.check_returncode()
        return completed.stdout

    regex_output = run([sys.executable, repo / "scripts/check_android_regex.py"], "android-icu-regex.log")

    # These throw if invoked: host tests use the production injectable file/memory boundaries.
    (ports / "Context.kt").write_text('''package android.content
import java.io.File
open class Context {
    open val applicationContext: Context get() = error("Android Context is outside this host test")
    open val noBackupFilesDir: File get() = error("Android Context is outside this host test")
    open fun <T> getSystemService(type: Class<T>): T? = error("Android system services are outside this host test")
}
''')
    (ports / "ActivityManager.kt").write_text('''package android.app
class ActivityManager {
    class MemoryInfo { var lowMemory: Boolean = false; var availMem: Long = 0 }
    fun getMemoryInfo(info: MemoryInfo): Unit = error("Android memory service is outside this host test")
}
''')
    excerpt_receipts = []
    for name, marker in EXCERPTS:
        source = (source_dir / name).read_text()
        if source.count(marker) != 1:
            raise RuntimeError(f"Shared declaration boundary changed: {name}")
        (ports / name).write_text(source.split(marker)[0])
        excerpt_receipts.append({
            "source": str((source_dir / name).relative_to(repo)),
            "sourceSha256": sha256(source_dir / name),
            "compiledPrefixEndsBefore": marker,
            "compiledSha256": sha256(ports / name)
        })
    java_sources = [repo / "app/src/main/java/dev/chungjungsoo/gptmobile/data/voice/Sonic.java"] + [
        repo / "local-kokoro-runtime/src/main/java/dev/melo/kokoro" / name
        for name in ("TinyVocaPortuguese.java", "TimedKokoro.java", "KokoroFrontend.java")
    ]
    sources = [source_dir / name for name in SOURCE_NAMES] + [test_dir / name for name in TEST_NAMES]
    harnesses = [repo / "scripts/validation" / name for name in ("PortugueseAppAdapterHostIntegration.kt", "PortugueseFrontendParity.kt")]
    resource_root = repo / "app/src/main/resources"
    resources = sorted((resource_root / "voice/portuguese-v2").glob("*"))
    if not resources or any(not path.is_file() for path in resources):
        raise RuntimeError("Portuguese V2 pronunciation resources are missing")
    test_resource_root = repo / "app/src/test/resources"
    test_resources = [test_resource_root / "voice/portuguese-v2-publisher-vectors.tsv"]
    bound_sources = sources + java_sources + harnesses + resources + test_resources + [Path(__file__).resolve()]
    source_snapshot = {path: sha256(path) for path in bound_sources}
    java = args.jdk_home / "bin/java"
    run([args.jdk_home / "bin/javac", "--release", "17", "-d", classes] + java_sources, "javac.log")
    for resource in resources:
        target = classes / resource.relative_to(resource_root)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(resource, target)
    for resource in test_resources:
        target = classes / resource.relative_to(test_resource_root)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(resource, target)
    libraries = [artifact(*coordinates) for coordinates in DEPENDENCIES]
    compiler_libraries = [artifact("org.jetbrains.kotlin", module, KOTLIN_VERSION) for module in (
        "kotlin-compiler-embeddable", "kotlin-stdlib", "kotlin-script-runtime", "kotlin-daemon-embeddable", "kotlin-build-tools-api"
    )] + [
        artifact("org.jetbrains.kotlin", "kotlin-reflect", "1.6.10"),
        artifact("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.11.0"),
        artifact("org.jetbrains", "annotations", "23.0.0")
    ]
    serialization_plugin = artifact("org.jetbrains.kotlin", "kotlin-serialization-compiler-plugin-embeddable", KOTLIN_VERSION)
    classpath = os.pathsep.join(map(str, [classes] + libraries))
    run([
        java, "-cp", os.pathsep.join(map(str, compiler_libraries)), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath,
        f"-Xplugin={serialization_plugin}", "-d", classes
    ] + sources + list(ports.glob("*.kt")) + harnesses, "kotlinc.log")
    unit_output = run([java, "-Xmx512m", "-cp", classpath, "org.junit.runner.JUnitCore"] + [
        "dev.chungjungsoo.gptmobile.data.voice." + name[:-3] for name in TEST_NAMES if name.endswith("Test.kt")
    ], "junit.log")
    import re
    unit_result = re.search(r"OK \((\d+) tests\)", unit_output)
    if unit_result is None:
        raise RuntimeError("JUnit did not report a successful test count")
    parity = []
    if args.upstream_dir:
        upstream = args.upstream_dir.resolve()
        for relative, expected_hash in UPSTREAM_HASHES.items():
            if sha256(upstream / relative) != expected_hash:
                raise RuntimeError(f"Pinned upstream source changed: {relative}")
        os.environ["TINY_VOCA_FRONTEND"] = "pt"
        sys.path.insert(0, str(upstream / "pronuncia-pt"))
        spec = importlib.util.spec_from_file_location("verified_tinyvoca_text", upstream / "src/tiny_voca/text.py")
        reference = importlib.util.module_from_spec(spec)
        sys.modules[spec.name] = reference
        spec.loader.exec_module(reference)
        fingerprint = reference.frontend_fingerprint()
        if fingerprint != "5a15e081f3d834a1b59f294b174a78f6797c14c84dabb2f434e31fe7df070b31":
            raise RuntimeError("Publisher frontend fingerprint changed")
        supplied = json.loads((upstream / "docs/test/vectores.json").read_text())
        all_sentences = []
        for text in (upstream / "pt-pt/frases-pt-pt.txt").read_text().splitlines():
            if not text.strip():
                continue
            try:
                encoded = reference.phonemize(text)
                all_sentences.append({"texto": text, "ids": encoded.ids, "acento": encoded.stress})
            except reference.NothingToPronounce:
                all_sentences.append({"texto": text, "ids": None})
        for name, source, vectors in (
            ("publisher-golden", "docs/test/vectores.json", supplied),
            ("publisher-all-sentences", "pt-pt/frases-pt-pt.txt", all_sentences)
        ):
            rows = []
            for vector in vectors:
                text = base64.b64encode(vector["texto"].encode()).decode()
                if vector["ids"] is None:
                    rows.append(text + "\tnull\tnull")
                else:
                    rows.append(text + "\t" + ",".join(map(str, vector["ids"])) + "\t" + ",".join(map(str, vector["acento"])))
            fixture = output / (name + ".tsv")
            fixture.write_text("\n".join(rows) + "\n")
            run([java, "-Xmx512m", "-cp", classpath, "dev.chungjungsoo.gptmobile.data.voice.PortugueseFrontendParity", fixture], name + ".log")
            parity.append({
                "corpus": source, "corpusSha256": sha256(upstream / source), "expectedEncodingSha256": sha256(fixture),
                "compared": len(vectors), "tokenAndStressMismatches": 0, "upstreamCommit": UPSTREAM_COMMIT,
                "frontendFingerprint": fingerprint
            })
    native_cases = []
    if not args.skip_native:
        env = os.environ.copy()
        env["LD_LIBRARY_PATH"] = str(args.ort_lib_dir.resolve()) + os.pathsep + env.get("LD_LIBRARY_PATH", "")
        native_command = [
            java, "-Xcheck:jni", "-Xmx512m", f"-Djava.library.path={args.native_dir.resolve()}", "-cp", classpath,
            "dev.chungjungsoo.gptmobile.data.voice.PortugueseAppAdapterHostIntegration", args.model_assets.resolve(), output / "native.jsonl"
        ]
        if args.enhanced_model_assets:
            native_command.append(args.enhanced_model_assets.resolve())
        run(native_command, "native.log", env=env)
        native_cases = [json.loads(line) for line in (output / "native.jsonl").read_text().splitlines()]
    for path, expected_hash in source_snapshot.items():
        if sha256(path) != expected_hash:
            raise RuntimeError(f"Source changed during validation: {path.relative_to(repo)}")
    for excerpt in excerpt_receipts:
        if sha256(repo / excerpt["source"]) != excerpt["sourceSha256"]:
            raise RuntimeError("Shared declaration source changed during validation")
    receipt = {
        "schema": "portuguese-app-adapter-host-validation-v2",
        "scope": "Production frontend, factory, verified installer, engine, model durations, Sonic tempo and stream validation compiled from repository sources; actual JNI/ONNX in native cases.",
        "junit": {"tests": int(unit_result.group(1)), "failures": 0},
        "androidIcuRegex": {"passed": True, "summary": regex_output.strip()},
        "frontendParity": parity,
        "hostPorts": ["android.content.Context (all methods throw)", "android.app.ActivityManager (getMemoryInfo throws; injected production memory guard tested separately)"],
        "sourceExcerpts": excerpt_receipts,
        "sources": [{"path": str(path.relative_to(repo)), "sha256": expected_hash} for path, expected_hash in source_snapshot.items()],
        "dependencies": [{"artifact": ':'.join(coordinates), "sha256": sha256(library)} for coordinates, library in zip(DEPENDENCIES, libraries)],
        "kotlinCompilerVersion": KOTLIN_VERSION,
        "serializationCompilerPluginSha256": sha256(serialization_plugin),
        "nativeLibrarySha256": None if args.skip_native else sha256(args.native_dir / "libtimed_kokoro.so"),
        "modelSha256": sha256(args.model_assets / "onnx/model.onnx"),
        "enhancedModelSha256": None if not args.enhanced_model_assets else sha256(args.enhanced_model_assets / "onnx/tiny-voca-pt-pt-2.1.onnx"),
        "enhancedNativeIntegrationRun": not args.skip_native and args.enhanced_model_assets is not None,
        "cases": native_cases,
        "listeningArtifacts": {"source": "Validated emitted fixed-public-fixture PCM", "format": "WAV PCM16 little-endian", "sampleRate": 24000, "channels": 1},
        "limits": [
            "Host x86_64 execution is not an installed Android app test or device latency/memory benchmark.",
            "Model assets enter through the production injectable file source; Android networking and download scheduling are not exercised.",
            "PCM and duration consistency do not validate listener-rated accent authenticity.",
            "Vocoder noise is stochastic; unchanged pronunciation is verified by exact token/stress identity rather than byte-identical audio.",
            "The model has no rounded front-vowel token; the regional profile is an experimental final-r pronunciation bridge."
        ]
    }
    (output / "receipt.json").write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n")
    print("Source-bound app adapter receipt saved.")


if __name__ == "__main__":
    main()

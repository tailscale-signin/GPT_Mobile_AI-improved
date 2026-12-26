#!/usr/bin/env python3
"""Run real portable/lifecycle Kotlin tests with an explicit feature-settings projection.

This is focused JVM qualification. It does not compile the full AppFeatureSettings
dependency graph, Android backup manager, Room/DataStore transaction, or APK.
Pass --baseline-ref to use earlier portable/lifecycle behavior against the same
new tests and serialization field, making the regression independently repeatable.
"""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def write_log(path: Path, text: str) -> None:
    # Structured receipts keep verbatim output; text artifacts follow repository EOF policy.
    path.write_text(text.rstrip("\n") + ("\n" if text else ""))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, required=True)
    parser.add_argument("--dependency-dir", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--baseline-ref")
    args = parser.parse_args()
    repo = args.repo.resolve()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    main_dir = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
    test_dir = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/"
    production = [
        main_dir + "agent/IntelligenceEffort.kt",
        main_dir + "agent/ResponseDetail.kt",
        main_dir + "context/ProfileReasoningPreference.kt",
        main_dir + "context/ReasoningPolicy.kt",
        main_dir + "github/GitHubRequestMaterial.kt",
        main_dir + "backup/ConversationCombinedPortable.kt",
        main_dir + "model/ConversationCombinedLifecycle.kt",
        main_dir + "model/ConversationCombinedSettings.kt",
        main_dir + "model/CombinedChatSettingsDraft.kt",
        main_dir + "model/FeatureSettingsJson.kt",
        main_dir + "model/QuestionFrequency.kt",
        main_dir + "model/CrawlerIntelligenceSettings.kt",
        main_dir + "model/SettingsHomeConfiguration.kt",
        main_dir + "assist/LocalAssistConfig.kt",
    ]
    tests = [
        test_dir + "backup/ConversationCombinedPortableTest.kt",
        test_dir + "model/ConversationCombinedLifecycleTest.kt",
    ]
    baseline_paths = {
        main_dir + "backup/ConversationCombinedPortable.kt",
        main_dir + "model/ConversationCombinedLifecycle.kt",
    }
    feature_path = main_dir + "model/AppFeatureSettings.kt"
    selected_fields = {
        "edgeFades", "settingsHome", "assistConfigVersion",
        "conversationIdentities", "conversationCombined", "conversationIntelligenceEffort",
        "conversationAnswerDetail", "profileReasoningPreferences",
        "deferredConversationCombined", "deferredConversationIntelligenceEffort", "deferredConversationAnswerDetail",
        "combinedSettingsJournal", "combinedSettingsDeletions",
    }
    feature_source = (repo / feature_path).read_text()
    fields = []
    found = set()
    previous = ""
    for line in feature_source.splitlines():
        match = re.match(r"    val (\w+):", line)
        if match and match.group(1) in selected_fields:
            if "@kotlinx.serialization.EncodeDefault(" in previous:
                fields.append(previous)
            fields.append(line.rstrip(",") + ",")
            found.add(match.group(1))
        previous = line
    if found != selected_fields:
        raise SystemExit(f"Projection fields changed: {sorted(selected_fields - found)}")
    projection = (
        "package dev.chungjungsoo.gptmobile.data.model\n\n"
        "import kotlinx.serialization.Serializable\n\n"
        "// Exact selected constructor fields; unrelated feature types are excluded.\n"
        "@Serializable\ndata class AppFeatureSettings(\n"
        + "\n".join(fields) + "\n)\n"
    )
    (output / "AppFeatureSettings.kt").write_text(projection)
    plugin_id_start = feature_source.index("object ToolPluginId {")
    plugin_ids = (
        "package dev.chungjungsoo.gptmobile.data.model\n\n"
        + feature_source[plugin_id_start:feature_source.index("\n}", plugin_id_start) + 2] + "\n"
    )
    (output / "ToolPluginId.kt").write_text(plugin_ids)
    records = []
    worktree_before = {}
    for path in production + tests:
        local = (repo / path).read_bytes()
        worktree_before[path] = digest(local)
        source = (
            subprocess.check_output(["git", "-C", str(repo), "show", f"{args.baseline_ref}:{path}"])
            if args.baseline_ref and path in baseline_paths else local
        )
        compiled_source = source
        migration_only = path.endswith("/LocalAssistConfig.kt")
        reasoning_mode_only = path.endswith("/ReasoningPolicy.kt")
        crawler_serializer_only = path.endswith("/CrawlerIntelligenceSettings.kt")
        if migration_only:
            compiled_source = source[:source.index(b"\nfun dev.chungjungsoo.")] + b"\n"
        if reasoning_mode_only:
            start = source.index(b"@Serializable\nenum class ReasoningMode")
            end = source.index(b"\n\n", start)
            compiled_source = (
                b"package dev.chungjungsoo.gptmobile.data.context\n\n"
                b"import kotlinx.serialization.Serializable\n\n" + source[start:end] + b"\n"
            )
        if crawler_serializer_only:
            start = source.index(b"/** Existing saved profile page permissions")
            end = source.index(b"/** Unknown versions", start)
            compiled_source = source[:start] + source[end:]
        (output / Path(path).name).write_bytes(compiled_source)
        records.append({"path": path, "sha256": digest(source), "compiled_sha256": digest(compiled_source), "migration_only": migration_only, "reasoning_mode_only": reasoning_mode_only, "crawler_serializer_only": crawler_serializer_only, "baseline": bool(args.baseline_ref and path in baseline_paths)})
    worktree_before[feature_path] = digest(feature_source.encode())
    records.append({"path": feature_path, "sha256": digest(feature_source.encode()), "projection_only": True})
    dependencies = sorted(args.dependency_dir.glob("*.jar"))
    plugin = args.dependency_dir / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar"
    if not plugin.is_file():
        raise SystemExit("Provide the verified Kotlin serialization compiler plugin.")
    dependency_records = [{"name": jar.name, "sha256": digest(jar.read_bytes()), "bytes": jar.stat().st_size} for jar in dependencies]
    classpath = ":".join(map(str, dependencies))
    classes = output / "classes"
    classes.mkdir(exist_ok=True)
    command = [
        "java", "-Xmx768m", "-cp", classpath,
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
        "-jvm-target", "17", "-classpath", classpath, f"-Xplugin={plugin}",
        "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
        "-d", str(classes), *map(str, sorted(output.glob("*.kt"))),
    ]
    compiled = subprocess.run(command, text=True, capture_output=True)
    write_log(output / "compile.log", compiled.stdout + compiled.stderr)
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr)
        return compiled.returncode
    executed = subprocess.run([
        "java", "-Xmx384m", "-cp", str(classes) + ":" + classpath,
        "org.junit.runner.JUnitCore",
        "dev.chungjungsoo.gptmobile.data.backup.ConversationCombinedPortableTest",
        "dev.chungjungsoo.gptmobile.data.model.ConversationCombinedLifecycleTest",
    ], text=True, capture_output=True)
    write_log(output / "test.log", executed.stdout + executed.stderr)
    unchanged = all(digest((repo / path).read_bytes()) == before for path, before in worktree_before.items())
    receipt = {
        "scope": "Actual portable restore, lifecycle transitions, JSON merge/migration and checked-in tests; selected AppFeatureSettings constructor fields only.",
        "baseline_ref": args.baseline_ref,
        "compiled_production_and_test_sources": records,
        "feature_projection_fields": sorted(selected_fields),
        "feature_projection_sha256": digest(projection.encode()),
        "tool_plugin_ids_sha256": digest(plugin_ids.encode()),
        "dependencies": dependency_records,
        "sources_unchanged_during_run": unchanged,
        "compile_exit": compiled.returncode,
        "test_exit": executed.returncode,
        "output": executed.stdout + executed.stderr,
        "full_android_qualified": False,
        "exclusions": [
            "Full AppFeatureSettings serializer and unrelated feature dependency graph",
            "LocalAssistConfig extension functions; only the unchanged migration object is compiled",
            "ReasoningPolicy behavior; only its source-exact ReasoningMode enum is compiled",
            "Crawler profile permission resolution; the model and serializer used by JSON migration are compiled",
            "CompleteBackupManager and real Room/DataStore restore transaction",
            "Android process death, UI interactions and physical device behavior",
            "Current-head hosted Android build, instrumentation and signed publication",
        ],
    }
    (output / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(executed.stdout + executed.stderr)
    if not unchanged:
        raise SystemExit("Source changed during focused qualification.")
    return executed.returncode


if __name__ == "__main__":
    sys.exit(main())

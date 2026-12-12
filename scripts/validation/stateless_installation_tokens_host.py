#!/usr/bin/env python3
"""Whole-owner credential compatibility tests; Android storage/dispatch remain unqualified."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, required=True)
    parser.add_argument("--dependencies", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--production-ref")
    args = parser.parse_args()
    root = args.repo.resolve()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    ports = out / "ports"
    ports.mkdir(exist_ok=True)
    base = Path("app/src/main/kotlin/dev/chungjungsoo/gptmobile/data")
    names = [
        "diagnostics/ChatDebugRedactor", "diagnostics/DiagnosticPrivacy",
        "diagnostics/DiagnosticJson", "diagnostics/DiagnosticSemanticFields",
        "security/EndpointSecrets", "privacy/PrivateTextDetection",
        "privacy/PrivateIdentityDetector", "privacy/PrivateTextMask",
        "privacy/PrivacyProtectionReceipt", "github/GitHubPatchValidation",
        "github/GitHubSearchContext", "github/GitHubLocalIndex", "github/GitHubPatchEvidence",
        "rag/MemoryLearning", "rag/KnowledgeGraphEngine", "rag/MemoryMeaningPolicy",
        "rag/MemoryCapturePolicy", "rag/MemoryModels", "rag/RecurringTopicLearning",
    ]
    tests = [
        "dev.chungjungsoo.gptmobile.data.diagnostics.ChatDebugRedactorTest",
        "dev.chungjungsoo.gptmobile.data.privacy.PrivateTextMaskReceiptTest",
        "dev.chungjungsoo.gptmobile.data.github.GitHubPatchValidationTest",
        "dev.chungjungsoo.gptmobile.data.rag.MemoryLearningTest",
    ]
    relative = [base / (name + ".kt") for name in names]
    relative += [Path("app/src/test/kotlin") / (name.replace(".", "/") + ".kt") for name in tests]
    files = []
    source_hashes = {}
    for path in relative:
        original = root / path
        if args.production_ref and str(path).startswith("app/src/main/"):
            selected = out / "baseline-source" / path
            selected.parent.mkdir(parents=True, exist_ok=True)
            selected.write_bytes(subprocess.check_output(["git", "show", args.production_ref + ":" + str(path)], cwd=root))
        else:
            selected = original
        files.append(selected)
        source_hashes[str(path)] = sha256(selected)
    dependency_pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
    jars = [args.dependencies / name for name in dependency_pins]
    for jar in jars:
        if sha256(jar) != dependency_pins[jar.name]:
            raise SystemExit("Pinned dependency checksum mismatch: " + jar.name)
    cp = ":".join(map(str, jars))
    declarations = []

    def declaration(path, start, end):
        owner = root / base / path
        content = owner.read_text()
        selected = content[content.index(start):content.index(end, content.index(start))]
        declarations.append({"path": str(owner.relative_to(root)), "source_sha256": sha256(owner), "declaration_sha256": hashlib.sha256(selected.encode()).hexdigest()})
        return selected

    def matching_line(path, marker):
        owner = root / base / path
        matches = [line for line in owner.read_text().splitlines() if marker in line]
        if len(matches) != 1:
            raise SystemExit("Ambiguous source declaration: " + path)
        selected = matches[0]
        declarations.append({"path": str(owner.relative_to(root)), "source_sha256": sha256(owner), "declaration_sha256": hashlib.sha256(selected.encode()).hexdigest()})
        return selected

    port_text = {
        "Injection.kt": "package javax.inject\nannotation class Inject\nannotation class Singleton\n",
        "StorageBoundaries.kt": """package dev.chungjungsoo.gptmobile.data.database.entity
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProtectionReceipt
data class ToolConnection(val connectionUid: String, val endpointUrl: String? = null)
class MessageV2
enum class AssistantTimelineItemType { NOTICE }
data class AssistantTimelineItem(val type: AssistantTimelineItemType, val privacyProtection: PrivacyProtectionReceipt?)
fun MessageV2.effectiveContent(): String = error("Unused Android message-display boundary")
fun MessageV2.effectiveTimeline(): List<AssistantTimelineItem> = error("Unused Android message-display boundary")
""",
        "SecretVault.kt": """package dev.chungjungsoo.gptmobile.data.security
class SecretVault {
    suspend fun read(reference: String): ByteArray? = error("Unused Android secret-vault boundary")
    suspend fun put(reference: String, bytes: ByteArray): Unit = error("Unused Android secret-vault boundary")
}
""",
        "PrivacyCategory.kt": "package dev.chungjungsoo.gptmobile.data.privacy\n" + declaration("privacy/PrivacyModeStore.kt", "enum class PrivacyCategory", "\ndata class PrivacyModeState"),
        "GitHubBoundaries.kt": "package dev.chungjungsoo.gptmobile.data.github\nimport java.security.MessageDigest\ninternal object GitHubRepositoryStateStore {\n" + matching_line("github/GitHubRepositoryStateStore.kt", "fun digest(value: String):") + "\n}\ninternal object GitHubRepositorySession {\n" + matching_line("github/GitHubRepositorySession.kt", "internal fun utf8Prefix(value:") + "\n}\n",
    }
    for name, content in port_text.items():
        path = ports / name
        path.write_text(content)
        files.append(path)
    command = [
        "java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-no-stdlib", "-no-reflect", "-jvm-target", "21",
        "-Xplugin=" + str(args.dependencies / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar"),
        "-classpath", cp, "-d", str(out / "tests.jar"), *map(str, files),
    ]
    compiled = subprocess.run(command, capture_output=True, text=True)
    (out / "compile.log").write_text(compiled.stdout + compiled.stderr)
    receipt = {
        "scope": "Five complete changed production owners plus complete dependencies and four owner test classes. DI annotations and unexercised Android vault/message-display types are host ports; PrivacyCategory, hashing and UTF-8 forwarding declarations are exact hash-bound source slices. No credential logic is replaced. EngineeringAuthorization Robolectric suite, Android ICU/Keystore/Room, devices and integrated Gradle remain NOT_RUN.",
        "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "production_revision": args.production_ref or "working_tree_with_source_hashes",
        "source_sha256": source_hashes,
        "declaration_slices": declarations,
        "port_sha256": {name: hashlib.sha256(content.encode()).hexdigest() for name, content in port_text.items()},
        "dependencies": dependency_pins,
        "test_classes": tests,
        "compile_exit": compiled.returncode,
        "commands": [command],
        "java_version": subprocess.run(["java", "-version"], capture_output=True, text=True).stderr,
    }
    if compiled.returncode:
        print(compiled.stdout + compiled.stderr)
        receipt["junit_exit"] = None
        (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
        return compiled.returncode
    command = ["java", "-ea", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp, "org.junit.runner.JUnitCore", *tests]
    tested = subprocess.run(command, capture_output=True, text=True)
    logs = tested.stdout + tested.stderr
    (out / "junit.log").write_text(logs)
    receipt["commands"].append(command)
    receipt["junit_exit"] = tested.returncode
    success = re.search(r"OK \((\d+) tests\)", logs)
    failure = re.search(r"Tests run: (\d+),  Failures: (\d+)", logs)
    receipt["tests_run"] = int(success[1]) if success else int(failure[1]) if failure else None
    receipt["test_failures"] = 0 if success else int(failure[2]) if failure else None
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(logs)
    return tested.returncode


if __name__ == "__main__":
    raise SystemExit(main())

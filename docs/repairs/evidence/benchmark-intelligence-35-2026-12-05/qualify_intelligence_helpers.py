#!/usr/bin/env python3
"""Source-bound JVM helper qualification; Android runner, Room and dispatch require hosted gates."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser()
parser.add_argument("--repo", type=Path, required=True)
parser.add_argument("--tools", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--mutation", choices=["stale-memory"])
args = parser.parse_args()
source_dir = args.out / "sources"
source_dir.mkdir(parents=True, exist_ok=True)
for previous in source_dir.glob("*.kt"):
    previous.unlink()
records = []
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/"


def emit(path, transform=None, name=None, scope="Whole production/test source"):
    raw = (args.repo / path).read_text()
    compiled = transform(raw) if transform else raw
    if args.mutation and path.endswith("ProfileToolFailureKnowledge.kt"):
        before = "it.version == VERSION && it.fingerprint in currentFingerprints && now - it.at in 0 until MAX_AGE_MS"
        assert before in compiled
        compiled = compiled.replace(before, "true")
    filename = name or Path(path).name
    (source_dir / filename).write_text(compiled)
    records.append({"source": path, "source_sha256": hashlib.sha256(raw.encode()).hexdigest(), "compiled_sha256": hashlib.sha256(compiled.encode()).hexdigest(), "compiled_file": filename, "scope": scope})


def between(text, first, last):
    return text[text.index(first):text.index(last, text.index(first))]


for path in ["agent/tool/ProfileToolFailureKnowledge.kt", "agent/tool/ProfileOperationalQualification.kt", "agent/GitHubProofObligation.kt"]:
    emit(base + path)
for path in ["agent/tool/ProfileToolFailureKnowledgeTest.kt", "agent/GitHubProofObligationTest.kt", "github/GitHubRecoveryContextPacketTest.kt"]:
    emit(test + path)
emit(base + "agent/tool/ProfileToolInventory.kt", lambda text: "package dev.chungjungsoo.gptmobile.data.agent.tool\n" + text[text.index("internal data class ProfileToolHealth("):], "ProfileToolHealth.kt", "Exact complete health accumulator; inventory/database integration remains hosted")
emit(base + "github/GitHubAcceptanceContract.kt", lambda text: "package dev.chungjungsoo.gptmobile.data.github\ninternal object GitHubAcceptanceContract {\n" + between(text, "    enum class Producer(", "    data class Criterion(") + "}\n", scope="Exact compiled evidence-producer vocabulary")
emit(base + "github/GitHubEvidenceBook.kt", lambda text: "package dev.chungjungsoo.gptmobile.data.github\nimport java.security.MessageDigest\ninternal object GitHubEvidenceBook {\n" + next(line for line in text.splitlines() if "fun digest(" in line) + "\n}\n", scope="Exact digest declaration; receipt verification remains hosted")
emit(base + "github/GitHubRecoveryReadSession.kt", lambda text: "package dev.chungjungsoo.gptmobile.data.github\nimport kotlinx.serialization.json.*\ninternal object GitHubRecoveryReadSession {\n" + between(text, "        fun recoveryPrompt(", "        internal fun parse(") + "}\n", scope="Exact complete bounded recoveryPrompt function; actual session and dispatch remain hosted")
classpath = ":".join(str(path) for path in sorted(args.tools.glob("*.jar")) if path.name != "ktlint.jar")
classes = args.out / "tests.jar"
command = ["java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(classes), *map(str, sorted(source_dir.glob("*.kt")))]
compile_result = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(args.out / "compile.log").write_text(compile_result.stdout)
receipt = {"scope": "Source-bound pure intelligence policy and bounded prompt functions", "mutation": args.mutation, "sources": records, "compile_exit": compile_result.returncode, "android_session_database_dispatch": "HOSTED_GATE_REQUIRED"}
if compile_result.returncode == 0:
    suites = ["agent.tool.ProfileToolFailureKnowledgeTest", "agent.GitHubProofObligationTest", "github.GitHubRecoveryContextPacketTest"]
    result = subprocess.run(["java", "-ea", "-Xmx256m", "-cp", str(classes) + ":" + classpath, "org.junit.runner.JUnitCore", *["dev.chungjungsoo.gptmobile.data." + suite for suite in suites]], text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (args.out / "junit.log").write_text(result.stdout)
    receipt["junit_exit"] = result.returncode
    print(result.stdout)
else:
    print(compile_result.stdout)
(args.out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
raise SystemExit(compile_result.returncode or receipt.get("junit_exit", 1))

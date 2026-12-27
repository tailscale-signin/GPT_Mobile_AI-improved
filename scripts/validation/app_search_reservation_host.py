#!/usr/bin/env python3
"""Run actual app-search reservation and complete finite-context planning owners.

The default fixtures have empty conversation/tool inputs. With --history-regressions,
the native conversation coverage owner and chronological history selector also run.
Combined orchestration, Android persistence, physical search, the alternative
LangChain memory selector and the bound execution budget remain outside this scope.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument("--dependencies", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--diagnostic-budget-regressions", action="store_true", help="Also execute captured aggregate capacity and owned prompt-floor regressions; no history or network qualification")
parser.add_argument("--history-regressions", action="store_true", help="Execute actual history selection and conversation coverage with app-search evidence reservation")
args = parser.parse_args()
root, output = args.repo.resolve(), args.out.resolve()
source = output / "sources"
source.mkdir(parents=True, exist_ok=True)
for old in source.glob("*.kt"):
    old.unlink()
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
manifest = {"scope": __doc__, "whole_files": {}, "declaration_slices": {}, "ports": {}}


def digest(value):
    return hashlib.sha256(value).hexdigest()


def read(path):
    return (root / path).read_text()


def header(package):
    return "package dev.chungjungsoo.gptmobile.data." + package + "\n"


def between(value, first, last):
    return value[value.index(first):value.index(last, value.index(first))]


def block(value, marker):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*', lambda match: "".join("\n" if char == "\n" else " " for char in match[0]), value)
    start = value.index(marker)
    index, parens, brackets = start, 0, 0
    while index < len(value):
        char = masked[index]
        parens += (char == "(") - (char == ")")
        brackets += (char == "[") - (char == "]")
        if char == "{" and parens == 0 and brackets == 0:
            break
        index += 1
    end, depth = index + 1, 1
    while depth:
        depth += (masked[end] == "{") - (masked[end] == "}")
        end += 1
    return value[start:end]


def write(path, value=None):
    original = read(path)
    compiled = original if value is None else value
    (source / Path(path).name).write_text(compiled)
    if value is None:
        manifest["whole_files"][path] = digest(original.encode())
    else:
        manifest["declaration_slices"][path] = {"source_sha256": digest(original.encode()), "compiled_sha256": digest(compiled.encode())}


for name in ["ContextBudgetService", "AppSearchResultReservation", "ContextCostBreakdown", "TextTokenEstimate", "PlannedContextCapacity", "ConversationTurn"]:
    write(base + "context/" + name + ".kt")
write("app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/AppSearchResultReservationTest.kt")
if args.diagnostic_budget_regressions:
    for name in ["LocalRequestPrompt", "GitHubPromptFloor"]:
        write(base + "context/" + name + ".kt")
    write("app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/DiagnosticContextBudgetTest.kt")
path = base + "context/RequestAdmission.kt"
value = read(path)
write(path, header("context") + "import kotlinx.serialization.Serializable\n" + between(value, "@Serializable\nenum class CapacityProvenance", "@Serializable\nenum class TokenMeasurementKind") + "\nobject RequestAdmission {\n" + block(value, "internal fun maximumEstimatedPrompt(") + "\n" + block(value, "fun estimateSafety(") + "\n}\n")
write(base + "agent/ToolContractFingerprint.kt")
path = base + "agent/AgentContracts.kt"
write(path, header("agent") + "import kotlinx.serialization.json.JsonObject\n" + between(read(path), "data class AgentToolWorkflowLink(", "data class AgentToolResult("))
path = base + "agent/AgentContractValidation.kt"
write(path, header("agent") + block(read(path), "data class AgentContractVersion("))
ports = {
    "MessageBoundary.kt": header("database.entity") + "data class MessageV2(val content: String, val attachments: List<String> = emptyList())\n",
    "CombinedBoundary.kt": header("agent") + "class CombinedRequestedPolicy(val singlePass: Boolean = false)\nval CombinedRequestedPolicy.incrementalSynthesis: Boolean get() = error(\"Combined is outside this host scope\")\nclass CombinedExecutionContext(val requested: CombinedRequestedPolicy)\n",
    "ContextBoundaries.kt": header("context") + """
data class ConversationContextManifest(val unused: Boolean = true)
object ConversationContextCoverage {
    fun protectedHistory(turns: List<ConversationTurn>, question: String): List<ConversationTurn> { check(turns.isEmpty()); return emptyList() }
    fun requireComplete(original: List<ConversationTurn>, retained: List<ConversationTurn>, question: String): ConversationContextManifest { check(original.isEmpty() && retained.isEmpty()); return ConversationContextManifest() }
    fun inspect(original: List<ConversationTurn>, retained: List<ConversationTurn>, question: String): ConversationContextManifest = error("Coverage failure reporting is outside this host scope")
}
class ConversationContextIncompleteException(manifest: ConversationContextManifest): IllegalStateException()
object MemoryTokenWindow {
    fun continuityTurn(turns: List<ConversationTurn>, limit: Int, question: String, cost: (ConversationTurn) -> Int): ConversationTurn? = error("History continuity is outside this host scope")
    fun forQuestion(turns: List<ConversationTurn>, limit: Int, question: String, cost: (ConversationTurn) -> Int): List<ConversationTurn> { check(turns.isEmpty()); return emptyList() }
}
class CombinedPass(val estimatedPromptTokens: Int)
class CombinedCorpusMultipassPlan(val passes: List<CombinedPass>)
object CombinedCorpusMultipass {
    fun plan(turns: List<ConversationTurn>, prompt: String, settings: TokenBudgetSettings, combined: dev.chungjungsoo.gptmobile.data.agent.CombinedExecutionContext?): CombinedCorpusMultipassPlan = error("Combined multipass is outside this host scope")
}
class RequestCapacityException(code: String, message: String, input: Long, safety: Long, output: Long, context: Long, kind: TokenMeasurementKind, planningToolResultReserveTokens: Int, planningInput: PlanningInput): IllegalStateException(message) {
    data class PlanningInput(val costs: ContextCostBreakdown, val provenance: CapacityProvenance)
}
enum class TokenMeasurementKind { UTF8_ESTIMATE }
"""
}
if args.history_regressions:
    write(base + "context/ConversationContextCoverage.kt")
    write(base + "github/GitHubRequestMaterial.kt")
    path = base + "context/MemoryTokenWindow.kt"
    write(path, header("context") + between(read(path), "internal object MemoryTokenWindow {", "    fun select(") + "}\n")
    write("app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/AppSearchEvidencePlanningTest.kt")
    ports["MessageBoundary.kt"] = header("database.entity") + """
data class FixtureAttachment(val filePathForDisplay: String, val mimeType: String, val sizeBytes: Long, val extractedText: String? = null, val extractionNote: String? = null)
data class MessageV2(val content: String, val platformType: String? = null, val attachments: List<FixtureAttachment> = emptyList(), val id: Int = 0, val chatId: Int = 0)
"""
    ports["ContextBoundaries.kt"] = header("context") + "class CombinedPass" + ports["ContextBoundaries.kt"].split("class CombinedPass", 1)[1]
for name, value in ports.items():
    (source / name).write_text(value)
    manifest["ports"][name] = {"sha256": digest(value.encode()), "scope": "Message value boundary only; Android, Combined and alternative memory selection are unqualified." if args.history_regressions else "Only empty conversation/tool inputs run; these boundaries are not qualified."}
pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
names = ["kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10", "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0", "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0", "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"]
jars = [args.dependencies / (name + ".jar") for name in names]
for jar in jars:
    if digest(jar.read_bytes()) != pins[jar.name]:
        raise SystemExit("Dependency hash mismatch: " + jar.name)
manifest["dependencies"] = {jar.name: pins[jar.name] for jar in jars}
manifest["source_revision"] = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
manifest["runner_sha256"] = digest(Path(__file__).read_bytes())
classpath = ":".join(map(str, jars))
compiled = subprocess.run(["java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(output / "tests.jar"), *map(str, sorted(source.glob("*.kt")))], capture_output=True, text=True, timeout=120)
(output / "compile.log").write_text(compiled.stdout + compiled.stderr)
manifest["compile_exit"] = compiled.returncode
if compiled.returncode:
    (output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(compiled.stdout + compiled.stderr)
    raise SystemExit(compiled.returncode)
classes = ["dev.chungjungsoo.gptmobile.data.context.AppSearchResultReservationTest"]
if args.history_regressions:
    classes.append("dev.chungjungsoo.gptmobile.data.context.AppSearchEvidencePlanningTest")
if args.diagnostic_budget_regressions:
    classes.append("dev.chungjungsoo.gptmobile.data.context.DiagnosticContextBudgetTest")
manifest["test_classes"] = classes
tested = subprocess.run(["java", "-Xmx256m", "-cp", str(output / "tests.jar") + ":" + classpath, "org.junit.runner.JUnitCore", *classes], capture_output=True, text=True, timeout=60)
(output / "junit.log").write_text(tested.stdout + tested.stderr)
manifest["test_exit"] = tested.returncode
passed = re.search(r"OK \((\d+) tests\)", tested.stdout)
if passed:
    manifest["passed"] = int(passed[1])
(output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
print(tested.stdout + tested.stderr)
raise SystemExit(tested.returncode)

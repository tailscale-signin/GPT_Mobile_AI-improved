#!/usr/bin/env python3
"""Source-bound physical admission observation tests, with explicit DTO slices.

Does not qualify InvocationLedger/AgentRunner/Compose/Room/native execution.
Optional nested receipt types are opaque ports and never instantiated by tests.
The exact task-lineage value/receipt owner is compiled with an unused tool-result
shape port; task exclusion policy and tool-result attachment are not exercised.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, required=True)
parser.add_argument("--rejections-repo", type=Path)
parser.add_argument("--tools", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--negative-sparse-settings", action="store_true")
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)
sources = args.out / "sources"
sources.mkdir(exist_ok=True)
for old in sources.glob("*.kt"):
    old.unlink()
main = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/"
receipt = {"scope": __doc__, "sources": [], "ports": [], "negative_sparse_settings": args.negative_sparse_settings}


def header(package):
    return "package dev.chungjungsoo.gptmobile.data." + package + "\nimport kotlinx.serialization.Serializable\nimport kotlinx.serialization.json.*\nimport java.util.Collections\n"


def between(value, begin, end):
    return value[value.index(begin):value.index(end, value.index(begin))]


def line(value, needle):
    return next(part for part in value.splitlines() if needle in part)


def write(path, transform=None, scope="Whole current source", root=None):
    owner = root or args.repo
    original = (owner / path).read_text()
    code = transform(original) if transform else original
    if args.negative_sparse_settings and path.endswith("ExecutionRequestObservations.kt"):
        begin = code.index("            configured = event.copy(")
        end = code.index("\n            )", begin) + len("\n            )")
        code = code[:begin] + "            configured = event" + code[end:]
    (sources / Path(path).name).write_text(code)
    receipt["sources"].append({"path": path, "owner": str(owner), "revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=owner, text=True).strip(), "source_sha256": hashlib.sha256(original.encode()).hexdigest(), "compiled_sha256": hashlib.sha256(code.encode()).hexdigest(), "scope": scope})


def port(package, names):
    code = header(package) + "\n".join("typealias " + name + " = Unit" for name in names) + "\n"
    file = package.replace(".", "_") + "Ports.kt"
    (sources / file).write_text(code)
    receipt["ports"].append({"file": file, "code": code, "scope": "Opaque unused optional receipt types, never constructed"})


write(main + "accounting/ExecutionRequestObservations.kt")
write(main + "context/ExecutionRequestDetails.kt")
write(test + "accounting/ExecutionRequestObservationsTest.kt")
write(main + "context/RequestAdmission.kt", lambda value: header("context") + between(value, "@Serializable\nenum class CapacityProvenance", "/** Holds the actual admitted bytes."), "Exact capacity/runtime/measurement/admission DTO declarations; admission engine excluded")
write(main + "context/PromptBudgetReceipt.kt", lambda value: header("context") + between(value, "@Serializable\ndata class PromptBudgetComponent", "/** Attribute the final serializer envelope"), "Exact budget DTO and explanation; capture engine excluded")
write(main + "context/RequestRejectionReceipt.kt", lambda value: header("context") + between(value, "@Serializable\ndata class RequestRejectionReceipt", "    internal companion object") + "}\n", "Exact rejection DTO and validity predicate; capture excluded", args.rejections_repo)
write(main + "context/RequestCapacityException.kt", lambda value: header("context") + "internal object RequestCapacityException {\n" + line(value, "val CODES =") + "\n}\n", "Exact capacity rejection vocabulary")
write(main + "agent/AgentContracts.kt", lambda value: header("agent") + line(value, "enum class ProviderUsagePhase") + "\nsealed interface ProviderEvent {\n" + line(value, "data class TextDelta(") + "\n" + line(value, "data class Notice(") + "\n" + between(value, "    data class Usage(", "    // GatewayProgressUpdate") + line(value, "data object Completed") + "\n}\n", "Exact TextDelta/Notice/Usage/RequestConfigured/Completed declarations; unrelated event variants excluded")
write(main + "diagnostics/OutputFingerprint.kt", lambda value: value[:value.index("private val modelIdentifier")], "Exact output lineage DTO/enums only")
write(main + "network/ProviderReportedCharge.kt")
write(main + "network/ProviderServingRouteEvidence.kt")
write(main + "network/ProviderRequestIdentity.kt")
write(main + "agent/TaskObjectiveLineage.kt", lambda value: header("agent") + "import java.security.MessageDigest\n" + between(value, "data class TaskObjectiveLineage(", "/** Inherits only explicit accepted exclusions;"), "Exact lineage value, acceptance and receipt owner; task exclusion/dispatch scope omitted")
unused_tool_result = header("agent") + "data class AgentToolResult(val executionReceipt: JsonObject? = null)\n"
(sources / "UnusedToolResult.kt").write_text(unused_tool_result)
receipt["ports"].append({"file": "UnusedToolResult.kt", "code": unused_tool_result, "scope": "Unused tool-result shape for lineage attachment; no tool attachment executed"})
port("context", ["ReasoningDecision", "RequestDeadlineReceipt", "PreparedTurnReceipt", "ServingTokenMeasurement", "ProviderTokenCalibrationEvidence"])
port("research.delivery", ["ResearchDeliveryReceipt"])
port("network", ["ReasoningControlReceipt", "ProviderResponseTiming"])
port("dto.openai.response", ["GatewayGenerationTiming", "GatewayDeliveryTiming"])
port("localruntime", ["LocalAdmissionReceipt"])
jars = sorted(path for path in args.tools.glob("*.jar") if path.name not in ("ktlint.jar", "kotlin-build-tools-api-2.4.20.jar", "kotlin-daemon-embeddable-2.4.20.jar"))
classpath = ":".join(str(path.resolve()) for path in jars)
command = ["java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(args.out / "tests.jar")] + list(map(str, sorted(sources.glob("*.kt"))))
compiled = subprocess.run(command, capture_output=True, text=True)
(args.out / "compile.log").write_text(compiled.stdout + compiled.stderr)
receipt["compile_command"], receipt["compile_exit"] = command, compiled.returncode
receipt["dependencies"] = [{"artifact": jar.name, "sha256": hashlib.sha256(jar.read_bytes()).hexdigest()} for jar in jars]
if compiled.returncode:
    tested = None
    print(compiled.stdout + compiled.stderr)
else:
    command = ["java", "-Xmx256m", "-cp", str(args.out / "tests.jar") + ":" + classpath, "org.junit.runner.JUnitCore", "dev.chungjungsoo.gptmobile.data.accounting.ExecutionRequestObservationsTest"]
    tested = subprocess.run(command, capture_output=True, text=True)
    receipt["test_command"] = command
    print(tested.stdout + tested.stderr)
receipt["test_exit"] = tested.returncode if tested else None
receipt["negative_control_detected"] = bool(args.negative_sparse_settings and tested and tested.returncode != 0)
(args.out / "junit.log").write_text(tested.stdout + tested.stderr if tested else "NOT RUN: compilation failed\n")
(args.out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
raise SystemExit(compiled.returncode or (0 if args.negative_sparse_settings and receipt["negative_control_detected"] else 1 if args.negative_sparse_settings else tested.returncode))

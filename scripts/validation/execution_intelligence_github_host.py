#!/usr/bin/env python3
"""Run hash-bound status, source-location, capability, health and phase behavior tests.

Whole pure Kotlin owners compile where possible. Large Android-coupled owners
contribute exact complete declarations, with their source hashes retained; no
tested method is copied into a behavioral substitute. This does not exercise
HTTP transport, Android persistence, the full review scheduler or live CI.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--dependencies", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--archive-replay", action="store_true", help="Also replay the archived task states through real owners with declared decision persistence/DTO ports")
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
out = args.out.resolve()
source = out / "sources"
source.mkdir(parents=True, exist_ok=True)
for old in source.glob("*.kt"):
    old.unlink()
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
test_base = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/"
manifest = {"scope": __doc__, "whole_files": {}, "declarations": {}, "ports": []}


def digest(value):
    return hashlib.sha256(value).hexdigest()


def read(path):
    return (root / path).read_text()


def block(value, marker):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*', lambda match: "".join("\n" if char == "\n" else " " for char in match[0]), value)
    start = value.index(marker)
    at, parens, brackets = start, 0, 0
    while at < len(value):
        char = masked[at]
        parens += (char == "(") - (char == ")")
        brackets += (char == "[") - (char == "]")
        if char == "{" and parens == 0 and brackets == 0:
            break
        at += 1
    end, depth = at + 1, 1
    while depth:
        depth += (masked[end] == "{") - (masked[end] == "}")
        end += 1
    return value[start:end]


def line(value, marker):
    found = [row for row in value.splitlines() if marker in row]
    assert len(found) == 1, (marker, len(found))
    return found[0]


def whole(path):
    value = read(path)
    (source / Path(path).name).write_text(value)
    manifest["whole_files"][path] = digest(value.encode())


def owner(name, declarations, package="github", imports=""):
    path = base + package.replace(".", "/") + "/" + name + ".kt"
    original = read(path)
    selected = [part(original) for part in declarations]
    text = "package dev.chungjungsoo.gptmobile.data." + package + "\nimport kotlinx.serialization.json.*\n" + imports + "\ninternal object " + name + " {\n" + "\n".join(selected) + "\n}\n"
    (source / Path(path).name).write_text(text)
    manifest["declarations"][path] = {"source_sha256": digest(original.encode()), "compiled_sha256": digest(text.encode())}


for name in ["GitHubInventoryQuery", "GitHubPullRequestQuery", "GitHubHealthCheckSelection", "GitHubPullRequestHealth", "GitHubCheckSummary", "GitHubEvidencePhase"]:
    whole(base + "github/" + name + ".kt")
family_path = base + "github/GitHubOperationFamily.kt"
family_source = read(family_path)
family = "package dev.chungjungsoo.gptmobile.data.github\n" + family_source[family_source.index("internal fun String.githubOperationFamily"):family_source.index("internal fun String.isGatewayRepositoryTool")]
(source / "GitHubOperationFamily.kt").write_text(family)
manifest["declarations"][family_path] = {"source_sha256": digest(family_source.encode()), "compiled_sha256": digest(family.encode())}
owner("GitHubStatusEvidence", [
    lambda s: block(s, "    data class CheckInventory("),
    lambda s: line(s, "fun data(receipt:"),
    lambda s: block(s, "    private fun pageSize("),
    lambda s: block(s, "    fun fresh("),
    lambda s: s[s.index("    fun operation("):s.index("    fun changedCheckHead(")],
    lambda s: block(s, "    fun changedCheckHead("),
    lambda s: block(s, "    fun checks("),
    lambda s: block(s, "    fun checkBlocker("),
    lambda s: line(s, "private fun JsonObject.text("),
    lambda s: line(s, "private fun JsonObject.integer(")
], imports="import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool\n")
owner("GitHubEvidencePolicy", [lambda s: line(s, "const val MAX_AGE_MS =")])
owner("GitHubSemanticSummary", [lambda s: s[s.index("    internal fun data("):s.index("    private fun JsonObject.text(")]])
owner("GitHubOperationTool", [lambda s: line(s, "val names ="), lambda s: line(s, "fun operationName(")], package="agent.tool", imports="import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\n")
owner("GitHubReviewSourceHints", [lambda s: block(s, "    fun exactSourceLocations("), lambda s: line(s, "private fun JsonObject.number("), lambda s: line(s, "private fun JsonObject.text(")])
owner("GitHubReviewSourceQueue", [lambda s: block(s, "    fun hydrationRecipe("), lambda s: line(s, "private const val WINDOW_LINES =")])
owner("GitHubQualificationSummary", [lambda s: block(s, "    fun capabilityStates("), lambda s: line(s, "private fun JsonObject.text(")])
tests = ["GitHubExecutionStatusTest", "GitHubExactSourceLocationsTest", "GitHubCapabilityStateCountsTest", "GitHubPullRequestHealthTest", "GitHubEvidencePhaseTest"]
if args.archive_replay:
    # Reuse the existing decision boundary rather than introducing a parallel
    # decision implementation. The unused baseline-input stub is replaced by
    # the exact production declarations needed by the retained-state projection.
    fixtures = root / "scripts/validation/fixtures/github_decision_context"
    for path in sorted(fixtures.glob("*.kt")):
        original = path.read_text()
        compiled = original
        if path.name == "GitHubBoundary.kt":
            start = original.index("internal object GitHubReviewComparison {")
            end = original.index("internal fun GitHubChatDecision.notificationBinding()")
            compiled = original[:start] + original[end:]
        (source / path.name).write_text(compiled)
        manifest["ports"].append({"path": str(path.relative_to(root)), "source_sha256": digest(original.encode()), "compiled_sha256": digest(compiled.encode())})
    for name in ["GitHubDecisionResolution", "GitHubChatDecisions"]:
        whole(base + "github/" + name + ".kt")
    whole(base + "agent/tool/GitHubDecisionTool.kt")
    context_path = base + "agent/ToolRunContext.kt"
    context = read(context_path)
    selected = context.split("fun AgentTool.withRunContext(", 1)[0]
    (source / "ToolRunContext.kt").write_text(selected)
    manifest["declarations"][context_path] = {"source_sha256": digest(context.encode()), "compiled_sha256": digest(selected.encode())}
    owner("GitHubReviewComparison", [
        lambda s: line(s, "private val sha ="),
        lambda s: line(s, "private val literalRef ="),
        lambda s: line(s, "fun acceptsBaselineInput("),
        lambda s: s[s.index("    private val resolutionFailureCodes ="):s.index("    const val CORE_INSTRUCTION =")],
        lambda s: line(s, "data class Plan("),
        lambda s: block(s, "    fun blockedFailure("),
        lambda s: block(s, "    fun resumableInventoryCheckpoint("),
        lambda s: line(s, "private fun JsonObject.text(")
    ], imports="import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent\n")
    owner("GitHubFailurePolicy", [lambda s: s[s.index("    val codes ="):s.index("    private val typedCode =")]])
    contracts_path = base + "agent/AgentContracts.kt"
    contracts = read(contracts_path)
    selected = "package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.JsonObject\nsealed interface ProviderEvent {\n" + contracts[contracts.index("    data class ToolCall("):contracts.index("    data class ToolResult(")] + "\n" + line(contracts, "data class Failed(") + "\n}\n"
    (source / "ProviderEvent.kt").write_text(selected)
    manifest["declarations"][contracts_path] = {"source_sha256": digest(contracts.encode()), "compiled_sha256": digest(selected.encode())}
    # Nullable DTO slots never acquire behavior in this replay. Constructors are
    # unavailable so a future test cannot accidentally exercise a fake provider.
    ports = {
        "UnusedAgentTypes.kt": "package dev.chungjungsoo.gptmobile.data.agent\nclass ProviderToolInvocation private constructor()\nclass ProviderWireEvidence private constructor()\nclass ProgressDeadlineOutcome private constructor()\n",
        "UnusedNetworkTypes.kt": "package dev.chungjungsoo.gptmobile.data.network\nclass ProviderLimitDecision private constructor()\n"
    }
    for name, value in ports.items():
        (source / name).write_text(value)
        manifest["ports"].append({"name": name, "compiled_sha256": digest(value.encode()), "scope": "Uninstantiable nullable transport type only"})
    tests += ["GitHubArchivedExecutionReplayTest"]
    manifest["archive_replay_scope"] = "Source-owner transition replay with generated IDs preserving archived counts. Actual capability/status/source helpers, whole decision tool/store owner with in-memory persistence and DTO ports, exact blockedFailure declaration. The retained cancelled checkpoint is supplied at the projection boundary. No full ReviewComparison planner, AgentRunner, provider, Android process, live GitHub, full archive parser or source file read is executed."
for name in tests:
    whole(test_base + name + ".kt")
names = ["kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10", "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0", "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0", "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"]
jars = [args.dependencies.resolve() / (name + ".jar") for name in names]
plugin = args.dependencies.resolve() / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar"
pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
for jar in jars + [plugin]:
    if digest(jar.read_bytes()) != pins[jar.name]:
        raise SystemExit("Dependency hash mismatch: " + jar.name)
cp = ":".join(map(str, jars))
command = ["java", "-Xmx512m", "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "21", "-classpath", cp, "-Xplugin=" + str(plugin), "-d", str(out / "tests.jar")] + [str(path) for path in sorted(source.glob("*.kt"))]
result = subprocess.run(command, text=True, capture_output=True)
(out / "compile.log").write_text(result.stdout + result.stderr)
manifest["compile_exit"] = result.returncode
print(result.stdout + result.stderr, flush=True)
if result.returncode == 0:
    result = subprocess.run(["java", "-ea", "-Xmx256m", "-cp", str(out / "tests.jar") + ":" + cp, "org.junit.runner.JUnitCore"] + ["dev.chungjungsoo.gptmobile.data.github." + name for name in tests], text=True, capture_output=True)
    (out / "junit.log").write_text(result.stdout + result.stderr)
    manifest["junit_exit"] = result.returncode
    print(result.stdout + result.stderr, flush=True)
manifest["source_revision"] = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
manifest["dependencies"] = {jar.name: digest(jar.read_bytes()) for jar in jars + [plugin]}
manifest["compiled_sources"] = {path.name: digest(path.read_bytes()) for path in source.glob("*.kt")}
manifest["test_cases"] = {name: re.findall(r"@Test\s+fun (\w+)\(", read(test_base + name + ".kt")) for name in tests}
manifest["runner_sha256"] = digest(Path(__file__).read_bytes())
(out / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
raise SystemExit(result.returncode)

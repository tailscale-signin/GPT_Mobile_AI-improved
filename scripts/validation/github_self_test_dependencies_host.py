#!/usr/bin/env python3
"""Execute real self-test read planners with current native schemas and validators.

Compiles both complete read owners, their scope/identity selectors, native schema
definitions, action admission and JSON-schema validation. Unrelated graph,
fixture, CI and repository lifecycle branches have guarded ports and cannot be
exercised by these fixtures. Android persistence, transport and full checklist
reporting remain separate qualification; the blocker-report test is excluded.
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
parser.add_argument("--baseline", action="store_true")
parser.add_argument("--sources-only", action="store_true", help="Generate hash-bound declarations for another focused host runner without compiling or running tests")
args = parser.parse_args()
root, output = args.repo.resolve(), args.out.resolve()
source = output / "sources"
source.mkdir(parents=True, exist_ok=True)
for old in source.glob("*.kt"):
    old.unlink()
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestReadDependenciesTest.kt"
manifest = {"scope": __doc__, "baseline": args.baseline, "whole_files": {}, "declaration_slices": {}, "ports": {}}


def digest(value):
    return hashlib.sha256(value).hexdigest()


def read(path):
    return subprocess.check_output(["git", "show", "HEAD:" + path], cwd=root).decode() if args.baseline and path.startswith(base) else (root / path).read_text()


def header(package):
    return "package dev.chungjungsoo.gptmobile.data." + package + "\nimport kotlinx.serialization.json.*\n"


def between(value, first, last):
    return value[value.index(first):value.index(last, value.index(first))]


def line(value, marker):
    rows = [row for row in value.splitlines() if marker in row]
    assert len(rows) == 1, (marker, len(rows))
    return rows[0]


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


def whole(path):
    value = read(path)
    (source / Path(path).name).write_text(value)
    manifest["whole_files"][path] = digest(value.encode())


def partial(path, value):
    (source / Path(path).name).write_text(value)
    manifest["declaration_slices"][path] = {"source_sha256": digest(read(path).encode()), "compiled_sha256": digest(value.encode())}


def obj(package, name, declarations, imports=""):
    path = base + package.replace(".", "/") + "/" + name + ".kt"
    value = read(path)
    code = header(package) + imports + "\ninternal object " + name + " {\n" + "\n".join(part(value) for part in declarations) + "\n}\n"
    partial(path, code)


for name in [
    "github/GitHubSelfTestReads", "github/GitHubSelfTestPullReads", "github/GitHubSelfTestPrerequisites",
    "github/GitHubInventoryObservation", "github/GitHubActionIdentity", "github/GitHubOperationFamily",
    "github/GitHubEvidenceOrigin", "github/GitHubRepositoryInput", "github/GitHubWorkflowSelector",
    "github/GitHubPullRequestQuery", "github/GitHubRequestMaterial", "github/GitHubIssueIntent", "github/GitHubChecklistScope",
    "github/GitHubInspectionPlan", "github/GitHubRepresentativeScope", "github/GitHubCapabilityRequest",
    "agent/GitHubActionSchema", "agent/tool/GitHubOperationArguments", "agent/CompiledToolContract",
    "agent/ToolContractFingerprint", "agent/ReplayUtf8", "agent/ReplayJsonBytes", "context/ToolSchemaDocumentation"
]:
    whole(base + name + ".kt")
whole(test)
existing_test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestPullReadsTest.kt"
existing_value = read(existing_test)
excluded_preparation_test = "unheadedRecoveryUsesTheExistingPreparationAcquisitionReserve"
partial(existing_test, existing_value.replace(block(existing_value, "    @Test fun " + excluded_preparation_test + "()"), ""))

contracts = base + "agent/AgentContracts.kt"
value = read(contracts)
partial(contracts, header("agent") + between(value, "data class AgentToolWorkflowLink(", "data class AgentToolResult(") +
        "sealed interface ProviderEvent {\n" + between(value, "    data class ToolCall(", "    data class ToolResult(") + "\n}\n")
path = base + "agent/AgentContractValidation.kt"
partial(path, header("agent") + block(read(path), "data class AgentContractVersion("))
obj("agent", "ToolArgumentValidator", [lambda s: line(s, "fun errors(arguments:"), lambda s: between(s, "    private fun validate(", "\n}")])
obj("github", "GitHubEvidenceBook", [lambda s: line(s, "fun digest(value:")], "import dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\n")
obj("github", "GitHubInventoryQuery", [lambda s: between(s, "    private val fullSha =", "    /** These endpoints")], "import java.util.Locale\n")
obj("github", "GitHubTaskContinuity", [lambda s: line(s, "private val workspaceHeader ="), lambda s: line(s, "fun request(text:"), lambda s: line(s, "fun offlineEvidence(")])
# Scope selection must use the same request projection and explicit PR selector as the live planner.
obj("github", "GitHubReviewComparison", [
    lambda s: between(s, "    private val baselineSelector =", "    private val resolutionFailureCodes ="),
    lambda s: block(s, "private fun request(task:"),
    lambda s: between(s, "    private enum class PullSelector", "    fun matches(task:")
])
obj("github", "GitHubRequestCompletion", [
    lambda s: line(s, "private const val POLITE ="), lambda s: line(s, "private val advisoryReview ="),
    lambda s: block(s, "fun intentText("), lambda s: line(s, "private fun reviewIntent(")
])
obj("github", "GitHubIntegrationRunContext", [
    lambda s: line(s, "const val SCHEMA ="), lambda s: line(s, "private val sha ="),
    lambda s: between(s, "    fun valid(context:", "    fun snapshot("),
    lambda s: line(s, "private fun JsonObject.text("), lambda s: line(s, "private fun digest(")
], "import java.security.MessageDigest\n")
path = base + "github/GitHubIntegrationExecutionMode.kt"
value = read(path)
partial(path, header("github") + between(value, "internal enum class GitHubIntegrationExecutionMode", "    /** The native LiteRT") + line(value, "fun prompt(task:") + "\n    companion object {\n" + block(value, "fun from(task:") + "\n    }\n}\n")
path = base + "github/GitHubIntegrationTestMode.kt"
partial(path, header("github") + between(read(path), "internal enum class GitHubIntegrationTestMode", "        /** Called only when accepting") + "\n}\n}\n")
obj("github", "GitHubPaginationConformance", [lambda s: block(s, "fun collection("), lambda s: line(s, "private fun JsonObject.text(")])
obj("github", "GitHubCollaboration", [lambda s: between(s, "    val prActions =", "    suspend fun execute(")])
obj("github", "GitHubIssueManagement", [lambda s: between(s, "    val nativeActions =", "    suspend fun execute("), lambda s: s[s.index("    private fun JsonObject.positive("):s.rindex("}")]], "import java.time.Instant\n")
obj("github", "GitHubCiFixture", [lambda s: "\n".join(line(s, marker) for marker in ["const val PATH =", "const val DEFINITION_SHA256 =", "const val DEFINITION_BLOB_SHA ="]), lambda s: block(s, "fun planSchema()")])
obj("github", "GitHubOwnedFixtures", [lambda s: line(s, "const val PLAN =")])
obj("github", "GitHubInspection", [lambda s: line(s, "val actions ="), lambda s: line(s, "val issueSearchQualifier =")])
obj("github", "GitHubSearchArguments", [lambda s: line(s, "const val DEFAULT_NEW_BLOBS =")])
obj("github", "GitHubBoundedCheckWait", [lambda s: line(s, "const val MAX_SECONDS ="), lambda s: line(s, "const val CHECKLIST_SECONDS =")])
obj("github", "GitHubRepositoryLifecycle", [lambda s: line(s, "val writes ="), lambda s: line(s, "val actions =")])
obj("agent.tool", "GitHubSavedEvidenceQuery", [lambda s: line(s, "private const val MAX_POINTER_CHARACTERS ="), lambda s: between(s, "    fun schema()", "    fun execute(")])
obj("agent.tool", "GitHubResultViews", [lambda s: line(s, "val QUERY_OPERATIONS =")])
obj("agent.tool", "GitHubOperationTool", [lambda s: line(s, "val names ="), lambda s: line(s, "fun operationName("), lambda s: block(s, "private fun searchAction("), lambda s: block(s, "fun nativeArguments("), lambda s: block(s, "fun definition(")], "import dev.chungjungsoo.gptmobile.data.agent.*\nimport dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\n")
whole(base + "github/RepositoryGraphOperationCatalog.kt")
obj("permissions", "GitHubAuthorizationBoundary", [lambda s: between(s, "    fun isReplayableRead(", "    /** A staged draft")])
path = base + "github/GitHubWorkspaceClient.kt"
value = read(path)
partial(path, header("github") + "import java.net.URLEncoder\nimport java.nio.charset.StandardCharsets\n" + block(value, "data class GitHubRepositoryContext(") + "\ninternal object GitHubWorkspaceClient {\n" + between(value, "        val readActions =", "        val writeActions =") + line(value, "fun segment(") + "\n" + block(value, "fun filePath(") + "\n}\n")
path = base + "github/GatewayAgentWorkspace.kt"
partial(path, header("github") + line(read(path), "internal fun String.isWorkspacePath()") + "\n")
path = base + "github/GitHubTestChecklist.kt"
value = read(path)
partial(path, header("github") + "internal object GitHubTestChecklist {\n" + between(value, "    internal fun requiresLiveTransport(", "    private fun readOnly(") +
        "fun integration(task: String): Boolean { check(task.isBlank()) { \"Unmarked integration acceptance is not exercised by this host scope\" }; return false }\n" +
        "fun rows(receipts: Map<String, JsonObject>, tools: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>, task: String): JsonArray = error(\"Full checklist reporting requires canonical CI\")\n}\n")
manifest["declaration_slices"][path]["ports"] = {
    "integration": "Only a blank unmarked task is accepted; bounded integration fixtures use the real GitHubIntegrationTestMode parser.",
    "rows": "Always throws; full checklist reporting is not executed by this host runner."
}

ports = {
    "UnusedAgentTypes.kt": header("agent") + "class ProviderToolInvocation\nclass ProviderWireEvidence\n",
    "UnrelatedPlannerBranches.kt": header("github") + """
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
internal object GitHubSelfTestFixtures {
    fun retiredReadPredicate(receipts: Map<String, JsonObject>): (JsonObject) -> Boolean {
        check(receipts.values.none { it.toString().contains("fixture_plan") }) { "Fixture lifecycle is outside this regression scope" }
        return { false }
    }
}
internal object GitHubPolicyReadRecovery {
    fun next(tools: List<AgentToolDefinition>, receipts: List<JsonObject>): ProviderEvent.ToolCall? {
        check(receipts.none { it["policy_read_recovery"] != null }) { "Policy recovery is outside this regression scope" }
        return null
    }
}
internal object GitHubSelfTestGraph {
    fun available(tools: List<AgentToolDefinition>, receipts: List<JsonObject>, bounded: Boolean = false): List<ProviderEvent.ToolCall> {
        check(tools.none { it.name.githubOperationFamily() == "repository_graph" }) { "Graph planning is outside this regression scope" }
        return emptyList()
    }
}
internal object GitHubSelfTestWorkflowJobs {
    data class Selection(val job: JsonObject? = null, val nextRun: JsonObject? = null, val runs: List<JsonObject> = emptyList(), val metadataJob: JsonObject? = job)
    fun select(receipts: List<JsonObject>, head: JsonPrimitive?): Selection {
        check(receipts.none { (it["tool"] as? JsonPrimitive)?.content?.githubOperationFamily() == "github_ci" }) { "CI dependency selection is outside this regression scope" }
        return Selection()
    }
    fun needsJobDependency(tools: List<AgentToolDefinition>, receipts: List<JsonObject>): Boolean {
        check(tools.none { it.name.githubOperationFamily() == "github_ci" }) { "CI dependency planning is outside this regression scope" }
        return false
    }
}
internal object GitHubRepositoryReadiness {
    data class Read(val arguments: JsonObject)
    fun read(action: String, tools: List<AgentToolDefinition>, receipts: List<JsonObject>): Read? {
        check(tools.none { it.name.githubOperationFamily() == "github_repository" }) { "Repository lifecycle is outside this regression scope" }
        return null
    }
}
""",
    "CopilotCreationBoundary.kt": header("github") + "internal object GitHubCopilotTasks {\n" +
        line(read(base + "github/GitHubCopilotTasks.kt"), "val reads =") + "\n" +
        line(read(base + "github/GitHubCopilotTasks.kt"), "val writes =") + "\n" +
        line(read(base + "github/GitHubCopilotTasks.kt"), "val actions =") + "\n" +
        "fun creationBody(args: JsonObject): JsonObject = error(\"Copilot writes are outside this regression scope\")\n}\n"
}
for name, value in ports.items():
    (source / name).write_text(value)
    manifest["ports"][name] = {"sha256": digest(value.encode()), "scope": "Guarded unrelated boundaries; they do not qualify those production branches."}

methods = [
    "retainedInventoriesSkipUnusableRowsAndPreferOpenIssuesAcrossPages",
    "opaqueTaskSelectorNeedsUsableIdentityOnTheSameConnection",
    "inspectedPullCanAcquireEveryReadOnTheSameConnectionsFullFacade",
    "sameConnectionHeaderCanAdvanceAnInspectedPullWithoutAcceptingForeignEvidence",
    "fullFacadeFailureUsesTheInspectedFreshHeadOnceWithoutChangingInvocationIdentity",
    "milestoneInventoryNeedsNoIssueAndDetailUsesOnlyItsOwnObservedNumber",
    "issueDependenciesUseAnObservedIssueAndCannotSubstituteAPullRequest"
]
runner = """import org.junit.runner.JUnitCore
import org.junit.runner.Request
fun main() {
    var failed = 0
    var executed = 0
    for (method in METHODS) {
        val result = JUnitCore().run(Request.method(dev.chungjungsoo.gptmobile.data.github.GitHubSelfTestReadDependenciesTest::class.java, method))
        executed += result.runCount
        failed += result.failureCount
        result.failures.forEach { println(it.trace) }
    }
    val existing = JUnitCore().run(dev.chungjungsoo.gptmobile.data.github.GitHubSelfTestPullReadsTest::class.java)
    executed += existing.runCount
    failed += existing.failureCount
    existing.failures.forEach { println(it.trace) }
    println("Executed $executed cases; failures=$failed")
    if (executed != 23 || failed != 0) kotlin.system.exitProcess(1)
}
""".replace("METHODS", "listOf(" + ",".join(json.dumps(name) for name in methods) + ")")
(source / "DependencyRegressionRunner.kt").write_text(runner)
manifest["test_cases"] = {"GitHubSelfTestReadDependenciesTest": methods, "GitHubSelfTestPullReadsTest": [name for name in re.findall(r"@Test fun (\w+)\(", existing_value) if name != excluded_preparation_test]}
manifest["excluded_tests"] = {
    "missingMilestoneSelectorHasItsOwnPrerequisite": "Full checklist reporting is not compiled in this host scope; included in canonical JUnit CI.",
    excluded_preparation_test: "Broader integration preparation and budget owners are not compiled in this host scope; the unmodified test remains in canonical JUnit CI."
}
manifest["source_revision"] = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
manifest["runner_sha256"] = digest(Path(__file__).read_bytes())
pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
names = ["kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10", "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0", "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0", "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"]
jars = [args.dependencies / (name + ".jar") for name in names]
for jar in jars:
    if digest(jar.read_bytes()) != pins[jar.name]:
        raise SystemExit("Dependency hash mismatch: " + jar.name)
manifest["dependencies"] = {jar.name: pins[jar.name] for jar in jars}
classpath = ":".join(map(str, jars))
if args.sources_only:
    manifest["source_generation_only"] = True
    (output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print("Generated verified source declarations without executing tests")
    raise SystemExit(0)
compiled = subprocess.run(["java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", classpath, "-d", str(output / "tests.jar"), *map(str, sorted(source.glob("*.kt")))], capture_output=True, text=True, timeout=240)
(output / "compile.log").write_text(compiled.stdout + compiled.stderr)
manifest["compile_exit"] = compiled.returncode
if compiled.returncode:
    print(compiled.stdout + compiled.stderr)
    (output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
    raise SystemExit(compiled.returncode)
tested = subprocess.run(["java", "-Xmx256m", "-cp", str(output / "tests.jar") + ":" + classpath, "DependencyRegressionRunnerKt"], capture_output=True, text=True, timeout=60)
(output / "junit.log").write_text(tested.stdout + tested.stderr)
manifest["test_exit"] = tested.returncode
summary = re.search(r"Executed (\d+) cases; failures=(\d+)", tested.stdout)
if summary:
    manifest["executed"] = int(summary[1])
    manifest["failures"] = int(summary[2])
    manifest["passed"] = manifest["executed"] - manifest["failures"]
(output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
print(tested.stdout + tested.stderr)
raise SystemExit(tested.returncode)

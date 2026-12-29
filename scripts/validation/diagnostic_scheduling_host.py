#!/usr/bin/env python3
"""Exercise audit scheduling, bounded graph/source qualification and frozen scope policies.

Uses hash-bound native schema/authorization declarations from the read-planner
host preparation. The scheduler, transport recovery, receipt ledger and incident
projection compile whole. Graph preparation and read planners execute whole. Pagination fixtures supply exact issued
recipes; cursor persistence, Android dispatch and fixture cleanup are not exercised.
Compiler and executed-test proof remain separate from graph qualification.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--dependencies", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--baseline-revision", help="Compile only the scheduler owner from this immutable SHA against the current regression tests")
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
output = args.out.resolve()
output.mkdir(parents=True, exist_ok=True)
source = output / "sources"
source.mkdir(exist_ok=True)
for old in source.glob("*.kt"):
    old.unlink()
if args.baseline_revision and not re.fullmatch(r"[a-f0-9]{40}", args.baseline_revision):
    parser.error("--baseline-revision requires an immutable 40-character SHA")
generated = output / "native-declarations"
subprocess.run([
    sys.executable, str(root / "scripts/validation/github_self_test_dependencies_host.py"),
    "--repo", str(root), "--dependencies", str(args.dependencies.resolve()),
    "--out", str(generated), "--sources-only"
], check=True)
for path in (generated / "sources").glob("*.kt"):
    if not path.name.endswith(("Test.kt", "Runner.kt")):
        shutil.copyfile(path, source / path.name)


def digest(value):
    return hashlib.sha256(value).hexdigest()


base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/"
owners = [base + name + ".kt" for name in (
    "GitHubChecklistSchedule", "GitHubReadFrontier", "GitHubEvidencePhase", "GitHubTransportRecovery", "GitHubReceiptLedger",
    "GitHubConformanceAdmissionDiagnostics", "GitHubIntegrationBudgetView", "GitHubRepresentativeScope", "GitHubRetainedProofRecovery", "GitHubSelfTestGraph", "GitHubCriterionBlocker", "GitHubSelfTestWorkflowJobs", "GitHubObservedWorkflowRuns"
)] + ["app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/" + name + ".kt" for name in (
    "GitHubChecklistGraphScheduleTest", "GitHubChecklistScheduleTest", "GitHubChecklistCompositeBudgetTest", "GitHubDiagnosticScopeTest", "GitHubOperativeBudgetCeilingsTest", "GitHubSelfTestGraphTest", "GitHubSelfTestWorkflowJobsTest", "GitHubSelfTestReadDependenciesTest"
)]
manifest = {
    "scope": __doc__,
    "source_revision": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
    "baseline_scheduler_revision": args.baseline_revision,
    "whole_files": {},
    "declaration_slices": {},
    "boundary_ports": {},
    "native_source_generation": json.loads((generated / "receipt.json").read_text()),
    "not_run": ["Graph planner checkpoint gate", "Android dispatch", "Pagination", "Fixture cleanup", "Full Android build"]
}
for path in owners:
    value = subprocess.check_output(["git", "show", args.baseline_revision + ":" + path], cwd=root) if args.baseline_revision and path == base + "GitHubChecklistSchedule.kt" else (root / path).read_bytes()
    (source / Path(path).name).write_bytes(value)
    manifest["whole_files"][path] = digest(value)

# Keep scheduler timing and cancellation intact without writing Android logs.
(source / "HostDiagnostics.kt").write_text("""package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder {
    fun record(tag: String, message: String) {
        check(tag == "GitHubEvidencePhase" && message.isNotEmpty())
    }
}
""")
manifest["boundary_ports"]["HostDiagnostics.kt"] = {"scope": "Android log output only, scheduler timing executes unchanged"}

# Compile the exact canonical correction and cursor parser against native schemas.
def kotlin_block(value, marker):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|/\*.*?\*/|//[^\n]*', lambda match: "".join("\n" if char == "\n" else " " for char in match[0]), value)
    start = value.index(marker)
    begin = masked.index("{", start)
    end, depth = begin + 1, 1
    while depth:
        depth += (masked[end] == "{") - (masked[end] == "}")
        end += 1
    return value[start:end]

validator_path = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentValidator.kt"
validator = (root / validator_path).read_text()
path = source / "ToolArgumentValidator.kt"
value = path.read_text()
value = value[:value.rfind("}")] + kotlin_block(validator, "    internal fun canonicalSavedViewCorrection(") + "\n}\n"
path.write_text(value)
manifest["declaration_slices"][validator_path] = {"source_sha256": digest(validator.encode()), "compiled_sha256": digest(value.encode())}
cursor_path = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubSavedReadProgress.kt"
cursor = (root / cursor_path).read_text()
value = "package dev.chungjungsoo.gptmobile.data.agent\ninternal object GitHubSavedReadProgress {\n" + next(line for line in cursor.splitlines() if "data class Cursor(" in line) + "\n" + kotlin_block(cursor, "        fun cursor(value: String)") + "\n}\n"
(source / "GitHubSavedReadProgress.kt").write_text(value)
manifest["declaration_slices"][cursor_path] = {"source_sha256": digest(cursor.encode()), "compiled_sha256": digest(value.encode())}
for path in ("app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairState.kt", "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/ToolArgumentRepairStateTest.kt", "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/CanonicalSavedCursorCorrectionTest.kt"):
    value = (root / path).read_bytes()
    (source / Path(path).name).write_bytes(value)
    manifest["whole_files"][path] = digest(value)

# Execute the unchanged checks branch and paging guards with deterministic HTTP bodies.
client_path = base + "GitHubWorkspaceClient.kt"
client = (root / client_path).read_text()
branch = kotlin_block(client, '            "get_commit_status_summary" ->')
paging_start = client.index('        val page = field("page")')
paging_end = client.index('        val pagination =', paging_start)
paging = client[paging_start:paging_end]
fixture_path = "scripts/validation/fixtures/diagnostic_scheduling/GitHubCheckSummaryPageFixture.kt"
fixture = (root / fixture_path).read_text()
compiled = fixture.replace("        // VALIDATED_PAGING_FROM_PRODUCTION", paging.rstrip()).replace("            // CHECK_SUMMARY_BODY_FROM_PRODUCTION", branch)
branch_imports = {
    "import kotlinx.serialization.json.JsonArray", "import kotlinx.serialization.json.JsonNull",
    "import kotlinx.serialization.json.buildJsonObject", "import kotlinx.serialization.json.intOrNull",
    "import kotlinx.serialization.json.put"
}
for declaration in branch_imports:
    if declaration not in client.splitlines():
        raise SystemExit("Production branch import moved: " + declaration)
missing_imports = sorted(branch_imports.difference(compiled.splitlines()))
compiled = compiled.replace("package dev.chungjungsoo.gptmobile.data.github\n", "package dev.chungjungsoo.gptmobile.data.github\n\n" + "\n".join(missing_imports) + "\n", 1)
(source / "GitHubCheckSummaryPageFixture.kt").write_text(compiled)
manifest["declaration_slices"][client_path] = {"source_sha256": digest(client.encode()), "branch_sha256": digest(branch.encode()), "paging_sha256": digest(paging.encode()), "compiled_fixture_sha256": digest(compiled.encode())}
manifest["boundary_ports"][fixture_path] = {"sha256": digest(fixture.encode()), "scope": "Deterministic read-only HTTP bodies; endpoint branch and pagination guards execute production source"}
summary = base + "GitHubCheckSummary.kt"
value = (root / summary).read_bytes()
(source / "GitHubCheckSummary.kt").write_bytes(value)
manifest["whole_files"][summary] = digest(value)

# Terminal policy executes whole; unused provider/network/context DTOs remain inert ports.
stop_owner = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubIntegrationFinalization.kt"
stop_test = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubIntegrationStopReasonTest.kt"
for path in (stop_owner, stop_test):
    value = (root / path).read_bytes()
    (source / Path(path).name).write_bytes(value)
    manifest["whole_files"][path] = digest(value)
contracts_path = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentContracts.kt"
failed = next(line for line in (root / contracts_path).read_text().splitlines() if "data class Failed(" in line)
path = source / "AgentContracts.kt"
path.write_text(path.read_text().replace("sealed interface ProviderEvent {", "sealed interface ProviderEvent {\n" + failed))
(source / "TerminalPolicyPorts.kt").write_text("""package dev.chungjungsoo.gptmobile.data.agent
class ProgressDeadlineOutcome
class AgentRunLimits(val contextTokens: Int, val initialContextTokens: Int, val finalResponseReserveTokens: Int, val githubTask: Boolean, val combined: Any? = null)
""")
(source / "TerminalNetworkPort.kt").write_text("package dev.chungjungsoo.gptmobile.data.network\nclass ProviderLimitDecision\n")
(source / "TerminalContextPort.kt").write_text("package dev.chungjungsoo.gptmobile.data.context\nobject RequestAdmission { fun estimateSafety(tokens: Long): Long = error(\"Context measurement is outside terminal policy fixture\") }\n")


# Saved graph jobs exercise the real stop decision with an explicit checkpoint.
# Rendering a report, constructing the checkpoint, and classifying prose criteria
# require the full acceptance owner and must not silently run through host doubles.
def report_slice(name, select):
    path = base + name + ".kt"
    original = (root / path).read_text()
    compiled = select(original)
    (source / (name + ".kt")).write_text(compiled)
    manifest["declaration_slices"][path] = {"source_sha256": digest(original.encode()), "compiled_sha256": digest(compiled.encode())}


def object_slice(name, select, imports=""):
    header = "package dev.chungjungsoo.gptmobile.data.github\nimport kotlinx.serialization.json.*\n" + imports
    report_slice(name, lambda text: header + "internal object " + name + " {\n" + select(text) + "\n}\n")


def region(text, start, end):
    begin = text.index(start)
    return text[begin:text.index(end, begin)]


# The stop decision checks the canonical acceptance ledger before retiring a failure.
object_slice("GitHubAcceptanceWork", lambda text: "\n".join([
    kotlin_block(text, "    fun verifiedComplete(report:"),
    kotlin_block(text, "    private fun completedAcceptance(report:"),
    next(line for line in text.splitlines() if "private fun JsonObject.text(" in line)
]))
report_slice("GitHubIntegrationReport", lambda text:
    text[:text.index("    fun render(")] +
    region(text, "    fun resumableReads(", "    fun preferCompact(") +
    text[text.index("    private fun JsonObject.array("):])
object_slice("GitHubApprovalBinding", lambda text: region(text, "    internal fun dedupeKey(", "    private fun JsonObject.text("))
object_slice("GitHubFixturePatchConsent", lambda text: "\n".join(
    line for line in text.splitlines() if line.startswith(("    const val ", "    val sources ="))))
object_slice("GitHubRepositoryStateStore", lambda text: next(
    line for line in text.splitlines() if "fun digest(value: String)" in line), "import java.security.MessageDigest\n")
object_slice("GitHubAuthorizedCatalog", lambda text:
    next(line for line in text.splitlines() if "const val TOOL =" in line) + "\n" +
    region(text, "    fun required(tools:", "    private fun contractChange(") +
    next(line for line in text.splitlines() if "private fun JsonObject?.text(" in line),
    "import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition\n")
report_slice("GitHubPendingApproval", lambda text:
    text[:text.index("    fun waiting(exchanges:")] + text[text.index("    fun taskId(receipt:"):])
allowance = "core-domain/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/core/TaskCallAllowance.kt"
value = (root / allowance).read_bytes()
(source / Path(allowance).name).write_bytes(value)
manifest["whole_files"][allowance] = digest(value)

checklist = source / "GitHubTestChecklist.kt"
retained = checklist.read_text()
# Classify requests with the same production predicates as Android. Only the
# digest and answer policy are outside this host's request-intent boundary.
data = base.removesuffix("github/")
for path in (base + "GatewayIntegrationIntent.kt", data + "research/ResearchIntent.kt"):
    value = (root / path).read_bytes()
    (source / Path(path).name).write_bytes(value)
    manifest["whole_files"][path] = digest(value)
intent_path = data + "agent/CurrentRequestContract.kt"
intent = (root / intent_path).read_text()
intent_slice = (
    intent.splitlines()[0] + "\ninternal class CurrentRequestContract(val intent: String) {\n" +
    next(line for line in intent.splitlines() if "val conversational:" in line) + "\n" +
    region(intent, "    companion object {", "            return CurrentRequestContract(intent,") +
    "            return CurrentRequestContract(intent)\n        }\n    }\n}\n"
)
(source / Path(intent_path).name).write_text(intent_slice)
manifest["declaration_slices"][intent_path] = {
    "source_sha256": digest(intent.encode()), "compiled_sha256": digest(intent_slice.encode()),
    "scope": "Request intent and conversational predicate only"
}
object_slice("GitHubTaskCoverage", lambda text: region(text, "    private val testing =", "    /** A diagnostic turn"))
production = (root / (base + "GitHubTestChecklist.kt")).read_text()
marker = "fun integration(task: String)"
retained = retained.replace(kotlin_block(retained, marker), kotlin_block(production, marker))
ports = """
fun pendingPages(receipts: Map<String, JsonObject>): List<JsonObject> = receipts.values.flatMap(::issuedPages).filter { recipe ->
    receipts.values.none { it["tool"] == recipe["tool"] && it["arguments"] == recipe["arguments"] }
}
fun issuedPages(receipt: JsonObject): List<JsonObject> {
    if (receipt["trusted"] != kotlinx.serialization.json.JsonPrimitive(true)) return emptyList()
    val root = receipt["result"] as? JsonObject ?: return emptyList()
    return listOfNotNull(root["continuation_call"] as? JsonObject)
}
fun checkpoint(task: String, receipts: Map<String, JsonObject>, tools: List<dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition>, remaining: Int?): JsonObject =
    error("A saved report fixture must provide its checkpoint")
}
internal object GitHubAcceptanceDiagnostics {
    fun category(requirement: String): String = error("Prose acceptance classification requires canonical CI")
}
"""
conformance = kotlin_block(production, "    internal fun qualifiedConformanceStatuses(") + "\n\n"
conformance += kotlin_block(production, "    internal fun conformanceComplete(") + "\n\n"
conformance += next(line for line in production.splitlines() if "private fun JsonObject.text(" in line)
checklist.write_text(retained[:retained.rfind("}")] + conformance + ports)
budget_source = (root / (base + "GitHubChecklistBudget.kt")).read_text()
budget_port = """package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.*
import dev.chungjungsoo.gptmobile.core.TaskCallAllowance
internal object GitHubChecklistBudget {
    fun cleanupReserve(receipts: Map<String, JsonObject>): Int {
        check(receipts.values.none { it.toString().contains("fixture_plan") }) { "Fixture cleanup is outside this graph scheduling scope" }
        return 0
    }
""" + region(budget_source, "    fun remaining(", "    fun afterDeadline(") + next(
    line for line in budget_source.splitlines() if "private fun JsonObject.number(" in line) + "\n}\n"
(source / "GitHubChecklistBudget.kt").write_text(budget_port)
manifest["boundary_ports"].update({
    "GitHubTestChecklist.kt": {"source_sha256": digest(production.encode()), "sha256": digest(checklist.read_bytes()), "scope": "Exact transport and conformance checks, production task matching, fixture-issued pages and caller-provided checkpoints. No prose acceptance evaluation."},
    "GitHubChecklistBudget.kt": {"source_sha256": digest(budget_source.encode()), "sha256": digest(budget_port.encode()), "scope": "Current and retained allowances with a guarded no-fixture cleanup reserve"}
})

# Keep unrelated fixture/lifecycle ports, replace graph and CI planners with whole owners.
for fixture in source.glob("*.kt"):
    if fixture.name in {"GitHubSelfTestGraph.kt", "GitHubSelfTestWorkflowJobs.kt"}:
        continue
    value = fixture.read_text()
    for name in ("GitHubSelfTestGraph", "GitHubSelfTestWorkflowJobs"):
        marker = "internal object " + name + " {"
        if marker not in value:
            continue
        begin = value.index(marker)
        cursor = begin + len(marker)
        depth = 1
        while depth:
            depth += (value[cursor] == "{") - (value[cursor] == "}")
            cursor += 1
        value = value[:begin] + value[cursor:]
    fixture.write_text(value)

def declarations(path, markers, output_name, package, extra=""):
    original = (root / path).read_text()
    rows = []
    for marker in markers:
        found = [line for line in original.splitlines() if marker in line]
        if len(found) != 1:
            raise SystemExit("Declaration not unique: " + marker)
        rows += found
    value = "package " + package + "\n" + extra + "\n" + "\n".join(rows) + "\n"
    (source / output_name).write_text(value)
    manifest["declaration_slices"][path] = {"source_sha256": digest(original.encode()), "compiled_sha256": digest(value.encode())}

declarations(base + "RepositorySourcePriority.kt", ["const val BOUNDED_SAMPLE =", "const val SAMPLE_FILES ="], "RepositorySourcePriority.kt", "dev.chungjungsoo.gptmobile.data.github", "internal object RepositorySourcePriority { ")
path = source / "RepositorySourcePriority.kt"
path.write_text(path.read_text() + "}\n")
declarations(base + "GatewayGraphResponse.kt", ["const val BLOCKER_CODE =", "const val GUIDANCE =", "const val REPAIR_ACTION ="], "GatewayGraphSharing.kt", "dev.chungjungsoo.gptmobile.data.github", "internal object GatewayGraphSharing {")
path = source / "GatewayGraphSharing.kt"
path.write_text(path.read_text() + "}\n")

ci = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/GitHubCiReadProgress.kt"
declarations(ci, ["private val utilityWorkflow =", "internal fun utility(row:", "private fun JsonObject.text("], "GitHubCiReadProgress.kt", "dev.chungjungsoo.gptmobile.data.agent", "import kotlinx.serialization.json.*\ninternal object GitHubCiReadProgress {")
path = source / "GitHubCiReadProgress.kt"
path.write_text(path.read_text() + "}\n")

# Use the native cursor identity without compiling the Android graph storage stack.
graph_path = base + "PhoneRepositoryGraph.kt"
graph_source = (root / graph_path).read_text()
graph_slice = """package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.*
internal object PhoneRepositoryGraph {
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun digest(value: String) = GitHubEvidenceBook.digest(value)
""" + kotlin_block(graph_source, "    internal fun queryIdentity(") + "\n}\n"
(source / "PhoneRepositoryGraph.kt").write_text(graph_slice)
manifest["declaration_slices"][graph_path] = {"source_sha256": digest(graph_source.encode()), "compiled_sha256": digest(graph_slice.encode())}

# Full-checklist acceptance/budget integration remains in the canonical Android suite.
# Do not replace its behavior with a host stub just to compile those assertions.
excluded_graph_cases = [
    "repositoryAuditKeepsGatewayGapsVisibleAndDoesNotExpandToOrganizationDiscovery",
    "localGraphIndexingStaysOutsideFixtureMutationsAndCanCompleteItsCapability",
    "graphPreparationRequiresTaskBindingAndReportsMapPrerequisitesInsteadOfRepositoryInputs",
    "partialIndexStaysBlockedWithItsContinuationAndPreservesVerificationBudget"
]
graph_test = source / "GitHubSelfTestGraphTest.kt"
value = graph_test.read_text()
for method in excluded_graph_cases:
    begin = value.index("    @Test fun " + method + "()")
    next_case = value.find("    @Test fun ", begin + 1)
    end = next_case if next_case >= 0 else value.rfind("}")
    value = value[:begin] + value[end:]
graph_test.write_text(value)
manifest["excluded_cases"] = {name: "Full checklist acceptance and reserve integration requires the canonical unit suite" for name in excluded_graph_cases}
graph_test_path = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubSelfTestGraphTest.kt"
manifest["declaration_slices"][graph_test_path] = {"source_sha256": manifest["whole_files"].pop(graph_test_path), "compiled_sha256": digest(value.encode())}
existing_cases = [
    "anotherSelectorCanReacquireAnEvictedActionOnlyAfterAnObservedRead",
    "completedDifferentReadCanReopenAPreviouslyDisplacedPullRequestAction",
    "successfulSingleNameDiscoveryGetsOneActionScopedRetryWhenTheSchemaIsStillHidden",
    "highDiscoveryShareConsumesAReadyReadWithoutStarvingTheHiddenOperation"
]
suite_files = ["GitHubChecklistGraphScheduleTest.kt", "GitHubChecklistCompositeBudgetTest.kt", "GitHubDiagnosticScopeTest.kt", "GitHubOperativeBudgetCeilingsTest.kt", "GitHubSelfTestGraphTest.kt", "GitHubSelfTestWorkflowJobsTest.kt", "GitHubIntegrationStopReasonTest.kt", "CanonicalSavedCursorCorrectionTest.kt", "ToolArgumentRepairStateTest.kt", "GitHubCheckSummaryPageFixture.kt"]
executed_cases = {name: re.findall(r"@Test\s+fun (\w+)\(", (source / name).read_text()) for name in suite_files}
# This cross-family replay needs the real CI selector, which is outside the
# narrower github_self_test_dependencies_host.py boundary.
mixed_case = "restoredMixedInventoriesRetargetCiWithoutReadingSkippedWorkspaceJobs"
if mixed_case not in re.findall(r"@Test\s+fun (\w+)\(", (source / "GitHubSelfTestReadDependenciesTest.kt").read_text()):
    raise SystemExit("Missing mixed inventory regression " + mixed_case)
executed_cases["GitHubSelfTestReadDependenciesTest.kt"] = [mixed_case]
expected_cases = sum(map(len, executed_cases.values())) + len(existing_cases)
runner = """import org.junit.runner.JUnitCore
import org.junit.runner.Request
import dev.chungjungsoo.gptmobile.data.github.GitHubChecklistGraphScheduleTest
import dev.chungjungsoo.gptmobile.data.github.*
import dev.chungjungsoo.gptmobile.data.agent.GitHubIntegrationStopReasonTest
import dev.chungjungsoo.gptmobile.data.agent.CanonicalSavedCursorCorrectionTest
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentRepairStateTest
fun main() {
    val requests = listOf(Request.method(GitHubSelfTestReadDependenciesTest::class.java, MIXED_CASE), Request.aClass(GitHubChecklistGraphScheduleTest::class.java), Request.aClass(GitHubChecklistCompositeBudgetTest::class.java), Request.aClass(GitHubDiagnosticScopeTest::class.java), Request.aClass(GitHubOperativeBudgetCeilingsTest::class.java), Request.aClass(GitHubSelfTestGraphTest::class.java), Request.aClass(GitHubSelfTestWorkflowJobsTest::class.java), Request.aClass(GitHubIntegrationStopReasonTest::class.java), Request.aClass(CanonicalSavedCursorCorrectionTest::class.java), Request.aClass(ToolArgumentRepairStateTest::class.java), Request.aClass(GitHubCheckSummaryPageHostTest::class.java)) +
        METHODS.map { Request.method(GitHubChecklistScheduleTest::class.java, it) }
    var executed = 0
    var failures = 0
    for (request in requests) {
        val result = JUnitCore().run(request)
        executed += result.runCount
        failures += result.failureCount
        result.failures.forEach { println(it.trace) }
    }
    println("Executed $executed cases; failures=$failures")
    if (executed != EXPECTED_CASES || failures != 0) kotlin.system.exitProcess(1)
}
""".replace("METHODS", "listOf(" + ",".join(json.dumps(name) for name in existing_cases) + ")").replace("EXPECTED_CASES", str(expected_cases)).replace("MIXED_CASE", json.dumps(mixed_case))
(source / "DiagnosticSchedulingHostRunner.kt").write_text(runner)
manifest["test_scope"] = {"executed_cases": executed_cases, "existing_read_regressions": existing_cases, "expected_count": expected_cases}

pins = json.loads((args.dependencies / "pinned-sha256.json").read_text())
names = ["kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-1.6.10", "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0", "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0", "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3"]
jars = [args.dependencies.resolve() / (name + ".jar") for name in names]
for jar in jars:
    if digest(jar.read_bytes()) != pins[jar.name]:
        raise SystemExit("Dependency hash mismatch: " + jar.name)
manifest["dependencies"] = {jar.name: pins[jar.name] for jar in jars}
manifest["compiled_sources"] = {path.name: digest(path.read_bytes()) for path in sorted(source.glob("*.kt"))}
manifest["runner_sha256"] = digest(Path(__file__).read_bytes())
classpath = ":".join(map(str, jars))
compiled = subprocess.run([
    "java", "-Xmx512m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
    "-jvm-target", "17", "-classpath", classpath, "-d", str(output / "tests.jar"), *map(str, sorted(source.glob("*.kt")))
], capture_output=True, text=True, timeout=240)
(output / "compile.log").write_text(compiled.stdout + compiled.stderr)
manifest["compile_exit"] = compiled.returncode
if compiled.returncode == 0:
    tested = subprocess.run([
        "java", "-Xmx256m", "-cp", str(output / "tests.jar") + ":" + classpath,
        "DiagnosticSchedulingHostRunnerKt"
    ], capture_output=True, text=True, timeout=60)
    (output / "junit.log").write_text(tested.stdout + tested.stderr)
    manifest["test_exit"] = tested.returncode
    print(tested.stdout + tested.stderr)
else:
    print(compiled.stdout + compiled.stderr)
(output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
raise SystemExit(compiled.returncode or manifest.get("test_exit", 1))

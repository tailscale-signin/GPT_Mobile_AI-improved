#!/usr/bin/env python3
"""Execute the original app-search admission/cache tests with whole runtime owners.

AppAssistedSearch, AdaptiveWebSearch, ToolExecutionBudget, finite-context planning,
schema admission, receipt identity and result bounding execute their source code.
The fixtures have no Android persistence, Combined work, graph mutation, native
transport, private turn or telemetry database. Those unrelated ports fail when
entered. ToolTraceSession is mocked by the original test, as in canonical JUnit.
This is a scoped JVM regression, not Android/device or real-network qualification.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import urllib.request
import xml.etree.ElementTree as ET


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
parser.add_argument("--dependencies", type=Path, required=True)
parser.add_argument("--out", type=Path, required=True)
parser.add_argument("--sources-only", action="store_true")
parser.add_argument("--negative-control", action="store_true", help="In generated sources only, omit dispatch preparation and require the original admission-order assertion to fail")
args = parser.parse_args()
root, output, dependencies = args.repo.resolve(), args.out.resolve(), args.dependencies.resolve()
if output == root or root in output.parents:
    parser.error("--out must be outside the source checkout")
if output.exists() and (not output.is_dir() or any(output.iterdir())):
    parser.error("--out must be new or empty; previous receipts are preserved")
source = output / "sources"
source.mkdir(parents=True, exist_ok=False)
base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/"
manifest = {"scope": __doc__, "status": "GENERATING", "whole_files": {}, "declaration_slices": {}, "ports": {}}
bound_sources = {}


def digest(value):
    return hashlib.sha256(value).hexdigest()


def read(path):
    value = (root / path).read_bytes()
    current = digest(value)
    previous = bound_sources.setdefault(path, current)
    if previous != current:
        raise SystemExit("Bound source changed during generation: " + path)
    return value.decode()


def header(package):
    return "package dev.chungjungsoo.gptmobile.data." + package + "\nimport kotlinx.serialization.json.*\n"


def between(value, first, last):
    start, end = unique_index(value, first), unique_index(value, last)
    if end <= start:
        raise SystemExit("Source slice markers are out of order")
    return value[start:end]


def unique_index(value, marker):
    if value.count(marker) != 1:
        raise SystemExit("Source marker must appear exactly once: " + repr(marker))
    return value.index(marker)


def line(value, marker):
    unique_index(value, marker)
    rows = [row for row in value.splitlines() if marker in row]
    assert len(rows) == 1, (marker, len(rows))
    return rows[0]


def block(value, marker):
    masked = re.sub(r'(?s)""".*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*.*?\*/|//[^\n]*', lambda match: "".join("\n" if char == "\n" else " " for char in match[0]), value)
    start = unique_index(value, marker)
    index, parens, brackets = start, 0, 0
    while index < len(value):
        char = masked[index]
        parens += (char == "(") - (char == ")")
        brackets += (char == "[") - (char == "]")
        if char == "{" and parens == 0 and brackets == 0:
            break
        index += 1
    if index == len(value):
        raise SystemExit("No declaration body for marker: " + repr(marker))
    end, depth = index + 1, 1
    while depth:
        if end == len(value):
            raise SystemExit("Unbalanced declaration body for marker: " + repr(marker))
        depth += (masked[end] == "{") - (masked[end] == "}")
        end += 1
    return value[start:end]


def whole(path):
    value = read(path)
    (source / Path(path).name).write_text(value)
    manifest["whole_files"][path] = digest(value.encode())


def sliced(path, value):
    (source / Path(path).name).write_text(value)
    manifest["declaration_slices"][path] = {"source_sha256": digest(read(path).encode()), "compiled_sha256": digest(value.encode())}


def port(name, package, value, scope):
    value = header(package) + value
    (source / name).write_text(value)
    manifest["ports"][name] = {"sha256": digest(value.encode()), "scope": scope}


def save_receipt(status):
    after = {path: digest((root / path).read_bytes()) for path in bound_sources}
    manifest["bound_source_sha256_before"] = dict(bound_sources)
    manifest["bound_source_sha256_after"] = after
    manifest["source_unchanged"] = after == bound_sources
    manifest["status"] = status if after == bound_sources else "SOURCE_CHANGED"
    (output / "receipt.json").write_text(json.dumps(manifest, indent=2) + "\n")
    if after != bound_sources:
        raise SystemExit("Bound source changed during validation; receipt is not a valid qualification")


# Bind the reused context runner and all of its source inputs before it executes.
read("scripts/validation/app_search_dispatch_host.py")
read("scripts/validation/app_search_reservation_host.py")
context_inputs = [base + "context/" + name + ".kt" for name in ["ContextBudgetService", "AppSearchResultReservation", "ContextCostBreakdown", "TextTokenEstimate", "PlannedContextCapacity", "ConversationTurn", "RequestAdmission"]]
context_inputs += [base + "agent/ToolContractFingerprint.kt", base + "agent/AgentContracts.kt", base + "agent/AgentContractValidation.kt", "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/AppSearchResultReservationTest.kt"]
for path in context_inputs:
    read(path)
save_receipt("CONTEXT_VALIDATION")
context = output / "context-planning"
subprocess.run([sys.executable, str(root / "scripts/validation/app_search_reservation_host.py"), "--repo", str(root), "--dependencies", str(dependencies), "--out", str(context)], check=True)
manifest["context_generation"] = json.loads((context / "receipt.json").read_text())
context_bindings = dict(manifest["context_generation"]["whole_files"])
context_bindings.update({path: record["source_sha256"] for path, record in manifest["context_generation"]["declaration_slices"].items()})
if context_bindings != {path: bound_sources[path] for path in context_inputs}:
    raise SystemExit("Reused context runner source bindings changed; review the host scope")
for path in (context / "sources").glob("*.kt"):
    if not path.name.endswith("Test.kt"):
        shutil.copyfile(path, source / path.name)

for name in [
    "network/SearchEvidenceDispatch", "agent/ReplayContentEncoding", "agent/tool/PrimaryReport", "repository/ReportEvidence",
    "agent/tool/ResearchCrawlPlan", "research/ResearchAssignmentLedger", "research/SearchPerformanceBook",
    "research/SearchPerformanceLearning", "research/SearchPerformanceRetention",
    "agent/AdaptiveIntelligenceController", "agent/tool/ResearchAcquisitionPlan", "agent/tool/ReadUrlOrigin", "agent/tool/ProResearchPresentation", "agent/tool/ProDiscoveryStopPolicy",
    "agent/DirectFactRoute", "agent/SafetyCriticalIntent", "agent/StatusAnswerPolicy", "agent/tool/CurrentTemperature",
    "agent/tool/PageClutter", "agent/tool/PublicSearchPage", "agent/tool/SearchEngineShare", "repository/SearchAnswerGuidance",
    "agent/ResponseDetail", "github/GitHubRequestMaterial", "research/academic/ResearchConnectivityGate",
    "agent/StudioLookup", "agent/IntelligenceRecovery", "agent/EditorialEvidence", "agent/SubjectContext", "agent/AdaptiveAnswer",
    "agent/tool/SearchTopicPlan", "repository/SearchProgressText", "repository/InstantCacheWriteScope", "photos/PhotoIntent",
    "research/UniversalEvidenceMemory", "research/ScopedSearchEvidenceStore", "agent/tool/PassageSelection", "agent/tool/ClaimEvidenceGraph",
    "repository/UltraSearchEvidence", "agent/IntelligenceResearchPacket", "repository/AppAssistedSearch", "agent/tool/ReadUrlFailureReceipt", "agent/tool/SearchFailureRecovery", "agent/tool/AdaptiveWebSearch", "agent/tool/SearchEvidenceContract", "agent/tool/SnippetFingerprint", "agent/tool/SearchMergePolicy", "model/SearchSafeSearch", "model/SearchResultOrder", "agent/ToolExecutionBudget",
    "agent/SourceAcquisitionIntent", "retrieval/RetrievalDeadline", "agent/tool/WebSearchResults", "agent/tool/SearchEvidenceOutcome", "agent/tool/SearchUrlIdentity",
    "diagnostics/SearchEvidenceReceipt", "diagnostics/SearchEffortReceipt", "context/ProfileReasoningPreference",
    "agent/ToolCallBudgetCheckpoint", "github/GitHubTaskIntentScope",
    "agent/ToolBudgetPolicy", "agent/ToolMetadataBudget", "agent/ToolObservationRetention", "agent/ToolResultEnvelope",
    "agent/ToolResultProjection", "agent/ToolContractIdentity",
    "agent/CompiledToolContract", "agent/ToolArgumentNormalization", "agent/GitHubInvocationReceipt",
    "agent/ToolPayloadMetrics", "agent/ReplayUtf8", "agent/ReplayJsonBytes", "agent/IntelligenceEffort",
    "agent/AgentContractValidation", "agent/ToolReplaySafety", "agent/ToolFailureMetadata",
    "agent/ObservedExecutionOutcome", "agent/ToolOperationEffect", "agent/ToolReconciliationEvidence",
    "agent/ToolExceptionEvidence", "agent/PhoneIndexInterruption", "agent/LocalToolTransport", "research/ResearchTimeouts",
    "github/GitHubOperationFamily"
]:
    whole(base + name + ".kt")
path = base + "crawl/CrawlerReaders.kt"
sliced(path, header("crawl") + block(read(path), "internal class CrawlerAcquisitionOnly :"))
path = base + "agent/RequestedFinalOutput.kt"
sliced(path, between(read(path), "package dev.chungjungsoo.gptmobile.data.agent", "    fun json()") +
       between(read(path), "    companion object {", "        fun fromJson(") + "    }\n}\n")
path = base + "agent/InstantParallelReader.kt"
sliced(path, header("agent") + "internal object InstantParallelReader {\n" +
       between(read(path), "        const val ROLE =", "        /**\n         * Repeated self-contained") + "}\n")
path = base + "photos/PhotoGroup.kt"
sliced(path, header("photos") + "import kotlinx.serialization.Serializable\nimport kotlinx.serialization.Transient\n" +
       between(read(path), "@Serializable\ndata class PhotoGroup", "/** Correlate only"))
path = base + "model/QuestionFrequency.kt"
sliced(path, header("model") + between(read(path), "internal object ClarificationAnswer {", "    const val DESIGN") + "}\n")
path = base + "agent/tool/ShowPhotosTool.kt"
sliced(path, header("agent.tool") + "import dev.chungjungsoo.gptmobile.data.photos.PhotoIntent\n" +
       "import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort\n" +
       block(read(path), "internal object AutomaticEditorialPhotos {"))
port("ReaderBoundary.kt", "agent.tool", """
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
abstract class ReadUrlTool: AgentTool { abstract fun coolingDown(raw: String): Boolean }
""", "Search fixtures use AgentTool readers without a native cooldown registry.")
keep = "package androidx.annotation\nannotation class Keep\n"
(source / "Keep.kt").write_text(keep)
manifest["ports"]["Keep.kt"] = {"sha256": digest(keep.encode()), "scope": "Android keep annotation only"}
path = base + "github/GitHubInventoryQuery.kt"
sliced(path, header("github") + "import java.util.Locale\n" + between(read(path), "internal object GitHubInventoryQuery", "    /** These endpoints") + "}\n")
# Dispatch observes recovery decisions. The final answer stream is outside this fixture.
path = base + "repository/SearchTaskRecovery.kt"
recovery = read(path)
sliced(path, header("repository") + "import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult\n" +
       "import dev.chungjungsoo.gptmobile.data.agent.tool.SearchFailureRecovery\n" +
       between(recovery, "internal enum class TaskRecoveryDecision", "    private const val MAX_STATUS_CHARACTERS") +
       recovery[unique_index(recovery, "    fun decide(result:"):])
path = base + "agent/tool/SharedToolCallBroker.kt"
sliced(path, header("agent.tool") + "import kotlin.coroutines.*\n" + block(read(path), "internal class PreferAlternatePage"))
path = base + "agent/tool/GitHubResultViews.kt"
sliced(path, header("agent.tool") + "internal object GitHubResultViews {\n" + line(read(path), "const val SCHEMA =") + "\n" +
       line(read(path), "val QUERY_OPERATIONS =") + "\n}\n")
path = base + "agent/tool/SearchFailureReceipt.kt"
shared = read(path)
sliced(path, header("agent.tool") + "import dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect\n" +
       shared[unique_index(shared, "internal fun searchFailureRetryable("):])
if args.negative_control:
    path = base + "repository/AppAssistedSearch.kt"
    original = (source / "AppAssistedSearch.kt").read_text()
    marker = "beforeSearchDispatch()"
    # Preserve the later reservation for shared-result enrichment. Only initial
    # admission is under test, with and without an active retrieval deadline.
    initial = between(original, "    private suspend fun dispatchInitialSearch(", "    private data class PageReadPlan(")
    if initial.count(marker) != 2 or original.count(marker) != 3:
        raise SystemExit("Negative control requires two initial calls and one shared-result reservation")
    modified = original.replace(initial, initial.replace(marker, "Unit /* negative control: omitted preparation */"))
    (source / "AppAssistedSearch.kt").write_text(modified)
    manifest["negative_control"] = {"source_path": path, "mutation": "Omit the two initial-dispatch preparation invocations in the generated copy only", "original_sha256": digest(original.encode()), "compiled_sha256": digest(modified.encode())}
test_path = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/repository/AppAssistedSearchBudgetTest.kt"
whole(test_path)

path = base + "agent/IntelligenceExecutionPolicy.kt"
value = read(path)
sliced(path, header("agent") + line(value, "internal enum class IntelligenceTaskKind") +
       "\ninternal object IntelligenceExecutionPolicy {\n" +
       between(value, "        private val greeting", "        private fun complex") +
       between(value, "        private fun atomicVitalStatusLookup", "        private fun desiredReviews") + "}\n")
path = base + "agent/GatewayOutcomeRecovery.kt"
value = read(path)
sliced(path, header("agent") + "internal object GatewayOutcomeRecovery {\n" +
       between(value, "    const val ERROR_CODE", "    class UnreconciledTask") +
       between(value, "    fun requiresReconciliation(message:", "    /** Read persisted task identity") + "}\n")
port("RecoveryBoundary.kt", "agent", """
class ToolBatchRecoverySnapshot {
    val completedExchanges: List<AgentToolExchange> get() = error("Recovery is outside this fixture")
    val pendingCompletedExchange: AgentToolExchange? get() = error("Recovery is outside this fixture")
    val unsettledCalls: List<ProviderEvent.ToolCall> get() = error("Recovery is outside this fixture")
}
""", "No saved tool batches participate in these fresh search dispatch tests.")
path = base + "agent/AgentContracts.kt"
value = read(path)
sliced(path, header("agent") + between(value, "data class AgentToolWorkflowLink(", "interface AgentProviderSession") +
       "sealed interface ProviderEvent {\n" + between(value, "    data class ToolCall(", "    data class ToolResult(") + "\n" + line(value, "data class Failed(") + "\n}\n")
path = base + "agent/AgentRunner.kt"
sliced(path, header("agent") + block(read(path), "data class AgentRunLimits("))
path = base + "agent/ToolArgumentValidator.kt"
value = read(path)
sliced(path, header("agent") + "internal object ToolArgumentValidator {\n" + block(value, "fun admission(") + "\n" + line(value, "fun errors(arguments:") + "\n" + between(value, "    private fun validate(", "\n}") + "\n" +
       'fun pinnedInventoryRead(definition: AgentToolDefinition, arguments: JsonObject): JsonObject? = error("GitHub correction is outside scope")\n' +
       'fun searchModeActionCorrection(args: JsonObject, schema: JsonObject): JsonObject? = error("GitHub correction is outside scope")\n' +
       'fun boundedReadCorrection(operation: String, args: JsonObject, proposeFiniteIntersection: Boolean): JsonObject? = error("GitHub correction is outside scope")\n}\n')
manifest["declaration_slices"][path]["guarded_ports"] = ["Unused GitHub schema correction"]
path = base + "agent/ToolRoundAdmission.kt"
sliced(path, header("agent") + block(read(path), "internal fun boundedJsonBytes("))
path = base + "agent/GitHubSavedReadProgress.kt"
value = read(path)
sliced(path, header("agent") + "internal object GitHubSavedReadProgress {\n" + line(value, "data class Cursor(") + "\n" + block(value, "fun cursor(arguments:") + "\n" + block(value, "fun cursor(value:") + "\n}\n")
path = base + "agent/GitHubRecoveryCalls.kt"
sliced(path, header("agent") + "import dev.chungjungsoo.gptmobile.data.agent.tool.*\nimport dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary\nimport dev.chungjungsoo.gptmobile.data.github.githubOperationFamily\ninternal object GitHubRecoveryCalls {\n" + block(read(path), "fun repairSourceRead(") + "\n}\n")
path = base + "agent/ToolBudgetScope.kt"
sliced(path, header("agent") + "import kotlin.coroutines.*\n" + block(read(path), "internal class ToolBudgetScope("))
path = base + "agent/ToolProgressTracker.kt"
value = read(path)
sliced(path, header("agent") + "internal object ToolProgressTracker {\n" + line(value, "const val INTERVAL") + "\n" + line(value, "const val SUMMARY_INSTRUCTION") + "\n}\n")
path = base + "agent/GitHubReplayRecovery.kt"
value = read(path)
sliced(path, header("agent") + "internal object GitHubReplayRecovery {\n" + line(value, "const val OMITTED_SAVED_RESULT") + "\n" + between(value, "    fun envelope(", "    fun compact(") + block(value, "fun compact(") + "\n}\n")
path = base + "agent/CombinedToolWork.kt"
sliced(path, header("agent") + "internal object CombinedToolWork {\n" + block(read(path), "fun units(") + '\nfun isInspection(tool: AgentToolDefinition): Boolean = error("Combined is outside scope")\n}\n')
manifest["declaration_slices"][path]["guarded_ports"] = ["Unused Combined inspection classification"]
path = base + "agent/tool/AgentToolResolver.kt"
sliced(path, header("agent.tool") + "import dev.chungjungsoo.gptmobile.data.agent.*\n" + between(read(path), "data class ResolvedAgentTool(", "class AgentToolResolver"))
path = base + "permissions/ScopedToolGrant.kt"
sliced(path, header("permissions") + "import java.security.MessageDigest\ninternal object ScopedToolGrant {\n" + block(read(path), "fun canonicalHash(") + "\n}\n")
path = base + "security/SecretVault.kt"
sliced(path, header("security") + block(read(path), "interface SecretVault {"))
path = base + "research/ResearchEvidence.kt"
sliced(path, header("research") + "import java.security.MessageDigest\n" + line(read(path), "fun researchHash("))
path = base + "audit/AppAuditSourceInventory.kt"
sliced(path, header("audit") + "internal object AppAuditSourceInventory {\n" + line(read(path), "const val VALIDATOR_SOURCE_DIGEST") + "\n}\n")
path = base + "context/ReasoningPolicy.kt"
sliced(path, header("context") + "import kotlinx.serialization.Serializable\n" + between(read(path), "@Serializable\nenum class ReasoningMode", "@Serializable\nenum class ReasoningTemplateControl"))
path = base + "agent/tool/LocalResearchWorkflow.kt"
sliced(path, header("agent.tool") + block(read(path), "internal fun looksLikeConsentOrScriptShell("))

port("MessageBoundary.kt", "database.entity", """
data class MessageV2(val content: String, val platformType: String?, val attachments: List<String> = emptyList())
class ToolEvent { val sequence: Int get() = error("ToolEvent is mocked"); val callId: String get() = error("ToolEvent is mocked"); val modelToolName: String get() = error("ToolEvent is mocked") }
""", "Message data only; Room persistence is absent. Original tests mock ToolEvent.")
port("TraceBoundary.kt", "repository", """
import dev.chungjungsoo.gptmobile.data.agent.*
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.dto.ApiState
class ToolTraceSession {
    suspend fun start(call: ProviderEvent.ToolCall): ToolEvent = error("Original tests must mock trace persistence")
    suspend fun finish(call: ProviderEvent.ToolCall, result: AgentToolResult): ApiState.ToolCall? = error("Original tests must mock trace persistence")
}
""", "Original test mocks the trace; no trace/persistence behavior is asserted.")
port("ApiBoundary.kt", "dto", """
sealed class ApiState {
    data class ProgressCheckpoint(val text: String, val modelAuthored: Boolean = false, val invocationId: String? = null, val progressId: String? = null): ApiState()
    data class Notice(val message: String, val persistent: Boolean = false): ApiState()
    data class ToolCall(val toolSequence: Int, val photos: List<dev.chungjungsoo.gptmobile.data.photos.PhotoGroup> = emptyList()): ApiState()
    data class Error(val message: String, val errorCode: String? = null, val taskOutcome: String? = null, val failureDetails: JsonObject? = null): ApiState()
    data object Done: ApiState()
}
""", "Transport-neutral events only; UI and error formatting are not tested.")
port("DiagnosticsBoundary.kt", "diagnostics", """
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
object AppLogRecorder { fun record(tag: String, message: String, level: String = "I") {} }
internal fun <T> captureIssueReport(block: () -> T): T? = block()
object IssueReportContext {
    fun identifierHash(kind: String, value: String): String? = error("Unknown dispatch is outside scope")
    fun exceptionFingerprint(error: Throwable): String? = throw AssertionError("Unexpected tool exception", error)
}
object IssueReportCodes {
    fun known(code: String?): String? { check(code in setOf(null, "TOOL_BUDGET_EXHAUSTED")); return code }
    fun toolResult(code: String?): String? { check(code in setOf("RESULT_BYTE_PREFLIGHT", "BUDGET_EXHAUSTED")); return "TOOL_BUDGET_EXHAUSTED" }
}
object ToolReportDiagnostics { fun reportCode(event: ToolEvent, result: AgentToolResult): String? { check(!result.dispatched && result.isError); return IssueReportCodes.toolResult(result.errorCode) } }
""", "Diagnostic sink and event aliases only; accepts only the exact nondispatched budget errors exercised here.")
port("AgentBoundaries.kt", "agent", """
import kotlin.coroutines.*
suspend fun researchCaptureCachingAllowed(): Boolean = error("No search performance retention owner in this fixture")
class ProviderToolInvocation
class ProviderWireEvidence
class ProgressDeadlineOutcome
class CheckpointRestoreObjective
class TaskObjectiveLineage
class ToolRepeatAdmissionEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class ToolInventoryPaginationEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class GitHubSearchValidationEvidence { class Owner; companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
abstract class ProgressiveToolCatalog: AgentTool {
    companion object { const val NAME = "discover_available_tools" }
    fun canonicalArguments(args: JsonObject): JsonObject = error("Progressive discovery is outside scope")
}
interface ProgressiveCatalogCarrier { val progressiveCatalog: ProgressiveToolCatalog? }
fun AgentTool.argumentCatalog(): ProgressiveToolCatalog? = this as? ProgressiveToolCatalog ?: (this as? ProgressiveCatalogCarrier)?.progressiveCatalog
class ToolArgumentRepairBudget {
    fun restore(receipts: Iterable<JsonObject>) { check(receipts.none()) }
    fun snapshot(): List<JsonObject> = emptyList()
    fun rejection(call: String, definition: AgentToolDefinition, args: JsonObject, errors: List<String>, searchValidationOwner: GitHubSearchValidationEvidence.Owner?, catalog: ProgressiveToolCatalog?): AgentToolResult = error("Invalid schema repairs are outside scope")
}
class ToolArgumentRepairScope(val budget: ToolArgumentRepairBudget): AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<ToolArgumentRepairScope> }
class RequiredToolReadinessFailure(val errorCode: String): Exception()
object ModelCredentialProjection { fun document(value: JsonObject): JsonObject = error("Model serialization is outside scope") }
""", "No discovery, invalid-schema repair, durable checkpoint, unknown-outcome recovery or model serialization is exercised.")
port("CombinedBoundary.kt", "agent", """
import kotlin.coroutines.*
class CombinedRequestedPolicy(val singlePass: Boolean = false)
val CombinedRequestedPolicy.incrementalSynthesis: Boolean get() = error("Combined is outside scope")
data class CombinedExecutionContext(val requested: CombinedRequestedPolicy, val rootBudgetId: String = "", val role: String = "", val profileUid: String = "", val workItemId: String? = null)
class CombinedToolDispatchScope(val context: CombinedExecutionContext, val identity: String): AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<CombinedToolDispatchScope> }
class CombinedRunScope(val context: CombinedExecutionContext): AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<CombinedRunScope> }
class CombinedBudgetExceeded(val reason: String): Exception()
class CombinedResourceQuota(val toolOperations: Long)
class CombinedUsage(val quota: CombinedResourceQuota)
sealed interface CombinedBudgetAdmission { class Denied(val reason: String): CombinedBudgetAdmission; class Granted: CombinedBudgetAdmission }
class CombinedBudgetSnapshot(val cancelled: Boolean, val closed: Boolean)
class CombinedTurnBudget {
    fun snapshot(): CombinedBudgetSnapshot = error("Combined is outside scope")
    fun assignEvidenceWork(context: CombinedExecutionContext, args: String, inspection: Boolean): String? = error("Combined is outside scope")
    fun assignedContext(context: CombinedExecutionContext): CombinedExecutionContext = error("Combined is outside scope")
    fun reserve(context: CombinedExecutionContext, attempt: String, quota: CombinedResourceQuota, effectFingerprint: String?): CombinedBudgetAdmission = error("Combined is outside scope")
    fun releaseNotDispatched(attempt: String): Unit = error("Combined is outside scope")
    fun settle(attempt: String, usage: CombinedUsage): Unit = error("Combined is outside scope")
    fun unknown(attempt: String, reason: String): Unit = error("Combined is outside scope")
    fun recordDiscovery(item: String, content: String): Unit = error("Combined is outside scope")
    fun recordInspection(item: String, content: String, assigned: Boolean): Boolean = error("Combined is outside scope")
    fun completedAcquisitionBatch(progress: Boolean): Unit = error("Combined is outside scope")
}
class CombinedTurnBudgetStore { fun open(context: CombinedExecutionContext): CombinedTurnBudget = error("Combined is outside scope"); companion object { fun installedOrNull(): CombinedTurnBudgetStore? = error("Combined is outside scope") } }
object CombinedWorkInventory { fun urls(text: String): List<String> = error("Combined is outside scope") }
fun combinedDigest(text: String): String = error("Combined is outside scope")
""", "All Combined state/storage paths fail; no Combined context is supplied. Single ordinary operation units only.")
port("PermissionsBoundary.kt", "permissions", """
open class ToolAuthorizationRejected(val code: String, message: String): Exception(message)
class DuplicateToolAction(val previousState: String): ToolAuthorizationRejected("DUPLICATE_ACTION", "duplicate")
class PersonalDataProvenance
object GitHubAuthorizationBoundary {
    fun isLocalGraphIndexing(name: String, args: JsonObject): Boolean { check(name in setOf("web_search", "read_url", "local_assist_plan")); return false }
    fun isReplayableRead(name: String, args: JsonObject): Boolean { check(name in setOf("web_search", "read_url", "local_assist_plan")); return false }
}
""", "No GitHub authorization is exercised; test callback authorization still runs in the whole budget owner.")
port("PrivacyBoundary.kt", "privacy", """
import kotlin.coroutines.*
class UnverifiedServiceTransport: Exception() { companion object { const val CODE = "PRIVACY_SERVICE_UNVERIFIED" } }
class PrivateTurn: AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<PrivateTurn>; fun validate(): Unit = error("Private turns are outside scope") }
object PrivacyModeStore {
    fun requireUnprotectedTransport() {}
    fun active(): Boolean = error("No search performance retention owner in this fixture")
}
""", "No Android privacy state is installed; only in-process test fixtures execute. PrivateTurn fails if entered.")
port("ToolBoundary.kt", "agent.tool", """
import dev.chungjungsoo.gptmobile.data.agent.*
// The fixture leaves the optional cross-turn broker null.
class SharedTurnSearch private constructor()
abstract class CalculatorTool: AgentTool
abstract class CurrentDateTool: AgentTool
abstract class ReadFileSliceTool: AgentTool
abstract class GitHubTool: AgentTool
abstract class GitHubOperationTool: AgentTool {
    val supportsRetainedIntentTargets: Boolean get() = error("GitHub transport is outside scope")
    companion object { fun operationName(name: String): String? { check(name in setOf("web_search", "read_url", "local_assist_plan")); return null } }
}
object GitHubOperationArguments { fun errors(operation: String, args: JsonObject): List<String> = error("GitHub is outside scope") }
fun ResolvedAgentTool.isWebSearchEngine(): Boolean { check(modelToolName in setOf("web_search", "read_url")); return modelToolName == "web_search" }
data class SearchTransportFailure(val code: String, val message: String) { companion object { fun from(error: Throwable): SearchTransportFailure = throw AssertionError("Unexpected search exception", error) } }
""", "Only locally supplied web_search/read_url fixture tools exist; no resolver/network/GitHub failure classification is exercised.")
port("GitHubBoundary.kt", "github", """
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import kotlin.coroutines.*
class GitHubPlanningContext
object GitHubTaskIntent { fun compile(task: String): JsonObject = error("GitHub is outside scope") }
class GitHubReadValidation(reason: String, details: JsonObject) : IllegalArgumentException(reason)
object GitHubMcpIntentAdmission { fun rejection(intent: JsonObject, name: String, args: JsonObject): String? = error("MCP intent admission is outside scope") }
object GitHubIntentAdmission { fun rejection(intent: JsonObject, name: String, args: JsonObject, deferRetainedTargets: Boolean = false): String? = error("GitHub is outside scope") }
object GitHubChecklistBudget { fun ordinaryVerificationReserve(limit: Int, criteria: Int): Int = error("GitHub is outside scope") }
object GitHubRepositoryStateStore {
    fun digest(text: String): String = dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8.observe(text).sha256
    suspend fun read(scope: String, key: String): JsonObject? = error("Encrypted storage is outside scope")
    suspend fun write(scope: String, key: String, value: JsonObject): Unit = error("Encrypted storage is outside scope")
    suspend fun remove(scope: String, key: String): Unit = error("Encrypted storage is outside scope")
}
data class GitHubRepositoryContext(val fullName: String)
data class GitHubConversationContext(val connectionUid: String, val mainProfileUid: String, val repository: GitHubRepositoryContext, val ref: String, val commitSha: String)
class GitHubDispatchAccounting { fun finish(result: AgentToolResult, mutation: Boolean): AgentToolResult = error("Graph is outside scope") }
object GitHubEvidenceProjection {
    fun retainedCheckPage(value: JsonObject, limit: Int): JsonObject = error("GitHub is outside scope")
    fun retainedCiPage(value: JsonObject, limit: Int): JsonObject = error("GitHub is outside scope")
}
object GitHubSemanticSummary { fun bounded(value: JsonObject, limit: Int): JsonObject = error("GitHub summary is outside scope") }
class GitHubRetryAllowanceExhausted: Exception()
object GitHubRetryAllowance { class OperationScope: AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<OperationScope>; val hasDispatchIntent: Boolean get() = error("GitHub is outside scope"); fun receipt(): JsonObject = error("GitHub is outside scope") } }
""", "No GitHub requests, saved-page recovery, graph mutation or retry allowance is exercised.")
port("NetworkBoundary.kt", "network", """
class ProviderLimitDecision
class PrivateMetadataDenied: Exception()
enum class NetworkFailureKind(val code: String) { UNKNOWN("UNKNOWN") }
fun Throwable.isLocalPrivacyPolicyRejection(): Boolean = throw AssertionError("Unexpected transport exception", this)
fun sanitizedCauseTypes(error: Throwable): List<String> = throw AssertionError("Unexpected tool exception", error)
fun networkFailureKind(error: Throwable): NetworkFailureKind = throw AssertionError("Unexpected transport exception", error)
""", "Tests perform no real network requests; unanticipated exception classification fails.")
port("ErrorBoundary.kt", "network.error", """
class ClassifiedError(val errorCode: String)
object ErrorClassification { fun classify(error: Throwable): ClassifiedError = throw AssertionError("Unexpected transport exception", error) }
""", "No transport failures are classified.")
port("AuthorityBoundary.kt", "context", """
import kotlin.coroutines.*
class CapturedProviderAuthority(val permissionRevision: String)
class RequestAuthorizationGuard(val revision: String, val authority: CapturedProviderAuthority?, val validate: suspend () -> Unit): AbstractCoroutineContextElement(Key) {
    constructor(revision: String, validate: suspend () -> Unit): this(revision, null, validate)
    companion object Key: CoroutineContext.Key<RequestAuthorizationGuard>
}
class DispatchPolicyChangedException(val fields: List<String>, val gatewaySelectionChange: String?): Exception()
""", "No external runtime authority scope is installed; ToolExecutionBudget's real authorize callback remains intact.")
port("TelemetryBoundary.kt", "telemetry.tool", """
import kotlin.coroutines.*
data class ToolIdentity(val key: String) { companion object { fun of(name: String): ToolIdentity = ToolIdentity(name) } }
enum class ToolOutcome { UNKNOWN, FAILURE, SUCCESS, CANCELED }
enum class ToolDelivery { FAILED, TRUNCATED, DELIVERED, PENDING }
class ToolStatisticsProfile(val uid: String): AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<ToolStatisticsProfile> }
class ToolStatisticsContext(repository: ToolStatisticsRepository, id: String, key: String, profile: String, root: String): AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<ToolStatisticsContext> }
class ToolDeliveryReceipt: AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<ToolDeliveryReceipt>; fun pending(id: String, repository: ToolStatisticsRepository): Unit = error("Telemetry database is outside scope") }
class ToolStatisticsRepository {
    suspend fun begin(identity: ToolIdentity, profile: String, root: String, owner: String, call: String): String? = error("Telemetry database is outside scope")
    fun rejectedBeforeDispatch(id: String?): Unit = error("Telemetry database is outside scope")
    suspend fun complete(id: String?, outcome: ToolOutcome, delivery: ToolDelivery, reason: String?, duration: Long?, shared: Boolean, producer: String?): Unit = error("Telemetry database is outside scope")
}
""", "Statistics repository is null; all database operations fail if entered.")
port("CancellationBoundary.kt", "delegation", """
import kotlin.coroutines.*
enum class CancellationOrigin { PARENT_CANCELLED }
class CancellationRecord(val origin: CancellationOrigin)
class DelegationCancellationContext(val record: CancellationRecord, val rootWorkId: String, val generationId: String): AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<DelegationCancellationContext> }
""", "No delegation cancellation context is installed.")

methods = ["overlappingAndRepeatedInstantTurnsReuseOnlyFreshAuthorizedEvidence", "initialDispatchReservesResultsBeforeAnAlreadyBoundSearchClosesAdmission", "dispatchPreparationCannotOverrideCapacityClosedAdmissionOrSpentBudgets", "deniedSearchPermissionRetainsUnsentContractWithoutSpendingAllowance", "retainedAcquisitionDoesNotSpendTheNextRequestsProjectionAllowance", "evidenceProjectionModeCannotInventInitialCapacityOrRenewSpentCalls", "laterDiscoveredSourceGetsBoundedProjectionsWithoutRecreatingTheBudget", "sourcePresenceDoesNotRemoveOrdinaryToolsCumulativeByteLimit"]
if args.negative_control:
    methods = ["initialDispatchReservesResultsBeforeAnAlreadyBoundSearchClosesAdmission"]
runner = """import org.junit.runner.JUnitCore
import org.junit.runner.Request
import dev.chungjungsoo.gptmobile.data.repository.AppAssistedSearchBudgetTest
fun main() {
    var count = 0
    var failures = 0
    for (method in METHODS) {
        val result = JUnitCore().run(Request.method(AppAssistedSearchBudgetTest::class.java, method))
        count += result.runCount
        failures += result.failureCount
        result.failures.forEach { println(it.trace) }
        println("$method: tests=${result.runCount}, failures=${result.failureCount}")
    }
    println("Executed $count original methods; failures=$failures")
    if (count != EXPECTED_COUNT || failures != 0) kotlin.system.exitProcess(1)
}
""".replace("METHODS", "listOf(" + ", ".join(json.dumps(x) for x in methods) + ")").replace("EXPECTED_COUNT", str(len(methods)))
(source / "AppSearchDispatchHostRunner.kt").write_text(runner)
manifest["test_methods"] = methods
manifest["source_revision"] = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
manifest["runner_sha256"] = digest(Path(__file__).read_bytes())
manifest["compiled_sources"] = {p.name: digest(p.read_bytes()) for p in sorted(source.glob("*.kt"))}

metadata_path = root / "gradle/verification-metadata.xml"
metadata = ET.fromstring(read("gradle/verification-metadata.xml"))
ns = {"v": metadata.tag.split("}")[0].lstrip("{")}
pins = {}
coordinates = {}
for component in metadata.findall(".//v:component", ns):
    for artifact in component.findall("v:artifact", ns):
        sha = artifact.find("v:sha256", ns)
        if sha is not None:
            key = artifact.attrib["name"]
            pins[key] = sha.attrib["value"]
            coordinates[key] = (component.attrib["group"], component.attrib["name"], component.attrib["version"])
names = ["javax.inject-1", "kotlin-serialization-compiler-plugin-embeddable-2.4.20", "kotlin-compiler-embeddable-2.4.20", "kotlin-stdlib-2.4.20", "kotlin-reflect-2.4.10", "kotlin-script-runtime-2.4.20", "kotlinx-coroutines-core-jvm-1.11.0", "kotlinx-serialization-core-jvm-1.11.0", "kotlinx-serialization-json-jvm-1.11.0", "annotations-23.0.0", "junit-4.13.2", "hamcrest-core-1.3", "mockk-jvm-1.14.11", "mockk-core-jvm-1.14.11", "mockk-dsl-jvm-1.14.11", "mockk-agent-jvm-1.14.11", "mockk-agent-api-jvm-1.14.11", "byte-buddy-1.18.2", "byte-buddy-agent-1.18.2", "objenesis-3.4"]
jars = []
for name in names:
    path = dependencies / (name + ".jar")
    expected = pins[path.name]
    if not path.exists():
        group, artifact, version = coordinates[path.name]
        url = f"https://repo.maven.apache.org/maven2/{group.replace('.', '/')}/{artifact}/{version}/{path.name}"
        with urllib.request.urlopen(url, timeout=30) as response:
            data = response.read()
        if digest(data) != expected:
            raise SystemExit("Publisher artifact differs from repository-pinned checksum: " + path.name)
        path.write_bytes(data)
    if digest(path.read_bytes()) != expected:
        raise SystemExit("Dependency hash mismatch: " + path.name)
    jars.append(path)
manifest["dependencies"] = {p.name: pins[p.name] for p in jars}
manifest["verification_metadata_sha256"] = digest(metadata_path.read_bytes())
if args.sources_only:
    save_receipt("SOURCES_ONLY")
    raise SystemExit(0)
classpath = ":".join(map(str, jars))
manifest["compile_command"] = ["java", "-Xmx640m", "-cp", classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-Xplugin=" + str(dependencies / "kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar"), "-classpath", classpath, "-d", str(output / "tests.jar"), *map(str, sorted(source.glob("*.kt")))]
save_receipt("COMPILING")
compiled = subprocess.run(manifest["compile_command"], capture_output=True, text=True, timeout=180)
(output / "compile.log").write_text(compiled.stdout + compiled.stderr)
manifest["compile_exit"] = compiled.returncode
if compiled.returncode == 0:
    manifest["test_command"] = ["java", "-Xmx384m", "-javaagent:" + str(dependencies / "byte-buddy-agent-1.18.2.jar"), "-cp", str(output / "tests.jar") + ":" + classpath, "AppSearchDispatchHostRunnerKt"]
    save_receipt("TESTING")
    tested = subprocess.run(manifest["test_command"], capture_output=True, text=True, timeout=60)
    (output / "junit.log").write_text(tested.stdout + tested.stderr)
    manifest["test_exit"] = tested.returncode
    match = re.search(r"Executed (\d+) original methods; failures=(\d+)", tested.stdout)
    if match:
        manifest["tests_run"], manifest["failures"] = map(int, match.groups())
        manifest["passed"] = manifest["tests_run"] - manifest["failures"]
    print(tested.stdout + tested.stderr)
else:
    print(compiled.stdout + compiled.stderr)
if args.negative_control:
    expected = compiled.returncode == 0 and manifest.get("test_exit") == 1 and manifest.get("tests_run") == 1 and manifest.get("failures") == 1 and "expected:<[admission, engine]> but was:<[]>" in tested.stdout
    save_receipt("EXPECTED_REGRESSION_FAILURE" if expected else "NEGATIVE_CONTROL_FAILED")
    raise SystemExit(0 if expected else 1)
save_receipt("PASSED" if compiled.returncode == 0 and manifest.get("test_exit") == 0 else "FAILED")
raise SystemExit(compiled.returncode or manifest.get("test_exit", 1))

#!/usr/bin/env python3
"""Run complete tool budget, effect, projection, measured wrapper and multi-engine recovery owners.

Android transport, catalog, reporting storage, Combined ledger and GitHub service
implementation are explicit fail-fast or inert ports. Native application tests also
cover these owners; this host receipt does not qualify those integrations.
"""
from pathlib import Path
import argparse, hashlib, json, subprocess, xml.etree.ElementTree as ET

parser=argparse.ArgumentParser(description='Compile scoped production sources and their unchanged regression classes')
parser.add_argument('--repository', type=Path, default=next((p for p in Path(__file__).resolve().parents if (p/'AGENTS.md').is_file()), None))
parser.add_argument('--tools', type=Path, required=True)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--extra-jar', type=Path, action='append', default=[])
parser.add_argument('--baseline', help='Use this committed production implementation against current regression tests')
args=parser.parse_args()
root=args.repository
if root is None: parser.error('--repository is required outside the repository')
out=args.output
out.mkdir(parents=True, exist_ok=True)
src=out/'sources'; src.mkdir(exist_ok=True)
for p in src.glob('*.kt'): p.unlink()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes={}; slices={}; ports={}
def read(path):
    s=subprocess.check_output(['git','show',args.baseline+':'+path],cwd=root).decode() if args.baseline and path==base+'agent/ToolExecutionBudget.kt' else (root/path).read_text(); hashes[path]=hashlib.sha256(s.encode()).hexdigest(); return s
def add(path,transform=None):
    s=read(path); t=transform(s) if transform else s
    (src/Path(path).name).write_text(t)
    if transform: slices[path]=hashlib.sha256(t.encode()).hexdigest()
def port(name,s):
    (src/name).write_text(s); ports[name]=hashlib.sha256(s.encode()).hexdigest()
def imports(s):
    return '\n'.join(l for l in s.splitlines() if l.startswith('package ') or l.startswith('import '))+'\n'
for n in ['ToolExecutionBudget','ToolBudgetPolicy','ToolBudgetScope','ToolCallBudgetCheckpoint','ToolMetadataBudget','ToolContractIdentity','ToolContractFingerprint','AgentContractValidation','CompiledToolContract','ToolArgumentNormalization','ToolReconciliationEvidence','ToolReplaySafety','ToolResultEnvelope','ToolResultProjection','ToolObservationRetention','ToolFailureMetadata','ToolExceptionEvidence','ToolProgressTracker','GitHubInvocationReceipt','CombinedToolWork','ProviderToolReplay','ObservedExecutionOutcome','ToolOperationEffect','PolicyShadowObservation','ToolPayloadMetrics','ReplayUtf8','ReplayJsonBytes','IntelligenceEffort','ModelCredentialProjection','ToolBatchCheckpoint','DurableTransitionJournal','ToolResultDeliveryProof','ToolResultCheckpoint','SavedPageReadingIntegrity']:
    add(base+'agent/'+n+'.kt')
add(base+'agent/ResponseDetail.kt')
for owner in ('StudioLookup', 'DirectFactRoute', 'StatusAnswerPolicy', 'AdaptiveIntelligenceController', 'SafetyCriticalIntent'):
    add(base+'agent/'+owner+'.kt')
for owner in ('CurrentTemperature', 'ResearchAcquisitionPlan', 'ReadUrlOrigin', 'SearchAttemptWindow', 'SearchEngineShare', 'SearchFailureNotice',
              'SharedTurnSearch', 'SharedToolCallBroker', 'SharedToolRetention'):
    add(base+'agent/tool/'+owner+'.kt')
# Match the production lookup predicates used by SearchEvidenceContract, without Android dispatch.
def lookup_policy(s):
    kinds = s.index('internal enum class IntelligenceTaskKind')
    return (
        s.splitlines()[0]+'\nimport kotlinx.serialization.json.Json\n'
        +s[kinds:s.index('\n\n/**', kinds)]+'\ninternal object IntelligenceExecutionPolicy {\n'
        +s[s.index('        private val greeting'):s.index('        private fun complex')]
        +s[s.index('        private fun atomicVitalStatusLookup'):s.index('        private fun desiredReviews')]+'}\n'
    )
add(base+'agent/IntelligenceExecutionPolicy.kt', lookup_policy)
add(base+'agent/IntelligenceRecovery.kt')
add(base+'agent/tool/PrimaryReport.kt')
# Use the same format guards as app search. The writer and response
# validation paths are outside this tool recovery fixture.
add(base+'agent/SubjectContext.kt', lambda s: s[:s.index('    fun writer(')]+'}\n')
add(base+'agent/RequestedFinalOutput.kt', lambda s:
    s[:s.index('    fun json()')] + s[s.index('    companion object {'):s.index('        fun fromJson(')] + '    }\n}\n')
add(base+'agent/EditorialEvidence.kt')
add(base+'agent/tool/SearchTopicPlan.kt')
add(base+'agent/tool/ReadUrlFailureReceipt.kt')
add(base+'agent/InstantParallelReader.kt', lambda s:
    s.splitlines()[0]+'\ninternal object InstantParallelReader {\n'
    +s[s.index('        const val ROLE ='):s.index('        /**\n         * Repeated self-')]+'}\n')
add(base+'photos/PhotoGroup.kt', lambda s:
    s.splitlines()[0]+'\nimport kotlinx.serialization.Serializable\nimport kotlinx.serialization.Transient\n'
    +s[s.index('@Serializable\ndata class PhotoGroup'):s.index('/** Correlate only')])
add(base+'agent/tool/GitHubResultViews.kt', lambda s:
    s.splitlines()[0]+'\ninternal object GitHubResultViews {\n'
    +next(line for line in s.splitlines() if 'const val SCHEMA =' in line)+'\n'
    +next(line for line in s.splitlines() if 'val QUERY_OPERATIONS =' in line)+'\n}\n')
add(base+'privacy/ConversationPrivacyContext.kt')
for owner in ('SearchPerformanceBook', 'SearchPerformanceLearning', 'SearchPerformanceRetention'):
    add(base+'research/'+owner+'.kt')
add(base+'privacy/PrivacyModeStore.kt', lambda s:
    s.splitlines()[0]+'\ninternal object PrivacyModeStore {\n'
    +next(line for line in s.splitlines() if 'fun active(): Boolean' in line)+'\n}\n')
add(base+'crawl/CrawlHttpCache.kt')
add(base+'github/GitHubRequestMaterial.kt')
for owner in ('PassageSelection', 'ProResearchPresentation', 'ClaimEvidenceGraph'):
    add(base+'agent/tool/'+owner+'.kt')
def recovery_predicate(s):
    constants=s[s.index("internal object GatewayOutcomeRecovery"):s.index("    class UnreconciledTask")]
    predicate=s[s.index("    fun requiresReconciliation("):s.index("    /** Read persisted task identity")]
    return s.splitlines()[0]+'\n'+constants+predicate+'}\n'
add(base+'agent/GatewayOutcomeRecovery.kt', recovery_predicate)
add(base+'permissions/ScopedToolGrant.kt')
add(base+'model/SearchSafeSearch.kt')
add(base+'model/SearchResultOrder.kt')
add(base+'retrieval/RetrievalDeadline.kt')
for n in ['ToolPreparedExecutionLifecycleTest','ToolExecutionContractIdentityTest','ObservedExecutionOutcomeTest','ToolRecoveryOwnershipTest','ToolResultCheckpointMigrationTest','ToolReconciliationEvidenceTest','ToolProgressAndBudgetTest','ToolResultPreflightTest','ToolOutputBudgetRecoveryTest']:
    add(test+'agent/'+n+'.kt')

for n in ['MeasuredAgentTool','MultiEngineSearchTool','AmazonCombinedTool','WebSearchEngineAdapter','WebSearchEffortParameters','WebSearchResults','SearchResultMerger','SearchSelection','SearchMergePolicy','SearchCandidate','SearchUrlIdentity','SearchEvidenceOutcome','SearchFailureReceipt','SearchFailureRecovery','SearchServiceHealth','SnippetFingerprint','BraveSearchParameters','WebToolClassification','AdaptiveWebSearch','SearchEvidenceContract']:
    add(base+'agent/tool/'+n+'.kt')
for n in ['TrustedSearchRecoveryTest','MeasuredAgentToolTest','AmazonCombinedToolTest']:
    add(test+'agent/tool/'+n+'.kt')
add(base+'amazon/AmazonProducts.kt')
add(base+'agent/tool/AmazonSearchTool.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent.tool\nclass AmazonSearchTool {\n'+s[s.index('    companion object {'):s.index('        private val SORTS')]+ '    }\n}\n')
add(base+'agent/ResearchAcquisitionContext.kt',lambda s:s[:s.index('/** Only physical adapters')])
add(base+'context/ProfileReasoningPreference.kt')
add(base+'context/ReasoningPolicy.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n'+s[s.index('@Serializable\nenum class ReasoningMode'):s.index('\n\n',s.index('@Serializable\nenum class ReasoningMode'))])
add(base+'diagnostics/SearchEffortReceipt.kt')
add(base+'diagnostics/SearchEvidenceReceipt.kt')
add(base+'agent/tool/AgentToolResolver.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport dev.chungjungsoo.gptmobile.data.agent.*\nimport kotlinx.serialization.json.*\n'+s[s.index('data class ResolvedAgentTool('):s.index('class AgentToolResolver')])

add(base+'agent/AgentContracts.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\nsealed interface ProviderEvent {\n'+s[s.index('    data class ToolCall('):s.index('    data class ToolResult(')]+s[s.index('    data class Failed('):s.index('    data class Notice(')]+'}\n'+s[s.index('data class AgentToolWorkflowLink('):s.index('interface AgentProviderSession {')])
add(base+'agent/AgentRunner.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent\n'+s[s.index('data class AgentRunLimits('):s.index('/**\n * Replay compaction')])
add(base+'agent/ToolArgumentValidator.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\ninternal object ToolArgumentValidator {\n'+s[s.index('    fun admission('):s.index('    /** Give the model')]+s[s.index('    private fun validate('):])
add(base+'agent/ToolRoundAdmission.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\n'+s[s.index('internal fun boundedJsonBytes('):s.index('/** A provider protocol violation')])
add(base+'context/RequestAuthorizationGuard.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.context\nimport kotlin.coroutines.*\n'+s[s.index('internal class RequestAuthorizationGuard('):s.index('internal fun AgentProviderSession')])
add(base+'github/RepositoryGraphOperationCatalog.kt')
add(base+'permissions/GitHubAuthorizationBoundary.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.permissions\nimport kotlinx.serialization.json.*\ninternal object GitHubAuthorizationBoundary {\n'+s[s.index('    fun isReplayableRead('):s.index('    /** Selecting a mutable branch')]+ '\n}\n')
# Execute the native envelope parser and its null short-circuit for generic results.
# Actual GitHub compaction remains outside this harness and fails fast.
def generic_replay_slice(code):
    envelope = code[code.index('    fun envelope('):code.index('    fun compact(')]
    short_circuit = code[code.index('    fun compact('):code.index('        val controls =', code.index('    fun compact('))]
    return 'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\ninternal object GitHubReplayRecovery {\n' + \
        ' fun checkpointPage(call: ProviderEvent.ToolCall, result: AgentToolResult): ToolResultContent? { check(!call.name.startsWith("github")); return null }\n' + \
        envelope + short_circuit + '        error("Native GitHub compaction outside this non-GitHub projection fixture")\n    }\n}\n'
add(base+'agent/GitHubReplayRecovery.kt', generic_replay_slice)
# Inert ports are limited to unrelated Android/reporting/storage/backend systems.
# Unexercised dispatch, compaction and Combined ledger entry points fail fast.
port('AgentPorts.kt','''package dev.chungjungsoo.gptmobile.data.agent
import kotlin.coroutines.*
import kotlinx.serialization.json.*
class ProgressDeadlineOutcome
class TaskObjectiveLineage
class ToolRepeatAdmissionEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class ToolInventoryPaginationEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class GitHubSearchValidationEvidence { class Owner; companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class RequiredToolReadinessFailure(val errorCode: String) : Exception()
class ResearchBudget private constructor()
interface ProgressiveCatalogCarrier { val progressiveCatalog: ProgressiveToolCatalog? }
class ProgressiveToolCatalog : AgentTool {
 override val definition: AgentToolDefinition get() = error("Progressive catalog outside fixture")
 override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Progressive catalog outside fixture")
 fun canonicalArguments(arguments: JsonObject): JsonObject = error("Progressive catalog outside fixture")
 companion object { const val NAME = "tool_catalog" }
}
fun AgentTool.argumentCatalog(): ProgressiveToolCatalog? = null
class ToolArgumentRepairBudget {
 fun restore(receipts: Iterable<JsonObject>) { check(receipts.none()) { "Argument repair receipts outside fixture" } }
 fun snapshot(): List<JsonObject> = emptyList()
 fun rejection(callId: String, definition: AgentToolDefinition, arguments: JsonObject, invalid: List<String>, searchValidationOwner: GitHubSearchValidationEvidence.Owner?, catalog: ProgressiveToolCatalog?): AgentToolResult = error("Invalid-argument repair outside fixture")
}
class ToolArgumentRepairScope(val budget: ToolArgumentRepairBudget) : AbstractCoroutineContextElement(Key) { companion object Key : CoroutineContext.Key<ToolArgumentRepairScope> }
object GitHubRecoveryCalls { fun repairSourceRead(call: ProviderEvent.ToolCall, tool: AgentTool): ProviderEvent.ToolCall { check(!call.name.startsWith("github")); return call } }
object GitHubSavedReadProgress { fun cursor(arguments: JsonObject): String? { check("view_cursor" !in arguments); return null } }
object LocalToolTransport {
 fun inherit(target: AgentTool, source: AgentTool) {}
 fun requireExecution(tool: AgentTool) {}
}
class PhoneIndexInterruption(call: ProviderEvent.ToolCall) : AbstractCoroutineContextElement(Key) {
 init { check(!call.name.startsWith("repository_graph")) }
 fun reuseFor(call: ProviderEvent.ToolCall, samePhysicalOwner: Boolean): PhoneIndexInterruption? = null
 fun close(): AgentToolResult? = null
 companion object Key : CoroutineContext.Key<PhoneIndexInterruption> { const val CODE = "LOCAL_INDEX_INTERRUPTED" }
}
data class CombinedExecutionContext(val rootBudgetId: String, val role: String = "CONTRIBUTOR", val profileUid: String? = null, val workItemId: String? = null)
class CombinedBudgetExceeded(val reason: String) : Exception(reason)
class CombinedTurnBudgetStore {
 fun open(context: CombinedExecutionContext): CombinedTurnBudget = error("Combined store outside fixture")
 companion object { fun installedOrNull(): CombinedTurnBudgetStore? = error("Combined store outside fixture") }
}
data class CombinedResourceQuota(val toolOperations: Long = 0)
data class CombinedUsage(val quota: CombinedResourceQuota)
sealed interface CombinedBudgetAdmission { class Denied(val reason: String): CombinedBudgetAdmission; class Granted: CombinedBudgetAdmission }
class CombinedSnapshot(val cancelled: Boolean, val closed: Boolean)
class CombinedTurnBudget {
 fun snapshot(): CombinedSnapshot = error("Combined ledger outside fixture")
 fun assignEvidenceWork(context: CombinedExecutionContext, arguments: String, inspection: Boolean): String? = error("Combined ledger outside fixture")
 fun assignedContext(context: CombinedExecutionContext): CombinedExecutionContext = error("Combined ledger outside fixture")
 fun reserve(context: CombinedExecutionContext, attemptId: String, quota: CombinedResourceQuota, effectFingerprint: String?): CombinedBudgetAdmission = error("Combined ledger outside fixture")
 fun releaseNotDispatched(attemptId: String): Unit = error("Combined ledger outside fixture")
 fun settle(attemptId: String, usage: CombinedUsage): Unit = error("Combined ledger outside fixture")
 fun unknown(attemptId: String, reason: String): Unit = error("Combined ledger outside fixture")
 fun recordDiscovery(item: String, content: String): Unit = error("Combined ledger outside fixture")
 fun recordInspection(item: String, content: String, assigned: Boolean): Boolean = error("Combined ledger outside fixture")
 fun completedAcquisitionBatch(progress: Boolean): Unit = error("Combined ledger outside fixture")
}
object CombinedWorkInventory { fun urls(value: String): List<String> = error("Combined inventory outside fixture") }
fun combinedDigest(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) }
''')
port('ToolOperationPort.kt','''package dev.chungjungsoo.gptmobile.data.agent.tool
import kotlinx.serialization.json.JsonObject
abstract class GitHubTool: dev.chungjungsoo.gptmobile.data.agent.AgentTool
abstract class GitHubOperationTool: dev.chungjungsoo.gptmobile.data.agent.AgentTool {
 val supportsRetainedIntentTargets: Boolean get() = error("GitHub targets outside fixture")
 companion object {
 fun immutableRead(name: String, arguments: JsonObject): Boolean = error("GitHub read sharing outside fixture")
 fun operationName(name: String): String? { check(name == "github_write" || !name.startsWith("github")); return null }
 fun nativeArguments(name: String, arguments: JsonObject): JsonObject? { check(name == "github_write" || !name.startsWith("github")); return null }
} }
''')
add(base+'github/GitHubTaskIntentScope.kt')
port('GitHubPorts.kt','''package dev.chungjungsoo.gptmobile.data.github
import kotlin.coroutines.*
import kotlinx.serialization.json.JsonObject
class GitHubPlanningContext
object GitHubTaskIntent { fun compile(value: String): JsonObject = error("GitHub task intent outside fixture") }
class GitHubReadValidation(reason: String, details: JsonObject) : IllegalArgumentException(reason)
object GitHubMcpIntentAdmission { fun rejection(intent: JsonObject, tool: String, arguments: JsonObject): String? = error("MCP intent admission outside fixture") }
object GitHubIntentAdmission { fun rejection(intent: JsonObject, tool: String, arguments: JsonObject, deferRetainedTargets: Boolean = false): String? = error("GitHub intent admission outside fixture") }
object GitHubChecklistBudget { fun ordinaryVerificationReserve(limit: Int, pending: Int): Int = error("GitHub checklist outside fixture") }
class GitHubRepositoryStateStore {
 suspend fun read(scope: String, key: String): JsonObject? = error("Encrypted preference persistence outside fixture")
 suspend fun write(scope: String, key: String, value: JsonObject): Unit = error("Encrypted preference persistence outside fixture")
 suspend fun remove(scope: String, key: String): Unit = error("Encrypted preference persistence outside fixture")
 companion object { fun digest(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) } }
}
object GitHubEvidenceProjection { fun retainedCheckPage(original: JsonObject, maxBytes: Int): JsonObject = error("GitHub page outside fixture"); fun retainedCiPage(original: JsonObject, maxBytes: Int): JsonObject = error("GitHub CI page outside fixture") }
class GitHubRetryAllowanceExhausted(message: String = "") : Exception(message)
class GitHubRetryAllowance {
 companion object { fun delete(file: java.io.File): Unit = error("GitHub retry deletion outside fixture") }
 class OperationScope : AbstractCoroutineContextElement(Key) {
  val hasDispatchIntent: Boolean get() = error("GitHub retry outside fixture")
  fun receipt(): JsonObject = error("GitHub retry outside fixture")
  companion object Key : CoroutineContext.Key<OperationScope>
 }
}
object GitHubBoundedCheckWait { const val MAX_SECONDS = 30 }
object GitHubWorkspaceClient { val readActions = emptySet<String>() }
''')
port('ResearchPorts.kt','''package dev.chungjungsoo.gptmobile.data.research
import dev.chungjungsoo.gptmobile.data.agent.*
object ResearchTimeouts {
 fun operationMillis(tool: String, timeout: Long): Long = error("Research timeout outside fixture")
 fun isAcademicRead(name: String): Boolean { check(!name.startsWith("deep_research")); return false }
}
object ReaderCapabilityRegistry { fun inspectsEvidence(definition: AgentToolDefinition): Boolean = error("Research inspection outside fixture") }
class ResearchRootRuntime { val policy: ResearchPolicyPort get() = error("Research root policy outside fixture") }
class ResearchPolicyPort { val caching: Boolean get() = error("Research root caching policy outside fixture") }
''')
# Shared search rejects personal data using the app's provenance and context snapshot.
add(base+'permissions/PersonalDataGrant.kt', lambda s:
    s.splitlines()[0]+'\nimport kotlinx.serialization.Serializable\n'
    +s[s.index('@Serializable\nenum class PersonalDataCategory'):s.index('/** Device-local authority')])
add(base+'permissions/PersonalDataProvenance.kt', lambda s:
    s.splitlines()[0]+'\nimport kotlin.coroutines.*\nimport kotlinx.serialization.Serializable\n'
    +'import dev.chungjungsoo.gptmobile.data.research.researchHash\n'
    +s[s.index('@Serializable\ndata class PersonalDataProvenance'):s.index('    fun validateModel(')]+'}\n')
port('PermissionPorts.kt','''package dev.chungjungsoo.gptmobile.data.permissions
class FreeModelToolConsentStore
open class ToolAuthorizationRejected(val code: String, message: String) : Exception(message)
class DuplicateToolAction(val previousState: String): ToolAuthorizationRejected("DUPLICATE_ACTION", "Duplicate approval")
''')
port('ContextPorts.kt','''package dev.chungjungsoo.gptmobile.data.context
class CapturedProviderAuthority(val permissionRevision: String = "")
class PreparationReplayFence: kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 fun dispatched() {}
 companion object Key: kotlin.coroutines.CoroutineContext.Key<PreparationReplayFence>
}
class DispatchPolicyChangedException(val fields: List<String>, val gatewaySelectionChange: String? = null): IllegalStateException("DISPATCH_POLICY_CHANGED: accepted authority changed")
''')
port('PrivacyPorts.kt','''package dev.chungjungsoo.gptmobile.data.privacy
class UnverifiedServiceTransport : Exception() { companion object { const val CODE = "PRIVACY_TRANSPORT_UNVERIFIED" } }
''')
port('NetworkPorts.kt','''package dev.chungjungsoo.gptmobile.data.network
class ProviderLimitDecision
class LocalServiceUnavailableException(val health: ConnectionHealth) : java.io.IOException()
class PrivateMetadataDenied: Exception()
enum class NetworkFailureKind(val code: String) { UNKNOWN("UNKNOWN") }
fun Throwable.isLocalPrivacyPolicyRejection(): Boolean = false
fun networkFailureKind(error: Throwable): NetworkFailureKind = NetworkFailureKind.UNKNOWN
fun sanitizedCauseTypes(error: Throwable): List<String> = generateSequence(error) { it.cause }.take(16).map { it.javaClass.simpleName }.toList()
''')
port('ErrorClassificationPort.kt','''package dev.chungjungsoo.gptmobile.data.network.error
object ErrorClassification { class Result(val errorCode: String); fun classify(error: Throwable): Result = Result(if (generateSequence(error) { it.cause }.any { it is java.net.SocketTimeoutException }) "NETWORK_TIMEOUT" else "APP_ERROR") }
''')
port('DiagnosticPorts.kt','''package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder { fun record(tag: String, message: String, level: String) {} }
internal fun <T> captureIssueReport(block: () -> T): T? = block()
object IssueReportContext {
 fun identifierHash(kind: String, value: String): String? = java.security.MessageDigest.getInstance("SHA-256").digest((kind+":"+value).encodeToByteArray()).joinToString("") { "%02x".format(it) }
 fun exceptionFingerprint(error: Throwable): String? = identifierHash("exception",error.javaClass.name)
}
''')
port('AuditPort.kt','''package dev.chungjungsoo.gptmobile.data.audit
object AppAuditSourceInventory { const val VALIDATOR_SOURCE_DIGEST = "host-fixture-digest" }
''')
port('TelemetryPorts.kt','''package dev.chungjungsoo.gptmobile.data.telemetry.tool
import kotlin.coroutines.*
data class ToolIdentity(val key: String) { companion object { fun of(name: String) = ToolIdentity(name) } }
enum class ToolOutcome { UNKNOWN, SUCCESS, FAILURE, CANCELED }
enum class ToolDelivery { FAILED, DELIVERED, TRUNCATED, PENDING }
class ToolStatisticsProfile(val uid: String) : AbstractCoroutineContextElement(Key) { companion object Key : CoroutineContext.Key<ToolStatisticsProfile> }
class ToolStatisticsContext(repo: ToolStatisticsRepository, val invocationId: String, key: String, profile: String, root: String): AbstractCoroutineContextElement(Key) { companion object Key : CoroutineContext.Key<ToolStatisticsContext> }
class ToolDeliveryReceipt: AbstractCoroutineContextElement(Key) {
 fun pending(id: String, repo: ToolStatisticsRepository): Unit = error("Telemetry delivery outside fixture")
 companion object Key : CoroutineContext.Key<ToolDeliveryReceipt>
}
class ToolStatisticsRepository {
 suspend fun begin(identity: ToolIdentity, profile: String, root: String, owner: String, callId: String): String = error("Telemetry storage outside fixture")
 suspend fun rejectedBeforeDispatch(id: String?): Unit = error("Telemetry storage outside fixture")
 suspend fun complete(id: String?, execution: ToolOutcome, delivery: ToolDelivery, reason: String?, elapsed: Long?, shared: Boolean, producer: String?): Unit = error("Telemetry storage outside fixture")
}
''')
port('DelegationPorts.kt','''package dev.chungjungsoo.gptmobile.data.delegation
import kotlin.coroutines.*
class DelegationCancellationContext(val rootWorkId: String, val generationId: String, val record: Record?) : AbstractCoroutineContextElement(Key) {
 class Record(val origin: Origin)
 enum class Origin { PARENT_CANCELLED }
 companion object Key : CoroutineContext.Key<DelegationCancellationContext>
}
''')
port('CatalogPort.kt','''package dev.chungjungsoo.gptmobile.data.catalog
object McpPresetCatalog { class Preset(val webSearchToolNames: List<String>); val presets = emptyList<Preset>() }
''')
port('ResearchHashPort.kt','''package dev.chungjungsoo.gptmobile.data.research
fun researchHash(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
''')
# Compile the actual connection classifications, without live endpoint probes.
add(base+'network/LocalServiceHealth.kt', lambda s:
    s.splitlines()[0]+'\nimport java.net.ConnectException\n'
    +s[s.index('enum class ConnectionHealth'):s.index('    private data class State(')]
    +s[s.index('    fun classify(failure:'):s.index('    fun recordFailure(')]+'}\n')
port('CrawlPagePort.kt','''package dev.chungjungsoo.gptmobile.data.crawl
class CrawlPage(val url: String, val finalUrl: String, val retrievedAt: Long, val httpCache: kotlinx.serialization.json.JsonObject?)
''')

add(base+'agent/GitHubToolHandoff.kt',lambda code: imports(code)+code[code.index('internal data class ToolHandoffReceipt('):code.index('internal object GitHubToolHandoff')])
add(base+'agent/LocalMemoryWait.kt',lambda code:'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.Serializable\n'+code[code.index('@Serializable\ndata class MemoryToolCheckpoint('):code.index('@Serializable\ndata class MemoryOutputCheckpoint(')])
port('AtomicFilePort.kt','''package android.util
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
/** Host-only file publication shim. Android AtomicFile power-loss semantics are not qualified. */
class AtomicFile(private val file: File) {
 fun openRead() = FileInputStream(file)
 fun startWrite(): FileOutputStream { file.parentFile.mkdirs(); return FileOutputStream(File(file.path + ".new")) }
 fun finishWrite(stream: FileOutputStream) { stream.fd.sync(); stream.close(); java.nio.file.Files.move(File(file.path + ".new").toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
 fun failWrite(stream: FileOutputStream) { stream.close(); File(file.path + ".new").delete() }
 fun delete() { file.delete(); File(file.path + ".new").delete(); File(file.path + ".bak").delete() }
}
''')
port('RobolectricRunnerPort.kt','''package org.robolectric
/** Plain JVM runner only; Android surface behavior is explicitly outside this receipt. */
class RobolectricTestRunner(testClass: Class<*>): org.junit.runners.BlockJUnit4ClassRunner(testClass)
''')
port('CheckpointPorts.kt','''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.serialization.json.*
class ProviderRecoveryFailure(val code: String, val correlation: JsonObject = JsonObject(emptyMap())): IllegalStateException(code) {
 companion object { fun require(value: Boolean, code: String, correlation: JsonObject) { if (!value) throw ProviderRecoveryFailure(code, correlation) } }
}
internal object GitHubProviderReplayEvidence {
 fun journalDigest(receipts: List<ToolHandoffReceipt>): String? = error("Provider wait outside fixture")
 fun digest(receipts: List<ToolHandoffReceipt>): String = error("Provider wait outside fixture")
 fun legacyEvidenceMatches(receipts: List<ToolHandoffReceipt>, digest: String): Boolean = error("Provider wait outside fixture")
 fun reconciledJournalDigest(checkpoint: JsonObject, receipts: List<ToolHandoffReceipt>): String? = error("Provider wait outside fixture")
 fun settledHandoffDigest(checkpoint: JsonObject, receipts: List<ToolHandoffReceipt>): String? = error("Provider wait outside fixture")
}
internal object SavedPageReading {
 fun recoverValidReading(value: JsonObject, fingerprints: Map<String, String>, delivered: Map<String, String>): JsonObject? = error("Saved page repair outside fixture")
 fun validate(value: JsonObject, identities: Map<String, String>, delivered: Map<String, String>): Unit = error("Saved page outside fixture")
 fun recoverAuthorizedSources(value: JsonObject, identities: Map<String, String>, delivered: Map<String, String>): SavedPageReadingRecovery = error("Saved page quarantine outside fixture")
 fun requireAppend(previous: JsonObject?, next: JsonObject, ids: Set<String>): Unit = error("Saved page outside fixture")
 fun fingerprints(value: JsonObject?): Set<String> { check(value == null); return emptySet() }
}
object ToolExchangeCompactor {
 fun compact(exchanges: List<AgentToolExchange>, maxTokens: Int, perResult: Int): List<AgentToolExchange> { check(exchanges.flatMap { it.results }.all { ToolHandoffReceipt.payload(it.content).length < minOf(maxTokens, perResult) }); return exchanges }
 fun isReplayPlaceholder(value: ToolResultContent): Boolean = error("Projection compaction outside fixture")
 fun isTextExcerpt(value: ToolResultContent): Boolean = error("Projection compaction outside fixture")
 class RenderCache { class Measurement(val digest: String); fun measure(value: ToolResultContent): Measurement = error("Compaction cache outside fixture") }
}
''')
add(base+'github/GitHubOperationFamily.kt')
add(base+'github/GitHubInventoryQuery.kt', lambda s: s[:s.index('    /** These endpoints')]+'}\n')
port('CheckpointGitHubPorts.kt','''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.JsonElement
object GitHubEvidenceBook { fun digest(value: String): String = GitHubRepositoryStateStore.digest(value) }
object GitHubBranchTransition {
 class Transition(val branch: String)
 fun verified(repository: String, name: String, arguments: kotlinx.serialization.json.JsonObject, result: JsonElement?, success: Boolean): Transition? = error("GitHub branch transition outside fixture")
}
''')
port('CheckpointNetworkPort.kt','''package dev.chungjungsoo.gptmobile.data.network
class GitHubProviderCheckpoint(val binding: String) { fun matches(checkpoint: kotlinx.serialization.json.JsonObject): Boolean = error("Provider checkpoint outside fixture") }
''')
port('CheckpointToolPort.kt','''package dev.chungjungsoo.gptmobile.data.agent.tool
object GitHubDecisionTool { const val NAME = "github_decide"; const val PENDING = "GITHUB_CHOICE_PENDING" }
''')
for owner in ('IntelligenceMemoryPressure', 'DiagnosticCaptureMemoryPolicy', 'DiagnosticExportMemory', 'JavaHeapWorkGate', 'IntelligencePreparationMemory', 'BackgroundPreparationSignal'):
    add(base+'diagnostics/'+owner+'.kt')
add(test+'diagnostics/AmpleDiagnosticMemory.kt')
# The plain JVM runner does not provision an Android SDK.
port('RobolectricConfigPort.kt','''package org.robolectric.annotation
annotation class Config(val sdk: IntArray)
''')

add(base+'database/entity/ToolEvent.kt')
port('RoomPorts.kt','''package androidx.room
annotation class Entity(val tableName: String, val foreignKeys: Array<ForeignKey> = [], val indices: Array<Index> = [])
annotation class ForeignKey(val entity: kotlin.reflect.KClass<*>, val parentColumns: Array<String>, val childColumns: Array<String>, val onDelete: Int) { companion object { const val CASCADE = 5 } }
annotation class Index(val value: Array<String>, val unique: Boolean = false)
annotation class PrimaryKey
annotation class ColumnInfo(val name: String)
''')
port('AgentRunEntityPort.kt','''package dev.chungjungsoo.gptmobile.data.database.entity
class AgentRun
''')

jars=[args.tools/n for n in ['kotlin-compiler-embeddable-2.4.20.jar','kotlin-stdlib-2.4.20.jar','kotlin-reflect-1.6.10.jar','kotlin-script-runtime-2.4.20.jar','kotlinx-coroutines-core-jvm-1.11.0.jar','kotlinx-coroutines-test-jvm-1.11.0.jar','kotlinx-serialization-core-jvm-1.11.0.jar','kotlinx-serialization-json-jvm-1.11.0.jar','annotations-23.0.0.jar','junit-4.13.2.jar','hamcrest-core-1.3.jar','kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar']]+args.extra_jar
checksums=ET.parse(root/'gradle/verification-metadata.xml').getroot()
allowed={}
for artifact in (n for n in checksums.iter() if n.tag.split('}')[-1]=='artifact'):
    allowed.setdefault(artifact.attrib['name'],set()).update(n.attrib['value'] for n in artifact if n.tag.split('}')[-1]=='sha256')
jar_hashes={}
for jar in jars:
    digest=hashlib.sha256(jar.read_bytes()).hexdigest()
    if digest not in allowed.get(jar.name,set()): raise SystemExit('Unverified dependency: '+jar.name)
    jar_hashes[jar.name]=digest
cp=':'.join(map(str,jars))
cmd=['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(args.tools/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt')))
r=subprocess.run(cmd,text=True,capture_output=True); (out/'compile.log').write_text(r.stdout+r.stderr)
if r.returncode: print(r.stdout+r.stderr); raise SystemExit(r.returncode)
for path, expected in hashes.items():
    if not args.baseline and hashlib.sha256((root/path).read_bytes()).hexdigest() != expected:
        raise SystemExit('Source changed during verification: '+path)
classes=['dev.chungjungsoo.gptmobile.data.agent.'+n for n in ['ToolPreparedExecutionLifecycleTest','ToolExecutionContractIdentityTest','ObservedExecutionOutcomeTest','ToolRecoveryOwnershipTest','ToolResultCheckpointMigrationTest','ToolReconciliationEvidenceTest','ToolProgressAndBudgetTest','ToolResultPreflightTest','ToolOutputBudgetRecoveryTest','tool.TrustedSearchRecoveryTest','tool.MeasuredAgentToolTest','tool.AmazonCombinedToolTest']]
t=subprocess.run(['java','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+classes,text=True,capture_output=True); (out/'junit.log').write_text(t.stdout+t.stderr)
(out/'receipt.json').write_text(json.dumps({'source_revision':subprocess.check_output(['git','rev-parse','HEAD'],cwd=root,text=True).strip(),'source_state':'Working tree hashes bind the executed source bytes.','runner_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'baseline_revision':args.baseline,'dependency_sha256':jar_hashes,'source_sha256':hashes,'slices_sha256':slices,'ports_sha256':ports,'compile_exit':r.returncode,'test_exit':t.returncode,'test_classes':classes,'scope':'Complete ToolBatchCheckpoint and DurableTransitionJournal with explicit host AtomicFile/compaction/backend ports; no Android power-loss qualification. Complete ToolExecutionBudget, MultiEngineSearchTool, AmazonCombinedTool, AmazonProducts, MeasuredAgentTool, trusted effect, observation and passive shadow with production contract, normalization, schema compiler, receipts, failure metadata, output bounding and replay guard. Complete lifecycle, identity, progress, UTF-8 projection, source-preflight and output-scope persistence/aggregation test classes. Native envelope parsing and the non-GitHub compaction short-circuit execute exact source; real GitHub compaction fails fast. Incoming SavedPageReadingIntegrity types and native research cache-gate declaration compile, but saved-page quarantine and Research root policy use fail-fast ports and are not exercised. Combined ledger, GitHub operations/catalog, native transport and telemetry persistence are outside this fixture; physical Android/DEX unqualified.'},indent=2)+'\n')
print(t.stdout+t.stderr); raise SystemExit(t.returncode)

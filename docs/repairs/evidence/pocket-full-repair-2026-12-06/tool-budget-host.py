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
for n in ['ToolExecutionBudget','ToolBudgetPolicy','ToolBudgetScope','ToolCallBudgetCheckpoint','ToolContractIdentity','ToolContractFingerprint','AgentContractValidation','CompiledToolContract','ToolArgumentNormalization','ToolReconciliationEvidence','ToolReplaySafety','ToolResultEnvelope','ToolResultProjection','ToolObservationRetention','ToolFailureMetadata','ToolExceptionEvidence','ToolProgressTracker','GitHubInvocationReceipt','CombinedToolWork','ProviderToolReplay']:
    add(base+'agent/'+n+'.kt')
add(base+'permissions/ScopedToolGrant.kt')
for n in ['ToolPreparedExecutionLifecycleTest','ToolExecutionContractIdentityTest']:
    add(test+'agent/'+n+'.kt')
add(base+'agent/AgentContracts.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\nsealed interface ProviderEvent {\n'+s[s.index('    data class ToolCall('):s.index('    data class ToolResult(')]+s[s.index('    data class Failed('):s.index('    data class Notice(')]+'}\n'+s[s.index('data class AgentToolWorkflowLink('):s.index('interface AgentProviderSession {')])
add(base+'agent/AgentRunner.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent\n'+s[s.index('data class AgentRunLimits('):s.index('/**\n * Replay compaction')])
add(base+'agent/ToolArgumentValidator.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\ninternal object ToolArgumentValidator {\n'+s[s.index('    fun admission('):s.index('    /** Give the model')]+s[s.index('    private fun validate('):])
add(base+'agent/ToolRoundAdmission.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\n'+s[s.index('internal fun boundedJsonBytes('):s.index('/** A provider protocol violation')])
add(base+'context/RequestAuthorizationGuard.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.context\nimport kotlin.coroutines.*\n'+s[s.index('internal class RequestAuthorizationGuard('):s.index('internal fun AgentProviderSession')])
add(base+'permissions/GitHubAuthorizationBoundary.kt',lambda s:'package dev.chungjungsoo.gptmobile.data.permissions\nimport kotlinx.serialization.json.*\ninternal object GitHubAuthorizationBoundary {\n'+s[s.index('    fun isReplayableRead('):s.index('    /** Selecting a mutable branch')]+ '\n}\n')
# Inert ports are limited to unrelated Android/reporting/storage/backend systems.
# Unexercised dispatch, compaction and Combined ledger entry points fail fast.
port('AgentPorts.kt','''package dev.chungjungsoo.gptmobile.data.agent
import kotlin.coroutines.*
import kotlinx.serialization.json.*
class ToolPayloadMetrics
class ProgressDeadlineOutcome
class CheckpointRestoreObjective
class ToolRepeatAdmissionEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class ToolInventoryPaginationEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class GitHubSearchValidationEvidence { class Owner; companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class RequiredToolReadinessFailure(val errorCode: String) : Exception()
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
object GitHubReplayRecovery {
 fun envelope(content: ToolResultContent): JsonObject? = error("GitHub replay checkpoint outside fixture")
 fun compact(content: ToolResultContent, maxTokens: Int): ToolResultContent? = error("GitHub replay compaction outside fixture")
}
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
fun combinedDigest(value: String): String = error("Combined fingerprint outside fixture")
''')
port('ToolOperationPort.kt','''package dev.chungjungsoo.gptmobile.data.agent.tool
import kotlinx.serialization.json.JsonObject
object GitHubOperationTool {
 fun operationName(name: String): String? { check(!name.startsWith("github")); return null }
 fun nativeArguments(name: String, arguments: JsonObject): JsonObject? { check(!name.startsWith("github")); return null }
}
''')
port('GitHubPorts.kt','''package dev.chungjungsoo.gptmobile.data.github
import kotlin.coroutines.*
import kotlinx.serialization.json.JsonObject
object GitHubChecklistBudget { fun ordinaryVerificationReserve(limit: Int, pending: Int): Int = error("GitHub checklist outside fixture") }
object GitHubRepositoryStateStore { fun digest(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { "%02x".format(it) } }
object GitHubEvidenceProjection { fun retainedCheckPage(original: JsonObject, maxBytes: Int): JsonObject = error("GitHub page outside fixture") }
class GitHubRetryAllowanceExhausted : Exception()
class GitHubRetryAllowance {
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
''')
port('PermissionPorts.kt','''package dev.chungjungsoo.gptmobile.data.permissions
class PersonalDataProvenance
open class ToolAuthorizationRejected(val code: String, message: String) : Exception(message)
class DuplicateToolAction(val previousState: String): ToolAuthorizationRejected("DUPLICATE_ACTION", "Duplicate approval")
''')
port('ContextPorts.kt','''package dev.chungjungsoo.gptmobile.data.context
class CapturedProviderAuthority
class DispatchPolicyChangedException(val fields: List<String>, val gatewaySelectionChange: String? = null): IllegalStateException("DISPATCH_POLICY_CHANGED: accepted authority changed")
''')
port('PrivacyPorts.kt','''package dev.chungjungsoo.gptmobile.data.privacy
class UnverifiedServiceTransport : Exception() { companion object { const val CODE = "PRIVACY_TRANSPORT_UNVERIFIED" } }
''')
port('NetworkPorts.kt','''package dev.chungjungsoo.gptmobile.data.network
class ProviderLimitDecision
class PrivateMetadataDenied: Exception()
enum class NetworkFailureKind(val code: String) { UNKNOWN("UNKNOWN") }
fun Throwable.isLocalPrivacyPolicyRejection(): Boolean = false
fun networkFailureKind(error: Throwable): NetworkFailureKind = error("Network classifier outside fixture")
fun sanitizedCauseTypes(error: Throwable): List<String> = generateSequence(error) { it.cause }.take(16).map { it.javaClass.simpleName }.toList()
''')
port('ErrorClassificationPort.kt','''package dev.chungjungsoo.gptmobile.data.network.error
object ErrorClassification { class Result(val errorCode: String); fun classify(error: Throwable): Result = error("Network classifier outside fixture") }
''')
port('DiagnosticPorts.kt','''package dev.chungjungsoo.gptmobile.data.diagnostics
object AppLogRecorder { fun record(tag: String, message: String, level: String) {} }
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
class ToolStatisticsContext(repo: ToolStatisticsRepository, id: String, key: String, profile: String, root: String): AbstractCoroutineContextElement(Key) { companion object Key : CoroutineContext.Key<ToolStatisticsContext> }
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
jars=sorted(args.tools.glob('*.jar'))+args.extra_jar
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
cmd=['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt')))
r=subprocess.run(cmd,text=True,capture_output=True); (out/'compile.log').write_text(r.stdout+r.stderr)
if r.returncode: print(r.stdout+r.stderr); raise SystemExit(r.returncode)
classes=['dev.chungjungsoo.gptmobile.data.agent.'+n for n in ['ToolPreparedExecutionLifecycleTest','ToolExecutionContractIdentityTest']]
t=subprocess.run(['java','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+classes,text=True,capture_output=True); (out/'junit.log').write_text(t.stdout+t.stderr)
(out/'receipt.json').write_text(json.dumps({'baseline_revision':args.baseline,'dependency_sha256':jar_hashes,'source_sha256':hashes,'slices_sha256':slices,'ports_sha256':ports,'compile_exit':r.returncode,'test_exit':t.returncode,'scope':'Complete ToolExecutionBudget with production contract, normalization, schema compiler, receipts, failure metadata, output bounding and replay guard. Complete lifecycle and identity test classes. Combined ledger, GitHub operations/catalog, native transport and telemetry persistence are outside this fixture; physical Android/DEX unqualified.'},indent=2)+'\n')
print(t.stdout+t.stderr); raise SystemExit(t.returncode)

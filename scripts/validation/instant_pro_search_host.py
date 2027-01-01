#!/usr/bin/env python3
"""Execute whole search acquisition/aggregation owners and shared regression cases on the JVM.

Real AdaptiveWebSearch, MultiEngineSearchTool, adapters, parsing/merging, evidence contract,
and AppAssistedSearch run with callback engines/readers. Trace persistence, Android UI,
marketplace discovery, transport exception classification and full ToolExecutionBudget
binding are explicit boundary ports; this receipt does not qualify those integrations.
The delivery fixture additionally compiles exact repository manifest argument, ledger
privacy/context-construction, serializer capture and terminal receipt insertion slices.
SharedTurnSearch, SharedToolCallBroker and SharedToolRetention execute with real
query policy and cache logic. HTTP observations, model streaming, Android profile
admission, database persistence and the rest of accounting remain boundary ports.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--provider-transport', action='store_true', help='Also execute native provider HTTP owners against loopback servers with pinned Ktor CIO.')
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    pins = json.loads((root / 'docs/repairs/evidence/open-issues-2026-12-12/adaptive-search-receipt.json').read_text())['dependencies']
    jars = [args.dependencies / name for name in pins]
    for jar in jars:
        if digest(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    if args.provider_transport:
        names = ['kotlinx-io-core-jvm-0.9.1.jar', 'kotlinx-io-bytestring-jvm-0.9.1.jar', 'slf4j-api-2.0.19.jar', 'jsoup-1.23.2.jar']
        names += [name + '-3.6.0.jar' for name in ('ktor-client-core-jvm', 'ktor-client-cio-jvm', 'ktor-client-content-negotiation-jvm',
                  'ktor-events-jvm', 'ktor-http-jvm', 'ktor-http-cio-jvm', 'ktor-io-jvm', 'ktor-utils-jvm', 'ktor-network-jvm',
                  'ktor-network-tls-jvm', 'ktor-openapi-schema-jvm', 'ktor-websockets-jvm', 'ktor-websocket-serialization-jvm', 'ktor-serialization-jvm',
                  'ktor-serialization-kotlinx-jvm', 'ktor-serialization-kotlinx-json-jvm', 'ktor-sse-jvm')]
        metadata = ET.parse(root / 'gradle/verification-metadata.xml')
        for name in names:
            jar = args.dependencies / name
            actual = digest(jar.read_bytes())
            approved = {entry.get('value') for entry in metadata.findall(f".//{{*}}artifact[@name='{name}']/{{*}}sha256")}
            if actual not in approved:
                raise SystemExit('Repository-pinned transport dependency mismatch: ' + name)
            jars.append(jar)
            pins[name] = actual
    receipt = {'scope': __doc__, 'whole_files': {}, 'declaration_slices': {}, 'ports': {}, 'dependencies': pins,
               'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'source_state': 'Working-tree hashes identify executed owners.', 'runner_sha256': digest(Path(__file__).read_bytes())}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
    header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def selected(path, first, last):
        raw = (root / base / path).read_bytes()
        text = raw.decode()
        start = text.index(first)
        body = text[start:text.index(last, start)]
        receipt['declaration_slices'][path + '#' + first] = {'source_sha256': digest(raw), 'compiled_sha256': digest(body.encode()), 'start': first, 'end': last}
        return body

    owners = ['network/SearchEvidenceDispatch.kt', 'model/AdaptiveAnswerLayout.kt', 'agent/tool/ProResearchPresentation.kt', 'agent/AdaptiveIntelligenceController.kt', 'agent/tool/ResearchAcquisitionPlan.kt', 'agent/tool/ReadUrlOrigin.kt', 'agent/tool/ProDiscoveryStopPolicy.kt', 'research/academic/ResearchConnectivityGate.kt',
              'agent/tool/ReadUrlFailureReceipt.kt', 'model/SearchSafeSearch.kt', 'model/SearchResultOrder.kt', 'agent/ToolOperationEffect.kt', 'agent/ObservedExecutionOutcome.kt', 'agent/IntelligenceEffort.kt', 'agent/SourceAcquisitionIntent.kt', 'retrieval/RetrievalDeadline.kt', 'context/ProfileReasoningPreference.kt', 'diagnostics/SearchEffortReceipt.kt', 'diagnostics/SearchEvidenceReceipt.kt',
              'agent/ResponseDetail.kt', 'agent/SubjectContext.kt', 'github/GitHubRequestMaterial.kt', 'agent/tool/ClaimEvidenceGraph.kt', 'agent/tool/SearchRace.kt', 'agent/tool/PassageSelection.kt', 'agent/AdaptiveAnswer.kt', 'benchmark/DiscoveryBenchmark.kt',
              'repository/UltraSearchEvidence.kt', 'agent/IntelligenceResearchPacket.kt', 'repository/AppAssistedSearch.kt', 'repository/SearchTaskRecovery.kt', 'research/ScopedSearchEvidenceStore.kt', 'research/UniversalEvidenceMemory.kt', 'agent/tool/AdaptiveWebSearch.kt', 'agent/tool/SearchEvidenceContract.kt',
              'agent/tool/MultiEngineSearchTool.kt', 'agent/tool/WebSearchEngineAdapter.kt', 'agent/tool/WebSearchResults.kt',
              'agent/tool/SearchResultMerger.kt', 'agent/tool/SearchSelection.kt', 'agent/tool/SearchMergePolicy.kt', 'agent/tool/SearchCandidate.kt',
              'agent/tool/SearchUrlIdentity.kt', 'agent/tool/SearchEvidenceOutcome.kt', 'agent/tool/SearchFailureReceipt.kt', 'agent/tool/SearchFailureRecovery.kt',
              'agent/tool/SearchServiceHealth.kt', 'agent/tool/SnippetFingerprint.kt', 'agent/tool/BraveSearchParameters.kt', 'agent/tool/WebToolClassification.kt']
    owners += [
        'agent/EditorialEvidence.kt', 'agent/tool/SearchTopicPlan.kt', 'repository/SearchProgressText.kt',
        'repository/InstantCacheWriteScope.kt', 'photos/PhotoIntent.kt',
        'agent/tool/SharedTurnSearch.kt', 'agent/tool/SharedToolCallBroker.kt', 'agent/tool/SharedToolRetention.kt',
        'crawl/CrawlHttpCache.kt', 'agent/SafetyCriticalIntent.kt', 'agent/DirectFactRoute.kt', 'agent/ToolContractFingerprint.kt',
        'agent/StatusAnswerPolicy.kt', 'agent/tool/CurrentTemperature.kt', 'agent/tool/PageClutter.kt',
        'agent/tool/SearchAttemptWindow.kt', 'agent/tool/SearchEngineShare.kt', 'agent/tool/SearchFollowUp.kt', 'agent/tool/SearchFailureNotice.kt',
        'agent/tool/PublicSearchPage.kt', 'research/ResearchTimeouts.kt', 'repository/SearchAnswerGuidance.kt',
    ]
    search_tests = ('SearchFollowUpTest', 'SharedTurnSearchTest', 'SearchResultMergerTest', 'SearchSelectionTest', 'SearchUrlIdentityTest', 'SnippetFingerprintTest')
    for name in search_tests:
        whole(testbase + 'agent/tool/' + name + '.kt')
    if args.provider_transport:
        owners += ['agent/tool/WebSearchTool.kt']
    for path in owners:
        whole(base + path)
    for path in ['repository/UltraSearchEvidencePacketTest.kt', 'repository/SearchAnswerGuidanceTest.kt', 'photos/PhotoIntentTest.kt', 'network/SearchEvidenceDispatchTest.kt', 'agent/tool/ReadUrlFailureReceiptTest.kt', 'research/ScopedSearchEvidenceStoreTest.kt', 'agent/tool/AdaptiveDiscoveryTest.kt', 'agent/tool/AdaptiveWebSearchTest.kt', 'agent/tool/ProDiscoveryStopPolicyTest.kt', 'agent/tool/SearchEvidenceContractTest.kt', 'agent/tool/SearchFilterPolicyTest.kt', 'repository/AppSearchAcquisitionCases.kt']:
        whole(testbase + path)
    if args.provider_transport:
        whole(testbase + 'agent/tool/WebSearchToolTest.kt')
    declarations = {
        'Keep.kt': 'package androidx.annotation\nannotation class Keep\n',
        'PhotoGroup.kt': header('photos') + 'import kotlinx.serialization.Serializable\nimport kotlinx.serialization.Transient\n' +
            selected('photos/PhotoGroup.kt', '@Serializable\ndata class PhotoGroup', '/** Correlate only'),
        'ClarificationAnswer.kt': header('model') + selected('model/QuestionFrequency.kt', 'internal object ClarificationAnswer {', '    const val DESIGN') + '}\n',
        'AutomaticEditorialPhotos.kt': header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.photos.PhotoIntent\nimport dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort\n' +
            selected('agent/tool/ShowPhotosTool.kt', 'internal object AutomaticEditorialPhotos {', '\n}') + '\n}\n',
        'InstantReaderPolicy.kt': header('agent') + 'internal object InstantParallelReader {\n' +
            selected('agent/InstantParallelReader.kt', '        const val ROLE =', '        /**\n         * Repeated self-contained') + '}\n',
        'RequestedFinalOutput.kt': selected('agent/RequestedFinalOutput.kt', 'package dev.chungjungsoo.gptmobile.data.agent', '    fun json()') +
            selected('agent/RequestedFinalOutput.kt', '    companion object {', '        fun fromJson(') + '    }\n}\n',
        'VisualPolicy.kt': header('model') + 'internal object AnswerDataset {\n' +
            selected('model/AnswerDataset.kt', '        private val textOnly =', '        private const val STATUS_HINT') +
            selected('model/AnswerDataset.kt', '        fun allowsAutomaticVisuals(', '        fun proVisualInstruction(') +
            '}\n' + selected('model/TimelinePanels.kt', 'internal object TimelinePanels {', '\n    private val explicit') + '}\n',
        'IntelligenceLookup.kt': header('agent') + 'import kotlinx.serialization.json.Json\n' +
            selected('agent/IntelligenceExecutionPolicy.kt', 'internal enum class IntelligenceTaskKind', '\n\n/**') + '\n' +
            'internal object IntelligenceExecutionPolicy {\n' +
            selected('agent/IntelligenceExecutionPolicy.kt', '        private val greeting', '        private fun complex') +
            selected('agent/IntelligenceExecutionPolicy.kt', '        private fun atomicVitalStatusLookup', '        private fun desiredReviews') + '}\n',
        'ResearchCaching.kt': header('agent') + selected('agent/ResearchAcquisitionContext.kt', 'internal suspend fun researchCaptureCachingAllowed()', '/** Only physical adapters'),
        'AgentContracts.kt': header('agent') + selected('agent/AgentContracts.kt', 'data class AgentToolWorkflowLink(', 'data class AgentToolExchange('),
        'ToolResultEnvelope.kt': header('agent') + 'internal object ToolResultEnvelope {\n' +
            selected('agent/ToolResultEnvelope.kt', '    fun error(callId:', '\n    fun encode(') +
            selected('agent/ToolResultEnvelope.kt', '    val unknownOutcomeCodes =', '\n    fun isAuthorizationRejection') + '}\n',
        'ToolFailureMetadata.kt': header('agent') + 'internal object ToolFailureMetadata {\n' +
            selected('agent/ToolFailureMetadata.kt', '    fun waitingForUserChoice(', '    private fun causes') +
            '\nfun retryable(result: AgentToolResult): Boolean = error("Generic failure metadata outside this acquisition fixture")\n}\n',
        'ContractVersion.kt': header('agent') + selected('agent/AgentContractValidation.kt', 'data class AgentContractVersion(', '\ninternal '),
        'ReasoningMode.kt': header('context') + 'import kotlinx.serialization.Serializable\n' + selected('context/ReasoningPolicy.kt', '@Serializable\nenum class ReasoningMode', '\n\n'),
        'ScriptShell.kt': header('agent.tool') + selected('agent/tool/LocalResearchWorkflow.kt', 'internal fun looksLikeConsentOrScriptShell(', '\nprivate data class PageReadAttempt'),
        'BudgetSnapshot.kt': header('agent') + 'class ToolExecutionBudget {\n' + selected('agent/ToolExecutionBudget.kt', '    data class Snapshot(', '\n    fun snapshot()') + '\n}\n'
    }
    for name, body in declarations.items():
        (source / name).write_text(body)
    ledger_context = selected('accounting/InvocationLedger.kt', '            val invocationContext =', '            // On-device inference')
    repository_manifest = selected('repository/ChatRepositoryImpl.kt', '                preparedSearchEvidence = searchDelivery', '\n            )')
    serialized_search = selected('context/RequestDispatchContext.kt', '        val parsed by lazy', '        if (inspectGitHubSource')
    delivery_receipt = selected('context/RequestDispatchContext.kt', '    fun searchDeliveryEvidence():', '\n    /** Rejection is an unsent candidate')
    terminal_search = selected('accounting/InvocationRoundAccounting.kt', '        if (includeSourceDelivery) dispatch.searchDeliveryEvidence()', '\n        val serializedSettings')
    (source / 'SearchDeliveryDispatchSlice.kt').write_text(header('context') + '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.CopyOnWriteArrayList
internal data class SearchHostAdmission(val physicalAttemptId:String?)
internal data class SearchHostHttpEvidence(val requestBodyCompleted:Boolean)
internal data class SearchHostHttpTrace(val requestBodyCompleted:Boolean=false, val provenUnsent:Boolean=false) {
    fun evidence() = SearchHostHttpEvidence(requestBodyCompleted)
}
internal class RequestDispatchContext(candidates:Set<JsonObject>, runId:String?, invocationId:String?, preparedEvidence:Set<JsonObject>,
    researchTrace:Any?, sourceTrace:Any?, objective:Any?, researchEnvelope:Any?,
    private val searchTrace:dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch?,
    private val requiredSearchTrace:dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch?):AbstractCoroutineContextElement(Key) {
    companion object Key:CoroutineContext.Key<RequestDispatchContext> { const val MAX_RETAINED_REQUEST_SETTINGS=64 }
    var requiredSearchEvidenceSerialized = false
    private val searchDeliveries=CopyOnWriteArrayList<JsonObject>()
    private val omittedSearchDeliveries=java.util.concurrent.atomic.AtomicLong()
    val attemptTraces=java.util.concurrent.ConcurrentHashMap<String,SearchHostHttpTrace>()
    fun serialized(payload:String, receipt:SearchHostAdmission) {
''' + serialized_search + '\n    }\n' + delivery_receipt + '\n}\n')
    (source / 'SearchDeliveryLedgerSlice.kt').write_text(header('accounting') + '''
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatch
private class SearchHostResult(val assistMetadata:Set<JsonObject> = emptySet())
private class SearchHostExchange(val results:List<SearchHostResult> = emptyList())
private class SearchHostRecord(val id:String)
internal suspend fun searchInvocationDispatch(preparedSearchEvidence:SearchEvidenceDispatch?, kind:String="writer", requiredInstantFixtureEvidence:SearchEvidenceDispatch?=null):RequestDispatchContext {
    val exchanges=emptyList<SearchHostExchange>()
    val parentRunId="search-run"
    val record=SearchHostRecord("search-invocation")
    val preparedAssistEvidence=emptySet<JsonObject>()
    val researchTrace:Any?=null
    val objective:Any?=null
''' + ledger_context + '''
    return dispatch
}
internal suspend fun repositorySearchDispatch(searchDelivery:SearchEvidenceDispatch?):RequestDispatchContext = searchInvocationDispatch(
''' + repository_manifest + '''
)
internal fun searchTerminalEvidence(dispatch:RequestDispatchContext):JsonObject = buildJsonObject {
    val includeSourceDelivery=true
''' + terminal_search + '\n}\n')
    ports = {
        'AgentPorts.kt': header('agent') + '''
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
sealed interface ProviderEvent {
    data class ToolCall(val callId: String, val name: String, val arguments: JsonObject): ProviderEvent
    data class TextDelta(val text: String, val lineage: OutputLineage): ProviderEvent
    object Failed: ProviderEvent
    object ToolResult: ProviderEvent
    object Completed: ProviderEvent
}
class AgentToolExchange
interface AgentProviderSession {
    fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): kotlinx.coroutines.flow.Flow<ProviderEvent>
}
object LocalToolTransport { fun inherit(owner: Any, source: Any) {} }
class ToolPayloadMetrics(val timingSource: String? = null)
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
interface ApprovedReadOnlyAgentTool { val approvedReadOnly: Boolean }
object ToolExceptionEvidence { fun attach(result: AgentToolResult, error: Throwable, observedStage: String): AgentToolResult = result }

''',
        'SecretVaultPort.kt': header('security') + 'interface SecretVault { suspend fun put(secretRef: String, secret: ByteArray); suspend fun read(secretRef: String): ByteArray?; suspend fun delete(secretRef: String) }\n',
        'InjectPort.kt': 'package javax.inject\nannotation class Inject\nannotation class Singleton\n',
        'PersonalDataPort.kt': header('permissions') + '''
class PersonalDataProvenance(val sourceToolId: String?, val sourceProfileUid: String?, val sourceRef: String?,
    val sourceConnectionUid: String?, val categories: Set<String>, val sourceRecipients: List<String>)
class PersonalDataContext : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PersonalDataContext>
    fun snapshot(): List<PersonalDataProvenance> = emptyList()
}
''',
        'CrawlPagePort.kt': header('crawl') + '''
class CrawlPage(val url: String, val finalUrl: String, val retrievedAt: Long, val httpCache: JsonObject?)
''',
        'MemoryPort.kt': header('diagnostics') + '''
interface IntelligenceMemoryOwner { fun releaseOptionalMemory(): Long }
object IntelligenceMemoryPressure { fun register(owner: IntelligenceMemoryOwner) {} }
''',
        'StatisticsPort.kt': header('telemetry.tool') + '''
class ToolStatisticsContext(val invocationId: String) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ToolStatisticsContext>
}
''',
        'LineagePort.kt': header('diagnostics') + '''
enum class OutputOrigin { APPLICATION_REPORT }
data class OutputLineage(val origin: OutputOrigin)
''',
        'ToolPorts.kt': header('agent.tool') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
// Readers in this fixture are callbacks. The native cooldown runs in read_url_crawler_host.py.
abstract class ReadUrlTool : AgentTool { abstract fun coolingDown(raw: String): Boolean }
object GitHubOperationTool {
    fun operationName(name: String): String? = null
    fun immutableRead(name: String, arguments: JsonObject) = false
}
data class ResolvedAgentTool(val tool: AgentTool, val connectionUid: String?, val connectionName: String?, val realToolName: String, val modelToolName: String,
    val searchPreflight: (() -> String?)? = null, val historicalReliability: Int = 50, val authorizationIdentity: String? = null,
    val canReuseResult: (suspend () -> Boolean)? = null, val operationEffect: ToolOperationEffect = ToolOperationEffect.UNKNOWN,
    val turnSearch: SharedTurnSearch? = null)
fun aggregateAmazonTools(tools: List<ResolvedAgentTool>): List<ResolvedAgentTool> = error("Amazon aggregation is outside this host scope")
class MeasuredAgentTool(private val source: AgentTool, override val operationEffect: ToolOperationEffect = ToolOperationEffect.UNKNOWN): AgentTool by source, TrustedToolOperation
''',
        'PresetPort.kt': header('catalog') + 'object McpPresetCatalog { class Preset(val webSearchToolNames: List<String>); val presets = emptyList<Preset>() }\n',
        'NetworkPorts.kt': header('network') + '''
enum class ConnectionHealth { TLS_FAILED, AUTHENTICATION_FAILED, DNS_FAILED, DNS_RECOVERY, CONNECTION_REFUSED, ROUTE_UNAVAILABLE, CONNECT_TIMEOUT, REQUEST_TIMEOUT, STREAM_IDLE_TIMEOUT, STREAM_INTERRUPTED, UNKNOWN }
object LocalServiceHealth { fun classify(failure: Throwable): ConnectionHealth = ConnectionHealth.UNKNOWN }
''',
        'TracePort.kt': header('repository') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import dev.chungjungsoo.gptmobile.data.dto.ApiState
internal class ToolTraceSession {
    private var sequence = 0
    suspend fun start(call: ProviderEvent.ToolCall): ToolEvent = ToolEvent(sequence++, call.callId, call.name)
    suspend fun finish(call: ProviderEvent.ToolCall, result: AgentToolResult): ApiState.ToolCall? = null
}
''',
        'MessagePort.kt': header('database.entity') + '''
data class MessageV2(val content: String, val platformType: String?, val attachments: List<String> = emptyList())
data class ToolEvent(val sequence: Int, val callId: String, val modelToolName: String)
''',
        'ApiStatePort.kt': header('dto') + '''
sealed interface ApiState {
    data class Notice(val message: String, val persistent: Boolean): ApiState
    data class ToolCall(val sequence: Int, val photos:List<dev.chungjungsoo.gptmobile.data.photos.PhotoGroup> = emptyList()): ApiState
    data class Error(val message: String, val errorCode: String? = null, val failureDetails: JsonObject? = null, val taskOutcome: String? = null): ApiState
    class Done: ApiState
}
''',
        'DiagnosticPorts.kt': header('diagnostics') + '''
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
object AppLogRecorder { fun record(area: String, message: String) {} }
object IssueReportCodes { fun toolResult(code: String): String = code; fun known(code: String?): String? = code }
object ToolReportDiagnostics { fun reportCode(started: ToolEvent, result: AgentToolResult): String? = result.errorCode }
''',
        'HashPort.kt': header('research') + 'fun researchHash(value: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }\n'
    }
    ports['DiagnosticPorts.kt'] += '\nobject LocalDiagnosticsPolicy { var enabled:Boolean=true }\n'
    ports['SearchDeliveryPrivacyPorts.kt'] = header('privacy') + '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
class PrivateTurn:AbstractCoroutineContextElement(Key) { companion object Key:CoroutineContext.Key<PrivateTurn> }
class PrivateDispatchContext:AbstractCoroutineContextElement(Key) { companion object Key:CoroutineContext.Key<PrivateDispatchContext> }
'''
    ports['SearchDeliveryResearchPort.kt'] = header('research') + '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
class ResearchEnvelopeScope(val envelope:Any?=null):AbstractCoroutineContextElement(Key) { companion object Key:CoroutineContext.Key<ResearchEnvelopeScope> }
'''
    ports['SearchDeliveryGitHubPort.kt'] = header('network') + 'object GitHubSourceDispatchTrace { fun capture(exchanges:List<*>):Any?=null }\n'
    ports['SearchDeliveryPipelineHostTest.kt'] = header('accounting') + r'''
import dev.chungjungsoo.gptmobile.data.context.*
import dev.chungjungsoo.gptmobile.data.network.*
import dev.chungjungsoo.gptmobile.data.diagnostics.LocalDiagnosticsPolicy
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.Assert.*
class SearchDeliveryPipelineHostTest {
    private val passage="The launch was not approved."
    private val record="[S1] https://publisher.example/report\n"+passage+"\n"
    private fun manifest()=SearchEvidenceDispatch(listOf(SearchEvidenceSource.capture("S1","https://publisher.example/report",passage,passage,"PAGE_EXCERPT",true,record)))
    private fun wire(value:String)=buildJsonObject { put("messages",JsonArray(listOf(buildJsonObject { put("content",value) }))) }.toString()
    @Test fun speculativeReaderRequiresTheActualSerializedSourceBeforeCompletion()=runBlocking {
        val role=dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.ROLE
        val owner=searchInvocationDispatch(manifest(),kind=role)
        val direct=dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.DEFINITION_ROLE
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.speculative(direct))
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.speculative(role))
        assertFalse(dev.chungjungsoo.gptmobile.data.agent.InstantParallelReader.speculative("writer"))
        assertNotEquals(role,direct)
        owner.serialized(wire(record),SearchHostAdmission("first"))
        assertTrue(owner.requiredSearchEvidenceSerialized)
        owner.serialized(wire("Dropped source"),SearchHostAdmission("retry"))
        assertFalse(owner.requiredSearchEvidenceSerialized)
        val fixture=searchInvocationDispatch(null,requiredInstantFixtureEvidence=manifest())
        fixture.serialized(wire(record),SearchHostAdmission("fixture"))
        assertTrue(fixture.requiredSearchEvidenceSerialized)
        fixture.serialized(wire(record),SearchHostAdmission(null))
        assertFalse(fixture.requiredSearchEvidenceSerialized)
    }
    @Test fun explicitWriterManifestCrossesLedgerAndSerializerIntoTerminalReceipt()=runBlocking {
        LocalDiagnosticsPolicy.enabled=true
        val owner=repositorySearchDispatch(manifest())
        flow {
            assertNull(currentCoroutineContext()[SearchEvidenceDispatch])
            val active=requireNotNull(currentCoroutineContext()[RequestDispatchContext])
            active.serialized(wire(record),SearchHostAdmission("first"))
            active.attemptTraces["first"]=SearchHostHttpTrace(requestBodyCompleted=true)
            active.serialized(wire("Evidence omitted after admission"),SearchHostAdmission("second"))
            emit(Unit)
        }.flowOn(owner).toList()
        val evidence=searchTerminalEvidence(owner)
        val attempts=evidence.getValue("search_source_delivery").jsonObject.getValue("attempts").jsonArray
        assertEquals(listOf("true","false"),attempts.map { it.jsonObject.getValue("serialized_evidence_complete").jsonPrimitive.content })
        assertEquals(listOf("REQUEST_BODY_SENT","TRANSMISSION_UNVERIFIED"),attempts.map { it.jsonObject.getValue("transport").jsonPrimitive.content })
        assertFalse(evidence.toString().contains("publisher.example"))
        assertFalse(evidence.toString().contains(passage))
        assertTrue(attempts.all { it.jsonObject.getValue("factual_verification")==JsonPrimitive("NOT_ESTABLISHED_BY_SERIALIZATION") })
    }
    @Test fun privateAndDisabledDiagnosticOwnersDoNotCaptureSourceReceipts()=runBlocking {
        for ((enabled,privacy) in listOf(false to EmptyCoroutineContext,true to dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn(),true to dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext())) {
            LocalDiagnosticsPolicy.enabled=enabled
            val owner=withContext(privacy) { repositorySearchDispatch(manifest()) }
            owner.serialized(wire(record),SearchHostAdmission("private"))
            assertFalse(searchTerminalEvidence(owner).containsKey("search_source_delivery"))
        }
        LocalDiagnosticsPolicy.enabled=true
    }
    @Test fun inheritedManifestCannotReplaceTheExplicitSessionManifest()=runBlocking {
        LocalDiagnosticsPolicy.enabled=true
        val inherited=SearchEvidenceDispatch(emptyList())
        val owner=withContext(inherited) { repositorySearchDispatch(manifest()) }
        owner.serialized(wire(record),SearchHostAdmission("attempt"))
        val receipt=searchTerminalEvidence(owner).getValue("search_source_delivery").jsonObject.getValue("attempts").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(1),receipt["matched_sources"])
        assertEquals(JsonPrimitive(true),receipt["serialized_evidence_complete"])
    }
}
'''
    ports['ResearchContextPort.kt'] = header('agent') + '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
class ResearchAcquisitionContext : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ResearchAcquisitionContext>
    var pendingQueries: Int = 1
    val root: HostResearchRoot? get() = error("Research context is not installed in this host fixture")
    val budget: HostResearchBudget get() = error("Research context is not installed in this host fixture")
}
class HostResearchRoot {
    val policy: HostResearchPolicy get() = error("Research root outside fixture")
    fun reserveAcquisition(page: Boolean): Unit = error("Research root outside fixture")
}
class HostResearchPolicy(val caching: Boolean)
class HostResearchBudget {
    fun tryChargeRequests(count: Int, lane: ResearchRunLedger.AcquisitionLane): Boolean = error("Research ledger outside fixture")
    fun tryChargeDownloadedBytes(count: Int): Boolean = error("Research ledger outside fixture")
}
class ResearchRunLedger { enum class AcquisitionLane { SEARCH } }
suspend fun <T> withResearchAcquisitionPermit(endpoint: String, work: suspend () -> T): T {
    check(kotlinx.coroutines.currentCoroutineContext()[ResearchAcquisitionContext] == null)
    return work()
}
'''
    if args.provider_transport:
        receipt['provider_transport_scope'] = 'Whole WebSearchTool and its tests execute real pinned Ktor CIO HTTP against loopback listeners. NetworkClient construction, live network recovery, Research root scheduling/accounting and Android privacy plugins are explicit unqualified ports.'
        declarations['Utf8.kt'] = header('agent') + selected('agent/ToolExecutionBudget.kt', 'fun truncateUtf8(', '/**')
        ports['NetworkPorts.kt'] = header('network') + '''
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.serialization.kotlinx.json.json
class NetworkClient(engine: HttpClientEngineFactory<*>) {
    companion object { val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true } }
    private val client = HttpClient(engine) {
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout)
        install(ContentNegotiation) { json(json) }
        install(io.ktor.client.plugins.DefaultRequest) { header("Content-Type", "application/json") }
    }
    suspend fun searchClient(): HttpClient = client
    operator fun invoke(): HttpClient = client
}
enum class ConnectionHealth { TLS_FAILED, AUTHENTICATION_FAILED, DNS_FAILED, DNS_RECOVERY, CONNECTION_REFUSED, ROUTE_UNAVAILABLE, CONNECT_TIMEOUT, REQUEST_TIMEOUT, STREAM_IDLE_TIMEOUT, STREAM_INTERRUPTED, UNKNOWN }
object LocalServiceHealth {
    fun classify(failure: Throwable): ConnectionHealth = ConnectionHealth.UNKNOWN
    fun checkAgain(endpoint: String) {}
    fun requireAvailable(endpoint: String) {}
    fun recordHandshakeSuccess(endpoint: String) {}
    fun recordFailure(endpoint: String, error: Throwable) {}
    fun retryAfterMillis(endpoint: String): Long = 0L
}
'''
        for name, body in declarations.items():
            (source / name).write_text(body)
    methods = re.findall(r'^    (?:suspend )?fun ([A-Za-z0-9_]+)\(\)', (root / testbase / 'repository/AppSearchAcquisitionCases.kt').read_text(), re.MULTILINE)
    ports['AcquisitionHostTest.kt'] = header('repository') + 'import kotlinx.coroutines.runBlocking\nimport org.junit.Test\nclass AcquisitionHostTest {\n' + '\n'.join(
        '    @Test fun ' + method + '() = runBlocking { AppSearchAcquisitionCases { ToolTraceSession() }.' + method + '() }' for method in methods
    ) + '\n}\n'
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())
    receipt['acquisition_cases'] = methods
    cp = ':'.join(map(str, jars))
    command = ['java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21',
               '-Xplugin=' + str(args.dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    compiled = subprocess.run(command, capture_output=True, text=True, timeout=120)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    if compiled.returncode:
        (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        print(compiled.stdout + compiled.stderr)
        return compiled.returncode
    classes = ['dev.chungjungsoo.gptmobile.data.repository.UltraSearchEvidencePacketTest', 'dev.chungjungsoo.gptmobile.data.repository.SearchAnswerGuidanceTest', 'dev.chungjungsoo.gptmobile.data.photos.PhotoIntentTest', 'dev.chungjungsoo.gptmobile.data.network.SearchEvidenceDispatchTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.ReadUrlFailureReceiptTest', 'dev.chungjungsoo.gptmobile.data.research.ScopedSearchEvidenceStoreTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveDiscoveryTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.SearchFilterPolicyTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearchTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.ProDiscoveryStopPolicyTest', 'dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContractTest', 'dev.chungjungsoo.gptmobile.data.repository.AcquisitionHostTest']
    classes += ['dev.chungjungsoo.gptmobile.data.agent.tool.' + name for name in search_tests]
    classes.insert(0, 'dev.chungjungsoo.gptmobile.data.accounting.SearchDeliveryPipelineHostTest')
    if args.provider_transport:
        classes += ['dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchToolTest']
    command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *classes]
    receipt['test_command'] = command
    tested = subprocess.run(command, capture_output=True, text=True, timeout=60)
    log = tested.stdout + tested.stderr
    (out / 'junit.log').write_text(log)
    passed = re.search(r'OK \((\d+) tests\)', log)
    receipt.update(test_exit=tested.returncode, tests_run=int(passed[1]) if passed else None)
    for path, source_hash in receipt['whole_files'].items():
        if digest((root / path).read_bytes()) != source_hash:
            raise SystemExit('Source changed during host run: ' + path)
    for path, identity in receipt['declaration_slices'].items():
        if digest((root / base / path.split('#', 1)[0]).read_bytes()) != identity['source_sha256']:
            raise SystemExit('Source declaration changed during host run: ' + path)
    receipt['source_unchanged'] = True
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    print(log)
    return tested.returncode


if __name__ == '__main__':
    raise SystemExit(main())

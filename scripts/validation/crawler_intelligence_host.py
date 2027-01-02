#!/usr/bin/env python3
"""Run the whole crawler coordination, evidence, storage and settings owners on the JVM.

This bounded host receipt exercises production Kotlin with callback readers and a fake
Gateway transport. --gateway-roundtrip also runs the Python Gateway with SQLite
and controlled search and read callbacks over a local pipe. HTTP, Room/Parcelable, Android UI, native inference and the shared
ToolExecutionBudget remain explicit boundaries. It is not full Android, device,
live-model, paid-provider or release qualification.
"""

import argparse
import hashlib
import json
import os
import sys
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
    parser.add_argument('--compile-only', action='store_true')
    parser.add_argument('--suite', choices=('managed', 'acquisition', 'all'), default='managed')
    parser.add_argument('--gateway-roundtrip', action='store_true', help='Run controller through Gateway using the current Python environment')
    args = parser.parse_args()
    if args.gateway_roundtrip and args.suite == 'managed':
        parser.error('--gateway-roundtrip requires --suite all or --suite acquisition')
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    pin_path = root / 'docs/repairs/evidence/open-issues-2026-12-12/adaptive-search-receipt.json'
    pins = json.loads(pin_path.read_text())['dependencies']
    verification = root / 'gradle/verification-metadata.xml'
    artifact = ET.parse(verification).find(".//{*}component[@group='org.jetbrains.kotlinx'][@name='kotlinx-coroutines-test-jvm'][@version='1.11.0']/{*}artifact[@name='kotlinx-coroutines-test-jvm-1.11.0.jar']/{*}sha256")
    if artifact is None:
        raise SystemExit('The repository does not pin the coroutine test runtime.')
    pins['kotlinx-coroutines-test-jvm-1.11.0.jar'] = artifact.attrib['value']
    jars = [args.dependencies.resolve() / name for name in pins]
    for jar in jars:
        if digest(jar.read_bytes()) != pins[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    receipt = {
        'scope': __doc__, 'whole_files': {}, 'declaration_slices': {}, 'ports': {},
        'dependencies': pins, 'dependency_pin_file_sha256': digest(pin_path.read_bytes()),
        'verification_metadata_sha256': digest(verification.read_bytes()),
        'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
        'source_state': 'Working-tree hashes identify executed owners.',
        'runner_sha256': digest(Path(__file__).read_bytes()), 'compile_only': args.compile_only,
        'suite': args.suite,
    }
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'

    def header(package):
        return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.json.*\n'

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def selected(path, first, last=None):
        raw = (root / base / path).read_bytes()
        text = raw.decode()
        start = text.index(first)
        body = text[start:text.index(last, start) if last else None]
        receipt['declaration_slices'][path + '#' + first] = {
            'source_sha256': digest(raw), 'compiled_sha256': digest(body.encode()),
            'start': first, 'end': last,
        }
        return body

    owners = [
        'crawl/CrawlPolicy.kt', 'crawl/CrawlerRequestPolicy.kt', 'crawl/CrawlerRemotePolicy.kt', 'crawl/CrawlStore.kt', 'crawl/CrawlHttpCache.kt', 'crawl/MultiCrawlerTool.kt',
        'crawl/CrawlerAccessSettings.kt', 'crawl/CrawlerReaders.kt', 'crawl/CachedPageReader.kt', 'crawl/CrawlerCompanionEvidence.kt', 'crawl/CrawlerCompanionGrant.kt',
        'crawl/CrawlerIntelligenceEvidence.kt', 'crawl/CrawlerResourcePool.kt',
        'crawl/CrawlerIntelligenceController.kt', 'crawl/CrawlerProfileResolver.kt',
        'crawl/GatewayCrawlController.kt', 'crawl/GatewayCrawlProtocol.kt', 'network/gateway/GatewayWebFilters.kt',
        'agent/ToolContractFingerprint.kt', 'agent/StatusAnswerPolicy.kt', 'agent/DirectFactRoute.kt',
        'agent/IntelligenceTurnRoute.kt', 'agent/AdaptiveIntelligenceController.kt', 'agent/SafetyCriticalIntent.kt',
        'agent/SourceAcquisitionIntent.kt', 'agent/tool/CurrentTemperature.kt', 'agent/tool/PublicSearchPage.kt', 'retrieval/RetrievalDeadline.kt',
        'delegation/CanonicalModelIdentity.kt', 'github/GatewayChatProfilePolicy.kt',
        'model/CrawlerIntelligenceSettings.kt', 'model/ClientType.kt', 'model/FreeAiProvider.kt',
        'database/entity/PlatformV2.kt', 'research/ResearchStorageGate.kt', 'retrieval/RetrievalPageAdmission.kt',
        'network/gateway/GatewayCrawlerTransport.kt',
        'agent/tool/WebToolClassification.kt', 'agent/tool/WebSearchResults.kt',
        'agent/tool/SearchEvidenceOutcome.kt', 'agent/tool/SearchUrlIdentity.kt',
        'agent/tool/SearchCrawlStage.kt', 'agent/tool/AdaptiveWebSearch.kt',
        'agent/ReplayUtf8.kt', 'agent/ToolPayloadMetrics.kt',
        'agent/ResponseDetail.kt', 'github/GitHubRequestMaterial.kt', 'agent/ResearchReaderHealth.kt', 'agent/ToolOutcome.kt',
        'research/academic/ResearchConnectivityGate.kt', 'research/SourceContentValidator.kt',
        'agent/tool/ResearchReaderOutcome.kt', 'agent/tool/PassageSelection.kt',
        'agent/tool/ResearchAcquisitionPlan.kt', 'agent/tool/ReadUrlOrigin.kt', 'agent/tool/SearchEvidenceContract.kt', 'agent/tool/ClaimEvidenceGraph.kt',
        'agent/tool/SearchServiceHealth.kt', 'agent/tool/ProResearchPresentation.kt',
        'research/SearchPerformanceBook.kt', 'research/SearchPerformanceLearning.kt', 'research/SearchPerformanceRetention.kt',
        'privacy/ConversationPrivacyContext.kt',
        'agent/tool/SearchMergePolicy.kt', 'agent/tool/SnippetFingerprint.kt', 'model/SearchSafeSearch.kt', 'model/SearchResultOrder.kt',
        'model/WebSearchOptions.kt', 'repository/WebTurnBindings.kt',
        'agent/ObservedExecutionOutcome.kt', 'agent/ToolOperationEffect.kt', 'agent/IntelligenceEffort.kt', 'agent/CompiledToolContract.kt', 'agent/ReplayJsonBytes.kt',
        'context/ProfileReasoningPreference.kt',
        'diagnostics/SearchEffortReceipt.kt', 'diagnostics/SearchEvidenceReceipt.kt',
    ]
    # AdaptiveWebSearchTest exercises provider preflight, aggregation and recovery.
    # Compile their production implementations alongside the actual crawler owners.
    if args.suite in ('acquisition', 'all'):
        owners += [
            'agent/tool/MultiEngineSearchTool.kt',
            'agent/tool/WebSearchEngineAdapter.kt', 'agent/tool/WebSearchEffortParameters.kt', 'agent/tool/BraveSearchParameters.kt',
            'agent/tool/SearchResultMerger.kt', 'agent/tool/SearchSelection.kt', 'agent/tool/SearchCandidate.kt',
            'agent/tool/SearchAttemptWindow.kt', 'agent/tool/SearchEngineShare.kt', 'agent/tool/SearchRace.kt',
            'agent/tool/SearchFailureNotice.kt', 'agent/tool/SearchFailureReceipt.kt', 'agent/tool/SearchFailureRecovery.kt',
        ]
    for path in owners:
        whole(base + path)
    whole(testbase + 'crawl/CrawlerPolicyFixtures.kt')
    classes = []
    tests = ['crawl/CrawlerIntelligenceTest.kt', 'crawl/CrawlerCompanionTest.kt', 'crawl/CrawlerProfileResolverTest.kt', 'crawl/CrawlCacheIsolationTest.kt', 'agent/tool/SearchCrawlStageTest.kt']
    acquisition_tests = ['agent/tool/AdaptiveWebSearchTest.kt', 'agent/tool/SearchCrawlStageTest.kt', 'crawl/CrawlerAcquisitionTest.kt', 'crawl/CrawlCacheIsolationTest.kt']
    acquisition_tests += ['agent/WebAcquisitionScopeTest.kt', 'repository/WebSearchDeliveryTest.kt']
    if args.suite == 'acquisition':
        tests = acquisition_tests
    elif args.suite == 'all':
        tests = list(dict.fromkeys(tests + acquisition_tests))
    tests += ['crawl/CrawlerPolicySafetyTest.kt', 'crawl/CrawlerAccessSettingsTest.kt']
    for path in tests:
        if (root / testbase / path).exists():
            whole(testbase + path)
            classes.append('dev.chungjungsoo.gptmobile.data.' + path.removesuffix('.kt').replace('/', '.'))
        elif not args.compile_only:
            raise SystemExit('Required production test is missing: ' + path)

    if args.suite in ('acquisition', 'all'):
        whole(base.removesuffix('data/') + 'presentation/ui/setting/WebMessageLimits.kt')
        whole(testbase.removesuffix('data/') + 'presentation/ui/setting/WebMessageLimitsTest.kt')
        classes.append('dev.chungjungsoo.gptmobile.presentation.ui.setting.WebMessageLimitsTest')

    runtime_options = []
    if args.gateway_roundtrip:
        whole('scripts/validation/WebGatewayRoundTripTest.kt')
        classes.append('dev.chungjungsoo.gptmobile.data.repository.WebGatewayRoundTripTest')
        bridge = 'scripts/validation/web_gateway_bridge.py'
        runtime_options = ['-Dgateway.python=' + sys.executable, '-Dgateway.bridge=' + str(root / bridge)]
        for path in (bridge, 'gateway/tests/test_web_crawl_auto.py', 'gateway/v14/web_intelligence.py',
                     'gateway/v14/web_crawl_policy.py', 'gateway/v14/web_discovery.py'):
            receipt['whole_files'][path] = digest((root / path).read_bytes())

    declarations = {
        'PrivacyModeStore.kt': header('privacy') + 'internal object PrivacyModeStore {\n' +
            selected('privacy/PrivacyModeStore.kt', '        fun active(): Boolean', '\n') + '}\n',
        'GatewayEffort.kt': header('network.gateway') + 'import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort\n' +
            selected('network/gateway/GatewayExclusivePolicy.kt', 'internal fun IntelligenceEffort?.gatewayExclusiveLevel()', 'internal const val GATEWAY_WEB_ULTRA'),
        'GatewaySession.kt': header('network.gateway') +
            selected('network/gateway/GatewayWebClient.kt', 'internal class GatewayWebSession(', '\nclass GatewayWebClient') +
            selected('network/gateway/GatewayAPIImpl.kt', 'internal class GatewayCapabilityDiscoveryException(', '\nprivate data class GatewayCapabilityDecodeIssue'),
        'IntelligenceLookup.kt': header('agent') +
            selected('agent/IntelligenceExecutionPolicy.kt', 'internal enum class IntelligenceExecutionOwner', '\n\n/**') + '\n' +
            selected('agent/IntelligenceExecutionPolicy.kt', 'internal enum class IntelligenceTaskKind', '\n\n/**') + '\n' +
            'internal object IntelligenceExecutionPolicy {\n' +
            selected('agent/IntelligenceExecutionPolicy.kt', '        private val greeting', '        private fun complex') +
            selected('agent/IntelligenceExecutionPolicy.kt', '        private fun atomicVitalStatusLookup', '        private fun desiredReviews') + '}\n',
        'AgentContracts.kt': header('agent') + selected('agent/AgentContracts.kt', 'data class AgentToolWorkflowLink(', 'data class AgentToolExchange('),
        'ContractVersion.kt': header('agent') + selected('agent/AgentContractValidation.kt', 'data class AgentContractVersion(', '\ninternal '),
        'ReasoningMode.kt': header('context') + 'import kotlinx.serialization.Serializable\n' + selected('context/ReasoningPolicy.kt', '@Serializable\nenum class ReasoningMode', '\n\n'),
        'ResearchHash.kt': header('research') + 'import java.security.MessageDigest\n' +
            selected('research/ResearchEvidence.kt', 'fun researchHash(text:', '\n'),
        'ToolResultEnvelope.kt': header('agent') + 'internal object ToolResultEnvelope {\n' +
            selected('agent/ToolResultEnvelope.kt', '    fun error(callId:', '\n    fun encode(') +
            selected('agent/ToolResultEnvelope.kt', '    val unknownOutcomeCodes =', '\n    fun isAuthorizationRejection') + '}\n',
        'ToolFailureMetadata.kt': header('agent') + 'internal object ToolFailureMetadata {\n' +
            selected('agent/ToolFailureMetadata.kt', '    fun waitingForUserChoice(result:', '    private fun causes') +
            '\nfun retryable(result: AgentToolResult): Boolean = error("Generic failure metadata outside this acquisition fixture")\n}\n',
        'BudgetSnapshot.kt': header('agent') + 'class ToolExecutionBudget {\n' + selected('agent/ToolExecutionBudget.kt', '    data class Snapshot(', '\n    fun snapshot()') + '\n}\n',
        'ReaderHelpers.kt': header('agent.tool') + 'import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent\n' +
            selected('agent/tool/LocalResearchWorkflow.kt', 'internal fun looksLikeConsentOrScriptShell(', '\nprivate data class PageReadAttempt') +
            selected('agent/tool/LocalResearchWorkflow.kt', 'internal fun ToolResultContent.researchText()'),
        'SpecialUseAddress.kt': header('agent.tool') + 'import java.net.InetAddress\nimport java.net.Inet4Address\nimport java.net.Inet6Address\n' +
            selected('agent/tool/ReadUrlTool.kt', 'internal object SpecialUseAddress {', '\nprivate enum class RedirectRefusal'),
        'EndpointLocality.kt': header('model') + selected('model/ModelDelegationSettings.kt', 'fun ClientType.isLocalPlatform()', '\n/** UI workload presets'),
        'GatewayProfileIdentity.kt': header('network.gateway') + 'import dev.chungjungsoo.gptmobile.data.research.researchHash\n' +
            selected('network/gateway/GatewayExclusivePolicy.kt', 'internal fun gatewayExclusiveConnectionKey(', '\ninternal fun IntelligenceEffort') +
            selected('network/gateway/GatewayAvailability.kt', 'internal fun validGatewayAvailabilityModel(', '\n') + '\n',
        'DelegationReasons.kt': header('delegation') + 'import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.model.*\n' +
            selected('delegation/DelegationAdmissionResolver.kt', 'enum class DelegationReviewMode', '\n\n') + '\n' +
            selected('delegation/DelegationPolicyResolver.kt', 'enum class DelegationBlockReason {', '\n/** Metadata inspection') +
            'object DelegationPolicyResolver {\n' +
            selected('delegation/DelegationPolicyResolver.kt', '    fun reasons(', '\n    /** An admitted self-check') + '}\n',
        'DelegationSettings.kt': header('model') + '''
data class ModelDelegationSettings(
    val enabled: Boolean = false,
    val localPlatformsOnly: Boolean = true,
    val allowRemoteWorkers: Boolean = false,
    val cloudPermission: dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission = dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission.INHERIT,
    val approvedWorkerUids: List<String>? = null,
    val reviewerEnabled: Boolean = false,
    val reviewMode: dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode = dev.chungjungsoo.gptmobile.data.delegation.DelegationReviewMode.BEST_EFFORT,
    val reservedGatewayConnections: Set<String> = emptySet(),
    val targetProfileUid: String = ""
) {
''' + selected('model/ModelDelegationSettings.kt', '    fun remoteWorkersAllowed()', '\n    /** Research depth') +
            selected('model/ModelDelegationSettings.kt', '    internal fun reservedForGateway(', '\n    fun normalized()') + '}\n',
    }
    for name, body in declarations.items():
        (source / name).write_text(body)

    ports = {
        'PerformanceStoragePort.kt': header('github') + '''
class GitHubRepositoryStateStore {
    suspend fun read(scope: String, key: String): JsonObject? = error("Encrypted preference persistence outside crawler fixture")
    suspend fun write(scope: String, key: String, value: JsonObject): Unit = error("Encrypted preference persistence outside crawler fixture")
    suspend fun remove(scope: String, key: String): Unit = error("Encrypted preference persistence outside crawler fixture")
}
''',
        'AgentPorts.kt': header('agent') + '''
internal class ResearchAcquisitionContext(val root: Any? = null) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ResearchAcquisitionContext>
}
internal suspend fun researchCaptureCachingAllowed(): Boolean = true
internal class ToolOutputAllowance(val bytes: Int) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ToolOutputAllowance>
}
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
interface ApprovedReadOnlyAgentTool { val approvedReadOnly: Boolean }
object ToolExceptionEvidence { fun attach(result: AgentToolResult, error: Throwable, observedStage: String): AgentToolResult = result }
''',
        'PersonalDataPort.kt': header('permissions') + 'class PersonalDataProvenance\n',
        'CompanionMetadataPorts.kt': header('database.entity') + '''
data class MessageV2(val chatId: Int, val id: Int, val createdAt: Long)
data class ToolConnection(val alias: String, val connectionUid: String, val endpointUrl: String)
''',
        'SecretVaultPort.kt': header('security') + '''
class SecretVault {
    suspend fun read(reference: String): ByteArray? = error("Android secret storage is outside the crawler host scope")
}
''',
        'AndroidContextPort.kt': 'package android.content\nclass Context\n',
        'FeatureModelPorts.kt': header('model') + '''
data class AppFeatureSettings(
    val pluginExecution: Map<String, PluginExecutionSettings> = emptyMap(),
    val profileBehavior: Map<String, ProfileBehaviorSettings> = emptyMap(),
    val conversationIdentities: Map<Int, String> = emptyMap(),
    val conversationIntelligenceEffort: Map<Int, dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort> = emptyMap(),
    val conversationAnswerDetail: Map<Int, dev.chungjungsoo.gptmobile.data.agent.ResponseDetail> = emptyMap(),
    val deferredConversationIntelligenceEffort: Map<String, String> = emptyMap(),
    val deferredConversationAnswerDetail: Map<String, String> = emptyMap()
)
data class PluginExecutionSettings(val crawlerIntelligence: CrawlerIntelligenceSettings = CrawlerIntelligenceSettings(), val crawlerMaxPages: Int = 100, val searchSafeSearch: SearchSafeSearch = SearchSafeSearch.MODERATE) {
    fun normalized(): PluginExecutionSettings = this
}
data class ProfileBehaviorSettings(val crawlerIntelligence: CrawlerIntelligenceSettings? = null, val maxCrawlPages: Int = 100, val webSearch: WebSearchOptions = WebSearchOptions()) {
    fun normalized(): ProfileBehaviorSettings = this
}
object ToolPluginId { const val CRAWLERS = "crawlers"; const val WEB_SEARCH = "web_search" }
data class ChatMcpToolConfig(val webSearch: WebSearchOptions? = null)
fun WebSearchOptions.deviceLimited(context: android.content.Context): Boolean =
    error("Device power and connectivity detection are outside the crawler host scope")
object GeminiSafetySettings { const val BLOCK_NONE = "BLOCK_NONE" }
''',
        'DelegationEnumPort.kt': header('delegation') + 'enum class ScopedPermission { INHERIT, ALLOW, DENY }\n',
        'PresetPort.kt': header('catalog') + 'object McpPresetCatalog { class Preset(val webSearchToolNames: List<String>); val presets = emptyList<Preset>() }\n',
        'NetworkPorts.kt': header('network') + '''
enum class ConnectionHealth { TLS_FAILED, AUTHENTICATION_FAILED, DNS_FAILED, DNS_RECOVERY, CONNECTION_REFUSED, ROUTE_UNAVAILABLE, CONNECT_TIMEOUT, REQUEST_TIMEOUT, STREAM_IDLE_TIMEOUT, STREAM_INTERRUPTED, UNKNOWN }
object LocalServiceHealth { fun classify(failure: Throwable): ConnectionHealth = ConnectionHealth.UNKNOWN }
class NetworkClient
data class ProviderRequestConfig(
    val apiUrl: String, val token: String?, val profileUid: String? = null,
    val profileRevision: String? = null, val requestRole: String? = null,
    val allowToolRequests: Boolean = true, val allowReasoning: Boolean = true
)
''',
        'GatewayHttpPort.kt': header('network.gateway') + '''
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
internal class GatewayCrawlerClient(network: NetworkClient) : GatewayCrawlerTransport {
    override suspend fun capabilities(config: ProviderRequestConfig): GatewayCrawlerCapabilities? = error("HTTP is outside the crawler host scope")
    override suspend fun observe(config: ProviderRequestConfig, operationId: String): JsonObject? = error("HTTP is outside the crawler host scope")
    override suspend fun infer(config: ProviderRequestConfig, request: JsonObject): JsonObject = error("HTTP is outside the crawler host scope")
    override suspend fun cancel(config: ProviderRequestConfig, operationId: String): JsonObject? = error("HTTP is outside the crawler host scope")
}
''',
        'ToolPorts.kt': header('agent.tool') + '''
import dev.chungjungsoo.gptmobile.data.agent.*
data class ResolvedAgentTool(val tool: AgentTool, val connectionUid: String?, val connectionName: String?, val realToolName: String, val modelToolName: String,
    val searchPreflight: (() -> String?)? = null, val historicalReliability: Int = 50, val authorizationIdentity: String? = null,
    val canReuseResult: (suspend () -> Boolean)? = null, val operationEffect: ToolOperationEffect = ToolOperationEffect.UNKNOWN,
    val turnSearch: SharedTurnSearch? = null)
class SharedTurnSearch {
    fun scoped(policy: SearchMergePolicy, configurationRevision: suspend () -> String): SharedTurnSearch =
        error("Cross-profile sharing is outside this acquisition fixture")
}
fun aggregateAmazonTools(tools: List<ResolvedAgentTool>): List<ResolvedAgentTool> = error("Amazon aggregation is outside this host scope")
class MeasuredAgentTool(private val source: AgentTool, override val operationEffect: ToolOperationEffect = ToolOperationEffect.UNKNOWN): AgentTool by source, TrustedToolOperation
class ReadUrlTool(private val preserveLineBreaks: Boolean = false) : AgentTool {
    override val definition: AgentToolDefinition get() = error("Android reader transport is outside the crawler host scope")
    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Android reader transport is outside the crawler host scope")
}
''',
        'ParcelablePort.kt': 'package android.os\ninterface Parcelable\n',
        'ParcelizePort.kt': 'package kotlinx.parcelize\nannotation class Parcelize\n',
        'RoomPort.kt': '''package androidx.room
annotation class Entity(val tableName: String)
annotation class PrimaryKey(val autoGenerate: Boolean)
annotation class ColumnInfo(val name: String, val defaultValue: String = "")
''',
        'BuildConfigPort.kt': 'package dev.chungjungsoo.gptmobile\nobject BuildConfig { const val FREE_LLM7_APPROVED = false }\n',
        'FreeCatalogPort.kt': header('free') + '''
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
object FreeCatalogState {
    data class Model(val id: String)
    fun models(provider: FreeAiProvider): List<Model> = error("Free provider model discovery is outside the crawler host scope")
}
''',
    }
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())

    receipt['compiled_sources'] = {path.name: digest(path.read_bytes()) for path in sorted(source.glob('*.kt'))}

    cp = os.pathsep.join(map(str, jars))
    command = [
        'java', '-Xmx512m', '-XX:ActiveProcessorCount=2', '-cp', cp,
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
        '-jvm-target', '21', '-Xplugin=' + str(args.dependencies.resolve() / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
        '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt'))),
    ]
    receipt['compile_command'] = command
    compiled = subprocess.run(command, capture_output=True, text=True, timeout=120)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    code = compiled.returncode
    if code:
        print(compiled.stdout + compiled.stderr)
    elif not args.compile_only:
        command = ['java', *runtime_options, '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + os.pathsep + cp, 'org.junit.runner.JUnitCore', *classes]
        receipt['test_command'] = command
        tested = subprocess.run(command, capture_output=True, text=True, timeout=120)
        log = tested.stdout + tested.stderr
        (out / 'junit.log').write_text(log)
        passed = re.search(r'OK \((\d+) tests\)', log)
        receipt.update(test_exit=tested.returncode, tests_run=int(passed[1]) if passed else None)
        code = tested.returncode
        print(log)
    changed = [path for path, source_hash in receipt['whole_files'].items() if digest((root / path).read_bytes()) != source_hash]
    changed += [base + key.split('#', 1)[0] for key, value in receipt['declaration_slices'].items() if digest((root / base / key.split('#', 1)[0]).read_bytes()) != value['source_sha256']]
    receipt['source_changed_during_execution'] = sorted(set(changed))
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    if changed:
        print('Source changed during execution: ' + ', '.join(sorted(set(changed))))
        return 1
    if args.compile_only and not code:
        print('Whole crawler owners compiled; behavioral tests were not requested.')
    return code


if __name__ == '__main__':
    raise SystemExit(main())

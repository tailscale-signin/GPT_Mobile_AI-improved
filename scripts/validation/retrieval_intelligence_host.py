#!/usr/bin/env python3
"""Compile actual retrieval owners with pinned JVM dependencies and explicit unused host ports.

The physical dispatch, durable-budget callback, cancellation, fusion and quote tests
execute production owners. Android persistence, provider transport, Combined accounting
and Research lifecycle are separate boundaries, not qualified by this host receipt.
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
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, out, dependencies = args.repo.resolve(), args.out.resolve(), args.dependencies.resolve()
    source = out / 'sources'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    receipt = {'scope': __doc__, 'whole_files': {}, 'declaration_slices': {}, 'ports': {},
               'runner_sha256': digest(Path(__file__).read_bytes()),
               'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(),
               'source_state': 'Working-tree source hashes identify the executed owners.'}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    tests = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = digest(raw)

    def selected(path, body, description):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_text(body)
        receipt['declaration_slices'][path] = {'source_sha256': digest(raw), 'compiled_sha256': digest(body.encode()), 'selection': description}

    def sliced(path, first, last, header):
        raw = (root / path).read_bytes()
        text = raw.decode()
        start = text.index(first)
        compiled = header + text[start:text.index(last, start) if last else len(text)]
        (source / Path(path).name).write_text(compiled)
        receipt['declaration_slices'][path] = {'source_sha256': digest(raw), 'compiled_sha256': digest(compiled.encode()), 'start': first, 'end': last}

    def port(name, package, body, boundary):
        text = 'package dev.chungjungsoo.gptmobile.data.' + package + '\n' + body
        (source / name).write_text(text)
        receipt['ports'][name] = {'sha256': digest(text.encode()), 'boundary': boundary}

    whole(base + 'model/SearchSafeSearch.kt')
    whole(base + 'model/WebSearchOptions.kt')
    whole(base + 'model/SearchResultOrder.kt')

    for name in ['retrieval/RetrievalBudget', 'retrieval/RetrievalDispatchScope', 'retrieval/RetrievalEvidenceRanker',
                 'context/PhysicalAttemptBoundary', 'context/PreparationReplayFence', 'accounting/SpendBudget', 'agent/tool/SearchUrlIdentity']:
        whole(base + name + '.kt')
    whole('core-domain/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/core/UsageMath.kt')
    test_names = ['RetrievalBudgetTest', 'RetrievalEvidenceRankerTest']
    for name in test_names:
        whole(tests + 'retrieval/' + name + '.kt')
    test_classes = ['dev.chungjungsoo.gptmobile.data.retrieval.' + name for name in test_names]
    sliced(base + 'context/RequestAdmission.kt', '@Serializable\nenum class CapacityProvenance', '/** Holds the actual admitted bytes.',
           'package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n')
    sliced(base + 'context/RequestAuthorizationGuard.kt', 'internal class RequestAuthorizationGuard(', '\ninternal fun AgentProviderSession',
           'package dev.chungjungsoo.gptmobile.data.context\nimport kotlin.coroutines.AbstractCoroutineContextElement\nimport kotlin.coroutines.CoroutineContext\n')
    port('ContextPorts.kt', 'context', '''
import kotlinx.serialization.Serializable
@Serializable class ProviderTokenCalibrationEvidence
@Serializable class ReasoningDecision
@Serializable class PromptBudgetReceipt
@Serializable class RequestDeadlineReceipt
@Serializable class PreparedTurnReceipt
@Serializable class ServingTokenMeasurement
class CapturedProviderAuthority
class DispatchPolicyChangedException(val fields: Set<String>): IllegalStateException()
''', 'Unused receipt metadata and profile authority; production receipt fields and dispatch guard declaration are compiled separately.')
    port('CombinedPorts.kt', 'agent', '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
class CombinedWriterDispatchGuard: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<CombinedWriterDispatchGuard>
    fun validateDispatch(receipt: RequestAdmissionReceipt): Unit = error("Combined is outside this host fixture")
}
''', 'No Combined scope is installed. Entry fails closed if a test accidentally uses it.')
    port('AccountingPorts.kt', 'accounting', '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
class CombinedInvocationAccounting: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<CombinedInvocationAccounting>
    suspend fun reserve(id: String, receipt: RequestAdmissionReceipt?): Unit = error("Combined accounting outside fixture")
    suspend fun notDispatched(id: String): Unit = error("Combined accounting outside fixture")
}
''', 'Combined durable accounting is absent; no Combined scope is installed.')
    port('ResearchPorts.kt', 'research', '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt
class ResearchDispatchLifecycle: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<ResearchDispatchLifecycle>
    suspend fun validate(): Unit = error("Research lifecycle outside fixture")
    suspend fun dispatch(id: String, receipt: RequestAdmissionReceipt?): Unit = error("Research lifecycle outside fixture")
}
class ResearchDispatchScope: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<ResearchDispatchScope>
    suspend fun reserve(id: String, receipt: RequestAdmissionReceipt?): Unit = error("Research root outside retrieval-only fixture")
    suspend fun notDispatched(id: String): Unit = error("Research root outside retrieval-only fixture")
}
''', 'Research session lifecycle is absent; no lifecycle scope is installed.')

    # Compile complete changed orchestration owners. External stores, gateway HTTP,
    # catalogue hydration and Android annotations are explicit boundary ports.
    for name in ['retrieval/RetrievalRuntime', 'retrieval/RetrievalIntelligenceTool', 'retrieval/RetrievalProfileResolver',
                 'retrieval/RetrievalRuntimeFactory', 'retrieval/RetrievalRunStore', 'model/RetrievalIntelligenceSettings', 'model/CrawlerIntelligenceSettings',
                 'model/PluginExecutionSettings', 'model/ProfileBehaviorSettings', 'model/ClientType', 'amazon/AmazonProducts',
                 'agent/IntelligenceEffort', 'agent/ToolOperationEffect', 'agent/SourceRetrievalProgress', 'agent/tool/WebSearchResults',
                 'agent/tool/SearchEvidenceOutcome', 'context/ProfileReasoningPreference', 'database/entity/PlatformV2',
                 'pricing/ModelPrice', 'pricing/ProfilePriceResolver']:
        whole(base + name + '.kt')
    for path in sorted((root / base / 'retrieval').glob('*.kt')):
        whole(str(path.relative_to(root)))
    for name in ['RetrievalIntelligenceToolTest', 'RetrievalProfileResolverTest', 'RetrievalRunStoreTest', 'RetrievalRuntimeCacheTest', 'RetrievalPageEnrichmentTest']:
        whole(tests + 'retrieval/' + name + '.kt')
        test_classes.append('dev.chungjungsoo.gptmobile.data.retrieval.' + name)
    for path in sorted((root / tests / 'retrieval').glob('*Test.kt')):
        whole(str(path.relative_to(root)))
        name = 'dev.chungjungsoo.gptmobile.data.retrieval.' + path.stem
        if name not in test_classes:
            test_classes.append(name)
    for name in ['RetrievalIntelligenceSettingsTest', 'RetrievalProfilePageLimitTest']:
        whole(tests + 'model/' + name + '.kt')
        test_classes.append('dev.chungjungsoo.gptmobile.data.model.' + name)
    for package, name in [('setting', 'RetrievalProfileChoices'), ('chat', 'RetrievalProgressPresentation')]:
        whole('app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/' + package + '/' + name + '.kt')
        whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/' + package + '/' + name + 'Test.kt')
        test_classes.append('dev.chungjungsoo.gptmobile.presentation.ui.' + package + '.' + name + 'Test')

    sliced(base + 'agent/AgentContracts.kt', 'data class AgentToolWorkflowLink(', 'data class AgentToolExchange(',
           'package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.serialization.json.*\n')
    sliced(base + 'agent/AgentContractValidation.kt', 'data class AgentContractVersion(', '\ninternal object AgentContractValidation',
           'package dev.chungjungsoo.gptmobile.data.agent\n')
    sliced(base + 'agent/tool/AgentToolResolver.kt', 'data class ResolvedAgentTool(', '\nclass AgentToolResolver',
           'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport dev.chungjungsoo.gptmobile.data.agent.*\nimport kotlinx.serialization.json.*\n')
    sliced(base + 'agent/tool/AdaptiveWebSearch.kt', 'internal class AppOwnsPageEnrichment', None,
           'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport java.net.URI\nimport java.util.Locale\nimport kotlin.coroutines.AbstractCoroutineContextElement\nimport kotlin.coroutines.CoroutineContext\nimport kotlinx.serialization.json.*\n')
    sliced(base + 'crawl/CrawlerReaders.kt', 'internal class CrawlerAcquisitionOnly', '\n/** A saved job',
           'package dev.chungjungsoo.gptmobile.data.crawl\n')
    sliced(base + 'security/SecretVault.kt', 'interface SecretVault {', '\nclass SecretVaultException',
           'package dev.chungjungsoo.gptmobile.data.security\n')
    sliced(base + 'context/ReasoningPolicy.kt', '@Serializable\nenum class ReasoningMode', '\n\n',
           'package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n')
    def read(path):
        return (root / path).read_text()
    def between(value, first, last):
        start = value.index(first)
        return value[start:value.index(last, start)]
    path = base + 'context/ConfiguredDispatchAuthority.kt'
    line = next(line for line in read(path).splitlines() if 'internal fun profileRevision(' in line)
    selected(path, 'package dev.chungjungsoo.gptmobile.data.context\nimport dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.research.researchHash\nimport kotlinx.serialization.encodeToString\nimport kotlinx.serialization.json.Json\ninternal object ConfiguredDispatchAuthority {\n' + line + '\n}\n', 'Actual profileRevision declaration; other dispatch authority operations remain outside fixture.')
    path = base + 'research/ResearchEvidence.kt'
    line = next(line for line in read(path).splitlines() if line.startswith('fun researchHash('))
    selected(path, 'package dev.chungjungsoo.gptmobile.data.research\nimport java.security.MessageDigest\n' + line + '\n', 'Actual researchHash declaration only; evidence persistence is not replaced by this helper.')
    path = base + 'model/AppFeatureSettings.kt'
    feature_methods = between(read(path), '    fun isToolPluginEnabled(', '\n    fun withProfileToolPluginEnabled(')
    plugin_ids = read(path)[read(path).index('object ToolPluginId {'):]
    selected(path, '''package dev.chungjungsoo.gptmobile.data.model
data class AppFeatureSettings(
    val pluginExecution: Map<String, PluginExecutionSettings> = emptyMap(),
    val toolPluginStates: Map<String, Boolean> = emptyMap(),
    val profileBehavior: Map<String, ProfileBehaviorSettings> = emptyMap(),
    val remoteMcpConnections: Boolean = true,
    val delegation: ModelDelegationSettings = ModelDelegationSettings(),
    val manualPrices: List<dev.chungjungsoo.gptmobile.data.pricing.ManualPrice> = emptyList(),
    val spendBudget: dev.chungjungsoo.gptmobile.data.accounting.SpendBudgetSettings = dev.chungjungsoo.gptmobile.data.accounting.SpendBudgetSettings()
) {
''' + feature_methods + '\n}\n' + plugin_ids, 'Actual service/profile permission intersection methods and plugin IDs; irrelevant preference fields omitted explicitly.')
    path = base + 'model/ModelDelegationSettings.kt'
    consent = between(read(path), '    fun remoteWorkersAllowed()', '\n    fun withRemoteWorkersAllowed(')
    locality = between(read(path), 'fun dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2.isPrivateDestination()', '\nfun ModelDelegationSettings.withWorkloadPreset(')
    # The intervening preset enum is retained if part of the real locality span.
    selected(path, '''package dev.chungjungsoo.gptmobile.data.model
data class DeepResearchSettings(val enabled: Boolean = false, val academicSources: Boolean = false)
data class ModelDelegationSettings(
    val enabled: Boolean = false,
    val cloudPermission: dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission = dev.chungjungsoo.gptmobile.data.delegation.ScopedPermission.INHERIT,
    val allowRemoteWorkers: Boolean = false,
    val localPlatformsOnly: Boolean = true,
    val deepResearch: DeepResearchSettings = DeepResearchSettings()
) {
''' + consent + '\nfun withStrategy(value: Int): ModelDelegationSettings = error("Research strategy outside fixture")\n}\n' + locality,
             'Actual remoteWorkersAllowed and destination locality; unrelated delegation strategies fail if called. Profile delegation intersection owner is whole.')
    path = base + 'delegation/DelegationPolicyResolver.kt'
    line = next(line for line in read(path).splitlines() if line.startswith('enum class ScopedPermission'))
    selected(path, 'package dev.chungjungsoo.gptmobile.data.delegation\nimport kotlinx.serialization.Serializable\n@Serializable\n' + line + '\n', 'ScopedPermission persisted enum.')
    path = base + 'github/EngineeringGatewayConnection.kt'
    line = next(line for line in read(path).splitlines() if line.startswith('internal fun PlatformV2.engineeringConfig('))
    selected(path, 'package dev.chungjungsoo.gptmobile.data.github\nimport dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig\n' + line + '\n', 'Actual engineeringConfig mapping only; capability HTTP is a fail-closed unused port.')

    port('AgentPorts.kt', 'agent', '''
class ToolPayloadMetrics
class ToolRepeatAdmissionEvidence
class ToolInventoryPaginationEvidence
class GitHubSearchValidationEvidence { class Owner }
class ProgressiveToolCatalog
interface ApprovedReadOnlyAgentTool { val approvedReadOnly: Boolean }
''', 'Unexercised AgentTool metadata types; complete tool contracts and retrieval owner are compiled.')
    port('PersonalDataPort.kt', 'permissions', 'class PersonalDataProvenance\n', 'No personal data source is installed in the host.')
    port('GatewayPorts.kt', 'github', '''
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
class GitHubPlanningContext
object GatewayChatProfilePolicy { fun configured(profile: PlatformV2): Boolean = error("Gateway configuration integration outside host") }
class GatewayKnownProfileStore { suspend fun remembered(profile: PlatformV2): Boolean = error("Verified gateway identity store outside host") }
''', 'Gateway identity/configuration verification is not simulated as passing. Factory attachment executes with explicit mocked gateway identity boundaries; real gateway identity is not qualified.')
    port('GatewayApiPort.kt', 'network.gateway', '''
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import kotlinx.serialization.json.JsonElement
data class GatewayCapabilities(val features: Map<String, JsonElement> = emptyMap())
interface GatewayAPI { suspend fun getCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean = false): GatewayCapabilities? }
''', 'Actual GatewayAPI getCapabilities signature and features shape; network integration is outside this fixture.')
    port('ProviderConfigPort.kt', 'network', 'data class ProviderRequestConfig(val apiUrl: String, val token: String?, val profileUid: String, val gatewayOwnerControl: Boolean)\n', 'Gateway connection value only; no transport or credentials used.')
    path = base + 'repository/SettingRepository.kt'
    settings_signatures = [next(line for line in read(path).splitlines() if line.startswith('    suspend fun ' + name + '(')).split(' = ', 1)[0]
                           for name in ('getFeatureSettings', 'fetchPlatformV2s', 'providerPermissionRevision')]
    selected(path, '''package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
interface SettingRepository {
''' + '\n'.join(settings_signatures) + '\n}\n', 'Actual settings lookup and provider permission signatures; persistence and permission storage are unexecuted interface boundaries. Route resolution and policy intersection execute real owners.')
    port('PricingRepositoryPort.kt', 'pricing', '''
import kotlinx.coroutines.flow.MutableStateFlow
data class PricingState(val entries: List<ModelPrice> = emptyList())
class ProviderPricingRepository {
    val state = MutableStateFlow(PricingState())
    suspend fun hydrate(): Unit = error("Pricing catalogue hydration outside host")
}
''', 'Price selection and validation are real whole owners; catalogue hydration/storage is not qualified.')
    port('GeminiSettingsPort.kt', 'model', 'object GeminiSafetySettings { const val BLOCK_NONE = "BLOCK_NONE" }\n', 'Default string for actual PlatformV2 data; Android presentation of Gemini safety is outside scope.')
    port('PrivacyPorts.kt', 'privacy', '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
class PrivacyModeStore { companion object { fun active(): Boolean = error("Conversation privacy integration outside host") } }
class PrivateTurn: AbstractCoroutineContextElement(Key) {
    companion object Key: CoroutineContext.Key<PrivateTurn>
}
''', 'Factory tests explicitly mock this privacy boundary; the default port fails closed. Actual private-chat integration requires Android tests.')
    for name, text, boundary in [
        ('ParcelablePort.kt', 'package android.os\ninterface Parcelable\n', 'PlatformV2 remains a whole source; Parcelable transport is absent.'),
        ('RoomAnnotationPorts.kt', 'package androidx.room\nannotation class Entity(val tableName: String)\nannotation class PrimaryKey(val autoGenerate: Boolean = false)\nannotation class ColumnInfo(val name: String = "", val defaultValue: String = "")\n', 'Room annotation declarations only; no database.'),
        ('ParcelizePort.kt', 'package kotlinx.parcelize\nannotation class Parcelize\n', 'No parcelize plugin or Android parcel behavior is asserted.'),
        ('InjectPorts.kt', 'package javax.inject\nannotation class Inject\nannotation class Singleton\n', 'Dependency injection annotations only; no Hilt component generation.')
    ]:
        (source / name).write_text(text)
        receipt['ports'][name] = {'sha256': digest(text.encode()), 'boundary': boundary}

    # Compile the actual repository entry helpers against the complete new factory.
    # These helpers are not executed: surrounding Android repository admission,
    # provider sessions and search acquisition retain explicit fail-closed ports.
    whole(base + 'agent/tool/SearchMergePolicy.kt')
    path = base + 'repository/ChatRepositoryImpl.kt'
    helpers = between(read(path), '    private suspend fun prepareSearchStage(', '\n    /** Advisory only:')
    delegate_signature = next(line for line in read(path).splitlines() if line.startswith('    private suspend fun delegateToProfile('))
    selected(path, '''package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.tool.ResolvedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.tool.DelegateProgress
import dev.chungjungsoo.gptmobile.data.agent.tool.DelegateProgressKind
import dev.chungjungsoo.gptmobile.data.agent.tool.selectionId
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.crawlerIntelligenceFor
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import kotlinx.serialization.json.*
internal class RetrievalRepositoryDeclarations(
    private val settingRepository: SettingRepository,
    private val retrievalRuntimeFactory: dev.chungjungsoo.gptmobile.data.retrieval.RetrievalRuntimeFactory?,
    private val invocationLedger: dev.chungjungsoo.gptmobile.data.accounting.InvocationLedger?
) {
    private data class Message(val content: String)
    private data class PrimaryPreparationInput(val chatToolConfig: ChatMcpToolConfig?, val effectiveUserMessages: List<Message>)
    private data class PrimaryRunAdmission(val turnKey: String, val researchChatId: Int, val researchPersistent: Boolean)
''' + helpers + '\n' + delegate_signature + '\nerror("Provider repository integration is outside this host fixture")\n}\n}\n',
             'Complete prepareSearchStage, generateRetrieval and retrievalProgressText bodies; actual delegateToProfile call signature. Surrounding repository/provider/persistence ports are not execution qualification.')
    path = base + 'agent/tool/MultiEngineSearchTool.kt'
    signature = between(read(path), 'internal fun aggregateWebSearch(', '\n    val available =')
    selected(path, 'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport dev.chungjungsoo.gptmobile.data.agent.*\nimport kotlinx.serialization.json.JsonObject\n' + signature + '\nerror("Whole multi-engine acquisition is qualified separately")\n}\n',
             'Actual aggregateWebSearch signature; behavior is a fail-closed port and not qualified by this fixture.')
    path = base + 'agent/tool/WebToolClassification.kt'
    line = next(line for line in read(path).splitlines() if line.startswith('internal fun ResolvedAgentTool.selectionId('))
    selected(path, 'package dev.chungjungsoo.gptmobile.data.agent.tool\n' + line + '\n', 'Actual stable tool identity declaration.')
    sliced(base + 'agent/tool/LocalDelegationCoordinator.kt', 'internal enum class DelegateProgressKind', '\nprivate fun estimatedDelegateTokens(',
           'package dev.chungjungsoo.gptmobile.data.agent.tool\n')
    path = base + 'accounting/InvocationLedger.kt'
    invocation = between(read(path), '@kotlinx.serialization.Serializable\ndata class ModelInvocation(', '\nclass TokenAllowanceReached')
    selected(path, 'package dev.chungjungsoo.gptmobile.data.accounting\nimport androidx.room.PrimaryKey\n' + invocation + '''
interface InvocationDao { suspend fun byId(id: String): ModelInvocation? }
class InvocationLedger(val dao: InvocationDao)
''', 'Complete content-free ModelInvocation data declaration; DAO lookup contract only, persistence/accounting owner not replaced or qualified.')
    path = base + 'model/ChatMcpToolConfig.kt'
    chat_fields = [next(line for line in read(path).splitlines() if line.startswith('    val ' + name + ':'))
                   for name in ('enabledToolIds', 'disabledToolIds', 'allowAllByDefault', 'allToolsDisabled', 'maxTools', 'maxToolCalls', 'intelligenceEffort')]
    selected(path, 'package dev.chungjungsoo.gptmobile.data.model\ndata class ChatMcpToolConfig(\n' + '\n'.join(chat_fields) + '\n)\n', 'Actual chat tool authority and effort field declarations for repository helper compilation; full chat policy behavior and admission remain outside scope.')
    port('ApiStatePort.kt', 'dto', 'class ApiState { class ToolCall }\n', 'Unused callback parameter for actual delegate method signature.')
    port('AcquisitionBudgetPort.kt', 'agent', '''
class ToolExecutionBudget {
    class Snapshot
    fun canExecute(): Boolean = error("Actual tool budget qualified in dedicated host/Android tests")
    fun remainingOutputBytes(): Int = error("Actual tool budget qualified separately")
    fun snapshot(): Snapshot = error("Actual tool budget qualified separately")
}
''', 'Search acquisition is a fail-closed port for repository helper compilation; real retrieval cloud ledger and physical boundary execute in this fixture.')
    path = base + 'agent/tool/SearchCrawlStage.kt'
    constructor = between(read(path), 'internal class SearchCrawlStage(', '\n    val operationEffect:')
    execute_signature = next(line for line in read(path).splitlines() if line.startswith('    suspend fun execute(')).rsplit(' = ', 1)[0]
    selected(path, 'package dev.chungjungsoo.gptmobile.data.agent.tool\nimport kotlinx.serialization.json.JsonObject\n' + constructor + '''
    val operationEffect: dev.chungjungsoo.gptmobile.data.agent.ToolOperationEffect get() = error("Crawler integration qualified separately")
''' + execute_signature + ' = error("Crawler integration qualified separately")\n}\n',
             'Actual constructor and execute signatures; unexecuted bodies fail closed. Whole production crawler behavior is compiled and tested by the separate managed/acquisition suites.')

    metadata_path = root / 'gradle/verification-metadata.xml'
    metadata = ET.fromstring(metadata_path.read_bytes())
    namespace = {'v': metadata.tag.split('}')[0].lstrip('{')}
    pins = {}
    for artifact in metadata.findall('.//v:artifact', namespace):
        pins.setdefault(artifact.attrib['name'], set()).update(row.attrib['value'] for row in artifact.findall('v:sha256', namespace))
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-2.4.10.jar',
             'kotlin-script-runtime-2.4.20.jar', 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar',
             'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-coroutines-test-jvm-1.11.0.jar',
             'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar',
             'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar',
             'mockk-core-jvm-1.14.11.jar', 'mockk-agent-api-jvm-1.14.11.jar', 'mockk-dsl-jvm-1.14.11.jar',
             'mockk-jvm-1.14.11.jar', 'mockk-agent-jvm-1.14.11.jar', 'byte-buddy-1.18.2.jar',
             'byte-buddy-agent-1.18.2.jar', 'objenesis-3.4.jar']
    jars = [dependencies / name for name in names]
    for jar in jars:
        if digest(jar.read_bytes()) not in pins.get(jar.name, set()):
            raise SystemExit('Repository-pinned dependency mismatch: ' + jar.name)
    receipt['dependencies'] = {jar.name: digest(jar.read_bytes()) for jar in jars}
    receipt['verification_metadata_sha256'] = digest(metadata_path.read_bytes())
    cp = ':'.join(map(str, jars))
    command = ['java', '-Xmx640m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
               '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-Xplugin=' + str(dependencies / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),
               '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))]
    receipt['compile_command'] = command
    compiled = subprocess.run(command, text=True, capture_output=True, timeout=180)
    (out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
    receipt['compile_exit'] = compiled.returncode
    code = compiled.returncode
    if code == 0:
        command = ['java', '-javaagent:' + str(dependencies / 'byte-buddy-agent-1.18.2.jar'), '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *test_classes]
        receipt['test_command'] = command
        tested = subprocess.run(command, text=True, capture_output=True, timeout=90)
        log = tested.stdout + tested.stderr
        (out / 'junit.log').write_text(log)
        receipt['test_exit'] = code = tested.returncode
        passed = re.search(r'OK \((\d+) tests\)', log)
        receipt['tests_run'] = int(passed[1]) if passed else None
        print(log)
    else:
        print(compiled.stdout + compiled.stderr)
    for path, expected in receipt['whole_files'].items():
        if digest((root / path).read_bytes()) != expected:
            raise SystemExit('Source changed during host run: ' + path)
    for path, entry in receipt['declaration_slices'].items():
        if digest((root / path).read_bytes()) != entry['source_sha256']:
            raise SystemExit('Declaration source changed during host run: ' + path)
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return code


if __name__ == '__main__':
    raise SystemExit(main())

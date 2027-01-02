#!/usr/bin/env python3
"""Execute production Research policy, migration and context-envelope owners on the JVM.

Whole policy/resolver/serializer/envelope/budget files are compiled. Exact selected
declarations provide enclosing app/profile/context contracts. Android annotations,
unrelated home preferences and absent live Free catalog observations are explicit
ports; no permission, provider dispatch, Compose, Room, or lifecycle qualification
is implied. Every compiled source and dependency is hashed in the receipt.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--dependencies', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    root, out, deps = args.repo.resolve(), args.out.resolve(), args.dependencies.resolve()
    sources = out / 'sources'
    sources.mkdir(parents=True, exist_ok=True)
    for stale in sources.glob('*.kt'):
        stale.unlink()
    sha = lambda content: hashlib.sha256(content).hexdigest()
    receipt = {'scope': __doc__, 'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(), 'whole_files': {}, 'declaration_slices': {}, 'ports': {}}
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
    tests = base.replace('/main/', '/test/')

    def whole(path):
        raw = (root / path).read_bytes()
        (sources / Path(path).name).write_bytes(raw)
        receipt['whole_files'][path] = sha(raw)

    def selected(path, name, transform, description):
        raw = (root / path).read_bytes()
        body = transform(raw.decode())
        (sources / name).write_text(body)
        receipt['declaration_slices'][path] = {'source_sha256': sha(raw), 'compiled_sha256': sha(body.encode()), 'selection': description}

    def port(name, body, boundary):
        (sources / name).write_text(body)
        receipt['ports'][name] = {'sha256': sha(body.encode()), 'boundary': boundary}

    for path in [
        'data/model/ResearchIntelligenceSettings.kt', 'data/model/ResearchIntelligenceSettingsSerializer.kt',
        'data/model/QuestionFrequency.kt', 'data/model/FeatureMaturity.kt', 'data/model/NewChatType.kt',
        'data/model/ToolServiceCatalog.kt', 'data/database/entity/ToolConnection.kt',
        'data/catalog/GitHubMarketplaceCatalog.kt', 'data/catalog/McpPresetCatalog.kt', 'data/catalog/MarketplaceBrowse.kt',
        'data/catalog/FreeMcpPresets.kt', 'data/catalog/LocalMcpPresets.kt', 'data/health/HealthConnectContract.kt',
        'data/context/EngineeringWorkingWindow.kt',
        'data/model/FeatureSettingsJson.kt', 'data/model/RetrievalIntelligenceSettings.kt', 'data/model/ConversationCombinedSettings.kt',
        'data/model/CrawlerIntelligenceSettings.kt', 'data/model/PluginExecutionSettings.kt', 'data/model/SearchSafeSearch.kt', 'data/model/WebSearchOptions.kt', 'data/model/SearchResultOrder.kt', 'data/model/ProfileBehaviorSettings.kt',
        'data/model/MultiSearchResearchSelection.kt', 'data/model/EffectiveResearchPlan.kt', 'data/agent/ResearchEffortAllocation.kt', 'data/model/DeepResearchSettings.kt', 'data/model/ResearchUserLimits.kt', 'data/model/ResearchReportDetail.kt',
        'data/model/ClientType.kt', 'data/model/FreeAiProvider.kt', 'data/amazon/AmazonProducts.kt',
        'data/database/entity/PlatformV2.kt', 'data/retrieval/RetrievalProfileResolver.kt',
        'data/research/ResearchIntelligencePolicy.kt', 'data/research/CompiledResearchEnvelope.kt', 'data/research/ResearchProviderBudget.kt',
        'data/research/feature/ResearchFeatureSettings.kt', 'data/research/feature/ResearchProfileResolver.kt', 'data/research/feature/ResearchIntelligenceResolver.kt',
        'data/context/TextTokenEstimate.kt', 'data/agent/tool/DelegationOutputBudget.kt',
        'data/agent/provider/ProviderRouteCapacity.kt', 'data/agent/provider/ProviderOutputLimits.kt',
        'data/openrouter/OpenRouterCatalogLimits.kt', 'data/openrouter/OpenRouterModel.kt'
    ]:
        whole(base + path)

    # Grouped permissions classify web providers using the installed marketplace definitions.
    selected(base + 'data/database/entity/ChatRoomV2.kt', 'ConversationMode.kt',
             lambda value: value.split('\n', 1)[0] + '\n' + value[value.index('object ConversationMode {'):],
             'Production conversation modes used by NewChatType. No Room persistence is exercised.')
    selected(base + 'data/marketplace/PublicCatalogAdapter.kt', 'PublicCatalogAdapter.kt',
             lambda value: value.split('\n', 1)[0] + '\nimport dev.chungjungsoo.gptmobile.data.catalog.McpCategory\n' +
             value[value.index('internal enum class PublicCatalogAdapter('):value.index('    fun request(')] + '}\n',
             'Complete adapter declarations and fields for marketplace classification, excluding HTTP requests and evidence parsing.')
    selected(base + 'data/marketplace/NativeMarketplaceCatalog.kt', 'NativeMarketplaceCatalog.kt',
             lambda value: value.split('\n', 1)[0] + '\n' + value[value.index('object NativeMarketplaceCatalog {'):value.index('    fun requiresKey(')] + '}\n',
             'Production registry and keyed providers used by GitHubMarketplaceCatalog. No live tools.')
    selected(base + 'data/context/ReplayAllowance.kt', 'ReplayAllowance.kt',
             lambda value: value.split('\n', 1)[0] + '\ninternal object ReplayAllowance {\n' +
             next(line for line in value.splitlines() if line.startswith('    const val UNKNOWN_TOOL_CONTEXT =')) + '\n}\n',
             'Actual unknown-tool window used by ProviderRouteCapacity. Context replay planning is separate.')

    selected(base + 'data/agent/IntelligenceEffort.kt', 'IntelligenceEffort.kt',
             lambda value: value[:value.index('    internal val budget:')].replace('import kotlin.coroutines.AbstractCoroutineContextElement\n', '').replace('import kotlin.coroutines.CoroutineContext\n', '') +
             value[value.index('    internal val combinedStop:'):value.index('    // Preserve persisted nominal limits')] +
             value[value.index('    companion object {'):value.index('/** Requested ceilings.')],
             'Exact persisted intelligence enum names and constructor values plus stable slider stops; budget and coroutine helpers are outside this policy fixture.')

    def app(value):
        names = ['edgeFades', 'questionFrequency', 'gatewayExclusiveConnections', 'researchFeature', 'conversationResearch', 'delegation', 'profileBehavior', 'pluginExecution', 'toolPluginStates']
        fields = [next(line.strip().rstrip(',') for line in value.splitlines() if line.strip().startswith('val ' + name + ':')) for name in names]
        methods = value[value.index('    fun isToolPluginEnabled('):value.index('    fun withDebugMetric(')]
        ids = value[value.index('object ToolPluginId {'):]
        return 'package dev.chungjungsoo.gptmobile.data.model\nimport kotlinx.serialization.Serializable\n@Serializable\ndata class AppFeatureSettings(\n' + ',\n'.join(fields) + '\n) {\n' + methods + '\n}\n' + ids
    selected(base + 'data/model/AppFeatureSettings.kt', 'AppFeatureSettings.kt', app, 'Exact research, plugin and enclosing preference field declarations and plugin permission methods; unrelated feature payloads stay JSON-preserved through the whole merge owner.')
    selected(base + 'data/model/ChatMcpToolConfig.kt', 'ChatMcpToolConfig.kt',
             lambda value: 'package dev.chungjungsoo.gptmobile.data.model\n@kotlinx.serialization.Serializable\ndata class ChatMcpToolConfig(\n' + next(line.strip().rstrip(',') for line in value.splitlines() if line.strip().startswith('val research:')) + '\n)\n',
             'Exact per-chat Research field. Tool permission execution is a separate boundary.')
    selected(base + 'data/assist/LocalAssistConfig.kt', 'LocalAssistConfig.kt', lambda value: value[:value.index('\nfun dev.chungjungsoo')], 'Whole LocalAssistSettingsMigration executed as part of FeatureSettingsJson; unrelated convenience extensions excluded.')
    selected(base + 'data/delegation/CanonicalModelIdentity.kt', 'CanonicalModelIdentity.kt', lambda value: value[:value.index('\nenum class ReadinessCheck')], 'Whole canonical identity and independence owner; unrelated live-readiness inspector excluded.')
    selected(base + 'data/delegation/DelegationPolicyResolver.kt', 'PermissionEnums.kt',
             lambda value: 'package dev.chungjungsoo.gptmobile.data.delegation\nimport kotlinx.serialization.Serializable\n' + '\n'.join('@Serializable\n' + line for line in value.splitlines() if line.startswith('enum class ScopedPermission ') or line.startswith('enum class WorkerSelectionMode ') or line.startswith('enum class DelegationFallback ')) + '\n',
             'Exact persisted permission enums.')

    def delegation(value):
        names = ['strategy', 'maxSearchQueries', 'searchResultsPerEngine', 'maxPages', 'crawlDepth', 'maxPageCharacters', 'evidenceSufficiencyPercent', 'enabled', 'cloudPermission', 'deepResearch', 'preparationTimeoutSeconds', 'allowRemoteWorkers', 'localPlatformsOnly']
        fields = [next(line.strip().rstrip(',') for line in value.splitlines() if line.strip().startswith('val ' + name + ':')) for name in names]
        fields.append(value[value.index('    @kotlinx.serialization.Transient\n    internal val reservedGatewayConnections:'):value.index('\n) {')].strip())
        consent = value[value.index('    fun remoteWorkersAllowed()'):value.index('    fun withRemoteWorkersAllowed(')]
        strategy = value[value.index('    fun withStrategy('):value.index('    /** Higher amounts favor')]
        locality = value[value.index('fun dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2.isPrivateDestination()'):value.index('/** UI workload presets')]
        return 'package dev.chungjungsoo.gptmobile.data.model\n@kotlinx.serialization.Serializable\ndata class ModelDelegationSettings(\n' + ',\n'.join(fields) + '\n) {\n' + consent + strategy + '}\n' + locality
    selected(base + 'data/model/ModelDelegationSettings.kt', 'ModelDelegationSettings.kt', delegation, 'Exact consumed data fields, remote consent and destination locality. The production strategy transformation executes.')
    selected(base + 'data/context/ConfiguredDispatchAuthority.kt', 'ConfiguredDispatchAuthority.kt',
             lambda value: 'package dev.chungjungsoo.gptmobile.data.context\nimport dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.research.researchHash\nimport kotlinx.serialization.encodeToString\nimport kotlinx.serialization.json.Json\ninternal object ConfiguredDispatchAuthority {\n' + next(line for line in value.splitlines() if 'internal fun profileRevision(' in line) + '\n}\n',
             'Actual credential-sensitive profile revision; permission lookup/transport are not exercised.')
    selected(base + 'data/research/ResearchEvidence.kt', 'ResearchHash.kt',
             lambda value: 'package dev.chungjungsoo.gptmobile.data.research\nimport java.security.MessageDigest\n' + next(line for line in value.splitlines() if line.startswith('fun researchHash(')) + '\n',
             'Exact SHA-256 identity helper; evidence storage not represented.')
    selected(base + 'data/research/ResearchModelCoordinator.kt', 'ResearchStageContracts.kt',
             lambda value: 'package dev.chungjungsoo.gptmobile.data.research\nimport kotlinx.serialization.Serializable\n@Serializable\n' + next(line for line in value.splitlines() if line.startswith('internal enum class ResearchModelStage')) + '\n' + next(line for line in value.splitlines() if line.startswith('internal data class ResearchModelRequestBudget(')) + '\n',
             'Exact stage and request-budget contract declarations; coordinator behavior is qualified separately.')

    def context(value):
        settings = value[value.index('@Serializable\ndata class TokenBudgetSettings'):value.index('\ndata class ContextPlan')]
        estimate = next(line for line in value.splitlines() if 'fun estimate(text: String)' in line)
        return 'package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n' + settings + '\nobject ContextBudgetService {\n' + estimate + '\n}\n'
    selected(base + 'data/context/ContextBudgetService.kt', 'ContextBudgetService.kt', context, 'Complete TokenBudgetSettings normalization and actual estimator entry; text estimator whole owner compiled. Chat/tool planner excluded.')
    selected(base + 'data/context/RequestAdmission.kt', 'CapacityProvenance.kt',
             lambda value: 'package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n' + value[value.index('@Serializable\nenum class CapacityProvenance'):value.index('\n\n', value.index('@Serializable\nenum class CapacityProvenance'))] + '\n',
             'Exact capacity provenance enum used by ProviderRouteCapacity.')
    selected(base + 'data/context/ReasoningCapabilityRepository.kt', 'ReasoningCapabilityObservation.kt',
             lambda value: 'package dev.chungjungsoo.gptmobile.data.context\n' + value[value.index('enum class ReasoningCapabilityStatus'):value.index('\ninternal data class ReasoningCapabilityProbe')] + '\n',
             'Exact verified context observation contract; live probing remains outside this host test.')
    selected(base + 'data/context/ReasoningPolicy.kt', 'ReasoningMode.kt',
             lambda value: 'package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n' + value[value.index('@Serializable\nenum class ReasoningMode'):value.index('\n\n', value.index('@Serializable\nenum class ReasoningMode'))] + '\n',
             'Exact persisted reasoning mode enum.')

    port('AndroidParcelPorts.kt', 'package android.os\ninterface Parcelable\n', 'Parcelable transport absent; complete PlatformV2 fields and serializer execute.')
    port('RoomPorts.kt', 'package androidx.room\nannotation class ColumnInfo(val name: String = "", val defaultValue: String = "")\nannotation class Ignore\nannotation class Index(val value: Array<String>, val unique: Boolean = false)\nannotation class Entity(val tableName: String = "", val indices: Array<Index> = [])\nannotation class PrimaryKey(val autoGenerate: Boolean = false)\n', 'Annotations only; no database behavior implied.')
    port('ParcelizePort.kt', 'package kotlinx.parcelize\nannotation class Parcelize\n', 'No Android parcel plugin behavior implied.')
    port('GeminiPort.kt', 'package dev.chungjungsoo.gptmobile.data.model\nobject GeminiSafetySettings { const val BLOCK_NONE = "BLOCK_NONE" }\n', 'Default platform field constant; provider safety execution excluded.')
    port('BuildConfigPort.kt', 'package dev.chungjungsoo.gptmobile\nobject BuildConfig { const val FREE_LLM7_APPROVED = false }\n', 'Provider approval remains false in fixture; no live provider used.')
    port('HomePorts.kt', 'package dev.chungjungsoo.gptmobile.data.model\n@kotlinx.serialization.Serializable data class HomeToolSubject(val id: String = "")\n@kotlinx.serialization.Serializable data class SettingsHomeConfiguration(val schemaVersion: Int = 1) { fun normalized(): SettingsHomeConfiguration = error("Home normalization outside this fixture") }\n', 'Unrelated home settings fail if exercised.')
    port('FreeCatalogPort.kt', 'package dev.chungjungsoo.gptmobile.data.free\nimport dev.chungjungsoo.gptmobile.data.model.FreeAiProvider\ndata class CatalogModel(val id: String = "", val contextTokens: Int? = null, val outputTokens: Int? = null)\nobject FreeCatalogState { fun model(provider: FreeAiProvider, model: String): CatalogModel? = null; fun models(provider: FreeAiProvider): List<CatalogModel> = error("Catalog profile activation outside fixture") }\n', 'No live Free model catalog is hydrated. Actual provider fixed caps and unknown-capacity behavior execute; observed capacity is separately supplied with exact route bindings.')
    port('OutputAllowancePort.kt', 'package dev.chungjungsoo.gptmobile.data.context\nobject EffectiveOutputAllowance { const val DEFAULT_TOKENS = 2048L }\n', 'Unexercised default output constant for ProviderOutputLimits.effective; budget tests supply explicit caps.')

    classes = []
    for path in ['data/model/ResearchPresetPolicyTest.kt', 'data/research/ResearchIntelligencePolicyTest.kt', 'data/model/ResearchIntelligenceSettingsMigrationTest.kt', 'data/research/CompiledResearchEnvelopeTest.kt', 'data/research/ResearchProviderBudgetTest.kt']:
        whole(tests + path)
        classes.append('dev.chungjungsoo.gptmobile.' + path.removesuffix('.kt').replace('/', '.'))
    lock_path = root / 'gradle/verification-metadata.xml'
    lock = ET.parse(lock_path)
    names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-2.4.10.jar', 'kotlin-script-runtime-2.4.20.jar', 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'annotations-23.0.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar']
    jars = [deps / name for name in names]
    receipt['dependencies'] = {}
    for jar in jars:
        digest = sha(jar.read_bytes())
        approved = {row.get('value') for row in lock.findall(f".//{{*}}artifact[@name='{jar.name}']/{{*}}sha256")}
        if digest not in approved:
            raise SystemExit('Repository-pinned dependency mismatch: ' + jar.name)
        receipt['dependencies'][jar.name] = digest
    receipt['verification_metadata_sha256'] = sha(lock_path.read_bytes())
    cp = ':'.join(map(str, jars))
    command = ['java', '-Xmx768m', '-XX:ActiveProcessorCount=2', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '21', '-opt-in=kotlinx.serialization.ExperimentalSerializationApi', '-Xplugin=' + str(deps / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'), '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(sources.glob('*.kt')))]
    receipt['compile_command'] = command
    result = subprocess.run(command, cwd=root, capture_output=True, text=True, timeout=180)
    (out / 'compile.log').write_text(result.stdout + result.stderr)
    receipt['compile_exit'] = result.returncode
    code = result.returncode
    if code == 0:
        command = ['java', '-ea', '-Xmx256m', '-XX:ActiveProcessorCount=2', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *classes]
        receipt['test_command'] = command
        result = subprocess.run(command, cwd=root, capture_output=True, text=True, timeout=90)
        (out / 'junit.log').write_text(result.stdout + result.stderr)
        receipt['test_exit'] = code = result.returncode
        match = re.search(r'OK \((\d+) tests\)', result.stdout)
        receipt['tests_executed'] = int(match[1]) if match else None
    print(result.stdout + result.stderr)
    for path, expected in receipt['whole_files'].items():
        if sha((root / path).read_bytes()) != expected:
            raise SystemExit('Source changed during validation: ' + path)
    for path, entry in receipt['declaration_slices'].items():
        if sha((root / path).read_bytes()) != entry['source_sha256']:
            raise SystemExit('Declaration changed during validation: ' + path)
    receipt['runner_sha256'] = sha(Path(__file__).read_bytes())
    (out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
    return code


if __name__ == '__main__':
    raise SystemExit(main())

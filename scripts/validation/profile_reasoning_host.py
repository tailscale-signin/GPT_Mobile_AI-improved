#!/usr/bin/env python3
"""Execute profile reasoning, provider control serialization and frozen dispatch on the host JVM.

Whole policy, route telemetry, privacy context and receipt owners are compiled. Source-exact
declarations supply retry configuration, pure output admission and wire DTOs. Ports isolate the
clock, logging, profile revision and Android/tool/orchestration types. No Android UI,
provider effectiveness, network dispatch or persisted database behavior is qualified here.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

from gateway_remaining_jvm import PINS


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    root, out = args.repo.resolve(), args.out.resolve()
    source = out / 'source'
    source.mkdir(parents=True, exist_ok=True)
    for stale in source.glob('*.kt'):
        stale.unlink()
    jars = [args.dependencies / name for name in PINS]
    for jar in jars:
        if digest(jar.read_bytes()) != PINS[jar.name]:
            raise SystemExit('Pinned dependency mismatch: ' + jar.name)
    base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
    testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
    receipt = dict(scope=__doc__, dependencies=PINS, whole_files=[], declarations=[], ports={}, commands=[], live_requests=False,
                   source_revision=subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(), runner_sha256=digest(Path(__file__).read_bytes()))

    def whole(path):
        raw = (root / path).read_bytes()
        (source / Path(path).name).write_bytes(raw)
        receipt['whole_files'].append(dict(path=path, source_sha256=digest(raw)))

    def declaration(path, start, end=None):
        raw = (root / base / path).read_bytes()
        text = raw.decode()
        first = text.index(start)
        selected = text[first:text.index(end, first)] if end else text[first:]
        receipt['declarations'].append(dict(path=base + path, source_sha256=digest(raw), start=start, end=end, compiled_sha256=digest(selected.encode())))
        return selected

    owners = [
        'agent/provider/ProviderCredentialRotation', 'network/ProviderRouteTelemetry', 'readiness/ConfiguredInferenceRoute', 'readiness/ReadinessInvalidation', 'privacy/ConversationPrivacyContext',
        'network/ProviderRouteHealth', 'readiness/ReadinessHints', 'readiness/ReadinessSettings', 'agent/provider/OpenAiPromptCache',
        'github/GitHubStageBudget', 'github/GatewayChatProfilePolicy', 'queue/GatewayQueuedSelection', 'context/ProfileReasoningPreference', 'context/EffectiveProfileSettings', 'context/ReasoningPolicy', 'context/UsefulOutputBudget', 'context/LocalOutputAllocation', 'agent/IntelligenceEffort',
        'agent/AnswerOnlySynthesisScope', 'agent/provider/RequestConstraints', 'agent/provider/ProviderSessionDispatcher',
        'agent/provider/GitHubReasoningPolicy', 'agent/provider/OpenAiResponsesReasoning',
        'agent/provider/OpenRouterTurnReasoning', 'agent/provider/OpenRouterTurnRouting', 'agent/provider/IntelligenceAdvisorySchema', 'agent/provider/ProviderResponseFormatPolicy', 'agent/provider/GeminiAdaptiveEffort',
        'agent/provider/AnthropicAdaptiveEffort', 'agent/provider/DeepSeekAdaptiveEffort',
        'network/ReasoningControlReceipt', 'network/ReasoningDecisionEvidence', 'network/SerializedToolSourceRanges', 'network/ProviderReasoningCapabilities', 'network/OpenRouterReasoningBudget',
        'openrouter/OpenRouterPolicy', 'openrouter/account/OpenRouterAccount', 'openrouter/OpenRouterProfileOverrides',
        'openrouter/OpenRouterCatalogLimits', 'openrouter/OpenRouterModel', 'openrouter/OpenRouterAdvancedOptions', 'openrouter/OpenRouterCatalogSnapshotStore',
        'dto/openai/request/ChatCompletionRequest', 'dto/openai/request/ChatMessage',
        'dto/openai/request/ResponsesRequest', 'dto/openai/common/Role', 'dto/openai/common/MessageContent',
        'nvidia/NvidiaRequestPolicy', 'nvidia/NvidiaModelCapabilities', 'model/ClientType'
    ]
    for name in owners:
        whole(base + name + '.kt')
    whole('app/src/main/kotlin/dev/chungjungsoo/gptmobile/domain/model/OpenRouterSettings.kt')
    tests = [
        'agent/provider/ProviderCredentialRotationTest', 'network/ProviderRouteTelemetryTest', 'network/ProviderRouteHealthTest', 'readiness/ComposerActivityTest', 'readiness/ReadinessSettingsTest', 'agent/provider/OpenAiPromptCacheTest', 'openrouter/OpenRouterCatalogLimitsTest',
        'openrouter/OpenRouterWorkspaceContractTest', 'openrouter/OpenRouterPresenceTest', 'openrouter/OpenRouterCatalogSnapshotStoreTest',
        'github/GitHubMechanicalStageBudgetTest', 'agent/provider/GitHubReasoningPolicyTest', 'context/ProfileReasoningPreferenceTest', 'context/EffectiveProfileSettingsTest', 'context/UsefulOutputBudgetTest', 'agent/provider/OpenRouterTurnReasoningTest', 'agent/provider/OpenRouterTurnRoutingTest', 'agent/provider/IntelligenceAdvisorySchemaTest', 'agent/provider/ProviderResponseFormatPolicyTest',
        'agent/provider/AnswerOnlySynthesisDispatchTest', 'agent/provider/GitHubSelectedProviderDispatchTest', 'agent/provider/ProfileReasoningDispatchTest', 'agent/provider/OpenAiResponsesReasoningTest',
        'agent/provider/AnthropicAdaptiveEffortTest', 'agent/provider/DeepSeekAdaptiveEffortTest',
        'agent/provider/GeminiAdaptiveEffortTest', 'network/ReasoningControlReceiptTest', 'network/OpenRouterReasoningBudgetTest', 'network/ModelOutputBudgetTest',
        'network/ReasoningDecisionEvidenceTest', 'nvidia/NvidiaRequestPolicyTest'
    ]
    for name in tests:
        whole(testbase + name + '.kt')
    whole('app/src/main/kotlin/dev/chungjungsoo/gptmobile/util/StreamPresentationPolicy.kt')
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/util/StreamPresentationPolicyTest.kt')
    def header(package):
        return 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.*\nimport kotlinx.serialization.json.*\n'
    availability = 'network/gateway/GatewayAvailability.kt'
    reader = 'agent/InstantParallelReader.kt'
    declarations = {
        'GatewayAvailability.kt': header('network.gateway') +
            declaration(availability, 'internal enum class GatewayAvailabilityStatus', '    /** Fresh server proof') +
            ') {\n' + declaration(availability, '    val isOnline:', '\n    internal fun fresh(') + '\n}\n' +
            declaration(availability, 'internal const val GATEWAY_AVAILABILITY_FRESH_MILLIS', '\n'),
        'InstantParallelReader.kt': header('agent') +
            'import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\n' +
            'import dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy\n' +
            'import dev.chungjungsoo.gptmobile.data.model.ClientType\ninternal object InstantParallelReader {\n' +
            declaration(reader, '        fun supportsProfile(', '\n\n') + '\n' +
            declaration(reader, '        const val ROLE =', '        const val READER_DEADLINE_MILLIS') + '}\n',
        'ContinuationTrigger.kt': header('agent') + declaration('agent/OutputLimitRecoverySession.kt', 'internal enum class ContinuationTrigger', '\n\n'),
        'ModelIdentifier.kt': header('diagnostics') + declaration('diagnostics/OutputFingerprint.kt', 'private val modelIdentifier', '\n\ndata class OutputTraceOwner'),
        'LocalGatewayTurn.kt': declaration('network/gateway/GatewayExecution.kt', 'package dev.chungjungsoo.gptmobile.data.network.gateway', '\n@Serializable\ninternal data class GatewayExecution'),
        'RetryConfig.kt': header('network') + 'object ResilientStreamingClient {\n' +
            declaration('network/ResilientStreamingClient.kt', '    data class RetryConfig(', '\n\n') + '\n}\n',
        'GatewayExclusiveConnectionKey.kt': header('network.gateway') + 'import dev.chungjungsoo.gptmobile.data.research.researchHash\n' +
            declaration('network/gateway/GatewayExclusivePolicy.kt', 'internal fun gatewayExclusiveConnectionKey(', '\n\n'),
        'ResponseDetail.kt': header('agent') + declaration('agent/ResponseDetail.kt', '@Serializable\nenum class ResponseDetail {', '\n\n    fun instruction(') + '\n}\n',
        'GatewayExclusiveTurn.kt': header('network.gateway') + 'import dev.chungjungsoo.gptmobile.data.queue.GatewayQueuedSelection\n' +
            'internal class GatewayWebFilters\n' + declaration('network/gateway/GatewayExclusivePolicy.kt', 'internal class GatewayExclusiveTurn(', '\n\n'),
        'GatewayAvailabilityModel.kt': header('network.gateway') + declaration('network/gateway/GatewayAvailability.kt', 'internal fun validGatewayAvailabilityModel(', '\n\n'),
        'GatewayProfilePolicy.kt': header('github') + 'import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.model.*\n' +
            'internal object GitHubAutonomousEngineeringPolicy {\n' +
            declaration('github/GitHubAutonomousEngineeringPolicy.kt', '    fun enabled(', '    fun instruction(') + '}\n',
        'Locality.kt': header('model') +
            declaration('model/ModelDelegationSettings.kt', 'fun ClientType.isLocalPlatform()', '/** UI workload presets'),
        'StageAdmission.kt': header('context') + 'internal object RequestAdmission {\n' + declaration('context/RequestAdmission.kt', '    fun estimateSafety(', '\n}') + '\n}\n',
        'ReviewCompatibility.kt': header('github') + 'internal object GitHubReviewCompatibility {\n' + declaration('github/GitHubReviewCompatibility.kt', '        const val OUTPUT_TOKENS =', '        fun isPreflightRole(') + '\n}\n',
        'ReviewSchema.kt': header('github') + 'internal object GitHubReviewSchema {\n' + declaration('github/GitHubReviewSchema.kt', '    const val OUTPUT_TOKENS =', '\n\n') + '\n}\n',
        'OutputAllowance.kt': header('network') + declaration('network/ModelOutputPreparation.kt', 'internal fun applyOutputAllowance('),
        'GeminiBudgetAdmission.kt': header('network') + 'import dev.chungjungsoo.gptmobile.data.context.ReasoningMode\n' + declaration('network/ModelRequestPreparation.kt', 'internal fun requireExplicitGeminiThinkingBudget(', '\nprivate fun kotlin.coroutines'),
        'GoogleGeneration.kt': header('dto.google.request') + declaration('dto/google/request/GenerateContentRequest.kt', '@OptIn(ExperimentalSerializationApi::class)\n@Serializable\ndata class GenerationConfig(', '\n@Serializable\ndata class GoogleToolConfig('),
    }
    for name, body in declarations.items():
        (source / name).write_text(body)
    ports = {
        'RouteDiagnosticPort.kt': header('diagnostics') + 'object AppLogRecorder { fun record(tag:String,message:String) {} }\n',
        'DiagnosticPorts.kt': header('diagnostics') + 'object DiagnosticRecordChunks { fun sha256(value:String)=java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) } }\n',
        'GitHubPorts.kt': header('github') + '''
enum class GitHubIntelligenceLevel { INSTANT, INTELLIGENT, DEEP_ENGINEERING, MAXIMUM_INTELLIGENCE }
enum class GitHubReasoningEffort(val wire: String) { LOW("low"), MEDIUM("medium"), HIGH("high"), MAXIMUM("high") }
class GitHubSamplingSettings
fun String.githubOperationFamily() = this
''',
        'ContextPorts.kt': header('context') + '''
class PlannedContextCapacity
internal object ConfiguredDispatchAuthority {
    fun profileRevision(profile:dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2) = profile.hashCode().toString()
}
class ConversationTurn
class ReasoningAdmissionException(val requested:ReasoningMode): IllegalArgumentException()
object RequestLimitResolver { data class Result(val tokens:Int?); fun output(preferred:Int?, maximum:Int?) = Result(listOfNotNull(preferred, maximum).minOrNull()) }
''',
        'GatewayPorts.kt': header('network.gateway') + 'class GatewayContinuationBinding\n',
        'LocalPorts.kt': header('localruntime') + 'enum class LocalStructuredOutputMode { NATIVE_JSON_SAFE_V1 }; class LocalEngineSpec\n',
        'AgentPorts.kt': header('agent') + '''
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.Flow
class ProgressDeadlineSettings
class ToolDefinitionsRejectedException(message:String):Exception(message)
data class AgentToolDefinition(val name:String, val description:String="", val inputSchema:JsonObject=JsonObject(emptyMap()), val modelVisible:Boolean=true)
interface AgentTool { val definition:AgentToolDefinition }
sealed interface ToolResultContent { data class Json(val value:JsonElement):ToolResultContent }
data class AgentToolResult(val callId:String, val content:ToolResultContent, val isError:Boolean=false, val executionReceipt:JsonObject?=null)
sealed interface ProviderEvent {
    data class ToolCall(val callId:String,val name:String,val arguments:JsonObject):ProviderEvent
    data class ToolResult(val call:ToolCall,val result:AgentToolResult):ProviderEvent
    data class TextDelta(val text:String):ProviderEvent
    data class Usage(val providerResponseTiming:dev.chungjungsoo.gptmobile.data.network.ProviderResponseTiming?=null,val cachedPromptTokens:Int?=null,val advisoryRole:String?=null):ProviderEvent
    data class Failed(val message:String="",val errorCode:String?=null,val failureDetails:JsonObject?=null):ProviderEvent
    data object Completed:ProviderEvent
}
data class AgentToolExchange(val calls:List<ProviderEvent.ToolCall>,val results:List<AgentToolResult>)
interface AgentProviderSession { val handlesToolsInternally:Boolean get()=false; val supportsIntelligenceRunControl:Boolean get()=false; val supportsAnswerOnlySynthesis:Boolean get()=false; val handlesToolResultRecovery:Boolean get()=false; fun streamRound(tools:List<AgentToolDefinition>,exchanges:List<AgentToolExchange>):Flow<ProviderEvent> }
class CombinedExecutionContext(val plan:Plan?=null,val role:String="") { class Plan { fun outputTokens(role:String):Int=4096 } }
class TaskObjectiveScope: AbstractCoroutineContextElement(Key) { companion object Key: CoroutineContext.Key<TaskObjectiveScope>; val permitsAnyTools=true; val permitsOpaqueTools=true; val hasToolExclusions=false; fun permits(tool:AgentToolDefinition)=true }
''',
        'DispatcherPorts.kt': header('agent.provider') + 'internal fun dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession.withRemoteInferenceAdmission(route:String,opportunistic:Boolean=false)=this\n',
        'PlatformPorts.kt': header('database.entity') + 'data class PlatformV2(val name:String, val uid:String="profile", val compatibleType:dev.chungjungsoo.gptmobile.data.model.ClientType=dev.chungjungsoo.gptmobile.data.model.ClientType.OPENAI,val reasoning:Boolean=false,val apiUrl:String="",val model:String="",val enabled:Boolean=true)\n',
        'ResearchPorts.kt': header('research') + 'fun researchHash(value:String)=value.hashCode().toString()\n',
        'OllamaPorts.kt': header('ollama') + '@Serializable data class OllamaOptions(val temperature:Float?=null)\n',
        'NetworkPorts.kt': header('network') + '''
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
object ProviderElapsedClock { fun now()=System.nanoTime()/1_000_000L }
data class ProviderResponseTiming(val responseHeadersMs:Long?=null)
data class ProviderRequestConfig(val apiUrl:String, val token:String?, val providerType:String?=null, val selectedModel:String?=null, val profileRevision:String?=null, val configuredProfileReasoning:Boolean?=null, val allowReasoning:Boolean=true, val reasoningMode:ReasoningMode=ReasoningMode.AUTO, val maximizeReasoning:Boolean=false, val requestedIntelligenceEffort:IntelligenceEffort?=null, val reasoningPreferenceSource:String?=null, val reasoningCapabilityRouting:String?=null, val reasoningFallbackCandidatesPresent:Boolean=false, val reasoningControlIntentionallyOmitted:Boolean=false,val requestRole:String="primary",val requireGatewayConversation:Boolean=false,val gatewayExclusiveLevel:String?=null,val freeProvider:String?=null,val gatewayExecutionTelemetry:Boolean=false,val profileUid:String?=null)
'''
    }
    for name, body in ports.items():
        (source / name).write_text(body)
        receipt['ports'][name] = digest(body.encode())
    cp = os.pathsep.join(map(str, jars))
    command = ['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21',
               '-Xplugin='+str(args.dependencies/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(out/'tests.jar'),*map(str,sorted(source.glob('*.kt')))]
    receipt['commands'].append(command)
    compiled = subprocess.run(command,capture_output=True,text=True)
    (out/'compile.log').write_text(compiled.stdout+compiled.stderr)
    receipt['compile_exit']=compiled.returncode
    if compiled.returncode:
        (out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
        print(compiled.stdout+compiled.stderr)
        return compiled.returncode
    command = ['java','-ea','-Xmx256m','-cp',os.pathsep.join([str(out/'tests.jar'),cp]),'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.util.StreamPresentationPolicyTest',*['dev.chungjungsoo.gptmobile.data.'+name.replace('/','.') for name in tests]]
    receipt['commands'].append(command)
    tested = subprocess.run(command,capture_output=True,text=True)
    logs=tested.stdout+tested.stderr
    (out/'junit.log').write_text(logs)
    passed=re.search(r'OK \((\d+) tests\)',logs)
    receipt.update(test_exit=tested.returncode,tests_run=int(passed[1]) if passed else None)
    for owner in receipt['whole_files']:
        if digest((root/owner['path']).read_bytes()) != owner['source_sha256']:
            raise SystemExit('Source changed during validation: '+owner['path'])
    (out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
    print(logs)
    return tested.returncode


if __name__ == '__main__':
    raise SystemExit(main())

#!/usr/bin/env python3
"""Execute Gateway wait/negotiation and scoped answer-delivery behavior on the JVM.

Whole production wait eligibility, fresh route/network admission, existing shared cache,
control negotiation and answer observation/publication helpers execute with checked-in tests.
Source-exact decision, provider-wait schema, connectivity fallback, route digest and exception declarations are
compiled. Android database/message DTOs, local network epoch/runtime observations and the
Gateway HTTP interface are declared ports. This does not exercise Room transactions,
WorkManager restart, the full runner, physical HTTP, Android UI rendering or a device.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
out = args.out.resolve()
if out.exists() and any(out.iterdir()):
    parser.error('Select a new evidence directory; prior receipts are retained.')
source = out / 'sources'
source.mkdir(parents=True)
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
receipt = {'scope': __doc__, 'base_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(), 'whole_files': {}, 'declarations': [], 'ports': {}, 'dependencies': {}}
sha = lambda value: hashlib.sha256(value).hexdigest()
header = lambda package: 'package dev.chungjungsoo.gptmobile.data.' + package + '\nimport kotlinx.serialization.*\nimport kotlinx.serialization.json.*\n'

def whole(path):
    raw = (root / path).read_bytes()
    (source / Path(path).name).write_bytes(raw)
    receipt['whole_files'][path] = sha(raw)

def part(path, start, end):
    raw = (root / (base + path)).read_bytes()
    value = raw.decode()
    assert value.count(start) == 1, start
    i = value.index(start)
    body = value[i:value.index(end, i)]
    receipt['declarations'].append({'path': base + path, 'source_sha256': sha(raw), 'body_sha256': sha(body.encode()), 'start': start, 'end': end})
    return body

for name in ['network/gateway/GatewayCapabilityWait', 'network/gateway/GatewayCapabilityFailureEvidence', 'network/gateway/GatewayCapabilityReadRevisions', 'network/gateway/GatewayControlNegotiation', 'context/RouteCapabilityCache', 'agent/AnswerDeliveryReceipt', 'agent/ObservedExecutionOutcome', 'agent/ToolOperationEffect']:
    whole(base + name + '.kt')
tests = ['network.gateway.GatewayCapabilityWaitTest', 'network.gateway.GatewayCapabilityResumeNegotiationTest', 'agent.AnswerDeliveryReceiptTest', 'agent.ProviderWaitCheckpointSchemaTest']
for name in tests:
    whole('app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/' + name.replace('.', '/') + '.kt')

declarations = {
    'Decision.kt': header('network') + part('network/ProviderLimitDecision.kt', '@Serializable\ndata class ProviderLimitDecision(', '\ninternal suspend fun ProviderLimitDecision.bindAuthority') + '\n' + part('network/ProviderLimitDecision.kt', 'internal fun providerConnectivityWait(', '\n/** A durable wait follows'),
    'GatewayException.kt': header('network.gateway') + part('network/gateway/GatewayAPIImpl.kt', 'internal class GatewayCapabilityDiscoveryException(', '\nprivate data class GatewayCapabilityDecodeIssue'),
    'ResearchHash.kt': header('research') + 'import java.security.MessageDigest\n' + part('research/ResearchEvidence.kt', 'fun researchHash(text: String): String =', '\n'),
    'OutputOrigin.kt': header('diagnostics') + part('diagnostics/OutputFingerprint.kt', '@Serializable\nenum class OutputOrigin', '\n\n@Serializable'),
    'ConnectionHealth.kt': header('network') + part('network/LocalServiceHealth.kt', 'enum class ConnectionHealth {', '\n\n/** DNS'),
    'WaitCheckpoint.kt': header('agent') + 'import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2\nimport dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision\nimport dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig\nimport dev.chungjungsoo.gptmobile.data.research.ResearchDeferredStage\n' + part('agent/ProviderWaitStore.kt', '@Serializable\ninternal enum class ProviderWaitMode', '\ninternal data class ProviderWaitResume'),
    'MemoryToolCheckpoint.kt': header('agent') + part('agent/LocalMemoryWait.kt', '@Serializable\ndata class MemoryToolCheckpoint(', '\n@Serializable\ndata class MemoryOutputCheckpoint'),
}
for name, body in declarations.items():
    (source / name).write_text(body)
route_digest = part('network/gateway/GatewayClientDiagnostics.kt', '    fun routeIdentity(config: ProviderRequestConfig): String {', '\n    fun runtimeEpoch')
ports = {
    'NetworkPorts.kt': header('network') + '''
import dev.chungjungsoo.gptmobile.data.research.researchHash
@Serializable class GitHubProviderCheckpoint
@Serializable class GitHubTransportCheckpoint(val key:String)
data class ProviderRequestConfig(val apiUrl:String,val token:String?,val extraHeaders:Map<String,String> = emptyMap(),val profileUid:String?=null,val profileRevision:String?=null,val providerType:String?=null,val selectedModel:String?=null,val lockedModel:String?=null,val continuationPrefixDigest:String?=null,val requestRole:String="primary",val gatewayConversationSync:Boolean=false,val queuePersistent:Boolean=false,val profileName:String?=null)
object LocalServiceHealth { var networkEpoch:Long=0; fun networkChanged() { networkEpoch++ } }
class LocalServiceUnavailableException(val health:ConnectionHealth,message:String):java.io.IOException(message)
class ProviderConnectivityPendingException(val dnsRecovery:Boolean,val retryAfterMs:Long=0):java.io.IOException()
object ProviderCooldown { fun scope(config:ProviderRequestConfig)=researchHash(config.apiUrl) }
object ProviderRetryPolicy { fun deadlineMillis(now:Long,delay:Long)=now+delay }
enum class NetworkFailureKind(val code:String) { DNS("DNS"), DISCONNECTED("DISCONNECTED") }
''',
    'ContextPorts.kt': header('context') + '''
import kotlin.coroutines.*
@Serializable class CapturedProviderAuthority
enum class InferencePreflightReason { GATEWAY_ISOLATION_UNAVAILABLE, GATEWAY_CAPABILITY_UNAVAILABLE }
class RequestDispatchContext:AbstractCoroutineContextElement(Key) { companion object Key:CoroutineContext.Key<RequestDispatchContext>; fun rejectedBeforeInference(reason:InferencePreflightReason) {} }
''',
    'AgentPorts.kt': header('agent') + '''
import kotlin.coroutines.*
interface AgentTool
@Serializable class AgentStageRequest
@Serializable class LocalMemoryWaitCheckpoint
interface ApprovedReadOnlyAgentTool { val approvedReadOnly:Boolean }
data class AgentToolResult(val executionReceipt:JsonObject?=null,val errorCode:String?=null,val isError:Boolean=false,val toolCallBudgetUsed:Int?=null,val toolCallBudgetLimit:Int?=null,val toolResultBudgetUsedBytes:Int?=null,val toolResultBudgetLimitBytes:Int?=null)
object ToolResultEnvelope { val unknownOutcomeCodes=emptySet<String>() }
object ToolFailureMetadata { fun retryable(result:AgentToolResult):Boolean=error("Tool recovery is outside this harness") }
class LocalMemoryWaitScope(val runId:String):AbstractCoroutineContextElement(Key) { companion object Key:CoroutineContext.Key<LocalMemoryWaitScope>; var taskDeadlineMillis:Long?=null }
''',
    'MessagePorts.kt': header('database.entity') + '''
import dev.chungjungsoo.gptmobile.data.agent.AnswerDeliveryReceipt
@Serializable data class PlatformV2(val uid:String,val name:String,val model:String)
enum class AssistantTimelineItemType { NOTICE }
data class AssistantTimelineItem(val type:AssistantTimelineItemType,val answerDelivery:AnswerDeliveryReceipt?=null)
data class MessageV2(val id:Int=0,val chatId:Int=0,val currentRunId:String?=null,val ownershipFence:Long=0,val content:String,val platformType:String?,val timeline:List<AssistantTimelineItem> = emptyList())
''',
    'GatewayPorts.kt': header('network.gateway') + '''
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.research.researchHash
interface GatewayAPI { suspend fun getCapabilities(config:ProviderRequestConfig,forceRefresh:Boolean=false):GatewayCapabilities? }
data class GatewayCapabilities(val gatewayVersion:String?=null,val version:String?=null,val instanceId:String?=null,val acceptedRequestHeaders:List<String> = emptyList(),val build:JsonObject?=null,val features:Map<String,JsonElement> = emptyMap()) { fun supportsFeature(name:String)=features[name]==JsonPrimitive(true) }
fun gatewayStoresVisibleTurn(config:ProviderRequestConfig):Boolean = error("Conversation retention is outside this host scope")
object GatewayClientDiagnostics {
 const val CLIENT_HEADER="X-Gateway-Client"
 private val diagnosticHeaders=setOf(CLIENT_HEADER.lowercase(),"x-gateway-diagnostic-session","x-gateway-diagnostic-started","traceparent","tracestate","baggage")
 private val instances=java.util.concurrent.ConcurrentHashMap<String,String>()
''' + route_digest + '''
 fun runtimeEpoch(config:ProviderRequestConfig)=instances[routeIdentity(config)] ?: "unobserved"
 fun capabilityEpoch(config:ProviderRequestConfig)=runtimeEpoch(config)
 fun observeInstance(config:ProviderRequestConfig,instanceId:String?) { if(instanceId!=null) instances[routeIdentity(config)]=instanceId }
 fun preparationHeaders(config:ProviderRequestConfig)=config.extraHeaders
}
''',
    'DiagnosticPorts.kt': header('diagnostics') + 'object AppLogRecorder { fun record(tag:String,message:String) {} }\n',
    'ModelPorts.kt': header('model') + '@Serializable class ChatMcpToolConfig\n',
    'ResearchPorts.kt': header('research') + '@Serializable class ResearchDeferredStage\n'
}
for name, body in ports.items():
    (source / name).write_text(body)
    receipt['ports'][name] = sha(body.encode())
metadata = ET.parse(root / 'gradle/verification-metadata.xml').getroot()
for node in metadata.iter():
    node.tag = node.tag.split('}')[-1]
pins = {}
for artifact in metadata.findall('.//artifact'):
    pins.setdefault(artifact.get('name'), set()).update(x.get('value') for x in artifact.findall('sha256'))
names = ['kotlin-compiler-embeddable-2.4.20.jar', 'kotlin-stdlib-2.4.20.jar', 'kotlin-reflect-2.4.10.jar', 'kotlin-script-runtime-2.4.20.jar', 'annotations-23.0.0.jar', 'kotlinx-coroutines-core-jvm-1.11.0.jar', 'kotlinx-serialization-core-jvm-1.11.0.jar', 'kotlinx-serialization-json-jvm-1.11.0.jar', 'junit-4.13.2.jar', 'hamcrest-core-1.3.jar', 'mockk-jvm-1.14.11.jar', 'mockk-core-jvm-1.14.11.jar', 'mockk-dsl-jvm-1.14.11.jar', 'mockk-agent-jvm-1.14.11.jar', 'mockk-agent-api-jvm-1.14.11.jar', 'byte-buddy-1.18.2.jar', 'byte-buddy-agent-1.18.2.jar', 'objenesis-3.4.jar']
jars = [args.dependencies.resolve() / name for name in names]
plugin = args.dependencies.resolve() / 'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'
for jar in jars + [plugin]:
    digest = sha(jar.read_bytes())
    if digest not in pins.get(jar.name, set()):
        raise SystemExit('Unverified dependency: ' + jar.name)
    receipt['dependencies'][jar.name] = digest
cp = ':'.join(map(str, jars))
compiled = subprocess.run(['java', '-Xmx512m', '-cp', cp, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + str(plugin), '-classpath', cp, '-d', str(out / 'tests.jar'), *map(str, sorted(source.glob('*.kt')))], capture_output=True, text=True)
(out / 'compile.log').write_text(compiled.stdout + compiled.stderr)
receipt['compile_exit'] = compiled.returncode
print(compiled.stdout + compiled.stderr)
if compiled.returncode == 0:
    tested = subprocess.run(['java', '-javaagent:' + str(args.dependencies.resolve() / 'byte-buddy-agent-1.18.2.jar'), '-Xmx256m', '-cp', str(out / 'tests.jar') + ':' + cp, 'org.junit.runner.JUnitCore', *['dev.chungjungsoo.gptmobile.data.' + name for name in tests]], capture_output=True, text=True)
    (out / 'junit.log').write_text(tested.stdout + tested.stderr)
    receipt['test_exit'] = tested.returncode
    print(tested.stdout + tested.stderr)
for path, digest in receipt['whole_files'].items():
    if sha((root / path).read_bytes()) != digest:
        raise SystemExit('Source changed during execution: ' + path)
(out / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
raise SystemExit(compiled.returncode or receipt.get('test_exit', 1))

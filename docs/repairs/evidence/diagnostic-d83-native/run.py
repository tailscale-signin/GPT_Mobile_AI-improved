from pathlib import Path
import hashlib,json,subprocess,argparse
p=argparse.ArgumentParser(); p.add_argument('--repo',type=Path,required=True);p.add_argument('--out',type=Path,required=True);p.add_argument('--tools',type=Path,required=True);p.add_argument('--negative',choices=['origins','envelope','learning','rejection_snapshot']);a=p.parse_args()
src=a.out/'sources';src.mkdir(parents=True,exist_ok=True)
for f in src.glob('*.kt'):f.unlink()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes={};scope={}
def read(path):
 data=(a.repo/path).read_bytes();hashes[path]=hashlib.sha256(data).hexdigest();return data.decode()
def header(pkg):return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\nimport kotlinx.serialization.json.*\n'
def between(s,first,last):return s[s.index(first):s.index(last,s.index(first))]
def block(s,needle):
 start=s.index(needle);i=s.index('{',start)+1;depth=1
 while depth:
  if s.startswith('//',i):i=s.index('\n',i)
  elif s.startswith('/*',i):i=s.index('*/',i+2)+2
  elif s.startswith('"""',i):i=s.index('"""',i+3)+3
  elif s[i] in ('"',"'"):
   q=s[i];i+=1
   while s[i]!=q:i+=2 if s[i]=='\\' else 1
   i+=1
  else:depth+=(s[i]=='{')-(s[i]=='}');i+=1
 return s[start:i]+'\n'
def emit(name,data,detail):
 if a.negative=='origins' and name=='PromptBudgetReceipt.kt':
  data=data.replace('nativeInputOrigins, "application_continuation".takeIf { nativeInputOrigins.isNotEmpty() }', 'emptyList(), "application_continuation".takeIf { nativeInputOrigins.isNotEmpty() }')
 if a.negative=='envelope' and name=='LocalPromptToolBridge.kt':
  start=data.index('        var modelResult = result',data.index('fun projectResult('));end=data.index('\n    /** Catalog admission',start)
  data=data[:start]+'''        return ProjectedResult(result, ToolResultEnvelope.encode(tool, result))
    }
''' +data[end:]
 if a.negative=='rejection_snapshot' and name=='RequestRejectionReceipt.kt':data=data.replace(').frozen()',')')
 if a.negative=='learning' and name=='ProfileToolFailureKnowledge.kt':data=data.replace('return observations.any { it.key == key && it.schemas == schemas }','return false')
 (src/name).write_text(data);scope[name]=detail
def whole(path):emit(Path(path).name,read(path),'Whole production/test file '+path)
for f in ['agent/provider/LocalNativeRequestAdmission','context/PhysicalAttemptBoundary','agent/provider/LocalPromptSchemaPlanner','agent/provider/LocalPromptToolBridge','agent/tool/ProfileToolFailureKnowledge','agent/ToolContractFingerprint','agent/ToolResultEnvelope','agent/ToolResultProjection','context/ToolSchemaDocumentation','context/PromptBudgetReceipt','context/RequestAdmission','context/RequestCapacityException','context/RequestRejectionReceipt','context/PreparedTurnScope','context/CapacityAdmissionObservation','context/ProviderTokenCalibration']:
 whole(base+f+'.kt')
s=read(base+'context/RequestAuthorizationGuard.kt');emit('RequestAuthorizationGuard.kt',header('context')+'import kotlin.coroutines.AbstractCoroutineContextElement\nimport kotlin.coroutines.CoroutineContext\n'+between(s,'internal class RequestAuthorizationGuard(', 'internal fun AgentProviderSession.withRequestAuthorization('),'Exact live authority coroutine guard; unrelated provider wrapper excluded')
whole(test+'agent/provider/LocalNativeRequestAdmissionTest.kt')
whole(test+'context/RequestRejectionReceiptTest.kt')
s=read(base+'agent/AgentContracts.kt');emit('AgentDefinitions.kt',header('agent')+between(s,'data class AgentToolWorkflowLink(','enum class AgentRunStatus'),'Exact definition/result/content DTOs')
s=read(base+'agent/AgentContractValidation.kt');emit('AgentContractVersion.kt',header('agent')+between(s,'data class AgentContractVersion(','/** Shared by direct'),'Exact contract version DTO')
s=read(base+'agent/ToolExecutionBudget.kt');emit('Utf8.kt',header('agent')+block(s,'internal fun truncateUtf8('),'Exact UTF8 truncation function')
s=read(base+'research/ResearchEvidence.kt');emit('ResearchHash.kt',header('research')+'import java.security.MessageDigest\n'+next(l for l in s.splitlines() if l.startswith('fun researchHash('))+'\n','Exact digest implementation')
s=read(base+'agent/ToolFailureMetadata.kt');emit('ToolFailureMetadata.kt',header('agent')+'internal object ToolFailureMetadata {\n'+next(l for l in s.splitlines() if 'private val unavailableCode =' in l)+'\n'+block(s,'    fun normalize(')+between(s,'    fun retryable(', '    private fun text(')+block(s,'    private fun text(')+'\n private fun classify(t:Throwable):String = error("Unexercised error classification")\n}\n','Actual success normalization and retryability. Error classifier throws and is not exercised.')
ports={
'AgentPorts.kt':header('agent')+'''typealias ToolPayloadMetrics = Unit
class ToolRepeatAdmissionEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class ToolInventoryPaginationEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
class GitHubSearchValidationEvidence { companion object { val REPORT_FIELD_NAMES = emptySet<String>() } }
object ProgressiveToolCatalog { const val NAME = "discover_available_tools" }
object GitHubActionSchema { fun project(t:AgentToolDefinition, a:String):AgentToolDefinition? = error("Unexercised GitHub action path") }
''',
'PermissionPorts.kt':header('permissions')+'typealias PersonalDataProvenance = Unit\n',
'OperationPorts.kt':header('agent.tool')+'''object GitHubOperationTool {
 fun operationName(n:String):String? = error("Unexercised GitHub name path")
 fun taskTools(t:String):Set<String> = error("Unexercised GitHub intent path")
}
''',
'GitHubPorts.kt':header('github')+'''class GitHubLookupRoute(val operation:String,val action:String) { companion object { fun from(t:String):GitHubLookupRoute? = error("Unexercised GitHub classifier") } }
''',
'ContextPorts.kt':header('context')+'''import kotlinx.serialization.Serializable
@Serializable class ReasoningDecision
@Serializable class RequestDeadlineReceipt
@Serializable class ServingTokenMeasurement { fun forRequest(p:String,r:RuntimeFingerprint):RequestMeasurement = error("Unexercised tokenizer") }
data class ContextCostBreakdown(val total:Int)
''',
'NativeDispatchPorts.kt':header('context')+'''typealias CapturedProviderAuthority = Unit
class RequestDispatchContext(candidates:Set<JsonObject>):kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key:kotlin.coroutines.CoroutineContext.Key<RequestDispatchContext>
 val receipts=mutableListOf<RequestAdmissionReceipt>()
 val rejectedRequestReceipts=mutableListOf<RequestRejectionReceipt>()
 fun rejected(r:RequestRejectionReceipt, role:String) { rejectedRequestReceipts += r }
 fun serialized(p:String, r:RequestAdmissionReceipt) { receipts += r }
}
class PreparationReplayFence:kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key:kotlin.coroutines.CoroutineContext.Key<PreparationReplayFence>
 fun dispatched():Unit = error("Unexercised preparation owner")
}
''',
'CombinedDispatchPorts.kt':header('agent')+'''class CombinedWriterDispatchGuard:kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key:kotlin.coroutines.CoroutineContext.Key<CombinedWriterDispatchGuard>
 fun validateDispatch(r:dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt):Unit = error("Unexercised Combined owner")
}
''',
'ResearchDispatchPorts.kt':header('research')+'''class ResearchDispatchLifecycle:kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key:kotlin.coroutines.CoroutineContext.Key<ResearchDispatchLifecycle>
 fun validate():Unit = error("Unexercised Research owner")
 fun dispatch(id:String,r:dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt?):Unit = error("Unexercised Research dispatch")
}
''',
'AccountingPorts.kt':header('accounting')+'''class CombinedInvocationAccounting:kotlin.coroutines.AbstractCoroutineContextElement(Key) {
 companion object Key:kotlin.coroutines.CoroutineContext.Key<CombinedInvocationAccounting>
 fun reserve(id:String,r:dev.chungjungsoo.gptmobile.data.context.RequestAdmissionReceipt?):Unit = error("Unexercised accounting owner")
 fun notDispatched(id:String):Unit = error("Unexercised accounting rollback")
}
''',
'ProviderPorts.kt':header('agent.provider')+'''object ProviderRouteCapacity { data class PrimaryContextDecision(val tokens:Int) }
'''
}
for n,v in ports.items():emit(n,v,'Explicit opaque/unexercised boundary port')
s=read(test+'agent/provider/LocalPromptSchemaPlannerTest.kt');s=s[:s.index('    @Test fun typedLookup')]+block(s,'    @Test fun planningObservations')+ '}\n';emit('LocalPromptSchemaPlannerTest.kt',s,'Exact new whole non-GitHub behavioral tests; typed GitHub classifier test reserved for hosted gate')
s=read(test+'agent/provider/LocalPromptToolBridgeTest.kt');emit('LocalPromptToolBridgeTest.kt',s[:s.index('class LocalPromptToolBridgeTest')]+ 'class LocalPromptToolBridgeTest {\n'+block(s,'    @Test fun guidanceMetadata')+block(s,'    @Test fun optionalReceiptCompaction')+'}\n','Exact new envelope budget regression')
s=read(test+'context/PromptBudgetReceiptTest.kt');s=s.replace('import dev.chungjungsoo.gptmobile.data.network.resolveOutputAllowance\n','');emit('PromptBudgetReceiptTest.kt',s[:s.index('class PromptBudgetReceiptTest')]+ 'class PromptBudgetReceiptTest {\n'+next(l for l in s.splitlines() if 'private val runtime =' in l)+'\n'+ ''.join(block(s,n) for n in ['    @Test fun continuationOrigins','    @Test fun finalComponents','    @Test fun toolResultHeadroom','    @Test fun actual5632','    @Test fun bridgeSchemas'])+'}\n','Exact native attribution, future reserve, checked-admission regressions')
tools=a.tools;cp=':'.join(str(x) for x in tools.glob('*.jar') if x.name not in {'ktlint.jar','kotlin-build-tools-api-2.4.20.jar','kotlin-daemon-embeddable-2.4.20.jar'})
compile=['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(tools/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(a.out/'tests.jar')]+[str(f) for f in src.glob('*.kt')]
r=subprocess.run(compile,capture_output=True,text=True);(a.out/'compile.log').write_text(r.stdout+r.stderr)
cmd=['java','-ea','-Xmx256m','-cp',str(a.out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.agent.provider.LocalNativeRequestAdmissionTest','dev.chungjungsoo.gptmobile.data.agent.provider.LocalPromptSchemaPlannerTest','dev.chungjungsoo.gptmobile.data.agent.provider.LocalPromptToolBridgeTest','dev.chungjungsoo.gptmobile.data.context.PromptBudgetReceiptTest','dev.chungjungsoo.gptmobile.data.context.RequestRejectionReceiptTest']
t=subprocess.run(cmd,capture_output=True,text=True) if r.returncode==0 else None
out=(t.stdout+t.stderr) if t else r.stdout+r.stderr
(a.out/'junit.log').write_text(out)
(a.out/'receipt.json').write_text(json.dumps({'scope':scope,'source_sha256':hashes,'compile_command':compile,'test_command':cmd,'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'negative':a.negative,'harness_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'source_revision':subprocess.check_output(['git','-C',str(a.repo),'rev-parse','HEAD'],text=True).strip(),'artifacts':[{'artifact':Path(value).name,'sha256':hashlib.sha256(Path(value).read_bytes()).hexdigest()} for value in cp.split(':')],'limitations':'Diagnostic sink is a passive in-memory port; durable journal is tested only by hosted Android tests. No whole Android adapter execution, GitHub intent/schema projection or physical runtime qualification; hosted actual adapter tests required.'},indent=2)+'\n')
print(out);raise SystemExit(r.returncode or (t.returncode if t else 1))

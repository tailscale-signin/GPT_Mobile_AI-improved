from pathlib import Path
import hashlib,json,subprocess
import argparse,tempfile
p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--deps',type=Path,required=True);p.add_argument('--out',type=Path);a=p.parse_args()
repo=a.repo.resolve();deps=a.deps.resolve();root=a.out.resolve() if a.out else Path(tempfile.mkdtemp(prefix='continuation-provider-exclusions-'));root.mkdir(parents=True,exist_ok=True)
src=root/'sources';src.mkdir(exist_ok=True)
for p in src.glob('*.kt'):p.unlink()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes={};whole=[];slices=[];ports={}
def read(path):
 b=(repo/path).read_bytes();hashes[path]=hashlib.sha256(b).hexdigest();return b.decode()
def header(pkg):return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\nimport kotlinx.serialization.json.*\n'
def between(s,a,b):return s[s.index(a):s.index(b,s.index(a))]
def part(path,name,fn):
 s=fn(read(path));(src/name).write_text(s);slices.append({'source':path,'compiled':name,'sha256':hashlib.sha256(s.encode()).hexdigest()})
def add(path):
 (src/Path(path).name).write_text(read(path));whole.append(path)
for path in ['agent/TaskObjectiveLineage.kt','agent/PolicyShadowObservation.kt','agent/provider/RequestConstraints.kt','agent/provider/ProviderSessionDispatcher.kt','agent/provider/RemoteInferenceAdmissionSession.kt','github/GitHubRequestMaterial.kt','localruntime/InferenceAdmission.kt','context/ResolvedRequestLimits.kt','context/ConversationTurn.kt','model/ClientType.kt','model/ChatAttachment.kt']:
 add(base+path)
part(base+'agent/AgentContracts.kt','AgentContracts.kt',lambda s:header('agent')+'import kotlinx.coroutines.flow.Flow\n'+between(s,'data class AgentToolWorkflowLink(', 'enum class AgentRunStatus')+between(s,'interface AgentTool {','enum class AgentToolExecutionOwner')+between(s,'data class AgentToolExchange(', 'sealed interface AgentRunEvent'))
part(base+'agent/AgentContractValidation.kt','AgentContractVersion.kt',lambda s:header('agent')+between(s,'data class AgentContractVersion(', '/** Shared by direct'))
part(base+'agent/AdaptiveProgressPolicy.kt','ProgressDeadlineSettings.kt',lambda s:header('agent')+between(s,'data class ProgressDeadlineSettings(', '\n@Serializable\nenum class ObservedProgressStage'))
part(base+'research/ResearchEvidence.kt','Hash.kt',lambda s:header('research')+'import java.security.MessageDigest\n'+next(l for l in s.splitlines() if l.startswith('fun researchHash('))+'\n')
part(base+'github/GitHubIntelligenceLevel.kt','IntelligenceLevel.kt',lambda s:header('github')+between(s,'enum class GitHubIntelligenceLevel(', '\ninternal enum class GitHubTaskComplexity'))
for path,name,pattern,pkg in [('github/GitHubStageBudget.kt','StageBudget.kt','const val ','github'),('github/GitHubReviewCompatibility.kt','ReviewCompatibility.kt','const val ','github')]:
 owner='GitHubStageBudget' if 'Stage' in name else 'GitHubReviewCompatibility'
 part(base+path,name,lambda s,owner=owner:header('github')+'internal object '+owner+' {\n'+'\n'.join(l for l in s.splitlines() if pattern in l)+'\n}\n')
part(base+'context/ReasoningPolicy.kt','ReasoningMode.kt',lambda s:header('context')+next(l for l in s.splitlines() if l.startswith('enum class ReasoningMode'))+'\n')
part(base+'localruntime/LocalStructuredOutput.kt','StructuredOutputMode.kt',lambda s:header('localruntime')+next(l for l in s.splitlines() if l.startswith('enum class LocalStructuredOutputMode'))+'\n')
ports['Opaque.kt']=header('agent')+'''typealias ToolPayloadMetrics = Unit
typealias ToolRepeatAdmissionEvidence = Unit
typealias ToolInventoryPaginationEvidence = Unit
class GitHubSearchValidationEvidence { class Owner }
sealed interface ProviderEvent {
 data class ToolCall(val callId:String,val name:String,val arguments:JsonObject):ProviderEvent
 data class Failed(val message:String):ProviderEvent
 data object Completed:ProviderEvent
}
data class CombinedExecutionContext(val plan:CombinedPlan?=null,val role:String="")
class CombinedPlan { fun outputTokens(role:String):Int?=null }
'''
ports['OpaquePermissions.kt']=header('permissions')+'typealias PersonalDataProvenance = Unit\n'
ports['OpaqueContext.kt']=header('context')+'typealias PlannedContextCapacity = Unit\n'
ports['OpaqueRuntime.kt']=header('localruntime')+'typealias LocalEngineSpec = Unit\n'
ports['OpaqueSampling.kt']=header('github')+'typealias GitHubSamplingSettings = Unit\n'
ports['OpaqueGateway.kt']=header('network.gateway')+'typealias GatewayContinuationBinding = Unit\n'
ports['Immutable.kt']='package androidx.compose.runtime\nannotation class Immutable\n'
ports['Entities.kt']=header('database.entity')+'''import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ClientType
data class MessageV2(val id:Int=0,val chatId:Int=0,val content:String,val platformType:String?,val attachments:List<ChatAttachment> = emptyList())
data class PlatformV2(val name:String,val uid:String="",val compatibleType:ClientType=ClientType.OPENAI,val model:String="",val apiUrl:String="",val token:String?=null)
'''
classes=['agent.provider.ProviderSessionDispatcherTest','agent.TaskObjectiveLineageTest']
for name in classes:add(test+name.replace('.','/')+'.kt')
for name,value in ports.items():(src/name).write_text(value)
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if 'ktlint' not in p.name)+':/workspace/scratch/a9904276a0fc/verification-tools/kotlinx-coroutines-test-jvm-1.11.0.jar'
compile=['java','-Xmx700m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(root/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
r=subprocess.run(compile,text=True,capture_output=True);(root/'compile.log').write_text(r.stdout+r.stderr)
testcmd=['java','-ea','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+['dev.chungjungsoo.gptmobile.data.'+n for n in classes]
t=subprocess.run(testcmd,text=True,capture_output=True) if r.returncode==0 else None
out=(t.stdout+t.stderr) if t else r.stdout+r.stderr
(root/'junit.log').write_text(out)
(root/'receipt.json').write_text(json.dumps({'scope':'Whole ProviderSessionDispatcher, RequestConstraints, RemoteInferenceAdmissionSession, InferenceAdmission, TaskObjectiveLineage and PolicyShadowObservation production sources with unchanged native dispatcher tests and objective tests. Exact agent DTO/interface/enum/hash slices. Platform/Message Android entities and unused Combined/provider event DTOs are environment ports; no actual provider, Android native engine, full AgentRunner or ChatRepository execution is claimed.', 'source_sha256':hashes,'whole_sources':whole,'slices':slices,'ports':{n:hashlib.sha256(v.encode()).hexdigest() for n,v in ports.items()},'compile_command':compile,'test_command':testcmd,'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'junit':out},indent=2)+'\n')
print(out);raise SystemExit(r.returncode or (t.returncode if t else 1))

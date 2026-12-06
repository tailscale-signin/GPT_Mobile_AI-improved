from pathlib import Path
import hashlib,json,subprocess
import argparse,tempfile
p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--deps',type=Path,required=True);p.add_argument('--out',type=Path);a=p.parse_args()
repo=a.repo.resolve();deps=a.deps.resolve();root=a.out.resolve() if a.out else Path(tempfile.mkdtemp(prefix='continuation-objective-'));root.mkdir(parents=True,exist_ok=True)
src=root/'sources';src.mkdir(exist_ok=True)
for p in src.glob('*.kt'): p.unlink()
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
for name in ['TaskObjectiveLineage','PolicyShadowObservation','ResponseDetail','CombinedAnswerPolicy','CombinedTaskContract','CombinedRequestScope','RoutineTaskPolicy','CurrentRequestContract']:add(base+'agent/'+name+'.kt')
for name in ['ConversationTurn','ConversationContextCoverage']:add(base+'context/'+name+'.kt')
add(base+'github/GitHubRequestMaterial.kt');add(base+'github/GitHubFailurePresentation.kt');add(base+'research/ResearchIntent.kt');add(base+'model/ChatAttachment.kt')
part(base+'agent/AgentContracts.kt','AgentContracts.kt',lambda s:header('agent')+between(s,'data class AgentToolWorkflowLink(', 'enum class AgentRunStatus'))
part(base+'agent/AgentContractValidation.kt','AgentContractVersion.kt',lambda s:header('agent')+between(s,'data class AgentContractVersion(', '/** Shared by direct'))
part(base+'agent/CombinedContentCoverage.kt','CoverageText.kt',lambda s:header('agent')+'import java.text.BreakIterator\nimport java.text.Normalizer\nimport java.util.Locale\ninternal object CombinedContentCoverage {\n'+between(s,'        private val word =','\n    }\n}')+'\n}\n')
part(base+'agent/CombinedFallbackAppendix.kt','Marker.kt',lambda s:header('agent')+next(l for l in s.splitlines() if l.startswith('internal const val COMBINED_RECOVERY_MARKER'))+'\n')
part(base+'research/ResearchEvidence.kt','Hash.kt',lambda s:header('research')+'import java.security.MessageDigest\n'+next(l for l in s.splitlines() if l.startswith('fun researchHash('))+'\n')
ports['Opaque.kt']=header('agent')+'\n'.join('typealias '+n+' = Unit' for n in ['ToolPayloadMetrics','ToolRepeatAdmissionEvidence','ToolInventoryPaginationEvidence','GitHubSearchValidationEvidence'])+'\n'
ports['OpaquePermissions.kt']=header('permissions')+'typealias PersonalDataProvenance = Unit\n'
ports['Immutable.kt']='package androidx.compose.runtime\nannotation class Immutable\n'
ports['Message.kt']=header('database.entity')+'import dev.chungjungsoo.gptmobile.data.model.ChatAttachment\ndata class MessageV2(val id:Int=0,val chatId:Int=0,val content:String,val platformType:String?,val attachments:List<ChatAttachment> = emptyList())\n'
classes=['agent.TaskObjectiveLineageTest','agent.ResponseDetailTest','agent.PolicyShadowObservationTest','context.ConversationContextCoverageTest','github.GitHubFailurePresentationTest']
for name in classes:add(test+name.replace('.','/')+'.kt')
for name,value in ports.items():(src/name).write_text(value)
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if 'ktlint' not in p.name)
compile=['java','-Xmx700m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(root/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
r=subprocess.run(compile,text=True,capture_output=True);(root/'compile.log').write_text(r.stdout+r.stderr)
testcmd=['java','-ea','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+['dev.chungjungsoo.gptmobile.data.'+n for n in classes]
t=subprocess.run(testcmd,text=True,capture_output=True) if r.returncode==0 else None
out=(t.stdout+t.stderr) if t else r.stdout+r.stderr
(root/'junit.log').write_text(out)
(root/'receipt.json').write_text(json.dumps({'scope':'Whole objective, response detail, answer/request policy and conversation coverage sources. Exact DTO/hash/prose lexer slices. MessageV2 Room entity and Compose Immutable are environment ports. Does not execute AgentRunner/ModelDelegationTool/InvocationLedger Android production wiring, persistence or live provider qualification.', 'source_sha256':hashes,'whole_sources':whole,'slices':slices,'ports':{n:hashlib.sha256(v.encode()).hexdigest() for n,v in ports.items()},'compile_command':compile,'test_command':testcmd,'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'junit':out},indent=2)+'\n')
print(out);raise SystemExit(r.returncode or (t.returncode if t else 1))

from pathlib import Path
import argparse, hashlib, json, subprocess

p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--tools',type=Path,required=True);p.add_argument('--mockk-deps',type=Path,required=True);p.add_argument('--out',type=Path,required=True);p.add_argument('--negative',choices=['no-release-wake','retry-on-deferral']);a=p.parse_args()
repo=a.repo;root=Path(__file__).parent;out=a.out;out.mkdir(parents=True,exist_ok=True)
src=out/'sources';src.mkdir(exist_ok=True)
tools=a.tools;base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/';test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
whole={};slices=[];ports={}
def read(path):return (repo/path).read_text()
def add(path):
 value=read(path);original=value
 if a.negative=='no-release-wake' and path.endswith('/VoicePlaybackWork.kt'):value=value.replace('dev.chungjungsoo.gptmobile.data.diagnostics.BackgroundPreparationSignal.changed()','Unit')
 if a.negative=='retry-on-deferral' and path.endswith('/PhoneRepositoryWarmupQueue.kt'):value=value.replace('deferredReason()?.let { return it }','deferredReason()?.let { return Next.RETRY }')
 (src/Path(path).name).write_text(value);whole[path]={'source_sha256':hashlib.sha256(original.encode()).hexdigest(),'compiled_sha256':hashlib.sha256(value.encode()).hexdigest()}
def part(path,name,value,scope):
 (src/name).write_text(value);slices.append({'source':path,'source_sha256':hashlib.sha256(read(path).encode()).hexdigest(),'compiled_sha256':hashlib.sha256(value.encode()).hexdigest(),'scope':scope})
def header(pkg):return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\n'
for pkg,names in [('github',['PhoneRepositoryWarmupQueue','PhoneRepositoryWarmupActivity','PhoneRepositoryWarmupBudget','GitHubRepositoryStateStore','RepositorySourcePriority','GitHubSearchContext','GitHubRepositoryInput']),('diagnostics',['BackgroundPreparationSignal','JavaHeapWorkGate','DiagnosticExportGate','DiagnosticExportMemory','IntelligencePreparationMemory','IntelligenceMemoryPressure']),('voice',['VoiceMicrophoneLease','VoiceNativeEngineGate','VoicePlaybackWork']),('localruntime',['InferenceAdmission'])]:
 for n in names:add(base+pkg+'/'+n+'.kt')
tests={'github':['PhoneRepositoryWarmupQueueTest','PhoneRepositoryWarmupActivityTest','PhoneRepositoryExportAdmissionTest'],'diagnostics':['JavaHeapWorkGateTest']}
for pkg,names in tests.items():
 for n in names:add(test+pkg+'/'+n+'.kt')
s=read(base+'github/GitHubConversationContext.kt');part(base+'github/GitHubConversationContext.kt','GitHubConversationContext.kt',s[:s.index('    internal fun requestsCurrentMap(')]+s[s.index('    val repository:'):],'Exact frozen context validation/accessors; unrelated prompt rendering excluded')
s=read(base+'github/GitHubWorkspaceClient.kt');start=s.index('data class GitHubRepositoryContext(');end=s.index('\n}',start)+2
part(base+'github/GitHubWorkspaceClient.kt','GitHubRepositoryContext.kt',header('github')+s[start:end]+'\n','Exact repository context DTO and validation')
s=read(base+'security/SecretVault.kt');part(base+'security/SecretVault.kt','SecretVault.kt',header('security')+s[s.index('interface SecretVault {'):s.index('class SecretVaultException')],'Complete SecretVault interface, platform keystore implementation not exercised')
s=read(base+'github/PhoneRepositorySourceIndex.kt');part(base+'github/PhoneRepositorySourceIndex.kt','PhoneRepositorySourceIndex.kt',header('github')+'import java.util.Locale\ninternal object PhoneRepositorySourceIndex {\n'+'\n'.join(l for l in s.splitlines() if any(n in l for n in ['const val VERSION =','private val languages =','fun supports(path:']))+'\n}\n','Exact supports classifier and source version, parser unused')
for name,needle in [('GitHubLiteralCandidateIndex','const val VERSION ='),('PhoneRepositoryGraph','const val PARSER_VERSION =')]:
 s=read(base+'github/'+name+'.kt');part(base+'github/'+name+'.kt',name+'.kt',header('github')+'internal object '+name+' {\n'+next(l for l in s.splitlines() if needle in l)+'\n}\n','Exact plan version constant only')
ports['Context.kt']='package android.content\nopen class Context { open val noBackupFilesDir: java.io.File get() = error("Host context must be supplied by the test") }\n'
ports['Inject.kt']='package javax.inject\nannotation class Inject\nannotation class Singleton\n'
ports['Hilt.kt']='package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n'
ports['Guard.kt']=header('context')+'''class CapturedProviderAuthority
class RequestAuthorizationGuard(val authority:CapturedProviderAuthority):kotlin.coroutines.AbstractCoroutineContextElement(Key) { companion object Key:kotlin.coroutines.CoroutineContext.Key<RequestAuthorizationGuard> }
'''
ports['Excerpt.kt']=header('github')+'internal object GitHubRepositorySession { fun utf8Prefix(text:String,limit:Int):String=error("Unexercised source excerpt") }\n'
for n,v in ports.items():(src/n).write_text(v)
deps=a.mockk_deps
jars=[j for j in tools.glob('*.jar') if not any(x in j.name for x in ('ktlint','build-tools-api','daemon'))]+list(deps.glob('*.jar'))
cp=':'.join(map(str,jars));cmd=['java','-Xmx700m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(tools/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt')))
r=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(r.stdout+r.stderr)
run=['java','-Xmx256m','-javaagent:'+str(deps/'byte-buddy-agent-1.18.2.jar'),'-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+['dev.chungjungsoo.gptmobile.data.'+pkg+'.'+n for pkg,names in tests.items() for n in names]
t=subprocess.run(run,capture_output=True,text=True,timeout=180) if not r.returncode else None
output=t.stdout+t.stderr if t else r.stdout+r.stderr;(out/'junit.log').write_text(output);print(output)
(out/'receipt.json').write_text(json.dumps({'scope':'Whole production warmup queue, admission, heap/export gates, release signals, voice ownership, inference scheduler, state store (including encrypted disk persistence test), priority plus committed complete JUnit suites. Exact DTO/classifier slices; Android Context and Hilt are ports. Unused text excerpt throws. Actual WorkManager dispatch, native inference and handset memory timing are not qualified.','negative':a.negative,'whole':whole,'slices':slices,'ports':{n:hashlib.sha256(v.encode()).hexdigest() for n,v in ports.items()},'harness_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'compiled_jar_sha256':hashlib.sha256((out/'tests.jar').read_bytes()).hexdigest() if r.returncode==0 else None,'jars':[{'artifact':str(j),'sha256':hashlib.sha256(j.read_bytes()).hexdigest()} for j in jars],'compile':cmd,'test':run,'compile_exit':r.returncode,'test_exit':t.returncode if t else None},indent=2)+'\n')
raise SystemExit(r.returncode or (t.returncode if t else 1))

from pathlib import Path
import hashlib, json, re, subprocess, sys

repo = Path('/workspace/scratch/5372616b90f6/implementation')
root = Path(__file__).parent
head_before = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
src = root / 'sources'
src.mkdir(exist_ok=True)
for file in src.glob('*.kt'): file.unlink()
deps = Path('/workspace/scratch/a172372ea80c/validation/deps')
java = '/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports = {}, [], [], {}
def read(path):
    value = (repo/path).read_bytes()
    hashes[path] = hashlib.sha256(value).hexdigest()
    return value.decode()
exec((repo/'docs/repairs/evidence/github-selected-context-fixtures-2026-11-28/helpers.py').read_text())
original_part=part
def part(path,name,transform,scope):
    slices[:]=[row for row in slices if row['compiled_file'] != name]
    if path in whole: whole.remove(path)
    return original_part(path,name,transform,scope)


names = '''GitHubRepositorySession GitHubRepositoryStateStore GitHubBlobContent GitHubCodeContext GitHubCompactTaskContext GitHubComparisonPage GitHubEvidenceRevisionGuard GitHubLiteralCandidateIndex GitHubLocalIndex GitHubPatchStager GitHubPatchValidation GitHubPinnedPathResolver GitHubReadWorkBudget GitHubRepositoryIndex GitHubRepositoryInput GitHubSearchArguments GitHubSearchContext GitHubSearchCursorDiagnostics GitHubSearchFileFailures GitHubSearchOptions GitHubSourceReadCoverage GitHubSourceReadRecovery GitHubTaskContextBundle GitHubTaskContextRanking GitHubTaskContextReadProgress GitHubWorkflowSelector PhoneMapTopology PhoneRepositoryGraph PhoneRepositorySourceIndex PhoneRepositoryTreeDiscovery PhoneRepositoryWarmupBudget PhoneRepositoryWarmupQueue RepositorySourcePriority GitHubSearchFrontier'''.split()
for name in names: add(base+'github/'+name+'.kt')

part(base+'github/GitHubConversationContext.kt', 'GitHubConversationContext.kt',
     lambda s: header('github')+'import kotlinx.serialization.Serializable\n'+between(s, '@Serializable\ndata class GitHubConversationContext(', '    internal fun requestsCurrentMap(')+
     between(s, '    val repository:', '\n}')+'\n}\n',
     'Exact serializable frozen context DTO, init validation, repository and sameWorkspace. Unrelated prompt rendering omitted.')
part(base+'github/GitHubWorkspaceClient.kt','GitHubWorkspaceClient.kt',
     lambda s:header('github')+'import java.net.URLEncoder\nimport java.nio.charset.StandardCharsets\n'+block(s,'data class GitHubRepositoryContext(')+'\ninternal object GitHubWorkspaceClient {\n'+line(s,'fun segment(')+'\n'+block(s,'fun filePath(')+'\n}\n',
     'Exact repository context DTO and static path/URL validators. HTTP is the actual session suspend request port supplied by tests.')
part(base+'github/GitHubOperationFamily.kt','GitHubOperationFamily.kt',lambda s:header('github')+between(s,'internal fun String.githubOperationFamily','internal fun String.isGatewayRepositoryTool'),'Exact native family helper.')
part(base+'github/GitHubDispatchAccounting.kt','GitHubDispatchAccounting.kt',
     lambda s:header('github')+'import kotlin.coroutines.*\nimport kotlinx.coroutines.currentCoroutineContext\ninternal class GitHubDispatchAccounting(val forceLiveReads:Boolean=false, record:(String)->Unit={}):AbstractCoroutineContextElement(Key) { companion object Key:CoroutineContext.Key<GitHubDispatchAccounting> { suspend fun cached(observedAt:Long?,immutable:Boolean=false) {} } }\n',
     'Force-live context and cache observation API only. No transport accounting behavior asserted by this source-session harness.')
part(base+'github/PhoneTaskContextFailure.kt','PhoneTaskContextFailure.kt',
     lambda s:header('github')+block(s,'internal enum class PhoneTaskContextPhase')+'\ninternal suspend fun <T> taskContextPhase(phase:PhoneTaskContextPhase,work:suspend()->T):T=work()\n',
     'Closed phase vocabulary retained; unrelated error-classification wrapper is a transparent host port.')
part(base+'github/GitHubExecutionJournal.kt','GitHubExecutionJournal.kt',
     lambda s:header('github')+'internal class GitHubExecutionJournal(store:GitHubRepositoryStateStore,scope:String) {\n'+
     'suspend fun run(action:String,arguments:JsonObject,reconcile:(suspend()->JsonElement?)?=null,singleHttpRequest:Boolean=false,block:suspend()->JsonElement):JsonElement=error("Unexercised mutation journal")\n'+
     'suspend fun context():JsonObject=error("Unexercised mutation journal context")\nsuspend fun acceptRemoteProof(action:String,arguments:JsonObject,receipt:JsonObject):Unit=error("Unexercised mutation proof")\ncompanion object {\n'+
     between(s,'        internal fun canonical(', '\n    }\n}')+'\n}\n}\n',
     'Exact canonical JSON helper; all mutation behavior is an explicit throwing port, never executed in read-only regressions.')
port('AndroidContext.kt','package android.content\nopen class Context { open val noBackupFilesDir:java.io.File get()=error("No Android storage in host constructor") }\n','Android-only constructor port. Tests use actual StateStore(File) encryption/storage path.')
port('ApplicationContext.kt','package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n','DI annotation only.')
part(base+'security/SecretVault.kt','SecretVault.kt',lambda s:header('security')+block(s,'interface SecretVault')+'\n','Exact SecretVault interface. Tests supply copied AES key bytes to real StateStore cryptography; Android keystore excluded.')
port('UnusedAgentSchema.kt',header('agent')+'internal object ToolArgumentValidator { fun errors(args:JsonObject,schema:JsonObject):List<String> = error("Unexercised current-range evidence recovery schema") }\n','Evidence guard schema validation is outside tested branches and throws if entered.')
port('UnusedOperationSchema.kt',header('agent.tool')+'internal object GitHubOperationArguments { fun errors(name:String,args:JsonObject):List<String> = error("Unexercised schema") }\ninternal object GitHubOperationTool { data class Definition(val inputSchema:JsonObject); fun definition(name:String):Definition=error("Unexercised schema") }\n','No tested branch validates new current ranges from historical evidence.')
port('ReadBoundaryTypes.kt',header('github')+'''
internal class GitHubReadValidation(val code:String,val details:JsonObject):IllegalArgumentException(code)
internal class GatewayGraphResultException(val code:String,message:String,val repairAction:String):IllegalStateException(message)
internal object GitHubWorkflowDefinitionCapture { suspend fun capture(readSource:suspend()->String):JsonObject=error("Unexercised workflow metadata") }
''','Unavailable whole transport error/metadata wrappers represented by explicit DTOs or throwing ports. Native search and graph logic remains whole-source.')

tests=['GitHubLiteralCandidateIndexTest','GitHubSearchTraversalTest','GitHubReadRecoveryTest','GitHubSearchFrontierTest','PhoneRepositoryWarmupQueueTest','PhoneRepositoryGraphSessionTest','GitHubSourceStorageTest']
for name in tests: add(testbase+'github/'+name+'.kt')
extra=root/'extension.py'
if extra.exists(): exec(extra.read_text(),globals())
cp=[deps/(name+'.jar') for name in ['kotlin-stdlib-2.4.20','annotations-13.0','javax.inject-1','kotlinx-serialization-json-jvm-1.11.0','kotlinx-serialization-core-jvm-1.11.0','kotlinx-coroutines-core-jvm-1.11.0','kotlinx-coroutines-test-jvm-1.11.0','junit-4.13.2','hamcrest-core-1.3','mockk-jvm-1.14.11','mockk-dsl-jvm-1.14.11','mockk-core-jvm-1.14.11','mockk-agent-api-jvm-1.14.11','mockk-agent-jvm-1.14.11','byte-buddy-1.17.7','byte-buddy-agent-1.17.7','objenesis-3.3','kotlin-reflect-1.6.10']]
compiler=[deps/(name+'.jar') for name in ['kotlin-compiler-embeddable-2.4.20','kotlin-stdlib-2.4.20','kotlin-script-runtime-2.4.20','kotlin-reflect-1.6.10','kotlinx-coroutines-core-jvm-1.11.0','annotations-13.0']]
cp += globals().get('extra_cp', [])
cmd=[java,'-Xmx750m','-cp',':'.join(map(str,compiler)),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',':'.join(map(str,cp)),'-d',str(root/'tests.jar'),*map(str,src.glob('*.kt'))]
result=subprocess.run(cmd,capture_output=True,text=True)
(root/'compile.log').write_text(result.stdout+result.stderr)
print('compile',result.returncode,flush=True)
receipt={'head_before':head_before,'repository':str(repo),'base_sha':subprocess.check_output(['git','rev-parse','HEAD'],cwd=repo,text=True).strip(),'source_sha256':hashes,'whole_sources_and_tests':whole,'declaration_slices':slices,'opaque_unused_ports':ports,'compile_exit':result.returncode,'scope':'Whole native repository session, graph, immutable source persistence, literal candidate filters, search migration and durable warmup queue. Explicit framework/mutation ports listed. No Android packaging, WorkManager OS execution or live GitHub requests.'}
if result.returncode: print(result.stdout+result.stderr,flush=True)
else:
    result=subprocess.run([java,'-javaagent:'+str(deps/'byte-buddy-agent-1.17.7.jar'),'-Xmx450m','-ea','-cp',':'.join(map(str,[root/'tests.jar']+cp)),'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.github.'+name for name in tests]],capture_output=True,text=True)
    (root/'junit.log').write_text(result.stdout+result.stderr)
    receipt.update(junit_exit=result.returncode,tests=tests)
    print(result.stdout+result.stderr,flush=True)
receipt['compiled_source_sha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(src.glob('*.kt'))}
receipt['head_after'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
receipt['source_changed_after_snapshot']=[p for p,h in hashes.items() if hashlib.sha256((repo/p).read_bytes()).hexdigest()!=h]
(root/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
sys.exit(result.returncode)

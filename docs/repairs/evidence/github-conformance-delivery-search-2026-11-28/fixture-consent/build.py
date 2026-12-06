from pathlib import Path
import re, hashlib, json, subprocess, argparse

parser = argparse.ArgumentParser()
parser.add_argument('--repo', default='/workspace/scratch/5372616b90f6/transport-work')
parser.add_argument('--out', default='.')
options = parser.parse_args()
repo = Path(options.repo)
work = Path(__file__).parent / options.out
src = work / 'sources'
src.mkdir(parents=True, exist_ok=True)
for file in src.glob('*.kt'): file.unlink()
base = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
testbase = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes, whole, slices, ports = {}, [], [], {}
def read(path):
    value = (repo / path).read_text()
    hashes[path] = hashlib.sha256(value.encode()).hexdigest()
    return value
exec(Path('/workspace/scratch/5372616b90f6/validation/conformance/helpers.py').read_text())

for name in ['GitHubFixturePatchConsent', 'GitHubFixtureApproval', 'GitHubApprovalBinding', 'GitHubOwnedFixtures',
             'GitHubCommitReconciliation', 'GitHubRepositoryStateStore', 'GitHubPendingApproval',
             'GitHubIntegrationTestMode', 'GitHubChecklistScope', 'GitHubRequestMaterial', 'GitHubRepositoryInput']:
    add(base + 'github/' + name + '.kt')
for name in ['GitHubFixturePatchConsentTest', 'GitHubOwnedFixturesTest', 'GitHubApprovalBindingTest']:
    add(testbase + 'github/' + name + '.kt')
for path in ['github/GitHubDecisionNotificationAction', 'agent/CurrentRequestContract', 'github/GatewayIntegrationIntent', 'research/ResearchIntent']:
    add(base + path + '.kt')
part(base+'github/GitHubReviewComparison.kt','GitHubReviewComparison.kt',lambda s:header('github')+'internal object GitHubReviewComparison {\n'+line(s,'private val literalRef =')+'\n'+line(s,'fun acceptsBaselineInput(')+'\n}\n','Exact custom baseline input validator.')
part(base+'research/ResearchEvidence.kt','ResearchHash.kt',lambda s:header('research')+'import java.security.MessageDigest\n'+line(s,'fun researchHash(')+'\n','Exact research request hash.')

add(base+'github/GitHubChatDecisions.kt')
add(base+'github/GitHubAuthorizationIdentity.kt')
part(base+'github/GitHubConversationContext.kt', 'GitHubConversationContext.kt',
     lambda s: s[:s.index('    internal fun requestsCurrentMap(')] + line(s, 'fun sameWorkspace(') + '\n}\n',
     'Exact context DTO, constructor normalization and workspace identity; unrelated prompt rendering omitted.')
part(base+'github/GitHubIntegrationPreflight.kt', 'GitHubIntegrationPreflight.kt',
     lambda s: header('github')+'import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent\ninternal object GitHubIntegrationPreflight {\n'+
        block(s, 'fun fixtureApprovalPlan(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n',
     'Complete production lifecycle approval plan generator; checklist scheduler excluded.')
part(base+'github/GitHubCollaborationFixture.kt', 'GitHubCollaborationFixture.kt',
     lambda s: header('github')+'internal object GitHubCollaborationFixture {\n'+
        '\n'.join(line(s, n) for n in ['val kinds =', 'private fun family(', 'fun title(', 'fun body('])+ '\n'+block(s,'fun plan(')+'\n}\n',
     'Complete actual selected resource plan renderer and constants; no resource lifecycle executor exercised.')
if (repo / (base+'github/GitHubCiFixture.kt')).exists():
    part(base+'github/GitHubCiFixture.kt','GitHubCiFixture.kt',lambda s:header('github')+'internal object GitHubCiFixture {\n'+
         '\n'.join(line(s,n) for n in ['const val RESOURCE', 'const val PATH', 'const val DEFINITION_SHA256', 'const val DEFINITION_BLOB_SHA', 'val conclusions =', 'private fun JsonObject.text(', 'private fun JsonObject.id('])+'\n'+
         '\n'.join(block(s,n) for n in ['fun inputs(', 'fun plan(', 'fun dispatch(', 'fun cancellation(', 'fun acceptedRun(', 'fun disclosure('])+'\n'+
         between(s,'    fun runMatches(', '    fun acceptedRun(')+'\n}\n',
         'Exact complete CI plan identity validator, operation arguments/disclosure and run acknowledgment/terminal matching used by the whole integrated owned-fixture ledger. The unrelated CI scheduler is excluded.')
part(base+'github/GitHubEvidenceBook.kt', 'GitHubEvidenceBook.kt',
     lambda s: header('github')+'import java.security.MessageDigest\ninternal object GitHubEvidenceBook {\n'+line(s,'fun digest(value: String)')+'\n}\n', 'Exact digest.')
part(base+'github/GitHubTaskContinuity.kt', 'GitHubTaskContinuity.kt',
     lambda s: header('github')+'internal object GitHubTaskContinuity {\n'+between(s,'    private fun normalized(', '    private fun headerRepository(')+between(s,'    fun control(', '    private val fixControls')+'\n}\n', 'Exact request normalization and control-message predicate.')
part(base+'github/GitHubTestChecklist.kt', 'GitHubTestChecklist.kt',
     lambda s: header('github')+'internal object GitHubTestChecklist {\n'+block(s,'fun integration(')+'\n}\n', 'Exact integration request classifier.')
part(base+'github/GitHubTaskCoverage.kt', 'GitHubTaskCoverage.kt',
     lambda s: header('github')+'internal object GitHubTaskCoverage {\n'+between(s,'    private val testing','    /** A diagnostic turn')+'\n}\n', 'Exact integration intent vocabulary and matcher.')
add(base+'github/GitHubNativeApprovalRecovery.kt')
part(base+'agent/tool/GitHubEngineeringAuthorization.kt', 'EngineeringFilePatch.kt',
     lambda s: header('agent.tool')+line(s,'internal data class EngineeringFilePatch(')+'\n', 'Exact native frozen file patch DTO.')
part(base+'github/GitHubWorkspaceClient.kt', 'GitHubWorkspaceClient.kt',
     lambda s: header('github')+'import java.net.URLEncoder\nimport java.nio.charset.StandardCharsets\n'+block(s,'data class GitHubRepositoryContext(')+'\ninternal object GitHubWorkspaceClient {\n'+
        line(s,'fun segment(')+'\n'+block(s,'fun filePath(')+'\n}\n', 'Exact path validation, encoding and repository DTO. Native HTTP client excluded.')
part(base+'github/GitHubRequestCircuit.kt','GitHubRequestCircuit.kt',lambda s:header('github')+'internal class GitHubRequestCircuit {\n'+line(s,'class Open(')+'\n}\n','Exact circuit rejection DTO.')
part(base+'github/GitHubRequestScheduler.kt','GitHubRequestScheduler.kt',lambda s:header('github')+'internal class GitHubRequestScheduler {\n'+between(s,'    class Capacity(','    internal class AdmissionRejected')+'\n}\n','Exact scheduler rejection DTO.')
part(base+'github/GitHubOperationFamily.kt','GitHubOperationFamily.kt',lambda s:header('github')+between(s,'internal fun String.githubOperationFamily','internal fun String.isGatewayRepositoryTool'),'Exact operation family normalization.')
part(base+'agent/AgentContracts.kt','AgentContracts.kt',lambda s:header('agent')+'sealed interface ProviderEvent {\n'+between(s,'    data class ToolCall(','    data class ToolResult(')+'}\n'+between(s,'data class AgentToolWorkflowLink(','/** Managed content reference')+between(s,'data class AgentToolMedia(','enum class AgentRunStatus')+between(s,'data class AgentToolExchange(','interface AgentProviderSession'),'Exact tool call/definition/result/exchange DTOs.')
part(base+'agent/AgentContractValidation.kt','AgentContractVersion.kt',lambda s:header('agent')+between(s,'data class AgentContractVersion','/** Shared by direct'),'Exact contract version DTO.')

port('UnexercisedPolicy.kt',header('github')+'internal object GitHubSelfTestFixtures { fun supports(tool: String, action: String): Boolean = error("Unexercised capability lane policy") }\n','Throwing unexercised fixture lane vocabulary; native patch captures use frozen mode directly.')
port('ProfileFailureRecord.kt',header('agent')+'internal class ProfileFailureRecord(val category: String) { companion object { fun classify(text: String): ProfileFailureRecord = error("Unexercised nonnative error classification") } }\n','Throwing generic error classifier; test only validates exact native pause message short circuit.')
port('AndroidContext.kt','package android.content\nopen class Context { val noBackupFilesDir: java.io.File get() = error("Android constructor not exercised") }\n','Throwing Android context; real File storage constructor used.')
port('Injection.kt','package javax.inject\nannotation class Inject\nannotation class Singleton\n','Injection annotations only.')
port('ApplicationContext.kt','package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n','DI annotation only.')
port('SecretVault.kt','package dev.chungjungsoo.gptmobile.data.security\nclass SecretVault { suspend fun read(key: String): ByteArray? = error("Android vault not exercised"); suspend fun put(key: String, value: ByteArray): Unit = error("Android vault not exercised") }\n','Throwing Android vault; host real File store intentionally has no encryption.')
port('ExternalAgentFields.kt',header('agent')+'typealias ProviderToolInvocation = Unit\ntypealias ToolPayloadMetrics = Unit\ntypealias ToolRepeatAdmissionEvidence = Unit\ntypealias ToolInventoryPaginationEvidence = Unit\ntypealias GitHubSearchValidationEvidence = Unit\n','Unused telemetry/provenance fields.')
port('UnusedAnswerPolicy.kt',header('agent')+'@kotlinx.serialization.Serializable data class CombinedAnswerPolicy(val request: String) { companion object { fun from(request: String) = CombinedAnswerPolicy(request) } }\n','Unused answer rendering DTO; integration request matcher is actual production.')
port('GitHubRequestRejected.kt',header('github')+'internal class GitHubRequestRejected(val status: Int, message: String, val evidence: JsonObject? = null): IllegalStateException(message)\n','Observed-rejection exception DTO only; no network transport.')
port('Provenance.kt',header('permissions')+'typealias PersonalDataProvenance = Unit\n','Unused nullable provenance DTO.')

# The worker itself is whole production source. Android, settings and remote executors are
# mocked ports in the same repository tests, so the actual callback/fallback wiring runs.
part(base+'agent/tool/GitHubEngineeringRoom.kt','NativeRows.kt',lambda s:header('agent.tool')+
     between(s,'internal data class EngineeringTaskRow(', '\n\n@Entity').replace('@PrimaryKey ','')+'\n'+
     between(s,'internal data class EngineeringRunRow(', '\n\n@Dao').replace('@PrimaryKey ','')+'\n', 'Exact native task and frozen-run DTOs without Room annotations.')
part(base+'agent/tool/GitHubEngineeringStateMachine.kt','EngineeringState.kt',lambda s:header('agent.tool')+block(s,'internal enum class EngineeringState')+'\n','Exact native task states.')
part(base+'agent/tool/GitHubEngineeringAuthorization.kt','NativePatchFiles.kt',lambda s:header('agent.tool')+'import org.json.JSONArray\ninternal object GitHubEngineeringAuthorization {\n'+between(s,'    fun files(', '    fun digest(')+'\n}\n','Exact frozen patch JSON decoder.')
part(base+'agent/tool/GitHubEngineeringApi.kt','NativeRoot.kt',lambda s:header('agent.tool')+'internal object GitHubEngineeringApi {\n'+block(s,'fun root(')+'\n}\n','Exact native repository root validation.')
part(base+'github/GitHubExecutionLimits.kt','GitHubExecutionLimits.kt',lambda s:header('github')+'internal object GitHubExecutionLimits {\n'+line(s,'private val renewal =')+'\n'+block(s,'fun renewedDuration(')+'\n}\n','Exact control-message deadline renewal predicate.')
part(base+'github/GitHubNativeContinuation.kt','GitHubNativeContinuation.kt',lambda s:header('github')+'internal object GitHubNativeContinuation {\n'+between(s,'    private const val PUBLISHED', '    /** Select the card')+'\nfun recovery(taskId: String, source: GitHubApprovalBinding.Source, profileUid: String, messages: List<dev.chungjungsoo.gptmobile.data.database.entity.MessageV2>): Unit = error("Unexercised prompt enqueue after publication")\n}\n','Exact native continuation producers/parsers. Enqueue descriptor outside tested unpublished path is throwing port.')
part(base+'github/GitHubChatPolicy.kt','GitHubChatPolicy.kt',lambda s:header('github')+'import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings\ninternal object GitHubChatPolicy {\n'+between(s,'    fun settings(', '    fun platform(')+'\n}\n','Exact selected workspace feature settings lookup. Profile override DTO is host record port.')
part(base+'database/entity/ToolConnection.kt','ToolConnection.kt',lambda s:header('database.entity')+re.sub(r'^\s*@[^\n]*\n','',s[s.index('data class ToolConnection('):],flags=re.M),'Exact connection record and policy fields; Room annotations omitted.')
part(base+'database/entity/AgentRun.kt','AgentRunStatus.kt',lambda s:header('database.entity')+block(s,'object AgentRunStatus')+'\n','Exact persisted run-state vocabulary.')
port('NativeAndroidRecords.kt',header('database.entity')+'''
data class PlatformV2(val name:String, val uid:String, val model:String, val apiUrl:String, val compatibleType:dev.chungjungsoo.gptmobile.data.model.ClientType=dev.chungjungsoo.gptmobile.data.model.ClientType.OPENAI, val enabled:Boolean=true, val disableAllTools:Boolean=false, val disableRemoteTools:Boolean=false, val providerConnectionUid:String?=null, val reasoning:Boolean=false)
data class AgentRun(val runId:String,val chatId:Int,val userMessageId:Int,val assistantMessageId:Int,val profileUid:String,val providerSnapshot:String,val modelSnapshot:String,val status:String,val terminalError:String?=null)
data class ChatRoomV2(val isArchived:Boolean,val activePlatform:List<String>)
data class MessageV2(val chatId:Int,val platformType:String?,val content:String)
''','Android record boundary fields used by the whole Recovery method; test mocks database reads.')
port('NativeFeatureRecords.kt',header('model')+'''
enum class ClientType { OPENAI }
class AppFeatureSettings {
 val conversationGitHub:Map<Int,dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext> get() = error("Mock settings")
 val conversationIdentities:Map<Int,String> get() = error("Mock settings")
 val githubDecisionPreferences:Map<Int,dev.chungjungsoo.gptmobile.data.github.GitHubDecisionPreference> get() = error("Mock settings")
 val githubProfileOverrides:Map<String,dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride> get() = error("Mock settings")
 val remoteMcpConnections:Boolean get() = error("Unexercised ordinary-chat recovery")
 fun isToolPluginEnabledForProfile(profile:String,tool:String):Boolean=error("Mock settings")
}
object ToolPluginId { const val GITHUB="github"; fun connection(uid:String)="connection:$uid" }
data class ChatMcpToolConfig(val allowAllByDefault:Boolean=false,val enabledToolIds:Set<String> = emptySet(),val github:dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext?=null)
''','Explicit mocked feature/settings and unused queue config record boundaries; native recovery permission comparisons remain real.')
port('NativePolicyRecords.kt',header('github')+'data class GitHubChatProfileOverride(val githubTools:Boolean=true) { companion object { val newProfile=GitHubChatProfileOverride() } }\nclass GitHubPublicAuthCoordinator { suspend fun accessToken(connection:dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection):String=error("Mock auth"); suspend fun durableIdentity(uid:String):String=error("Mock auth") }\n','Mocked profile preference and native credential/account service boundaries.')
port('NativeSettingsPorts.kt',header('repository')+'''
interface SettingRepository { suspend fun getFeatureSettings():dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings; suspend fun fetchPlatformV2s():List<dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2>; suspend fun providerActivationRequired(profile:dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2):Boolean }
class ToolConnectionRepository { suspend fun getConnection(uid:String):dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection?=error("Mock connection") }
''','Mocked repository settings and connection read ports.')
port('NativeDatabasePorts.kt',header('database')+'''
class ChatDatabaseV2 { fun agentPersistenceDao():AgentPersistenceDao=error("Mock DB"); fun agentRunDao():AgentRunDao=error("Mock DB") }
interface AgentPersistenceDao { suspend fun getChatRoom(id:Int):dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2?; suspend fun rawRecoveryMessage(id:Int):dev.chungjungsoo.gptmobile.data.database.entity.MessageV2?; suspend fun getMessages(id:Int):List<dev.chungjungsoo.gptmobile.data.database.entity.MessageV2> }
interface AgentRunDao { suspend fun getByChatId(id:Int):List<dev.chungjungsoo.gptmobile.data.database.entity.AgentRun> }
''','Mocked Android database boundaries; exact source/profile/run comparisons execute in the actual worker.')
port('NativeEngineeringPort.kt',header('agent.tool')+'''
class GitHubEngineeringController {
 internal suspend fun task(id:String):EngineeringTaskRow?=error("Mock native task")
 internal suspend fun run(id:String):EngineeringRunRow?=error("Mock native frozen row")
 internal suspend fun recoveryTasks():List<EngineeringTaskRow> = error("Unexercised scheduling")
 internal fun scheduleApprovalRecovery(id:String):Unit=error("Unexercised scheduling")
 internal suspend fun verifiedPublication(id:String):JsonObject?=error("Mock publication")
 internal suspend fun approvalStatus(id:String, connection:String, root:String):JsonObject?=error("Mock native state")
 internal suspend fun recover():Unit=error("Unexercised dispatched-publication reconciliation")
 internal suspend fun approve(id:String,digest:String,authority:(suspend ()->Boolean)?=null):Unit=error("Mock native approval")
 internal suspend fun execute(id:String,authority:(suspend ()->Boolean)?=null):String=error("Mock native execution")
}
''','Explicit remote/native-controller seam mocked by repository tests, including actual production Recovery callbacks before/inside simulated publication.')
port('NativeQueuePort.kt',header('queue')+'''
class DurablePromptQueue { suspend fun enqueue(id:Int,text:String,payload:PendingPromptPayload,key:String?=null):Unit=error("Unexercised verified-publication enqueue") }
data class PendingPromptPayload(val profileUids:List<String>,val models:Map<String,String>,val tools:dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig,val recovery:Unit)
''','Throwing queue port; tests keep publication unverified and assert no automatic enqueue.')
port('NativePreflightPort.kt',header('network')+'object FreeProviderPreflight { fun check(profile:dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2):Unit?=null }\n','Accepted non-free inference profile boundary; provider admission is outside fixture authority tests.')
port('NativeLoggingPort.kt',header('diagnostics')+'object AppLogRecorder { fun record(tag:String,message:String,level:String) {} }\n','No-op diagnostic sink only.')

deps = Path('/workspace/scratch/a172372ea80c/validation/deps')
compiler = ':'.join(str(deps/(n+'.jar')) for n in ['kotlin-compiler-embeddable-2.4.20','kotlin-stdlib-2.4.20','kotlin-script-runtime-2.4.20','kotlin-reflect-1.6.10','kotlinx-coroutines-core-jvm-1.11.0','annotations-13.0'])
cp = ':'.join(str(deps/(n+'.jar')) for n in ['kotlin-stdlib-2.4.20','kotlin-reflect-1.6.10','annotations-13.0','kotlinx-serialization-json-jvm-1.11.0','kotlinx-serialization-core-jvm-1.11.0','kotlinx-coroutines-core-jvm-1.11.0','kotlinx-coroutines-test-jvm-1.11.0','junit-4.13.2','hamcrest-core-1.3','mockk-jvm-1.14.11','mockk-dsl-jvm-1.14.11','mockk-agent-api-jvm-1.14.11','mockk-agent-jvm-1.14.11','mockk-core-jvm-1.14.11','byte-buddy-1.17.7','byte-buddy-agent-1.17.7','objenesis-3.3','android-all-16-robolectric-13921718'])
java = '/usr/lib/jvm/java-21-openjdk-amd64/bin/java'
result = subprocess.run([java,'-Xmx650m','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(work/'tests.jar')]+[str(f) for f in src.glob('*.kt')],capture_output=True,text=True)
(work/'compile.log').write_text(result.stdout+result.stderr)
print('compile',result.returncode,flush=True)
if result.returncode: print(result.stdout+result.stderr,flush=True)
else:
    result = subprocess.run([java,'-ea','-Xmx384m','-javaagent:'+str(deps/'byte-buddy-agent-1.17.7.jar'),'-cp',str(work/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+['dev.chungjungsoo.gptmobile.data.github.'+n for n in ['GitHubFixturePatchConsentTest','GitHubOwnedFixturesTest','GitHubApprovalBindingTest']],capture_output=True,text=True)
    (work/'junit.log').write_text(result.stdout+result.stderr)
    print(result.stdout+result.stderr,flush=True)
(work/'manifest.json').write_text(json.dumps({'whole_sources':whole,'slices':slices,'ports':ports,'source_hashes':hashes,'exit':result.returncode,'scope':'Complete native fixture intent ledger, durable input decision queue, exact consent adapter, binding store, grant validation, pending descriptor projection and whole GitHubNativeApprovalRecovery. Real disk restart. Recovery exercises current native callback/fallback wiring against explicit mocked Android database, settings, auth and engineering-controller ports. Full AgentToolResolver, actual native engineering HTTP publication and Android UI are not exercised by this host suite.'},indent=2))
raise SystemExit(result.returncode)

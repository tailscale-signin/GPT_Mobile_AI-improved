for name in ['UnusedAgentSchema.kt','UnusedOperationSchema.kt']:
    (src/name).unlink()
    ports.pop(name,None)
part(base+'agent/ToolArgumentValidator.kt','ToolArgumentValidator.kt',
     lambda s:header('agent')+'internal object ToolArgumentValidator {\n'+line(s,'fun errors(arguments:')+'\n'+s[s.index('    private fun discriminatorScore('):s.rfind('\n}')]+'\n}\n',
     'Exact generic schema errors plus complete recursive validators used by the retained-revision guard.')
part(base+'agent/tool/GitHubOperationArguments.kt','GitHubOperationArguments.kt',
     lambda s:header('agent.tool')+'import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient\ninternal object GitHubOperationArguments {\n'+line(s,'val readRangeFields =')+'\n'+between(s,'    enum class ReadRule','    fun errors(')+between(s,'    fun errors(', '        when (operation) {')+'\nwhen(operation) {\n'+block(s,'"github_read" -> {')+'\nelse -> error("Unexercised operation")\n}\nreturn errors\n}\n}\n',
     'Exact common SHA/branch and complete github_read action-specific validator with its line-window helper; other actions fail explicitly.')
part(base+'agent/tool/GitHubOperationTool.kt','GitHubOperationTool.kt',
     lambda s:header('agent.tool')+'internal object GitHubOperationTool { data class Definition(val inputSchema:JsonObject); fun definition(operation:String):Definition { require(operation=="github_read")\n'+between(s,'            fun field(type:', '            // Snapshot-backed search/read')+'\nwhen(operation) {\n'+block(s,'"github_read" -> {\n                    properties')+'\n}\nreturn Definition(buildJsonObject {put("type","object");put("properties",JsonObject(properties));put("additionalProperties",false)})\n}\n}\n',
     'Exact common properties/helpers plus whole github_read range schema; host root DTO only adapts return type. Other operation schemas not compiled.')

for name in ['github/PhoneRepositoryWarmupAdmission','github/GitHubApiOrigins','github/GitHubEngineeringMemoryMode','database/entity/PlatformV2','database/entity/ToolConnection','database/entity/ChatRoomV2','model/ClientType','model/GeminiSafetySettings']:
    add(base+name+'.kt')
add(testbase+'github/PhoneRepositoryWarmupAdmissionTest.kt')
tests.append('PhoneRepositoryWarmupAdmissionTest')
add(testbase+'github/PhoneRepositoryGraphForegroundTest.kt')
tests.append('PhoneRepositoryGraphForegroundTest')
port('RoomAnnotations.kt','''package androidx.room
annotation class Entity(val tableName:String="",val indices:Array<Index> = [])
annotation class Index(val name:String="",val value:Array<String>,val unique:Boolean=false)
annotation class ColumnInfo(val name:String="",val defaultValue:String="")
annotation class PrimaryKey(val autoGenerate:Boolean=false)
annotation class Ignore
annotation class TypeConverter
''','Room annotations only; complete relevant entity DTO sources remain unchanged.')
port('Parcelable.kt','package android.os\ninterface Parcelable\n','Android parcel transport marker only; no parcel behavior exercised.')
port('Parcelize.kt','package kotlinx.parcelize\nannotation class Parcelize\n','Parcel codegen excluded from host DTO compilation.')
part(base+'model/AppFeatureSettings.kt','AppFeatureSettings.kt',
     lambda s:header('model')+'data class AppFeatureSettings(\n'+',\n'.join(line(s,'val '+name+':').strip().rstrip(',') for name in ['githubBlobCache','githubPrepareIndex','toolPluginStates','conversationGitHub','githubProfileOverrides','profileBehavior'])+'\n) {\n'+between(s,'    fun isToolPluginEnabled(', '    fun withProfileToolPluginEnabled(')+'\n}\n'+block(s,'object ToolPluginId')+'\n',
     'Exact selected settings fields/defaults and complete plugin admission predicates/IDs; unrelated feature state excluded.')
port('ProfileBehaviorSettings.kt',header('model')+'data class ProfileBehaviorSettings(val toolPluginStates:Map<String,Boolean> = emptyMap())\n','Only toolPluginStates DTO field is exercised; selected admission predicates are actual source.')
part(base+'github/GitHubChatPolicy.kt','GitHubChatProfileOverride.kt',
     lambda s:header('github')+'data class GitHubChatProfileOverride(\n'+',\n'.join(line(s,'val '+name+':').strip().rstrip(',') for name in ['githubTools','engineeringMemory'])+'\n) { companion object { val newProfile=GitHubChatProfileOverride() } }\n',
     'Exact githubTools and engineeringMemory fields/defaults. newProfile has identical values for these two fields; unrelated inference preferences omitted.')
port('AdmissionRepositories.kt',header('repository')+'''
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.database.entity.*
interface SettingRepository { suspend fun getFeatureSettings():AppFeatureSettings; suspend fun fetchPlatformV2s():List<PlatformV2>; fun observeFeatureSettings():kotlinx.coroutines.flow.Flow<AppFeatureSettings> }
interface ToolConnectionRepository { suspend fun getConnection(connectionUid:String):ToolConnection? }
''','Typed settings/connection I/O ports are mocked by actual admission tests; native predicate logic is whole source.')
port('AdmissionRooms.kt',header('database.dao')+'interface ChatRoomV2Dao { suspend fun getChatRoom(chatId:Int):dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2? }\n','Typed Room lookup boundary; tests supply actual complete ChatRoomV2 entity mocks.')
port('AdmissionAccount.kt',header('github')+'class GitHubPublicAuthCoordinator { suspend fun durableIdentity(connectionUid:String):String=error("Mock account identity required"); suspend fun accessToken(connection:dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection):String=error("Unexercised token access") }\n','Account I/O port; admission tests prove calls are omitted before privacy/permission checks, not OAuth behavior.')
port('StringRes.kt','package androidx.annotation\nannotation class StringRes\n','Unrelated Gemini UI resource annotation.')
port('Resources.kt','package dev.chungjungsoo.gptmobile\nobject R { object string { const val gemini_safety_block_only_high=1; const val gemini_safety_block_medium_and_above=2; const val gemini_safety_block_low_and_above=3; const val gemini_safety_block_none=4 } }\n','Unused Gemini presentation IDs; admission uses real PlatformV2 field values.')

for name in ['PhoneRepositoryGraphRepository','PhoneRepositoryWarmupService','PhoneRepositoryWarmupWorker','GatewayGraphAdmissionException']:
    add(base+'github/'+name+'.kt')
part(base+'github/GatewayGraphResponse.kt','GatewayGraphResponse.kt',
     lambda s:header('github')+between(s,'internal data class GatewayGraphResponse(', '/** Evidence for this graph POST')+line(s,'internal class GatewayGraphIntegrityException(')+'\ninternal fun graphFailureCode(failure:Exception):String=when(failure) { is GatewayGraphResultException->failure.code; is GatewayGraphAdmissionException->failure.code; else->"GRAPH_OPERATION_FAILED" }\n',
     'Exact response and operation/integrity exception DTOs. Unrelated transport classification port covers only tested admission/deadline cases.')
part(base+'github/GitHubWorkspaceClient.kt','GitHubWorkspaceClient.kt',
     lambda s:header('github')+'import java.net.URLEncoder\nimport java.nio.charset.StandardCharsets\n'+block(s,'data class GitHubRepositoryContext(')+'''
class GitHubWorkspaceClient(token:String,client:io.ktor.client.HttpClient?=null,conditionalReads:Boolean=true,blobCache:Boolean=true,connectionUid:String="",conversationId:String="",taskId:String="",stateStore:GitHubRepositoryStateStore?=null,durableIdentity:String="",credentialProvider:(suspend()->String)?=null,apiOrigins:GitHubApiOrigins=GitHubApiOrigins.GITHUB_COM,requestPriority:Int=0) {
suspend fun execute(action:String,arguments:JsonObject):JsonElement=error("Unexercised WorkspaceClient transport in foreground admission tests")
suspend fun repositoryMap(owner:String,repo:String,arguments:JsonObject):JsonObject=error("Unexercised WorkspaceClient transport in foreground admission tests")
companion object {
'''+line(s,'fun segment(')+'\n'+block(s,'fun filePath(')+'\n}\n}\n',
     'Exact repository DTO and static path/URL validators. Typed client constructor/transport ports compile repository wiring; Session source tests use their explicit request callback. Full WorkspaceClient transport is separately qualified by pagination-agent harness.')
port('GraphPolicyPorts.kt',header('github')+'''
internal object GitHubChatPolicy {
 fun platform(profile:dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2,features:dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings,context:GitHubConversationContext)=profile
 fun features(original:dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings,uid:String,context:GitHubConversationContext)=original
 fun settings(features:dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings,uid:String,context:GitHubConversationContext)=features.githubProfileOverrides[uid] ?: GitHubChatProfileOverride.newProfile
}
''','Phone graph profile overlay port; new warmup admission uses actual direct policy fields and plugin predicates. Foreground-counter tests use unrestricted profiles only.')
port('GraphNetworkPort.kt',header('network')+'fun Exception.isLocalPrivacyPolicyRejection():Boolean=false\n','Unexercised request-scoped transport privacy classifier. Warmup conversation privacy checks are actual tested admission.')
port('AgentForegroundPort.kt',header('agent')+'''
import kotlin.coroutines.*
class AgentRunCoordinator { val activeRuns=kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList()) }
internal class PhoneIndexInterruption { object AttemptKey:CoroutineContext.Key<Attempt>; class Attempt:AbstractCoroutineContextElement(AttemptKey) { fun admit(context:dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext,identity:String,args:JsonObject) {} } }
''','Typed live-run state and unrelated interruption witness ports. Native graph foreground-reader counter remains actual source.')
port('HiltWorker.kt','package androidx.hilt.work\nannotation class HiltWorker\n','Hilt worker marker only; KSP-generated factory/Android packaging unqualified.')
port('Assisted.kt','package dagger.assisted\nannotation class Assisted\nannotation class AssistedInject\n','DI annotations only.')
port('StartupRecoveryGate.kt','package dev.chungjungsoo.gptmobile.presentation\nobject StartupRecoveryGate { suspend fun await() {} }\n','Startup wake gating is outside this harness; worker compiles against the actual API shape.')
extra_cp = list(Path('/workspace/scratch/9c78770f08b5/validation/diagnostics-rendering/deps').glob('*.jar')) + [
 Path('/home/agent/.gradle/caches/9.9.2/transforms/92e3b03d6856a50b3f7236d634ac8fff/transformed/work-runtime-2.11.2/jars/classes.jar'),
 deps/'guava-27.0.1-android.jar',deps/'android-all-16-robolectric-13921718.jar']

ui='app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/setting/GitHubProgrammerViewModel.kt'
part(ui,'ProgrammerWarmupObserver.kt',lambda s:'''package dev.chungjungsoo.gptmobile.presentation.ui.setting
import dev.chungjungsoo.gptmobile.data.github.*
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
data class GitHubProgrammerState(val context:GitHubConversationContext?=null,val chatId:Int?=null,val privacyModeLocked:Boolean?=null,val conversationResolved:Boolean=false,val conversationRestoreFailed:Boolean=false,val profiles:List<PlatformV2> = emptyList())
internal class ProgrammerWarmupObserver(private val settings:SettingRepository, private val phoneWarmup:PhoneRepositoryWarmupService?, private val viewModelScope:CoroutineScope) {
'''+line(s,'private data class SessionSelection(')+'\nprivate val state=MutableStateFlow(GitHubProgrammerState())\nprivate val selection=MutableStateFlow(SessionSelection())\n'+between(s,'    private data class WarmupSelection(', '    fun configureSession(')+'\ninit {\n'+block(s[s.index('    init {'):],'viewModelScope.launch(Dispatchers.IO)')+'\n}\n}\n',
     'Exact new selection/privacy projection and complete automatic warmup observer callback. Surrounding ViewModel/UI/Room restoration is excluded; typed minimal state and coroutine-scope adapter only compile this wiring.')

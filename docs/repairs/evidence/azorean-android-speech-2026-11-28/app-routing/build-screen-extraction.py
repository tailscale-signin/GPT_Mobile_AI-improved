from pathlib import Path
import hashlib,json,re,subprocess,sys
ROOT=Path('/workspace/scratch/c2fba99f511e/azorean-bridge')
BASE=Path(__file__).resolve().parent
OUT=BASE/'screen-extraction'; OUT.mkdir(exist_ok=True)
SRC=OUT/'sources'; SRC.mkdir(exist_ok=True)
DEPS=Path('/workspace/scratch/a172372ea80c/validation/deps')
PREFIX='app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
VOICE=PREFIX+'presentation/ui/voice/'
manifest={'scope':'Whole new production observation/preparation helpers plus exact saved/transient State holder declarations compiled with the real Kotlin 2.4.20 Compose plugin and actual existing VoiceSession/recognition/Kokoro/backend/playback/UI support contracts. ChatViewModel/UI owner/application DTO ports supply only exact referenced signatures; the preflight port records invocation count for the three actual-effect scheduling regressions, while unrelated methods throw. The production preflight/repository implementation is not exercised. Seven moved effect bodies and 21 collector bindings are compared byte-for-byte against the pre-extraction published screen. This is focused Kotlin/API validation, not a full application compile or a packaged DEX size result; those remain required in CI.','source_sha256':{},'ports_sha256':{},'extractions':{}}
def snap(rel):
 p=ROOT/rel; b=p.read_bytes(); manifest['source_sha256'][rel]=hashlib.sha256(b).hexdigest(); target=SRC/p.name; target.write_bytes(b);return target
sources=[snap(VOICE+name+'.kt') for name in ['VoiceChatSessionObservations','VoiceChatPreparationEffects','VoiceListeningEntry']]
sources.append(snap(PREFIX+'data/voice/VoicePreparationPolicy.kt'))
for name in ['ReadinessSettings','ReadinessHints','ReadinessInvalidation']:
 sources.append(snap(PREFIX+'data/readiness/'+name+'.kt'))
raw=(ROOT/(VOICE+'VoiceChatScreen.kt')).read_text();manifest['source_sha256'][VOICE+'VoiceChatScreen.kt']=hashlib.sha256(raw.encode()).hexdigest()
classes=[]
for name in ['VoiceChatSessionSavedState','VoiceChatSessionTransientState']:
 a=raw.index('internal class '+name+'('); b=raw.index('\n)\n',a)+3
 declaration=raw[a:b];classes.append(declaration);manifest['extractions'][name]=hashlib.sha256(declaration.encode()).hexdigest()
ports={
'ScreenStateDeclarations.kt':'''package dev.chungjungsoo.gptmobile.presentation.ui.voice
import androidx.compose.runtime.*
import dev.chungjungsoo.gptmobile.data.voice.*
'''+ '\n\n'.join(classes)+'\n',
'UiOwnerPorts.kt':'''package dev.chungjungsoo.gptmobile.presentation.ui.voice
import androidx.compose.runtime.mutableStateOf
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings
import dev.chungjungsoo.gptmobile.data.voice.*
import kotlinx.coroutines.flow.StateFlow
internal class VoiceButtonFeedback
internal data class VoicePlaybackNotice(val token:String,val roomId:Int,val message:VoiceMessageIdentity?,val phase:VoicePhase)
internal class VoiceBackgroundPlayback { val notification: StateFlow<VoicePlaybackNotice?> get() = error("host signature port") }
internal class VoiceRuntimeViewModel {
 val background:VoiceBackgroundPlayback get()=error("host signature port")
 fun canPrepareRemoteCatalogues(settings:ReadinessSettings):Boolean=error("host signature port")
 suspend fun prepareProfile(profile:PlatformV2,settings:ReadinessSettings,roomId:Int,privateRoom:Boolean):Unit=error("host signature port")
}
internal class VoicePreferencesViewModel {
 val preferences:StateFlow<VoicePreferences?> get()=error("host signature port")
 val saveError:StateFlow<String?> get()=error("host signature port")
 val setupPlans:StateFlow<Map<VoiceSetupPreset,VoiceSetupPlan>?> get()=error("host signature port")
 fun onVoiceLaunch():Unit=error("host signature port")
}
internal class VoiceRuntimeAudioPort { val playbackHasMeter:StateFlow<Boolean> get()=error("host signature port") }
internal class VoiceRuntime {
 val session:VoiceSession get()=error("host signature port")
 val kokoro:KokoroOutput? get()=error("host signature port")
 val recognition:StreamingVoiceRecognizer get()=error("host signature port")
 val audio:VoiceRuntimeAudioPort get()=error("host signature port")
 val translationOutput=mutableStateOf<VoiceTranslationPlayback?>(null)
 val portugueseOutput=mutableStateOf<VoicePortuguesePlaybackOutput?>(null)
}
internal class VoiceSpeechBenchmarkViewModel { companion object { val audioOwnership:StateFlow<Any?> get()=error("host signature port") } }
''',
'DtoPorts.kt':'''package dev.chungjungsoo.gptmobile.data.database.entity
class ChatRoomV2(val id:Int,val privacyModeLocked:Boolean,val isTemporary:Boolean)
class ToolEvent
''',
'FeaturePorts.kt':'''package dev.chungjungsoo.gptmobile.data.model
import dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings
class AppFeatureSettings(val readiness:ReadinessSettings,val remoteMcpConnections:Boolean)
class ChatMcpToolConfig
''',
'ChatViewModelPort.kt':'''package dev.chungjungsoo.gptmobile.presentation.ui.chat
import dev.chungjungsoo.gptmobile.data.database.entity.*
import dev.chungjungsoo.gptmobile.data.model.*
import dev.chungjungsoo.gptmobile.data.voice.*
import kotlinx.coroutines.flow.StateFlow
class ChatViewModel {
 data class GroupedMessages(val userMessages:List<MessageV2> = emptyList(),val assistantMessages:List<List<MessageV2>> = emptyList())
 val isLoaded:StateFlow<Boolean> get()=error("host signature port")
 val voiceRoomReady:StateFlow<Boolean> get()=error("host signature port")
 val voiceAdmission:StateFlow<VoiceTurnAdmission?> get()=error("host signature port")
 val featureSettings:StateFlow<AppFeatureSettings> get()=error("host signature port")
 val groupedMessages:StateFlow<GroupedMessages> get()=error("host signature port")
 val agentRunsById:StateFlow<Map<String,AgentRun>> get()=error("host signature port")
 val stoppedVoiceRuns:StateFlow<Set<String>> get()=error("host signature port")
 val toolEventsByRun:StateFlow<Map<String,List<ToolEvent>>> get()=error("host signature port")
 val platformsInApp:StateFlow<List<PlatformV2>> get()=error("host signature port")
 val activePlatformUids:StateFlow<List<String>> get()=error("host signature port")
 val chatRoom:StateFlow<ChatRoomV2> get()=error("host signature port")
 val chatPlatformModels:StateFlow<Map<String,String>> get()=error("host signature port")
 val chatToolConfig:StateFlow<ChatMcpToolConfig> get()=error("host signature port")
 var preflightCalls=0
 suspend fun preflightVoiceProfile(profile:PlatformV2) { preflightCalls++ }
 internal suspend fun prepareListeningSession(states:StateFlow<VoiceState>,profile:PlatformV2,config:ChatMcpToolConfig,remoteAllowed:Boolean):Unit=error("host signature port")
}
'''
}
for name,content in ports.items():
 p=SRC/name;p.write_text(content);sources.append(p);manifest['ports_sha256'][name]=hashlib.sha256(content.encode()).hexdigest()
base=(BASE/'VoiceChatScreen-before-size-extraction.kt.txt').read_text()
new=(ROOT/(VOICE+'VoiceChatPreparationEffects.kt')).read_text()
markers=[
 ('preflight','    LaunchedEffect(model, enabled, roomReady, room.id, room.privacyModeLocked, selectedProfile, lifecycleState, settingsOpen) {','    LaunchedEffect(savedPreferences, runtime, backend.loaded)'),
 ('readiness','    val installOnVoiceLaunch = foregroundVoice && loaded && room.id > 0 && !chatView','    val preparingTranslation = translationOutput != null || portugueseOutput != null || translationPreparationFactory != null'),
 ('speech','    val preparingTranslation = translationOutput != null || portugueseOutput != null || translationPreparationFactory != null','    val permissionRequest = rememberLauncherForActivityResult'),
]
manifest['moved_blocks']={}
for name,start,end in markers:
 a=base.index(start);b=base.index(end,a);block=base[a:b]
 assert block in new, name+' source body changed'
 manifest['moved_blocks'][name]={'unchanged':True,'sha256':hashlib.sha256(block.encode()).hexdigest(),'effect_count':block.count('LaunchedEffect(')}
observation=(ROOT/(VOICE+'VoiceChatSessionObservations.kt')).read_text()
manifest['collector_count']=observation.count('.collectAsStateWithLifecycle()')
assert manifest['collector_count']==21
for source in ['model.isLoaded','model.voiceRoomReady','model.voiceAdmission','voiceSettings.saveError','model.featureSettings','model.groupedMessages','model.agentRunsById','model.stoppedVoiceRuns','model.toolEventsByRun','model.platformsInApp','model.activePlatformUids','model.chatRoom','model.chatPlatformModels','runtimeOwner.background.notification','voiceSettings.preferences','voiceSettings.setupPlans','backendOwner.state','stores.kokoro.state']:
 assert source+'.collectAsStateWithLifecycle()' in observation
 assert source+'.collectAsStateWithLifecycle()' in base
manifest['pre_extraction_source_sha256']=hashlib.sha256(base.encode()).hexdigest()
# These blocks own acceptance and playback. They must not move/change in this extraction.
unchanged=[('accepted_metadata','    fun acceptedPortugueseSettings(', '    fun captureLanguage('),('queue','    LaunchedEffect(loaded, roomReady, messages, runs, stoppedRuns, admission, dueOpening,', '    val waitingApproval ='),('manual_replay','    fun readResponse(', '    val latestRead ='),('lifecycle','    DisposableEffect(lifecycle, session, benchmarkOwner)', '    LaunchedEffect(currentEnabled,')]
manifest['ownership_blocks']={}
for name,start,end in unchanged:
 a=base.index(start);b=base.index(end,a);old=base[a:b]
 a=raw.index(start);b=raw.index(end,a);current=raw[a:b]
 assert old==current,name+' changed'
 manifest['ownership_blocks'][name]={'unchanged':True,'sha256':hashlib.sha256(current.encode()).hexdigest()}
jars=[BASE/'backend/production.jar',BASE/'playback/tests.jar',BASE/'core-session/production.jar',BASE/'compose-ui/production.jar']
uicp=(Path('/workspace/scratch/69634ea7e93f/validation/voice-setup-ui/classpath.txt')).read_text().strip()
cp=':'.join(map(str,jars))+':'+uicp+':'+':'.join(str(x) for x in sorted((BASE/'core-session/aar-jars').glob('*.jar')))
manifest['dependencies']={str(p):hashlib.sha256(p.read_bytes()).hexdigest() for p in jars}
compiler=['java','-Xmx512m','-XX:MaxMetaspaceSize=256m','-cp',str(DEPS/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-module-name','voice_screen_extraction','-Xplugin='+str(DEPS/'kotlin-compose-compiler-plugin-embeddable-2.4.20.jar'),'-Xfriend-paths='+','.join(map(str,jars)),'-classpath',cp,'-d',str(OUT/'production.jar'),*map(str,sources)]
manifest['compile_command']=compiler
r=subprocess.run(compiler,capture_output=True,text=True);(OUT/'compile.log').write_text(r.stdout+r.stderr);manifest['compile_exit']=r.returncode
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print('compile',r.returncode,flush=True);print(r.stdout+r.stderr)
if r.returncode: sys.exit(r.returncode)


def fixture(name,declaration):
    values=[]
    enum_values={'VoiceRecognitionBackend':'LOCAL_MOONSHINE','VoiceRecognitionModel':'DEFAULT','VoiceRecognitionCompute':'CPU','VoicePauseDuration':'NATURAL','VoicePerformanceMode':'AUTO','MediaPipeKokoroBucket':'AUTO','KokoroModelVariant':'INT8','VoiceLanguageOutput':'SPOKEN'}
    for prop,typ in re.findall(r'val (\w+): ([^\n]+)',declaration):
        typ=typ.rstrip(',')
        if typ=='MutableIntState': value='mutableIntStateOf(0)'
        elif typ=='MutableFloatState': value='mutableFloatStateOf(1f)'
        elif typ.startswith('MutableState<'):
            inner=typ[len('MutableState<'):-1]
            if inner.endswith('?'): item='null'
            elif inner=='String':item='""'
            elif inner=='Boolean':item='false'
            elif inner in enum_values:item=inner+'.'+enum_values[inner]
            else:item=inner+'()'
            value='mutableStateOf('+item+')'
        else:value=typ+'()'
        values.append('    '+prop+' = '+value)
    return 'private fun '+name+'() = '+declaration.split('class ')[1].split('(')[0]+'(\n'+',\n'.join(values)+'\n)\n'
fixtures='\n'.join(fixture(name,decl) for name,decl in zip(['savedStateFixture','transientStateFixture'],classes))
tests='''package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.readiness.ReadinessSettings
import dev.chungjungsoo.gptmobile.data.voice.*
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

private class EmptyApplier : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index:Int,instance:Unit) {}
    override fun insertBottomUp(index:Int,instance:Unit) {}
    override fun move(from:Int,to:Int,count:Int) {}
    override fun remove(index:Int,count:Int) {}
    override fun onClear() {}
}

private fun observationsFixture(ready:State<Boolean>) = VoiceChatSessionObservations(
    backend=mutableStateOf(VoiceBackendSettings()),
    loaded=mutableStateOf(true),
    roomReady=ready,
    admission=mutableStateOf(null),
    saveError=mutableStateOf(null),
    features=mutableStateOf(AppFeatureSettings(ReadinessSettings(),false)),
    messages=mutableStateOf(ChatViewModel.GroupedMessages()),
    runs=mutableStateOf(emptyMap()),
    stoppedRuns=mutableStateOf(emptySet()),
    toolEvents=mutableStateOf(emptyMap()),
    profiles=mutableStateOf(emptyList()),
    activeProfiles=mutableStateOf(emptyList()),
    room=mutableStateOf(ChatRoomV2(1,false,false)),
    chatModels=mutableStateOf(emptyMap()),
    speakingNotification=mutableStateOf(null),
    savedPreferences=mutableStateOf(null),
    setupPlans=mutableStateOf(null)
)

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceChatPreparationStateTest {
    private fun observePreflight(changeBeforeLaunch:(MutableState<Boolean>,MutableState<Lifecycle.State>)->Unit):Int {
        val scheduler=TestCoroutineScheduler()
        val recomposer=Recomposer(StandardTestDispatcher(scheduler))
        val composition=Composition(EmptyApplier(),recomposer)
        val model=ChatViewModel()
        val ready=mutableStateOf(true)
        val lifecycle=mutableStateOf(Lifecycle.State.RESUMED)
        val observations=observationsFixture(ready)
        val saved=savedStateFixture()
        val transient=transientStateFixture()
        val profile=PlatformV2("profile","Profile","model")
        try {
            composition.setContent {
                VoiceChatProfilePreflightEffect(model,observations,profile,lifecycle,true,saved,transient)
            }
            assertEquals(0,model.preflightCalls)
            // The Recomposer loop is deliberately not running: no second composition can
            // mask a stale capture before the original LaunchedEffect coroutine executes.
            changeBeforeLaunch(ready,lifecycle)
            scheduler.runCurrent()
            return model.preflightCalls
        } finally {
            composition.dispose()
            recomposer.cancel()
            scheduler.runCurrent()
        }
    }
    @Test fun liveRoomRevocationBeforeEffectStartsPreventsPreflight() {
        assertEquals(0,observePreflight { ready,_ -> ready.value=false })
    }
    @Test fun liveLifecycleRevocationBeforeEffectStartsPreventsPreflight() {
        assertEquals(0,observePreflight { _,lifecycle -> lifecycle.value=Lifecycle.State.STARTED })
    }
    @Test fun unchangedLiveAccessStillRunsTheActualPreflightEffect() {
        assertEquals(1,observePreflight { _,_ -> })
    }
}
'''+fixtures
path=SRC/'VoiceChatPreparationStateTest.kt';path.write_text(tests)
manifest['targeted_test_sha256']=hashlib.sha256(tests.encode()).hexdigest()
production=OUT/'production.jar'
test_cmd=compiler[:compiler.index('-module-name')]+['-module-name','voice_screen_extraction_test','-Xplugin='+str(DEPS/'kotlin-compose-compiler-plugin-embeddable-2.4.20.jar'),'-Xfriend-paths='+','.join(map(str,[production,*jars])),'-classpath',str(production)+':'+cp,'-d',str(OUT/'tests.jar'),str(path)]
r=subprocess.run(test_cmd,capture_output=True,text=True);(OUT/'test-compile.log').write_text(r.stdout+r.stderr);manifest['test_compile_exit']=r.returncode
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print('test compile',r.returncode,flush=True);print(r.stdout+r.stderr)
if r.returncode:sys.exit(r.returncode)
cmd=['java','-ea','-Xmx384m','-Drobolectric.offline=true','-Drobolectric.dependency.dir=/workspace/scratch/a172372ea80c/validation/robolectric','-cp','/workspace/scratch/69634ea7e93f/validation/voice-setup-ui/test-config:'+str(OUT/'tests.jar')+':'+str(production)+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceChatPreparationStateTest']
r=subprocess.run(cmd,capture_output=True,text=True);(OUT/'junit.log').write_text(r.stdout+r.stderr);manifest['junit_exit']=r.returncode;manifest['junit_command']=cmd
manifest['source_still_matches']=all(hashlib.sha256((ROOT/p).read_bytes()).hexdigest()==digest for p,digest in manifest['source_sha256'].items())
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print(r.stdout+r.stderr);sys.exit(r.returncode)

from pathlib import Path
import hashlib,json,subprocess,sys
ROOT=Path('/workspace/scratch/c2fba99f511e/azorean-bridge')
BASE=Path('/workspace/scratch/c2fba99f511e/validation/app-routing')
OUT=BASE/'main-metadata';OUT.mkdir(exist_ok=True);SRC=OUT/'sources';SRC.mkdir(exist_ok=True)
DEPS=Path('/workspace/scratch/a172372ea80c/validation/deps')
parent='app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/VoiceChatScreen.kt';raw=(ROOT/parent).read_text()
blocks={}
for name in ['acceptedPortugueseSettings','acceptedPortuguesePlayback','acceptedVoicePolicy']:
 a=raw.index('    fun '+name+'(');b=raw.index('{',a);d=1;e=b+1
 while d:d+=(raw[e]=='{')-(raw[e]=='}');e+=1
 blocks[name]=raw[a:e]
wrapper='''package dev.chungjungsoo.gptmobile.presentation.ui.voice
import dev.chungjungsoo.gptmobile.data.voice.*
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import kotlinx.coroutines.flow.MutableStateFlow
internal data class RunPort(val chatId: Int, val assistantMessageId: Int, val userMessageId: Int)
internal data class RoomPort(val id: Int)
internal data class GroupedPort(val userMessages: List<MessageV2>)
internal class ModelPort {
    val agentRunsById = MutableStateFlow<Map<String, RunPort>>(emptyMap())
    val groupedMessages = MutableStateFlow(GroupedPort(emptyList()))
}
internal class MainMetadataSlice {
    val model = ModelPort()
    var room = RoomPort(42)
    var backend = VoiceBackendSettings(backend = VoiceSpeechBackend.PORTUGUESE_CPU, streamingVoiceId = "portuguese-f3")
    var translationMode = false
    var translationOutput: VoiceTranslationPlayback? = null
    var replyOutput = VoiceLanguageOutput.SPOKEN
    var portugueseProfile = VoicePortugueseProfile(VoicePortugueseRegion.AZORES, VoiceAzoresIsland.SAO_MIGUEL, .5f)
'''+ '\n'.join(blocks.values())+'\n}\n'
(SRC/'MainMetadataSlice.kt').write_text(wrapper)
tests='''package dev.chungjungsoo.gptmobile.presentation.ui.voice
import dev.chungjungsoo.gptmobile.data.voice.*
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import org.junit.Assert.*
import org.junit.Test
class MainMetadataSliceTest {
    @Test fun actualScreenSnapshotsOrdinaryAndTranslatedPortugueseSettings() {
        val screen = MainMetadataSlice()
        val ordinary = requireNotNull(screen.acceptedPortugueseSettings(VoiceResponsePolicy.REPLY_AZOREAN_PORTUGUESE))
        assertEquals("portuguese-f3", ordinary.voiceId)
        assertEquals(.5f, ordinary.accentStrength, 0f)
        assertNull(ordinary.sourceLanguage)
        screen.translationMode = true
        val target = VoiceTranslationTarget("en-US", "pt-PT", "portuguese-m1", portugueseProfile = screen.portugueseProfile)
        screen.translationOutput = VoiceTranslationPlayback(target, null)
        val translated = requireNotNull(screen.acceptedPortugueseSettings(target.responsePolicy))
        assertEquals("portuguese-m1", translated.voiceId)
        assertEquals("en-US", translated.sourceLanguage)
        assertNull(screen.acceptedPortugueseSettings(VoiceResponsePolicy.TRANSLATE_BRAZILIAN_PORTUGUESE))
    }
    @Test fun actualScreenRequiresMatchingRoomRunAssistantAndSourceOwnership() {
        val screen = MainMetadataSlice()
        val policy = VoiceResponsePolicy.REPLY_AZOREAN_PORTUGUESE
        val accepted = requireNotNull(screen.acceptedPortugueseSettings(policy))
        val source = VoiceResponsePresentation.attach(MessageV2(id=7, chatId=42, content="Olá", platformType=null),policy,accepted)
        screen.model.groupedMessages.value=GroupedPort(listOf(source))
        screen.model.agentRunsById.value=mapOf("run" to RunPort(42,8,7))
        val identity=VoiceMessageIdentity(8,"run")
        assertEquals(accepted,screen.acceptedPortuguesePlayback(identity))
        assertEquals(policy,screen.acceptedVoicePolicy(identity))
        screen.portugueseProfile=VoicePortugueseProfile()
        screen.backend=screen.backend.copy(streamingVoiceId="portuguese-m1")
        assertEquals(accepted,screen.acceptedPortuguesePlayback(identity))
        assertNull(screen.acceptedPortuguesePlayback(identity.copy(messageId=9)))
        screen.room=RoomPort(43)
        assertNull(screen.acceptedPortuguesePlayback(identity))
        assertNull(screen.acceptedVoicePolicy(identity))
    }
    @Test fun actualScreenKeepsMissingLegacyReceiptUnknown() {
        val screen=MainMetadataSlice()
        val source=VoiceResponsePresentation.attach(MessageV2(id=7,chatId=42,content="Olá",platformType=null),VoiceResponsePolicy.REPLY_AZOREAN_PORTUGUESE)
        screen.model.groupedMessages.value=GroupedPort(listOf(source))
        screen.model.agentRunsById.value=mapOf("run" to RunPort(42,8,7))
        assertNull(screen.acceptedPortuguesePlayback(VoiceMessageIdentity(8,"run")))
        assertEquals(VoiceResponsePolicy.REPLY_AZOREAN_PORTUGUESE,screen.acceptedVoicePolicy(VoiceMessageIdentity(8,"run")))
        assertNull(screen.acceptedVoicePolicy(VoiceMessageIdentity(8,"unpublished-run")))
    }
}
'''
(SRC/'MainMetadataSliceTest.kt').write_text(tests)
jars=[BASE/'persistence/tests.jar',BASE/'playback/tests.jar',BASE/'core-session/production.jar']
cp=':'.join(map(str,jars))+':'+(Path('/workspace/scratch/69634ea7e93f/validation/voice-setup-ui/classpath.txt')).read_text().strip()
compiler=['java','-Xmx384m','-cp',str(DEPS/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-module-name','main_metadata_slice','-Xfriend-paths='+','.join(map(str,jars)),'-classpath',cp,'-d',str(OUT/'tests.jar'),*map(str,SRC.glob('*.kt'))]
manifest={'scope':'Three exact unmodified VoiceChatScreen local metadata functions are compiled inside a host wrapper against actual route/config/persistence/core declarations. Room/run/grouping holders are typed immutable DTO ports; actual MessageV2/timeline and policy/voice selection behavior run. This excludes the remaining Compose VoiceChatScreen lifecycle/LaunchedEffect body and full ChatViewModel/Room dispatch, Android APK, audio and accent qualification. Independent actual VoiceSession tests cover generation/access/capture ownership.', 'parent':parent,'parentSha256':hashlib.sha256(raw.encode()).hexdigest(),'excerpts':{k:hashlib.sha256(v.encode()).hexdigest() for k,v in blocks.items()},'dependencies':{str(p):hashlib.sha256(p.read_bytes()).hexdigest() for p in jars},'wrapperSha256':hashlib.sha256(wrapper.encode()).hexdigest(),'testSha256':hashlib.sha256(tests.encode()).hexdigest(),'compileCommand':compiler}
r=subprocess.run(compiler,capture_output=True,text=True);(OUT/'compile.log').write_text(r.stdout+r.stderr);manifest['compileExitCode']=r.returncode
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print('compile',r.returncode,flush=True)
if r.returncode:print(r.stdout+r.stderr);sys.exit(r.returncode)
cmd=['java','-ea','-Xmx256m','-cp',str(OUT/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.presentation.ui.voice.MainMetadataSliceTest']
r=subprocess.run(cmd,capture_output=True,text=True);(OUT/'junit.log').write_text(r.stdout+r.stderr);manifest['junitExitCode']=r.returncode;manifest['junitCommand']=cmd;manifest['testedJarSha256']=hashlib.sha256((OUT/'tests.jar').read_bytes()).hexdigest();manifest['parentSourceStillMatches']=hashlib.sha256((ROOT/parent).read_bytes()).hexdigest()==manifest['parentSha256'];(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');print(r.stdout+r.stderr);sys.exit(r.returncode)

from pathlib import Path
import hashlib,json,shutil,subprocess,sys
base=Path('/workspace/scratch/69634ea7e93f/validation/multilingual-alignment-backend');repo=Path('/workspace/scratch/c2fba99f511e/azorean-bridge');cache=Path('/workspace/scratch/a172372ea80c/validation');deps=cache/'deps'
out=Path('/workspace/scratch/c2fba99f511e/validation/app-routing/backend');out.mkdir(parents=True,exist_ok=True);src=out/'sources';src.mkdir(exist_ok=True);linked=out/'dependencies';linked.mkdir(exist_ok=True)
sha=lambda p:hashlib.sha256(p.read_bytes()).hexdigest()
archives={'factory':Path('/workspace/scratch/07001a4706e2/validation/pocket-factory/integrated-protocol9/production.jar'),'metrics':Path('/workspace/scratch/07001a4706e2/validation/benchmark-adapter/protocol-nine/production.jar'),'caption':Path('/workspace/scratch/07001a4706e2/validation/async-wrapper/current/tests.jar'),'setup':base.parent/'multilingual-setup/preferences/production.jar','core':base.parent/'local-translation-asr/reconciled-08a/production.jar'}
copied={}
for name,p in archives.items():
 dest=linked/(name+'.jar');shutil.copy2(p,dest);copied[name]=dest;shutil.copy2(p.parent/'manifest.json',linked/(name+'-manifest.json'))
prefix='app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
paths=[prefix+'presentation/ui/voice/'+n+'.kt' for n in ['VoiceBackendViewModel','VoiceBackendPreferenceStore']]
paths += [prefix+'data/voice/'+n+'.kt' for n in ['QualcommVoicePhraseEngineFactory','VoiceBackendCapabilityStore','VoiceFailoverPhraseEngine','VoiceNativePreparationRetirement','VoiceCompiledContextDirectory']]
paths += [prefix+'data/database/entity/ProviderConnection.kt',prefix+'data/model/ClientType.kt']
paths += [str(p.relative_to(repo)) for p in (repo/prefix/'data/voice').glob('Portuguese*.kt')]
paths += [prefix+'data/voice/'+n+'.kt' for n in ['MediaPipeVoicePhraseEngineFactory','VoiceTempoProcessor','VoiceTimelineTransform','VoiceLanguageIdentity','VoicePortugueseProfile','VoiceSpeechBackend','VoiceTranslationPair','VoiceResponsePolicy','VoiceTranslationSource']]
tests=['app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/VoiceBackendViewModelTest.kt']
ports={
'SettingRepositoryPort.kt':'''package dev.chungjungsoo.gptmobile.data.repository
import dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection
import kotlinx.coroutines.flow.Flow
interface SettingRepository {
 fun observeProviderConnections():Flow<List<ProviderConnection>>
 suspend fun getProviderConnection(uid:String):ProviderConnection?
 suspend fun getProviderCredentials(uid:String):String?
}
''',
'GatewayEnginePort.kt':'''package dev.chungjungsoo.gptmobile.data.voice
import java.io.File
internal class GatewayVoicePhraseEngine(endpoint:String,credential:String?,directory:File,lexicon:String,report:(String)->Unit):VoicePhraseEngine {
 override val executionProvider="gateway-not-executed"
 fun qualify():Unit=error("Gateway network synthesis is excluded from this local caption fixture")
 override fun generate(text:String,speaker:Int,speed:Float):VoicePhraseAudio=error("Gateway network synthesis is excluded")
 override fun resetCancellation()=Unit
 override fun cancel()=Unit
 override fun close()=Unit
}
internal object GatewayVoiceProtocol { fun endpoint(base:String):String=error("Gateway network dispatch is excluded from this local caption fixture") }
internal class GatewayVoiceCapabilityUnavailable { val userMessage:String="Gateway not executed"; companion object{fun find(error:Throwable):GatewayVoiceCapabilityUnavailable?=null} }
'''}
manifest={'head':subprocess.check_output(['git','rev-parse','HEAD'],cwd=repo,text=True).strip(),'source_sha256':{},'ports_sha256':{},'extractions':[],'dependencies':{str(p):sha(p) for p in copied.values()},'scope':'Whole current VoiceBackendViewModel, Portuguese frontend/model store/engine/factory, profile/catalog and preference store plus complete test family (including dedicated Portuguese model/selection regressions), linked to actual current MediaPipe/compiled Pocket factories and actual caption/voice/model stores from independently manifested jars. Actual native Kokoro factory/capability policy compiled; construction/identity only, no native speech execution. Exact whole Gateway factory class extracted; unrelated network engine and settings repository interface are explicit ports. Robolectric supplies Android application/SharedPreferences, repository test cases inject controlled stores/install jobs. No real download, physical Android, native caption timing, GPU/NPU or full Android build qualification.'}
main=[];test_inputs=[]
def snapshot(path):
 p=repo/path;manifest['source_sha256'][path]=sha(p);dest=src/Path(path).name;dest.write_bytes(p.read_bytes());return dest
for p in paths:main.append(snapshot(p))
for p in tests:test_inputs.append(snapshot(p))
gateway=prefix+'data/voice/GatewayVoicePhraseEngineFactory.kt';raw=(repo/gateway).read_text();a=raw.index('internal class GatewayVoicePhraseEngineFactory(');brace=raw.index('{',a);level=1;b=brace+1
while level:level+=(raw[b]=='{')-(raw[b]=='}');b+=1
extracted='''package dev.chungjungsoo.gptmobile.data.voice
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
'''+raw[a:b]+'\n'
ports['GatewayFactory.kt']=extracted;manifest['source_sha256'][gateway]=sha(repo/gateway);manifest['extractions'].append({'path':gateway,'declaration':'whole GatewayVoicePhraseEngineFactory class','sha256':hashlib.sha256(extracted.encode()).hexdigest()})
for name,value in ports.items():
 p=src/name;p.write_text(value);main.append(p);manifest['ports_sha256'][name]=sha(p)
factorycp=(Path('/workspace/scratch/07001a4706e2/validation/pocket-factory/integrated-protocol9/classpath.txt')).read_text().strip().split(':');uicp=(base.parent/'voice-setup-ui/classpath.txt').read_text().strip().split(':')
cp_parts=[str(p) for p in copied.values()]+[str(deps/'commons-compress-1.28.0.jar'),str(deps/'conscrypt-openjdk-uber-2.6.2.jar')]+factorycp+uicp
cp_parts=[s for s in cp_parts if s not in {str(p) for p in archives.values()} and s!=str(base.parent/'voice-setup-preferences/verified/production.jar')]
native=out/'native-classes';native.mkdir(exist_ok=True)
subprocess.run(['java','-m','jdk.compiler/com.sun.tools.javac.Main','-d',str(native),str(repo/'local-kokoro-runtime/src/main/java/dev/melo/kokoro/TinyVocaPortuguese.java'),str(repo/'app/src/main/java/dev/chungjungsoo/gptmobile/data/voice/Sonic.java')],check=True)
cp_parts.insert(0,str(native))
cp=':'.join(dict.fromkeys(cp_parts));(out/'classpath.txt').write_text(cp+'\n');resources=base.parent/'voice-setup-ui'
manifest['android_resources']={str(p):sha(p) for p in [resources/'resources.apk',resources/'AndroidManifest.xml',resources/'test-config/com/android/tools/test_config.properties']}
compiler=['java','-Xmx512m','-cp',str(deps/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar')];production=out/'production.jar';testjar=out/'tests.jar';friend='-Xfriend-paths='+','.join(map(str,[production,*copied.values()]))
for phase,inputs,target,classpath in [('production',main,production,cp),('tests',test_inputs,testjar,str(production)+':'+cp)]:
 r=subprocess.run(compiler+['-module-name','backend_caption_'+phase,'-classpath',classpath,friend,'-d',str(target),*map(str,inputs)],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
 (out/(phase+'-compile.log')).write_text(r.stdout);manifest[phase+'_compile_exit']=r.returncode;print(phase,r.returncode,flush=True)
 if r.returncode:print(r.stdout[-18000:],flush=True);(out/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');sys.exit(r.returncode)
r=subprocess.run(['java','-ea','-Xmx512m','-javaagent:'+str(deps/'byte-buddy-agent-1.17.7.jar'),'-Drobolectric.offline=true','-Drobolectric.dependency.dir='+str(cache/'robolectric'),'-cp',str(resources/'test-config')+':'+str(testjar)+':'+str(production)+':'+str(resources/'resource-classes')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceBackendViewModelTest'],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
(out/'junit.log').write_text(r.stdout);manifest['junit_exit']=r.returncode;print(r.stdout,flush=True);(out/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');sys.exit(r.returncode)

from pathlib import Path
import hashlib,json,subprocess,sys
ROOT=Path('/workspace/scratch/c2fba99f511e/azorean-bridge')
OUT=Path('/workspace/scratch/c2fba99f511e/validation/app-routing/playback')
OUT.mkdir(parents=True,exist_ok=True)
SRC=OUT/'sources';SRC.mkdir(exist_ok=True)
CORE=Path('/workspace/scratch/c2fba99f511e/validation/app-routing/core-session')
DEPS=Path('/workspace/scratch/a172372ea80c/validation/deps')
PRIOR=Path('/workspace/scratch/69634ea7e93f/validation/voice-setup-ui')
PREFIX='app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
TESTPREFIX='app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/'
def digest(path):return hashlib.sha256(Path(path).read_bytes()).hexdigest()
manifest={'scope':'Whole current VoicePlaybackSelection.kt and VoiceReplyAvailability.kt, whole three requested JUnit classes, exact extracted VoiceBackendSettings and streamingEngine/usesKokoroVoices/synthesisProfile/replyLanguageProfiles/selectReplyLanguage declarations. Reuses Portuguese core jar with its documented external ports. Full actual VoicePhraseEngineFactory interface and UnavailableVoicePhraseEngineFactory extracted; engine instance/JNI creation and ProviderConnection are fail-closed/unused DTO ports. Does not compile or execute the full VoiceBackendViewModel or Compose VoiceChatScreen; no physical speech, native/GPU/NPU or full APK qualification.', 'sourceFiles':{},'extractions':[], 'ports':{},'coreJar':{'path':str(CORE/'production.jar'),'sha256':digest(CORE/'production.jar'),'manifestSha256':digest(CORE/'manifest.json')}}
inputs=[]
def read(path):
 data=(ROOT/path).read_text();manifest['sourceFiles'][path]=hashlib.sha256(data.encode()).hexdigest();return data
def write(name,text):
 p=SRC/name;p.write_text(text);inputs.append(p);return p
def declaration(raw,start):
 a=raw.index(start);b=raw.index('{',a);depth=1;e=b+1
 while depth:
  depth+=(raw[e]=='{')-(raw[e]=='}');e+=1
 return raw[a:e]
for name in ['VoicePlaybackSelection','VoiceReplyAvailability']:
 path=PREFIX+'presentation/ui/voice/'+name+'.kt';write(name+'.kt',read(path))
backendpath=PREFIX+'presentation/ui/voice/VoiceBackendViewModel.kt';raw=read(backendpath)
a=raw.index('internal data class VoiceBackendSettings(');b=raw.index('internal fun VoiceSynthesisPreferences.nativeVoice',a)
block=raw[a:b]
write('BackendSettings.kt','package dev.chungjungsoo.gptmobile.presentation.ui.voice\nimport dev.chungjungsoo.gptmobile.data.voice.*\nimport dev.chungjungsoo.gptmobile.data.database.entity.ProviderConnection\n'+block)
manifest['extractions'].append({'parent':backendpath,'declarations':'VoiceBackendSettings through selectReplyLanguage, complete contiguous declarations','sha256':hashlib.sha256(block.encode()).hexdigest()})
enginepath=PREFIX+'data/voice/VoicePhraseEngine.kt';block=declaration(read(enginepath),'internal interface VoicePhraseEngineFactory {')
write('PhraseFactory.kt','package dev.chungjungsoo.gptmobile.data.voice\nimport java.io.File\n'+block+'\n')
manifest['extractions'].append({'parent':enginepath,'declarations':'whole VoicePhraseEngineFactory interface','sha256':hashlib.sha256(block.encode()).hexdigest()})
missingpath=PREFIX+'data/voice/QualcommVoicePhraseEngineFactory.kt';block=declaration(read(missingpath),'internal class UnavailableVoicePhraseEngineFactory(')
write('UnavailableFactory.kt','package dev.chungjungsoo.gptmobile.data.voice\nimport java.io.File\n'+block+'\n')
manifest['extractions'].append({'parent':missingpath,'declarations':'whole UnavailableVoicePhraseEngineFactory class','sha256':hashlib.sha256(block.encode()).hexdigest()})
ports={'ProviderConnection.kt':'package dev.chungjungsoo.gptmobile.data.database.entity\nclass ProviderConnection\n',
       'EngineBoundary.kt':'package dev.chungjungsoo.gptmobile.data.voice\nimport java.io.File\ninternal interface VoicePhraseEngine\ninternal object TimedKokoroPhraseEngineFactory : VoicePhraseEngineFactory { override val identity = "unexecuted-host-boundary"; override fun create(directory: File, lexicon: String, threads: Int): VoicePhraseEngine = error("JNI engine creation is outside selection tests") }\n'}
for name,data in ports.items():write(name,data);manifest['ports'][name]=hashlib.sha256(data.encode()).hexdigest()
tests=['VoicePlaybackSelectionTest','VoiceReplyLanguageSelectionTest','VoiceReplyAvailabilityTest']
for name in tests:write(name+'.kt',read(TESTPREFIX+name+'.kt'))
cp=str(CORE/'production.jar')+':'+(PRIOR/'classpath.txt').read_text().strip()+':'+':'.join(str(p) for p in sorted((CORE/'aar-jars').glob('*.jar')))
compiler=['java','-Xmx512m','-XX:MaxMetaspaceSize=256m','-cp',str(DEPS/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-Xfriend-paths='+str(CORE/'production.jar'),'-module-name','portuguese_playback_selection','-classpath',cp,'-d',str(OUT/'tests.jar'),*map(str,inputs)]
manifest['compileCommand']=compiler
r=subprocess.run(compiler,capture_output=True,text=True);(OUT/'compile.log').write_text(r.stdout+r.stderr)
manifest['compileExitCode']=r.returncode
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n')
print('compile',r.returncode,flush=True)
if r.returncode:print(r.stdout+r.stderr);sys.exit(r.returncode)
cmd=['java','-ea','-Xmx256m','-cp',str(OUT/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.presentation.ui.voice.'+n for n in tests]]
r=subprocess.run(cmd,capture_output=True,text=True);(OUT/'junit.log').write_text(r.stdout+r.stderr)
manifest['junitExitCode']=r.returncode;manifest['junitCommand']=cmd
manifest['testedJarSha256']=digest(OUT/'tests.jar')
manifest['currentSourceHashesMatch']=all(digest(ROOT/path)==expected for path,expected in manifest['sourceFiles'].items())
manifest['coreJarCurrentSourceDifferences']=[path for path,expected in json.loads((CORE/'manifest.json').read_text())['sources_sha256'].items() if digest(ROOT/path)!=expected]
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n')
print(r.stdout+r.stderr);print('sources unchanged',manifest['currentSourceHashesMatch'])
sys.exit(r.returncode if manifest['currentSourceHashesMatch'] else 3)

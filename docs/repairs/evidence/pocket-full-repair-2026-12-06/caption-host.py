# Caption integration host reproduction.
# Requires publisher-verified cached jars named in this file; no network/download path.
# Set POCKET_HOST_TOOLS to their directory and POCKET_HOST_WORKSPACE to a scratch output path.
# Optional POCKET_HOST_REPOSITORY overrides the repository root.
# POCKET_BEHAVIOR_CONTROL=1 restores the three defective behaviors in scratch copies.
# Every control must compile; its nonzero JUnit result is expected regression evidence.
# Uses whole production files where possible; explicit boundary ports are recorded in receipt.json.
from pathlib import Path
import subprocess,sys,json,hashlib,os,tempfile

ROOT=Path(os.environ.get('POCKET_HOST_REPOSITORY', str(Path(__file__).resolve().parents[4])))
HERE=Path(os.environ.get('POCKET_HOST_WORKSPACE', tempfile.mkdtemp(prefix='pocket-caption-host-')))
HERE.mkdir(parents=True,exist_ok=True)
JARS=Path(os.environ['POCKET_HOST_TOOLS'])
CONTROL=os.environ.get('POCKET_BEHAVIOR_CONTROL')=='1'
SRC=ROOT/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice'
TEST=ROOT/'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice'
OUT=Path(__import__('os').environ.get('POCKET_HOST_CLASSES', str(HERE/'classes')))
OUT.mkdir(exist_ok=True)
contract=(SRC/'VoicePhraseEngine.kt').read_text().split('internal interface VoicePhraseEngineFactory')[0]
(HERE/'VoicePhraseEngine.kt').write_text(contract)
(HERE/'VoiceLanguageIdentity.kt').write_text((SRC/'VoiceLanguageIdentity.kt').read_text().split('/** Catalog availability')[0])
session=(SRC/'VoiceSession.kt').read_text()
(HERE/'VoiceState.kt').write_text('package dev.chungjungsoo.gptmobile.data.voice\n'+session[session.index('enum class VoicePhase'):session.index('internal enum class VoiceMicrophoneAction')]+'\nclass VoiceRecognitionTranscript\nclass VoiceRecognitionLanguage\n')
(HERE/'NativeStubs.kt').write_text('''package dev.melo.kokoro
class KokoroFrontend { class EncodedPhrase }
class TimedKokoro {
    class Progress(val stage:String="READY",val attemptId:Long=0,val stageSequence:Long=0,val stageElapsedMs:Long=0,val attemptElapsedMs:Long=0,val cancellationRequested:Boolean=false,val active:Boolean=false)
    fun progress(): Progress? = null
}
''')
(HERE/'BoundaryStubs.kt').write_text('''package dev.chungjungsoo.gptmobile.data.voice
import java.io.File
enum class VoiceSpeechStage { READY }
enum class VoicePauseDuration(val label:String,val maxQuietMs:Int?) { NATURAL("Natural",null), SHORT("Short",140), MINIMAL("Minimal",70) }
data class VoiceSpeechExecutionEvidence(val discoverySummary:String? = null)
object KokoroModelPack { const val GB_LEXICON="gb"; const val US_LEXICON="us" }
class PocketCaptionModelStore {
 class ModelLease(val directory:File,val release:()->Unit = {}) : AutoCloseable { override fun close()=release() }
 fun acquire():ModelLease? = null
 fun admitAlignment(resident:Boolean):Boolean = true
 companion object { const val IMPLEMENTATION_ID="fixture"; const val MODEL_SHA256="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" }
}
class PocketForcedAlignmentModelStore {
 class ModelLease(val directory:File,val release:()->Unit = {}) : AutoCloseable { override fun close()=release() }
 fun acquire():ModelLease? = null
 companion object { const val MODEL_FILE="fixture.onnx"; const val TOKENS_FILE="tokens.txt"
 fun supportsLanguage(tag:String):Boolean = tag.substringBefore('-').lowercase() in setOf("en","fr","de","es","it","pt","nl") }
}
''')
(HERE/'MoonshineStubs.kt').write_text('''package ai.moonshine.voice
class TranscriberOption(val key:String,val value:String)
class Word(val word:String?=null,val start:Float=0f,val end:Float=0f)
class Line(val text:String?=null,val isComplete:Boolean=false,val words:List<Word>?=null)
class Transcript(val lines:List<Line> = emptyList())
object JNI {
 const val MOONSHINE_MODEL_ARCH_TINY_STREAMING=1
 fun ensureLibraryLoaded()=Unit
 fun moonshineLoadTranscriberFromFiles(path:String,arch:Int,options:Array<TranscriberOption>)=-1
 fun moonshineTranscribeWithoutStreaming(model:Int,samples:FloatArray,rate:Int,flags:Int):Transcript?=null
 fun moonshineFreeTranscriber(model:Int)=Unit
}
''')
subprocess.run(['java','com.sun.tools.javac.Main','-d',str(OUT),str(ROOT/'local-kokoro-runtime/src/main/java/dev/melo/kokoro/PocketForcedAlignment.java')],check=True)
production=['PocketCaptionTiming','PocketCaptionWindow','PocketCaptionCapture','PocketCaptionWorker','PocketCaptionAligner','PocketCaptionVoicePhraseEngine','PocketCaptionNativeGate','PocketForcedCaptionSource','PocketForcedCaptionAligner','PocketCaptionReplay','VoiceStreamFrames','VoiceStreamPause','VoiceIncrementalTextMap','VoicePcmCaptions','MediaPipeKokoroBucket','KokoroPcmBatches','PocketSynthesisTimingAdapter']
production += ['VoiceCompletedReplayInput','VoiceReplyTextQueue','VoiceStreamingPhrasePlan','VoicePronunciationOverrides','VoicePhraseBoundaries','LocalizedVoiceReadings','VoicePronunciationLocales','VoicePortugueseProfile','VoiceCpuCalibrationProtocol','VoiceCpuSchedulingPolicy','KokoroVoice','VoiceSpeechJoinTracker']
optional=['VoiceLiveCaptionHealth','VoiceCaptionPhraseMap']
production += [s for s in optional if (SRC/(s+'.kt')).exists()]
production += ['ReasoningTagScanner','VoiceCaptionTiming', 'VoicePlaybackClock', 'VoicePlaybackDrain', 'VoiceSpeechText', 'PocketCaptionWorkState', 'PocketCaptionNeighborhood', 'PocketCaptionWindow', 'VoiceNativeEngineGate']
production = list(dict.fromkeys(s for s in production if (SRC/(s+'.kt')).exists()))
tests=['PocketCaptionAvailabilityTest','VoiceCaptionTimingTest','PocketCaptionCompletionTest','VoiceCompletedReplayInputTest','VoiceReplyTextQueueTest','PocketCaptionCaptureTest','PocketCaptionRecoveryTest','PocketCaptionWorkerTest','PocketCaptionNativeGateTest','PocketCaptionVoicePhraseEngineTest','PocketCaptionTimingTest','PocketForcedCaptionSourceTest','PocketForcedCaptionAlignerTest','PocketPcmReplayTest','PocketSynthesisTimingAdapterTest','VoiceStreamPauseTest','VoiceLiveCaptionHealthTest','VoiceCaptionPhraseMapTest']
tests=[s for s in tests if (TEST/(s+'.kt')).exists()]
import xml.etree.ElementTree as ET
jars=[JARS/n for n in ['kotlin-compiler-embeddable-2.4.20.jar','kotlin-script-runtime-2.4.20.jar','kotlin-stdlib-2.4.20.jar','kotlinx-coroutines-core-jvm-1.11.0.jar','kotlinx-serialization-core-jvm-1.11.0.jar','kotlinx-serialization-json-jvm-1.11.0.jar','junit-4.13.2.jar','hamcrest-core-1.3.jar']]
jars.append(JARS/'annotations-13.0.jar')
metadata=ET.parse(ROOT/'gradle/verification-metadata.xml')
toolchain={}
for jar in jars:
 digest=hashlib.sha256(jar.read_bytes()).hexdigest()
 approved={node.attrib['value'] for artifact in metadata.findall('.//{*}artifact') if artifact.attrib.get('name')==jar.name for node in artifact.findall('{*}sha256')}
 assert digest in approved, 'Unverified cached jar: '+jar.name
 toolchain[jar.name]=digest
cp=':'.join(map(str,jars))+':'+str(OUT)
UI=ROOT/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice'
UITEST=ROOT/'app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice'
sources=[str(SRC/(s+'.kt')) for s in production]+[str(TEST/(s+'.kt')) for s in tests]+[str(p) for p in HERE.glob('*.kt')]+[str(ROOT/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/privacy/ConversationPrivacyContext.kt'),str(ROOT/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/BackgroundPreparationSignal.kt')]
sources += [str(p) for p in [UI/'VoiceCaption.kt', UITEST/'VoiceCaptionTest.kt', UI/'VoiceCaptionPhraseMap.kt', UITEST/'VoiceCaptionPhraseMapTest.kt'] if p.exists()]
controls={}
if CONTROL:
    folder=HERE/'pre-fix-control'
    folder.mkdir(exist_ok=True)
    revisions={
        'VoiceCaptionTiming.kt': ('cueProvenance != VoiceWordCueProvenance.SYNTHESIS_SEGMENT\n', 'cueProvenance != VoiceWordCueProvenance.SYNTHESIS_SEGMENT &&\n        !(acousticWordTimingSelected && cueProvenance == VoiceWordCueProvenance.ESTIMATED)\n'),
        'PocketCaptionVoicePhraseEngine.kt': ('val fallback = if (text != null && !sourceWordTiming && needsCaptionMetadata)', 'val fallback = if (text != null && enabled && (phraseClock && onCaptionUpdate != null || !sourceWordTiming))'),
        'PocketCaptionWorker.kt': ('if (request.retryAfterSpeechYield &&', 'if (false && request.retryAfterSpeechYield &&')
    }
    for name,(before_control,after_control) in revisions.items():
        original=(SRC/name).read_text()
        assert original.count(before_control)==1, 'Control source changed: '+name
        changed=original.replace(before_control,after_control)
        (folder/name).write_text(changed)
        controls[name]=hashlib.sha256(changed.encode()).hexdigest()
    sources=[str(folder/Path(p).name) if str(Path(p).parent)==str(SRC) and Path(p).name in controls else p for p in sources]
cmd=['java','-Xmx640m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(OUT),*sources]
before={str(Path(p).relative_to(ROOT)):hashlib.sha256(Path(p).read_bytes()).hexdigest() for p in sources if Path(p).is_relative_to(ROOT)}
compiled=subprocess.run(cmd,text=True,capture_output=True)
(HERE/'compile.log').write_text(compiled.stdout+compiled.stderr)
print('compile exit',compiled.returncode,flush=True)
if compiled.returncode:
 print((compiled.stdout+compiled.stderr)[-18000:]);raise SystemExit(compiled.returncode)
selected=sys.argv[1:] or tests+['dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceCaptionTest']
test_run=subprocess.run(['java','-Xmx256m','-cp',cp,'org.junit.runner.JUnitCore',*[(s if '.' in s else 'dev.chungjungsoo.gptmobile.data.voice.'+s) for s in selected]],capture_output=True,text=True)
print(test_run.stdout+test_run.stderr,flush=True)
(HERE/'tests.log').write_text(test_run.stdout+test_run.stderr)
changed=[p for p,digest in before.items() if hashlib.sha256((ROOT/p).read_bytes()).hexdigest()!=digest]
receipt={'scope':'Whole current Kotlin Pocket capture, worker, native gate, source/aligner, wrapper, replay, frame map, caption queue, pause/clock, privacy, speech text and VoiceCaption reader with focused tests; exact VoicePhraseEngine, language and VoiceState excerpts. Android model-store acquisition and Moonshine/JNI loading defaults are explicit unexercised ports; recognition fields in the state excerpt are boundary types. Controlled native API callbacks test ownership and validation only. No real CTC inference, full Android build, AudioTrack execution or physical-device synchronization claim.', 'tests':selected,'test_exit':test_run.returncode,'output':test_run.stdout,'source_sha256':before,'source_mismatches':changed,'harness_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(), 'toolchain_sha256':toolchain, 'verification_metadata_sha256':hashlib.sha256((ROOT/'gradle/verification-metadata.xml').read_bytes()).hexdigest(), 'excerpt_origins':{name:hashlib.sha256((SRC/name).read_bytes()).hexdigest() for name in ['VoicePhraseEngine.kt','VoiceLanguageIdentity.kt']}, 'stub_sha256':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in HERE.glob('*.kt')}, 'control_behavior_sha256':controls, 'voice_state_origin_sha256':hashlib.sha256((SRC/'VoiceSession.kt').read_bytes()).hexdigest(), 'worktree_head':subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip()}
(HERE/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
if test_run.returncode or changed: raise SystemExit(test_run.returncode or 1)

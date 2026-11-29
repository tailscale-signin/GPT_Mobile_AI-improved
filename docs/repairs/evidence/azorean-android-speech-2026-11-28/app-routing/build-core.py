from pathlib import Path
import argparse
import ast
import hashlib
import json
import re
import shutil
import subprocess
import sys
import zipfile

ROOT = Path('/workspace/scratch/c2fba99f511e/azorean-bridge')
PRIOR_VALIDATION = Path('/workspace/scratch/69634ea7e93f/validation')
VALIDATION = ROOT.parent / 'validation' / 'app-routing'
CACHE = Path('/workspace/scratch/a172372ea80c/validation')
DEPS = CACHE / 'deps'
parser = argparse.ArgumentParser()
parser.add_argument('--ref')
parser.add_argument('--out', default='core-session')
args = parser.parse_args()
OUT = VALIDATION / args.out
OUT.mkdir(parents=True, exist_ok=True)
SOURCES = OUT / 'sources'
SOURCES.mkdir(exist_ok=True)

# Reuse only the documented unrelated DTO ports from the earlier repository
# harness. Actual recognition, gate, capture, diagnostics and session sources
# below are always the whole, current immutable snapshot.
prior = ast.parse((ROOT / 'docs/repairs/evidence/bidirectional-voice-translation/core/build.py').read_text())
ports = {}
for node in prior.body:
    if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'stubs' for t in node.targets):
        ports = ast.literal_eval(node.value)
ports.pop('VoiceDiagnosticPorts.kt')
ports['ReportingPorts.kt'] = '''package dev.chungjungsoo.gptmobile.data.diagnostics
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.MutableStateFlow
object IssueReportCodes { fun known(code: String?): String? = code }
enum class ReportFeature { VOICE }
object AppLogRecorder {
    val privateSessionActive = false
    fun record(tag: String, message: String, level: String) = Unit
    fun checkpoint(tag: String, message: String) = Unit
    fun recordEvent(tag: String, event: String, fields: Map<String, Any?>) = Unit
}
fun structuredDiagnosticEventMessage(event: String, fields: Map<String, Any?>): String = event
object LocalDiagnosticsPolicy { var enabled = false }
data class IssueReportDiagnostics(val values: Map<String, JsonElement>) {
    companion object {
        fun fromFields(source: String, fields: Map<String, Any?>, time: Long): IssueReportDiagnostics? =
            fields.takeIf { it.isNotEmpty() }?.let { IssueReportDiagnostics(it.mapValues { (_, value) -> when(value) {
                is Boolean -> JsonPrimitive(value); is Number -> JsonPrimitive(value); else -> JsonPrimitive(value?.toString())
            } }) }
    }
}
class IssueReportContext(val diagnostics: IssueReportDiagnostics? = null) {
    companion object {
        fun identifierHash(namespace: String, value: String?): String = "host-reporting-port"
        fun exceptionFingerprint(cause: Throwable): String = "host-exception-port"
        fun fromFields(source: String, fields: Map<String, Any?>) = IssueReportContext(IssueReportDiagnostics.fromFields(source, fields, 0))
    }
}
object IssueReportIncidentCapsule {
    fun fieldsFor(area: String): Set<String> = emptySet()
    fun fields(feature: ReportFeature, source: String, code: String, fields: Map<String, Any?>) = fields
}
object ReportDiagnosticSnapshots { fun retain(snapshot: IssueReportDiagnostics) = Unit }
object IssueReportIncidents {
    val privateSession = MutableStateFlow(false)
    fun failureFromOrigin(feature: ReportFeature, code: String, error: Throwable?, fields: Map<String, Any?>, source: String, valid: () -> Boolean) = Unit
}
'''
ports['PrivacyPort.kt'] = '''package dev.chungjungsoo.gptmobile.data.privacy
object PrivacyModeStore { fun requireUnprotectedTransport() { check(ConversationPrivacyContext.currentOrNull()?.enabled != true) } }
'''
ports['NativePorts.kt'] = '''package dev.chungjungsoo.gptmobile.data.voice
import android.content.Context
import java.io.File
class VoiceSpeechExecutionEvidence
enum class VoiceWordCueProvenance { NATIVE_DURATION, ESTIMATED, ASR_ALIGNMENT }
internal data class VoiceThinkingCue(val text: String, val lookup: Boolean = false)
internal typealias SpokenRangeObserver = (Int, String, IntRange) -> Unit
internal interface VoicePhraseEngineFactory
internal object TimedKokoroPhraseEngineFactory : VoicePhraseEngineFactory
internal object KokoroModelPack { const val US_LEXICON = "lexicon-us-en.txt"; const val GB_LEXICON = "lexicon-gb-en.txt" }
internal class MoonshineStreamDecoder : LocalSpeechDecoder {
    override fun start(directory: File, events: (LocalSpeechEvent) -> Unit) { error("Native decoder is excluded from host tests") }
    override fun accept(samples: FloatArray) { error("Native decoder is excluded from host tests") }
    override fun finish() { error("Native decoder is excluded from host tests") }
    override fun close() = Unit
    companion object { fun forModel(model: VoiceRecognitionModel) = MoonshineStreamDecoder() }
}
internal class SherpaNativeSpeechDecoder(context: Context, pack: VoiceRecognitionModelPack, compute: VoiceRecognitionCompute, cache: File, threads: Int) : LocalSpeechDecoder by MoonshineStreamDecoder()
internal class VoiceRecognitionRuntimeException(val code: String, message: String, cause: Throwable? = null) : RuntimeException(message, cause)
internal object VoiceRecognitionMemoryPolicy {
    fun requireCapacity(context: Context, pack: VoiceRecognitionModelPack): Unit = error("Production native memory admission and factory are outside this host fixture")
}
internal object VoiceRecognitionCpuCalibration { fun recommendedThreads(context: Context, pack: VoiceRecognitionModelPack): Int? = null }
'''

names = '''VoiceSession VoiceSpeechBuffer VoiceSpeechText ReasoningTagScanner VoiceSpokenLead
VoicePhraseBoundaries VoicePronunciationOverrides VoicePronunciationLocales LocalizedVoiceReadings VoiceCaptionTiming
VoicePresentationSignals VoicePlaybackFailure VoiceCaptureFailure AndroidRecognitionFailure VoiceTurnAdmission
VoiceSynthesisFeedback VoiceStreamDeliveryCadence KokoroPcmBatches VoiceCpuSchedulingPolicy VoicePerformanceHistory
VoiceReplyFailureDiagnostics VoiceAdmissionFailureDiagnostics VoiceSpeechJoinTracker VoicePluginAudio VoiceRecognitionInput
VoiceRecognitionBackend KokoroVoice VoiceListeningPolicy VoiceCaptureFeedback VoiceTranslationPair VoiceResponsePolicy
VoiceTranslationSource SpeechLanguages MediaPipeSpeechVoices MediaPipeSpeechCatalog VoiceMessagePlayback VoiceTranslationPlaybackPolicy
RecognitionStartGate AndroidVoiceAudio AndroidRecognitionService SpeechEngineState VoiceMicrophoneLease
MoonshineVoiceRecognizer VoiceNativeEngineGate VoiceRecognitionRetirement VoiceRecognitionConfiguration
VoiceRecognitionTranscript VoiceRecognitionModel VoiceRecognitionModelCatalog LocalVoiceModelStore RecognitionModelStore
VoiceInstallObservation VoiceInterruptionMonitor VoiceDiagnosticTrace KokoroSpeechText KokoroPhrasePlan'''.split()
prefix = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
paths = [prefix + 'data/voice/' + n + '.kt' for n in names]
paths += [prefix + 'presentation/ui/voice/VoiceCaption.kt', prefix + 'data/privacy/ConversationPrivacyContext.kt', prefix + 'data/diagnostics/VoiceExecutionDiagnostics.kt']
names_extra = ['PortugueseSpeechCatalog', 'VoicePortuguesePlayback', 'VoiceLanguageIdentity', 'VoicePortugueseProfile', 'VoicePreferenceWriter', 'VoiceSpeechBackend', 'PocketCompiledSpeechCatalog', 'MediaPipeKokoroBucket', 'KokoroModelPack', 'KokoroModelVariant', 'VoicePronunciationTransfer', 'VoicePluginInstall', 'VoiceInstallPlan', 'VoiceInstallSequence', 'VoiceSpeechVolume', 'VoiceRecognitionDefaults', 'PocketForcedAlignmentModelStore']
paths += [prefix + 'data/voice/' + n + '.kt' for n in names_extra]
paths += [prefix + 'presentation/ui/voice/' + n + '.kt' for n in ['VoiceSetupPreset', 'VoiceSetupPlan', 'VoiceSetupCoordinator', 'VoicePreferenceStore', 'VoiceBackendPreferenceStore', 'VoicePreferencesViewModel', 'VoiceTuningPreferences']]
ports['NativePorts.kt'] = ports['NativePorts.kt'].replace('internal object KokoroModelPack { const val US_LEXICON = \"lexicon-us-en.txt\"; const val GB_LEXICON = \"lexicon-gb-en.txt\" }', '')
ports['HiltPort.kt'] = 'package dagger.hilt.android.lifecycle\nannotation class HiltViewModel\n'
ports['ContextAnnotationPort.kt'] = 'package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n'
ports['ResourcePort.kt'] = '''package dev.chungjungsoo.gptmobile
object R { object drawable { const val ic_ai_notification: Int = android.R.drawable.stat_sys_download } }
'''
tests = ['VoicePreferenceStoreTest', 'VoiceRecognitionTranslationPreferenceTest', 'VoicePortuguesePreferenceTest', 'VoiceTuningPreferencesTest']
core_tests = ['VoicePortuguesePlaybackTest', 'VoiceConversationListeningTest', 'VoiceDraftPreparationTest', 'VoiceContinuousListeningTest', 'VoiceSessionAdmissionRecoveryTest', 'VoiceSessionTest', 'VoiceMessagePlaybackTest', 'VoiceTranslationPairTest', 'VoiceTranslationPlaybackPolicyTest', 'VoiceTranslationSourceTest', 'VoicePortugueseProfileTest', 'VoicePronunciationTransferTest', 'SpeechLanguagesTest']
test_paths = ['app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/' + n + '.kt' for n in tests]
test_paths += [prefix.replace('main','test')+'data/voice/'+n+'.kt' for n in core_tests]
paths += [prefix+'data/localruntime/QualcommSocSupport.kt', prefix+'presentation/ui/voice/VoiceTuningConfiguration.kt']
ports['QnnRuntimePort.kt'] = '''package dev.chungjungsoo.gptmobile.data.localruntime
import android.content.Context
object QnnEnvironment {
    data class Status(val prerequisitesReady: Boolean = false, val libraryDigestStatus: String = "NOT_EXECUTED")
    fun prepareForExecution(context: Context): Status = error("Physical QNN runtime is outside host preference tests; injected readiness predicates are exercised")
}
'''

manifest = {'intake_sha': subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip(), 'ref': args.ref or 'working-tree snapshots', 'sources_sha256':{}, 'ports_sha256':{}, 'extractions':[],
    'scope': 'Whole current recognition gate, AndroidVoiceAudio, Moonshine capture, controller, plugin, session, transcript, diagnostic trace and model-store sources with full named JUnit classes. Android framework is Robolectric, SpeechRecognizer is Mockito, local capture/decoder injected by repository tests. Unrelated report sinks and DTOs, JNI factories and memory/calibration entry points are explicit host ports; actual native memory/factory entry fails closed and is never executed. Full current DeferredKokoroOutput class is extracted from the unrelated AudioTrack/JNI file for existing plugin cases. No physical microphone, acoustic, GPU/NPU, thermal/battery or full Android build qualification.'}
manifest['scope'] = 'Focused Portuguese locale, regional profile, direct translation, replay identity, pronunciation migration, preference and admitted text-only session lifecycle regressions with whole production sources. Also compiles whole current preference stores, setup preset/coordinator/ViewModel, voice model catalogs/configuration/stores, durable installer/worker/service/plan/sequence and Android speech output, with complete named preference/plan/ownership/platform tests and selected current plugin volume/meter-routing cases. Real SharedPreferences, WorkManager types and JobScheduler via Robolectric; WorkManager scheduling mocked only by repository test cases. Local asset sequence tests use injected fixture bytes, never production downloads. QNN runtime preparation, native decoder/model admission/report sinks, injector annotations and notification resource ID are explicit ports; policy tests inject readiness while physical runtime port fails closed. No Compose, real production downloads, native execution, physical audio or full Android APK qualification.'
main_inputs=[]
test_inputs=[]
def source(path):
    data = subprocess.check_output(['git','show',args.ref+':'+path],cwd=ROOT) if args.ref else (ROOT/path).read_bytes()
    manifest['sources_sha256'][path]=hashlib.sha256(data).hexdigest()
    return data
for i,path in enumerate(paths+test_paths):
    dest=SOURCES/(str(i)+'-'+Path(path).name)
    dest.write_bytes(source(path))
    (main_inputs if i<len(paths) else test_inputs).append(dest)
raw=source(prefix+'data/voice/KokoroVoiceOutput.kt').decode()
start=raw.index('internal class DeferredKokoroOutput(')
body=raw.index('{',start)
level=1
end=body+1
while level:
    level += (raw[end]=='{')-(raw[end]=='}')
    end += 1
extracted='package dev.chungjungsoo.gptmobile.data.voice\n\n'+raw[start:end]+'\n'
ports['DeferredKokoroOutput.kt']=extracted
manifest['extractions'].append({'path':prefix+'data/voice/KokoroVoiceOutput.kt','declaration':'entire DeferredKokoroOutput class','sha256':hashlib.sha256(extracted.encode()).hexdigest()})
# Exact, unchanged small routing/store entry helpers from otherwise unrelated controllers.
raw = source(prefix + 'presentation/ui/voice/VoiceBackendViewModel.kt').decode()
a = raw.index('internal fun VoiceSpeechBackend.streamingEngine()')
b = raw.index('\n}', a) + 2
helper = 'package dev.chungjungsoo.gptmobile.presentation.ui.voice\nimport dev.chungjungsoo.gptmobile.data.voice.*\n' + raw[a:b] + '\n'
ports['BackendRoute.kt'] = helper
manifest['extractions'].append({'path':prefix + 'presentation/ui/voice/VoiceBackendViewModel.kt','declaration':'whole streamingEngine extension','sha256':hashlib.sha256(helper.encode()).hexdigest()})
raw = source(prefix + 'data/voice/MediaPipeSpeechModelStore.kt').decode()
a = raw.index('internal fun MediaPipeSpeechModel.localStore(')
helper = 'package dev.chungjungsoo.gptmobile.data.voice\nimport java.io.File\n' + raw[a:]
ports['StreamingStore.kt'] = helper
manifest['extractions'].append({'path':prefix + 'data/voice/MediaPipeSpeechModelStore.kt','declaration':'whole localStore extension','sha256':hashlib.sha256(helper.encode()).hexdigest()})
raw = source(prefix + 'data/voice/VoicePhraseEngine.kt').decode()
helper = 'package dev.chungjungsoo.gptmobile.data.voice\n' + next(line for line in raw.splitlines() if line.startswith('internal const val VOICE_PCM_SAMPLE_RATE')) + '\n'
ports['VoicePcmSampleRate.kt'] = helper
manifest['extractions'].append({'path':prefix + 'data/voice/VoicePhraseEngine.kt','declaration':'exact PCM sample-rate constant','sha256':hashlib.sha256(helper.encode()).hexdigest()})
raw = source(prefix + 'data/voice/MediaPipeSpeechTask.kt').decode()
helper = 'package dev.chungjungsoo.gptmobile.data.voice\nimport com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions\n' + next(line for line in raw.splitlines() if line.startswith('internal fun streamSynthesisOptions(')) + '\n'
ports['StreamSynthesisOptions.kt'] = helper
manifest['extractions'].append({'path':prefix + 'data/voice/MediaPipeSpeechTask.kt','declaration':'exact streamSynthesisOptions helper','sha256':hashlib.sha256(helper.encode()).hexdigest()})
for name,data in ports.items():
    dest=SOURCES/name
    dest.write_text(data)
    manifest['ports_sha256'][name]=hashlib.sha256(data.encode()).hexdigest()
    main_inputs.append(dest)

aar_jars = OUT/'aar-jars'
aar_jars.mkdir(exist_ok=True)
for aar in DEPS.glob('*.aar'):
    with zipfile.ZipFile(aar) as archive:
        if 'classes.jar' in archive.namelist():
            (aar_jars/(aar.stem+'.jar')).write_bytes(archive.read('classes.jar'))
classpath = str(DEPS/'commons-compress-1.28.0.jar') + ':' + str(DEPS/'conscrypt-openjdk-uber-2.6.2.jar') + ':' + (PRIOR_VALIDATION/'voice-setup-ui/classpath.txt').read_text().strip() + ':' + ':'.join(str(x) for x in sorted(aar_jars.glob('*.jar')))
resource_dir = PRIOR_VALIDATION / 'voice-setup-ui'
manifest['android_resources'] = {str(p.relative_to(PRIOR_VALIDATION)):hashlib.sha256(p.read_bytes()).hexdigest() for p in [resource_dir/'resources.apk', resource_dir/'AndroidManifest.xml', resource_dir/'test-config/com/android/tools/test_config.properties', resource_dir/'aar-manifest.json'] if p.exists()}
production=OUT/'production.jar'
testjar=OUT/'tests.jar'
compiler=['java','-Xmx512m','-XX:MaxMetaspaceSize=256m','-cp',str(DEPS/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-Xplugin='+str(DEPS/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar')]
(OUT/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n')
for phase,inputs,dest,cp,extra in [('production',main_inputs,production,classpath,[]),('tests',test_inputs,testjar,str(production)+':'+classpath,['-Xfriend-paths='+str(production)])]:
    r=subprocess.run(compiler+['-module-name','voice_setup_'+phase,'-classpath',cp,*extra,'-d',str(dest),*map(str,inputs)],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
    (OUT/(phase+'-compile.log')).write_text(r.stdout)
    print(phase,'compile',r.returncode,flush=True)
    print(r.stdout[-25000:],flush=True)
    if r.returncode: raise SystemExit(r.returncode)
selected = ['dev.chungjungsoo.gptmobile.presentation.ui.voice.'+name for name in tests] + ['dev.chungjungsoo.gptmobile.data.voice.'+name for name in core_tests]
(OUT/'runner').mkdir(exist_ok=True)
runner_source = OUT/'SelectedTestRunner.java'
runner_source.write_text('''import org.junit.runner.*;
public class SelectedTestRunner {
  public static void main(String[] args) throws Exception {
    int tests = 0, failures = 0;
    JUnitCore core = new JUnitCore();
    core.addListener(new org.junit.internal.TextListener(System.out));
    for (String name : args) {
      String[] parts = name.split("#", 2);
      Request request = parts.length == 2 ? Request.method(Class.forName(parts[0]), parts[1]) : Request.aClass(Class.forName(parts[0]));
      System.out.println("Running " + name);
      Result result = core.run(request);
      tests += result.getRunCount(); failures += result.getFailureCount();
    }
    System.out.println("TOTAL tests="+tests+" failures="+failures);
    System.exit(failures == 0 ? 0 : 1);
  }
}
''')
subprocess.run(['java','-m','jdk.compiler/com.sun.tools.javac.Main','-cp',classpath,'-d',str(OUT/'runner'),str(runner_source)],check=True)
command=['java','-ea','-Xmx512m','-javaagent:'+str(DEPS/'mockito-core-5.24.0.jar'),'-javaagent:'+str(DEPS/'byte-buddy-agent-1.17.7.jar'),'-Drobolectric.offline=true','-Drobolectric.dependency.dir='+str(CACHE/'robolectric'),'-cp',str(OUT/'runner')+':'+str(resource_dir/'test-config')+':'+str(testjar)+':'+str(production)+':'+str(resource_dir/'resource-classes')+':'+classpath,'SelectedTestRunner',*selected]
r=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
(OUT/'junit.log').write_text(r.stdout)
print('junit',r.returncode,flush=True)
print(r.stdout,flush=True)
(OUT/'qualification.json').write_text(json.dumps({'compile_exit':0,'junit_exit':r.returncode,'selected_tests':selected,'manifest_sha256':hashlib.sha256((OUT/'manifest.json').read_bytes()).hexdigest(),'full_android_qualification':False,'physical_qualification':False},indent=2)+'\n')
raise SystemExit(r.returncode)

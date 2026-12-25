from pathlib import Path
import ast, argparse, hashlib, json, subprocess, xml.etree.ElementTree as ET
parser=argparse.ArgumentParser(description='Compile the production capture/lease/recovery owners and current behavior regressions; Android AudioRecord remains a throwing boundary port')
parser.add_argument('--repository', type=Path, default=next((p for p in Path(__file__).resolve().parents if (p/'AGENTS.md').is_file()), None))
parser.add_argument('--tools', type=Path, required=True)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--extra-jar', type=Path, action='append', default=[])
parser.add_argument('--baseline', help='Use this committed production implementation against current regression tests')
args=parser.parse_args()
root=args.repository
if root is None: parser.error('--repository is required outside the repository')
out=args.output
out.mkdir(parents=True, exist_ok=True)
src=out/'sources';src.mkdir(exist_ok=True)
for p in src.glob('*.kt'):p.unlink()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes={}; slices={}; ports={}
def read(path):
 s=subprocess.check_output(['git','show',args.baseline+':'+path],cwd=root).decode() if args.baseline and path==base+'voice/MoonshineVoiceRecognizer.kt' else (root/path).read_text();hashes[path]=hashlib.sha256(s.encode()).hexdigest();return s
def add(path,transform=None):
 s=read(path);t=transform(s) if transform else s
 (src/Path(path).name).write_text(t)
 if transform:slices[path]=hashlib.sha256(t.encode()).hexdigest()
def port(n,s):
 (src/n).write_text(s);ports[n]=hashlib.sha256(s.encode()).hexdigest()
# Entire production recognizer and its event/decoder/capture interfaces; Android AudioRecord adapter is outside this injected test boundary.
add(base+'voice/MoonshineVoiceRecognizer.kt',lambda s:'\n'.join(l for l in s[:s.index('/** Capture release is owned by the recording thread;')].splitlines() if not l.startswith('import android.media.'))+'\n')
for n in ['VoiceRecognitionInput','VoiceRecognitionTranscript','VoiceListeningPolicy','VoiceCaptureFailure','VoiceCaptureRecovery','VoiceMicrophoneLease','VoiceRecognitionRetirement','VoiceNativeEngineGate','VoiceInterruptionMonitor','VoiceCaptureFeedback','VoiceDiagnosticTrace','VoicePlaybackFailure','VoicePerformanceHistory','VoiceRecognitionModel']:
 add(base+'voice/'+n+'.kt')
add(base+'diagnostics/VoiceExecutionDiagnostics.kt')
add(base+'diagnostics/IncidentEpisodeDiagnostics.kt')
add(test+'diagnostics/IncidentEpisodeDiagnosticsTest.kt')
add(base+'diagnostics/BackgroundPreparationSignal.kt')
tests = ['MoonshineVoiceRecognizerTest', 'VoiceCaptureRecoveryTest', 'VoiceMicrophoneLeaseTest']
for name in tests: add(test+'voice/'+name+'.kt')
add(test+'diagnostics/VoiceExecutionDiagnosticsTest.kt')
s=read(base+'voice/VoiceSession.kt');a=s.index('    interface Listener {');b=s.index('    fun retryAfterMillis()',a)
port('VoiceListener.kt','package dev.chungjungsoo.gptmobile.data.voice\ninterface VoiceAudio {\n'+s[a:b]+'}\n'+next(l for l in s.splitlines() if l.startswith('enum class VoiceRecoveryAction'))+'\n'+next(l for l in s.splitlines() if l.startswith('enum class VoicePhase'))+'\n')
s=read(base+'voice/KokoroSpeechText.kt')
port('PronunciationFailure.kt','package dev.chungjungsoo.gptmobile.data.voice\n'+next(l for l in s.splitlines() if l.startswith('internal enum class KokoroPronunciationFailure'))+'\n')
port('MoonshineJniConstants.kt','package ai.moonshine.voice\nobject JNI { const val MOONSHINE_MODEL_ARCH_TINY_STREAMING = 1; const val MOONSHINE_MODEL_ARCH_SMALL_STREAMING = 2; const val MOONSHINE_MODEL_ARCH_MEDIUM_STREAMING = 3 }\n')
# Only unrelated report-storage and platform factories are ports. Native/capture factories throw if accidentally exercised.
tree=ast.parse((root/'docs/repairs/evidence/azorean-android-speech-2026-11-28/app-routing/build-core.py').read_text())
for n in tree.body:
 if isinstance(n,ast.Assign) and isinstance(n.targets[0],ast.Subscript) and isinstance(n.targets[0].value,ast.Name) and n.targets[0].value.id=='ports' and ast.literal_eval(n.targets[0].slice)=='ReportingPorts.kt':
  port('ReportingPorts.kt',ast.literal_eval(n.value))
port('Manifest.kt','package android\nobject Manifest { object permission { const val RECORD_AUDIO = "record_audio" } }\n')
port('Context.kt','''package android.content
open class Context {
 val applicationContext: Context get() = error("Android context outside host capture fixture")
 fun registerComponentCallbacks(callbacks: ComponentCallbacks2): Unit = error("Android callbacks outside host fixture")
 fun unregisterComponentCallbacks(callbacks: ComponentCallbacks2): Unit = error("Android callbacks outside host fixture")
}
interface ComponentCallbacks2 {
 fun onConfigurationChanged(newConfig: android.content.res.Configuration)
 fun onLowMemory()
 fun onTrimMemory(level: Int)
 companion object { const val TRIM_MEMORY_UI_HIDDEN = 20; const val TRIM_MEMORY_RUNNING_LOW = 10 }
}
''')
port('Configuration.kt','package android.content.res\nclass Configuration\n')
port('PackageManager.kt','package android.content.pm\nobject PackageManager { const val PERMISSION_GRANTED = 0 }\n')
port('ContextCompat.kt','package androidx.core.content\nobject ContextCompat { fun checkSelfPermission(context: android.content.Context, permission: String): Int = error("Permission port is not a real device") }\n')
port('Handler.kt','''package android.os
class Looper { companion object { fun getMainLooper(): Looper = error("Android looper outside host fixture") } }
class Handler(looper: Looper) {
 fun post(action: () -> Unit): Boolean = error("Android post outside host fixture")
 fun postDelayed(action: Runnable, delay: Long): Boolean = error("Android scheduler outside host fixture")
 fun removeCallbacks(action: Runnable): Unit = error("Android scheduler outside host fixture")
}
''')
port('AudioManager.kt','''package android.media
object AudioManager { const val MODE_NORMAL = 0; const val MODE_RINGTONE = 1; const val MODE_IN_CALL = 2; const val MODE_IN_COMMUNICATION = 3 }
''')
port('VoicePlatform.kt','''package dev.chungjungsoo.gptmobile.data.voice
import java.io.File
import android.content.Context
internal class LocalVoiceModelStore {
 fun acquireUse(): Boolean = error("Model-store port unexercised")
 fun modelDirectory(): File = error("Model-store port unexercised")
 fun releaseUse(): Unit = error("Model-store port unexercised")
 companion object { const val MODEL_NAME = "Local model"; fun supportsLanguage(tag: String): Boolean = java.util.Locale.forLanguageTag(tag).language == "en" }
}
internal class RecognitionModelStore {
 val model: RecognitionModel get() = error("Model-store port unexercised")
 fun acquireUse(): Boolean = error("Model-store port unexercised")
 fun modelDirectory(): File = error("Model-store port unexercised")
 fun releaseUse(): Unit = error("Model-store port unexercised")
}
internal class RecognitionModel {
 val title: String = "Unexercised model"
 fun supportsLanguage(tag: String): Boolean = error("Model-store port unexercised")
 fun supportsAutomaticLanguages(tags: List<String>): Boolean = error("Model-store port unexercised")
}
internal class MoonshineStreamDecoder : LocalSpeechDecoder {
 override fun start(directory: File, events: (LocalSpeechEvent)->Unit): Unit = error("JNI is outside injected fixture")
 override fun accept(samples: FloatArray): Unit = error("JNI is outside injected fixture")
 override fun finish(): Unit = error("JNI is outside injected fixture")
 override fun close(): Unit = error("JNI is outside injected fixture")
}
internal class AndroidVoiceCapture(context: Context, allowPlayback: Boolean = false, ownsCommunicationRoute: ()->Boolean = {false}) : LocalVoiceCapture {
 override fun start(): Unit = error("AudioRecord is outside injected fixture")
 override fun read(): FloatArray = error("AudioRecord is outside injected fixture")
 override fun stop(): Unit = error("AudioRecord is outside injected fixture")
 override fun close(): Unit = error("AudioRecord is outside injected fixture")
}
internal class VoiceRecognitionRuntimeException(val code: String, message: String, cause: Throwable? = null) : RuntimeException(message, cause)
''')
jars=[p for p in sorted(args.tools.glob('*.jar')) if not p.name.startswith('ktlint')]+args.extra_jar
checksums=ET.parse(root/'gradle/verification-metadata.xml').getroot()
allowed={}
for artifact in (n for n in checksums.iter() if n.tag.split('}')[-1]=='artifact'):
    allowed.setdefault(artifact.attrib['name'],set()).update(n.attrib['value'] for n in artifact if n.tag.split('}')[-1]=='sha256')
jar_hashes={}
for jar in jars:
    digest=hashlib.sha256(jar.read_bytes()).hexdigest()
    if digest not in allowed.get(jar.name,set()): raise SystemExit('Unverified dependency: '+jar.name)
    jar_hashes[jar.name]=digest
cp=':'.join(map(str,jars))
cmd=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt')))
r=subprocess.run(cmd,text=True,capture_output=True);(out/'compile.log').write_text(r.stdout+r.stderr)
if r.returncode:print(r.stdout+r.stderr);raise SystemExit(r.returncode)
t=subprocess.run(['java','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.voice.'+name for name in tests], 'dev.chungjungsoo.gptmobile.data.diagnostics.VoiceExecutionDiagnosticsTest', 'dev.chungjungsoo.gptmobile.data.diagnostics.IncidentEpisodeDiagnosticsTest'],text=True,capture_output=True);(out/'junit.log').write_text(t.stdout+t.stderr)
(out/'receipt.json').write_text(json.dumps({'baseline_revision':args.baseline,'dependency_sha256':jar_hashes,'source_sha256':hashes,'slices_sha256':slices,'ports_sha256':ports,'compile_exit':r.returncode,'test_exit':t.returncode,'scope':'Whole recognizer, native/capture interfaces, lease/retirement/diagnostics policy and complete test class. Android AudioRecord/model stores and report sinks are ports; physical device and APK unqualified.'},indent=2)+'\n')
print(t.stdout+t.stderr);raise SystemExit(t.returncode)

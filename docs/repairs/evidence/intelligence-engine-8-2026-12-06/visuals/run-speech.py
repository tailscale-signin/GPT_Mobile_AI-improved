"""Compile current speech projection/buffer helpers; no Android or playback engine execution."""
from pathlib import Path
import argparse,hashlib,json,subprocess,tempfile
p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--deps',type=Path,required=True);p.add_argument('--out',type=Path)
a=p.parse_args();repo=a.repo.resolve();deps=a.deps.resolve()
out=a.out.resolve() if a.out else Path(tempfile.mkdtemp(prefix='visual-speech-'));out.mkdir(parents=True,exist_ok=True);src=out/'sources';src.mkdir(exist_ok=True)
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/'
whole=[base+n+'.kt' for n in ['VoiceSpeechText','VoiceSpeechBuffer','ReasoningTagScanner','VoiceSpokenLead','VoicePhraseBoundaries','VoicePronunciationOverrides','LocalizedVoiceReadings','VoicePronunciationLocales','VoicePortugueseProfile']]+['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceSpeechTextTest.kt']
hashes={};slices=[]
def read(path):
 b=(repo/path).read_bytes();hashes[path]=hashlib.sha256(b).hexdigest();return b.decode()
for path in whole:(src/Path(path).name).write_text(read(path))
package='package dev.chungjungsoo.gptmobile.data.voice\n'
def part(path,name,project):
 text=project(read(path));(src/name).write_text(text);slices.append({'source':path,'compiled':name,'sha256':hashlib.sha256(text.encode()).hexdigest()})
part(base+'VoiceSession.kt','SpeechChunks.kt',lambda s:package+s[s.index('internal fun speechChunks('):])
part(base+'VoiceLanguageIdentity.kt','VoiceLanguageIdentity.kt',lambda s:s[:s.index('/** Catalog availability')])
part(base+'VoiceSynthesisFeedback.kt','SpeechFeedback.kt',lambda s:s[:s.index('/** Per-reply controller')]+"\ninternal object VoiceAdaptivePlayback {\n"+next(l for l in s.splitlines() if 'const val OPENING_WORDS' in l)+'\n}\n')
ports=package+'internal class VoiceSpeechExecutionEvidence\ninternal class VoiceLiveCaptionHealthSnapshot\n'
(src/'NativeMetadataPorts.kt').write_text(ports)
cp=':'.join(str(v) for v in deps.glob('*.jar') if not v.name.startswith('ktlint'))
cmd=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(out/'tests.jar'),*[str(v) for v in src.glob('*.kt')]]
c=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(c.stdout+c.stderr)
r={'scope':'Actual complete VoiceSpeechText, VoiceSpeechBuffer, reasoning/pronunciation/phrase helpers and complete VoiceSpeechTextTest. Exact source slices retain speechChunks from VoiceSession, locale identity, feedback DTO and opening-word constant. Two unused optional native metadata fields have type-only ports. No full VoiceSession, Android, lifecycle, playback engine, device or human-hearing qualification.','whole':whole,'slices':slices,'sources':hashes,'ports':{'NativeMetadataPorts.kt':hashlib.sha256(ports.encode()).hexdigest()},'compile_exit':c.returncode}
print('compile',c.returncode,c.stdout+c.stderr,flush=True)
if not c.returncode:
 t=subprocess.run(['java','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechTextTest'],capture_output=True,text=True)
 (out/'junit.log').write_text(t.stdout+t.stderr);r['test_exit']=t.returncode;print(t.stdout+t.stderr,flush=True)
(out/'receipt.json').write_text(json.dumps(r,indent=2)+'\n')
raise SystemExit(r.get('test_exit',c.returncode))

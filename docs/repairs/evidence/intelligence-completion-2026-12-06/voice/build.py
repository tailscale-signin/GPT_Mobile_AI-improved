"""Run the source-bound voice receipt suite with verified packaged boundary ports."""

from pathlib import Path
import argparse
import datetime
import hashlib
import json
import os
import re
import subprocess
import sys

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[5])
parser.add_argument('--deps', type=Path, required=True, help='Verified Kotlin 2.4.20, serialization, coroutines and JUnit JAR directory')
parser.add_argument('--out', type=Path, required=True, help='Fresh scratch output directory; historical receipts are not overwritten')
args = parser.parse_args()
repo, out, deps = args.repo.resolve(), args.out.resolve(), args.deps.resolve()
if out.is_relative_to(repo):
    raise SystemExit('Choose a scratch output directory outside the checkout')
out.mkdir(parents=True, exist_ok=True)
evidence = Path(__file__).resolve().parent
boundary_root = out / 'boundary-sources'
if boundary_root.exists() or (out / 'classes').exists():
    raise SystemExit('Choose a fresh output directory; previous boundary inputs/classes must not affect qualification')
materializer = evidence.parent / 'materialize_host_sources.py'
archive = evidence.parent / 'host-boundary-sources.json'
materialize_command = [sys.executable, str(materializer), str(boundary_root)]
materialized = subprocess.run(materialize_command, capture_output=True, text=True)
(out / 'materialize.log').write_text(materialized.stdout + materialized.stderr)
if materialized.returncode:
    raise SystemExit(materialized.stdout + materialized.stderr)
ports = sorted((boundary_root / 'voice/ports').glob('*.kt'))
expected_ports = {row['file']: row['sha256'] for row in json.loads(archive.read_text())['sources'] if row['file'].startswith('voice/ports/')}
port_hashes = {str(p.relative_to(boundary_root)): hashlib.sha256(p.read_bytes()).hexdigest() for p in ports}
if not ports or port_hashes != expected_ports:
    raise SystemExit('Materialized voice boundary inputs do not match their archive identities')
historical_receipt = evidence / 'receipt.json'
prior_merged_receipt = evidence / 'merged-rerun/receipt.json'
names=['VoiceSession','VoiceSpeechBuffer','VoiceSpeechText','ReasoningTagScanner','VoiceSpokenLead','VoicePhraseBoundaries','VoicePronunciationOverrides','LocalizedVoiceReadings','VoicePronunciationLocales','VoiceCaptionTiming','VoicePresentationSignals','VoicePlaybackFailure','VoiceCaptureFailure','AndroidRecognitionFailure','VoiceTurnAdmission','VoiceSynthesisFeedback','VoiceStreamDeliveryCadence','KokoroPcmBatches','VoiceCpuSchedulingPolicy','VoicePerformanceHistory','VoiceReplyFailureDiagnostics','VoiceAdmissionFailureDiagnostics','VoiceSpeechJoinTracker','VoicePluginAudio','VoiceRecognitionInput','VoiceRecognitionBackend','KokoroVoice','VoiceListeningPolicy','VoiceCaptureFeedback','VoiceTranslationPair','VoiceResponsePolicy','VoiceTranslationSource','SpeechLanguages','MediaPipeSpeechVoices','MediaPipeSpeechCatalog','VoiceMessagePlayback','VoiceTranslationPlaybackPolicy','VoiceRecognitionTranscript','VoiceLanguageIdentity','VoicePortugueseProfile','VoicePortuguesePlayback','VoicePlaybackReceipt','VoicePlaybackProgress','VoicePlaybackReceipts','VoiceMicrophoneLease','PocketPortugal','PortugueseSpeechCatalog','VoiceSpeechVolume']
root='app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
paths=[root+'data/voice/'+n+'.kt' for n in names]+[root+'data/conversation/ConversationSubject.kt',root+'data/database/entity/MessageV2.kt',root+'data/database/entity/AssistantTimelineItem.kt',root+'data/database/entity/CombinedFinalManifest.kt',root+'data/diagnostics/BackgroundPreparationSignal.kt']
tests=['VoicePlaybackReceiptTest','VoicePlaybackProgressTest','VoicePlaybackReceiptsTest','VoiceSessionPlaybackReceiptTest','VoiceSessionCaptionValidationTest']
paths+=['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/'+n+'.kt' for n in tests]
paths += [root+'data/context/'+n+'.kt' for n in ['ContextBuilder','CanonicalCombinedHistory','ProviderContextPolicy','ConversationTurn','ConversationContextCoverage']]+[root+'data/github/GitHubRequestMaterial.kt',root+'util/AssistantMessageUtils.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/VoicePlaybackContextTest.kt']
for p in paths:
 if not (repo/p).exists():raise SystemExit('Missing '+p)
jars=[str(x) for x in sorted(deps.glob('*.jar')) if not x.name.startswith('ktlint')];cp=os.pathsep.join(jars)
classes=out/'classes'
if classes.exists():
    raise SystemExit('Choose a fresh output directory; existing classes must not affect qualification')
classes.mkdir()
cmd=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(classes),*[str(x) for x in ports],*[str(repo/p) for p in paths]]
(out/'compile-command.json').write_text(json.dumps(cmd,indent=2)+'\n')
c=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(c.stdout+c.stderr)
print('compile',c.returncode,flush=True);print((c.stdout+c.stderr)[-18000:],flush=True)
receipt={'scope':'Full current VoiceSession, receipt/progress/revision helpers, ContextBuilder/canonical history and actual MessageV2/AssistantTimelineItem with boundary-only Android annotations and unrelated metadata/diagnostic/native ports restored from the verified archive. Port keys are archive-relative identities, not repository Kotlin source paths. No Room DAO, Compose, native inference, AudioTrack, actual device, service or human-hearing qualification.','recorded_at_utc':datetime.datetime.now(datetime.timezone.utc).isoformat(),'compile_exit':c.returncode,'sources':{p:hashlib.sha256((repo/p).read_bytes()).hexdigest() for p in paths},'ports':port_hashes,'harness':{str(p.relative_to(repo)):hashlib.sha256(p.read_bytes()).hexdigest() for p in (Path(__file__).resolve(),materializer,archive)},'dependencies':[{'sha256':hashlib.sha256(Path(p).read_bytes()).hexdigest(),'name':Path(p).name} for p in jars],'historical_receipt':{'path':str(historical_receipt.relative_to(repo)),'sha256':hashlib.sha256(historical_receipt.read_bytes()).hexdigest()},'prior_merged_receipt':{'path':str(prior_merged_receipt.relative_to(repo)),'sha256':hashlib.sha256(prior_merged_receipt.read_bytes()).hexdigest()},'materialize_command':materialize_command,'materialize_exit':materialized.returncode,'compile_command':cmd}
if not c.returncode:
 test_command=['java','-ea','-Xmx256m','-cp',str(classes)+os.pathsep+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.voice.'+n for n in tests],'dev.chungjungsoo.gptmobile.data.context.VoicePlaybackContextTest']
 t=subprocess.run(test_command,capture_output=True,text=True)
 test_output=t.stdout+t.stderr
 (out/'tests.log').write_text(test_output);print(test_output,flush=True);receipt['test_exit']=t.returncode
 receipt['test_command']=test_command
 receipt['junit']=test_output
 summary=re.search(r'OK \((\d+) tests?\)',test_output)
 receipt['passed_tests']=int(summary.group(1)) if summary and t.returncode==0 else None
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
raise SystemExit(receipt.get('test_exit',c.returncode))

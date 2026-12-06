from pathlib import Path
import subprocess,json,hashlib,sys,shutil
base=Path('/workspace/scratch/8d9a3890e6da');repo=base/'repo';out=base/'voice-receipts-host';deps=Path('/workspace/scratch/9c85f625932e/intake/hostdeps')
names=['VoiceSession','VoiceSpeechBuffer','VoiceSpeechText','ReasoningTagScanner','VoiceSpokenLead','VoicePhraseBoundaries','VoicePronunciationOverrides','LocalizedVoiceReadings','VoicePronunciationLocales','VoiceCaptionTiming','VoicePresentationSignals','VoicePlaybackFailure','VoiceCaptureFailure','AndroidRecognitionFailure','VoiceTurnAdmission','VoiceSynthesisFeedback','VoiceStreamDeliveryCadence','KokoroPcmBatches','VoiceCpuSchedulingPolicy','VoicePerformanceHistory','VoiceReplyFailureDiagnostics','VoiceAdmissionFailureDiagnostics','VoiceSpeechJoinTracker','VoicePluginAudio','VoiceRecognitionInput','VoiceRecognitionBackend','KokoroVoice','VoiceListeningPolicy','VoiceCaptureFeedback','VoiceTranslationPair','VoiceResponsePolicy','VoiceTranslationSource','SpeechLanguages','MediaPipeSpeechVoices','MediaPipeSpeechCatalog','VoiceMessagePlayback','VoiceTranslationPlaybackPolicy','VoiceRecognitionTranscript','VoiceLanguageIdentity','VoicePortugueseProfile','VoicePortuguesePlayback','VoicePlaybackReceipt','VoicePlaybackProgress','VoicePlaybackReceipts','VoiceMicrophoneLease','PocketPortugal','PortugueseSpeechCatalog','VoiceSpeechVolume']
root='app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
paths=[root+'data/voice/'+n+'.kt' for n in names]+[root+'data/conversation/ConversationSubject.kt',root+'data/database/entity/MessageV2.kt',root+'data/database/entity/AssistantTimelineItem.kt',root+'data/database/entity/CombinedFinalManifest.kt',root+'data/diagnostics/BackgroundPreparationSignal.kt']
tests=['VoicePlaybackReceiptTest','VoicePlaybackProgressTest','VoicePlaybackReceiptsTest','VoiceSessionPlaybackReceiptTest','VoiceSessionCaptionValidationTest']
paths+=['app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/'+n+'.kt' for n in tests]
paths += [root+'data/context/'+n+'.kt' for n in ['ContextBuilder','CanonicalCombinedHistory','ProviderContextPolicy','ConversationTurn','ConversationContextCoverage']]+[root+'data/github/GitHubRequestMaterial.kt',root+'util/AssistantMessageUtils.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/context/VoicePlaybackContextTest.kt']
for p in paths:
 if not (repo/p).exists():raise SystemExit('Missing '+p)
jars=[str(x) for x in deps.glob('*.jar') if not x.name.startswith('ktlint')];cp=':'.join(jars)
classes=out/'classes';classes.mkdir(exist_ok=True)
cmd=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(classes),*[str(x) for x in (out/'ports').glob('*.kt')],*[str(repo/p) for p in paths]]
(out/'compile-command.json').write_text(json.dumps(cmd,indent=2)+'\n')
c=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(c.stdout+c.stderr)
print('compile',c.returncode,flush=True);print((c.stdout+c.stderr)[-18000:],flush=True)
receipt={'scope':'Full current VoiceSession, receipt/progress/revision helpers, ContextBuilder/canonical history and actual MessageV2/AssistantTimelineItem with boundary-only Android annotations and unrelated metadata/diagnostic/native ports. No Room DAO, Compose, native inference, AudioTrack, actual device, service or human-hearing qualification.','compile_exit':c.returncode,'sources':{p:hashlib.sha256((repo/p).read_bytes()).hexdigest() for p in paths},'ports':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in (out/'ports').glob('*.kt')}}
if not c.returncode:
 t=subprocess.run(['java','-ea','-Xmx256m','-cp',str(classes)+':'+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.voice.'+n for n in tests],'dev.chungjungsoo.gptmobile.data.context.VoicePlaybackContextTest'],capture_output=True,text=True)
 (out/'tests.log').write_text(t.stdout+t.stderr);print(t.stdout+t.stderr,flush=True);receipt['test_exit']=t.returncode
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
raise SystemExit(receipt.get('test_exit',c.returncode))

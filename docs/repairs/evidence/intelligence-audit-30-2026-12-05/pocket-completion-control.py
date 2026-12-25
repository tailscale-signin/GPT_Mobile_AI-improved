from pathlib import Path
import hashlib, json, re, subprocess, sys
root=Path('/workspace/scratch/aee3c02edf62/repo')
base=Path(__file__).parent
control=base/'without-completion';control.mkdir(exist_ok=True)
source=root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCaptionCapture.kt'
s=source.read_text();needle='        if (sourceComplete) reconcileCompleteSource()'
assert s.count(needle)==1
mutated=control/'PocketCaptionCapture.kt';mutated.write_text(s.replace(needle,'        // Controlled disconnection: final source is never reconciled.'))
cache=Path('/workspace/scratch/e20c1f8b7019/audit/kotlin-tools')
receipt=json.loads((base/'receipt.json').read_text());jars=[]
for name,expected in receipt['toolchain_sha256'].items():
 p=cache/name if name!='annotations-13.0.jar' else Path('/workspace/scratch/d392b013485a/chat-hang-validation/resolved/annotations-13.0.jar')
 assert hashlib.sha256(p.read_bytes()).hexdigest()==expected
 jars.append(p)
for name,expected in receipt['source_sha256'].items():
 assert hashlib.sha256((root/name).read_bytes()).hexdigest()==expected, name
classes=control/'classes';classes.mkdir(exist_ok=True)
cp=':'.join(map(str,[base/'classes',*jars]))
compile_cmd=['java','-Xmx384m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xfriend-paths='+str(base/'classes'),'-classpath',cp,'-d',str(classes),str(mutated)]
r=subprocess.run(compile_cmd,text=True,capture_output=True);(control/'compile.log').write_text(r.stdout+r.stderr)
print('control compile exit',r.returncode,flush=True)
if r.returncode:print(r.stdout+r.stderr);sys.exit(r.returncode)
run_cmd=['java','-Xmx256m','-cp',str(classes)+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.voice.PocketCaptionCompletionTest']
r=subprocess.run(run_cmd,text=True,capture_output=True,timeout=60)
(control/'tests.log').write_text(r.stdout+r.stderr)
failures=re.findall(r'^\d+\) ([^(]+)\(',r.stdout,re.MULTILINE)
expected={'sealedSourceRefinesAlreadySubmittedWordsOnceWithTheExactRetainedAudio','aFinalAlignmentCannotPublishIntoANewerGenerationAndItsOwnedCopyIsErased','aRejectedFinalRefinementCannotPublishAnEmptyReplacementOverVerifiedPartialCues','failedRollingTargetsCanBeReconciledAfterEosWithoutChangingPlayedPcm','incrementalCompletionNeedsAnObservedEndOfInputRatherThanOnlyADelegateReturn'}
changed=[name for name,digest in receipt['source_sha256'].items() if hashlib.sha256((root/name).read_bytes()).hexdigest()!=digest]
(control/'receipt.json').write_text(json.dumps({'mutation':'Disconnect only finish(sourceComplete) -> reconcileCompleteSource; unchanged compiled production/test classes are bound by ../receipt.json','source_sha256':hashlib.sha256(source.read_bytes()).hexdigest(),'mutated_source_sha256':hashlib.sha256(mutated.read_bytes()).hexdigest(),'fixed_receipt_sha256':hashlib.sha256((base/'receipt.json').read_bytes()).hexdigest(),'compiler_command':compile_cmd,'junit_command':run_cmd,'compile_exit':0,'test_exit':r.returncode,'expected_failures':sorted(expected),'actual_failures':failures,'source_mismatches':changed,'tests_log_sha256':hashlib.sha256((control/'tests.log').read_bytes()).hexdigest(),'harness_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest()},indent=2)+'\n')
print('Tests run: 8; detected missing completion in:', ', '.join(failures),flush=True)
assert r.returncode==1 and set(failures)==expected and len(failures)==5 and not changed

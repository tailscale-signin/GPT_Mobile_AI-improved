from pathlib import Path
import hashlib,json,subprocess,sys
import argparse
parser=argparse.ArgumentParser(); parser.add_argument('--repo',type=Path,required=True); parser.add_argument('--deps',type=Path,required=True); parser.add_argument('--out',type=Path,required=True); args=parser.parse_args()
repo=args.repo
root=args.out;root.mkdir(parents=True,exist_ok=True)
prefix='app/src/'
parts=['main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/GitHubRunActivity.kt','main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/VoiceExecutionDiagnostics.kt','main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceMicrophoneLease.kt','main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCaptureFailure.kt','test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/GitHubRunActivityTest.kt','test/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/VoiceExecutionDiagnosticsTest.kt','test/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceMicrophoneLeaseTest.kt']
files=[prefix+p for p in parts]
receipt={'scope':'Whole production and test files; no replacement dependencies or extracted methods. Pure runtime observations, microphone lease snapshot and throwable preservation, and closed diagnostic field validation. Excludes Android capture, provider terminal flow and receiver transport integration.','source_sha256':{p:hashlib.sha256((repo/p).read_bytes()).hexdigest() for p in files}}
jars=sorted(p for p in args.deps.glob('*.jar') if p.name!='ktlint.jar');cp=':'.join(map(str,jars))
cmd=['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(root/'tests.jar')]+[str(repo/p) for p in files]
with (root/'compile.log').open('w') as out:r=subprocess.run(cmd,stdout=out,stderr=subprocess.STDOUT)
receipt['compile_exit']=r.returncode
if r.returncode:
 print((root/'compile.log').read_text());sys.exit(r.returncode)
classes=['dev.chungjungsoo.gptmobile.data.'+p for p in ['diagnostics.GitHubRunActivityTest','diagnostics.VoiceExecutionDiagnosticsTest','voice.VoiceMicrophoneLeaseTest']]
cmd=['java','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+classes
with (root/'junit.log').open('w') as out:r=subprocess.run(cmd,stdout=out,stderr=subprocess.STDOUT)
receipt['test_exit']=r.returncode;receipt['junit']=(root/'junit.log').read_text();(root/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n');print(receipt['junit']);sys.exit(r.returncode)

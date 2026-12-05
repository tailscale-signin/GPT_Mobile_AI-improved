from pathlib import Path
import argparse,hashlib,json,subprocess,sys
parser=argparse.ArgumentParser(description='Whole task progress presentation JVM behavior; Compose rendering is not qualified.')
parser.add_argument('--repo',type=Path,default=Path(__file__).resolve().parents[4])
parser.add_argument('--deps',type=Path,required=True)
parser.add_argument('--out',type=Path,required=True)
options=parser.parse_args();repo=options.repo.resolve();deps=options.deps.resolve();out=options.out.resolve()
src=out/'sources';src.mkdir(parents=True,exist_ok=True)
for old in src.glob('*.kt'):old.unlink()
whole=['app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/TaskProgressPresentation.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ProviderWaitDeadline.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/chat/TaskProgressPresentationTest.kt']
hashes={}
for path in whole:
 b=(repo/path).read_bytes();hashes[path]=hashlib.sha256(b).hexdigest();(src/Path(path).name).write_bytes(b)
status_path='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/entity/AgentRun.kt'
status=(repo/status_path).read_text();hashes[status_path]=hashlib.sha256(status.encode()).hexdigest()
status=status[status.index('object AgentRunStatus {'):status.index('object AgentRunTerminalError {')]
(src/'AgentRunStatus.kt').write_text('package dev.chungjungsoo.gptmobile.data.database.entity\n'+status)
port='package androidx.compose.runtime\nclass ProvidableCompositionLocal<T>(val defaultFactory: () -> T)\nfun <T> staticCompositionLocalOf(defaultFactory: () -> T): ProvidableCompositionLocal<T> = ProvidableCompositionLocal(defaultFactory)\n'
(src/'ComposeEnvironmentPort.kt').write_text(port)
compiler=[deps/(n+'.jar') for n in ['kotlin-compiler-embeddable-2.4.20','kotlin-stdlib-2.4.20','kotlin-script-runtime-2.4.20','kotlin-reflect-2.4.20','kotlinx-coroutines-core-jvm-1.11.0','annotations-26.0.2']]
cp=[deps/(n+'.jar') for n in ['kotlin-stdlib-2.4.20','annotations-26.0.2','junit-4.13.2','hamcrest-core-1.3']]
cmd=['java','-Xmx400m','-cp',':'.join(map(str,compiler)),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',':'.join(map(str,cp)),'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt')))
result=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(result.stdout+result.stderr);print('compile',result.returncode,flush=True)
manifest={'whole_sources':whole,'source_sha256':hashes,'compile_exit':result.returncode,'declaration_slices':[{'parent':status_path,'compiled_file':'AgentRunStatus.kt','scope':'Complete exact status object; unrelated Room entity not compiled.'}],'environment_ports':{'ComposeEnvironmentPort.kt':'Constructs the unused CompositionLocal default slot only. Compose composition, rendering and lifecycle are not qualified.'},'scope':'Whole current TaskProgressPresentation, ProviderWaitDeadline and all six TaskProgressPresentationTest methods. No production body changes or test exclusions.'}
if result.returncode:print(result.stdout+result.stderr)
else:
 names=['dev.chungjungsoo.gptmobile.presentation.ui.chat.TaskProgressPresentationTest']
 result=subprocess.run(['java','-ea','-cp',':'.join(map(str,[out/'tests.jar']+cp)),'org.junit.runner.JUnitCore']+names,capture_output=True,text=True)
 (out/'junit.log').write_text(result.stdout+result.stderr);print(result.stdout+result.stderr);manifest['junit_exit']=result.returncode;manifest['classes']=names
manifest['worktree_head']=subprocess.check_output(['git','rev-parse','HEAD'],cwd=repo,text=True).strip()
manifest['compiler_command']=cmd;manifest['recipe_sha256']=hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
manifest['toolchain_sha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in set(compiler+cp)}
manifest['compiled_source_sha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in src.glob('*.kt')}
manifest['source_changed_after_snapshot']=[p for p,h in hashes.items() if hashlib.sha256((repo/p).read_bytes()).hexdigest()!=h]
(out/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');sys.exit(result.returncode)

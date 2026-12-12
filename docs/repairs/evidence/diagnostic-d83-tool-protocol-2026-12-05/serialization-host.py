from pathlib import Path
import hashlib, json, subprocess, sys
root=Path(sys.argv[1])
tools=Path(sys.argv[2])
out=Path(sys.argv[3]); out.mkdir(parents=True, exist_ok=True)
main=root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data'
source=main/'benchmark/BenchmarkModels.kt'
text=source.read_text()
a=text.index('@Serializable\ndata class BenchmarkRoundSettingsObservation(')
b=text.index('\n@Serializable\ndata class BenchmarkCacheObservation(',a)
model=out/'Observation.kt'
model.write_text('package dev.chungjungsoo.gptmobile.data.benchmark\nimport kotlinx.serialization.Serializable\n'+text[a:b]+'\n')
files=[model,main/'context/ExecutionRequestDetails.kt',root/'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/benchmark/BenchmarkToolProtocolSerializationTest.kt']
deps=sorted(p for p in tools.glob('*.jar') if not p.name.startswith(('ktlint','kotlin-build-tools-api','kotlin-daemon')))
cp=':'.join(str(p) for p in deps)
command=['java','-Xmx384m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(tools/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(out/'tests.jar')]+list(map(str,files))
compile=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
(out/'compile.log').write_text(compile.stdout)
receipt={'scope':'Actual optional benchmark observation declaration and full ToolExecutionMode owner; real Kotlin serialization compiler/runtime and committed JUnit tests','production_sources':[{'path':str(p.relative_to(root)),'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in [source,files[1]]],'test_source':{'path':str(files[2].relative_to(root)),'sha256':hashlib.sha256(files[2].read_bytes()).hexdigest()},'compiled_declaration_sha256':hashlib.sha256(model.read_bytes()).hexdigest(),'dependencies':[{'artifact':p.name,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in deps],'compile_exit':compile.returncode}
if compile.returncode==0:
    run=subprocess.run(['java','-Xmx256m','-ea','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkToolProtocolSerializationTest'],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
    receipt.update(test_exit=run.returncode,stdout_stderr=run.stdout)
    print(run.stdout,end='')
else: print(compile.stdout)
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
sys.exit(receipt.get('test_exit',compile.returncode))

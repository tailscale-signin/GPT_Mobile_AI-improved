#!/usr/bin/env python3
import hashlib,json,subprocess,sys
from pathlib import Path
repo=Path(sys.argv[1]).resolve()
dep_root=Path(sys.argv[2]).resolve()
out=Path(sys.argv[3]).resolve()
negative=len(sys.argv)>4 and sys.argv[4]=='without_owner_guards'
out.mkdir(parents=True,exist_ok=True)
main=repo/'app/src/main/kotlin/dev/chungjungsoo/gptmobile'
test=repo/'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/IntelligenceLatencyHistoryTest.kt'
source=main/'data/agent/IntelligenceLatencyHistory.kt'
effort=main/'data/agent/IntelligenceEffort.kt'
status=main/'data/database/entity/AgentRun.kt'
paths=[source,test,effort,status]
sha=lambda p:hashlib.sha256(p.read_bytes()).hexdigest()
before={str(p.relative_to(repo)):sha(p) for p in paths}
verified=json.loads((dep_root.parent/'dependencies.json').read_text())
jars=[]
for item in verified:
    p=dep_root/item['name']
    if not p.is_file(): continue
    assert sha(p)==item['sha256'],item['name']
    jars.append(p)
assert {'kotlin-compiler-embeddable-2.4.20.jar','kotlin-stdlib-2.4.20.jar','kotlinx-coroutines-core-jvm-1.11.0.jar','junit-4.13.2.jar'} <= {p.name for p in jars}
cp=':'.join(map(str,jars))
status_text=status.read_text()
marker='object AgentRunStatus {'
end='\nobject AgentRunTerminalError {'
assert status_text.count(marker)==1 and status_text.count(end)==1
status_slice=status_text[status_text.index(marker):status_text.index(end)]
status_out=out/'AgentRunStatus.kt'
status_out.write_text('package dev.chungjungsoo.gptmobile.data.database.entity\n\n'+status_slice.rstrip()+'\n')
compiled_source=source
if negative:
    current=source.read_text()
    guard='        if (cohorts[admission.key]?.identity !== admission.identity) return null\n'
    assert current.count(guard)==2
    compiled_source=out/'IntelligenceLatencyHistory.kt'
    compiled_source.write_text(current.replace(guard,''))
classes=out/'classes'
classes.mkdir(exist_ok=True)
cmd=['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-classpath',cp,'-d',str(classes),str(compiled_source),str(effort),str(status_out),str(test)]
compile_result=subprocess.run(cmd,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=120)
(out/'compile.log').write_text(compile_result.stdout.rstrip()+'\n')
print('compile',compile_result.returncode,flush=True)
if compile_result.returncode:
    print(compile_result.stdout[-12000:]);sys.exit(compile_result.returncode)
cmd_test=['java','-Xmx384m','-cp',str(classes)+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.agent.IntelligenceLatencyHistoryTest']
result=subprocess.run(cmd_test,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=90)
(out/'tests.log').write_text(result.stdout.rstrip()+'\n')
after={str(p.relative_to(repo)):sha(p) for p in paths}
head=subprocess.run(['git','rev-parse','HEAD'],cwd=repo,text=True,stdout=subprocess.PIPE,check=True).stdout.strip()
receipt={'repository':str(repo),'observed_head':head,'source_sha256':before,'source_after_sha256':after,'stable_sources':before==after,'dependencies_sha256':{p.name:sha(p) for p in jars},'extracted_status_declaration_sha256':hashlib.sha256(status_slice.encode()).hexdigest(),'compiled_status_file_sha256':sha(status_out),'compiled_latency_file_sha256':sha(compiled_source),'harness_sha256':sha(Path(__file__)),'compiler_command':cmd,'compiler_returncode':compile_result.returncode,'test_command':cmd_test,'test_returncode':result.returncode,'stdout_verbatim':result.stdout,'negative_control':'without_owner_guards' if negative else None,'scope':'Actual current IntelligenceLatencyHistory.kt, IntelligenceEffort.kt and complete checked-in IntelligenceLatencyHistoryTest.kt. AgentRunStatus extracted verbatim from production entity; no behavior stubs.','excluded':['Android/Room entity compilation','AgentRunCoordinator/UI integration','Full Android build and device/provider timing qualification']}
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(result.stdout,flush=True)
print('STABLE_SOURCE',before==after,flush=True)
sys.exit(result.returncode or (0 if before==after else 3))

from pathlib import Path
import hashlib,json,subprocess,xml.etree.ElementTree as E,sys
repo=Path('/workspace/scratch/a6029a9df6b5/implementation')
out=Path(__file__).resolve().parent
cache=Path('/tmp/melo-dex-merge-evidence/dependencies')
names=['kotlin-compiler-embeddable-2.4.20.jar','kotlin-script-runtime-2.4.20.jar','kotlin-stdlib-2.4.20.jar','kotlin-reflect-1.6.10.jar','kotlinx-coroutines-core-jvm-1.11.0.jar','kotlinx-serialization-core-jvm-1.11.0.jar','kotlinx-serialization-json-jvm-1.11.0.jar','kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar','junit-4.13.2.jar','hamcrest-core-1.3.jar','annotations-23.0.0.jar']
root=E.parse(repo/'gradle/verification-metadata.xml').getroot()
allowed={}
for node in root.iter():
 if node.tag.rsplit('}',1)[-1]=='artifact':
  allowed.setdefault(node.attrib['name'],set()).update(x.attrib['value'] for x in node.iter() if x.tag.rsplit('}',1)[-1]=='sha256')
receipts=[]
for name in names:
 path=cache/name
 digest=hashlib.sha256(path.read_bytes()).hexdigest()
 if digest not in allowed.get(name,set()):
  raise RuntimeError('Dependency hash is not trusted in repository metadata: '+name+' '+digest)
 receipts.append({'name':name,'sha256':digest,'metadata_verified':True})
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
source_names=[base+'security/CoalescedDatabaseOpen.kt',base+'research/ResearchStageTrace.kt',base+'diagnostics/CausalCrashEnvelope.kt',base+'diagnostics/CrashDiagnosticSummary.kt',base+'diagnostics/DiagnosticFatalFailureHandler.kt',base+'diagnostics/DiagnosticLogSnapshot.kt',test+'security/CoalescedDatabaseOpenTest.kt',test+'research/ResearchTraceTimingTest.kt',test+'diagnostics/CausalCrashEnvelopeTest.kt',test+'diagnostics/DiagnosticFatalFailureHandlerTest.kt']
# The unused log-export dependency is deliberately nonfunctional. Tests execute the actual
# crash summarizer and file store; they do not replace or exercise application log redaction.
port=out/'UnusedLogRedactionPort.kt'
port.write_text('package dev.chungjungsoo.gptmobile.data.diagnostics\ninternal fun redactLogMessage(value: String): String = error("Log export is outside this portable fixture")\n')
cp=':'.join(str(cache/n) for n in names if not n.startswith('kotlin-compiler') and not n.startswith('kotlin-serialization-compiler'))
compiler_cp=':'.join(str(cache/n) for n in names)
jar=out/'tests.jar'
command=['java','-cp',compiler_cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(cache/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(jar)]+[str(repo/n) for n in source_names]+[str(port)]
r=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
(out/'compile.log').write_text(r.stdout)
receipt={'scope':'Actual portable production database-open gate, Research phase telemetry, normal-fatal redacted crash envelope, crash store, fatal handler. Not an Android/Room/SQLCipher/voice/device test.','dependencies':receipts,'sources':[{'path':n,'sha256':hashlib.sha256((repo/n).read_bytes()).hexdigest()} for n in source_names],'ports':[{'path':port.name,'scope':'Unused full log-export redactor; intentionally throws if called','sha256':hashlib.sha256(port.read_bytes()).hexdigest()}],'compile_command':command,'compile_exit':r.returncode}
if r.returncode:
 print(r.stdout); (out/'receipt.json').write_text(json.dumps(receipt,indent=2));sys.exit(r.returncode)
classes=['dev.chungjungsoo.gptmobile.data.security.CoalescedDatabaseOpenTest','dev.chungjungsoo.gptmobile.data.research.ResearchTraceTimingTest','dev.chungjungsoo.gptmobile.data.diagnostics.CausalCrashEnvelopeTest','dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticFatalFailureHandlerTest']
command=['java','-cp',str(jar)+':'+cp,'org.junit.runner.JUnitCore']+classes
r=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
(out/'junit.log').write_text(r.stdout)
receipt.update(junit_command=command,junit_exit=r.returncode,classes=classes)
(out/'receipt.json').write_text(json.dumps(receipt,indent=2));print(r.stdout);sys.exit(r.returncode)

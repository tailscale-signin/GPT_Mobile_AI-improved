from pathlib import Path
import subprocess, json, hashlib, re
import argparse
parser=argparse.ArgumentParser(description="Focused JVM source tests; Android/database/device integration is separate.")
parser.add_argument('--repo',type=Path,default=Path(__file__).resolve().parents[5])
parser.add_argument('--tools',type=Path,required=True)
parser.add_argument('--extra-tools',type=Path,required=True)
parser.add_argument('--out',type=Path,required=True)
args=parser.parse_args()
root=args.repo.resolve();out=args.out.resolve();out.mkdir(parents=True,exist_ok=True);deps=args.tools
# Static compile-only ports are checked in beside this harness.
import shutil
for name in ('StoragePorts.kt','AuthorityPorts.kt','SecretVault.kt','SqlitePorts.kt','Cursor.kt','AndroidProcessPorts.kt','Application.kt'):
 shutil.copyfile(Path(__file__).with_name(name),out/name)
base=root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data'
source=(base/'diagnostics/AppLogRecorder.kt').read_text()
entry=source[source.index('private val diagnosticProcessSessionId'):source.index('/** Opt-in app logs.')]
(out/'LoggingPort.kt').write_text('package dev.chungjungsoo.gptmobile.data.diagnostics\nimport java.time.Instant\nimport android.os.Process\nimport android.app.Application\n'+entry+'\nobject AppLogRecorder { fun record(tag: String, message: String, level: String = "I") {} }\n')
source=(base/'diagnostics/StructuredDiagnosticExport.kt').read_text()
patterns=source[source.index('private val fieldPattern'):source.index('private val acceptanceSchemas')]
fields=source[source.index('internal fun diagnosticFields('):source.index('/** Historical incidents')]
(out/'DiagnosticFieldsSlice.kt').write_text('package dev.chungjungsoo.gptmobile.data.diagnostics\nimport kotlinx.serialization.json.*\n'+patterns+'\n'+fields)
source=(base/'github/GatewayIndexSyncService.kt').read_text()
obs=source[source.index('internal object GatewayIndexSyncObservation'):source.index('    /** Only an original checkpoint confirmation')]
source=(base/'github/GatewayRepositoryIndexMirror.kt').read_text()
mirror=source[source.index('    enum class SnapshotObservation'):source.index('    suspend fun recoveryObservation()')]
(out/'GatewayObservationSlices.kt').write_text('package dev.chungjungsoo.gptmobile.data.github\n'+obs+'}\ninternal class GatewayRepositoryIndexMirror {\n'+mirror+'}\n')
jars=[p for p in deps.glob('*.jar') if not p.name.startswith('ktlint')] + list(args.extra_tools.glob('*.jar'))
cp=':'.join(map(str,jars))
names=['DiagnosticJsonFragments','DiagnosticDatabaseFields','DiagnosticStoredValue','DiagnosticRecordChunks','DiagnosticContentPolicy','DiagnosticPrivacy','DiagnosticJson','DiagnosticSemanticFields','ChatDebugRedactor','JavaHeapWorkGate','DiagnosticExportMemory','IntelligencePreparationMemory','IntelligenceMemoryPressure','BackgroundPreparationSignal','GroupedAppLog','DiagnosticIncidentTracker','DiagnosticCrashCorrelation','DiagnosticClassification','FrameJankPolicy','DiagnosticExecutionEvidence','StructuredDiagnosticEvent','BoundedDiagnosticLogStore','DiagnosticLogSnapshot','DiagnosticExportDeduplicator']
sources=[root/f'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/{x}.kt' for x in names]
sources += [root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/chat/ArchivedTextCodec.kt',root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/security/EndpointSecrets.kt',root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/readiness/ReadinessObserver.kt']
sources += [root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayIndexSyncBackoff.kt',root/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayIndexSyncProgress.kt']
tests=['dev.chungjungsoo.gptmobile.data.github.GatewayIndexSyncBackoffTest','dev.chungjungsoo.gptmobile.data.diagnostics.GroupedAppLogsTest','dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportDeduplicatorTest','dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticJsonFragmentsTest','dev.chungjungsoo.gptmobile.data.readiness.ReadinessObserverTest']
sources += [root/('app/src/test/kotlin/'+x.replace('.','/')+'.kt') for x in tests]
sources += [out/n for n in ('StoragePorts.kt','LoggingPort.kt','AuthorityPorts.kt','SecretVault.kt','SqlitePorts.kt','Cursor.kt','AndroidProcessPorts.kt','Application.kt','DiagnosticFieldsSlice.kt','GatewayObservationSlices.kt')]
missing=[str(p) for p in sources if not p.exists()]
if missing: print(missing);raise SystemExit(1)
cmd=['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-classpath',cp,'-d',str(out/'classes')]+list(map(str,sources))
result=subprocess.run(cmd,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
(out/'compile.log').write_text(result.stdout)
print(result.stdout)
if result.returncode:raise SystemExit(result.returncode)
run=['java','-Xmx256m','-cp',str(out/'classes')+':'+cp,'org.junit.runner.JUnitCore']+tests
result=subprocess.run(run,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
(out/'tests.log').write_text(result.stdout)
print(result.stdout)
receipt={'scope':'Complete fragment/redaction/archive/heap/observer/grouping/backoff production and test files. Exact current AppLogEntry, diagnosticFields and Gateway observation declarations are extracted from Android owners; Android entity, clock/process, vault, SQLite interfaces, authority and recorder sink are host ports. DiagnosticDatabaseFields is compile-checked only; Room/SQLCipher, physical devices and integrated Gradle are not qualified.','compile_exit':0,'test_exit':result.returncode,'sources':[{'sha256':hashlib.sha256(p.read_bytes()).hexdigest(),'path':str(p.relative_to(root)) if p.is_relative_to(root) else p.name} for p in sources],'test_classes':tests,'commands':[cmd,run]}
receipt['tests_passed']=int(match[1]) if (match:=re.search(r'OK \((\d+) tests\)', result.stdout)) else None
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
raise SystemExit(result.returncode)

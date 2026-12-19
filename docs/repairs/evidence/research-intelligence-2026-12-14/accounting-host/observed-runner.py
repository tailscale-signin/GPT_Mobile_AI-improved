from pathlib import Path
import hashlib,json,subprocess,xml.etree.ElementTree as E,sys
repo=Path('/workspace/scratch/a6029a9df6b5/implementation'); out=Path(__file__).resolve().parent; ports=out/'ports';ports.mkdir(exist_ok=True)
cache=Path('/tmp/melo-dex-merge-evidence/dependencies')
names=['kotlin-compiler-embeddable-2.4.20.jar','kotlin-script-runtime-2.4.20.jar','kotlin-stdlib-2.4.20.jar','kotlin-reflect-1.6.10.jar','kotlinx-coroutines-core-jvm-1.11.0.jar','kotlinx-serialization-core-jvm-1.11.0.jar','kotlinx-serialization-json-jvm-1.11.0.jar','kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar','junit-4.13.2.jar','hamcrest-core-1.3.jar','annotations-23.0.0.jar']
metadata=E.parse(repo/'gradle/verification-metadata.xml').getroot();allowed={};deps=[]
for node in metadata.iter():
 if node.tag.rsplit('}',1)[-1]=='artifact': allowed.setdefault(node.attrib['name'],set()).update(x.attrib['value'] for x in node.iter() if x.tag.rsplit('}',1)[-1]=='sha256')
for name in names:
 sha=hashlib.sha256((cache/name).read_bytes()).hexdigest()
 if sha not in allowed.get(name,set()):raise RuntimeError('Unverified dependency: '+name)
 deps.append({'name':name,'sha256':sha,'metadata_verified':True})
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/';test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
source_names=[base+'accounting/CombinedInvocationAccounting.kt',base+'accounting/CombinedInvocationObservation.kt',base+'accounting/SpendBudget.kt',base+'agent/CombinedTurnBudget.kt',base+'agent/CombinedTurnBudgetStore.kt',base+'agent/CombinedWorkPlan.kt',base+'agent/CombinedPolicyResolver.kt',base+'agent/CombinedWorkInventory.kt',base+'agent/CombinedProgressSnapshot.kt',base+'agent/CombinedRequestScope.kt',base+'agent/RoutineTaskPolicy.kt',base+'agent/CombinedSynthesisPreferences.kt',base+'agent/CombinedContributorAllowance.kt',base+'agent/CombinedDeliveryPhase.kt',base+'model/ConversationCombinedSettings.kt','core-domain/src/commonMain/kotlin/dev/chungjungsoo/gptmobile/core/UsageMath.kt',test+'accounting/CombinedInvocationAccountingTest.kt',test+'agent/CombinedTurnBudgetTest.kt']
# Compile the exact entity and DAO default transaction implementation; Room annotations are
# inert host declarations, and the repository's test MemoryDao supplies query storage.
ledger_name=base+'accounting/InvocationLedger.kt';text=(repo/ledger_name).read_text();begin=text.index('@Entity(');end=text.index('@Singleton\nclass InvocationLedger')
(ports/'InvocationEntityAndDao.kt').write_text('package dev.chungjungsoo.gptmobile.data.accounting\nimport androidx.room.*\nimport kotlinx.coroutines.flow.Flow\n'+text[begin:end])
# Admission receipt fields are copied unchanged. Optional rich receipt payload types below
# are opaque host ports, always null in this suite; no admission algorithm is replaced.
receipt_name=base+'context/RequestAdmission.kt';text=(repo/receipt_name).read_text();begin=text.index('@Serializable\nenum class CapacityProvenance');end=text.index('/** Holds the actual admitted bytes.')
(ports/'RequestAdmissionReceipt.kt').write_text('package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n'+text[begin:end])
(ports/'OpaqueReceiptPorts.kt').write_text('package dev.chungjungsoo.gptmobile.data.context\nimport kotlinx.serialization.Serializable\n'+''.join('@Serializable class '+n+'\n' for n in ['ProviderTokenCalibrationEvidence','ReasoningDecision','PromptBudgetReceipt','RequestDeadlineReceipt','PreparedTurnReceipt','ServingTokenMeasurement']))
(ports/'RoomAnnotations.kt').write_text('''package androidx.room
annotation class Entity(val tableName: String = "", val indices: Array<Index> = [])
annotation class Index(vararg val value: String)
annotation class PrimaryKey
annotation class ColumnInfo(val defaultValue: String = "")
annotation class Dao
annotation class Upsert
annotation class Query(val value: String)
annotation class Transaction
''')
(ports/'AndroidContext.kt').write_text('package android.content\nopen class Context { open val filesDir: java.io.File get() = error("Android construction is outside the host suite") }\n')
(ports/'InjectAnnotations.kt').write_text('package javax.inject\nannotation class Inject\nannotation class Singleton\n')
(ports/'HiltAnnotation.kt').write_text('package dagger.hilt.android.qualifiers\nannotation class ApplicationContext\n')
(ports/'BuildConfig.kt').write_text('package dev.chungjungsoo.gptmobile\nobject BuildConfig { const val COMBINED_APPEND_CONTINUATIONS = true }\n')
(ports/'AcceptedTaskRef.kt').write_text('''package dev.chungjungsoo.gptmobile.data.agent
@kotlinx.serialization.Serializable
data class AcceptedTaskRef(val taskId: String, val rootWorkId: String, val chatId: Int, val originatingUserMessageId: Int, val originalRequestDigest: String)
''')
accepted_name=base+'agent/CombinedAcceptedTurn.kt'
accepted=(repo/accepted_name).read_text()
(ports/'CombinedInvocationRole.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent\n'+accepted[accepted.index('fun CombinedExecutionContext.forInvocationKind'):])
cp=':'.join(str(cache/n) for n in names if not n.startswith('kotlin-compiler') and not n.startswith('kotlin-serialization-compiler'))
compiler_cp=':'.join(str(cache/n) for n in names);jar=out/'tests.jar';port_paths=sorted(ports.glob('*.kt'))
command=['java','-cp',compiler_cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(cache/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(jar)]+[str(repo/n) for n in source_names]+list(map(str,port_paths))
r=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True);(out/'compile.log').write_text(r.stdout)
receipt={'scope':'Actual production CombinedInvocationAccounting, timing/provenance, Combined policy/resolution, complete CombinedTurnBudget and CombinedTurnBudgetStore with actual persistence, actual ModelInvocation and InvocationDao transaction excerpt. No Android/Room SQL execution, network, optional rich receipt/AcceptedTaskRef validation or end-to-end InvocationLedger wrapper qualification.','dependencies':deps,'sources':[{'path':n,'sha256':hashlib.sha256((repo/n).read_bytes()).hexdigest()} for n in source_names+[ledger_name,receipt_name,accepted_name]],'ports':[{'path':p.name,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in port_paths],'compile_command':command,'compile_exit':r.returncode}
if r.returncode:print(r.stdout);(out/'receipt.json').write_text(json.dumps(receipt,indent=2));sys.exit(r.returncode)
classes=['dev.chungjungsoo.gptmobile.data.accounting.CombinedInvocationAccountingTest','dev.chungjungsoo.gptmobile.data.agent.CombinedTurnBudgetTest']
command=['java','-cp',str(jar)+':'+cp,'org.junit.runner.JUnitCore']+classes
r=subprocess.run(command,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True);(out/'junit.log').write_text(r.stdout);receipt.update(junit_command=command,junit_exit=r.returncode,classes=classes);(out/'receipt.json').write_text(json.dumps(receipt,indent=2));print(r.stdout);sys.exit(r.returncode)

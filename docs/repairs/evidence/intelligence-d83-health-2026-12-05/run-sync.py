from pathlib import Path
import argparse, hashlib, json, subprocess

p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--tools',type=Path,required=True);p.add_argument('--state-classes',type=Path,required=True);p.add_argument('--state-receipt',type=Path,required=True);p.add_argument('--out',type=Path,required=True);p.add_argument('--negative',choices=['erase-stage','confirm-unknown']);a=p.parse_args()
repo=a.repo;root=Path(__file__).parent;out=a.out;out.mkdir(parents=True,exist_ok=True)
src=out/'sources';src.mkdir(exist_ok=True);tools=a.tools;base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/';test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
whole={};slices=[]
def read(path):return (repo/path).read_text()
def add(path):
 raw=(repo/path).read_bytes();(src/Path(path).name).write_bytes(raw);whole[path]=hashlib.sha256(raw).hexdigest()
def part(path,name,value,scope):
 original=value
 if name=='GatewayIndexSyncObservation.kt' and a.negative=='erase-stage':value=value.replace('put("failed_stage", (observed as? GatewayMirrorFailure)?.phase?.name ?: progress?.stage?.name ?: "UNOBSERVED")','put("failed_stage", "UNOBSERVED")')
 if name=='GatewayIndexSyncObservation.kt' and a.negative=='confirm-unknown':value=value.replace('if (operation.indexOutcomeUnknown) remote = Remote(RemoteAcceptance.UNKNOWN, operation.targetRevision, operation.indexAttemptHash)','if (operation.indexOutcomeUnknown) remote = Remote(RemoteAcceptance.CONFIRMED, operation.targetRevision, operation.indexAttemptHash)')
 (src/name).write_text(value);slices.append({'source':path,'source_sha256':hashlib.sha256(read(path).encode()).hexdigest(),'compiled_sha256':hashlib.sha256(value.encode()).hexdigest(),'unmutated_sha256':hashlib.sha256(original.encode()).hexdigest(),'scope':scope})
def header(pkg):return 'package dev.chungjungsoo.gptmobile.data.'+pkg+'\nimport kotlinx.serialization.json.*\n'
for n in ['GatewayRepositoryIndexMirror','GatewayGraphIndexCheckpoint','GatewayIndexSyncProgress','GatewayGraphAdmissionException','GitHubReadValidation']:add(base+'github/'+n+'.kt')
s=read(base+'github/GatewayAdmissionException.kt');part(base+'github/GatewayAdmissionException.kt','GatewayAdmissionException.kt',s[:s.index('/** The header is authoritative')],'Exact admission exception, closed enums, classification maps and helpers; unrelated HTTP response constructor excluded')
add(base+'network/LocalPrivacyPolicyRejection.kt')
add(test+'github/GatewayIndexSyncObservationTest.kt')
s=read(base+'github/GatewayIndexSyncService.kt');part(base+'github/GatewayIndexSyncService.kt','GatewayIndexSyncObservation.kt',header('github')+s[s.index('internal object GatewayIndexSyncObservation {'):],'Complete unchanged sync observation object; Android foreground service wrapper not compiled')
s=read(base+'github/GatewayGraphFailure.kt');start=s.index('internal enum class GatewayGraphPrerequisite');end=s.index('    companion object {',start)
enum=s[start:end].rstrip().removesuffix(';')+'\n}\n'
classes=s[s.index('internal open class GatewayGraphUnavailableException'):s.index('/** A temporary read failure')]
part(base+'github/GatewayGraphFailure.kt','GatewayGraphFailure.kt',header('github')+enum+classes,'Exact prerequisite enums, unavailable/HTTP failure classes; unused live capability readiness and retry planning excluded')
s=read(base+'github/GatewayGraphResponse.kt');part(base+'github/GatewayGraphResponse.kt','GatewayGraphResponse.kt',header('github')+'import dev.chungjungsoo.gptmobile.data.network.isLocalPrivacyPolicyRejection\nimport dev.chungjungsoo.gptmobile.data.privacy.UnverifiedServiceTransport\n'+s[s.index('internal data class GatewayGraphResponse('):s.index('/** Source-sharing consent')],'Complete response and exception DTOs plus actual graphFailureCode; unrelated source sharing policy excluded')
s=read(base+'network/LocalServiceHealth.kt');enum=s[s.index('enum class ConnectionHealth'):s.index('/** DNS is host scoped')]
part(base+'network/LocalServiceHealth.kt','LocalServiceHealth.kt',header('network')+'import java.net.ConnectException\n'+enum+'internal object LocalServiceHealth {\n'+s[s.index('    fun classify(failure:'):s.index('    fun recordFailure(')]+'\n}\n','Exact closed health enum and classifier; transport probes/caches not exercised')
s=read(base+'network/LocalConnectionPreflight.kt');part(base+'network/LocalConnectionPreflight.kt','LocalServiceUnavailableException.kt',header('network')+'import java.io.IOException\n'+s[s.index('internal class LocalServiceUnavailableException'):s.index('\ninternal object LocalConnectionPreflight')],'Exact unavailable exception; no transport preflight')
s=read(base+'privacy/PrivacyModeStore.kt');start=s.index('internal class UnverifiedServiceTransport');end=s.index('\n}',start)+2
part(base+'privacy/PrivacyModeStore.kt','UnverifiedServiceTransport.kt',header('privacy')+s[start:end],'Exact privacy exception type used for type-safe classification; policy store not exercised')
s=read(base+'network/PrivateExternalServiceGate.kt');part(base+'network/PrivateExternalServiceGate.kt','PrivateMetadataDenied.kt',header('network')+next(l for l in s.splitlines() if l.startswith('internal class PrivateMetadataDenied'))+'\n','Exact private metadata denial type')
s=read(base+'github/GatewayEngineeringClient.kt');part(base+'github/GatewayEngineeringClient.kt','GatewayEngineeringRequestRejected.kt',header('github')+s[s.index('open class GatewayEngineeringRequestRejected('):],'Complete request rejection class at end of source')
friend=a.state_classes
friend_receipt=json.loads(a.state_receipt.read_text())
assert hashlib.sha256(friend.read_bytes()).hexdigest()==friend_receipt['compiled_jar_sha256']
assert friend_receipt['whole'][base+'github/GitHubRepositoryStateStore.kt']['source_sha256']==hashlib.sha256((repo/(base+'github/GitHubRepositoryStateStore.kt')).read_bytes()).hexdigest()
jars=[j for j in tools.glob('*.jar') if not any(x in j.name for x in ('ktlint','build-tools-api','daemon'))]
cp=':'.join(map(str,[friend]+jars));cmd=['java','-Xmx600m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(tools/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-Xfriend-paths='+str(friend),'-classpath',cp,'-d',str(out/'tests.jar')]+list(map(str,src.glob('*.kt')))
r=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(r.stdout+r.stderr)
run=['java','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.github.GatewayIndexSyncObservationTest']
t=subprocess.run(run,capture_output=True,text=True) if not r.returncode else None
output=t.stdout+t.stderr if t else r.stdout+r.stderr;(out/'junit.log').write_text(output);print(output)
(out/'receipt.json').write_text(json.dumps({'scope':'Complete production sync observation object, mirror and index acceptance checkpoint plus typed progress and real closed classification; committed observation suite. Repository state store and context bound to warmup-current production compilation. GatewayGraphRepository transport stage wiring and Android service scheduling require full hosted tests.','negative':a.negative,'whole':whole,'slices':slices,'harness_sha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'friend_sha256':hashlib.sha256(friend.read_bytes()).hexdigest(),'friend_receipt':str(a.state_receipt),'jars':[{'artifact':str(j),'sha256':hashlib.sha256(j.read_bytes()).hexdigest()} for j in jars],'compile':cmd,'test':run,'compile_exit':r.returncode,'test_exit':t.returncode if t else None},indent=2)+'\n')
raise SystemExit(r.returncode or (t.returncode if t else 1))

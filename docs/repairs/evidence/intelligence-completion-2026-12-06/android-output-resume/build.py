from pathlib import Path
import hashlib,json,subprocess
repo=Path('/workspace/scratch/8d9a3890e6da/repo')
root=Path('/workspace/scratch/8d9a3890e6da/gateway-output-resume-host')
deps=Path('/workspace/scratch/9c85f625932e/intake/hostdeps')
src=root/'sources';src.mkdir(exist_ok=True)
whole=['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayOutputDownloadStore.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GatewayOutputDownloadStoreTest.kt']
hashes={}
for name in whole:
 data=(repo/name).read_bytes();hashes[name]=hashlib.sha256(data).hexdigest();(src/Path(name).name).write_bytes(data)
interface_path='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/security/SecretVault.kt'
interface=(repo/interface_path).read_text();hashes[interface_path]=hashlib.sha256(interface.encode()).hexdigest()
ports={'SecretVault.kt':'package dev.chungjungsoo.gptmobile.data.security\n'+interface[interface.index('interface SecretVault {'):interface.index('class SecretVaultException')], 'Inject.kt':'package javax.inject\nannotation class Inject\nannotation class Singleton\n'}
for name,value in ports.items():(src/name).write_text(value)
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if 'ktlint' not in p.name)
compile=['java','-Xmx700m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-d',str(root/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
r=subprocess.run(compile,text=True,capture_output=True);(root/'compile.log').write_text(r.stdout+r.stderr)
testcmd=['java','-ea','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.github.GatewayOutputDownloadStoreTest']
t=subprocess.run(testcmd,text=True,capture_output=True) if r.returncode==0 else None
out=t.stdout+t.stderr if t else r.stdout+r.stderr
(root/'junit.log').write_text(out)
receipt={'scope':'Whole current GatewayOutputDownloadStore and canonical behavioral test. Exact SecretVault interface and javax.inject annotation ports only. In-memory test vault exercises atomic-record contract/failure order, not Android Keystore encryption or physical disk fsync. Real GatewayEngineeringRepository, ContentResolver, Room/Hilt and device process death remain Android CI/device qualification.','source_sha256':hashes,'whole_sources':whole,'ports':{n:hashlib.sha256(v.encode()).hexdigest() for n,v in ports.items()},'compile_command':compile,'test_command':testcmd,'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'junit':out}
(root/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(out);raise SystemExit(r.returncode or (t.returncode if t else 1))

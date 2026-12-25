import hashlib,json,re,subprocess,xml.etree.ElementTree as ET
from pathlib import Path
root=Path('/workspace/scratch/aee3c02edf62/repo')
work=Path('/tmp/audit30-receipt-equality')
deps=Path('/tmp/gptmobile-d7a45-tools')
compiler_names=['kotlin-compiler-embeddable-2.4.20','kotlin-stdlib-2.4.20','kotlin-script-runtime-2.4.20','kotlinx-coroutines-core-jvm-1.11.0','annotations-13.0']
classpath_names=['kotlin-stdlib-2.4.20','annotations-13.0','kotlinx-serialization-json-jvm-1.11.0','kotlinx-serialization-core-jvm-1.11.0','junit-4.13.2','hamcrest-core-1.3']
def jar(n):
 return Path('/workspace/scratch/d392b013485a/chat-hang-validation/resolved/annotations-13.0.jar') if n == 'annotations-13.0' else deps/(n+'.jar')
compiler=[jar(n) for n in compiler_names]
classpath=[jar(n) for n in classpath_names]
sha=lambda b:hashlib.sha256(b).hexdigest()
metadata=ET.parse(root/'gradle/verification-metadata.xml').getroot()
expected={}
for artifact in metadata.iter('artifact'):
 expected.setdefault(artifact.get('name'),set()).update(item.get('value') for item in artifact.findall('sha256'))
# Gradle verification metadata has a namespace in some revisions.
if not expected:
 for artifact in metadata.iter():
  if artifact.tag.endswith('}artifact'):
   expected.setdefault(artifact.get('name'),set()).update(item.get('value') for item in artifact if item.tag.endswith('}sha256'))
toolchain={}
for p in set(compiler+classpath):
 h=sha(p.read_bytes()); assert h in expected.get(p.name,set()), ('Unverified toolchain artifact',p.name,h)
 toolchain[p.name]=h
production='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReceiptLedger.kt'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReceiptLedgerTest.kt'
source={p:sha((root/p).read_bytes()) for p in [production,test]}
manifest={'scope':'Complete production receipt ledger/snapshot and complete unchanged test class with one added map-value regression. No ports, slices, Android runtime or full app qualification.','worktree_head':subprocess.check_output(['git','rev-parse','HEAD'],cwd=root,text=True).strip(),'source_sha256':source,'toolchain_sha256':toolchain,'verification_metadata_sha256':sha((root/'gradle/verification-metadata.xml').read_bytes()),'arms':{}}
for name,body in [('fixed',(root/production).read_bytes()),('d28-original',subprocess.check_output(['git','show','d28f6556c3ec97253d04547e3f6bc732a1524a2d:'+production],cwd=root))]:
 out=work/name;out.mkdir(exist_ok=True)
 p=out/'GitHubReceiptLedger.kt';p.write_bytes(body)
 t=out/'GitHubReceiptLedgerTest.kt';t.write_bytes((root/test).read_bytes())
 jar=out/'tests.jar'
 cmd=['java','-Xmx400m','-cp',':'.join(map(str,compiler)),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',':'.join(map(str,classpath)),'-d',str(jar),str(p),str(t)]
 c=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(c.stdout+c.stderr)
 arm={'compile_exit':c.returncode,'compiled_source_sha256':{p.name:sha(p.read_bytes()),t.name:sha(t.read_bytes())},'compiler_command':cmd}
 print(name,'compile',c.returncode,flush=True)
 if c.returncode==0:
  test_cmd=['java','-ea','-Xmx256m','-cp',':'.join(map(str,[jar]+classpath)),'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.github.GitHubReceiptLedgerTest']
  result=subprocess.run(test_cmd,capture_output=True,text=True)
  log=result.stdout+result.stderr;(out/'junit.log').write_text(log)
  arm.update(junit_exit=result.returncode,junit_command=test_cmd,junit_log_sha256=sha(log.encode()))
  match=re.search(r'OK \((\d+) tests?\)',log)
  fail=re.search(r'Tests run: (\d+),  Failures: (\d+)',log)
  if match:arm.update(tests_run=int(match.group(1)),failures=0)
  if fail:arm.update(tests_run=int(fail.group(1)),failures=int(fail.group(2)))
  print(log,flush=True)
 else: print(c.stdout+c.stderr,flush=True)
 manifest['arms'][name]=arm
manifest['source_changed_after_snapshot']=[p for p,h in source.items() if sha((root/p).read_bytes())!=h]
manifest['recipe_sha256']=sha(Path(__file__).read_bytes())
(work/'receipt.json').write_text(json.dumps(manifest,indent=2)+'\n')
assert manifest['arms']['fixed'].get('failures')==0
assert manifest['arms']['d28-original'].get('failures')==1
assert not manifest['source_changed_after_snapshot']

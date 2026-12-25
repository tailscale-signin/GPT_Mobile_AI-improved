from pathlib import Path
import hashlib,json,os,subprocess,tempfile
repo=Path(__file__).resolve().parents[5]
root=Path(__file__).resolve().parent;temp=tempfile.TemporaryDirectory();src=Path(temp.name)
deps=Path(os.environ['KOTLIN_TEST_JARS']).resolve()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
paths=[base+'GitHubDiagnosisLedger.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/ReplayUtf8.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerTest.kt']
hashes={}
for p in src.glob('*.kt'):p.unlink()
for path in paths:
 b=(repo/path).read_bytes();hashes[path]=hashlib.sha256(b).hexdigest();(src/Path(path).name).write_bytes(b)
p=base+'GitHubEvidenceBook.kt';b=(repo/p).read_bytes();hashes[p]=hashlib.sha256(b).hexdigest();s=b.decode()
digest='package dev.chungjungsoo.gptmobile.data.github\nimport dev.chungjungsoo.gptmobile.data.agent.ReplayUtf8\ninternal object GitHubEvidenceBook {\n'+next(l for l in s.splitlines() if 'fun digest(text: String)' in l or 'fun digest(value: String)' in l)+'\n}\n'
(src/'GitHubEvidenceBook.kt').write_text(digest)
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if 'ktlint' not in p.name)
cmd=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(src/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
r=subprocess.run(cmd,text=True,capture_output=True);(root/'compile.log').write_text(f'Compiler exit {r.returncode}\n'+r.stdout+r.stderr)
tcmd=['java','-ea','-Xmx256m','-cp',str(src/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.github.GitHubDiagnosisLedgerTest']
t=subprocess.run(tcmd,text=True,capture_output=True) if r.returncode==0 else None
out=t.stdout+t.stderr if t else r.stdout+r.stderr
(root/'junit.log').write_text(out.rstrip()+'\n')
(root/'receipt.json').write_text(json.dumps({'scope':'Production diagnosis ledger, its regressions, ReplayUtf8 and the exact evidence digest declaration. Existing EvidenceBook/Room/UI persistence and full Android execution are not compiled or qualified in this subset. No alternate persistence implementation.','source_sha256':hashes,'whole_sources':paths,'digest_declaration_sha256':hashlib.sha256(digest.encode()).hexdigest(),'compile_command':[a.replace(str(deps),'$KOTLIN_TEST_JARS').replace(str(src),'$TEMP') for a in cmd],'test_command':[a.replace(str(deps),'$KOTLIN_TEST_JARS').replace(str(src),'$TEMP') for a in tcmd],'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'junit':out},indent=2)+'\n')
temp.cleanup()
print(out);raise SystemExit(r.returncode or (t.returncode if t else 1))

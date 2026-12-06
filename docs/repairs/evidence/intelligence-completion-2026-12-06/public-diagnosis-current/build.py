from pathlib import Path
import hashlib,json,subprocess
repo=Path('/workspace/scratch/8d9a3890e6da/repo')
root=Path(__file__).parent;src=root/'sources';src.mkdir(exist_ok=True)
deps=Path('/workspace/scratch/9c85f625932e/intake/hostdeps')
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/'
paths=[base+'GitHubDiagnosisLedger.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubDiagnosisLedgerTest.kt']
hashes={}
for p in src.glob('*.kt'):p.unlink()
for path in paths:
 b=(repo/path).read_bytes();hashes[path]=hashlib.sha256(b).hexdigest();(src/Path(path).name).write_bytes(b)
p=base+'GitHubEvidenceBook.kt';b=(repo/p).read_bytes();hashes[p]=hashlib.sha256(b).hexdigest();s=b.decode()
digest='package dev.chungjungsoo.gptmobile.data.github\nimport java.security.MessageDigest\ninternal object GitHubEvidenceBook {\n'+next(l for l in s.splitlines() if 'fun digest(text: String)' in l or 'fun digest(value: String)' in l)+'\n}\n'
(src/'GitHubEvidenceBook.kt').write_text(digest)
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if 'ktlint' not in p.name)
cmd=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(root/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
r=subprocess.run(cmd,text=True,capture_output=True);(root/'compile.log').write_text(r.stdout+r.stderr)
tcmd=['java','-ea','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.github.GitHubDiagnosisLedgerTest']
t=subprocess.run(tcmd,text=True,capture_output=True) if r.returncode==0 else None
out=t.stdout+t.stderr if t else r.stdout+r.stderr
(root/'junit.log').write_text(out)
(root/'receipt.json').write_text(json.dumps({'scope':'Whole current production public diagnosis ledger and regressions, exact evidence digest declaration. Existing EvidenceBook/Room/UI persistence and full Android execution are not compiled or qualified in this subset. No alternate persistence implementation.','source_sha256':hashes,'whole_sources':paths,'digest_declaration_sha256':hashlib.sha256(digest.encode()).hexdigest(),'compile_command':cmd,'test_command':tcmd,'compile_exit':r.returncode,'test_exit':t.returncode if t else None,'junit':out},indent=2)+'\n')
print(out);raise SystemExit(r.returncode or (t.returncode if t else 1))

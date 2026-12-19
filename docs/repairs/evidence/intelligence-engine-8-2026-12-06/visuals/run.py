"""Compile the visual JSON/projection contracts against actual source on a host JVM."""
from pathlib import Path
import argparse,hashlib,json,subprocess,tempfile
p=argparse.ArgumentParser()
p.add_argument('--repo',type=Path,required=True)
p.add_argument('--deps',type=Path,required=True)
p.add_argument('--out',type=Path)
a=p.parse_args();repo=a.repo.resolve();deps=a.deps.resolve()
out=a.out.resolve() if a.out else Path(tempfile.mkdtemp(prefix='visual-replies-'));out.mkdir(parents=True,exist_ok=True)
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/model/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/model/'
names=['AnswerDatasetTest','AnswerVisualDataTest','AnswerDatasetProjectionTest']
paths=[base+'AnswerDataset.kt',base+'AnswerDatasetProjection.kt']+[test+n+'.kt' for n in names]
cp=':'.join(str(v) for v in deps.glob('*.jar') if not v.name.startswith('ktlint'))
cmd=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-classpath',cp,'-d',str(out/'tests.jar'),*[str(repo/v) for v in paths]]
c=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(c.stdout+c.stderr)
r={'scope':'Actual AnswerDataset/AnswerDatasetProjection and complete three JVM test classes, with the production serialization compiler plugin. No production code ports. This does not compile Android/Compose or qualify device visuals.','sources':{v:hashlib.sha256((repo/v).read_bytes()).hexdigest() for v in paths},'compile_exit':c.returncode}
print('compile',c.returncode,c.stdout+c.stderr,flush=True)
if not c.returncode:
 t=subprocess.run(['java','-Xmx256m','-cp',str(out/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore',*['dev.chungjungsoo.gptmobile.data.model.'+n for n in names]],capture_output=True,text=True)
 (out/'junit.log').write_text(t.stdout+t.stderr);r['test_exit']=t.returncode;print(t.stdout+t.stderr,flush=True)
(out/'receipt.json').write_text(json.dumps(r,indent=2)+'\n')
raise SystemExit(r.get('test_exit',c.returncode))

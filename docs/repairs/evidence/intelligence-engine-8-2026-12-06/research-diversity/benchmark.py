from pathlib import Path
import hashlib,json,subprocess,sys,time
import argparse,tempfile
parser=argparse.ArgumentParser();parser.add_argument('--repo',type=Path,required=True);parser.add_argument('--deps',type=Path,required=True);parser.add_argument('--out',type=Path);parser.add_argument('--baseline',action='store_true');parser.add_argument('--baseline-revision',default='4ed495a612b2511e0219d045fc58867d4c6d6c00');args=parser.parse_args()
repo=args.repo.resolve();deps=args.deps.resolve();root=args.out.resolve() if args.out else Path(tempfile.mkdtemp(prefix='research-performance-'));root.mkdir(parents=True,exist_ok=True)
baseline=args.baseline
out=root/('baseline-perf' if baseline else 'current-perf');out.mkdir(exist_ok=True)
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
def read(path):
 return subprocess.check_output(['git','show',args.baseline_revision+':'+path],cwd=repo).decode() if baseline else (repo/path).read_text()
e=read(base+'research/ResearchEvidence.kt');source=e[:e.index('data class ResearchClaim(')]+'\n'+next(x for x in e.splitlines() if x.startswith('fun researchHash('))+'\n'+next(x for x in e.splitlines() if x.startswith('fun Collection<ResearchSource>.readableWorkCount'))+'\n';(out/'ResearchSource.kt').write_text(source)
names=['ResearchSourceDiversity','SourceIdentity','SourceContentValidator','ResearchBibliographyIdentity']
if 'sourceRole()' in source: names.append('ResearchSourcePolicy')
for n in names:(out/(n+'.kt')).write_text(read(base+'research/'+n+'.kt'))
workflow=read(base+'agent/tool/LocalResearchWorkflow.kt');challenge=workflow[workflow.index('internal fun looksLikeConsentOrScriptShell'):workflow.index('private data class PageReadAttempt')];(out/'Challenge.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent.tool\n'+challenge)
(out/'Benchmark.kt').write_text('''package dev.chungjungsoo.gptmobile.data.research
import kotlin.system.measureNanoTime
fun main() {
 val captures = (1..1000).map { i -> ResearchSource("source-$i", "https://example.org/fixture/$i", "Fixture $i", status="Read", passage=("Research document doi:10.1234/fixture$i " + "Substantive captured methods and results. ".repeat(800)).take(6000), doi="10.1234/fixture$i", paperId="doi:10.1234/fixture$i") }
 val elapsed=measureNanoTime { for (count in 1..captures.size) check(captures.subList(0,count).readableWorkCount() == count) }
 println("acquisition_counts=1000 captures=1000 passage_max=6000 elapsed_ms=${elapsed/1_000_000}")
}
''')
cp=':'.join(str(p) for p in deps.glob('*.jar') if not p.name.startswith('ktlint'))
cmd=['java','-Xmx650m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(out/'perf.jar')]+[str(p) for p in sorted(out.glob('*.kt'))]
c=subprocess.run(cmd,capture_output=True,text=True);(out/'compile.log').write_text(c.stdout+c.stderr)
if c.returncode: print(c.stdout+c.stderr);sys.exit(c.returncode)
start=time.monotonic();run=subprocess.run(['java','-ea','-Xmx512m','-cp',str(out/'perf.jar')+':'+cp,'dev.chungjungsoo.gptmobile.data.research.BenchmarkKt'],capture_output=True,text=True,timeout=170)
(out/'benchmark.log').write_text(run.stdout+run.stderr);(out/'receipt.json').write_text(json.dumps({'baseline':baseline,'scope':'Actual ResearchSourceDiversity and immutable capture class, cumulative counts from 1 through 1000 over the acquisition fixture passage. Excludes AndroidResearchWorkflow and all I/O.','source_sha256':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in out.glob('*.kt')},'compile_exit':c.returncode,'test_exit':run.returncode,'wall_seconds':time.monotonic()-start,'output':run.stdout+run.stderr},indent=2)+'\n');print(run.stdout+run.stderr);sys.exit(run.returncode)

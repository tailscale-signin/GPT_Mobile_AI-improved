from pathlib import Path
import argparse,hashlib,json,subprocess,sys
parser=argparse.ArgumentParser(description='Source-bound receipt, feasibility and pagination JVM tests; not Android qualification.')
parser.add_argument('--repo',type=Path,default=Path(__file__).resolve().parents[4])
parser.add_argument('--deps',type=Path,required=True)
parser.add_argument('--out',type=Path,required=True)
options=parser.parse_args()
repo=options.repo.resolve()
root=options.out.resolve()
src=root/'sources';src.mkdir(parents=True,exist_ok=True)
for old in src.glob('*.kt'):old.unlink()
deps=options.deps.resolve()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
whole=[base+n+'.kt' for n in ['github/GitHubReceiptLedger','github/GitHubConformanceFeasibility','agent/tool/GitHubPaginationBoundary','github/GitHubComparisonPage','github/GitHubInventoryQuery','github/GitHubPullRequestQuery','github/GitHubPullFileInventory','github/GitHubPaginationJournal']]+[test+n+'.kt' for n in ['github/GitHubReceiptLedgerTest','github/GitHubConformanceFeasibilityTest','agent/tool/GitHubPaginationCheckpointTest']]
hashes={}
for path in whole:
 b=(repo/path).read_bytes();hashes[path]=hashlib.sha256(b).hexdigest();(src/Path(path).name).write_bytes(b)
family=repo/(base+'github/GitHubOperationFamily.kt')
hashes[str(family.relative_to(repo))]=hashlib.sha256(family.read_bytes()).hexdigest()
family_source=family.read_text(); family_slice=family_source[family_source.index('internal fun String.githubOperationFamily'):family_source.index('internal fun String.isGatewayRepositoryTool')]
(src/'GitHubOperationFamily.kt').write_text('package dev.chungjungsoo.gptmobile.data.github\n'+family_slice)
state=repo/(base+'github/GitHubRepositoryStateStore.kt')
hashes[str(state.relative_to(repo))]=hashlib.sha256(state.read_bytes()).hexdigest()
digest=next(line for line in state.read_text().splitlines() if 'fun digest(value: String)' in line)
port='package dev.chungjungsoo.gptmobile.data.github\nimport java.security.MessageDigest\nimport kotlinx.serialization.json.JsonObject\ninternal class GitHubRepositoryStateStore {\n suspend fun read(scope:String,key:String):JsonObject? = error("Unexercised storage load")\n suspend fun update(scope:String,key:String,transform:(JsonObject?)->JsonObject):Unit = error("Unexercised storage update")\n suspend fun containsRetainedBody(scope:String,key:String):Boolean = error("Unexercised storage retention")\n companion object {\n'+digest+'\n }\n}\n'
(src/'GitHubRepositoryStateStore.kt').write_text(port)
compiler=[deps/(n+'.jar') for n in ['kotlin-compiler-embeddable-2.4.20','kotlin-stdlib-2.4.20','kotlin-script-runtime-2.4.20','kotlin-reflect-2.4.20','kotlinx-coroutines-core-jvm-1.11.0','annotations-26.0.2']]
cp=[deps/(n+'.jar') for n in ['kotlin-stdlib-2.4.20','annotations-26.0.2','kotlinx-serialization-json-jvm-1.11.0','kotlinx-serialization-core-jvm-1.11.0','kotlinx-coroutines-core-jvm-1.11.0','junit-4.13.2','hamcrest-core-1.3']]
cmd=['java','-Xmx650m','-cp',':'.join(map(str,compiler)),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',':'.join(map(str,cp)),'-d',str(root/'tests.jar')]+list(map(str,src.glob('*.kt')))
result=subprocess.run(cmd,capture_output=True,text=True);(root/'compile.log').write_text(result.stdout+result.stderr)
print('compile',result.returncode,flush=True)
manifest={'whole_sources':whole,'source_sha256':hashes,'compile_exit':result.returncode,'declaration_slices':[{'parent':str(family.relative_to(repo)),'compiled_file':'GitHubOperationFamily.kt','scope':'Exact operation-family normalizer.'},{'parent':str(state.relative_to(repo)),'compiled_file':'GitHubRepositoryStateStore.kt','scope':'Exact digest only. Repository-state I/O methods are throwing unused ports.'}],'scope':'Whole current receipt ledger, feasibility, pagination boundary/journal merge and query/coverage implementations. StateStore I/O is a throwing unused port; digest is exact source declaration. Does not qualify Android or actual persistence.'}
if result.returncode:print(result.stdout+result.stderr)
else:
 names=['dev.chungjungsoo.gptmobile.data.github.GitHubReceiptLedgerTest','dev.chungjungsoo.gptmobile.data.github.GitHubConformanceFeasibilityTest','dev.chungjungsoo.gptmobile.data.agent.tool.GitHubPaginationCheckpointTest']
 result=subprocess.run(['java','-ea','-Xmx400m','-cp',':'.join(map(str,[root/'tests.jar']+cp)),'org.junit.runner.JUnitCore']+names,capture_output=True,text=True)
 (root/'junit.log').write_text(result.stdout+result.stderr);print(result.stdout+result.stderr);manifest['junit_exit']=result.returncode;manifest['classes']=names
manifest['worktree_head']=subprocess.check_output(['git','rev-parse','HEAD'],cwd=repo,text=True).strip()
manifest['compiler_command']=cmd
manifest['recipe_sha256']=hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
manifest['toolchain_sha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in set(compiler+cp)}
manifest['compiled_source_sha256']={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in src.glob('*.kt')}
manifest['source_changed_after_snapshot']=[p for p,h in hashes.items() if hashlib.sha256((repo/p).read_bytes()).hexdigest()!=h]
(root/'manifest.json').write_text(json.dumps(manifest,indent=2)+'\n');sys.exit(result.returncode)

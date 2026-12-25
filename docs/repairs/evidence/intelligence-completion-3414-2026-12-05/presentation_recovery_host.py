from pathlib import Path
import hashlib,json,subprocess,sys
import argparse
parser=argparse.ArgumentParser(); parser.add_argument('--repo',type=Path,required=True); parser.add_argument('--deps',type=Path,required=True); parser.add_argument('--out',type=Path,required=True); args=parser.parse_args()
repo=args.repo
root=args.out
sources=root/'sources';sources.mkdir(parents=True,exist_ok=True)
production='app/src/main/kotlin/dev/chungjungsoo/gptmobile/'
tests='app/src/test/kotlin/dev/chungjungsoo/gptmobile/'
files=[production+p for p in ['data/agent/GitHubAssistantPresentation.kt','data/agent/ToolControlOutput.kt','data/github/GitHubReportFreshness.kt','data/github/GitHubReportRecovery.kt','data/agent/GitHubPublicProgress.kt','data/agent/ToolProgressTracker.kt','data/diagnostics/OutputPublication.kt']]+[tests+p for p in ['data/agent/GitHubAssistantPresentationTest.kt','data/github/GitHubReportFreshnessTest.kt','data/github/GitHubReportRecoveryTest.kt','data/agent/GitHubPublicProgressTest.kt']]
sha=lambda b:hashlib.sha256(b).hexdigest()
receipt={'scope':'Whole production presentation/progress/freshness/recovery helpers and whole behavior tests. Exact source TextDelta and OutputLineage declarations only. No full Android output-continuation session, verification-policy integration, Room, network, or provider execution qualification.','source_sha256':{},'whole_files':files,'declaration_slices':[]}
for rel in files:
 data=(repo/rel).read_bytes();(sources/Path(rel).name).write_bytes(data);receipt['source_sha256'][rel]=sha(data)
rel=production+'data/diagnostics/OutputFingerprint.kt';data=(repo/rel).read_text();prefix=data[:data.index('private val modelIdentifier')];(sources/'OutputLineage.kt').write_text(prefix);receipt['source_sha256'][rel]=sha(data.encode());receipt['declaration_slices'].append({'path':rel,'sha256':sha(prefix.encode()),'scope':'Exact output enums and lineage declaration; no fingerprint helpers'})
rel=production+'data/agent/AgentContracts.kt';data=(repo/rel).read_text();line=next(s for s in data.splitlines() if 'data class TextDelta(' in s);projection='package dev.chungjungsoo.gptmobile.data.agent\nsealed interface ProviderEvent {\n'+line+'\n}\n';(sources/'ProviderEvent.kt').write_text(projection);receipt['source_sha256'][rel]=sha(data.encode());receipt['declaration_slices'].append({'path':rel,'sha256':sha(projection.encode()),'scope':'Exact TextDelta declaration in a reduced event interface; unrelated events excluded'})
jars=sorted(args.deps.glob('*.jar'));jars=[p for p in jars if p.name!='ktlint.jar'];cp=':'.join(map(str,jars))
compile_cmd=['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(root/'tests.jar')]+list(map(str,sorted(sources.glob('*.kt'))))
receipt['compile_command']=compile_cmd
with (root/'compile.log').open('w') as out:r=subprocess.run(compile_cmd,stdout=out,stderr=subprocess.STDOUT)
receipt['compile_exit']=r.returncode
if r.returncode:
 print((root/'compile.log').read_text());(root/'receipt.json').write_text(json.dumps(receipt,indent=2));sys.exit(r.returncode)
classes=['dev.chungjungsoo.gptmobile.'+p for p in ['data.agent.GitHubAssistantPresentationTest','data.github.GitHubReportFreshnessTest','data.github.GitHubReportRecoveryTest','data.agent.GitHubPublicProgressTest']]
cmd=['java','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+classes;receipt['test_command']=cmd
with (root/'junit.log').open('w') as out:r=subprocess.run(cmd,stdout=out,stderr=subprocess.STDOUT)
receipt['test_exit']=r.returncode;receipt['junit']=(root/'junit.log').read_text();(root/'receipt.json').write_text(json.dumps(receipt,indent=2));print(receipt['junit']);sys.exit(r.returncode)

import os,json,subprocess,hashlib
from pathlib import Path
import argparse,tempfile
parser=argparse.ArgumentParser(description="Reproduce the scoped Kotlin host checks; no Android or live-provider qualification.")
parser.add_argument('--repo',type=Path,required=True)
parser.add_argument('--deps',type=Path,required=True,help="Directory of checksum-verified Kotlin/JUnit/serialization jars from gradle/verification-metadata.xml")
parser.add_argument('--out',type=Path)
args=parser.parse_args()
r=args.repo.resolve();d=args.deps.resolve();o=args.out.resolve() if args.out else Path(tempfile.mkdtemp(prefix='research-diversity-'))
o.mkdir(parents=True,exist_ok=True)
(o/'classes').mkdir(exist_ok=True)
e=(r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidence.kt').read_text();source=e[:e.index('data class ResearchClaim(')];source+='\n'+next(x for x in e.splitlines() if x.startswith('fun researchHash('))+'\n'+next(x for x in e.splitlines() if x.startswith('fun Collection<ResearchSource>.readableWorkCount'))+'\n';(o/'ResearchSource.kt').write_text(source)
w=(r/'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalResearchWorkflow.kt').read_text();shell=w[w.index('internal fun looksLikeConsentOrScriptShell'):w.index('private data class PageReadAttempt')];(o/'Challenge.kt').write_text('package dev.chungjungsoo.gptmobile.data.agent.tool\n'+shell)
(o/'GitHubPorts.kt').write_text('''package dev.chungjungsoo.gptmobile.data.github
import kotlinx.serialization.json.JsonObject
internal fun String.githubOperationFamily()=substringBefore("__")
internal object GitHubPolicyReadRecovery {const val AUTHORITY="authorization_revision_sha256"}
internal object GitHubEvidenceBook {fun digest(value:String)=java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}}
internal object GitHubReviewInventory {fun verifiedTotal(args:JsonObject,result:JsonObject,repository:String):Int?=error("Unexercised observation projection boundary")}
''')
files=['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/'+n+'.kt' for n in ['ResearchSourceDiversity','SourceIdentity','SourceContentValidator','ResearchBibliographyIdentity','ResearchSourcePolicy']]+['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubReviewRecoveryMemory.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchSourceDiversityTest.kt','app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/github/GitHubRecoveryProcedureQualificationTest.kt']
cp=os.pathsep.join(str(p) for p in d.glob('*.jar') if not p.name.startswith('ktlint'))
c=subprocess.run(['java','-Xmx768m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(o/'classes'),*[str(p) for p in o.glob('*.kt')],*[str(r/f) for f in files]],capture_output=True,text=True);(o/'compile.log').write_text(c.stdout+c.stderr);print('compile',c.returncode,c.stdout+c.stderr)
receipt={'scope':'Portable host: whole ResearchSourceDiversity, SourceIdentity, SourceContentValidator, ResearchBibliographyIdentity, ResearchSourcePolicy, GitHubReviewRecoveryMemory; exact ResearchSource/readableWorkCount/researchHash and challenge classifier slices. Does not qualify AndroidResearchWorkflow provider dispatch, full EvidenceBook, or actual independent publishers.','source_sha256':{f:hashlib.sha256((r/f).read_bytes()).hexdigest() for f in files+['app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/research/ResearchEvidence.kt','app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/LocalResearchWorkflow.kt']},'slice_sha256':{'ResearchSource':hashlib.sha256(source.encode()).hexdigest(),'Challenge':hashlib.sha256(shell.encode()).hexdigest()},'compile_exit':c.returncode}
if c.returncode==0:
 t=subprocess.run(['java','-ea','-Xmx512m','-cp',str(o/'classes')+os.pathsep+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.research.ResearchSourceDiversityTest','dev.chungjungsoo.gptmobile.data.github.GitHubRecoveryProcedureQualificationTest'],capture_output=True,text=True);(o/'test.log').write_text(t.stdout+t.stderr);print('test',t.returncode,t.stdout+t.stderr);receipt.update(test_exit=t.returncode,test_output=t.stdout+t.stderr)
(o/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n');raise SystemExit(receipt.get('test_exit',c.returncode))

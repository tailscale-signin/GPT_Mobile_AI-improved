from pathlib import Path
import hashlib,json,subprocess,sys
import argparse,tempfile
parser=argparse.ArgumentParser();parser.add_argument('--repo',type=Path,required=True);parser.add_argument('--deps',type=Path,required=True);parser.add_argument('--out',type=Path);parser.add_argument('--lane',choices=['baseline','fixed'],default='fixed');args=parser.parse_args()
lane=args.lane;repo=args.repo.resolve();deps=args.deps.resolve();root=args.out.resolve() if args.out else Path(tempfile.mkdtemp(prefix='policy-compatibility-'));root.mkdir(parents=True,exist_ok=True)
parent=(repo/'docs/repairs/evidence/intelligence-completion-2026-12-06/objective/build.py').read_text()
prefix=parent[:parent.index("classes=")]
prefix=prefix.replace("repo=Path('/workspace/scratch/8d9a3890e6da/repo')",'repo=Path('+repr(str(repo))+')')
prefix=prefix.replace("root=Path('/workspace/scratch/8d9a3890e6da/backlog-validation/objective-host')",'root=Path('+repr(str(root))+')')
prefix=prefix.replace("deps=Path('/workspace/scratch/9c85f625932e/intake/hostdeps')",'deps=Path('+repr(str(deps))+')')

exec(prefix)
legacy_revision='4ed495a612b2511e0219d045fc58867d4c6d6c00'
legacy_path=base+'agent/CombinedAnswerPolicy.kt'
legacy=subprocess.check_output(['git','show',legacy_revision+':'+legacy_path],cwd=repo,text=True)
legacyclass=between(legacy,'@Serializable\ndata class CombinedAnswerPolicy(', '\n/**\n * Visible prose v2:').replace('CombinedAnswerPolicy','LegacyCombinedAnswerPolicy')
legacy_source=header('agent')+'import kotlinx.serialization.Serializable\n'+legacyclass
(src/'LegacyPolicy.kt').write_text(legacy_source)
recovery_path=base+'agent/CombinedRecoverySnapshot.kt'
recovery=read(recovery_path) if lane=='fixed' else subprocess.check_output(['git','show','3d898725c214f9ab6c0e33634434d4fffbd2a31d:'+recovery_path],cwd=repo,text=True)
comparison=between(recovery,'            val compiledContract =','\n        }\n        require((modern')
probe=header('agent')+'''import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

private data class ProbeMessage(val content:String)
private data class PolicyProbeSnapshot(val userMessage:ProbeMessage,val history:List<ProbeMessage>,val answerContract:CombinedAnswerPolicy?)
private fun validatePolicy(policy:CombinedAnswerPolicy,request:String,prior:String?=null) {
 val snapshot=PolicyProbeSnapshot(ProbeMessage(request),listOfNotNull(prior?.let(::ProbeMessage)),policy)
'''+comparison+'''
}
class PolicyCompatibilityProbeTest {
 private val requests=listOf("Full task","Give a concise answer in at most 100 words.","Give a detailed explanation in at most 100 words.","Compare it with Portugal")
 @Test fun actualLegacyV4PolicyBytesRoundTripWithoutAddingResponseDetail() {
  for (request in requests) for (defaults in listOf(false,true)) {
   val json=Json { encodeDefaults=defaults }
   val old=LegacyCombinedAnswerPolicy.from(request,"History of Germany")
   val encoded=json.encodeToString(LegacyCombinedAnswerPolicy.serializer(),old)
   val current=json.decodeFromString(CombinedAnswerPolicy.serializer(),encoded)
   assertEquals(4,current.version)
   assertEquals(ResponseDetail.NORMAL,current.responseDetail)
   assertFalse(encoded.contains("responseDetail"))
   assertEquals(encoded,json.encodeToString(CombinedAnswerPolicy.serializer(),current))
  }
 }
 @Test fun historicalV4PoliciesStillMatchTheirAcceptedOriginalRequest() {
  for (request in requests) {
   val encoded=Json.encodeToString(LegacyCombinedAnswerPolicy.serializer(),LegacyCombinedAnswerPolicy.from(request,"History of Germany"))
   val old=Json.decodeFromString(CombinedAnswerPolicy.serializer(),encoded)
   validatePolicy(old,request,"History of Germany")
   assertEquals(encoded,Json.encodeToString(CombinedAnswerPolicy.serializer(),old))
  }
 }
 @Test fun changedV4ConstraintsAreNotGrandfathered() {
  val request="Give a detailed explanation in at most 100 words."
  val encoded=Json.encodeToString(LegacyCombinedAnswerPolicy.serializer(),LegacyCombinedAnswerPolicy.from(request))
  val old=Json.decodeFromString(CombinedAnswerPolicy.serializer(),encoded)
  for (altered in listOf(old.copy(maximumWords=101),old.copy(responseDetail=ResponseDetail.DETAILED))) {
   val failure=assertThrows(IllegalArgumentException::class.java) { validatePolicy(altered,request) }
   assertEquals("The saved answer contract changed.",failure.message)
  }
 }
 @Test fun versionFiveIsExactAndUnknownNewerVersionsFailClosed() {
  val request="Give a detailed explanation in at most 100 words."
  val current=CombinedAnswerPolicy.from(request)
  assertEquals(5,current.version)
  assertEquals(ResponseDetail.DETAILED,current.responseDetail)
  val encoded=Json.encodeToString(CombinedAnswerPolicy.serializer(),current)
  assertEquals(current,Json.decodeFromString(CombinedAnswerPolicy.serializer(),encoded))
  validatePolicy(current,request)
  for (altered in listOf(current.copy(responseDetail=ResponseDetail.CONCISE),current.copy(version=6))) {
   assertThrows(IllegalArgumentException::class.java) { validatePolicy(altered,request) }
  }
 }
}
'''
(src/'PolicyCompatibilityProbeTest.kt').write_text(probe)
# Preserve the first three whole existing answer-policy test methods, excluding only the
# continuation-budget test whose full provider protocol owner is outside this host scope.
p=read(test+'agent/CombinedAnswerPolicyTest.kt')
policy_tests=p[:p.index('    @Test fun requestedLengthControlsContinuationAllowanceEvenWithHugeContributorCorpus()')]+'}\n'
(src/'CombinedAnswerPolicyTest.kt').write_text(policy_tests)
slices.append({'source':test+'agent/CombinedAnswerPolicyTest.kt','compiled':'CombinedAnswerPolicyTest.kt','sha256':hashlib.sha256(policy_tests.encode()).hexdigest()})
p=read(test+'agent/CombinedTaskRegressionTest.kt')
methods=between(p,'    @Test fun explicitNewSubjectDoesNotInheritAConjunctionOrRewriteVerb()', '\n    private val germany =')
methods+=between(p,'    @Test fun followUpResolvesBothSubjectsWithoutTreatingNewTaskAsContinuation()', '\n    @Test fun coverageCompressionKeepsPeriodsWithoutRepeatingSubjectWords()')
portugal=next(l for l in p.splitlines() if l.startswith('    private val portugal ='))
contract_tests=header('agent')+'import org.junit.Assert.*\nimport org.junit.Test\nclass ExistingTaskContractCasesTest {\n'+portugal+'\n'+methods+'\n}\n'
(src/'ExistingTaskContractCasesTest.kt').write_text(contract_tests)
slices.append({'source':test+'agent/CombinedTaskRegressionTest.kt','compiled':'ExistingTaskContractCasesTest.kt','sha256':hashlib.sha256(contract_tests.encode()).hexdigest()})
for name,value in ports.items():(src/name).write_text(value)
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if 'ktlint' not in p.name)
cmd=['java','-Xmx700m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-Xplugin='+str(deps/'kotlin-serialization-compiler-plugin-embeddable-2.4.20.jar'),'-d',str(root/'tests.jar')]+[str(p) for p in sorted(src.glob('*.kt'))]
r=subprocess.run(cmd,text=True,capture_output=True);(root/'compile.log').write_text(r.stdout+r.stderr)
tcmd=['java','-ea','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.agent.PolicyCompatibilityProbeTest','dev.chungjungsoo.gptmobile.data.agent.CombinedAnswerPolicyTest','dev.chungjungsoo.gptmobile.data.agent.ExistingTaskContractCasesTest']
t=subprocess.run(tcmd,text=True,capture_output=True) if r.returncode==0 else None
out=(t.stdout+t.stderr) if t else r.stdout+r.stderr
(root/'junit.log').write_text(out)
receipt=dict(scope='Actual legacy v4 policy class and current policy/task/request/response-detail sources compiled with real serialization plugin. Exact CombinedRecoverySnapshot contract-comparison block; only snapshot/message holders for that block are ports. Three unchanged answer-policy tests and three unchanged task-contract tests are source slices. This does not execute full CombinedRecoverySnapshot owner, sealed snapshot/Room recovery, Android or provider routes; those three new native regression tests require hosted Android.',lane=lane,source_sha256=hashes,whole_sources=whole,slices=slices,legacy_policy=dict(revision=legacy_revision,path=legacy_path,source_sha256=hashlib.sha256(legacy.encode()).hexdigest(),renamed_class_sha256=hashlib.sha256(legacy_source.encode()).hexdigest()),recovery_comparison=dict(path=recovery_path,revision='working_tree' if lane=='fixed' else '3d898725c214f9ab6c0e33634434d4fffbd2a31d',source_sha256=hashlib.sha256(recovery.encode()).hexdigest(),slice_sha256=hashlib.sha256(comparison.encode()).hexdigest()),ports={name:hashlib.sha256(v.encode()).hexdigest() for name,v in ports.items()},probe_sha256=hashlib.sha256(probe.encode()).hexdigest(),compile_command=cmd,test_command=tcmd,compile_exit=r.returncode,test_exit=t.returncode if t else None,junit=out)
(root/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(out);sys.exit(r.returncode or (t.returncode if t else 1))

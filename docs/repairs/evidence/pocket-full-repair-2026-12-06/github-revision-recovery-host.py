from pathlib import Path
import argparse, hashlib, json, re, subprocess
p=argparse.ArgumentParser()
p.add_argument('--repo',type=Path,required=True)
p.add_argument('--deps',type=Path,required=True)
p.add_argument('--out',type=Path,required=True)
p.add_argument('--revision')
a=p.parse_args()
src=a.out/'sources';src.mkdir(parents=True,exist_ok=True)
for f in src.glob('*.kt'): f.unlink()
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/'
test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
hashes,whole,slices,ports={},[],[],{}
def read(path):
    value=subprocess.check_output(['git','show',a.revision+':'+path],cwd=a.repo,text=True) if a.revision and not path.startswith(test) else (a.repo/path).read_text()
    hashes[path]=hashlib.sha256(value.encode()).hexdigest();return value
exec((a.repo/'docs/repairs/evidence/github-conformance-delivery-search-2026-11-28/conformance-and-fixtures/helpers.py').read_text())
for name in ['GitHubEffectiveRecovery','GitHubIntegrationRunContext','GitHubEvidenceOrigin','GitHubAcceptancePublicationEvidence']:
    add(base+'github/'+name+'.kt')
part(base+'github/GitHubOperationFamily.kt','GitHubOperationFamily.kt',lambda s:header('github')+between(s,'internal fun String.githubOperationFamily','internal fun String.isGatewayRepositoryTool'),'Exact operation-family classification.')
part(base+'github/GitHubExecutionLedger.kt','GitHubExecutionLedger.kt',lambda s:header('github')+'internal object GitHubExecutionLedger {\n'+block(s,'    fun hasPrimaryFailure(')+'\n'+line(s,'private fun JsonObject.text(')+'\n}\n','Exact primary-failure classifier.')
part(base+'github/GitHubVerificationCheckpoint.kt','GitHubVerificationCheckpoint.kt',lambda s:header('github')+'internal object GitHubVerificationCheckpoint {\n'+line(s,'const val INPUT_SCHEMA')+'\n'+line(s,'const val INPUT_KEY')+'\n'+block(s,'    fun canVerify(')+'\n'+line(s,'private fun JsonObject.text(')+'\n'+line(s,'private fun JsonObject.number(')+'\n}\n','Exact verifier eligibility gate and identity constants.')
part(base+'github/GitHubTransportRecovery.kt','GitHubTransportRecovery.kt',lambda s:header('github')+'internal object GitHubTransportRecovery {\n'+between(s,'    val codes =','    fun waitBlocker(')+'\n}\n','Exact transport code inventory.')
part(base+'github/GitHubPolicyReadRecovery.kt','GitHubPolicyReadRecovery.kt',lambda s:header('github')+'internal object GitHubPolicyReadRecovery {\n'+line(s,'const val AUTHORITY')+'\n}\n','Exact authority receipt field name.')
part(base+'agent/ProviderRecoveryFailure.kt','ProviderRecoveryFailure.kt',lambda s:header('agent')+'internal object ProviderRecoveryFailure {\n'+line(s,'val CODES =')+'\n}\n','Exact local provider recovery codes.')
port('UnexercisedReview.kt',header('github')+'internal object GitHubReviewComparison { fun resumableInventoryCheckpoint(report:JsonObject):Boolean = error("Unexercised saved inventory") }\n','Throwing unrelated saved-inventory predicate.')
port('UnexercisedPublication.kt',header('permissions')+'internal object GitHubAuthorizationBoundary { fun isReplayableRead(tool:String,args:JsonObject):Boolean = error("Unexercised publication") }\n','Throwing classification used only by the unrelated publicationText formatter; no dispatch/authorization is simulated.')

def recoveryTest(s):
    method=block(s,'    @Test fun invalidatedRevisionCannotResumeThroughAnOlderGenericAcceptanceFailure(')
    method='\n'.join(l for l in method.splitlines() if 'GitHubExecutionContinuation.canResume' not in l and 'GitHubTaskLifecycle.acceptanceFailureDetails' not in l)
    return header('github')+'import org.junit.Assert.*\nimport org.junit.Test\nclass GitHubRevisionRecoveryHostTest {\n'+method+'\nprivate fun json(value:String)=Json.parseToJsonElement(value).jsonObject\n}\n'
part(test+'github/GitHubEffectiveRecoveryTest.kt','GitHubRevisionRecoveryHostTest.kt',recoveryTest,'Exact new invalidation regression body, excluding two wrapper-only assertions against ExecutionContinuation and TaskLifecycle; full wrapper test remains the Android JVM gate. All resolve/attach/precedence assertions retained unchanged.')
contextMethods=['changedHeadInvalidatesInsteadOfRebindingEvenIfItLaterReturns','ownedFixtureAndExplicitReadSourceDoNotRebaseSelectedHead','authorizationChangeInvalidatesTheOriginalRun','initialStatusFromAnotherBranchCannotLockTheRequestedTarget']
part(test+'github/GitHubCapabilityConformanceTest.kt','GitHubRevisionContextHostTest.kt',lambda s:header('github')+'import org.junit.Assert.*\nimport org.junit.Test\nclass GitHubRevisionContextHostTest {\n'+between(s,'    private val sha =','    private fun row(')+'\n'+'\n'.join(block(s,'    @Test fun '+name+'(') for name in contextMethods)+'\n}\n','Exact four context behavior tests and their source fixture; unrelated capability matrix tests excluded.')
cp=':'.join(str(j) for j in sorted(a.deps.glob('*.jar')))
compileCmd=['java','-Xmx512m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(a.out/'classes')]+list(map(str,src.glob('*.kt')))
r=subprocess.run(compileCmd,capture_output=True,text=True);(a.out/'compile.log').write_text(r.stdout+r.stderr)
receipt={'scope':'Whole current EffectiveRecovery, IntegrationRunContext, EvidenceOrigin, AcceptancePublicationEvidence; exact supporting declarations and five behavioral regression methods. Explicit throwing ports and test exclusions listed. No Android coordinator, native transport, durable journal restart, or conformance completion qualification.','whole':whole,'slices':slices,'ports':ports,'source_hashes':hashes,'compiled_hashes':{f.name:hashlib.sha256(f.read_bytes()).hexdigest() for f in src.glob('*.kt')},'revision':a.revision,'compile_exit':r.returncode,'compiler_command':compileCmd}
print(r.stdout+r.stderr)
if r.returncode==0:
    cmd=['java','-ea','-cp',str(a.out/'classes')+':'+cp,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.github.GitHubRevisionRecoveryHostTest','dev.chungjungsoo.gptmobile.data.github.GitHubRevisionContextHostTest']
    r=subprocess.run(cmd,capture_output=True,text=True);(a.out/'junit.log').write_text(r.stdout+r.stderr);receipt['junit_exit']=r.returncode;receipt['test_command']=cmd;print(r.stdout+r.stderr)
(a.out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
raise SystemExit(r.returncode)

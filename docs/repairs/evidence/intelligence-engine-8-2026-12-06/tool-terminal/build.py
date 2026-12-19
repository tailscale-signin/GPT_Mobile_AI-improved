from pathlib import Path
import argparse,hashlib,json,subprocess,tempfile
p=argparse.ArgumentParser();p.add_argument('--repo',type=Path,required=True);p.add_argument('--deps',type=Path,required=True);p.add_argument('--out',type=Path);a=p.parse_args()
repo=a.repo;deps=a.deps;root=a.out or Path(tempfile.mkdtemp(prefix='tool-terminal-'));root.mkdir(parents=True,exist_ok=True);src=root/'sources';src.mkdir(exist_ok=True)
base='app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/';test='app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/'
files=[base+'agent/GitHubTerminalDelivery.kt',base+'github/GitHubFailurePresentation.kt',base+'github/GitHubFinalExplanation.kt',base+'github/GitHubExplanationSources.kt',base+'context/TextTokenEstimate.kt',base+'diagnostics/DiagnosticInvocationCoverage.kt',test+'github/GitHubFinalExplanationTest.kt',test+'github/GitHubExplanationSourcesTest.kt',test+'github/GitHubFailurePresentationTest.kt',test+'diagnostics/DiagnosticInvocationCoverageTest.kt']
port_files=sorted((Path(__file__).parent/'ports').glob('*.kt'))
source=(repo/(test+'agent/GitHubTerminalDeliveryTest.kt')).read_text();names=['fallbackExplainsExpiredAllowanceBeforeShowingItsTechnicalDetails','fallbackExplainsExtractionRecoveryWithoutReenteringTheModelOrReplacingFailure'];slices=[]
for name in names:
 start=source.index('    @Test fun '+name);end=source.find('\n    @Test',start+1);part=source[start:end if end>=0 else source.rfind('\n}')];slices.append(part.replace('= runTest {','= runBlocking {'))
new_test='''
    @Test fun pendingBatchCannotReenterSessionAndRetainsTheUncertaintyWarning() = runBlocking {
        val failure=ProviderEvent.Failed("Pending local batch",errorCode="OUTPUT_CONTINUATION_PENDING_TOOLS",taskOutcome="PARTIAL")
        val events=flowOf(provider(failure)).withGitHubTerminalDelivery(true) { error("Uncertain batch cannot reenter provider session") }.toList().filterIsInstance<AgentRunEvent.Provider>().map { it.event }
        assertSame(failure,events.last())
        assertFalse(events.any { it is ProviderEvent.Completed })
        val text=events.filterIsInstance<ProviderEvent.TextDelta>().single().text
        assertTrue(text.contains("uncertain writes must not be repeated"))
        assertTrue(text.contains("saved receipts and remote outcomes"))
    }
'''
body='package dev.chungjungsoo.gptmobile.data.agent\nimport kotlinx.coroutines.runBlocking\nimport kotlinx.coroutines.flow.flowOf\nimport kotlinx.coroutines.flow.toList\nimport kotlinx.serialization.json.*\nimport org.junit.Assert.*\nimport org.junit.Test\nclass TerminalPresentationHostTest {\nprivate fun provider(event:ProviderEvent)=AgentRunEvent.Provider(event)\n'+'\n'.join(slices)+new_test+'\n}\n';(src/'TerminalPresentationHostTest.kt').write_text(body)
cp=':'.join(str(p) for p in sorted(deps.glob('*.jar')) if not p.name.startswith('ktlint'))
cmd=['java','-Xmx650m','-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',str(root/'tests.jar')]+[str(p) for p in port_files]+[str(src/'TerminalPresentationHostTest.kt')]+[str(repo/p) for p in files]
c=subprocess.run(cmd,capture_output=True,text=True);(root/'compile.log').write_text(c.stdout+c.stderr)
classes=['agent.TerminalPresentationHostTest','github.GitHubFinalExplanationTest','github.GitHubExplanationSourcesTest','github.GitHubFailurePresentationTest','diagnostics.DiagnosticInvocationCoverageTest'];run=['java','-ea','-Xmx256m','-cp',str(root/'tests.jar')+':'+cp,'org.junit.runner.JUnitCore']+['dev.chungjungsoo.gptmobile.data.'+n for n in classes];t=subprocess.run(run,capture_output=True,text=True) if c.returncode==0 else None
output=t.stdout+t.stderr if t else c.stdout+c.stderr;(root/'junit.log').write_text(output)
(root/'receipt.json').write_text(json.dumps({'scope':'Whole current GitHubTerminalDelivery Flow and failure/explanation/invocation-coverage implementations. Complete FinalExplanation, ExplanationSources, FailurePresentation and DiagnosticInvocationCoverage test classes; two exact terminal test bodies with runBlocking wrapper plus explicit pending-batch/no-session-reentry regression. External agent/network/diagnostic/data boundaries are declared ports; partial-report observation parsing, exceptions, rate-limit and authority classification, Android/Room and full sessions are not qualified.','source_sha256':{p:hashlib.sha256((repo/p).read_bytes()).hexdigest() for p in files+[test+'agent/GitHubTerminalDeliveryTest.kt']},'terminal_test_methods':names,'terminal_test_body_sha256':hashlib.sha256(body.encode()).hexdigest(),'port_sha256':{p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in port_files},'compile_command':cmd,'test_command':run,'compile_exit':c.returncode,'test_exit':t.returncode if t else None,'junit':output},indent=2)+'\n');print(output);print('Evidence:',root);raise SystemExit(c.returncode or (t.returncode if t else 1))

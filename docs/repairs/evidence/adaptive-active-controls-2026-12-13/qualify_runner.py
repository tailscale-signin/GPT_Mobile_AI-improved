#!/usr/bin/env python3
"""Execute exact AgentRunner boundary methods with explicit loop/transport/DB ports."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

repo, deps, out = map(Path, sys.argv[1:4])
negative = sys.argv[4] if len(sys.argv) > 4 else None
out.mkdir(parents=True, exist_ok=True)
main = repo / 'app/src/main/kotlin/dev/chungjungsoo/gptmobile'
runner = main / 'data/agent/AgentRunner.kt'
source = runner.read_text()
blocks = {}
def part(name, begin, end):
    assert source.count(begin) == 1 and source.count(end) == 1
    blocks[name] = source[source.index(begin):source.index(end)]
    return blocks[name]

methods = part('controlled_boundaries', '    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.applyIntelligenceBoundary(', '    private suspend fun recordFittedGitHubCatalog(')
methods += part('ordinary_completion', '    private data class EmptyRoundRecovery(', '    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentRunEvent>.finishFromRetained(')
methods += part('round_result', '    private data class RoundResult(', '    private fun recoverableRoundFailure(')
timeout = part('timeout_settlement', '            val activeControl = kotlinx.coroutines.currentCoroutineContext()[IntelligenceRunControlScope]?.takeIf { it.owner.runId == diagnosticRunId }', '            if (limits.githubTask && acceptedRemainingMillis == runTimeoutMillis) {')
if negative == 'ignore_pending_pages':
    old = ' || state.savedResultRecovery.pendingSavedPageDeliveries(exchanges, state.deliveredResultDigests).isNotEmpty()'
    assert old in methods
    methods = methods.replace(old, '', 1)
elif negative == 'automatic_preparation':
    old = 'val preparation = if (state.intelligenceRequest != null) {'
    assert old in methods
    methods = methods.replace(old, 'val preparation = if (false && state.intelligenceRequest != null) {', 1)
elif negative:
    raise ValueError(negative)

ports = r'''package dev.chungjungsoo.gptmobile.data.agent
import kotlin.coroutines.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import dev.chungjungsoo.gptmobile.data.diagnostics.*
import dev.chungjungsoo.gptmobile.data.network.WorkerRequestBudget
sealed interface ProviderEvent {
 data class TextDelta(val text:String, val lineage:OutputLineage=OutputLineage()): ProviderEvent
 data class ToolCall(val callId:String="call"): ProviderEvent
 data class Failed(val message:String, val errorCode:String?=null, val transportComplete:Boolean=false, val taskOutcome:String?=null, val failureDetails:JsonObject?=null, val invocationId:String?=null): ProviderEvent
 data object Completed: ProviderEvent
}
sealed interface AgentRunEvent {
 data class Notice(val message:String,val persistent:Boolean=false): AgentRunEvent
 data class Provider(val event:ProviderEvent): AgentRunEvent
}
data class AgentToolDefinition(val name:String="tool",val description:String="definition")
class AgentToolExchange
interface AgentTool
interface AgentProviderSession {
 val handlesToolsInternally:Boolean get()=false
 val handlesToolResultRecovery:Boolean get()=false
 fun streamRound(tools:List<AgentToolDefinition>,exchanges:List<AgentToolExchange>):Flow<ProviderEvent>
}
class AutomaticRead
class GitHubCiInvestigationRecovery
class ProgressDeadlineOutcome
object ToolFailureMetadata { val authorityStopCodes=setOf("AUTHORITY_RETIRED") }
object ToolResultEnvelope { fun isAuthorizationRejection(code:String?)=code=="AUTHORIZATION_REJECTED" }
class LocalMemoryWaitScope(var taskDeadlineMillis:Long?=null):AbstractCoroutineContextElement(Key) { companion object Key:CoroutineContext.Key<LocalMemoryWaitScope> }
object GitHubReplayRecovery { class State(var pending:Boolean=false) { fun pendingSavedPageDeliveries(exchanges:List<AgentToolExchange>, digests:Map<String,String>) = if(pending) mapOf("required-page" to "digest") else emptyMap() } }
data class Requested(val singlePass:Boolean=false)
data class Combined(val requested:Requested=Requested())
data class Limits(val maxRounds:Int=2,val githubTask:Boolean=false,val combined:Combined?=null)

internal class BoundaryHarness(private val limits:Limits=Limits()) {
 private val remainingTaskMillis:(()->Long)?={60_000L}
 private val diagnosticRunId="runner-boundary"
 private val checkpoint:Checkpoint?=Checkpoint()
 var physicalRequests=0
 var automaticPreparations=0
 var collectedRounds=0
 val finishes get()=checkpoint!!.finishes
 val outcomes=mutableListOf<IntelligenceRunOutcome>()
 private class Checkpoint { var finishes=0; suspend fun finish(){finishes++} }
 private class LoopState(val intelligenceControl:IntelligenceRunControlScope) {
  val restoredCalls=mutableListOf<ProviderEvent.ToolCall>()
  var retainedUnknownOutcome=false
  val unknownOutcomes=mutableSetOf<String>()
  val savedResultRecovery=GitHubReplayRecovery.State()
  val deliveredResultDigests=mutableMapOf<String,String>()
  var rounds=1
  var intelligenceRequest:IntelligenceRunRequestScope?=null
  var intelligenceOriginalAnswer:RoundResult?=null
  var finalResponseRequested=false
  var exposedDefinitions=listOf(AgentToolDefinition())
  var executableToolByName=emptyMap<String,AgentTool>()
  val consumedCallIds=mutableSetOf<String>()
  val recoveryState=RoundRecoveryState()
  var emptyAnswerRecoveryAttempted=false
  val admittedReplayLimit=1024
  val savedPageReading:JsonObject?=null
 }
 private suspend fun FlowCollector<AgentRunEvent>.collectRound(session:AgentProviderSession, definitions:List<AgentToolDefinition>, exchanges:List<AgentToolExchange>, remainingObserved:Int, successfulSearch:Boolean, searchNames:Set<String>, consumed:MutableSet<String>, digests:MutableMap<String,String>, unknown:Boolean, replay:Int, savedPageReading:JsonObject?, intelligenceRequest:IntelligenceRunRequestScope?, captureIntelligenceAnswer:Boolean, physicalBudget:WorkerRequestBudget?):RoundResult {
  collectedRounds++
  check(definitions.isEmpty() && remainingObserved==0)
  var round=RoundResult()
  try {
   session.streamRound(definitions,exchanges).flowOn(requireNotNull(intelligenceRequest)+requireNotNull(physicalBudget)).collect { event ->
    round=when(event) {
     is ProviderEvent.TextDelta -> round.copy(textEmitted=true,intelligenceAnswer=event.text)
     is ProviderEvent.ToolCall -> round.copy(calls=round.calls+event)
     is ProviderEvent.Failed -> round.copy(failure=event.message,errorCode=event.errorCode)
     ProviderEvent.Completed -> round.copy(completed=true)
    }
   }
  } catch(cancelled:CancellationException) { throw cancelled }
    catch(failure:java.io.IOException) { round=round.copy(failure=failure.message,errorCode="POLICY_BLOCKED") }
  return round
 }
 private suspend fun FlowCollector<AgentRunEvent>.prepareLoopRound(session:AgentProviderSession,toolByName:Map<String,AgentTool>,exchanges:MutableList<AgentToolExchange>,state:LoopState,ci:GitHubCiInvestigationRecovery,limit:Int,dynamic:()->List<AgentTool>,select:(List<AgentToolDefinition>)->List<AgentToolDefinition>,schema:Long,completed:MutableSet<String>):LoopRoundPreparation {
  automaticPreparations++
  return LoopRoundPreparation.Stop
 }
 private suspend fun FlowCollector<AgentRunEvent>.processLoopRound(session:AgentProviderSession,toolByName:Map<String,AgentTool>,exchanges:MutableList<AgentToolExchange>,state:LoopState,ci:GitHubCiInvestigationRecovery,limit:Int,dynamic:()->List<AgentTool>,select:(List<AgentToolDefinition>)->List<AgentToolDefinition>,schema:Long,completed:MutableSet<String>,prepared:PreparedLoopRound):Boolean = finishIntelligenceRound(session,state,prepared.round,exchanges)
 private suspend fun instructFinalResponse(exchanges:MutableList<AgentToolExchange>, consumed:MutableSet<String>) { error("Unexpected recovery") }
 private suspend fun FlowCollector<AgentRunEvent>.finishFromRetained(session:AgentProviderSession, failure:ProviderEvent.Failed, retained:Boolean) { emit(AgentRunEvent.Provider(failure)) }
 suspend fun run(action:IntelligenceRunAction=IntelligenceRunAction.THINK_DEEPER,pending:Boolean=false,unknown:Boolean=false,exhausted:Boolean=false,oversized:Boolean=false,latePending:Boolean=false,lateUnknown:Boolean=false,provider:String="success",timeout:Boolean=false):List<AgentRunEvent> {
  val owner=IntelligenceRunIdentity(diagnosticRunId,7,11,12,"primary",5)
  val control=IntelligenceRunControlScope(owner,IntelligenceEffort.FAST,{_,_->true},{true},resolve={_,_,outcome->outcomes+=outcome;true})
  check(control.claim(owner.runId,true))
  check(control.request(requireNotNull(control.snapshot()),action))
  val state=LoopState(control).also { it.savedResultRecovery.pending=pending;it.retainedUnknownOutcome=unknown; if(exhausted)it.rounds=limits.maxRounds }
  val exchanges=mutableListOf<AgentToolExchange>()
  val session=object:AgentProviderSession {
   override fun streamRound(tools:List<AgentToolDefinition>,exchanges:List<AgentToolExchange>)=flow {
    check(tools.isEmpty())
    val budget=requireNotNull(currentCoroutineContext()[WorkerRequestBudget])
    budget.acquireRequest();physicalRequests++
    when(provider) {
     "retry" -> { budget.acquireRequest();physicalRequests++;error("second physical attempt reached network") }
     "refused" -> emit(ProviderEvent.Failed("Provider refused optional review",errorCode="POLICY_BLOCKED"))
     "authority" -> emit(ProviderEvent.Failed("Authority retired",errorCode="AUTHORITY_RETIRED"))
     "tool" -> { emit(ProviderEvent.ToolCall());emit(ProviderEvent.Completed) }
     "timeout" -> awaitCancellation()
     else -> { emit(ProviderEvent.TextDelta("Bounded completed review."));emit(ProviderEvent.Completed) }
    }
   }
  }
  val original=RoundResult(completed=true,textEmitted=true,intelligenceAnswer=if(oversized) "x".repeat(32769) else "Validated original answer.")
  return withContext(control) {
   flow {
    val proceed=applyIntelligenceBoundary(state,exchanges,if(action==IntelligenceRunAction.THINK_DEEPER)original else null)
    if(!proceed)return@flow
    if(state.intelligenceRequest==null) {
     recoverRoundWithoutCalls(session,original,exchanges,state.consumedCallIds,emptyList(),state.recoveryState,false,true)
     return@flow
    }
    state.savedResultRecovery.pending=state.savedResultRecovery.pending||latePending
    state.retainedUnknownOutcome=state.retainedUnknownOutcome||lateUnknown
    val completed=if(timeout) withTimeoutOrNull(20) {
     try { executeLoopRound(session,emptyMap(),exchanges,state,GitHubCiInvestigationRecovery(),0,{emptyList()},{it},0,mutableSetOf());true } finally { control.retire() }
    } else { executeLoopRound(session,emptyMap(),exchanges,state,GitHubCiInvestigationRecovery(),0,{emptyList()},{it},0,mutableSetOf());true }
    if(completed==null) {
__TIMEOUT__
     emit(AgentRunEvent.Provider(ProviderEvent.Failed("Original deadline exhausted",errorCode="TIMEOUT")))
    }
   }.toList()
  }
 }
__METHODS__
}
'''.replace('__METHODS__', methods).replace('__TIMEOUT__', timeout)
tests = r'''package dev.chungjungsoo.gptmobile.data.agent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
class BoundaryTest {
 private fun terminal(events:List<AgentRunEvent>)=(events.last() as AgentRunEvent.Provider).event
 @Test fun completedReviewUsesOrdinaryCompletion()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run()) is ProviderEvent.Completed);assertEquals(1,h.finishes);assertEquals(1,h.physicalRequests);assertEquals(0,h.automaticPreparations);assertEquals(listOf(IntelligenceRunOutcome.REVIEW_COMPLETED),h.outcomes) }
 @Test fun refusalPreservesOriginalCompletion()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(provider="refused")) is ProviderEvent.Completed);assertEquals(1,h.finishes);assertEquals(listOf(IntelligenceRunOutcome.REVIEW_DECLINED),h.outcomes) }
 @Test fun returnedToolCannotExecute()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(provider="tool")) is ProviderEvent.Completed);assertEquals(0,h.automaticPreparations);assertEquals(listOf(IntelligenceRunOutcome.REVIEW_DECLINED),h.outcomes) }
 @Test fun finishRemainsPartial()=runBlocking { val h=BoundaryHarness();assertEquals("PARTIAL",(terminal(h.run(action=IntelligenceRunAction.FINISH_NOW)) as ProviderEvent.Failed).taskOutcome);assertEquals(0,h.finishes);assertEquals(1,h.physicalRequests);assertEquals(listOf(IntelligenceRunOutcome.FINISHED_PARTIAL),h.outcomes) }
 @Test fun pendingPageRefusesEvenWithoutAnotherRound()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(pending=true,exhausted=true)) is ProviderEvent.Failed);assertEquals(0,h.finishes);assertEquals(0,h.physicalRequests) }
 @Test fun pendingPageRefusesEvenWithOversizedOriginal()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(pending=true,oversized=true)) is ProviderEvent.Failed);assertEquals(0,h.finishes);assertEquals(0,h.physicalRequests) }
 @Test fun newPendingPageCannotStartAutomaticReads()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(latePending=true)) is ProviderEvent.Failed);assertEquals(0,h.finishes);assertEquals(0,h.physicalRequests);assertEquals(0,h.automaticPreparations) }
 @Test fun newUnknownOutcomePreventsReviewDispatch()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(lateUnknown=true)) is ProviderEvent.Failed);assertEquals(0,h.finishes);assertEquals(0,h.physicalRequests) }
 @Test fun unknownMutationCannotBeFinalized()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(action=IntelligenceRunAction.FINISH_NOW,unknown=true)) is ProviderEvent.Failed);assertEquals(0,h.finishes);assertEquals(0,h.physicalRequests) }
 @Test fun authorityLossDoesNotPublishSuccess()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(provider="authority")) is ProviderEvent.Failed);assertEquals(0,h.finishes) }
 @Test fun physicalRetryIsRefusedBeforeNetwork()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(provider="retry")) is ProviderEvent.Completed);assertEquals(1,h.physicalRequests);assertEquals(listOf(IntelligenceRunOutcome.REVIEW_DECLINED),h.outcomes) }
 @Test fun timeoutSettlesOriginalOnlyWithoutFinishingCheckpoint()=runBlocking { val h=BoundaryHarness();assertTrue(terminal(h.run(provider="timeout",timeout=true)) is ProviderEvent.Completed);assertEquals(1,h.physicalRequests);assertEquals(0,h.finishes);assertEquals(listOf(IntelligenceRunOutcome.REVIEW_DECLINED),h.outcomes) }
}
'''
files = {
 'BoundaryHarness.kt': ports,
 'BoundaryTest.kt': tests,
 'Diagnostics.kt': '''package dev.chungjungsoo.gptmobile.data.diagnostics
enum class OutputOrigin { APPLICATION_REPORT }
data class OutputLineage(val origin:OutputOrigin=OutputOrigin.APPLICATION_REPORT)
object AppLogRecorder { fun record(tag:String,message:String,level:String="I") {} }
''',
 'Network.kt': 'package dev.chungjungsoo.gptmobile.data.network\nclass ProviderLimitDecision\n'
}
for name, body in files.items(): (out / name).write_text(body.rstrip() + '\n')
sources = [main / 'data/agent/IntelligenceEffort.kt',main / 'data/agent/IntelligenceRunControl.kt',main / 'data/network/WorkerRequestBudget.kt',main / 'data/context/RequestDeadlineReceipt.kt']
jars = sorted(deps.glob('*.jar'))
classpath = ':'.join(map(str,jars))
classes=out/'classes'; classes.mkdir(exist_ok=True)
command=['java','-Xmx768m','-cp',classpath,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','21','-classpath',classpath,'-d',str(classes),*map(str,sources),*map(str,[out/name for name in files])]
compiled=subprocess.run(command,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
(out/'compile.log').write_text(compiled.stdout.rstrip()+'\n')
print('compile',compiled.returncode)
if compiled.returncode:
 print(compiled.stdout[-16000:]); sys.exit(compiled.returncode)
result=subprocess.run(['java','-Xmx512m','-cp',str(classes)+':'+classpath,'org.junit.runner.JUnitCore','dev.chungjungsoo.gptmobile.data.agent.BoundaryTest'],text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
(out/'tests.log').write_text(result.stdout.rstrip()+'\n')
receipt={'source_sha256':{str(path.relative_to(repo)):hashlib.sha256(path.read_bytes()).hexdigest() for path in [runner,*sources]},'extracted_blocks_sha256':{name:hashlib.sha256(body.encode()).hexdigest() for name,body in blocks.items()},'dependency_sha256':{path.name:hashlib.sha256(path.read_bytes()).hexdigest() for path in jars},'harness_sha256':{name:hashlib.sha256((out/name).read_bytes()).hexdigest() for name in files},'compiler_returncode':compiled.returncode,'test_returncode':result.returncode,'stdout_verbatim':result.stdout,'negative_control':negative,'scope':'Exact AgentRunner active-control boundary/preparation/ordinary completion/timeout blocks and production control/physical budget, with controlled loop-state, provider collection, transport, saved-page and checkpoint ports.','excluded':['Full AgentRunner class or full-loop/tool-batch scheduling','Actual HTTP transport and network','Room/SecretVault transactions','Android/Compose/DEX/device build','GitHub, Research, Combined, Gateway, FREE/queued and strict-format routes']}
(out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(result.stdout)
sys.exit(result.returncode)

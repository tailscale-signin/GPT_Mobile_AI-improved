package dev.chungjungsoo.gptmobile.data.benchmark
import dev.chungjungsoo.gptmobile.data.agent.*
import dev.chungjungsoo.gptmobile.data.context.ConversationTurn
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
class PairedDelegationComparison
class BenchmarkResidentMatch
class BenchmarkNativeLoadObservation
class BenchmarkInspectionAttribution
class BenchmarkEngineeringPlan(val cohortId:String="",val contextExperiment:Unit?=null,val id:String="",val externalSetupMs:Long?=null,val externalSetupRequestCount:Int?=null,val lane:BenchmarkEngineeringLane=BenchmarkEngineeringLane.TOOL_CONTRACT)
class BenchmarkEngineeringVerification
class BenchmarkEngineeringAttemptReceipt(val outcome:String="")
class BenchmarkContextReceipt
internal fun benchmarkEngineeringMetricResults(runs:List<BenchmarkRun>):List<BenchmarkMetricResult> { check(runs.all { it.engineeringPlan == null }); return emptyList() }

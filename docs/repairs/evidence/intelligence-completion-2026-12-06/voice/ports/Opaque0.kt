package dev.chungjungsoo.gptmobile.data.agent
@kotlinx.serialization.Serializable data class ToolPayloadMetrics(val placeholder:String="")
@kotlinx.serialization.Serializable data class TaskResumeDescriptor(val placeholder:String="")
@kotlinx.serialization.Serializable data class ProgressDeadlineOutcome(val placeholder:String="")
@kotlinx.serialization.Serializable data class CombinedQualityReport(val answerDigest:String="",val complete:Boolean=false,val status:String="")
@kotlinx.serialization.Serializable data class RecoveryBlock(val placeholder:String="")
@kotlinx.serialization.Serializable data class CombinedFallbackReceipt(val kind:String="")
@kotlinx.serialization.Serializable data class CombinedRecoveryFailure(val placeholder:String="")
@kotlinx.serialization.Serializable data class TaskVerificationFailure(val placeholder:String="")

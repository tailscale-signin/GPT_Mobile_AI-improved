package dev.chungjungsoo.gptmobile.data.context
@kotlinx.serialization.Serializable data class CombinedTurnHistory(val rootBudgetId:String="",val requestedPolicyDigest:String="",val participantUids:List<String> = emptyList(),val deliveryStatus:String="")
@kotlinx.serialization.Serializable data class ExecutionRequestDetails(val placeholder:String="")

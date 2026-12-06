package dev.chungjungsoo.gptmobile.data.research
data class ResearchSession(val runId: String, val chatId: Int, val snapshot: ResearchSnapshot, val turnId: String = runId, val authority: String = "legacy")
internal data class ResearchModelRequestBudget(val outputTokens: Int, val inputTokens: Int = Int.MAX_VALUE, val bounded: Boolean = false)

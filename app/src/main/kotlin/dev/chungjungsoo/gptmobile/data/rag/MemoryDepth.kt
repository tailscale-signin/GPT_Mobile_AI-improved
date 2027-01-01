package dev.chungjungsoo.gptmobile.data.rag

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

/** Limits are upper bounds on optional recall. They never grant a tool, scope or destination. */
internal data class MemoryDepth(val items: Int, val tokens: Int, val neighbors: Int, val lookupMillis: Long, val description: String) {
    fun constrain(settings: FactVaultSettings) = settings.copy(
        maxRecall = minOf(settings.maxRecall, items),
        recallTokens = minOf(settings.recallTokens, tokens)
    )

    companion object {
        fun forEffort(effort: IntelligenceEffort) = when (effort) {
            IntelligenceEffort.INSTANT -> MemoryDepth(2, 384, 0, 45, "Quick matches from this chat and saved facts.")
            IntelligenceEffort.FAST -> MemoryDepth(3, 512, 0, 90, "Adds close wording and recent context.")
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> MemoryDepth(5, 768, 0, 180, "Matches meaning and checks your reply style.")
            IntelligenceEffort.DEEP -> MemoryDepth(7, 1024, 2, 260, "Links decisions, constraints and next steps.")
            IntelligenceEffort.PRO -> MemoryDepth(10, 1280, 4, 380, "Checks dates and competing versions.")
            IntelligenceEffort.ULTRA -> MemoryDepth(12, 1536, 8, 480, "Compares interpretations and their supporting details.")
        }
    }
}

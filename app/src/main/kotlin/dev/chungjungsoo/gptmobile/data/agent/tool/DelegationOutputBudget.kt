package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2

/** Leave room for hidden reasoning within both the caller's ceiling and the profile limit. */
internal fun delegationOutputBudget(profile: PlatformV2, requested: Int, ceiling: Int = Int.MAX_VALUE): Int {
    val reasoningModel = profile.reasoning ||
        listOf("deepseek", "qwen3", "qwen-3", "qwq", "nemotron")
            .any { profile.model.contains(it, ignoreCase = true) }
    val calculated = if (reasoningModel) maxOf(2048, requested) else requested
    return minOf(calculated, ceiling, profile.maxTokens?.takeIf { it > 0 } ?: calculated)
}

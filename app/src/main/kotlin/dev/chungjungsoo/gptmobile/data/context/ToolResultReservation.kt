package dev.chungjungsoo.gptmobile.data.context

/** Headroom for one future bounded result, independent of results already in the measured prompt. */
internal object ToolResultReservation {
    const val MINIMUM_TOKENS = 128

    fun forRequest(plannedTokens: Int, allowTools: Boolean, advertisedTools: Boolean, role: String, privateSavedPageRead: Boolean = false): Long {
        require(plannedTokens >= 0)
        if (!allowTools || !advertisedTools || privateSavedPageRead || role in setOf("synthesis", "title")) return 0
        // A dynamically admitted tool can appear after the original context plan.
        // Its result still needs an envelope before that request may dispatch.
        // Preserve the complete planned allowance; silently capping it would
        // leave larger admitted pages without their promised dispatch headroom.
        return plannedTokens.coerceAtLeast(MINIMUM_TOKENS).toLong()
    }
}

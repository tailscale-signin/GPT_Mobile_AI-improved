package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort

/**
 * The working window of an adaptive engineering task.
 *
 * The wording of a request says what kind of work it is. It says nothing about how much the model can hold.
 * When the route published its size, the level that the person chose widens the preset of the task. A route of
 * unknown size, a level without extra work and every lower limit keep the preset.
 */
internal object EngineeringWorkingWindow {
    /** Several providers charge more per token above about 200,000, and a longer prompt delays the first word. */
    const val MAXIMUM_CONTEXT = 131_072
    const val MAXIMUM_OUTPUT = 16_384

    /** What is known about the route. An assumption about its size never enters [publishedContext]. */
    data class Route(val publishedContext: Int?, val effort: IntelligenceEffort?)

    private fun factor(effort: IntelligenceEffort?): Int = when (effort) {
        null, IntelligenceEffort.INSTANT, IntelligenceEffort.FAST -> 1
        IntelligenceEffort.BALANCED -> 2
        IntelligenceEffort.DEEP -> 3
        IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> 4
    }

    /** At most half of the published size, so a wrong estimate of the prompt still fits. */
    fun context(preset: Int, route: Route?): Int {
        val published = route?.publishedContext?.takeIf { it in 1 until Int.MAX_VALUE } ?: return preset
        val wanted = preset.toLong() * factor(route.effort)
        return minOf(wanted, published / 2L, MAXIMUM_CONTEXT.toLong()).toInt().coerceAtLeast(preset)
    }

    /** A wider window also has room for a complete report. It never asks for more than a quarter of the window. */
    fun output(preset: Int, contextPreset: Int, context: Int): Int =
        if (context <= contextPreset) preset else minOf(preset * 2, MAXIMUM_OUTPUT, context / 4).coerceAtLeast(preset)
}

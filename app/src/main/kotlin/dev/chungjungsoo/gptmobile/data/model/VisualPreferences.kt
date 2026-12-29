package dev.chungjungsoo.gptmobile.data.model

import android.content.Context
import android.content.SharedPreferences

/** Device-local preferences shared by request preparation and chat presentation. */
internal object VisualPreferences {
    val themes = listOf("Adaptive", "Vibrant", "Professional", "Neon", "Pastel", "Monochrome", "Colourblind Accessible")
    val frequencies = listOf("Minimal", "Adaptive", "Rich")
    val switches = listOf(
        "automatic" to "Automatically show relevant tables and charts",
        "preferGraphs" to "Prefer graphs for numeric comparisons",
        "gestures" to "Enable chart gestures",
        "animations" to "Enable chart animations",
        "sources" to "Show source citations below charts",
        "uncertainty" to "Show confidence intervals when available",
        "fullscreen" to "Enable fullscreen exploration",
        "remember" to "Remember chart preferences",
        "accessibility" to "Show accessible chart descriptions",
        "verification" to "Enable enhanced numerical verification",
        "haptics" to "Haptic feedback on selection"
    )

    fun store(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences("visual_intelligence", Context.MODE_PRIVATE)
    fun enabled(store: SharedPreferences, key: String): Boolean = store.getBoolean(key, key != "haptics")

    fun instruction(context: Context, request: String, capacity: Int, pro: Boolean = false, high: Boolean = pro): String {
        val store = store(context)
        return instruction(
            request,
            capacity,
            pro,
            enabled(store, "automatic"),
            store.getString("frequency", "Rich") ?: "Rich",
            enabled(store, "preferGraphs"),
            enabled(store, "verification"),
            high
        )
    }

    private val explanatory = Regex("""(?i)\b(?:explain|compare|versus|vs|how (?:does|do|can|did|is|are|would|will)|what happens|why (?:is|are|do|does)|walk me through|step.by.step|process|architecture|relationship|changes?|breakdown|timeline|stages?|workflow|differences?|trade.offs?|pros and cons|phases?|cycle|history of|evolution|dependencies|pathway|sequence|structure of)\b""")
    private val sourceRequest = Regex("""(?i)\b(?:(?:write|provide|show|generate|give|return|debug|fix|explain|review|implement)\b.{0,70}\b(?:script|source code|code|function|component|renderer|json schema)|(?:chart|graph|plot|mermaid|diagram) (?:syntax|code|library|implementation))\b""")

    internal fun instruction(
        request: String,
        capacity: Int,
        pro: Boolean,
        automatic: Boolean,
        frequency: String,
        preferGraphs: Boolean,
        verification: Boolean,
        high: Boolean = pro
    ): String {
        if (sourceRequest.containsMatchIn(request.take(4096))) return ""
        val explicit = AnswerDataset.requiresGraph(request)
        if (!explicit && (!automatic || frequency == "Minimal" || !AnswerDataset.allowsAutomaticVisuals(request))) return ""
        val base = AnswerDataset.instruction(request, capacity)
        val layout = if (!explicit && capacity >= 2048) AdaptiveAnswerLayout.instruction(request) else ""
        val illustrate = high &&
            !explicit &&
            capacity >= 2048 &&
            preferGraphs &&
            (AnswerDataset.hasDataCue(request) || explanatory.containsMatchIn(request.take(4096)))
        if (illustrate && capacity < 4096) {
            val example = if (AnswerDataset.hasDataCue(request)) {
                """{"version":2,"type":"grouped-bar","title":"Comparison","columns":["Item","Value"],"rows":[["A","1"],["B","2"]]}"""
            } else {
                """{"version":1,"type":"diagram","title":"Flow","columns":["From","To"],"rows":[["A","B"],["B","C"]]}"""
            }
            return "\nInclude a compact native visual when supported by the answer. Use a gptmobile-visual JSON fence. Replace example labels and values with facts. Never invent data. $example"
        }
        if (base.isBlank() && !illustrate) return layout
        return buildString {
            append(layout)
            append(base)
            if (illustrate) {
                append("\nInclude a native visual beside the key finding for comparable values, dated events, connected steps or cause and effect. Use a gptmobile-visual JSON fence. Prefer grouped-bar for matching units, line for trends, timeline for events or a diagram for processes. Example ")
                append("""{"version":1,"type":"diagram","title":"Flow","columns":["From","To"],"rows":[["Step A","Step B"],["Step B","Step C"]]}""")
                append(". Keep each diagram label within ${AnswerDataset.DIAGRAM_LABEL} characters. Replace the example with supported facts. Skip the visual if unsupported. Follow explicit format and code requests.")
            }
            if (explicit || preferGraphs) {
                append(VisualIntentPlanner.instruction(request))
            } else {
                append("\nPrefer tables for numeric comparisons.")
            }
            if (!explicit && pro) append(AnswerDataset.proVisualInstruction(capacity))
            if (!explicit && frequency == "Rich" && capacity >= 8192 && AnswerDataset.hasDataCue(request)) {
                append("\nAdd a second compact visual only for a distinct insight, such as a small change obscured by a long trend. Do not repeat the same data as a table.")
            }
            if (verification && capacity >= 4096) {
                append("\nRecalculate differences and percentages from displayed values. Preserve denominators, populations and uncertainty.")
            }
        }
    }

    /** The short writer has no room for a full chart schema alongside the answer. */
    fun instantInstruction(context: Context, request: String, outputTokens: Int): String {
        val store = store(context)
        if (!enabled(store, "automatic") || store.getString("frequency", "Rich") == "Minimal") return ""
        return instantInstruction(request, outputTokens)
    }

    internal fun instantInstruction(request: String, outputTokens: Int): String {
        if (!AnswerDataset.allowsAutomaticVisuals(request)) return ""
        val layout = AdaptiveAnswerLayout.instruction(request)
        if (outputTokens < 512 || !AnswerDataset.hasDataCue(request) || AnswerDataset.requiresGraph(request)) return layout
        val table = "\nIf several reliable values benefit from comparison, use one compact Markdown table with units. Never invent missing data."
        return when (AdaptiveAnswerLayout.plan(request)) {
            AdaptiveAnswerLayout.Layout.TIMELINE -> layout
            AdaptiveAnswerLayout.Layout.COMPARISON -> table
            else -> layout + table
        }
    }
}

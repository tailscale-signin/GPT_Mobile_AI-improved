package dev.chungjungsoo.gptmobile.data.model

import android.content.Context
import android.content.SharedPreferences

/** Device-local preferences shared by request preparation and chat presentation. */
internal object VisualPreferences {
    val themes = listOf("Adaptive", "Vibrant", "Professional", "Neon", "Pastel", "Monochrome", "Colourblind Accessible")
    val frequencies = listOf("Minimal", "Adaptive", "Rich")
    val switches = listOf(
        "automatic" to "Automatically generate relevant graphs",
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

    fun instruction(context: Context, request: String, capacity: Int, pro: Boolean = false): String {
        val store = store(context)
        val layout = if (enabled(store, "automatic") && capacity >= 2048) {
            AdaptiveAnswerLayout.instruction(request)
        } else {
            ""
        }
        return layout + visualInstruction(store, request, capacity, pro)
    }

    private fun visualInstruction(store: SharedPreferences, request: String, capacity: Int, pro: Boolean): String {
        val explicit = AnswerDataset.requiresGraph(request)
        if (!explicit && !enabled(store, "automatic")) return ""
        val base = AnswerDataset.instruction(request, capacity)
        val useProVisual = pro &&
            !explicit &&
            base.isNotBlank() &&
            enabled(store, "preferGraphs") &&
            AnswerDataset.allowsAutomaticVisuals(request) &&
            store.getString("frequency", "Rich") != "Minimal"
        val proVisual = if (useProVisual) {
            AnswerDataset.proVisualInstruction(capacity)
        } else {
            ""
        }
        val verification = if (enabled(store, "verification") && capacity >= 4096) {
            "\nRecalculate differences and percentages from the displayed values, state denominators and units, and preserve study populations and uncertainty. Label estimates and conflicts."
        } else {
            ""
        }
        if (explicit) return base + VisualIntentPlanner.instruction(request) + verification
        if (base.isBlank()) return proVisual
        val frequency = store.getString("frequency", "Rich")
        return when {
            frequency == "Minimal" -> ""
            frequency == "Rich" && capacity >= 4096 -> base + proVisual + "\nWhen supported by the evidence, prefer an interactive chart or comparison dashboard. Use separate compact visual blocks for distinct units."
            !enabled(store, "preferGraphs") -> base
            else -> base + proVisual + VisualIntentPlanner.instruction(request) + verification + "\nChoose line for ordered trends, grouped bars for comparisons and distribution for parts of a whole. Use prose when data is insufficient."
        }
    }
}

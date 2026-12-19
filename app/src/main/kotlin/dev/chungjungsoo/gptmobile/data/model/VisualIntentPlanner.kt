package dev.chungjungsoo.gptmobile.data.model

/** Conservative request hints. Data validation remains the final authority on chart suitability. */
internal object VisualIntentPlanner {
    enum class View { TREND, COMPARISON, PARTS, RELATIONSHIP, MATRIX, PROCESS, TABLE }

    private val patterns = listOf(
        View.PROCESS to Regex("(?i)\\b(flowchart|process diagram|workflow diagram|timeline)\\b"),
        View.RELATIONSHIP to Regex("(?i)\\b(scatter|correlation|relationship between)\\b"),
        View.PARTS to Regex("(?i)\\b(breakdown|percentage share|proportions|composition)\\b"),
        View.MATRIX to Regex("(?i)\\b(heatmap|heat map|capability matrix)\\b"),
        View.TREND to Regex("(?i)\\b(over time|trend|time series|historical change)\\b"),
        View.COMPARISON to Regex("(?i)\\b(compare|comparison|versus|vs\\.)\\b"),
        View.TABLE to Regex("(?i)\\b(table|tabulate|underlying statistics)\\b")
    )

    fun suggest(request: String): View? = patterns.firstOrNull { it.second.containsMatchIn(request.take(4096)) }?.first

    fun instruction(request: String): String {
        val view = suggest(request) ?: return ""
        val hint = when (view) {
            View.TREND -> "Use line or step for ordered observations."
            View.COMPARISON -> "Use grouped-bar for comparable series with a common unit."
            View.PARTS -> "Use distribution only for nonnegative parts of a stated whole."
            View.RELATIONSHIP -> "Use scatter for paired numeric observations; avoid causal claims."
            View.MATRIX -> "Use heatmap for a numeric matrix."
            View.PROCESS -> "Use diagram for explicit relationships."
            View.TABLE -> "Use a table when exact records are requested."
        }
        return "\nVisual selection: $hint Preserve units, missing values and source scope. " +
            "Distinguish age groups from elapsed time or gestational age. Ask for clarification if the distinction changes the answer. " +
            "For series-based v2 blocks, optional rowSources maps each category to zero-based source indices; " +
            "optional calculations verify derived cells with operation difference, relative-change or percent-of, row, column, left and right row indices, and decimals. Never invent values."
    }
}

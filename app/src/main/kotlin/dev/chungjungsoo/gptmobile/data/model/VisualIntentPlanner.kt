package dev.chungjungsoo.gptmobile.data.model

/** Conservative request hints. Data validation remains the final authority on chart suitability. */
internal object VisualIntentPlanner {
    enum class View { TREND, COMPARISON, PARTS, RELATIONSHIP, MATRIX, PROCESS, TIMELINE, TABLE, METRICS }

    private val patterns = listOf(
        View.TABLE to Regex("""(?i)\b(table|tabulate|underlying statistics|exact values)\b"""),
        View.TIMELINE to Regex("""(?i)\b(timeline|chronology|chronological events)\b"""),
        View.PROCESS to Regex("""(?i)\b(flowchart|process diagram|workflow diagram)\b"""),
        View.RELATIONSHIP to Regex("""(?i)\b(scatter|correlation|relationship between)\b"""),
        View.PARTS to Regex("""(?i)\b(breakdown|percentage share|market shares?|proportions?|composition)\b"""),
        View.MATRIX to Regex("""(?i)\b(heat ?map|capability matrix)\b"""),
        View.TREND to Regex("""(?i)\b(over time|trends?|time series|historical change|by (year|quarter|month)|year[ -]over[ -]year|growth|decline|depopulation|projections?|forecasts?)\b"""),
        View.COMPARISON to Regex("""(?i)\b(compare|comparison|versus|vs|difference between|rankings?|benchmarks?|leaderboards?|top\s+\d{1,2}|by (country|region))\b"""),
        View.METRICS to Regex("""(?i)\b(metrics|key figures|dashboard|key numbers)\b""")
    )

    fun suggest(request: String): View? {
        val current = request.take(4096)
        return patterns.firstOrNull { it.second.containsMatchIn(current) }?.first
    }

    fun instruction(request: String): String {
        val hint = when (suggest(request)) {
            View.TREND -> "Use a chronological line for supported observations. Mark the transition from estimates to projections in caption. Never fill gaps with invented points."
            View.COMPARISON -> "Use version 2 grouped-bar for one or more comparable series with a common valueUnit. Preserve the ranking period, scope and sources. Use a table for unlike units or qualitative attributes."
            View.PARTS -> "Use distribution only for nonnegative parts of a stated whole."
            View.RELATIONSHIP -> "Use version 2 scatter for paired numeric observations with xUnit and valueUnit. Avoid causal claims."
            View.MATRIX -> "Use version 2 heatmap for a numeric matrix."
            View.PROCESS -> "Use version 1 diagram for explicit from/to edges."
            View.TIMELINE -> "Use version 1 timeline with two columns for dates and events in chronological order."
            View.TABLE -> "Use a table for exact records. Preserve units and missing values."
            View.METRICS -> "Use version 1 metrics for up to six label/number pairs with a matching units array."
            null -> return ""
        }
        return "\n$hint"
    }
}

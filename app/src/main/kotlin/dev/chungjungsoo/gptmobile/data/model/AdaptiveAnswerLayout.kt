package dev.chungjungsoo.gptmobile.data.model

/** Provider-independent hints for unrestricted answers. Explicit user formats take precedence. */
internal object AdaptiveAnswerLayout {
    enum class Layout { TIMELINE, COMPARISON, DIAGNOSIS, RESEARCH, PROCESS }

    private val explicit = Regex("""(?i)\b(?:only|exactly|json|csv|tsv|yaml|xml|plain text|no (?:charts?|tables?|visuals?|diagrams?))\b""")
    private val patterns = listOf(
        Layout.DIAGNOSIS to Regex("""(?i)\b(?:troubleshoot|diagnose|debug|fix (?:the|this|my)|why .+ (?:fails|failed|broken))\b"""),
        Layout.TIMELINE to Regex("""(?i)\b(?:timeline|chronology|chronological|history of|historical events)\b"""),
        Layout.COMPARISON to Regex("""(?i)\b(?:compare|comparison|versus|vs\.?)\b"""),
        Layout.PROCESS to Regex("""(?i)\b(?:workflow|architecture|process diagram|flowchart)\b"""),
        Layout.RESEARCH to Regex("""(?i)\b(?:research|investigate|literature review|evidence review)\b""")
    )

    fun plan(request: String): Layout? {
        val bounded = request.take(4096)
        if (explicit.containsMatchIn(bounded)) return null
        val layout = patterns.firstOrNull { it.second.containsMatchIn(bounded) }?.first
        if (layout == Layout.TIMELINE && !AnswerDataset.allowsAutomaticVisuals(bounded)) return null
        return layout
    }

    fun instruction(request: String): String {
        val layout = plan(request) ?: return ""
        val detail = when (layout) {
            Layout.TIMELINE -> """For multiple dated events, use a compact gptmobile-visual fenced JSON block with version 1, type "timeline", title, columns ["Date","Event"], and rows of date/event strings in chronological order. ${TimelinePanels.INSTRUCTION} Use only supported dates and label approximate dates."""
            Layout.COMPARISON -> "For comparable attributes, use a compact table or a native chart when reliable numbers share a unit. Explain the deciding differences."
            Layout.DIAGNOSIS -> "Lead with the likely issue and supporting observations. Group actionable steps by priority and mark uncertainty."
            Layout.RESEARCH -> "Lead with the finding, then group distinct supported claims and their adjacent citations. Explain material disagreements and avoid repeating background."
            Layout.PROCESS -> "Explain the sequence and dependencies. Use a native diagram only when the relationships are explicit."
        }
        return "\n$detail Keep the opening direct and omit redundant summaries."
    }
}

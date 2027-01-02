package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.AuthoritativeSearchEvidence

/** An ordered set of optional angles, never a quota or an authorization to search. */
internal object SubjectContext {
    private val angles = listOf(
        "the direct answer",
        "the most useful supporting fact",
        "why it matters or how it works",
        "relevant background and sequence of events",
        "consequences, alternatives and material limitations",
        "how independent accounts fit together, what changed and what remains unresolved",
        "where attributed firsthand or community accounts agree or diverge, including relevant corrections. Clearly separate documented facts from opinions and unverified theories. Never invent a viewpoint or infer consensus from anecdotes"
    )

    fun guidance(effort: IntelligenceEffort): String =
        "For substantive explanations, cover " + angles.take(effort.rank + 1).joinToString(", then ") +
            ". Include only relevant, supported additions. Skip padding. Explicit scope, format and length take priority."

    // A pure presentation guard. Keep the stricter output validator responsible for acceptance.
    private val formatOnly = Regex(
        """(?i)^(?:please\s+)?(?:return|output|reply with|give me)\s+(?:only\s+)?(?:(?:a|one)\s+)?(?:(?:valid|raw)\s+)?(?:json(?:\s+object)?|csv|xml)\b"""
    )

    fun constrained(request: String): Boolean =
        formatOnly.containsMatchIn(request.trimStart()) ||
            RequestedFinalOutput.fromRequest(request).kind != "FREE_FORM" ||
            RequestedFinalOutput.scalarCodeRequested(request) ||
            AuthoritativeSearchEvidence.explicitLengthLimit(request)

    fun writer(request: String, effort: IntelligenceEffort?, detail: ResponseDetail?, voice: Boolean): String {
        if (constrained(request) || ResponseDetail.from(request) != ResponseDetail.NORMAL) return ""
        // Voice captures automatic length as null and restores it as NORMAL.
        // Both must keep the accepted depth without expanding the spoken lead.
        val override = if (voice) {
            detail != null && detail != ResponseDetail.NORMAL
        } else {
            detail != null && detail != ResponseDetail.forEffort(effort)
        }
        if (effort == null || override) {
            val preference = detail?.preferenceInstruction(request).orEmpty()
            return if (voice && preference.isNotEmpty()) "Keep the spoken reply within the voice limit. $preference" else preference
        }
        if (IntelligenceExecutionPolicy.classify(request) == IntelligenceTaskKind.CONVERSATION ||
            DirectFactRoute.tool(request.trim()) != null
        ) {
            return ""
        }
        val shape = if (voice) "Keep the spoken reply natural and within the voice limit. " else ""
        return shape + guidance(effort)
    }

    fun instantPrecision(request: String, detail: ResponseDetail?): String {
        if (detail == ResponseDetail.DETAILED || ResponseDetail.from(request) != ResponseDetail.NORMAL || constrained(request)) return ""
        return AdaptiveAnswer.precision(request)
    }

    fun needsNarration(task: String): Boolean {
        if (IntelligenceExecutionPolicy.briefLookup(task)) return false
        val demand = AdaptiveIntelligenceController.classify(task)
        return demand.explicitDepth || demand.objectives > 1 || demand.analytical && demand.research
    }
}

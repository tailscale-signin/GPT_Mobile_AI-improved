package dev.chungjungsoo.gptmobile.data.agent

/** An ordered set of optional angles, never a quota or an authorization to search. */
internal object SubjectContext {
    private val angles = listOf(
        "the direct answer",
        "the most useful supporting fact",
        "why it matters or how it works",
        "relevant background and sequence of events",
        "consequences, alternatives and material limitations",
        "how independent accounts fit together, what changed and what remains unresolved"
    )

    fun guidance(effort: IntelligenceEffort): String =
        "For substantive explanations, cover " + angles.take(effort.ordinal + 1).joinToString(", then ") +
            ". Include only relevant, supported additions. Skip padding. Explicit scope, format and length take priority."

    fun writer(request: String, effort: IntelligenceEffort?, detail: ResponseDetail?, voice: Boolean): String {
        val resolved = ResponseDetail.forRequest(request, effort, detail, voice)
        val preference = resolved.preferenceInstruction(request)
        if (effort == null ||
            ResponseDetail.from(request) != ResponseDetail.NORMAL ||
            detail != null &&
            detail != ResponseDetail.forEffort(effort) ||
            IntelligenceExecutionPolicy.classify(request) == IntelligenceTaskKind.CONVERSATION
        ) {
            return preference
        }
        val shape = if (voice) "Keep the spoken reply natural and within the voice limit. " else ""
        return shape + guidance(effort)
    }

    fun needsNarration(task: String): Boolean {
        if (IntelligenceExecutionPolicy.briefLookup(task)) return false
        val demand = AdaptiveIntelligenceController.classify(task)
        return demand.explicitDepth || demand.objectives > 1 || demand.analytical && demand.research
    }
}

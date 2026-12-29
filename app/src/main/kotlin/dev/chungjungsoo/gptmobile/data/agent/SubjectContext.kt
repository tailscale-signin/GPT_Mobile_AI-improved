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
        "how independent accounts fit together, what changed and what remains unresolved"
    )

    fun guidance(effort: IntelligenceEffort): String =
        "For substantive explanations, cover " + angles.take(effort.ordinal + 1).joinToString(", then ") +
            ". Include only relevant, supported additions. Skip padding. Explicit scope, format and length take priority."

    // "Is it A or B?" asks for a choice and "Can you …?" asks for work. Neither ends in a yes or no.
    // "Do a search" and "Will Smith films" open the same way, so those words need the question mark.
    private val closedQuestion = Regex(
        """(?i)^(?:(?:is|are|was|were|does|did|has|had|could|would|should)(?:n['’]t)?\s+(?!you\b)\S+\s+[^?\r\n]{1,200}\??|""" +
            """(?:do|have|can|will|won)(?:['’]t|n['’]t)?\s+(?!you\b)\S+\s+[^?\r\n]{1,200}\?)$"""
    )
    private val choice = Regex("""(?i)\bor\b(?!\s+not\b)""")
    private val existential = Regex("""(?i)^(\S+)\s+there\s+""")
    private val statusTopics = listOf("background and key events", "latest news and recent activity")
    private val topics = listOf("background and how it works", "latest findings exceptions and limitations")
    private const val PAST_YES_OR_NO = "Say yes or no first, or that the evidence does not settle it, with the main reason. " +
        "Continue past that only to add supported context about the same subject."

    // A pure presentation guard. Keep the stricter output validator responsible for acceptance.
    private val formatOnly = Regex(
        """(?i)^(?:please\s+)?(?:return|output|reply with|give me)\s+(?:only\s+)?(?:(?:a|one)\s+)?(?:(?:valid|raw)\s+)?(?:json(?:\s+object)?|csv|xml)\b"""
    )

    fun constrained(request: String): Boolean =
        formatOnly.containsMatchIn(request.trimStart()) ||
            RequestedFinalOutput.fromRequest(request).kind != "FREE_FORM" ||
            RequestedFinalOutput.scalarCodeRequested(request) ||
            AuthoritativeSearchEvidence.explicitLengthLimit(request)

    fun yesOrNo(request: String): Boolean {
        val question = IntelligenceExecutionPolicy.lookupQuery(request.trim())
        return closedQuestion.matches(question) && !choice.containsMatchIn(question)
    }

    /** PRO and Ultra do not stop at a bare yes or no, unless the request itself asks for a short answer. */
    fun continuesPastYesOrNo(request: String, effort: IntelligenceEffort?): Boolean =
        effort?.isProOrUltra == true &&
            yesOrNo(request) &&
            !constrained(request) &&
            AuthoritativeSearchEvidence.contextual(effort, request)

    /** Search topics for that context. "Is he right?" names no subject, so there is nothing to search for. */
    fun topicsPastYesOrNo(request: String, effort: IntelligenceEffort?): List<String> = when {
        !continuesPastYesOrNo(request, effort) -> emptyList()
        IntelligenceExecutionPolicy.atomicLookup(request) -> statusTopics
        AdaptiveIntelligenceController.classify(request.trim().replaceFirst(existential, "$1 ")).ambiguous -> emptyList()
        else -> topics
    }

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
        val closing = if (continuesPastYesOrNo(request, effort)) " $PAST_YES_OR_NO" else ""
        return shape + guidance(effort) + closing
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

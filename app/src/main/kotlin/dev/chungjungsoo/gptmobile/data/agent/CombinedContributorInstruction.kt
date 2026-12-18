package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.provider.ProviderRouteCapacity
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2

internal fun combinedContributorInstruction(platform: PlatformV2, combined: CombinedExecutionContext?): String = combined?.takeIf { it.role == CombinedRunRole.CONTRIBUTOR }?.let { accepted ->
    if (CurrentRequestContract.from(accepted.requested.userPrompt).intent != "SUBSTANTIVE") return@let "\nYou are the contributor for the current conversational request. ${CurrentRequestContract.from(accepted.requested.userPrompt).instruction()} Give one brief complete acknowledgment, without an outline or earlier-topic material."
    if (accepted.requested.singlePass) {
        val contract = CombinedAnswerPolicy.from(accepted.requested.userPrompt)
        val allowance = ProviderRouteCapacity.output(platform, accepted.plan?.initialDraftOutputTokens ?: 2048)
        val emphasis = CombinedSpecialistAssignments.emphasis(accepted.requested, accepted.profileUid ?: platform.uid, accepted.plan)
        val pricing = if (contract.requiresOfficialPrices) {
            "For prices, use the exact requested model, currency and input/output token units with readable official evidence and its date, or explain what could not be verified. Never invent a catalogue entry or substitute another model. "
        } else {
            ""
        }
        val length = when {
            contract.minimumWords != null -> "The complete response requires at least ${contract.minimumWords} words. "
            contract.targetWords != null -> "The complete response target is ${contract.targetWords} words. "
            contract.maximumWords != null -> "The complete response must stay within ${contract.maximumWords} words. "
            else -> ""
        }
        return@let "\nAnswer the current request completely as one independent contributor. Preserve qualifications and requested numbered-item counts. Distinguish transport success, answer completeness and evidence support. If evidence is unavailable, state the limitation explicitly. " + pricing +
            "Complementary emphasis: $emphasis This is an emphasis, not a narrower assignment: still cover every required topic and preserve all material qualifications. Avoid repeated introductions and self-editing commentary. " +
            "Your provider-adjusted allowance is $allowance generation tokens per request, including reasoning. $length" +
            "A per-request output allowance does not reduce the requested total length. For long answers, develop successive sections with concrete detail; continuations append to the same answer. Finish at a natural sentence boundary when possible and resume from the saved tail without restarting, repeating an introduction, or replacing the requested response with a short overview. Do not ask the user to request the remaining sections. " +
            "Requested items: ${contract.requestedItems ?: "unspecified"}; format: ${contract.requiredFormat ?: "clear Markdown"}. ${contract.responseDetail.instruction()} Use tools only when needed and available."
    }
    val allowance = ProviderRouteCapacity.output(platform, accepted.plan?.initialDraftOutputTokens ?: 2048)
    "\nYou are one accepted contributor to a Combined answer. Your provider-adjusted draft allowance is $allowance generation tokens, including any reasoning. " +
        "Give concise factual notes within the current user request and constraints. Preserve qualifications and distinguish evidence from inference. A separate writer will produce the final answer and enforce its word limit; do not repeat introductions or pad this intermediate contribution. " +
        "Complementary assignment: ${CombinedSpecialistAssignments.emphasis(accepted.requested, accepted.profileUid ?: platform.uid, accepted.plan)} " +
        "Finish each note within your actual allowance; mark any unfinished coverage. Use tools only when exposed and useful."
}.orEmpty()

/**
 * Stable assignments for the accepted roster. Emphasis changes with the task and effort;
 * a single-pass contributor still owns the complete answer contract.
 */
internal object CombinedSpecialistAssignments {
    private val general = listOf(
        "Emphasize the ordered outline and decisive facts.",
        "Emphasize causes, consequences and connections, with specific supporting facts.",
        "Check omissions, competing interpretations and material qualifications.",
        "Identify practical implications and concrete examples.",
        "Find useful background and distinct supporting context.",
        "Check assumptions, uncertainty and counterexamples.",
        "Look for independently supported details and source limitations.",
        "Review the answer for relevance and unresolved questions."
    )
    private val history = listOf(
        "Emphasize chronology and decisive historical milestones.",
        "Emphasize causes, consequences and connections across periods.",
        "Check historical interpretations, omissions and material qualifications.",
        "Identify social, economic and cultural context.",
        "Examine institutions and changes in everyday life.",
        "Check contested dates, attribution and historical uncertainty.",
        "Find distinct regional and international context.",
        "Connect later developments to earlier events without assuming causation."
    )
    private val implementation = listOf(
        "Emphasize the requested behavior and implementation approach.",
        "Examine integration points, dependencies and compatibility.",
        "Check failure modes, edge cases and material qualifications.",
        "Identify tests and observable acceptance criteria.",
        "Examine performance, resource limits and recovery.",
        "Check permissions, data handling and security implications.",
        "Look for regression risks and migration concerns.",
        "Review remaining gaps against the original request."
    )
    private val comparison = listOf(
        "Emphasize the direct comparison and shared criteria.",
        "Examine concrete differences and their practical consequences.",
        "Check conflicting claims and limitations of the comparison.",
        "Identify tradeoffs for different use cases.",
        "Look for independent evidence and useful examples.",
        "Check assumptions and missing comparison criteria.",
        "Examine uncertainty and alternative interpretations.",
        "Summarize implications for the user's stated goal."
    )

    fun emphasis(requested: CombinedRequestedPolicy, profileUid: String, plan: CombinedWorkPlan? = null): String {
        val research = requested.acceptedResearch != null || Regex("(?i)\\b(?:research|browse|search|sources|citations)\\b").containsMatchIn(requested.userPrompt)
        val roster = if (research && requested.settings.adaptiveContributors && plan?.toolsAllowed == true) {
            val toolCaps = plan.caps.filter { it.name == "profileMaxToolCalls" && it.profileUid != null }.associate { it.profileUid to it.value }
            // Unknown capabilities retain their original order. Only a known disabled route moves back.
            requested.participantUids.sortedBy { toolCaps[it] == 0L }
        } else {
            requested.participantUids
        }
        val index = roster.indexOf(profileUid).coerceAtLeast(0)
        val contract = CombinedTaskContract.from(requested.userPrompt)
        val roles = when (contract.action) {
            "HISTORY" -> history
            "IMPLEMENT" -> implementation
            "COMPARE" -> comparison
            else -> general
        }
        if (!requested.settings.adaptiveContributors) return roles[index % 3]
        val activeRoles = when (requested.settings.normalized().effort) {
            0 -> 3
            25 -> 4
            50 -> 6
            else -> roles.size
        }
        return roles[index % activeRoles]
    }
}

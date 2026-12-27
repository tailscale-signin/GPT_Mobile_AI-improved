package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.ClarificationAnswer
import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency

/** A local choice becomes part of the original draft only on explicit submission. */
internal data class DraftClarification(val field: String, val prompt: ChatClarification)

private val phoneComparison = Regex(
    """(?i)(?:(?:can|could) you )?(?:please )?(?:compare (?:the )?(?:(?:best|fastest|latest|top|flagship) )?(?:smart ?phones|phones)|""" +
        """(?:show me |give me |what are )?(?:the )?(?:(?:smart ?phone|phone) (?:benchmarks?|comparison|benchmark (?:scores|stats|statistics|results))|""" +
        """(?:benchmarks?|benchmark (?:scores|stats|statistics|results)) (?:for|of) (?:the )?(?:(?:fastest|latest|top|flagship) )?(?:smart ?phones|phones)))"""
)
private val planRequest = Regex(
    """(?i)(?:(?:can|could) you )?(?:please )?(?:help me )?(?:make|create|draft|build|write|give me) (?:a |an |my )?(?:new )?(study|project|workshop|lesson) plan"""
)

private val repositoryReview = Regex(
    """(?i)(?:(?:can|could) you )?(?:please )?(?:review|audit|inspect) (?:this|the|my|our) (?:repo(?:sitory)?|codebase|pull request|pr)"""
)
private val phoneResearch = Regex(
    """(?i)(?:(?:can|could) you )?(?:please )?(?:research|investigate) (?:the )?(?:(?:best|fastest|latest|top|flagship) )?(?:smart ?phones|phones)(?: benchmarks?)?"""
)

/** Match whole, open briefs only. Never infer the scope of a follow-up from keywords. */
internal fun draftClarification(
    draft: String,
    frequency: QuestionFrequency,
    firstTurn: Boolean,
    workspace: Boolean = false,
    research: Boolean = false
): DraftClarification? {
    if (frequency != QuestionFrequency.MORE || draft.length !in 6..240) return null
    designClarification(draft, frequency)?.let { return DraftClarification(ClarificationAnswer.DESIGN, it) }
    val brief = draft.trim().trimEnd('.', '?', '!')
    if (workspace && repositoryReview.matches(brief)) {
        return DraftClarification(
            ClarificationAnswer.REVIEW,
            ChatClarification(
                question = "What should the review focus on?",
                options = listOf(
                    ClarificationOption("Correctness", "Look for bugs and regressions."),
                    ClarificationOption("Test coverage", "Find missing checks for important behaviour."),
                    ClarificationOption("Performance", "Identify slow paths and unnecessary work."),
                    ClarificationOption("Maintainability", "Point out confusing or duplicated code.")
                ),
                multiple = true
            )
        )
    }
    if ((firstTurn && phoneComparison.matches(brief)) || (research && phoneResearch.matches(brief))) {
        return DraftClarification(
            ClarificationAnswer.COMPARISON,
            ChatClarification(
                question = "What should the comparison cover?",
                options = listOf(
                    ClarificationOption("iPhone vs Android", "Compare results from the same tests.", recommended = true),
                    ClarificationOption("Android only", "Include Android-specific benchmarks."),
                    ClarificationOption("iPhones only", "Compare models across iPhone generations."),
                    ClarificationOption("Overall comparison", "Include battery life, display and cameras alongside performance.")
                ),
                multiple = false
            )
        )
    }
    if (!firstTurn) return null
    val subject = planRequest.matchEntire(brief)?.groupValues?.get(1)?.lowercase() ?: return null
    val options = when (subject) {
        "lesson" -> listOf(
            ClarificationOption("Learning objectives", "Describe what students should be able to do."),
            ClarificationOption("Practice activities", "Help students apply the lesson."),
            ClarificationOption("Assessment", "Check understanding with a short task.")
        )
        "study" -> listOf(
            ClarificationOption("Weekly schedule", "Break topics into manageable sessions."),
            ClarificationOption("Practice exercises", "Apply each topic as you learn it."),
            ClarificationOption("Review checkpoints", "Test recall and revisit weak areas.")
        )
        "workshop" -> listOf(
            ClarificationOption("Timed agenda", "Set the pace for each session."),
            ClarificationOption("Hands-on activities", "Include tasks for participants."),
            ClarificationOption("Facilitator notes", "Prepare prompts, materials and debriefs.")
        )
        else -> listOf(
            ClarificationOption("Milestones", "Map out stages and deliverables."),
            ClarificationOption("Tasks and owners", "Break the work down by role."),
            ClarificationOption("Risks and dependencies", "Flag blockers and fallback options.")
        )
    }
    return DraftClarification(ClarificationAnswer.PLAN, ChatClarification("What should the $subject plan include?", options, multiple = true))
}

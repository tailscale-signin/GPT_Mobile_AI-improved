package dev.chungjungsoo.gptmobile.data.agent

/** Ordinary runs also retain their own profile in the participant list. */
internal fun localMemoryWaitNeedsResearchCheckpoint(
    profileUid: String,
    participantUids: List<String>,
    hasResearchStage: Boolean,
    hasResearchConfiguration: Boolean
): Boolean = hasResearchStage || hasResearchConfiguration || participantUids.any { it != profileUid }

/** Only fixed reasons are displayable. Checkpoint data and exception text stay private. */
internal fun localMemoryRecoveryReport(reason: String?, toolEntries: Int): String {
    val explanation = when (reason) {
        "AUTHORITY_CHANGED" -> "The original profile or permissions could no longer be verified."
        "INPUT_CHANGED" -> "The saved conversation no longer matches the original request."
        "TOOL_JOURNAL_CHANGED", "INITIAL_OUTPUT_PRESENT" -> "The saved results no longer match the checkpoint."
        "DEADLINE_EXPIRED" -> "The task reached its time limit while waiting for memory."
        "RESUME_LIMIT_REACHED" -> "The task reached its memory retry limit."
        else -> "The app could not verify the saved checkpoint."
    }
    return buildString {
        append("The task paused for memory and could not resume safely. ").append(explanation)
        if (toolEntries > 0) append("\n\nThe activity history contains ").append(toolEntries).append(if (toolEntries == 1) " tool entry." else " tool entries.")
        append("\n\nReview the saved work before retrying.")
    }
}

package dev.chungjungsoo.gptmobile.data.agent

/** Ordinary runs also retain their own profile in the participant list. */
internal fun localMemoryWaitNeedsResearchCheckpoint(
    profileUid: String,
    participantUids: List<String>,
    hasResearchStage: Boolean,
    hasResearchConfiguration: Boolean
): Boolean = hasResearchStage || hasResearchConfiguration || participantUids.any { it != profileUid }

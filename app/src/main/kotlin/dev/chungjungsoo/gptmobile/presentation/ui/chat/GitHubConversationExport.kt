package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** Counts and validated revisions only. Protected evidence bodies stay in the workspace. */
internal fun githubExportVerification(
    receipt: kotlinx.serialization.json.JsonObject?,
    runId: String,
    fence: Long,
    chatId: Int,
    messageId: Int,
    response: String,
    completed: Boolean
): String {
    val assessment = dev.chungjungsoo.gptmobile.data.github.GitHubRunAcceptance.assess(receipt, runId, fence, chatId, messageId, response)
        ?: return "Verification unavailable for this reply."
    val progress = "${assessment.verifiedCriteria} of ${assessment.requiredCriteria} requirements verified"
    val outcome = when {
        assessment.verification == "UNKNOWN_OUTCOME" || assessment.unresolvedOutcomes > 0 -> "Remote result pending"
        assessment.taskState == "WAITING_FOR_USER" || assessment.verification == "WAITING_FOR_APPROVAL" -> "Waiting for a decision"
        assessment.verification == "VERIFIED" && completed -> "Complete"
        assessment.verification == dev.chungjungsoo.gptmobile.data.github.GitHubTurnOutcome.ACCEPTANCE_STATE && completed -> "Complete, with gaps"
        else -> "Incomplete"
    }
    val revision = (receipt?.get("review_pair") as? kotlinx.serialization.json.JsonPrimitive)?.content
        ?.takeIf { Regex("[0-9a-f]{40}\\.\\.[0-9a-f]{40}").matches(it) }
    return buildString {
        append("$outcome · $progress")
        if (!assessment.diagnosticsComplete) append(" · Some details unavailable")
        if (revision != null) append("\nReviewed revisions · ").append(revision)
    }
}

/** Only visible conversation text belongs in a readable export; never system prompts or tool traces. */
internal fun githubConversationExport(
    title: String,
    repository: String,
    branch: String,
    commit: String,
    turns: List<Pair<String, List<String>>>,
    runStates: List<String>,
    exportedAt: String,
    format: ChatExportFormat
): String {
    val markdown = buildString {
        append("# ").append(title.lineSequence().firstOrNull().orEmpty()).append("\n\n")
        append("Repository: ").append(repository).append("\nBranch: ").append(branch)
        append("\nContext commit: ").append(commit).append("\nExported: ").append(exportedAt)
        append("\nSnapshot: ").append(runStates.distinct().joinToString(", ").ifBlank { "No run recorded" })
        append(". Active replies may be incomplete; this is not proof of task completion.\n")
        turns.forEach { (user, replies) ->
            append("\n## You\n\n").append(user).append('\n')
            append("\n## Assistant\n\n")
            append(replies.filter(String::isNotBlank).joinToString("\n\n").ifBlank { "No response recorded." }).append('\n')
        }
    }
    return if (format == ChatExportFormat.MARKDOWN) markdown else plainChatExportText(markdown)
}

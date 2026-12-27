package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** Exists only in the active conversation. Drafts and permissions are rechecked on selection. */
internal class PromptDelivery(
    val chatId: Int,
    val voice: Boolean,
    val followUpRunId: String?,
    val restriction: Restriction?,
    val draft: String,
    val stillCurrent: () -> Boolean
) : ComposerPrompt {
    enum class Restriction { PRIVATE, ATTACHMENTS, DISABLED, SEPARATE_TURN }
    val canQueue get() = restriction != Restriction.PRIVATE
    val canFollowUp get() = restriction == null && !followUpRunId.isNullOrBlank()
}

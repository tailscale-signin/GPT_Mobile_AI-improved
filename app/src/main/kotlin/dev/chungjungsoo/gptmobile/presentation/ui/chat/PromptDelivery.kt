package dev.chungjungsoo.gptmobile.presentation.ui.chat

/** Exists only in the active conversation. Drafts and permissions are rechecked on selection. */
internal class PromptDelivery(
    val chatId: Int,
    val voice: Boolean,
    val followUpRunId: String?,
    val restriction: Restriction?,
    val draft: String,
    val stillCurrent: () -> Boolean
) {
    enum class Restriction { PRIVATE, ATTACHMENTS, DISABLED, SEPARATE_TURN }
    val canQueue get() = restriction != Restriction.PRIVATE
    val canFollowUp get() = restriction == null && !followUpRunId.isNullOrBlank()
}

/** Only a fresh swipe starting on the followed answer can reveal the queue. */
internal class QueueRevealGesture(private val distance: Float) {
    private var armed = false
    private var vertical = 0f
    private var horizontal = 0f

    fun begin(following: Boolean, atBottom: Boolean, hasQueue: Boolean) {
        armed = following && atBottom && hasQueue
        vertical = 0f
        horizontal = 0f
    }

    fun drag(dx: Float, dy: Float): Boolean {
        if (!armed) return false
        vertical -= dy
        horizontal += dx
        if (vertical < -distance / 3f || kotlin.math.abs(horizontal) >= distance) armed = false
        if (!armed || vertical < distance) return false
        armed = false
        return true
    }
}

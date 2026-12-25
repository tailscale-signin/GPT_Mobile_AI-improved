package dev.chungjungsoo.gptmobile.data.preview

/** Recorded execution states. An interrupted or unknown outcome is never folded into [COMPLETED]. */
enum class PreviewTaskState {
    PENDING,
    ACTIVE,
    WAITING,
    RETRYING,
    PAUSED,
    COMPLETED,
    PARTIALLY_COMPLETED,
    FAILED,
    CANCELLED,
    INTERRUPTED,
    RECOVERING;

    /** The app is still working or waiting for a machine, so motion is truthful. */
    val live: Boolean get() = this == ACTIVE || this == WAITING || this == RETRYING || this == RECOVERING
    val settled: Boolean get() = this in setOf(COMPLETED, PARTIALLY_COMPLETED, FAILED, CANCELLED, INTERRUPTED)
}

/** One recorded step. It keeps its own identity even when two attempts share the same words. */
data class MiniPreviewActivity(
    val id: String,
    val eventId: String,
    val text: String,
    val operation: PreviewOperation,
    val state: PreviewTaskState,
    val sequence: Int,
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    /** A public observation, a finding or a plain failure explanation. Never a tool payload. */
    val detail: String? = null,
    val finding: Boolean = false,
    val modelAuthored: Boolean = false,
    val toolName: String? = null,
    val agent: String? = null,
    /** Greater than one only for a repeated attempt at the same operation and target. */
    val attempt: Int = 1,
    /** A later attempt at the same work succeeded. */
    val recovered: Boolean = false
) {
    val elapsedSeconds: Long?
        get() = if (startedAt != null && completedAt != null) (completedAt - startedAt).coerceAtLeast(0) else null
}

/** Two to five lines on a phone, taken from recorded findings, results and outcomes. */
data class PreviewSummary(
    val id: String,
    val groupId: String,
    val text: String,
    val evidence: List<String>,
    val fingerprint: String
)

/** A parent task: one row in the conversation, with its steps in the timeline. */
data class PreviewTaskGroup(
    val id: String,
    val runId: String,
    val title: String,
    val activeText: String?,
    val operation: PreviewOperation,
    val activeOperation: PreviewOperation?,
    val state: PreviewTaskState,
    val activities: List<MiniPreviewActivity>,
    val summary: PreviewSummary? = null,
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    /** Work is observed right now. A saved wait without a running task is shown without motion. */
    val live: Boolean = false
) {
    /** The one line shown in the conversation. */
    val headline: String get() = activeText ?: title
    val expandable: Boolean get() = activities.isNotEmpty()
}

data class PreviewTaskFeed(
    val groups: List<PreviewTaskGroup>,
    /** What the run set out to do, shown above its first task. */
    val opening: PreviewSummary? = null
) {
    val live: Boolean get() = groups.any { it.live }

    companion object {
        val EMPTY = PreviewTaskFeed(emptyList())
    }
}

/** Why saved work is not advancing, taken from the run's own typed wait. */
data class PreviewWait(val text: String, val operation: PreviewOperation)

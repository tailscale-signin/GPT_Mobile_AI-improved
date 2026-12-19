package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.research.ResearchArtifactCursor

data class TaskArtifactRecordCursor(val updatedAt: Long, val id: String)
data class TaskArtifactMessageCursor(val createdAt: Long, val messageId: Int)

data class TaskArtifactPageCursor(
    val records: TaskArtifactRecordCursor? = null,
    val messages: TaskArtifactMessageCursor? = null,
    val research: ResearchArtifactCursor? = null,
    val recordsFinished: Boolean = false,
    val messagesFinished: Boolean = false,
    val researchFinished: Boolean = false
)

data class TaskArtifactPageState(
    val chatId: Int? = null,
    val catalog: TaskArtifactCatalog = TaskArtifactCatalog(),
    val generation: Long = 0,
    val pageNumber: Int = 1,
    val hasPrevious: Boolean = false,
    val next: TaskArtifactPageCursor? = null,
    val loading: Boolean = false,
    val error: String? = null
)

/** Cursor bookkeeping is a read projection. The original stores retain all authority. */
object TaskArtifactPaging {
    const val RECORD_PAGE = 64
    const val MESSAGE_PAGE = 4
    const val RESEARCH_PAGE = 16
    const val HISTORY_LIMIT = 32

    // At most 64 records + 4 * (64 files + 1 response) + 16 research summaries:
    // every selected reference fits the existing 500-reference projection cap.
    fun next(
        current: TaskArtifactPageCursor,
        records: List<WorkspaceArtifactRecordRow>,
        messages: List<WorkspaceArtifactMessageRow>,
        researchNext: ResearchArtifactCursor?
    ): TaskArtifactPageCursor? {
        require(records.size <= RECORD_PAGE + 1 && messages.size <= MESSAGE_PAGE + 1)
        val recordMore = !current.recordsFinished && records.size > RECORD_PAGE
        val messageMore = !current.messagesFinished && messages.size > MESSAGE_PAGE
        val researchMore = !current.researchFinished && researchNext != null
        if (!recordMore && !messageMore && !researchMore) return null
        return TaskArtifactPageCursor(
            records.take(RECORD_PAGE).lastOrNull()?.let { TaskArtifactRecordCursor(it.updatedAt, it.id) } ?: current.records,
            messages.take(MESSAGE_PAGE).lastOrNull()?.let { TaskArtifactMessageCursor(it.createdAt, it.messageId) } ?: current.messages,
            researchNext ?: current.research,
            recordsFinished = !recordMore,
            messagesFinished = !messageMore,
            researchFinished = !researchMore
        )
    }
}

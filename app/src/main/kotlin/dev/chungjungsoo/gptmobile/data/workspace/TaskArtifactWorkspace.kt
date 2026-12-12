package dev.chungjungsoo.gptmobile.data.workspace

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Metadata projections. Original messages, encrypted checkpoints and research bodies own content. */
data class WorkspaceArtifactRecordRow(
    val id: String,
    val kind: String,
    val title: String,
    val chatId: Int,
    val runId: String?,
    val taskMessageId: Int?,
    val updatedAt: Long,
    val version: Int,
    val runFence: Long?,
    val payloadLength: Long
)

data class WorkspaceArtifactMessageRow(
    val messageId: Int,
    val chatId: Int,
    val taskMessageId: Int?,
    val runId: String?,
    val ownerFence: Long,
    val revisionIndex: Int,
    val createdAt: Long,
    val timestamp: Long,
    val attachmentsJson: String,
    val attachmentsLength: Long,
    val hasOutput: Boolean,
    val runState: String?
)

data class WorkspaceResearchArtifactRow(
    val locator: String,
    val title: String,
    val kind: String,
    val chatId: Int,
    val taskMessageId: Int?,
    val runId: String,
    val rootWorkId: String,
    val authorityDigest: String,
    val sourceVersion: String,
    val updatedAt: Long,
    val metadataComplete: Boolean = true
)

enum class TaskArtifactOwner { WORKSPACE_RECORD, MESSAGE, RESEARCH }

data class TaskArtifactReference(
    val id: String,
    val chatId: Int,
    val taskMessageId: Int?,
    val owner: TaskArtifactOwner,
    val locator: String,
    val runId: String?,
    val revision: String,
    val title: String,
    val kind: String,
    val updatedAt: Long,
    val detail: String,
    val metadataComplete: Boolean = true
)

data class TaskArtifactCatalog(val references: List<TaskArtifactReference> = emptyList(), val complete: Boolean = true)

object TaskArtifactWorkspace {
    const val RECORD_LIMIT = 200
    const val MESSAGE_LIMIT = 120
    const val REFERENCE_LIMIT = 500
    private val recordKinds = setOf("context", "evidence", "github_evidence", "github_checks", "synthesis_checkpoint", "remote")

    fun project(chatId: Int, records: List<WorkspaceArtifactRecordRow>, messages: List<WorkspaceArtifactMessageRow>, researchRows: List<WorkspaceResearchArtifactRow>, verifiedResearchTasks: Set<Int> = emptySet()): TaskArtifactCatalog {
        if (chatId <= 0) return TaskArtifactCatalog()
        val knownTasks = (
            records.filter { it.chatId == chatId }.mapNotNull { it.taskMessageId } +
                messages.filter { it.chatId == chatId }.mapNotNull { it.taskMessageId } + verifiedResearchTasks
            ).filter { it > 0 }.toSet()
        val rows = records.take(RECORD_LIMIT).mapNotNull { record(chatId, it) } +
            messages.take(MESSAGE_LIMIT).flatMap { message(chatId, it) } +
            researchRows.mapNotNull { research(chatId, it, knownTasks) }
        val distinct = rows.distinctBy { it.id }.sortedWith(compareByDescending<TaskArtifactReference> { it.updatedAt }.thenBy { it.id })
        return TaskArtifactCatalog(
            distinct.take(REFERENCE_LIMIT),
            records.size <= RECORD_LIMIT &&
                messages.size <= MESSAGE_LIMIT &&
                distinct.size <= REFERENCE_LIMIT &&
                distinct.all { it.metadataComplete }
        )
    }

    fun record(chatId: Int, row: WorkspaceArtifactRecordRow): TaskArtifactReference? {
        if (row.chatId != chatId || chatId <= 0 || row.kind !in recordKinds || row.id.isBlank() || row.version <= 0) return null
        if (row.runId != null && (row.taskMessageId == null || row.taskMessageId <= 0 || row.runFence == null)) return null
        return reference(
            chatId, row.taskMessageId, TaskArtifactOwner.WORKSPACE_RECORD, row.id, row.runId,
            listOf(row.version, row.updatedAt, row.runFence, row.payloadLength), row.title,
            when (row.kind) {
                "github_checks" -> "Check results"
                "github_evidence" -> "Repository evidence"
                "synthesis_checkpoint" -> "Saved work product"
                "context" -> "Request receipt"
                "remote" -> "Remote task result"
                else -> "Pinned evidence"
            },
            row.updatedAt, "Original ${row.kind.replace('_', ' ')} · revision ${row.version}"
        )
    }

    fun message(chatId: Int, row: WorkspaceArtifactMessageRow): List<TaskArtifactReference> {
        if (row.chatId != chatId || chatId <= 0 || row.messageId <= 0 || row.ownerFence < 0) return emptyList()
        val revisions = listOf(row.runId, row.ownerFence, row.revisionIndex, row.timestamp, row.attachmentsLength, hash(row.attachmentsJson))
        val result = mutableListOf<TaskArtifactReference>()
        if (row.hasOutput) {
            result += reference(
                chatId, row.taskMessageId, TaskArtifactOwner.MESSAGE, row.messageId.toString(), row.runId,
                revisions, "Response document", "Response", row.createdAt * 1000,
                "${row.runState ?: "Saved response"} · " + if (row.revisionIndex < 0) "latest saved revision" else "saved revision ${row.revisionIndex + 1}"
            )
        }
        val attachments = if (row.attachmentsLength <= 32768) runCatching { Json.parseToJsonElement(row.attachmentsJson) as? JsonArray }.getOrNull() else null
        if (attachments == null && row.attachmentsLength > 2) {
            result += reference(
                chatId, row.taskMessageId, TaskArtifactOwner.MESSAGE, row.messageId.toString(), row.runId,
                revisions + "attachments", "Message attachments", "Files", row.createdAt * 1000,
                "Attachment details exceed this metadata page; inspect the original message.", complete = false
            )
        } else {
            attachments.orEmpty().take(64).forEachIndexed { index, value ->
                val attachment = value as? JsonObject ?: return@forEachIndexed
                val name = (attachment["displayName"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty().ifBlank { "Attachment ${index + 1}" }
                val mime = (attachment["mimeType"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
                val bytes = (attachment["sizeBytes"] as? kotlinx.serialization.json.JsonPrimitive)?.longOrNull
                result += reference(
                    chatId, row.taskMessageId, TaskArtifactOwner.MESSAGE, row.messageId.toString(), row.runId,
                    revisions + listOf("attachment", index, hash(attachment.toString())), name, "File", row.createdAt * 1000,
                    listOfNotNull(mime.takeIf { it.isNotBlank() }, bytes?.let { "$it bytes" }).joinToString(" · "), complete = (attachments?.size ?: 0) <= 64
                )
            }
        }
        return result
    }

    fun research(chatId: Int, row: WorkspaceResearchArtifactRow, knownTasks: Set<Int>): TaskArtifactReference? {
        if (row.chatId != chatId ||
            chatId <= 0 ||
            row.runId.isBlank() ||
            row.locator.isBlank() ||
            !row.authorityDigest.matches(Regex("[a-f0-9]{64}")) ||
            row.sourceVersion.isBlank() ||
            row.taskMessageId != null &&
            row.taskMessageId !in knownTasks
        ) {
            return null
        }
        return reference(
            chatId, row.taskMessageId, TaskArtifactOwner.RESEARCH, row.locator, row.runId,
            listOf(row.rootWorkId, row.authorityDigest, row.sourceVersion), row.title, row.kind, row.updatedAt,
            "Captured research reference · version ${row.sourceVersion.take(16)}", complete = row.metadataComplete
        )
    }

    fun unchanged(expected: TaskArtifactReference, current: TaskArtifactReference?, selectedChatId: Int): Boolean =
        current != null &&
            expected.chatId == selectedChatId &&
            expected.id == current.id &&
            expected.taskMessageId == current.taskMessageId &&
            expected.owner == current.owner &&
            expected.locator == current.locator &&
            expected.runId == current.runId &&
            expected.revision == current.revision

    private fun reference(
        chatId: Int,
        taskId: Int?,
        owner: TaskArtifactOwner,
        locator: String,
        runId: String?,
        version: List<Any?>,
        title: String,
        kind: String,
        updatedAt: Long,
        detail: String,
        complete: Boolean = true
    ): TaskArtifactReference {
        val scope = listOf(chatId, taskId, owner, locator, runId)
        val revision = hash((scope + version).joinToString("\u0000"))
        return TaskArtifactReference(
            hash((scope + kind + version.lastOrNull()).joinToString("\u0000")), chatId, taskId, owner, locator, runId,
            revision, title.take(200), kind, updatedAt, detail.take(300), complete
        )
    }

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

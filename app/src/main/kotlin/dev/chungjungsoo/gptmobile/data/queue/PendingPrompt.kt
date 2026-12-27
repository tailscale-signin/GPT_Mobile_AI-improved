package dev.chungjungsoo.gptmobile.data.queue

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Entity(
    tableName = "pending_prompts",
    foreignKeys = [ForeignKey(entity = ChatRoomV2::class, parentColumns = ["chat_id"], childColumns = ["chatId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("chatId")]
)
@kotlinx.serialization.Serializable
data class PendingPrompt(
    @PrimaryKey val id: String,
    val chatId: Int,
    val text: String,
    val payload: String,
    val position: Long,
    val paused: Boolean = false,
    val userMessageId: Int? = null
) {
    fun details(): PendingPromptPayload = payloadJson.decodeFromString(payload)

    // A reviewed addition is still user input. Preserve its questions and format
    // in both history and the writer request without changing the active tool plan.
    internal fun followUpText(payload: PendingPromptPayload = details()): String {
        val plan = payload.tools.reviewedResearchPlan ?: return text
        return buildString {
            append(text)
            append("\nRequested format: ").append(plan.format.label)
            plan.questions.forEach { append("\n- ").append(it.text) }
        }
    }

    fun targetsRun(runId: String): Boolean =
        userMessageId == null && runId.isNotBlank() && runCatching { details().followUpRunId == runId }.getOrDefault(false)

    companion object {
        private val payloadJson = Json { ignoreUnknownKeys = true }
    }
}

@Serializable
data class PendingPromptPayload(
    val attachments: List<ChatAttachment> = emptyList(),
    val profileUids: List<String> = emptyList(),
    val models: Map<String, String> = emptyMap(),
    val tools: ChatMcpToolConfig = ChatMcpToolConfig(),
    val localOnly: Boolean = false,
    val requiresSpendAllowance: Boolean = false,
    val requestId: String? = null,
    val gateway: GatewayQueuedSelection? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val recovery: dev.chungjungsoo.gptmobile.data.agent.TaskResumeDescriptor? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val githubCiWatch: dev.chungjungsoo.gptmobile.data.github.GitHubCiWatchContinuation? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val gatewayHandoff: dev.chungjungsoo.gptmobile.data.agent.GatewayHandoffQueueBinding? = null,
    // Absent on normal queued questions, including queues restored from older versions.
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val followUpRunId: String? = null
)

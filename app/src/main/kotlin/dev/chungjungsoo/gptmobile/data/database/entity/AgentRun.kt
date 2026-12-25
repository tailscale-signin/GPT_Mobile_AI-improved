package dev.chungjungsoo.gptmobile.data.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "agent_runs",
    foreignKeys = [
        ForeignKey(
            entity = ChatRoomV2::class,
            parentColumns = ["chat_id"],
            childColumns = ["chat_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = MessageV2::class,
            parentColumns = ["message_id"],
            childColumns = ["user_message_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = MessageV2::class,
            parentColumns = ["message_id"],
            childColumns = ["assistant_message_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["chat_id"]),
        Index(value = ["user_message_id"]),
        Index(value = ["assistant_message_id"]),
        Index(value = ["status"]),
        Index(value = ["gateway_job_id"])
    ]
)
@kotlinx.serialization.Serializable
data class AgentRun(
    @PrimaryKey
    @ColumnInfo(name = "run_id")
    val runId: String,

    @ColumnInfo(name = "chat_id")
    val chatId: Int,

    @ColumnInfo(name = "user_message_id")
    val userMessageId: Int,

    @ColumnInfo(name = "assistant_message_id")
    val assistantMessageId: Int,

    @ColumnInfo(name = "profile_uid")
    val profileUid: String,

    @ColumnInfo(name = "provider_snapshot")
    val providerSnapshot: String,

    @ColumnInfo(name = "model_snapshot")
    val modelSnapshot: String,

    @ColumnInfo(name = "status")
    val status: String = AgentRunStatus.QUEUED,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis() / 1000,

    @ColumnInfo(name = "started_at")
    val startedAt: Long? = null,

    @ColumnInfo(name = "completed_at")
    val completedAt: Long? = null,

    @ColumnInfo(name = "terminal_error")
    val terminalError: String? = null,

    @ColumnInfo(name = "gateway_job_id")
    val gatewayJobId: String? = null,

    @ColumnInfo(name = "gateway_base_url")
    val gatewayBaseUrl: String? = null,

    @ColumnInfo(name = "gateway_last_sequence")
    val gatewayLastSequence: Int = -1,

    @ColumnInfo(name = "input_tokens")
    val inputTokens: Int? = null,

    @ColumnInfo(name = "output_tokens")
    val outputTokens: Int? = null,

    @ColumnInfo(name = "total_tokens")
    val totalTokens: Int? = null,

    @ColumnInfo(name = "ownership_fence", defaultValue = "0")
    val ownershipFence: Long = 0,

    @ColumnInfo(name = "synthesis_key")
    val synthesisKey: String? = null,
    @ColumnInfo(name = "synthesis_snapshot")
    val synthesisSnapshot: String? = null,
    @ColumnInfo(name = "display_role", defaultValue = "'INTERNAL'")
    val displayRole: String = dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole.INTERNAL
)

data class AgentRunDraft(
    val runId: String,
    val profileUid: String,
    val providerSnapshot: String,
    val modelSnapshot: String,
    val createdAt: Long = System.currentTimeMillis() / 1000,
    val synthesisKey: String? = null,
    val synthesisSnapshot: String? = null,
    val displayRole: String? = null,
    val acceptedIntelligenceSettings: dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceSettings? = null
)

data class PersistAgentTurnRequest(
    val chatRoom: ChatRoomV2,
    val userMessage: MessageV2,
    val runs: List<AgentRunDraft>,
    val chatPlatformModels: Map<String, String>,
    val queuedPromptId: String? = null,
    val queuedPausedProfiles: Set<String> = emptySet()
)

data class PersistAgentTurnResult(
    val chatRoom: ChatRoomV2,
    val userMessage: MessageV2,
    val assistantMessages: List<MessageV2>,
    val runs: List<AgentRun>
)

data class PersistAgentRetryRequest(
    val userMessage: MessageV2,
    val assistantMessage: MessageV2,
    val run: AgentRunDraft,
    val recovery: dev.chungjungsoo.gptmobile.data.agent.TaskResumeDescriptor? = null,
    val resumeCombinedFrom: String? = null,
    val replaceCombinedCorpus: Boolean = false,
    val freezeCombinedSources: Boolean = false,
    val successorOfRunId: String? = null,
    val automaticAppendDecision: dev.chungjungsoo.gptmobile.data.network.ProviderLimitDecision? = null
)

data class PersistAgentRetryResult(
    val assistantMessage: MessageV2,
    val run: AgentRun
)

object AgentRunStatus {
    const val QUEUED = "QUEUED"
    const val WAITING_PROVIDER_LIMIT = "WAITING_PROVIDER_LIMIT"
    const val WAITING_MEMORY = "WAITING_MEMORY"
    const val WAITING_REMOTE_JOB = "WAITING_REMOTE_JOB"
    const val WAITING_FOR_APPROVAL = "WAITING_FOR_APPROVAL"
    const val RUNNING = "RUNNING"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val CANCELED = "CANCELED"
    const val INTERRUPTED = "INTERRUPTED"
    const val PARTIAL = "PARTIAL"
    const val EVIDENCE_MISSING = "EVIDENCE_MISSING"
    const val BLOCKED = "BLOCKED"

    // Approval is a durable pause awaiting a user action. It is terminal for this
    // provider attempt, but it remains distinct from a failed or blocked run.
    val terminal = setOf(COMPLETED, FAILED, CANCELED, INTERRUPTED, PARTIAL, EVIDENCE_MISSING, BLOCKED, WAITING_FOR_APPROVAL)
}

object AgentRunTerminalError {
    const val SERVICE_STOPPED = "SERVICE_STOPPED"
}

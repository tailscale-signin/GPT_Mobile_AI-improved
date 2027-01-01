package dev.chungjungsoo.gptmobile.data.workspace

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/** Versioned user work products. Execution remains owned by agent_runs and pending_prompts. */
@Entity(tableName = "workspace_records", foreignKeys = [ForeignKey(entity = ChatRoomV2::class, parentColumns = ["chat_id"], childColumns = ["chatId"], onDelete = ForeignKey.CASCADE)], indices = [Index("chatId"), Index("kind"), Index("runId"), Index(value = ["chatId", "updatedAt"])])
@kotlinx.serialization.Serializable
data class WorkspaceRecord(
    @PrimaryKey val id: String,
    val kind: String,
    val title: String,
    val payload: String,
    val chatId: Int? = null,
    val runId: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    val version: Int = 1
)

data class OutcomeRecordKey(val id: String, val chatId: Int, val storedRow: Long, val updatedAt: Long, val messageId: Int? = null)

data class GitHubTimingRun(val runId: String, val createdAtSeconds: Long, val completedAtSeconds: Long?, val status: String)
data class GitHubTimingInvocation(val runId: String, val startMillis: Long, val durationMillis: Long)
data class GitHubTimingTool(val runId: String, val startSeconds: Long?, val endSeconds: Long?)
data class GitHubTimingWait(val runId: String, val checkpoint: String)

private const val ARTIFACT_RECORDS = "SELECT w.id,w.kind,substr(w.title,1,200) AS title,w.chatId,w.runId,r.user_message_id AS taskMessageId,w.updatedAt,w.version,r.ownership_fence AS runFence,length(w.payload) AS payloadLength FROM workspace_records w JOIN chats_v2 c ON c.chat_id=w.chatId LEFT JOIN agent_runs r ON r.run_id=w.runId AND r.chat_id=w.chatId LEFT JOIN messages_v2 p ON p.message_id=r.user_message_id AND p.chat_id=w.chatId AND p.platform_type IS NULL WHERE w.chatId=:chatId AND c.is_temporary=0 AND c.privacy_mode_locked=0 AND (w.runId IS NULL OR p.message_id IS NOT NULL) AND w.kind IN ('context','evidence','github_evidence','github_checks','synthesis_checkpoint','remote')"

private const val ARTIFACT_MESSAGES = "SELECT m.message_id AS messageId,m.chat_id AS chatId,CASE WHEN m.platform_type IS NULL THEN m.message_id WHEN rp.message_id IS NOT NULL THEN rp.message_id ELSE p.message_id END AS taskMessageId,m.current_run_id AS runId,m.ownership_fence AS ownerFence,m.active_revision_index AS revisionIndex,m.created_at AS createdAt,m.timestamp,substr(m.attachments,1,32769) AS attachmentsJson,length(m.attachments) AS attachmentsLength,(m.platform_type IS NOT NULL AND length(trim(m.content))>0) AS hasOutput,r.status AS runState FROM messages_v2 m JOIN chats_v2 c ON c.chat_id=m.chat_id LEFT JOIN agent_runs r ON r.run_id=m.current_run_id AND r.chat_id=m.chat_id AND r.assistant_message_id=m.message_id AND r.ownership_fence=m.ownership_fence LEFT JOIN messages_v2 rp ON rp.message_id=r.user_message_id AND rp.chat_id=m.chat_id AND rp.platform_type IS NULL LEFT JOIN messages_v2 p ON p.message_id=m.linked_message_id AND p.chat_id=m.chat_id AND p.platform_type IS NULL WHERE m.chat_id=:chatId AND c.is_temporary=0 AND c.privacy_mode_locked=0 AND (m.current_run_id IS NULL OR r.run_id IS NOT NULL)"

@Dao
interface WorkspaceDao {
    @Query("SELECT EXISTS(SELECT 1 FROM chats_v2 WHERE chat_id=:chatId AND is_temporary=0 AND privacy_mode_locked=0)")
    fun observeArtifactAccess(chatId: Int): Flow<Boolean>

    /** Bounded scalar projections never load checkpoint bodies or response documents. */
    @Query(ARTIFACT_RECORDS + " ORDER BY w.updatedAt DESC,w.id LIMIT 201")
    fun observeArtifactRecords(chatId: Int): Flow<List<WorkspaceArtifactRecordRow>>

    @Query(ARTIFACT_RECORDS + " AND (:beforeUpdatedAt IS NULL OR w.updatedAt<:beforeUpdatedAt OR (w.updatedAt=:beforeUpdatedAt AND w.id>:beforeId)) ORDER BY w.updatedAt DESC,w.id ASC LIMIT :limit")
    suspend fun artifactRecordPage(chatId: Int, beforeUpdatedAt: Long?, beforeId: String?, limit: Int): List<WorkspaceArtifactRecordRow>

    @Query(ARTIFACT_RECORDS + " AND w.id=:id LIMIT 1")
    suspend fun artifactRecord(chatId: Int, id: String): WorkspaceArtifactRecordRow?

    @Query(ARTIFACT_MESSAGES + " ORDER BY m.created_at DESC,m.message_id DESC LIMIT 121")
    fun observeArtifactMessages(chatId: Int): Flow<List<WorkspaceArtifactMessageRow>>

    @Query(ARTIFACT_MESSAGES + " AND (:beforeCreatedAt IS NULL OR m.created_at<:beforeCreatedAt OR (m.created_at=:beforeCreatedAt AND m.message_id<:beforeMessageId)) ORDER BY m.created_at DESC,m.message_id DESC LIMIT :limit")
    suspend fun artifactMessagePage(chatId: Int, beforeCreatedAt: Long?, beforeMessageId: Int?, limit: Int): List<WorkspaceArtifactMessageRow>

    @Query("SELECT m.message_id FROM messages_v2 m JOIN chats_v2 c ON c.chat_id=m.chat_id WHERE m.chat_id=:chatId AND m.platform_type IS NULL AND m.message_id IN (:ids) AND c.is_temporary=0 AND c.privacy_mode_locked=0")
    suspend fun artifactTaskIds(chatId: Int, ids: List<Int>): List<Int>

    @Query(ARTIFACT_MESSAGES + " AND m.message_id=:id LIMIT 1")
    suspend fun artifactMessage(chatId: Int, id: Int): WorkspaceArtifactMessageRow?

    @Query("SELECT * FROM workspace_records WHERE chatId = :chatId AND kind = 'github_evidence' ORDER BY updatedAt DESC LIMIT 80")
    fun observeGitHubEvidence(chatId: Int): Flow<List<WorkspaceRecord>>

    /** Keep the accepted target visible after a long run without reading its operation receipts. */
    @Query("SELECT w.* FROM workspace_records w WHERE w.chatId=:chatId AND w.kind='github_evidence' AND ((w.runId=:runId AND w.id GLOB '*:verification_*') OR (w.id GLOB '*:task_contract' AND (w.runId=:runId OR EXISTS(SELECT 1 FROM workspace_records marker WHERE marker.chatId=w.chatId AND marker.runId=:runId AND marker.kind='github_evidence' AND substr(marker.id,1,length(w.id)-length('task_contract'))=substr(w.id,1,length(w.id)-length('task_contract')))))) ORDER BY CASE WHEN w.id GLOB '*:task_contract' THEN 0 WHEN w.id GLOB '*:verification_current_*' THEN 1 ELSE 2 END,w.updatedAt DESC,w.id DESC LIMIT 12")
    fun observeGitHubWorkflowEvidence(chatId: Int, runId: String): Flow<List<WorkspaceRecord>>

    @Query("SELECT w.id FROM workspace_records w JOIN chats_v2 c ON c.chat_id=w.chatId WHERE w.chatId=:chatId AND c.is_temporary=0 AND w.id GLOB 'github-evidence:*:task_contract' ORDER BY w.updatedAt DESC, w.rowid DESC LIMIT 25")
    suspend fun recentTaskContracts(chatId: Int): List<String>

    @Query("SELECT r.status FROM workspace_records w JOIN agent_runs r ON r.run_id=w.runId AND r.chat_id=w.chatId WHERE w.chatId=:chatId AND w.id IN (:snapshot,:contract) ORDER BY CASE WHEN w.id=:snapshot THEN 0 ELSE 1 END LIMIT 1")
    suspend fun taskSnapshotRunState(chatId: Int, snapshot: String, contract: String): String?

    // Timing inspection loads bounded scalar metadata, never archived tool results or model output.
    @Query("SELECT DISTINCT r.run_id AS runId, r.created_at AS createdAtSeconds, r.completed_at AS completedAtSeconds, r.status FROM workspace_records w JOIN agent_runs r ON r.run_id=w.runId AND r.chat_id=w.chatId WHERE w.chatId=:chatId AND substr(w.id,1,length(:prefix))=:prefix ORDER BY r.created_at, r.run_id LIMIT 65")
    suspend fun githubTimingRuns(chatId: Int, prefix: String): List<GitHubTimingRun>

    @Query("SELECT parentRunId AS runId, startedAt AS startMillis, durationMs AS durationMillis FROM model_invocations WHERE parentRunId IN (:runIds) AND durationMs>0 AND status!='NOT_DISPATCHED' ORDER BY startedAt, id LIMIT 4097")
    suspend fun githubTimingInvocations(runIds: List<String>): List<GitHubTimingInvocation>

    @Query("SELECT run_id AS runId, started_at AS startSeconds, completed_at AS endSeconds FROM tool_events WHERE run_id IN (:runIds) AND tool_name!='github_decide' AND substr(tool_name,1,15)!='github_decide__' AND started_at IS NOT NULL AND completed_at IS NOT NULL ORDER BY started_at, event_id LIMIT 4097")
    suspend fun githubTimingTools(runIds: List<String>): List<GitHubTimingTool>

    @Query("SELECT w.runId, substr(w.checkpoint,1,262145) AS checkpoint FROM provider_waits w JOIN agent_runs r ON r.run_id=w.runId AND r.ownership_fence=w.fence WHERE w.runId IN (:runIds) ORDER BY w.runId")
    suspend fun githubTimingWaits(runIds: List<String>): List<GitHubTimingWait>

    @Query("SELECT w.id, w.chatId, w.rowid AS storedRow, w.updatedAt, CASE WHEN m.current_run_id=r.run_id THEN r.assistant_message_id ELSE r.user_message_id END AS messageId FROM workspace_records w JOIN chats_v2 c ON c.chat_id=w.chatId LEFT JOIN agent_runs r ON r.run_id=w.runId AND r.chat_id=c.chat_id AND r.display_role != 'INTERNAL' LEFT JOIN messages_v2 m ON m.message_id=r.assistant_message_id AND m.chat_id=c.chat_id WHERE c.is_temporary=0 AND w.rowid<:beforeRow AND ((w.kind='github_evidence' AND w.id GLOB 'github-evidence:*:ev_*') OR (w.kind='github_engineering_memory' AND (w.id GLOB 'engineering:*:decision:*' OR w.id GLOB 'engineering:*:feedback:*'))) ORDER BY w.rowid DESC LIMIT 64")
    suspend fun outcomeEvidenceKeys(beforeRow: Long): List<OutcomeRecordKey>

    @Query("SELECT * FROM workspace_records WHERE kind = 'github_engineering_memory' AND runId = :scope ORDER BY updatedAt DESC LIMIT 256")
    suspend fun engineeringMemory(scope: String): List<WorkspaceRecord>

    @Query("SELECT * FROM workspace_records WHERE kind = 'github_engineering_memory' AND runId = :scope AND id GLOB 'engineering:*:decision:*' ORDER BY updatedAt DESC LIMIT 64")
    suspend fun engineeringDecisions(scope: String): List<WorkspaceRecord>

    @Query("SELECT * FROM workspace_records WHERE kind = 'github_engineering_memory' AND runId = :scope AND chatId = :chatId AND id GLOB 'engineering:*:coverage:*' ORDER BY updatedAt DESC, rowid DESC LIMIT 8")
    suspend fun engineeringCheckpoints(scope: String, chatId: Int): List<WorkspaceRecord>

    @Query("SELECT * FROM workspace_records WHERE chatId = :chatId AND kind = 'github_checks' ORDER BY updatedAt DESC LIMIT 20")
    fun observeGitHubChecks(chatId: Int): Flow<List<WorkspaceRecord>>

    @Query("SELECT * FROM workspace_records WHERE chatId = :chatId AND substr(id, 1, length(:prefix)) = :prefix ORDER BY updatedAt, id LIMIT 4097")
    suspend fun githubTaskEvidence(chatId: Int, prefix: String): List<WorkspaceRecord>

    /** Host-created task metadata survives a changed or removed conversation binding. */
    @Query("SELECT EXISTS(SELECT 1 FROM workspace_records WHERE chatId = :chatId AND runId = :runId AND ((kind = 'github_evidence' AND id GLOB 'github-evidence:*') OR (kind = 'synthesis_checkpoint' AND (id GLOB 'github-active-task:*' OR id GLOB 'github-review:*' OR id GLOB 'github-output:*' OR id GLOB 'github-evidence:*'))))")
    suspend fun hasGitHubTaskForRun(chatId: Int, runId: String): Boolean

    @Upsert suspend fun save(record: WorkspaceRecord)

    @Query("SELECT * FROM workspace_records WHERE chatId = :chatId ORDER BY updatedAt, id")
    suspend fun forChat(chatId: Int): List<WorkspaceRecord>

    @Query("SELECT * FROM workspace_records ORDER BY updatedAt DESC LIMIT 500")
    fun observe(): Flow<List<WorkspaceRecord>>

    @Query("SELECT * FROM workspace_records WHERE runId = :runId AND kind = 'context' ORDER BY updatedAt DESC")
    fun observeRun(runId: String): Flow<List<WorkspaceRecord>>

    /** Exact quoted references in small publication manifests, including rows from interrupted runs. */
    @Query("SELECT EXISTS(SELECT 1 FROM workspace_records WHERE chatId=:chatId AND instr(payload,:quotedReference)>0)")
    suspend fun protectedReferenceInUse(chatId: Int, quotedReference: String): Boolean

    @Query("SELECT * FROM workspace_records WHERE id = :id")
    suspend fun get(id: String): WorkspaceRecord?

    @Query("DELETE FROM workspace_records WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM workspace_records WHERE kind = :kind ORDER BY updatedAt DESC LIMIT 100")
    suspend fun list(kind: String): List<WorkspaceRecord>
}

@Serializable
data class ContextReceipt(
    val profileUid: String,
    val model: String,
    val messageIds: List<Int>,
    val facts: Map<String, String>,
    val documents: String,
    val tools: List<String>,
    val attachments: List<String>,
    val systemDigest: String,
    val notice: String,
    val outputLimit: Int?,
    val reasoning: Boolean?,
    val delegation: Boolean,
    val requestDigest: String,
    val protectedReference: String? = null
)

@Serializable
data class ContextExclusions(val facts: Set<String> = emptySet(), val attachments: Set<String> = emptySet(), val documents: Boolean = false)

@Serializable
data class ResearchPin(val url: String, val excerpt: String, val claim: String, val eventId: String, val retrievedAt: Long, val kind: String)

@Serializable
data class TaskRecipe(val prompt: String, val profileUid: String, val outputFormat: String = "A concise, sourced brief", val localOnly: Boolean = true, val scheduled: Boolean = false, val intervalHours: Long = 24, val lastQueuedAt: Long = 0)

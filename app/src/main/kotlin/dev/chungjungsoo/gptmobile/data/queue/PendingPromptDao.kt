package dev.chungjungsoo.gptmobile.data.queue

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingPromptDao {
    @Insert
    suspend fun insert(prompt: PendingPrompt)

    @Query("SELECT * FROM pending_prompts WHERE chatId = :chatId ORDER BY position, id")
    suspend fun forChat(chatId: Int): List<PendingPrompt>

    @Query("SELECT * FROM pending_prompts WHERE chatId = :chatId AND userMessageId IS NULL ORDER BY position, id")
    suspend fun pendingForChat(chatId: Int): List<PendingPrompt>

    @Query("SELECT * FROM pending_prompts WHERE chatId = :chatId AND userMessageId = :messageId LIMIT 2")
    suspend fun acceptedForMessage(chatId: Int, messageId: Int): List<PendingPrompt>

    suspend fun savedGitHubWorkspace(message: MessageV2): GitHubConversationContext? {
        if (message.id <= 0 || message.chatId <= 0 || message.platformType != null) return null
        val row = acceptedForMessage(message.chatId, message.id).singleOrNull() ?: return null
        if (row.text != message.content) return null
        val accepted = try {
            row.details()
        } catch (_: IllegalArgumentException) {
            return null
        }
        return accepted.tools.github?.takeIf { accepted.profileUids.singleOrNull() == it.mainProfileUid }
    }

    @Query("SELECT COALESCE(MAX(position), 0) + 1 FROM pending_prompts")
    suspend fun nextPosition(): Long

    @Transaction
    suspend fun enqueue(prompt: PendingPrompt) = insert(prompt.copy(position = nextPosition()))

    /** The consumed row remains a durable fence, so process recreation cannot enqueue it twice. */
    @Transaction
    suspend fun enqueueOnce(prompt: PendingPrompt): Boolean {
        val existing = get(prompt.id)
        if (existing != null) {
            require(existing.chatId == prompt.chatId && existing.text == prompt.text) { "The saved continuation identity belongs to a different request." }
            // The first accepted profile/model/repository snapshot remains authoritative.
            // A later UI refresh must neither replace it nor dispatch another turn.
            return false
        }
        insert(prompt.copy(position = nextPosition()))
        return true
    }

    /** The original handoff must precede instructions already waiting for that same job. */
    @Transaction
    suspend fun enqueueHandoffRecovery(prompt: PendingPrompt, resumePaused: Boolean = false): Boolean {
        val payload = prompt.details()
        require(payload.gatewayHandoff?.matchesRecovery(prompt.text, payload.recovery) == true)
        val existing = get(prompt.id)
        if (existing != null) {
            require(existing.chatId == prompt.chatId && existing.text == prompt.text) { "The saved Gateway recovery belongs to a different task." }
            if (existing.userMessageId != null) return false
            // Retain the first accepted payload. Explicit Continue may wake its
            // local pause, but does not change the original execution authority.
            if (resumePaused && existing.paused) pauseUnconsumed(existing.id, false)
            if (firstPending(prompt.chatId)?.id != existing.id) reposition(existing.id, firstPendingPosition(prompt.chatId) - 1)
            return false
        }
        insert(prompt.copy(position = firstPendingPosition(prompt.chatId) - 1))
        return true
    }

    @Query("SELECT COALESCE(MIN(position), 0) FROM pending_prompts WHERE chatId=:chatId AND userMessageId IS NULL")
    suspend fun firstPendingPosition(chatId: Int): Long

    @Query("SELECT * FROM pending_prompts WHERE userMessageId IS NULL ORDER BY position, id")
    fun observePending(): Flow<List<PendingPrompt>>

    @Query("SELECT * FROM pending_prompts WHERE id = :id")
    suspend fun get(id: String): PendingPrompt?

    @Query("DELETE FROM pending_prompts WHERE id = :id AND userMessageId IS NULL")
    suspend fun deleteUnconsumed(id: String)

    @Query("DELETE FROM pending_prompts WHERE id LIKE :prefix AND userMessageId IS NULL")
    suspend fun deleteRecipePrompts(prefix: String)

    @Query("UPDATE pending_prompts SET text = :text, payload = :payload WHERE id = :id AND text = :expectedText AND payload = :expectedPayload AND userMessageId IS NULL")
    suspend fun replaceUnconsumed(id: String, expectedText: String, expectedPayload: String, text: String, payload: String): Int

    @Query("UPDATE pending_prompts SET paused = :paused WHERE id = :id AND userMessageId IS NULL")
    suspend fun pauseUnconsumed(id: String, paused: Boolean)

    @Transaction
    suspend fun delete(id: String): PendingPrompt? {
        val row = get(id) ?: return null
        if (row.userMessageId != null || !FollowUpProgressStore.canChange(id)) return null
        deleteUnconsumed(id)
        return row
    }

    /** Preserve independent moves and pauses, but never overwrite someone else's edit or a started turn. */
    @Transaction
    suspend fun saveEdit(expected: PendingPrompt, text: String, payload: String): Boolean {
        if (get(expected.id)?.chatId != expected.chatId || !QueueManagementPolicy.canEdit(expected)) return false
        return replaceUnconsumed(expected.id, expected.text, expected.payload, text, payload) == 1
    }

    @Transaction
    suspend fun edit(id: String, text: String) {
        val row = get(id) ?: return
        saveEdit(row, text, row.payload)
    }

    @Transaction
    suspend fun pause(id: String, paused: Boolean) {
        if (FollowUpProgressStore.canChange(id)) pauseUnconsumed(id, paused)
    }

    /** A dispatch attempt can fail because the user changed the queue while it was being prepared. */
    @Transaction
    suspend fun pauseIfCurrentHead(expected: PendingPrompt): Boolean {
        if (expected.paused || firstPending(expected.chatId) != expected || !FollowUpProgressStore.canChange(expected.id)) return false
        pauseUnconsumed(expected.id, true)
        return true
    }

    @Query("UPDATE pending_prompts SET position = :position WHERE id = :id AND userMessageId IS NULL")
    suspend fun reposition(id: String, position: Long)

    @Query("SELECT * FROM pending_prompts WHERE chatId = :chatId AND userMessageId IS NULL ORDER BY position, id LIMIT 1")
    suspend fun firstPending(chatId: Int): PendingPrompt?

    // Match AgentRunDao.observeActive even when a sibling profile is waiting off-device.
    @Query("SELECT COUNT(*) FROM agent_runs WHERE chat_id = :chatId AND status IN ('RUNNING', 'QUEUED', 'WAITING_PROVIDER_LIMIT', 'WAITING_MEMORY', 'WAITING_REMOTE_JOB')")
    suspend fun activeRunCount(chatId: Int): Int

    // The Gateway can bind a job or a retry can replace the reply during the edit countdown.
    @Query(
        """SELECT COUNT(*) FROM agent_runs r
           JOIN chats_v2 c ON c.chat_id = r.chat_id
           JOIN messages_v2 m ON m.message_id = r.assistant_message_id AND m.chat_id = r.chat_id
           WHERE r.run_id = :runId AND r.chat_id = :chatId AND r.user_message_id = :messageId AND r.status = 'RUNNING'
           AND r.profile_uid = :profileUid AND r.model_snapshot = :model
           AND c.conversation_mode = 'STANDARD' AND c.privacy_mode_enabled = 0 AND c.privacy_mode_locked = 0
           AND r.gateway_job_id IS NULL AND m.current_run_id = r.run_id AND m.ownership_fence = r.ownership_fence"""
    )
    suspend fun isRunningTurn(runId: String, chatId: Int, messageId: Int, profileUid: String, model: String): Int

    @Query("UPDATE messages_v2 SET content = content || :suffix WHERE message_id = :messageId AND chat_id = :chatId AND platform_type IS NULL")
    suspend fun appendFollowUp(messageId: Int, chatId: Int, suffix: String): Int

    @Query("UPDATE pending_prompts SET userMessageId = :messageId WHERE id = :id AND userMessageId IS NULL")
    suspend fun markFollowUpConsumed(id: String, messageId: Int): Int

    // An explicit addition can follow a queued question without taking its place.
    // Recheck ordering inside the same transaction as the history transfer.
    suspend fun firstFollowUp(chatId: Int, runId: String): PendingPrompt? =
        pendingForChat(chatId).firstOrNull { it.targetsRun(runId) }

    /** Atomic transfer: an accepted queued prompt is always retained in conversation history. */
    @Transaction
    suspend fun consumeFollowUp(chatId: Int, messageId: Int, runId: String, profileUid: String, model: String, maxCharacters: Int, tools: dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig = dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig()): String? {
        val pending = firstFollowUp(chatId, runId) ?: return null
        if (!canAcceptFollowUp(pending, messageId, runId, profileUid, model, maxCharacters, tools)) return null
        val suffix = "\n\nFollow-up from user:\n${pending.followUpText()}"
        check(appendFollowUp(messageId, chatId, suffix) == 1)
        check(markFollowUpConsumed(pending.id, messageId) == 1)
        return suffix
    }

    suspend fun canAcceptFollowUp(pending: PendingPrompt, messageId: Int, runId: String, profileUid: String, model: String, maxCharacters: Int, tools: dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig): Boolean {
        if (activeRunCount(pending.chatId) != 1 || isRunningTurn(runId, pending.chatId, messageId, profileUid, model) != 1) return false
        if (pending.paused || pending.text.isBlank() || pending.text.length > maxCharacters.coerceIn(0, 8000)) return false
        val payload = pending.details()
        if (pending.userMessageId != null || runId.isBlank() || payload.followUpRunId != runId) return false
        if (payload.tools.voiceResponsePolicy != null || tools.voiceResponsePolicy != null) return false
        if (payload.tools.combined != null || payload.tools.research?.continuation != null || payload.githubCiWatch != null) return false
        // A new reviewed brief has its own question digest. Only its text joins
        // the answer. A saved report continuation must keep a separate turn.
        val reviewed = payload.tools.reviewedResearchPlan
        if (reviewed != null) {
            if (tools.research?.researchToggle != true) return false
            if (runCatching { reviewed.contract(pending.text) }.isFailure || pending.followUpText(payload).length > maxCharacters.coerceIn(0, 8000)) return false
        }
        // Sending clears one-message web options. Plain text can join the same
        // search without replacing its query or widening access.
        val inheritSearch = payload.tools.webSearch == null && payload.tools.webLinks.isEmpty()
        val compatibleTools = payload.tools.copy(
            reviewedResearchPlan = tools.reviewedResearchPlan,
            webSearch = if (inheritSearch) tools.webSearch else payload.tools.webSearch,
            webLinks = if (inheritSearch) tools.webLinks else payload.tools.webLinks
        )
        return payload.gateway == null &&
            payload.gatewayHandoff == null &&
            payload.recovery == null &&
            compatibleTools == tools &&
            payload.attachments.isEmpty() &&
            !payload.localOnly &&
            !payload.requiresSpendAllowance &&
            payload.profileUids == listOf(profileUid) &&
            (payload.models[profileUid] == null || payload.models[profileUid] == model)
    }

    /** Compare the prepared snapshot inside the same transaction that transfers ownership. */
    @Transaction
    suspend fun acceptPreparedFollowUp(expected: PendingPrompt, messageId: Int, runId: String, profileUid: String, model: String, maxCharacters: Int, tools: dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig): Boolean {
        val current = firstFollowUp(expected.chatId, runId) ?: return false
        if (current != expected || !canAcceptFollowUp(current, messageId, runId, profileUid, model, maxCharacters, tools)) return false
        check(appendFollowUp(messageId, expected.chatId, "\n\nFollow-up from user:\n${expected.followUpText()}") == 1)
        check(markFollowUpConsumed(expected.id, messageId) == 1)
        return true
    }

    /** Delete only the reviewed, still-local rows. Consumed rows are durable delivery fences. */
    @Transaction
    suspend fun clearSelected(chatId: Int, ids: List<String>): List<PendingPrompt> {
        val selected = ids.toSet()
        val removed = pendingForChat(chatId).filter {
            it.id in selected && FollowUpProgressStore.canChange(it.id)
        }
        removed.forEach { deleteUnconsumed(it.id) }
        return removed
    }

    /** Pause or resume only the reviewed, locally owned rows in this chat. */
    @Transaction
    suspend fun setSelectedPaused(chatId: Int, ids: List<String>, paused: Boolean): List<PendingPrompt> {
        val selected = ids.toSet()
        val changed = pendingForChat(chatId).filter {
            it.id in selected && it.paused != paused && FollowUpProgressStore.canChange(it.id)
        }
        changed.forEach { pauseUnconsumed(it.id, paused) }
        return changed
    }

    /** Move within the contiguous movable segment, preserving every other queue position. */
    @Transaction
    suspend fun moveToEdge(id: String, first: Boolean) {
        val prompt = get(id) ?: return
        val ordered = pendingForChat(prompt.chatId)
        val reordered = QueueManagementPolicy.moveToEdge(ordered, id, first) ?: return
        val positions = ordered.map { it.position }
        if (positions.distinct().size != positions.size) return
        reordered.forEachIndexed { index, row ->
            if (row.position != positions[index]) reposition(row.id, positions[index])
        }
    }

    /** Ids are supplied in displayed order so a repeated tap cannot undo a swap already in flight. */
    @Transaction
    suspend fun swap(first: String, second: String) {
        if (!FollowUpProgressStore.canChange(first) || !FollowUpProgressStore.canChange(second)) return
        val a = get(first) ?: return
        val b = get(second) ?: return
        if (a.chatId != b.chatId || a.position >= b.position || a.userMessageId != null || b.userMessageId != null) return
        val ordered = pendingForChat(a.chatId)
        if (!QueueManagementPolicy.adjacent(ordered, first, second)) return
        reposition(first, b.position)
        reposition(second, a.position)
    }
}

/** Recovery must stay ahead of dependent instructions and cannot be moved across. */
internal object QueueManagementPolicy {
    data class Actions(val payload: PendingPromptPayload?, val canEdit: Boolean, val canMove: Boolean)

    // Reviewed questions and source revisions both belong to the exact accepted brief.
    fun hasBoundResearch(payload: PendingPromptPayload): Boolean =
        payload.tools.reviewedResearchPlan != null || payload.tools.research?.continuation != null

    fun actions(prompt: PendingPrompt): Actions {
        val payload = runCatching { prompt.details() }.getOrNull() ?: return Actions(null, false, false)
        val manageable = prompt.userMessageId == null &&
            payload.recovery == null &&
            payload.githubCiWatch == null &&
            FollowUpProgressStore.canChange(prompt.id)
        return Actions(
            payload,
            canEdit = manageable && !hasBoundResearch(payload),
            canMove = manageable && payload.gatewayHandoff == null
        )
    }

    fun canEdit(prompt: PendingPrompt): Boolean = actions(prompt).canEdit

    fun canMove(prompt: PendingPrompt): Boolean = actions(prompt).canMove

    fun moveToEdge(ordered: List<PendingPrompt>, id: String, first: Boolean): List<PendingPrompt>? {
        val index = ordered.indexOfFirst { it.id == id }
        if (index < 0 || !canMove(ordered[index])) return null
        var edge = index
        val step = if (first) -1 else 1
        while (edge + step in ordered.indices && canMove(ordered[edge + step])) edge += step
        if (edge == index) return null
        return ordered.toMutableList().apply {
            val row = removeAt(index)
            add(edge, row)
        }
    }

    fun adjacent(ordered: List<PendingPrompt>, first: String, second: String): Boolean {
        val a = ordered.indexOfFirst { it.id == first }
        val b = ordered.indexOfFirst { it.id == second }
        if (a < 0 || b < 0 || kotlin.math.abs(a - b) != 1) return false
        return canMove(ordered[a]) && canMove(ordered[b])
    }
}

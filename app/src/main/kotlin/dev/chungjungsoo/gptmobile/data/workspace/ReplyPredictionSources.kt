package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.chat.ArchivedTextCodec
import dev.chungjungsoo.gptmobile.data.chat.ReplyDisplayRole
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRunStatus
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.ConversationMode
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.excludesMemory
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.util.isAssistantErrorMessage
import java.security.MessageDigest
import java.util.Base64

/** Length-delimited fields bind a reference to one chat, scope, profile and answer revision. */
internal fun replyIdentity(vararg values: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (value in values) {
        digest.update(value.length.toString().encodeToByteArray())
        digest.update(':'.code.toByte())
        digest.update(value.encodeToByteArray())
    }
    return Base64.getEncoder().encodeToString(digest.digest())
}

internal fun FactVaultSnapshot.allowsReplyPatterns() =
    enabled &&
        settings.useInAssistant &&
        settings.recallEnabled &&
        settings.learningEnabled &&
        settings.learnPreferences &&
        settings.learnRecurringTopics

internal fun FactVaultSnapshot.allowsReplySource(room: ChatRoomV2, scope: MemoryScope, vararg ids: Int): Boolean {
    if (room.id <= 0 ||
        room.isTemporary ||
        room.privacyModeEnabled ||
        room.privacyModeLocked ||
        room.id in suppressedChats ||
        scope.isTemporary ||
        scope.privacyLocked ||
        room.id in scope.privateChatIds
    ) {
        return false
    }
    return ids.all {
        it > 0 && "${scope.key}:${room.id}:$it" !in suppressedMessages && "${room.id}:$it" !in scope.excludedSources
    }
}

/** A Combined answer can be stored in a different profile's historical slot. Only the writer is authoritative. */
internal fun MessageV2.replyWriter(run: AgentRun?, room: ChatRoomV2): String? {
    val slot = platformType?.takeIf { it.isNotBlank() } ?: return null
    if (chatId != room.id || hasHistoricalRevisionSelected()) return null
    if (currentRunId == null) {
        return slot.takeIf { run == null && room.conversationMode != ConversationMode.COMBINED && it in room.activePlatform }
    }
    if (run == null ||
        run.status != AgentRunStatus.COMPLETED ||
        run.terminalError != null ||
        !ReplyDisplayRole.visible(run.displayRole) ||
        run.runId != currentRunId ||
        run.assistantMessageId != id ||
        run.userMessageId != linkedMessageId ||
        run.chatId != chatId ||
        run.ownershipFence != ownershipFence ||
        run.profileUid !in room.activePlatform
    ) {
        return null
    }
    if (run.displayRole == ReplyDisplayRole.COMBINED) {
        val writer = timeline.lastOrNull { it.writerIdentity != null }?.writerIdentity
        if (writer != null && (writer.answerSlotProfileUid != slot || writer.writerProfileUid != run.profileUid)) return null
        if (writer == null && run.profileUid != slot) return null
    } else if (run.profileUid != slot) {
        return null
    }
    return run.profileUid
}

internal data class ReplyTurn(val context: ReplyContext, val route: String, val digest: String)
internal data class CheckedReply(val source: ReplySource, val example: ReplyExample)

/** One short-lived reader per evaluation. Never cache wording across calls or put it in a background job. */
internal class ReplyPredictionSources(
    private val database: ChatDatabaseV2,
    private val memory: FactVaultRepository,
    private val facts: FactVaultSnapshot,
    private val privateTerms: List<String>,
    private val features: AppFeatureSettings
) {
    private val messages = database.messageDao()
    private val rooms = mutableMapOf<Int, ChatRoomV2>()
    private val scopes = mutableMapOf<Int, MemoryScope>()
    private val profiles = mutableMapOf<String, Boolean>()

    private fun sensitive(value: String) = privateTerms.any { value.contains(it, ignoreCase = true) }

    private fun body(message: MessageV2, limit: Int): String? {
        if (message.hasHistoricalRevisionSelected() || message.attachments.isNotEmpty()) return null
        // A privacy or failure notice may arrive after the text was stored, on any link in the turn.
        if (message.timeline.any {
                it.personalData.isNotEmpty() ||
                    it.privacyProtection != null ||
                    it.voiceResponsePolicy?.translationOnly == true ||
                    it.runError != null ||
                    it.profileFailure != null ||
                    it.taskVerificationFailure != null
            }
        ) {
            return null
        }
        val raw = message.content
        if (raw.startsWith(ArchivedTextCodec.PREFIX)) {
            val length = raw.removePrefix(ArchivedTextCodec.PREFIX).substringBefore(':').toIntOrNull() ?: return null
            if (length !in 1..limit) return null
        }
        val text = ArchivedTextCodec.decode(raw)
        return text.takeIf { it.length in 1..limit && it.isNotBlank() && !it.startsWith(ArchivedTextCodec.PREFIX) && !sensitive(it) }
    }

    private suspend fun answer(id: Int, chat: Int): MessageV2? {
        val row = messages.rawMessage(id)?.takeIf { it.chatId == chat && !it.hasHistoricalRevisionSelected() } ?: return null
        val manifest = row.combinedManifest ?: return row
        if (manifest.bodyLength !in 1..65536 || manifest.runId != row.currentRunId) return null
        // The row can be just a preview. Restore the same verified writer and body as the visible answer.
        val full = messages.message(id) ?: return null
        return full.takeIf { it.chatId == chat && it.combinedManifest?.id == manifest.id && it.content.length == manifest.bodyLength }
    }

    suspend fun turn(chat: Int, answerId: Int, level: Int, replyId: Int? = null): ReplyTurn? {
        if (chat <= 0 || answerId <= 0) return null
        val room = rooms.getOrPut(chat) { database.chatRoomDao().getChatRoom(chat) ?: return null }
        val scope = scopes.getOrPut(chat) { memory.scopeForChat(chat) }
        if (!facts.allowsReplySource(room, scope, answerId)) return null
        val answer = answer(answerId, chat) ?: return null
        val run = answer.currentRunId?.let { database.agentRunDao().rawGetById(it) }
        val profile = answer.replyWriter(run, room) ?: return null
        if (!features.isToolPluginEnabledForProfile(profile, ToolPluginId.LOCAL_MEMORY)) return null
        val allowed = profiles.getOrPut(profile) {
            val writer = database.platformDao().getPlatformByUid(profile)
            writer != null && writer.enabled && !writer.excludesMemory()
        }
        if (!allowed) return null
        val promptId = answer.linkedMessageId
        if (!facts.allowsReplySource(room, scope, promptId) || promptId >= answerId) return null
        if (replyId == null) {
            if (messages.latestUserId(chat) != promptId) return null
        } else if (replyId <= answerId ||
            !facts.allowsReplySource(room, scope, replyId) ||
            messages.userAfter(chat, promptId, 0) != replyId
        ) {
            return null
        }
        val repo = features.conversationGitHub[chat]
        val gateway = features.conversationGateway[chat]
        val mode = when {
            answer.timeline.any { it.voiceResponsePolicy != null } -> "VOICE"
            repo != null -> "GITHUB"
            chat in features.researchChatIds || chat in features.conversationResearch || answer.timeline.any { it.researchDeliveryReceipt != null } -> "RESEARCH"
            gateway != null || run?.gatewayJobId != null -> ConversationMode.GATEWAY
            run?.displayRole == ReplyDisplayRole.COMBINED -> ConversationMode.COMBINED
            run?.displayRole == ReplyDisplayRole.MULTI || chat in features.multiChatWorkspaces || features.multiChatWorkspaces.values.any { chat in it } -> "MULTI"
            else -> room.conversationMode
        }
        val prompt = messages.rawMessage(promptId)?.takeIf { it.chatId == chat && it.platformType == null } ?: return null
        val question = body(prompt, 8192) ?: return null
        val response = body(answer, 65536) ?: return null
        if (isAssistantErrorMessage(response)) return null
        val context = ReplyContext(question, response, mode, level, scope.key)
        if (!ReplyLearner.canLearn(context)) return null
        val route = replyIdentity(scope.key, profile, repo?.connectionUid.orEmpty(), repo?.owner.orEmpty(), repo?.repo.orEmpty(), gateway?.gatewayId.orEmpty(), gateway?.principalId.orEmpty())
        val digest = replyIdentity(route, "$chat:$promptId:$answerId:${answer.ownershipFence}", answer.currentRunId.orEmpty(), mode, question, response)
        return ReplyTurn(context, route, digest)
    }

    suspend fun checked(chat: Int, answerId: Int, replyId: Int, level: Int, since: Long, now: Long, previous: ReplySource? = null): CheckedReply? {
        val turn = turn(chat, answerId, level, replyId) ?: return null
        val reply = messages.rawMessage(replyId)?.takeIf { it.chatId == chat && it.platformType == null } ?: return null
        val text = body(reply, 72)?.takeIf(ReplyLearner::eligible) ?: return null
        // MessageV2 stores Unix seconds. A settings change in the same second still permits the live send.
        if (reply.createdAt !in (since / 1000)..(now / 1000)) return null
        val digest = replyIdentity(turn.digest, "$replyId:${reply.createdAt}", text)
        if (previous != null && (previous.route != turn.route || previous.digest != digest)) return null
        val source = previous ?: ReplySource(
            chat,
            answerId,
            replyId,
            now,
            turn.route,
            digest,
            replyIdentity(turn.route, ReplyLearner.normalize(text), if (facts.settings.sameChatOnly) chat.toString() else ""),
            chatOnly = facts.settings.sameChatOnly
        )
        return CheckedReply(
            source,
            ReplyExample(turn.context, text, chat.toLong(), replyId.toLong(), source.at, source.manual, source.dismissals)
        )
    }
}

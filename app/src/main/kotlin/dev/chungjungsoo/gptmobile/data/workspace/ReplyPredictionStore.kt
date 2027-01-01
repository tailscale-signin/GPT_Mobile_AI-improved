package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class ReplyLearningGrant(val revision: Long, val clearedAt: Long, val privacyRevision: Long, val chatOnly: Boolean)

/** Keep a queued reply bound to the writer and generation that the user actually saw. */
internal data class ReplyOrigin(
    val chat: Int,
    val answer: Int,
    val run: String?,
    val fence: Long,
    val slot: String?,
    val parent: Int,
    val manifest: String?
) {
    constructor(row: MessageV2) : this(row.chatId, row.id, row.currentRunId, row.ownershipFence, row.platformType, row.linkedMessageId, row.combinedManifest?.id)

    val key = "$chat:$answer:$run:$fence:$slot:$parent:$manifest"
}

private fun AppFeatureSettings.predictionInputs() =
    listOf(conversationGitHub, conversationResearch, conversationGateway, researchChatIds, multiChatWorkspaces, toolPluginStates, profileBehavior)

/** The predictor has no provider or network dependency. It can observe a committed reply, never submit one. */
@Singleton
class ReplyPredictionStore @Inject constructor(
    private val patterns: ReplyPredictionVault,
    private val workspace: WorkspaceRepository,
    private val assistant: AssistStore,
    private val feed: AssistFeedStore,
    private val memory: FactVaultRepository,
    private val privacy: PrivacyModeStore,
    private val appSettings: SettingRepository
) {
    // Concurrent admissions from separate chats should each contribute exactly one vote.
    // This does not lock the editor, vault reads or the user’s privacy controls.
    private val admissions = Mutex()
    val settings = patterns.settings

    /** Freeze consent at send time without touching Room or the encrypted vault on the UI thread. */
    internal fun learningGrant(): ReplyLearningGrant? {
        val prefs = settings.value
        val learning = feed.state.value
        val facts = memory.state.value
        val policy = privacy.state.value
        if (!prefs.enabled ||
            !prefs.learning ||
            !assistant.options.value.enabled ||
            !learning.preferences.learning ||
            !facts.allowsReplyPatterns() ||
            policy.enabled ||
            PrivacyModeStore.active()
        ) {
            return null
        }
        return ReplyLearningGrant(prefs.learningRevision, learning.clearedAt, policy.revision, facts.settings.sameChatOnly)
    }

    val available: Flow<Boolean> = combine(assistant.options, feed.state, memory.state, privacy.state) { options, state, facts, policy ->
        options.enabled && state.preferences.learning && facts.allowsReplyPatterns() && !policy.enabled
    }.distinctUntilChanged()

    val invalidations: Flow<Unit> = combine(
        workspace.database.invalidationTracker.createFlow(
            "messages_v2",
            "chats_v2",
            "agent_runs",
            "platform_v2",
            "chat_platform_model_v2",
            "knowledge_project_chats",
            "knowledge_projects"
        ),
        memory.state,
        feed.state.map { it.clearedAt to it.preferences.learning }.distinctUntilChanged(),
        privacy.state,
        combine(assistant.options, appSettings.observeFeatureSettings()) { options, features ->
            options to features.predictionInputs()
        }.distinctUntilChanged()
    ) { _, _, _, _, _ -> Unit }.conflate()

    suspend fun load(forSettings: Boolean = false) = optional(Unit) {
        val snapshot = patterns.read()
        if ((snapshot.active || forSettings) && assistant.options.value.enabled && !privacy.snapshot().enabled) {
            feed.read()
            if (!memory.state.value.enabled) memory.load()
        }
    }

    suspend fun setEnabled(value: Boolean) {
        patterns.update { it.copy(enabled = value, since = if (value && !it.enabled) System.currentTimeMillis() else it.since) }
        if (value) load()
    }

    suspend fun setLearning(value: Boolean) {
        patterns.update { it.copy(learning = value, since = if (value && !it.learning) System.currentTimeMillis() else it.since) }
        if (value) load()
    }

    suspend fun clear() {
        patterns.update(cleared = true) { it.copy(sources = emptyList(), dismissed = emptyList(), since = System.currentTimeMillis()) }
    }

    suspend fun forget(id: Int) {
        patterns.update(cleared = true) { it.forget(id) }
    }

    suspend fun remember(id: Int): Boolean = optional(false) {
        val access = access(review = true) ?: return@optional false
        if (!access.data.active) return@optional false
        val target = access.data.sources.firstOrNull { it.reply == id && !it.chatOnly } ?: return@optional false
        val checked = access.reader.checked(target.chat, target.answer, id, IntelligenceEffort.BALANCED.ordinal, access.clearedAt, access.now, target)
        if (checked == null || !access.valid()) return@optional false
        val updated = patterns.update { if (it === access.data) it.add(target.copy(manual = true)) else it }
        updated.sources.any { it.reply == id && it.manual && it.digest == target.digest }
    }

    private data class Access(
        val data: ReplyPatterns,
        val facts: FactVaultSnapshot,
        val reader: ReplyPredictionSources,
        val now: Long,
        val clearedAt: Long,
        val token: Long,
        val privacyRevision: Long,
        val features: AppFeatureSettings
    )

    private suspend fun access(review: Boolean = false): Access? {
        val policy = privacy.snapshot()
        if (policy.enabled || PrivacyModeStore.active() || !assistant.options.value.enabled) return null
        val state = patterns.read()
        if (!review && !state.active) return null
        val (token, feedState) = feed.read()
        val facts = memory.state.value
        if (!feedState.preferences.learning || !facts.allowsReplyPatterns()) return null
        if (review && facts.settings.sameChatOnly) return null
        // Read the clock under the vault lock so an example saved while waiting never
        // looks future-dated and gets pruned by a racing lookup.
        val data = patterns.update { it.retained(System.currentTimeMillis(), facts.settings.retentionDays, feedState.clearedAt) }
        val now = System.currentTimeMillis()
        if (!review && !data.active) return null
        val features = appSettings.getFeatureSettings()
        val reader = ReplyPredictionSources(workspace.database, memory, facts, privacy.privateTerms(), features)
        return Access(data, facts, reader, now, feedState.clearedAt, token, policy.revision, features)
    }

    private suspend fun Access.valid() = appSettings.getFeatureSettings().predictionInputs() == features.predictionInputs() &&
        feed.current(token, privacyRevision) &&
        !PrivacyModeStore.active() &&
        memory.state.value.let { it.enabled == facts.enabled && it.settings == facts.settings && it.suppressedChats == facts.suppressedChats && it.suppressedMessages == facts.suppressedMessages } &&
        patterns.read() === data

    private suspend fun Access.history(target: ReplyTurn? = null, chat: Int? = null): List<CheckedReply> {
        val level = target?.context?.level ?: IntelligenceEffort.ULTRA.ordinal
        val result = mutableListOf<CheckedReply>()
        for (ref in data.sources) {
            if (target != null && ref.route != target.route) continue
            if (!ref.mayUseIn(chat, facts.settings.sameChatOnly)) continue
            if (facts.settings.reviewBeforeRecall && target != null && !ref.manual) continue
            reader.checked(ref.chat, ref.answer, ref.reply, level, clearedAt, now, ref)?.let { result.add(it) }
            if (result.size >= ReplyLearner.historyLimit(level)) break
        }
        return result
    }

    internal suspend fun predict(chatId: Int, answerId: Int, effort: IntelligenceEffort, expected: ReplyOrigin? = null): PredictedReply? = optional(null) {
        val access = access() ?: return@optional null
        val target = access.reader.turn(chatId, answerId, effort.ordinal, expected = expected) ?: return@optional null
        if (access.data.dismissed.any { it.chat == chatId && it.answer == answerId && it.digest == target.digest }) return@optional null
        val examples = access.history(target, chatId).map { it.example }
        val prediction = ReplyLearner.predict(target.context, examples, access.now, access.facts.settings.sameChatOnly)
        val suggestion = prediction ?: if (!access.facts.settings.reviewBeforeRecall && access.data.dismissed.isEmpty()) {
            ReplyLearner.starter(target.context, examples)
        } else {
            null
        }
        suggestion?.takeIf { access.valid() }
    }

    /** Exact and punctuation-only accepts do not count as fresh examples. An edited reply replaces its old vote. */
    internal suspend fun record(
        chatId: Int,
        answerId: Int,
        replyId: Int,
        accepted: String? = null,
        remember: Boolean = false,
        expected: ReplyOrigin? = null,
        grant: ReplyLearningGrant? = learningGrant()
    ): Boolean = optional(false) {
        admissions.withLock {
            if (grant == null || grant != learningGrant()) return@withLock false
            val access = access() ?: return@withLock false
            val data = access.data
            val checked = access.reader.checked(
                chatId,
                answerId,
                replyId,
                IntelligenceEffort.BALANCED.ordinal,
                maxOf(data.since, access.clearedAt),
                access.now,
                expected = expected
            )
            if (checked == null) {
                // A stale queued receipt must never evict a newer generation's valid example.
                if (expected == null && access.valid()) {
                    patterns.update { live -> if (live === data && grant == learningGrant()) live.forgetSource(replyId) else live }
                }
                return@withLock false
            }
            if (remember && data.sources.none { it.reply == replyId && it.digest == checked.source.digest }) return@withLock false
            val eligible = accepted == null || ReplyLearner.normalize(accepted) != ReplyLearner.normalize(checked.example.text)
            if (!access.valid()) return@withLock false
            val saved = patterns.update { live ->
                when {
                    live !== data || grant != learningGrant() -> live
                    !eligible -> live.forgetSource(replyId)
                    else -> live.add(checked.source.copy(manual = remember))
                }
            }
            grant == learningGrant() && eligible && saved.sources.any { it.reply == replyId && it.digest == checked.source.digest && (!remember || it.manual) }
        }
    }

    internal suspend fun dismiss(chatId: Int, answerId: Int, sourceIds: List<Long> = emptyList(), expected: ReplyOrigin? = null) {
        optional(Unit) {
            val access = access() ?: return@optional
            val turn = access.reader.turn(chatId, answerId, IntelligenceEffort.BALANCED.ordinal, expected = expected) ?: return@optional
            if (!access.valid()) return@optional
            val event = ReplyDismissal(chatId, answerId, access.now, turn.digest)
            patterns.update { live ->
                if (live !== access.data) live else live.dismiss(event, sourceIds)
            }
            Unit
        }
    }

    internal suspend fun review(): List<ReplyWording> = optional(emptyList()) {
        // A reply can be committed during review. Read the new snapshot once instead of
        // reporting a transient empty list. Both reads still check all live permissions.
        repeat(2) {
            val access = access(review = true) ?: return@optional emptyList()
            val groups = access.history().groupBy { it.source.wording }
            if (access.valid()) {
                return@optional groups.values.map { entries ->
                    val chosen = entries.firstOrNull { it.source.manual } ?: entries.first()
                    ReplyWording(chosen.source.reply, chosen.example.text, chosen.source.manual, entries.size)
                }
            }
            if (patterns.read() === access.data) return@optional emptyList()
        }
        emptyList()
    }

    /** Failure to read optional personalization must never interrupt typing, sending or the response stream. */
    private suspend fun <T> optional(fallback: T, action: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            action()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            fallback
        }
    }
}

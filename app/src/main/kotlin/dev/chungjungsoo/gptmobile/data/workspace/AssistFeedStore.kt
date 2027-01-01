package dev.chungjungsoo.gptmobile.data.workspace

import android.content.Context
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

/** One bounded encrypted snapshot commits both event IDs and cards. Work requests carry no personal values. */
@Singleton
class AssistFeedStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vault: SecretVault,
    private val tasks: AssistStore,
    private val privacy: PrivacyModeStore,
    private val workspace: WorkspaceRepository
) {
    private val mutex = Mutex()
    private val execution = Mutex()
    private val refreshing = MutableStateFlow(false)
    val checking = refreshing.asStateFlow()
    private val active = MutableStateFlow<AssistCheckProgress?>(null)
    internal val progress = active.asStateFlow()

    internal fun checkingSource(source: String, position: Int, total: Int) {
        active.value = AssistCheckProgress(source, position, total)
    }

    internal suspend fun <T> runCheck(block: suspend () -> T): T = execution.withLock {
        refreshing.value = true
        try {
            block()
        } finally {
            active.value = null
            refreshing.value = false
        }
    }

    private val work by lazy { WorkManager.getInstance(context) }
    private val data = MutableStateFlow(AssistFeedState())
    private val ready = MutableStateFlow(false)
    val state = data.asStateFlow()
    val loaded = ready.asStateFlow()
    private val codec = workspace.json
    private var revision = 0L
    private var sharingRevision = 0L

    private suspend fun loadLocked() {
        if (ready.value) return
        vault.read(KEY)?.let { bytes ->
            try {
                val saved = codec.decodeFromString<AssistFeedState>(bytes.decodeToString())
                // Notification taps also resolve directly against this snapshot.
                data.value = saved.copy(highlights = saved.highlights.mapNotNull(AssistStories::cleanCached).map(AssistPublicBriefing::restore))
            } finally {
                bytes.fill(0)
            }
        }
        ready.value = true
    }

    internal suspend fun read() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            revision to data.value
        }
    }

    /** Resolve the live destination grants even after a process restart. Unavailable state denies sharing. */
    internal suspend fun recallGrant(): AssistMemoryGrant? {
        val policy = privacy.snapshot()
        if (policy.enabled || !tasks.options.value.enabled || PrivacyModeStore.active()) return null
        return try {
            withContext(Dispatchers.IO) {
                mutex.withLock {
                    loadLocked()
                    if (!valid(revision, policy.revision) || PrivacyModeStore.active()) return@withLock null
                    AssistMemoryGrant(data.value.preferences, sharingRevision, policy.revision)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun saveLocked(next: AssistFeedState, activityOnly: Boolean = false) {
        require(next.follows.size <= 20 && next.muted.size <= 100)
        val now = System.currentTimeMillis()
        val reset = next.clearedAt > data.value.clearedAt
        val patterns = if (reset) emptyList() else AssistPersonalizationPolicy.retained(next, now)
        val history = if (reset) emptyList() else VoiceHighlights.retained(next, now)
        val saved = history.filter { it.saved }.mapTo(hashSetOf()) { it.key } + next.bookmarks
        // Apply both vault limits to ordinary cards first. Preserve chronological
        // order so a saved item never becomes the worker’s newest notification.
        val cards = next.highlights.filter { it.expires > now && (!it.savedOnly || it.deliveryKey in saved) }.distinctBy { it.id }.sortedByDescending { it.at }
        val kept = if (cards.size > 24 && saved.isNotEmpty()) {
            cards.sortedByDescending { it.deliveryKey in saved }.take(24).sortedByDescending { it.at }
        } else {
            cards.take(24)
        }
        val pending = next.follows.filter { it.eligible(next.preferences, now) }.mapTo(hashSetOf()) { it.id }
        if (next.hasLocalSource) pending.add(LOCAL_CHECK)
        val validIds = next.follows.mapTo(hashSetOf()) { it.id }
        if (next.hasLocalSource) validIds.add(LOCAL_CHECK)
        var snapshot = next.copy(
            bookmarks = next.bookmarks.distinct().filter { key -> kept.any { it.deliveryKey == key } }.takeLast(24),
            activity = next.activity.filter { it.source == ACCESS_CHECK || it.source in validIds }.take(32),
            requested = if (next.preferences.publicChecks) next.requested.filter { it in pending }.distinct().take(21) else emptyList(),
            patterns = patterns,
            voiceHistory = history,
            declinedPatterns = next.declinedPatterns.toList().takeLast(100).toSet(),
            preferredInterest = next.preferredInterest.take(100),
            dismissed = next.dismissed.distinct().takeLast(80),
            opened = next.opened.distinct().takeLast(48),
            highlights = kept
        )
        val prior = data.value.preferences
        val selected = snapshot.preferences
        val changedRoute = prior.profile != selected.profile ||
            prior.profileRevision != selected.profileRevision ||
            prior.profileModel != selected.profileModel ||
            prior.searchConnection != selected.searchConnection
        val alerts = if (reset || changedRoute) emptyList() else snapshot.retainedAlerts(tasks.options.value, now, privacy.snapshot().revision)
        snapshot = snapshot.copy(pendingAlerts = alerts)
        if (data.value == snapshot) return
        // Preserve permissions, muted topics and counters even if many long public URLs fill the vault.
        while (true) {
            val bytes = codec.encodeToString(snapshot).encodeToByteArray()
            try {
                if (bytes.size <= 64 * 1024) {
                    vault.put(KEY, bytes)
                    break
                }
                snapshot = when {
                    snapshot.patterns.isNotEmpty() -> snapshot.copy(patterns = snapshot.patterns.drop(8))
                    snapshot.voiceHistory.any { !it.saved && now - it.shownAt > ASSIST_DAY } -> {
                        val oldest = snapshot.voiceHistory.first { !it.saved && now - it.shownAt > ASSIST_DAY }
                        snapshot.copy(voiceHistory = snapshot.voiceHistory - oldest)
                    }
                    snapshot.activity.size > 1 -> snapshot.copy(activity = snapshot.activity.dropLast(1))
                    snapshot.highlights.isNotEmpty() -> {
                        val cardsByTime = snapshot.highlights
                        val remove = cardsByTime.lastOrNull { it.deliveryKey !in saved } ?: cardsByTime.last()
                        snapshot.copy(
                            highlights = cardsByTime - remove,
                            pendingAlerts = snapshot.pendingAlerts.filterNot { it.delivery == remove.deliveryId },
                            bookmarks = snapshot.bookmarks - remove.deliveryKey,
                            voiceHistory = snapshot.voiceHistory.map {
                                if (it.saved && it.key == remove.deliveryKey) it.copy(saved = false) else it
                            }
                        )
                    }
                    else -> error("Remove an older follow before saving.")
                }
            } finally {
                bytes.fill(0)
            }
        }
        // Ranking and read receipts do not revoke a search already in flight. A removed source still does.
        if (!activityOnly || snapshot.follows.map { it.id } != data.value.follows.map { it.id }) revision++
        if (!AssistMemoryGrant.sameSharing(data.value.preferences, snapshot.preferences) || reset) sharingRevision++
        data.value = snapshot
    }

    suspend fun edit(refresh: Boolean = false, transform: (AssistFeedState) -> AssistFeedState) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            val checks = data.value.preferences.publicChecks
            saveLocked(transform(data.value))
            scheduleLocked(refresh || !checks && data.value.preferences.publicChecks)
        }
    }

    internal suspend fun bookmark(item: AssistHighlight, memory: StateFlow<FactVaultSnapshot>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            if (privacy.snapshot().enabled || !tasks.options.value.enabled || item.deliveryId.isBlank()) return@withLock
            val live = data.value
            if (item !in live.visible(System.currentTimeMillis(), memory.value).highlights) return@withLock
            val key = item.deliveryKey
            val saved = if (key in live.bookmarks) live.bookmarks - key else live.bookmarks + key
            saveLocked(live.copy(bookmarks = saved), activityOnly = true)
        }
    }

    suspend fun requestRefresh(source: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            if (privacy.snapshot().enabled || !tasks.options.value.enabled || refreshing.value) return@withLock
            saveLocked(data.value.requestChecks(System.currentTimeMillis(), source))
            scheduleLocked(refresh = true, keepRefresh = true)
        }
    }

    suspend fun cancelCheck() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            revision++
            work.cancelUniqueWork(REFRESH)
            saveLocked(data.value.cancelRequests(System.currentTimeMillis()))
            armLocked(0L)
        }
    }

    /** Revoke an outstanding worker's publish permission even when disabled then immediately re-enabled. */
    suspend fun configure(value: AssistOptions) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val wasEnabled = tasks.options.value.enabled
            tasks.configure(value)
            if (wasEnabled != value.enabled) sharingRevision++
            revision++
            if (value.enabled) loadLocked()
            if (ready.value && (!value.enabled || !value.notifications) && data.value.pendingAlerts.isNotEmpty()) {
                saveLocked(data.value.copy(pendingAlerts = emptyList()), activityOnly = true)
            }
            scheduleLocked(value.enabled, replace = true)
        }
    }

    suspend fun restore() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            if (tasks.options.value.enabled) {
                val now = System.currentTimeMillis()
                scheduleLocked(data.value.hasDueCheck(now) || data.value.alertTime(now) == now, keepRefresh = true)
            }
        }
    }

    internal suspend fun current(token: Long, policy: Long): Boolean = mutex.withLock {
        valid(token, policy)
    }

    private fun valid(token: Long, policy: Long): Boolean {
        val protection = privacy.snapshot()
        return token == revision && tasks.options.value.enabled && !protection.enabled && protection.revision == policy
    }

    internal suspend fun publish(token: Long, policy: Long, next: AssistFeedState, memory: StateFlow<FactVaultSnapshot>? = null): Boolean =
        checkpoint(token, policy, next, memory) != null

    internal suspend fun checkpoint(token: Long, policy: Long, next: AssistFeedState, memory: StateFlow<FactVaultSnapshot>?): Long? = mutex.withLock {
        if (!valid(token, policy)) return@withLock null
        if (memory == null) {
            saveLocked(next)
        } else {
            // Keep the user's latest interactions even when a slow worker started before the tap.
            val live = data.value
            val interest = live.follows.associate { it.id to it.interest }
            val incoming = next.highlights.mapTo(hashSetOf()) { it.id }
            val cards = VoiceHighlights.mergeSaved(live, next, System.currentTimeMillis()).map {
                if (it.id in incoming) it else it.copy(savedOnly = true)
            }
            val merged = next.copy(
                follows = next.follows.map { it.copy(interest = interest[it.id].orEmpty()) },
                pendingAlerts = next.queueAlerts(live, System.currentTimeMillis(), policy),
                opened = live.opened,
                bookmarks = live.bookmarks,
                highlights = cards,
                voiceHistory = live.voiceHistory,
                patterns = live.patterns
            )
            saveLocked(merged.withoutForgottenSources(memory.value))
        }
        revision
    }

    /** Withdraw this batch before posting. A failed or interrupted system call must not be replayed. */
    internal suspend fun consumeAlerts(token: Long, policy: Long): Boolean = mutex.withLock {
        if (!valid(token, policy) || data.value.pendingAlerts.isEmpty()) return@withLock false
        saveLocked(data.value.copy(pendingAlerts = emptyList()), activityOnly = true)
        true
    }

    private fun AssistFeedState.alertTime(now: Long) = nextAlert(tasks.options.value, now, privacy.snapshot().revision)

    internal suspend fun stopWhenIdle() = mutex.withLock {
        val now = System.currentTimeMillis()
        if (ready.value && !data.value.hasWork(now) && data.value.alertTime(now) == null && WorkManager.isInitialized()) {
            work.cancelUniqueWork(PERIODIC)
            work.cancelUniqueWork(NEXT)
        }
    }

    private suspend fun originalQuestion(chat: Int, message: Int): String? {
        val room = workspace.database.chatRoomDao().getChatRoomsByIds(listOf(chat)).singleOrNull() ?: return null
        if (room.privacyModeEnabled || room.privacyModeLocked || room.isTemporary) return null
        val original = workspace.database.messageDao().message(message) ?: return null
        if (original.chatId != chat || original.platformType != null) return null
        return original.content
    }

    internal suspend fun validSource(f: AssistFollow, memory: FactVaultRepository): Boolean {
        if (!f.learned) return true
        val snapshot = memory.state.value
        if (!snapshot.permitsAssist() || f.suppressedBy(snapshot)) return false
        val scope = memory.scopeForChat(f.sourceChat)
        if (scope.key != "personal" || scope.isTemporary || scope.privacyLocked || f.sourceChat in scope.privateChatIds) return false
        if (!originalMatches(f, snapshot)) return false
        val latest = memory.state.value
        return latest.permitsAssist() && !f.suppressedBy(latest) && (latest === snapshot || originalMatches(f, latest))
    }

    private suspend fun originalMatches(f: AssistFollow, snapshot: FactVaultSnapshot): Boolean {
        val question = originalQuestion(f.sourceChat, f.sourceMessage) ?: return false
        if (f.team) return AssistFeedRules.candidate(question)?.id == f.id
        return AssistFeedRules.recurringInterest(question, f.sourceChat, f.sourceMessage, snapshot, System.currentTimeMillis()) == f.name
    }

    /** Recheck accepted messages before showing a suggestion or accepting it. Edited and deleted sources lose their vote. */
    internal suspend fun verifiedPatterns(memory: FactVaultRepository): List<AssistPatternEvent> = withContext(Dispatchers.IO) {
        val policy = privacy.snapshot()
        val (token, snapshot) = read()
        val facts = memory.state.value
        if (policy.enabled || !snapshot.preferences.learning || !facts.permitsAssist() || !facts.assistConnected()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        val allowed = mutableMapOf<Int, Boolean>()
        val events = AssistPersonalizationPolicy.retained(snapshot, now, facts).filter { event ->
            if (!allowed.getOrPut(event.chat) { memory.scopeForChat(event.chat).let { !it.isTemporary && it.key == "personal" && !it.privacyLocked && event.chat !in it.privateChatIds } }) return@filter false
            val text = originalQuestion(event.chat, event.message) ?: return@filter false
            val checked = AssistPersonalizationPolicy.observe(text, event.chat, event.message, event.at, snapshot.preferences)
            checked != null && event.styles.all { it in checked.styles } && (event.task.isBlank() || checked.task == event.task)
        }
        if (!current(token, policy.revision) || memory.state.value !== facts) return@withContext emptyList()
        events
    }

    /** Called only from accepted, personal user-message capture. Never dispatch a prompt to a model. */
    internal suspend fun learn(query: String, chat: Int, message: Int, accepted: Long, memory: FactVaultSnapshot? = null) {
        if (!tasks.options.value.enabled || privacy.snapshot().enabled || PrivacyModeStore.active()) return
        try {
            val policy = privacy.snapshot().revision
            val (token, snapshot) = read()
            val p = snapshot.preferences
            if (!p.learning || accepted <= snapshot.clearedAt || chat <= 0 || message <= 0) return
            if (memory != null && (!memory.permitsAssist() || chat in memory.suppressedChats || "personal:$chat:$message" in memory.suppressedMessages)) return
            val pattern = if (memory?.assistConnected() == true && (p.learnQuestionStyles || p.suggestRoutines)) {
                AssistPersonalizationPolicy.observe(query, chat, message, accepted, p.copy(learnQuestionStyles = p.learnQuestionStyles && memory.settings.learnPreferences))
            } else {
                null
            }
            val team = if (p.autoTeams || snapshot.follows.any { it.team }) AssistFeedRules.candidate(query) else null
            val topic = if (team == null && memory != null && memory.settings.learnInterests && (p.autoTopics || snapshot.follows.any { !it.team })) {
                AssistFeedRules.recurringInterest(query, chat, message, memory, accepted, p.expandedTopics)
            } else {
                null
            }
            val priorPattern = snapshot.patterns.any { it.chat == chat && it.message == message }
            val priorVote = snapshot.follows.any { follow ->
                (follow.sourceChat == chat && follow.sourceMessage == message) ||
                    follow.interest.any { it.chat == chat && it.message == message }
            }
            if (team == null && topic == null && pattern == null && !priorPattern && !priorVote) return
            if (originalQuestion(chat, message) != query) return
            mutex.withLock {
                if (!valid(token, policy)) return@withLock
                var current = memory?.let { data.value.withoutForgottenSources(it) } ?: data.value
                val votes = AssistPersonalizationPolicy.replacePattern(current.patterns, chat, message, pattern)
                if (priorVote) current = current.correctedInterest(chat, message, team?.id, topic)
                if (votes != current.patterns) current = current.copy(patterns = votes)
                if (current != data.value) saveLocked(current, activityOnly = true)
                val name = team?.name ?: topic ?: return@withLock
                if (current.muted.any { it.equals(name, true) }) return@withLock
                val existing = current.follows.firstOrNull { if (team != null) it.id == team.id else it.name.equals(name, true) }
                val event = AssistInterest(accepted, chat, message)
                if (existing != null) {
                    val updated = existing.recordInterest(event, p)
                    if (updated != existing) {
                        val changed = current.copy(follows = current.follows.map { if (it.id == existing.id) updated else it })
                        saveLocked(changed, activityOnly = true)
                    }
                    // Additional questions change ranking only. Never restart a follow or issue another search.
                    return@withLock
                }
                // Local feedback may reorder an approved follow, never authorize a new public query.
                if (!p.publicChecks || (team != null && !p.autoTeams) || (team == null && !p.autoTopics) || current.follows.size >= 20) return@withLock
                val next = if (team != null) {
                    current.addTeam(team, accepted, chat, message)
                } else {
                    if (current.follows.count { it.learned && !it.team && !it.expired(accepted) } >= 3) return@withLock
                    val follow = AssistFollow(java.util.UUID.randomUUID().toString(), name, accepted, chat, message, team = false)
                    current.copy(follows = current.follows + follow)
                }
                if (next != current) {
                    val added = next.follows.last().recordInterest(event, p)
                    saveLocked(next.copy(follows = next.follows.dropLast(1) + added))
                    AssistFollowNotice.added(added)
                    scheduleLocked(true)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Optional discovery must never interrupt message submission or overwrite an unreadable vault.
        }
    }

    internal suspend fun rearm(minimumDelay: Long) = mutex.withLock {
        if (ready.value && WorkManager.isInitialized()) armLocked(minimumDelay)
    }

    private fun armLocked(minimumDelay: Long) {
        val now = System.currentTimeMillis()
        val options = tasks.options.value
        val due = listOfNotNull(data.value.nextWake(now), data.value.alertTime(now)).minOrNull()
        if (!options.enabled || privacy.snapshot().enabled || due == null) {
            work.cancelUniqueWork(NEXT)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (options.unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<AssistWakeWorker>()
            .setInitialDelay(maxOf(minimumDelay, due - now), TimeUnit.MILLISECONDS)
            .setConstraints(constraints).build()
        work.enqueueUniqueWork(NEXT, ExistingWorkPolicy.REPLACE, request)
    }

    private fun scheduleLocked(refresh: Boolean, replace: Boolean = false, keepRefresh: Boolean = false) {
        val options = tasks.options.value
        val snapshot = data.value
        val now = System.currentTimeMillis()
        val alert = snapshot.alertTime(now)
        if (!options.enabled || !snapshot.hasWork(now) && alert == null) {
            if (replace || snapshot.configured) {
                work.cancelUniqueWork(PERIODIC)
                work.cancelUniqueWork(NEXT)
                work.cancelUniqueWork(REFRESH)
            }
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (options.unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        work.enqueueUniquePeriodicWork(
            PERIODIC,
            if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AssistFeedWorker>(3, TimeUnit.HOURS)
                .setInitialDelay(3, TimeUnit.HOURS).setConstraints(constraints).build()
        )
        if (replace) work.cancelUniqueWork(REFRESH)
        if (refresh && !privacy.snapshot().enabled && (snapshot.hasDueCheck(now) || alert == now)) {
            work.enqueueUniqueWork(
                REFRESH,
                if (keepRefresh) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<AssistFeedWorker>().setConstraints(constraints).build()
            )
        } else {
            armLocked(15_000L)
        }
    }

    /** Explicit panel and detail taps only. Ranking changes never enqueue a network request. */
    internal suspend fun visit(memory: StateFlow<FactVaultSnapshot>, item: AssistHighlight? = null) = withContext(Dispatchers.IO) {
        val policy = privacy.snapshot()
        if (policy.enabled || !tasks.options.value.enabled) return@withContext
        mutex.withLock {
            loadLocked()
            if (privacy.snapshot() != policy || !tasks.options.value.enabled) return@withLock
            val now = System.currentTimeMillis()
            val facts = memory.value
            val current = data.value.withoutForgottenSources(facts)
            val next = when {
                item == null -> current.visit(now, facts)
                item.deliveryId.isNotBlank() && item in current.visible(now, facts).highlights -> current.openHighlight(item, now, facts)
                else -> return@withLock
            }
            if (next != data.value) saveLocked(next, activityOnly = true)
        }
    }

    /** Claim an alert once, even if Home and an optional system overlay race for the same delivery. */
    internal suspend fun voiceEvent(item: AssistHighlight, event: VoiceHighlightEvent, memory: StateFlow<FactVaultSnapshot>): Boolean =
        withContext(Dispatchers.IO) {
            val policy = privacy.snapshot()
            if (policy.enabled || PrivacyModeStore.active()) return@withContext false
            mutex.withLock {
                loadLocked()
                val now = System.currentTimeMillis()
                val facts = memory.value
                val options = tasks.options.value
                fun allowed() = options.enabled &&
                    tasks.options.value == options &&
                    !PrivacyModeStore.active() &&
                    privacy.snapshot() == policy &&
                    memory.value === facts
                if (!allowed()) return@withLock false
                val current = data.value.withoutForgottenSources(facts, now)
                val visible = current.visible(now, facts)
                val follow = visible.follows.firstOrNull { it.id == item.followId }
                if (follow?.learned == true && !originalMatches(follow, facts)) return@withLock false
                val recorded = VoiceHighlights.record(visible, item, event, options, now, facts.permitsAssist()) ?: return@withLock false
                if (!allowed()) return@withLock false
                if (event == VoiceHighlightEvent.CHECK) return@withLock true
                // Never replace the stored list with the filtered Home view. Snoozed cards can reappear.
                val updated = recorded.voiceHistory.last()
                val history = VoiceHighlights.retained(current, now, facts.permitsAssist() && current.preferences.learning)
                val next = current.copy(voiceHistory = history.filterNot { it.key == updated.key } + updated)
                val opened = event == VoiceHighlightEvent.LISTENED || event == VoiceHighlightEvent.EXPLORED
                saveLocked(if (opened) next.openHighlight(item, now, facts) else next, activityOnly = true)
                allowed() && item in data.value.visible(System.currentTimeMillis(), facts).highlights
            }
        }

    suspend fun ask(item: AssistHighlight, profile: PlatformV2, memory: StateFlow<FactVaultSnapshot>): Int = mutex.withLock {
        loadLocked()
        require(tasks.options.value.enabled && profile.enabled && !privacy.snapshot().enabled)
        val now = System.currentTimeMillis()
        require(item.expires > now && item.id !in data.value.dismissed)
        if (item.kind == "calendar") {
            require((data.value.preferences.regional || data.value.preferences.holidays) && item.url.isEmpty())
        } else {
            require(item in data.value.visible(now, memory.value).highlights)
            val follow = data.value.follows.firstOrNull { it.id == item.followId && it.learned }
            if (follow != null) require(originalMatches(follow, memory.value))
        }
        val db = workspace.database
        val policy = privacy.snapshot()
        val selection = AssistProfileResolver.replySelection(item, data.value.preferences)
        require(!policy.enabled && AssistProfileResolver.matches(profile, selection))
        // The receipt is committed with both messages. It contains no topic or search
        // text, is removed with its chat and survives a crash before the feed is marked read.
        val receipt = "assist-chat:" + dev.chungjungsoo.gptmobile.data.research.researchHash(item.deliveryKey)
        fun ensureCurrent() {
            check(privacy.snapshot() == policy)
            // A source may be forgotten while Room is waiting for its transaction.
            if (item.kind != "calendar") check(item in data.value.visible(System.currentTimeMillis(), memory.value).highlights)
        }
        val opened = db.withTransaction {
            workspace.dao.get(receipt)?.takeIf { it.kind == "assist_chat" }?.chatId?.let { existing ->
                val previous = db.chatRoomDao().getChatRoomsByIds(listOf(existing)).singleOrNull()
                if (previous != null) {
                    require(!previous.isTemporary && !previous.privacyModeEnabled && !previous.privacyModeLocked)
                    ensureCurrent()
                    return@withTransaction existing
                }
            }
            val hideScore = data.value.preferences.hideScores && item.kind in setOf("score", "news")
            val title = if (hideScore) "Virtual Assist · Team update" else AssistBriefing.plain(item.title).take(75)
            val room = ChatRoomV2(title = title, enabledPlatform = listOf(profile.uid))
            val chat = db.chatRoomDao().addChatRoom(room).toInt()
            db.chatPlatformModelDao().upsertChatPlatformModel(ChatPlatformModelV2(chat, profile.uid, profile.model))
            val messages = db.messageDao()
            messages.addMessages(MessageV2(chatId = chat, content = "Open this Virtual Assist highlight", platformType = null))
            val parent = messages.rawLoadMessages(chat).single().id
            messages.addMessages(MessageV2(chatId = chat, content = item.chatBriefing(), platformType = profile.uid, linkedMessageId = parent))
            workspace.dao.save(WorkspaceRecord(receipt, "assist_chat", "Virtual Assist", "{}", chatId = chat))
            ensureCurrent()
            chat
        }
        ensureCurrent()
        if (item.deliveryKey !in data.value.opened) saveLocked(data.value.openHighlight(item, now, memory.value), activityOnly = true)
        ensureCurrent()
        opened
    }

    internal companion object {
        const val KEY = "virtual_assist_feed_v1"
        const val PERIODIC = "virtual-assist-highlights"
        const val NEXT = "virtual-assist-next"
        const val REFRESH = "virtual-assist-refresh"
    }
}

internal fun AssistFeedState.hasWork(now: Long): Boolean {
    val p = preferences
    if (!p.publicChecks) return false
    return (p.nearby && p.area.isNotBlank() && (p.stores || p.deals)) || follows.any { it.eligible(p, maxOf(now, it.snoozedUntil)) }
}

internal fun AssistFeedState.hasDueCheck(now: Long): Boolean = nextWake(now)?.let { it <= now } == true

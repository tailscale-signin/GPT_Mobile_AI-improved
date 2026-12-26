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
    private val work by lazy { WorkManager.getInstance(context) }
    private val data = MutableStateFlow(AssistFeedState())
    private val ready = MutableStateFlow(false)
    val state = data.asStateFlow()
    val loaded = ready.asStateFlow()
    private val codec = workspace.json
    private var revision = 0L

    private suspend fun loadLocked() {
        if (ready.value) return
        vault.read(KEY)?.let { bytes ->
            try {
                data.value = codec.decodeFromString<AssistFeedState>(bytes.decodeToString())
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

    private suspend fun saveLocked(next: AssistFeedState) {
        require(next.follows.size <= 20 && next.muted.size <= 100)
        val now = System.currentTimeMillis()
        var snapshot = next.copy(
            dismissed = next.dismissed.distinct().takeLast(80),
            highlights = next.highlights.filter { it.expires > now }.distinctBy { it.id }.sortedByDescending { it.at }.take(24)
        )
        if (data.value == snapshot) return
        // Preserve permissions, muted topics and counters even if many long public URLs fill the vault.
        while (true) {
            val bytes = codec.encodeToString(snapshot).encodeToByteArray()
            try {
                if (bytes.size <= 64 * 1024) {
                    vault.put(KEY, bytes)
                    break
                }
                require(snapshot.highlights.isNotEmpty())
                snapshot = snapshot.copy(highlights = snapshot.highlights.dropLast(1))
            } finally {
                bytes.fill(0)
            }
        }
        revision++
        data.value = snapshot
    }

    suspend fun edit(refresh: Boolean = false, transform: (AssistFeedState) -> AssistFeedState) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            saveLocked(transform(data.value))
            scheduleLocked(refresh)
        }
    }

    /** Revoke an outstanding worker's publish permission even when disabled then immediately re-enabled. */
    suspend fun configure(value: AssistOptions) = withContext(Dispatchers.IO) {
        mutex.withLock {
            tasks.configure(value)
            revision++
            if (value.enabled) loadLocked()
            scheduleLocked(value.enabled, replace = true)
        }
    }

    suspend fun restore() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            if (tasks.options.value.enabled) scheduleLocked(false)
        }
    }

    internal suspend fun current(token: Long, policy: Long): Boolean = mutex.withLock {
        valid(token, policy)
    }

    private fun valid(token: Long, policy: Long): Boolean {
        val protection = privacy.snapshot()
        return token == revision && tasks.options.value.enabled && !protection.enabled && protection.revision == policy
    }

    internal suspend fun publish(token: Long, policy: Long, next: AssistFeedState): Boolean = mutex.withLock {
        if (!valid(token, policy)) return@withLock false
        saveLocked(next)
        true
    }

    internal suspend fun stopWhenIdle() = mutex.withLock {
        if (ready.value && !data.value.hasWork(System.currentTimeMillis()) && WorkManager.isInitialized()) {
            work.cancelUniqueWork(PERIODIC)
        }
    }

    internal suspend fun originalTeam(chat: Int, message: Int): AssistTeam? {
        val room = workspace.database.chatRoomDao().getChatRoomsByIds(listOf(chat)).singleOrNull() ?: return null
        if (room.privacyModeEnabled || room.privacyModeLocked || room.isTemporary) return null
        val original = workspace.database.messageDao().message(message) ?: return null
        if (original.chatId != chat || original.platformType != null) return null
        return AssistFeedRules.candidate(original.content)
    }

    /** Called only from accepted, personal user-message capture. Never dispatch a prompt to a model. */
    internal suspend fun learn(query: String, chat: Int, message: Int, accepted: Long) {
        if (!tasks.options.value.enabled || privacy.snapshot().enabled || PrivacyModeStore.active()) return
        try {
            val policy = privacy.snapshot().revision
            val (token, snapshot) = read()
            val p = snapshot.preferences
            if (!p.learning || !p.autoTeams) return
            val team = AssistFeedRules.candidate(query) ?: return
            if (originalTeam(chat, message) != team) return
            mutex.withLock {
                if (!valid(token, policy)) return@withLock
                val current = data.value
                if (current.follows.size >= 20) return@withLock
                val next = current.addTeam(team, accepted, chat, message)
                if (next != current) {
                    saveLocked(next)
                    AssistFollowNotice.added(next.follows.last())
                    scheduleLocked(true)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Optional discovery must never interrupt message submission or overwrite an unreadable vault.
        }
    }

    private fun scheduleLocked(refresh: Boolean, replace: Boolean = false) {
        val options = tasks.options.value
        val snapshot = data.value
        if (!options.enabled || !snapshot.hasWork(System.currentTimeMillis())) {
            if (replace || snapshot.configured) {
                work.cancelUniqueWork(PERIODIC)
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
        if (refresh && !privacy.snapshot().enabled) {
            work.enqueueUniqueWork(
                REFRESH,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<AssistFeedWorker>().setConstraints(constraints).build()
            )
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
            if (follow != null) require(originalTeam(follow.sourceChat, follow.sourceMessage)?.id == follow.id)
        }
        val db = workspace.database
        db.withTransaction {
            val room = ChatRoomV2(title = item.title.take(75), enabledPlatform = listOf(profile.uid))
            val chat = db.chatRoomDao().addChatRoom(room).toInt()
            db.chatPlatformModelDao().upsertChatPlatformModel(ChatPlatformModelV2(chat, profile.uid, profile.model))
            val messages = db.messageDao()
            messages.addMessages(MessageV2(chatId = chat, content = "Open this Virtual Assist highlight", platformType = null))
            val parent = messages.rawLoadMessages(chat).single().id
            val body = buildString {
                appendLine("**Virtual Assist · Public update**")
                appendLine()
                appendLine("> " + AssistBriefing.plain(item.title))
                appendLine("> " + AssistBriefing.plain(item.detail))
                if (item.url.isNotBlank()) appendLine("[${AssistBriefing.plain(item.source)}](${item.url})")
                if (item.news.isNotBlank()) appendLine("> " + AssistBriefing.plain(item.news))
                if (item.newsUrl.isNotBlank()) appendLine("[Team news](${item.newsUrl})")
            }
            messages.addMessages(MessageV2(chatId = chat, content = body, platformType = profile.uid, linkedMessageId = parent))
            check(!privacy.snapshot().enabled)
            // A source may be forgotten while Room is waiting for its transaction.
            if (item.kind != "calendar") check(item in data.value.visible(System.currentTimeMillis(), memory.value).highlights)
            chat
        }
    }

    internal companion object {
        const val KEY = "virtual_assist_feed_v1"
        const val PERIODIC = "virtual-assist-highlights"
        const val REFRESH = "virtual-assist-refresh"
    }
}

internal fun AssistFeedState.hasWork(now: Long): Boolean {
    val p = preferences
    return (p.nearby && p.area.isNotBlank() && (p.stores || p.deals)) || follows.any { it.eligible(p, now) }
}

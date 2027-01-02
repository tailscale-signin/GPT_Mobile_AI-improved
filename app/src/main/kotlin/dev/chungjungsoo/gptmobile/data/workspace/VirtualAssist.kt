package dev.chungjungsoo.gptmobile.data.workspace

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchProvider
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchProviderConfig
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchTool
import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import dev.chungjungsoo.gptmobile.data.security.SecretVaultException
import dev.chungjungsoo.gptmobile.util.NotificationManager
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class AssistTask(
    val profile: String,
    val due: Long,
    val hours: Long = 0,
    val search: Boolean = false,
    val paused: Boolean = false,
    val seen: List<String> = emptyList(),
    val status: String = "Scheduled",
    val chat: Int? = null,
    val unread: Boolean = false,
    val completed: Boolean = false,
    val deliveredAt: Long = 0L,
    val routineDay: Int = 0,
    val routineMinute: Int = 0,
    val routineZone: String = "",
    val routineMemoryId: String = "",
    val snoozed: Boolean = false,
    val homeOnly: Boolean = false,
    val profileRevision: String = ""
) {
    /** Recurring briefings can reuse a chat while an older Home card is still on screen. */
    internal fun dismissDelivery(shown: AssistTask): AssistTask =
        if (chat == shown.chat && deliveredAt == shown.deliveredAt) copy(unread = false) else this

    fun eligible(now: Long, manual: Boolean) = !paused && !completed && (now >= due || manual && search)
}

data class AssistOptions(val enabled: Boolean = false, val notifications: Boolean = false, val unmetered: Boolean = true, val quiet: Boolean = true)
data class AssistItem(val id: String, val task: AssistTask, val text: String)

internal data class AssistSource(val title: String, val url: String, val summary: String, val publishedDate: String = "") {
    val identity get() = dev.chungjungsoo.gptmobile.data.research.researchHash(url.substringBefore('?') + "|" + title.lowercase())
}

/** Only quoted, non-executable evidence enters the briefing. Never feed search results to an agent with tools. */
internal object AssistBriefing {
    fun plain(text: String): String = text.replace(Regex("""[\p{Cc}\p{Cf}\[\]<>*_#`|\\]"""), " ").replace(Regex("""\s+"""), " ").trim()

    // Keep competing publishers until the feed has compared the evidence.
    fun candidates(payload: JsonObject): List<AssistSource> =
        (payload["results"] as? JsonArray).orEmpty().take(10).mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            fun field(key: String) = (row[key] as? JsonPrimitive)?.content.orEmpty().take(1024)
            val url = (row["url"] as? JsonPrimitive)?.content?.takeIf { it.length <= 1024 } ?: return@mapNotNull null
            val uri = runCatching { URI(url) }.getOrNull() ?: return@mapNotNull null
            if (uri.scheme != "https" || uri.host.isNullOrEmpty() || uri.userInfo != null || url.any { it in "()<>\\" }) return@mapNotNull null
            val title = plain(field("title").replace(" | ", " - ")).take(140)
            if (title.isBlank()) return@mapNotNull null
            val snippet = plain(field("snippet")).removePrefix(title).trim().take(350)
            AssistSource(title, url, snippet, field("publishedDate").take(64))
        }

    fun sources(payload: JsonObject, seen: List<String>): List<AssistSource> =
        candidates(payload).distinctBy { it.identity }.distinctBy { it.title.lowercase() }.filterNot { it.identity in seen }.take(3)

    /** Revise the extract locally. Rank complete sentences and keep attribution on the lead. */
    internal fun lead(subject: String, items: List<AssistSource>): Pair<Int, String>? {
        fun words(text: String) = text.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length > 2 }.toSet()
        val keywords = words(subject)
        return items.flatMapIndexed { index, item ->
            item.summary.split(Regex("""(?<=[.!?])\s+""")).map { it.trim() }
                .filter { it.length in 36..260 && it.last() in ".!?" && !it.endsWith("...") && !it.contains("http", true) }
                .map { index to it }
        }.maxByOrNull { (index, sentence) ->
            words(sentence).intersect(keywords).size * 10 - index
        }
    }

    fun compose(subject: String, items: List<AssistSource>): String = buildString {
        append("**Virtual Assist · ")
        if (items.isEmpty()) {
            append("Reminder**\n\n").append(plain(subject)).append("\n\nWhat would you like to do next?")
        } else {
            append("Search update**\n\n")
            val lead = lead(subject, items)
            append("**").append(plain(subject)).append("**\n\n")
            if (lead != null) {
                val source = items[lead.first]
                append("According to [").append(URI(source.url).host).append("](").append(source.url).append("), “").append(lead.second).append("”\n\n")
            }
            append(if (items.size == 1) "One new public result" else "${items.size} new public results")
            val printed = mutableSetOf<String>()
            items.forEach { item ->
                append("\n- [").append(item.title).append("](").append(item.url).append(")")
                val detail = item.summary.removePrefix(lead?.second.orEmpty()).trim()
                if (detail.isNotBlank() && (lead == null || !detail.contains(lead.second)) && printed.add(detail.lowercase())) {
                    append(" — ").append(detail)
                }
            }
            append("\n\nAsk a follow-up to explore these findings.")
        }
    }
}

internal class AssistTaskLimitException : IllegalArgumentException("Remove an older reminder or topic first.")

/** Schedule IDs alone enter WorkManager. Keep topics out of job inputs, logs and lock-screen previews. */
@Singleton
class AssistStore @Inject constructor(
    @ApplicationContext context: Context,
    private val workspace: WorkspaceRepository,
    private val secrets: SecretVault
) {
    private val manager by lazy { WorkManager.getInstance(context) }
    private val prefs = context.getSharedPreferences("virtual_assist", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(AssistOptions(prefs.getBoolean("enabled", false), prefs.getBoolean("notify", false), prefs.getBoolean("wifi", true), prefs.getBoolean("quiet", true)))
    val options = state.asStateFlow()
    private val mutex = Mutex()
    internal fun decode(row: WorkspaceRecord): AssistTask? =
        if (row.kind == KIND && idPattern.matches(row.id)) runCatching { workspace.json.decodeFromString<AssistTask>(row.payload) }.getOrNull() else null

    internal suspend fun topic(id: String): String? {
        if (!idPattern.matches(id)) return null
        val bytes = secrets.read(id) ?: return null
        return try {
            bytes.decodeToString().take(240)
        } finally {
            bytes.fill(0)
        }
    }

    val items = workspace.database.invalidationTracker.createFlow("workspace_records")
        .map { workspace.dao.list(KIND) }.distinctUntilChanged().map { rows ->
            rows.mapNotNull { row ->
                val task = decode(row) ?: return@mapNotNull null
                val label = try {
                    topic(row.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                AssistItem(row.id, task, label ?: "Unavailable on this device")
            }
        }

    suspend fun configure(value: AssistOptions) = mutex.withLock {
        prefs.edit().putBoolean("enabled", value.enabled).putBoolean("notify", value.notifications)
            .putBoolean("wifi", value.unmetered).putBoolean("quiet", value.quiet).apply()
        state.value = value
        workspace.dao.list(KIND).forEach { row -> decode(row)?.let { schedule(row.id, it) } }
    }

    suspend fun addRoutine(text: String, profile: String, weekday: Int, minuteOfDay: Int, routineMemoryId: String = "") {
        val task = AssistSchedule.routine(weekday, minuteOfDay, System.currentTimeMillis())
            .copy(profile = profile.ifBlank { "home" }, routineMemoryId = routineMemoryId)
        add(if (routineMemoryId.isBlank()) text else "Weekly routine", task)
    }

    suspend fun rescheduleRoutine(id: String, weekday: Int, minuteOfDay: Int) = change(id) { old ->
        AssistSchedule.reschedule(old, weekday, minuteOfDay, System.currentTimeMillis())
    }

    suspend fun snoozeRoutine(id: String) = change(id) { old ->
        require(old.routineDay > 0 && !old.paused)
        old.copy(due = System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1), unread = false, snoozed = true, status = "Snoozed for one hour")
    }

    suspend fun completeRoutine(id: String) = change(id) { old ->
        require(old.routineDay > 0)
        old.copy(unread = false, status = "Done · Next week")
    }

    /** Reserve one non-reminder alert per local calendar day across concurrent workers and process restarts. */
    internal suspend fun reserveDigest(expected: AssistOptions, now: Long): Boolean = mutex.withLock {
        if (state.value != expected || !expected.enabled || !expected.notifications || expected.quietAt(now)) return@withLock false
        val day = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
        if (prefs.getLong("last_digest_day", Long.MIN_VALUE) >= day) return@withLock false
        prefs.edit().putLong("last_digest_day", day).commit()
    }

    suspend fun add(text: String, task: AssistTask) = addIfAllowed(text, task) { true }

    internal suspend fun addIfAllowed(text: String, task: AssistTask, allowed: () -> Boolean) = mutex.withLock {
        require(text.isNotBlank() && text.length <= 240 && task.profile.isNotBlank() && state.value.enabled)
        val existing = workspace.dao.list(KIND)
        if (existing.size >= 40) throw AssistTaskLimitException()
        if (task.routineMemoryId.isNotBlank()) {
            require(existing.none { decode(it)?.routineMemoryId == task.routineMemoryId }) { "This routine is already scheduled." }
        }
        check(allowed())
        val id = "assist_" + UUID.randomUUID()
        val bytes = text.trim().encodeToByteArray()
        try {
            try {
                secrets.put(id, bytes)
            } finally {
                bytes.fill(0)
            }
            check(allowed())
            workspace.dao.save(WorkspaceRecord(id, KIND, "Virtual Assist", workspace.json.encodeToString(task)))
            // Await the durable enqueue before telling the user their reminder was set.
            check(allowed())
            checkNotNull(withTimeoutOrNull(10_000L) { schedule(id, task).await() })
            check(allowed())
        } catch (failure: Exception) {
            // A late worker can only read an opaque ID. With no backing record it cannot deliver.
            withContext(NonCancellable) {
                try {
                    workspace.dao.delete(id)
                } finally {
                    secrets.delete(id)
                }
            }
            throw failure
        }
    }

    suspend fun change(id: String, update: (AssistTask) -> AssistTask?) = mutex.withLock {
        val next = workspace.database.withTransaction {
            val row = workspace.dao.get(id) ?: return@withTransaction null
            val old = decode(row) ?: return@withTransaction null
            val task = update(old)
            // A stale UI action returning the unchanged task must not invalidate a delivery in flight.
            if (task == old) return@withTransaction null
            if (task == null) {
                workspace.dao.delete(id)
            } else {
                val changedAt = maxOf(System.currentTimeMillis(), row.updatedAt + 1L)
                workspace.dao.save(row.copy(payload = workspace.json.encodeToString(task), updatedAt = changedAt))
            }
            old to task
        } ?: return@withLock
        val result = next.second
        if (result == null) {
            manager.cancelAllWorkByTag(id)
            secrets.delete(id)
        } else if (result.paused != next.first.paused || result.due != next.first.due) {
            schedule(id, result)
        }
    }

    internal suspend fun publish(
        entry: WorkspaceRecord,
        updated: AssistTask,
        subject: String,
        body: String?,
        model: String,
        expected: AssistOptions,
        valid: () -> Boolean = { true }
    ): Int? = mutex.withLock {
        if (state.value != expected || !expected.enabled) return@withLock null
        val db = workspace.database
        db.withTransaction {
            if (workspace.dao.get(entry.id) != entry) return@withTransaction null
            check(valid())
            val chat = if (body == null) {
                null
            } else {
                // Continue only our own recurring briefing, on the same saved route.
                val receipt = buildJsonObject { put("task", entry.id) }.toString()
                val previous = updated.chat?.takeIf { updated.search && updated.hours > 0L }?.let { chatId ->
                    val marker = workspace.dao.get("assist-chat:task:$chatId")
                    if (marker?.kind != "assist_chat" || marker.chatId != chatId || marker.payload != receipt) return@let null
                    val room = db.chatRoomDao().getChatRoom(chatId) ?: return@let null
                    if (room.isTemporary || room.isArchived || room.privacyModeEnabled || room.privacyModeLocked || room.activePlatform != listOf(updated.profile)) return@let null
                    val binding = db.chatPlatformModelDao().getByChatId(chatId).singleOrNull()
                    room.takeIf { binding?.platformUid == updated.profile && binding.model == model }
                }
                val id = if (previous == null) {
                    val room = ChatRoomV2(title = "Virtual Assist · " + AssistBriefing.plain(subject).take(64), enabledPlatform = listOf(updated.profile))
                    val created = db.chatRoomDao().addChatRoom(room).toInt()
                    db.chatPlatformModelDao().upsertChatPlatformModel(ChatPlatformModelV2(created, updated.profile, model))
                    created
                } else {
                    db.chatRoomDao().editChatRoom(previous.copy(updatedAt = System.currentTimeMillis() / 1000))
                    previous.id
                }
                val dao = db.messageDao()
                val prompt = if (updated.search) "Follow this topic" else "Remind me"
                dao.addMessages(MessageV2(chatId = id, content = "$prompt · $subject", platformType = null))
                val parent = dao.latestUserId(id).also { check(it > 0) }
                dao.addMessages(MessageV2(chatId = id, content = body, platformType = updated.profile, linkedMessageId = parent))
                // Synthetic prompts are not user questions. Keep every delivery out of interest and routine learning.
                workspace.dao.save(WorkspaceRecord("assist-chat:task:$id", "assist_chat", "Virtual Assist", receipt, chatId = id))
                id
            }
            val task = if (chat == null) updated else updated.copy(chat = chat, unread = true, deliveredAt = System.currentTimeMillis())
            workspace.dao.save(entry.copy(payload = workspace.json.encodeToString(task), updatedAt = System.currentTimeMillis()))
            // Roll back the complete chat and receipt if access changed while waiting on Room.
            check(valid())
            chat
        }
    }

    suspend fun reconcile() = mutex.withLock {
        if (!state.value.enabled) return@withLock
        workspace.dao.list(KIND).forEach { row ->
            val original = decode(row) ?: return@forEach
            val next = AssistSchedule.rebase(original, System.currentTimeMillis())
            if (next != original) workspace.dao.save(row.copy(payload = workspace.json.encodeToString(next)))
            schedule(row.id, next, keep = next == original)
        }
    }

    /** Only an unread Home entry is created. The routine never becomes an AI chat or a notification. */
    internal suspend fun publishRoutine(entry: WorkspaceRecord, task: AssistTask, expected: AssistOptions, valid: () -> Boolean) = mutex.withLock {
        if (state.value != expected || !expected.enabled || workspace.dao.get(entry.id) != entry) return@withLock
        val now = System.currentTimeMillis()
        val anchored = AssistSchedule.rebase(task, now)
        val next = AssistSchedule.advance(anchored, now)
        check(valid())
        // Append before committing the next due date. A retry can observe only one accepted occurrence.
        schedule(entry.id, next, append = true).await()
        workspace.database.withTransaction {
            check(valid())
            if (workspace.dao.get(entry.id) == entry) {
                workspace.dao.save(entry.copy(payload = workspace.json.encodeToString(next), updatedAt = now))
            }
        }
    }

    private fun schedule(id: String, task: AssistTask, keep: Boolean = false, append: Boolean = false): Operation {
        if (task.paused || task.completed || !state.value.enabled) {
            return manager.cancelAllWorkByTag(id)
        }
        val delay = (task.due - System.currentTimeMillis()).coerceAtLeast(0)
            .coerceAtMost(if (task.routineDay > 0 && !task.snoozed) ASSIST_DAY else Long.MAX_VALUE)
        val data = workDataOf("id" to id)
        val constraints = constraints(task.search)
        return if (task.hours in 1..168) {
            manager.enqueueUniquePeriodicWork(
                id,
                if (keep) ExistingPeriodicWorkPolicy.KEEP else ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<AssistWorker>(task.hours, TimeUnit.HOURS).setConstraints(constraints).setInputData(data).setInitialDelay(delay, TimeUnit.MILLISECONDS).addTag(id).build()
            )
        } else {
            val policy = when {
                append -> ExistingWorkPolicy.APPEND_OR_REPLACE
                keep -> ExistingWorkPolicy.KEEP
                else -> ExistingWorkPolicy.REPLACE
            }
            manager.enqueueUniqueWork(id, policy, OneTimeWorkRequestBuilder<AssistWorker>().setInputData(data).setConstraints(constraints).setInitialDelay(delay, TimeUnit.MILLISECONDS).addTag(id).build())
        }
    }

    private fun constraints(search: Boolean) = Constraints.Builder().apply {
        if (search) setRequiredNetworkType(if (state.value.unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
    }.build()

    fun checkNow(id: String) {
        require(idPattern.matches(id))
        manager.enqueueUniqueWork(
            "check_$id",
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<AssistWorker>()
                .setInputData(workDataOf("id" to id, "manual" to true)).setConstraints(constraints(true)).addTag(id).build()
        )
    }

    companion object {
        const val KIND = "virtual_assist"
        private val idPattern = Regex("assist_[a-f0-9-]{36}")
    }
}

@HiltWorker
class AssistWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val store: AssistStore,
    private val workspace: WorkspaceRepository,
    private val settings: SettingRepository,
    private val network: NetworkClient,
    private val privacy: PrivacyModeStore,
    private val notifications: NotificationManager,
    private val vault: javax.inject.Provider<FactVaultRepository>,
    private val feed: javax.inject.Provider<AssistFeedStore>,
    private val resolver: javax.inject.Provider<dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver>? = null
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate.await()
        val id = inputData.getString("id") ?: return Result.failure()
        val manual = inputData.getBoolean("manual", false)
        val options = store.options.value
        if (!options.enabled) return Result.success()
        val retry = runAttemptCount < 3
        val entry = try {
            workspace.dao.get(id) ?: return Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return if (retry) Result.retry() else Result.failure()
        }
        val task = store.decode(entry) ?: return Result.success()
        suspend fun deferred(message: String): Result {
            val pause = !retry && task.hours == 0L
            try {
                // Only the same still-pending record may be updated. A delivered or edited task wins.
                store.publish(entry, task.copy(status = message, paused = pause), "", null, "", options)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return if (retry) Result.retry() else Result.failure()
            }
            return if (retry) Result.retry() else Result.success()
        }
        try {
            val now = System.currentTimeMillis()
            if (task.routineDay > 0) {
                if (task.paused || task.completed || manual) return Result.success()
                val policy = privacy.snapshot()
                if (policy.enabled) return deferred("Paused by Privacy Mode")
                val memory = if (task.routineMemoryId.isNotBlank()) vault.get().also { it.ensureLoadedReadOnly() } else null
                val settings = if (memory != null) feed.get().read().second.preferences else null
                fun active() = memory == null ||
                    settings?.suggestRoutines == true &&
                    feed.get().state.value.preferences == settings &&
                    memory.state.value.assistRoutineActive(task.routineMemoryId)
                if (!active()) {
                    store.publish(entry, task.copy(paused = true, unread = false, status = "Review the linked memory"), "", null, "", options)
                    return Result.success()
                }
                store.publishRoutine(entry, task, options) { policy == privacy.snapshot() && active() }
                return Result.success()
            }
            if (!task.eligible(now, manual)) {
                // A clock change can wake one-time work before its wall-clock deadline.
                // Success would retire the only job while the reminder still appears scheduled.
                if (!manual && !task.paused && !task.completed && task.hours == 0L && now < task.due) return Result.retry()
                // Periodic jobs use the OS schedule. A late prior run must not skip the next interval.
                if (!task.search || task.paused || task.completed || task.hours == 0L || manual) return Result.success()
                if (now + TimeUnit.MINUTES.toMillis(15) < task.due) return Result.retry()
            }
            val policy = privacy.snapshot()
            if (policy.enabled) return deferred("Paused by Privacy Mode")
            if (task.homeOnly) {
                val ready = task.copy(unread = true, completed = true, deliveredAt = now, status = "Ready on Home")
                store.publish(entry, ready, "", null, "", options) { privacy.snapshot() == policy }
                return Result.success()
            }
            val subject = try {
                store.topic(id)
            } catch (_: SecretVaultException) {
                null
            } ?: return deferred("Recreate this task on this device")
            val profiles = settings.fetchPlatformV2s()
            val profile = AssistProfileResolver.taskProfile(profiles, task.profile, task.profileRevision)
                ?: return deferred("Review the task’s AI profile and model")
            if (privacy.snapshot() != policy) return deferred("Privacy settings changed")
            val access = if (task.search) feed.get().read() else null

            // Never acquire the feed mutex inside the task lock. A new preferences instance
            // invalidates old results even when public checks were switched off and back on.
            fun liveGrant() = privacy.snapshot() == policy &&
                (access == null || access.second.preferences.publicChecks && feed.get().state.value.preferences === access.second.preferences)
            val sources = if (access != null) {
                val features = settings.getFeatureSettings()
                if (!AssistProfileResolver.canSearch(profile, features)) return deferred("Check Web Search, background work and profile access")
                val safe = (features.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
                val effort = access.second.preferences.intelligence.availableWhen(features.ultraIntelligenceEnabled)
                val pin = access.second.preferences.searchConnection
                val route = if (pin.isEmpty()) {
                    null
                } else {
                    if (features.spendBudget.enforced || profile.uid != access.second.preferences.profile) return deferred("Review the search connection and profile")
                    resolver?.get()?.assistSearch(profile.uid, pin) ?: return deferred("Review the search connection")
                }
                when (route?.searchPreflight?.invoke()) {
                    null -> Unit
                    "cooldown" -> return deferred("Search is cooling down · Retrying later")
                    else -> return deferred("Review the search connection")
                }
                suspend fun searchAllowed(): Boolean {
                    if (!access.second.preferences.publicChecks || !feed.get().current(access.first, policy.revision)) return false
                    val latest = settings.getFeatureSettings()
                    return (route == null || !latest.spendBudget.enforced && route.canReuseResult?.invoke() == true) &&
                        store.options.value == options &&
                        workspace.dao.get(id) == entry &&
                        AssistProfileResolver.taskProfile(settings.fetchPlatformV2s(), task.profile, task.profileRevision) == profile &&
                        AssistProfileResolver.canSearch(profile, latest) &&
                        (latest.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch == safe &&
                        access.second.preferences.intelligence.availableWhen(latest.ultraIntelligenceEnabled) == effort &&
                        liveGrant()
                }
                val search = route?.tool ?: WebSearchTool(WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = safe), network)
                if (store.options.value != options || workspace.dao.get(id) != entry) return Result.success()
                if (!searchAllowed()) return deferred("Review search permission")
                val limit = AssistRefreshLimit.forEffort(effort)
                val result = withTimeoutOrNull(18_000L) {
                    search.execute(
                        id,
                        buildJsonObject {
                            put("query", AssistPublicChecks.taskQuery(subject))
                            put("maxResults", limit.results)
                            put("recencyDays", 7)
                        }
                    )
                } ?: return deferred("Search unavailable · retry later")
                val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject
                if (result.isError || payload == null) return deferred("Search unavailable · retry later")
                if (!searchAllowed()) return deferred("Check search permissions")
                AssistBriefing.sources(payload, task.seen)
            } else {
                if (AssistProfileResolver.taskProfile(settings.fetchPlatformV2s(), task.profile, task.profileRevision) != profile) return deferred("Profile changed")
                emptyList()
            }
            if (!liveGrant()) return deferred("Privacy settings changed")
            val deliver = !task.search || sources.isNotEmpty()
            val next = task.copy(
                profileRevision = CapturedProviderAuthority.routeRevision(profile),
                completed = task.hours == 0L,
                seen = (sources.map { it.identity } + task.seen).distinct().take(60),
                due = AssistSchedule.afterCheck(task, now, manual),
                status = if (deliver) "Delivered" else "No new results"
            )
            val chat = store.publish(entry, next, subject, if (deliver) AssistBriefing.compose(subject, sources) else null, profile.model, options, ::liveGrant)
            suspend fun currentDelivery(chatId: Int): Boolean {
                val latest = workspace.dao.get(id)?.let(store::decode) ?: return false
                return latest.chat == chatId &&
                    latest.unread &&
                    !latest.paused &&
                    latest.profile == next.profile &&
                    latest.profileRevision == next.profileRevision &&
                    store.options.value == options &&
                    liveGrant()
            }
            val quiet = options.quietAt(System.currentTimeMillis())
            if (chat != null &&
                !quiet &&
                options.notifications &&
                applicationContext.assistNotificationsAvailable() &&
                currentDelivery(chat) &&
                (!task.search || store.reserveDigest(options, System.currentTimeMillis()) && currentDelivery(chat))
            ) {
                try {
                    notifications.showAIResponseNotification(chat.toString(), title = "Virtual Assist", content = if (task.search) "Your update is ready." else "You have a reminder.")
                } catch (_: SecurityException) { /* The Home inbox remains available without Android notifications. */ }
            }
            return Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (retry) return Result.retry()
            deferred("Check this task and try again")
            return Result.failure()
        }
    }
}

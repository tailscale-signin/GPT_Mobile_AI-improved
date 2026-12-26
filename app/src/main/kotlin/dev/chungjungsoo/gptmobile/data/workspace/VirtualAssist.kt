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
import dev.chungjungsoo.gptmobile.data.database.entity.ChatPlatformModelV2
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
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
    val deliveredAt: Long = 0L
) {
    fun eligible(now: Long, manual: Boolean) = !paused && !completed && (now >= due || manual && search)
}

data class AssistOptions(val enabled: Boolean = false, val notifications: Boolean = false, val unmetered: Boolean = true, val quiet: Boolean = true)
data class AssistItem(val id: String, val task: AssistTask, val text: String)

internal data class AssistSource(val title: String, val url: String, val summary: String) {
    val identity get() = dev.chungjungsoo.gptmobile.data.research.researchHash(url.substringBefore('?') + "|" + title.lowercase())
}

/** Only quoted, non-executable evidence enters the briefing. Never feed search results to an agent with tools. */
internal object AssistBriefing {
    fun plain(text: String): String = text.replace(Regex("""[\p{Cc}\p{Cf}\[\]<>*_#`|\\]"""), " ").replace(Regex("""\s+"""), " ").trim()
    fun sources(payload: JsonObject, seen: List<String>): List<AssistSource> =
        (payload["results"] as? JsonArray).orEmpty().take(10).mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            fun field(key: String) = (row[key] as? JsonPrimitive)?.content.orEmpty().take(1024)
            val url = field("url")
            val uri = runCatching { URI(url) }.getOrNull() ?: return@mapNotNull null
            if (uri.scheme != "https" || uri.host.isNullOrEmpty() || uri.userInfo != null || url.any { it in "()<>\\" }) return@mapNotNull null
            val title = plain(field("title")).take(140)
            if (title.isBlank()) return@mapNotNull null
            val snippet = plain(field("snippet")).removePrefix(title).trim().take(350)
            AssistSource(title, url, snippet)
        }.distinctBy { it.identity }.distinctBy { it.title.lowercase() }.filterNot { it.identity in seen }.take(3)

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

    suspend fun add(text: String, task: AssistTask) = addIfAllowed(text, task) { true }

    internal suspend fun addIfAllowed(text: String, task: AssistTask, allowed: () -> Boolean) = mutex.withLock {
        require(text.isNotBlank() && text.length <= 240 && task.profile.isNotBlank() && state.value.enabled)
        if (workspace.dao.list(KIND).size >= 40) throw AssistTaskLimitException()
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
            if (task == null) workspace.dao.delete(id) else workspace.dao.save(row.copy(payload = workspace.json.encodeToString(task), updatedAt = System.currentTimeMillis()))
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

    internal suspend fun publish(entry: WorkspaceRecord, updated: AssistTask, subject: String, body: String?, model: String, expected: AssistOptions): Int? = mutex.withLock {
        if (state.value != expected || !expected.enabled) return@withLock null
        val db = workspace.database
        db.withTransaction {
            if (workspace.dao.get(entry.id) != entry) return@withTransaction null
            val chat = if (body == null) {
                null
            } else {
                val room = ChatRoomV2(title = "Virtual Assist · " + AssistBriefing.plain(subject).take(64), enabledPlatform = listOf(updated.profile))
                val id = db.chatRoomDao().addChatRoom(room).toInt()
                db.chatPlatformModelDao().upsertChatPlatformModel(ChatPlatformModelV2(id, updated.profile, model))
                val dao = db.messageDao()
                val prompt = if (updated.search) "Follow this topic" else "Remind me"
                dao.addMessages(MessageV2(chatId = id, content = "$prompt · $subject", platformType = null))
                val parent = dao.rawLoadMessages(id).single().id
                dao.addMessages(MessageV2(chatId = id, content = body, platformType = updated.profile, linkedMessageId = parent))
                id
            }
            val task = if (chat == null) updated else updated.copy(chat = chat, unread = true, deliveredAt = System.currentTimeMillis())
            workspace.dao.save(entry.copy(payload = workspace.json.encodeToString(task), updatedAt = System.currentTimeMillis()))
            chat
        }
    }

    suspend fun reconcile() = mutex.withLock {
        if (state.value.enabled) workspace.dao.list(KIND).forEach { row -> decode(row)?.let { schedule(row.id, it, keep = true) } }
    }

    private fun schedule(id: String, task: AssistTask, keep: Boolean = false): Operation {
        if (task.paused || task.completed || !state.value.enabled) {
            return manager.cancelAllWorkByTag(id)
        }
        val delay = (task.due - System.currentTimeMillis()).coerceAtLeast(0)
        val data = workDataOf("id" to id)
        val constraints = constraints(task.search)
        return if (task.hours in 1..168) {
            manager.enqueueUniquePeriodicWork(
                id,
                if (keep) ExistingPeriodicWorkPolicy.KEEP else ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<AssistWorker>(task.hours, TimeUnit.HOURS).setConstraints(constraints).setInputData(data).setInitialDelay(delay, TimeUnit.MILLISECONDS).addTag(id).build()
            )
        } else {
            manager.enqueueUniqueWork(id, if (keep) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<AssistWorker>().setInputData(data).setConstraints(constraints).setInitialDelay(delay, TimeUnit.MILLISECONDS).addTag(id).build())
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
    private val notifications: NotificationManager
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
            if (!task.eligible(now, manual)) {
                // Periodic jobs use the OS schedule. A late prior run must not skip the next interval.
                if (!task.search || task.paused || task.completed || task.hours == 0L || manual) return Result.success()
                if (now + TimeUnit.MINUTES.toMillis(15) < task.due) return Result.retry()
            }
            if (privacy.snapshot().enabled) return deferred("Paused by Privacy Mode")
            val subject = try {
                store.topic(id)
            } catch (_: SecretVaultException) {
                null
            } ?: return deferred("Recreate this task on this device")
            val profile = settings.fetchPlatformV2s().firstOrNull { it.uid == task.profile && it.enabled } ?: return deferred("Profile unavailable")
            val sources = if (task.search) {
                val features = settings.getFeatureSettings()
                if (profile.disableAllTools ||
                    profile.disableRemoteTools ||
                    !features.backgroundGeneration ||
                    !features.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.WEB_SEARCH)
                ) {
                    return deferred("Check Web Search, background work and profile access")
                }
                val safe = (features.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
                val search = WebSearchTool(WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = safe), network)
                if (store.options.value != options || workspace.dao.get(id) != entry) return Result.success()
                if (privacy.snapshot().enabled) return deferred("Paused by Privacy Mode")
                val result = search.execute(
                    id,
                    buildJsonObject {
                        put("query", "$subject latest updates")
                        put("maxResults", 6)
                        put("recencyDays", 7)
                    }
                )
                val payload = (result.content as? ToolResultContent.Json)?.value as? JsonObject
                if (result.isError || payload == null) return deferred("Search unavailable · retry later")
                AssistBriefing.sources(payload, task.seen)
            } else {
                emptyList()
            }
            if (privacy.snapshot().enabled) return deferred("Paused by Privacy Mode")
            if (settings.fetchPlatformV2s().none { it == profile }) return deferred("Profile changed")
            if (task.search) {
                val latest = settings.getFeatureSettings()
                if (!latest.backgroundGeneration || !latest.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.WEB_SEARCH)) return deferred("Check Web Search and background work")
            }
            val deliver = !task.search || sources.isNotEmpty()
            val next = task.copy(
                completed = task.hours == 0L,
                seen = (sources.map { it.identity } + task.seen).distinct().take(60),
                due = if (manual && task.hours > 0) task.due else now + TimeUnit.HOURS.toMillis(task.hours),
                status = if (deliver) "Delivered" else "No new results"
            )
            val chat = store.publish(entry, next, subject, if (deliver) AssistBriefing.compose(subject, sources) else null, profile.model, options)
            val quiet = options.quietAt(System.currentTimeMillis())
            if (chat != null && !quiet && options.notifications && store.options.value == options && !privacy.snapshot().enabled) {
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

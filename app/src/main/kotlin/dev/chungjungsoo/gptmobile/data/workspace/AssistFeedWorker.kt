package dev.chungjungsoo.gptmobile.data.workspace

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchProvider
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchProviderConfig
import dev.chungjungsoo.gptmobile.data.agent.tool.WebSearchTool
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.util.NotificationManager
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Background work reads the current opt-ins. Only resolved public labels ever reach a search tool. */
@HiltWorker
class AssistFeedWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val feed: AssistFeedStore,
    private val tasks: AssistStore,
    private val memory: FactVaultRepository,
    private val settings: SettingRepository,
    private val network: NetworkClient,
    private val privacy: PrivacyModeStore,
    private val notifications: NotificationManager
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate.await()
        return try {
            if (!tasks.options.value.enabled || privacy.snapshot().enabled) return Result.success()
            withTimeoutOrNull(180_000L) { refresh() } ?: retryLater()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            retryLater()
        }
    }

    private fun retryLater() = if (runAttemptCount < 2) Result.retry() else Result.failure()

    private suspend fun validSource(f: AssistFollow): Boolean {
        if (!f.learned) return true
        val snapshot = memory.state.value
        if (!snapshot.permitsAssist() || f.suppressedBy(snapshot)) return false
        val scope = memory.scopeForChat(f.sourceChat)
        if (scope.key != "personal" || scope.isTemporary || scope.privacyLocked || f.sourceChat in scope.privateChatIds) return false
        if (feed.originalTeam(f.sourceChat, f.sourceMessage)?.id != f.id) return false
        val latest = memory.state.value
        return latest.permitsAssist() && !f.suppressedBy(latest)
    }

    private suspend fun refresh(): Result {
        val now = System.currentTimeMillis()
        val policy = privacy.snapshot()
        val (token, saved) = feed.read()
        val options = tasks.options.value
        if (policy.enabled || !options.enabled) return Result.success()
        if (saved.follows.any { it.learned }) memory.load()
        val start = saved.withoutForgottenSources(memory.state.value)
        val p = start.preferences
        if (!start.hasWork(now)) {
            if (start !== saved) feed.publish(token, policy.revision, start)
            feed.stopWhenIdle()
            return Result.success()
        }
        val profile = settings.fetchPlatformV2s().firstOrNull { it.enabled && (p.profile.isEmpty() || it.uid == p.profile) }
        val config = settings.getFeatureSettings()
        val safe = (config.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
        if (profile == null ||
            profile.disableAllTools ||
            profile.disableRemoteTools ||
            !config.backgroundGeneration ||
            !config.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.WEB_SEARCH)
        ) {
            feed.publish(token, policy.revision, start.copy(status = "Check your reply profile, Web Search and background permissions"))
            return Result.success()
        }
        suspend fun allowed(): Boolean {
            if (!feed.current(token, policy.revision)) return false
            val current = settings.getFeatureSettings()
            return current.backgroundGeneration &&
                current.isToolPluginEnabledForProfile(profile.uid, ToolPluginId.WEB_SEARCH) &&
                (current.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch == safe &&
                settings.fetchPlatformV2s().any { it == profile }
        }
        val search = WebSearchTool(WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = safe), network)
        var unavailable = false
        suspend fun stories(topic: String, follow: AssistFollow? = null): List<AssistSource> {
            if (!allowed() || (follow != null && !validSource(follow))) return emptyList()
            try {
                val results = withTimeoutOrNull(18_000) {
                    search.execute(
                        "virtual_assist",
                        buildJsonObject {
                            put("query", topic)
                            put("maxResults", 8)
                            put("recencyDays", 7)
                        }
                    )
                }
                val payload = (results?.content as? ToolResultContent.Json)?.value as? JsonObject
                if (results != null && !results.isError && payload != null) return AssistBriefing.sources(payload, emptyList())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A news outage must not erase a verified score.
            }
            unavailable = true
            return emptyList()
        }
        val cards = start.highlights.filter { it.expires > now }.toMutableList()
        val follows = start.follows.associateBy { it.id }.toMutableMap()
        var local = start.lastLocal
        val manual = start.status == "Waiting for an allowed network"
        val due = start.follows.filter {
            it.eligible(p, now) && (manual || now - it.lastCheck >= if (it.team) 2 * 3_600_000L else 7 * ASSIST_DAY)
        }.sortedBy { it.lastCheck }.take(4)
        for (follow in due) {
            if (!allowed()) return Result.success()
            val id = follow.id
            if (!validSource(follow)) {
                follows.remove(id)
                cards.removeAll { it.followId == id }
                continue
            }
            val team = AssistSports.find(id)
            if (follow.team && team == null) continue
            var updated = follow.copy(lastCheck = now)
            var card = cards.firstOrNull { it.followId == id }
            if (team != null) {
                val finals = try {
                    if (!allowed() || !validSource(follow)) return Result.success()
                    AssistSports.finals(team, maxOf(follow.started, follow.lastGame), network)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    unavailable = true
                    emptyList()
                }
                val progress = AssistFeedRules.games(updated, finals, card, now)
                updated = progress.first
                card = progress.second
            }
            if (!updated.finished && (team == null || p.news)) {
                val query = if (team == null) "${follow.name} latest news" else "${team.name} ${team.league} team news"
                val article = AssistFeedRules.story(follow, stories(query, follow), now)
                if (article != null) {
                    updated = updated.copy(lastNews = article.id)
                    card = if (card != null && card.kind == "score") {
                        card.copy(news = article.title, newsUrl = article.url)
                    } else {
                        article
                    }
                }
            }
            cards.removeAll { it.followId == id }
            if (card != null) cards.add(card)
            follows[id] = updated
        }
        if (p.nearby && p.area.isNotBlank() && (manual || now - local >= ASSIST_DAY)) {
            for (deal in listOf(false, true)) {
                if (!(if (deal) p.deals else p.stores)) continue
                val query = p.area.trim() + if (deal) " store offers discount valid through" else " new store grand opening date"
                val candidate = stories(query).firstNotNullOfOrNull { AssistNearby.card(it, p.area, deal, now) }
                if (candidate != null && cards.none { it.id == candidate.id }) {
                    cards.removeAll { it.kind == candidate.kind }
                    cards.add(candidate)
                }
            }
            local = now
        }
        if (!allowed()) return Result.success()
        for (f in due) if (f.id in follows && !validSource(f)) return Result.success()
        val next = start.copy(
            follows = follows.values.toList(),
            highlights = cards,
            lastLocal = local,
            status = if (unavailable) "Some sources are unavailable. Check again later." else "Checked for updates"
        )
        if (!feed.publish(token, policy.revision, next)) return Result.success()
        val quiet = options.quiet && LocalTime.now().hour !in 8..21
        val changed = next.visible(now, memory.state.value).highlights.filter { card -> start.highlights.none { it.id == card.id } }
        if (changed.isNotEmpty() &&
            options.notifications &&
            !quiet &&
            tasks.options.value == options &&
            privacy.snapshot() == policy &&
            feed.state.value.visible(System.currentTimeMillis(), memory.state.value).highlights.any { it in changed }
        ) {
            try {
                notifications.showAssistHighlights()
            } catch (_: SecurityException) {
                // Home stays available when Android has denied notification permission.
            }
        }
        feed.stopWhenIdle()
        return Result.success()
    }
}

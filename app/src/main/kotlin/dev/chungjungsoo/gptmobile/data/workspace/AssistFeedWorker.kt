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
import dev.chungjungsoo.gptmobile.data.context.CapturedProviderAuthority
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.repository.ChatRepositoryImpl
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.util.NotificationManager
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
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
    private val notifications: NotificationManager,
    private val replies: Provider<ChatRepositoryImpl>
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

    private suspend fun validSource(f: AssistFollow): Boolean = feed.validSource(f, memory)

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
            if (start !== saved) feed.publish(token, policy.revision, start, memory.state)
            feed.stopWhenIdle()
            return Result.success()
        }
        if (!p.publicChecks) return Result.success()
        val config = settings.getFeatureSettings()
        val profile = AssistProfileResolver.resolve(settings.fetchPlatformV2s(), p, config, search = true)
        val safe = (config.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
        val effort = p.intelligence.availableWhen(config.ultraIntelligenceEnabled)
        val limits = AssistRefreshLimit.forEffort(effort)
        if (profile == null) {
            feed.publish(token, policy.revision, start.copy(status = "Check your reply profile, Web Search and background permissions"), memory.state)
            return Result.success()
        }

        suspend fun permitted(): Boolean {
            val current = settings.getFeatureSettings()
            return tasks.options.value == options &&
                privacy.snapshot() == policy &&
                p.intelligence.availableWhen(current.ultraIntelligenceEnabled) == effort &&
                (current.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch == safe &&
                AssistProfileResolver.resolve(settings.fetchPlatformV2s(), p, current, search = true) == profile
        }

        suspend fun allowed(): Boolean = feed.current(token, policy.revision) && permitted()
        val search = WebSearchTool(WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = safe), network)
        var errors = 0
        var retrySoon = false
        var sourceRetryAt: Long? = null
        suspend fun stories(topic: String, follow: AssistFollow? = null): List<AssistSource> {
            if (!allowed() || (follow != null && !validSource(follow))) return emptyList()
            try {
                val results = withTimeoutOrNull(18_000) {
                    search.execute(
                        "virtual_assist",
                        buildJsonObject {
                            put("query", topic)
                            put("maxResults", if (follow == null) minOf(8, limits.results) else limits.results)
                            put("recencyDays", if (follow?.team == true) 2 else 7)
                        }
                    )
                }
                val payload = (results?.content as? ToolResultContent.Json)?.value as? JsonObject
                if (results != null && !results.isError && payload != null) {
                    return if (follow == null) AssistBriefing.sources(payload, emptyList()) else AssistBriefing.candidates(payload)
                }
                val retryable = (payload?.get("retryable") as? JsonPrimitive)?.booleanOrNull ?: (results == null)
                val cooldown = (payload?.get("cooldownUntil") as? JsonPrimitive)?.longOrNull ?: 0L
                if (retryable) sourceRetryAt = maxOf(sourceRetryAt ?: 0L, cooldown)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A news outage must not erase a verified score.
                sourceRetryAt = sourceRetryAt ?: 0L
            }
            errors++
            return emptyList()
        }
        val cards = start.highlights.filter { it.expires > now }.mapNotNull(AssistStories::cleanCached).toMutableList()
        val follows = start.follows.associateBy { it.id }.toMutableMap()
        var local = start.lastLocal
        val manual = start.status == "Waiting for an allowed network"
        val due = start.follows.filter {
            it.eligible(p, now) && (manual || now >= AssistPublicChecks.next(it))
        }.sortedBy { AssistPublicChecks.next(it) }.take(limits.topics)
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
            val previousErrors = errors
            sourceRetryAt = null
            var updated = follow.copy(lastCheck = now, retryAt = 0L)
            var card = cards.firstOrNull { it.followId == id }
            if (team != null) {
                val finals = try {
                    if (!allowed() || !validSource(follow)) return Result.success()
                    AssistSports.finals(team, maxOf(follow.started, follow.lastGame), network)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    errors++
                    sourceRetryAt = 0L
                    emptyList()
                }
                val progress = AssistFeedRules.games(updated, finals, card, now)
                updated = progress.first
                card = progress.second
            }
            if (!updated.finished && (team == null || p.news)) {
                val query = AssistStories.query(follow, team, now)
                val article = AssistFeedRules.story(follow, stories(query, follow), now)
                if (article != null) {
                    updated = AssistStories.remember(updated, article)
                    card = if (card != null && card.kind == "score") {
                        card.copy(news = article.title, newsUrl = article.url)
                    } else {
                        article
                    }
                }
            }
            cards.removeAll { it.followId == id }
            if (card != null) cards.add(card)
            // Keep the last verified update. A source outage should not cost an entire weekly interval.
            follows[id] = if (errors > previousErrors) {
                val nextAttempt = AssistPublicChecks.afterFailure(follow.team, System.currentTimeMillis(), runAttemptCount, sourceRetryAt)
                retrySoon = retrySoon || nextAttempt.quick
                updated.copy(lastCheck = follow.lastCheck, retryAt = nextAttempt.at)
            } else {
                updated
            }
        }
        if (p.nearby && p.area.isNotBlank() && (manual || now - local >= ASSIST_DAY)) {
            val previousErrors = errors
            sourceRetryAt = null
            for (deal in listOf(false, true)) {
                if (!(if (deal) p.deals else p.stores)) continue
                val query = p.area.trim() + if (deal) " store offers discount valid through" else " new store grand opening date"
                val candidate = stories(query).firstNotNullOfOrNull { AssistNearby.card(it, p.area, deal, now) }
                if (candidate != null && cards.none { it.id == candidate.id }) {
                    cards.removeAll { it.kind == candidate.kind }
                    cards.add(candidate)
                }
            }
            if (errors == previousErrors) {
                local = now
            } else {
                retrySoon = retrySoon || AssistPublicChecks.afterFailure(false, System.currentTimeMillis(), runAttemptCount, sourceRetryAt).quick
            }
        }
        if (!allowed()) return Result.success()
        for (f in due) if (f.id in follows && !validSource(f)) return Result.success()
        val revision = CapturedProviderAuthority.routeRevision(profile)
        val prepared = cards.map { it.prepareForDelivery(profile.uid, revision) }.toMutableList()
        if (AssistPublicBriefing.enabled(profile, p) && !config.spendBudget.enforced) {
            val index = cards.indexOfFirst { item ->
                item.deliveryId.isBlank() &&
                    item.kind in setOf("news", "topic") &&
                    item.followId in follows &&
                    item.checkedAt == now &&
                    item.publishedDate.isNotBlank() &&
                    item.detail.isNotBlank() &&
                    item.id !in start.dismissed &&
                    start.highlights.none { it.id == item.id }
            }
            if (index >= 0) {
                val item = prepared[index]
                val follow = follows.getValue(item.followId)
                val summary = replies.get().composeAssistBrief(profile, item, p) { allowed() && validSource(follow) }
                if (!allowed() || !validSource(follow)) return Result.success()
                if (summary != null) prepared[index] = item.copy(briefing = summary, aiWritten = true)
            }
        }
        val next = start.copy(
            follows = follows.values.toList(),
            highlights = prepared,
            lastLocal = local,
            status = when {
                retrySoon -> "Some sources are unavailable. Retrying automatically."
                errors > 0 -> "Some sources are unavailable. Keeping available highlights."
                else -> "Checked for updates"
            }
        )
        if (!feed.publish(token, policy.revision, next, memory.state)) return Result.success()
        // Alert for the highest ranked new change. A replay, a dismissed card or a
        // vault size eviction must never generate a deep link to a missing update.
        val changed = feed.state.value.visible(now, memory.state.value).highlights.firstOrNull { card ->
            card.deliveryId.isNotBlank() && start.highlights.none { it.id == card.id }
        }
        if (changed != null && p.voiceOverlay && p.voiceHighlights && p.voicePopups && permitted() && privacy.snapshot() == policy) {
            val live = feed.state.value.visible(System.currentTimeMillis(), memory.state.value)
            val brief = VoiceHighlights.next(live, options, System.currentTimeMillis())
            if (brief != null && start.highlights.none { it.id == brief.item.id }) {
                dev.chungjungsoo.gptmobile.util.showVoiceHighlightOverlay(
                    applicationContext,
                    brief,
                    p.voicePosition,
                    p.voiceTimeoutSeconds,
                    permitted = {
                        tasks.options.value == options &&
                            privacy.snapshot() == policy &&
                            feed.state.value.preferences == p &&
                            brief.item in feed.state.value.highlights &&
                            !VoiceHighlights.quiet(p, options, System.currentTimeMillis())
                    },
                    reserve = { feed.voiceEvent(brief.item, VoiceHighlightEvent.SHOWN, memory.state) },
                    dismiss = { feed.voiceEvent(brief.item, VoiceHighlightEvent.DISMISSED, memory.state) },
                    move = { y ->
                        feed.edit { current ->
                            if (current.preferences != p || privacy.snapshot() != policy || tasks.options.value != options) {
                                current
                            } else {
                                current.copy(preferences = p.copy(voicePosition = y))
                            }
                        }
                    }
                )
            }
        }
        if (changed != null &&
            options.notifications &&
            feed.state.value.voiceHistory.none { it.key == changed.deliveryKey && it.shownAt > 0L } &&
            permitted() &&
            feed.state.value.preferences == p &&
            tasks.reserveDigest(options, System.currentTimeMillis()) &&
            tasks.options.value == options &&
            privacy.snapshot() == policy &&
            changed in feed.state.value.visible(System.currentTimeMillis(), memory.state.value).highlights
        ) {
            try {
                notifications.showAssistHighlights(changed.deliveryId)
            } catch (_: SecurityException) {
                // Home stays available when Android has denied notification permission.
            }
        }
        feed.stopWhenIdle()
        return if (retrySoon && permitted()) Result.retry() else Result.success()
    }
}

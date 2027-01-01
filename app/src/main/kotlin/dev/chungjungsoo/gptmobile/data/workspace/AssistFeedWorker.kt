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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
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
    private val replies: Provider<ChatRepositoryImpl>,
    private val resolver: Provider<dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver>? = null
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            dev.chungjungsoo.gptmobile.data.readiness.StartupRecoveryGate.await()
            if (!tasks.options.value.enabled || privacy.snapshot().enabled) return Result.success()
            feed.runCheck {
                val result = withTimeoutOrNull(180_000L) { refresh() } ?: return@runCheck retryLater()
                feed.rearm(if (feed.state.value.activity.firstOrNull()?.outcome == AssistOutcome.BLOCKED) 3 * 3_600_000L else 15_000L)
                result
            }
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
        val (version, saved) = feed.read()
        var token = version
        val options = tasks.options.value
        if (policy.enabled || !options.enabled) return Result.success()
        if (saved.follows.any { it.learned }) memory.load()
        val start = saved.withoutForgottenSources(memory.state.value)
        val p = start.preferences
        val dueCheck = start.hasDueCheck(now)
        if (!dueCheck && start.nextAlert(options, now, policy.revision) != now) {
            if (start !== saved) feed.publish(token, policy.revision, start, memory.state)
            feed.stopWhenIdle()
            return Result.success()
        }
        val config = settings.getFeatureSettings()
        val profiles = settings.fetchPlatformV2s()
        val profile = AssistProfileResolver.resolve(profiles, p, config, search = true)
        val safe = (config.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch
        val effort = p.intelligence.availableWhen(config.ultraIntelligenceEnabled)
        val limits = AssistRefreshLimit.forEffort(effort)
        val route = if (profile != null && profile.uid == p.profile && p.searchConnection.isNotEmpty() && !config.spendBudget.enforced) {
            resolver?.get()?.assistSearch(profile.uid, p.searchConnection)
        } else {
            null
        }
        val preflight = route?.searchPreflight?.invoke()
        val connected = route != null && (preflight == null || preflight == "cooldown") && route.canReuseResult?.invoke() == true
        if (profile == null || p.searchConnection.isNotEmpty() && !connected) {
            val message = AssistProfileResolver.checkBlocker(profiles, p, config) ?: "Review the selected search connection"
            val blocked = start.record(AssistCheck(ACCESS_CHECK, now, AssistOutcome.BLOCKED)).copy(status = message, requested = emptyList())
            feed.consumeAlerts(token, policy.revision)
            feed.publish(token, policy.revision, blocked, memory.state)
            return Result.success()
        }

        suspend fun permitted(): Boolean {
            val current = settings.getFeatureSettings()
            return (route == null || !current.spendBudget.enforced && route.canReuseResult?.invoke() == true) &&
                tasks.options.value == options &&
                privacy.snapshot() == policy &&
                p.intelligence.availableWhen(current.ultraIntelligenceEnabled) == effort &&
                (current.pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).searchSafeSearch == safe &&
                AssistProfileResolver.resolve(settings.fetchPlatformV2s(), p, current, search = true) == profile
        }

        suspend fun allowed(): Boolean = feed.current(token, policy.revision) && permitted()
        val revision = CapturedProviderAuthority.routeRevision(profile)
        suspend fun deliverDigest() {
            val time = System.currentTimeMillis()
            val current = feed.state.value
            if (current.nextAlert(options, time, policy.revision) != time || !allowed()) return
            val keys = current.retainedAlerts(options, time, policy.revision).mapTo(hashSetOf()) { it.delivery }
            val item = current.visible(time, memory.state.value).highlights.firstOrNull {
                it.deliveryId in keys && it.replyProfile == profile.uid && it.replyRevision == revision
            }
            val follow = current.follows.firstOrNull { it.id == item?.followId }
            if (item == null || !applicationContext.assistNotificationsAvailable() || follow != null && !validSource(follow)) {
                feed.consumeAlerts(token, policy.revision)
                return
            }
            if (!allowed() || options.quietAt(System.currentTimeMillis())) return
            if (!feed.consumeAlerts(token, policy.revision)) return
            fun stillUnread(): Boolean {
                val live = feed.state.value.visible(System.currentTimeMillis(), memory.state.value)
                return item in live.highlights &&
                    item.deliveryKey !in live.opened &&
                    live.voiceHistory.none { it.key == item.deliveryKey && it.shownAt > 0L }
            }
            if (!stillUnread() || !tasks.reserveDigest(options, System.currentTimeMillis()) || !allowed() || !stillUnread()) return
            try {
                notifications.showAssistHighlights(item.deliveryId)
            } catch (_: SecurityException) {
                // Home stays available if Android revokes permission between the check and the post.
            }
        }

        // A restart or end of quiet hours can require delivery with no public search due.
        if (!dueCheck) {
            deliverDigest()
            feed.stopWhenIdle()
            return Result.success()
        }
        val search = route?.tool ?: WebSearchTool(WebSearchProviderConfig(WebSearchProvider.AUTO, "", "", safeSearch = safe), network)
        var errors = 0
        var snapshot = start
        var candidates = 0
        var repeated = false
        var sourceRetryAt: Long? = null
        suspend fun stories(topic: String, follow: AssistFollow? = null): List<AssistSource> {
            if (!allowed() || (follow != null && !validSource(follow))) return emptyList()
            if (preflight == "cooldown") {
                errors++
                sourceRetryAt = sourceRetryAt ?: 0L
                return emptyList()
            }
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
                if (results != null && !results.isError && payload?.get("results") is kotlinx.serialization.json.JsonArray) {
                    val found = AssistBriefing.candidates(payload)
                    candidates += (payload["results"] as kotlinx.serialization.json.JsonArray).size.coerceAtMost(10)
                    return found
                }
                val retryable = (payload?.get("retryable") as? JsonPrimitive)?.booleanOrNull ?: (results == null)
                val cooldown = (payload?.get("cooldownUntil") as? JsonPrimitive)?.longOrNull ?: 0L
                if (retryable || cooldown > now) sourceRetryAt = maxOf(sourceRetryAt ?: 0L, cooldown)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A news outage must not erase a verified score.
                sourceRetryAt = sourceRetryAt ?: 0L
            }
            errors++
            return emptyList()
        }
        val cards = start.highlights.filter { !it.savedOnly && it.expires > now }.mapNotNull(AssistStories::cleanCached).toMutableList()
        val follows = start.follows.associateBy { it.id }.toMutableMap()
        var local = start.lastLocal
        val nearbyDue = start.hasLocalSource && start.nextLocal() <= now
        val nearbyFirst = nearbyDue &&
            when (start.requested.firstOrNull()) {
                LOCAL_CHECK -> true
                null -> start.follows.none { it.eligible(p, now) && AssistPublicChecks.next(it) < start.nextLocal() }
                else -> false
            }
        val due = start.due(now, limits.topics - if (nearbyFirst) 1 else 0)
        val checkNearby = nearbyDue && due.size < limits.topics
        val total = due.size + if (checkNearby) 1 else 0

        // A source owns one checkpoint. A lost lease stops the entire refresh.
        suspend fun checkFollow(index: Int, follow: AssistFollow): Boolean {
            candidates = 0
            repeated = false
            if (!allowed()) return false
            val id = follow.id
            if (!validSource(follow)) {
                follows.remove(id)
                cards.removeAll { it.followId == id }
                return true
            }
            val team = AssistSports.find(id)
            if (follow.team && team == null) {
                follows[id] = follow.copy(paused = true)
                snapshot = snapshot.record(AssistCheck(id, now, AssistOutcome.BLOCKED, batchAt = now))
                return true
            }
            feed.checkingSource(id, index + 1, total)
            val previousErrors = errors
            sourceRetryAt = null
            var updated = follow
            val prior = cards.firstOrNull { it.followId == id }
            var card = prior
            if (team != null) {
                val finals = try {
                    if (!allowed() || !validSource(follow)) return false
                    withTimeoutOrNull(18_000L) { AssistSports.finals(team, maxOf(follow.started, follow.lastGame), network) }
                        ?: throw java.io.IOException("Score check timed out")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    errors++
                    sourceRetryAt = 0L
                    emptyList()
                }
                candidates += finals.size
                repeated = finals.any { it.id in follow.finals }
                val progress = AssistFeedRules.games(updated, finals, card, now)
                updated = progress.first
                card = progress.second
            }
            if (!updated.finished && (team == null || p.news)) {
                val query = AssistStories.query(follow, team, now)
                val sources = stories(query, follow)
                val article = AssistStories.select(follow, sources, now, prior)
                repeated = repeated || sources.any { it.url == prior?.url || it.title == prior?.title }
                if (article != null) {
                    updated = AssistStories.remember(updated, article)
                    card = if (card != null && card.kind == "score") {
                        card.copy(news = article.title, newsUrl = article.url)
                    } else {
                        article.withPrevious(prior)
                    }
                }
            }
            cards.removeAll { it.followId == id }
            if (card != null) cards.add(card)
            // Keep the last verified update. A source outage should not cost an entire weekly interval.
            val failed = errors > previousErrors
            val changed = card != null && card != prior
            val completed = System.currentTimeMillis()
            val checked = if (failed) updated.missed(completed, sourceRetryAt) else updated.success(completed)
            follows[id] = checked
            snapshot = snapshot.record(
                AssistCheck(
                    id,
                    completed,
                    assistOutcome(failed, changed, candidates, repeated),
                    candidates,
                    if (changed) 1 else 0,
                    checked.retryAt,
                    if (changed) card?.id.orEmpty() else "",
                    batchAt = now
                )
            )
            if (!allowed() || !validSource(follow)) return false
            val partial = snapshot.copy(
                follows = follows.values.toList(),
                highlights = cards.map { it.prepareForDelivery(profile.uid, revision) }
            )
            token = feed.checkpoint(token, policy.revision, partial, memory.state) ?: return false
            cards.clear()
            cards.addAll(partial.highlights)
            return true
        }
        for ((index, follow) in due.withIndex()) {
            if (!checkFollow(index, follow)) return Result.success()
        }
        if (checkNearby) {
            feed.checkingSource(LOCAL_CHECK, total, total)
            var firstLocalId = ""
            candidates = 0
            var added = 0
            val previousErrors = errors
            sourceRetryAt = null
            for (deal in listOf(false, true)) {
                if (!(if (deal) p.deals else p.stores)) continue
                val query = p.area.trim() + if (deal) " store offers discount valid through" else " new store grand opening date"
                val candidate = stories(query).firstNotNullOfOrNull { AssistNearby.card(it, p.area, deal, now) }
                if (candidate != null && cards.none { it.id == candidate.id }) {
                    cards.removeAll { it.kind == candidate.kind }
                    cards.add(candidate)
                    if (added == 0) firstLocalId = candidate.id
                    added++
                }
            }
            val failed = errors != previousErrors
            val completed = System.currentTimeMillis()
            val retry = if (failed) AssistPublicChecks.afterFailure(false, completed, start.localFailures, sourceRetryAt) else null
            val retryAt = if (retry?.quick == true) maxOf(retry.at, completed + 60_000L * (start.localFailures + 1)) else retry?.at ?: 0L
            if (!failed) local = completed
            snapshot = snapshot.copy(
                localRetryAt = retryAt,
                localFailures = if (retry?.quick == true) start.localFailures + 1 else 0
            ).record(AssistCheck(LOCAL_CHECK, completed, assistOutcome(failed, added > 0, candidates, false), candidates, added, retryAt, firstLocalId, batchAt = now))
        }
        suspend fun publishHighlights(): Result {
            if (!allowed()) return Result.success()
            for (f in due) if (f.id in follows && !validSource(f)) return Result.success()
            val prepared = cards.map { it.prepareForDelivery(profile.uid, revision) }.toMutableList()
            if (checkNearby) {
                // As with follows, save nearby results before optional summary generation can time out.
                val partial = snapshot.copy(follows = follows.values.toList(), highlights = prepared, lastLocal = local)
                token = feed.checkpoint(token, policy.revision, partial, memory.state) ?: return Result.success()
            }
            if (AssistPublicBriefing.enabled(profile, p) && !config.spendBudget.enforced) {
                val index = cards.indexOfFirst { item ->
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
            val next = snapshot.copy(follows = follows.values.toList(), highlights = prepared, lastLocal = local)
            token = feed.checkpoint(token, policy.revision, next, memory.state) ?: return Result.success()
            // Alert for the highest ranked new change. A replay, a dismissed card or a
            // vault size eviction must never generate a deep link to a missing update.
            val changed = feed.state.value.visible(now, memory.state.value).highlights.firstOrNull { card ->
                !card.savedOnly && card.deliveryId.isNotBlank() && start.highlights.none { it.id == card.id }
            }
            if (changed != null && p.voiceOverlay && p.voiceHighlights && p.voicePopups && !config.voiceChatTurnedOff && !settings.getFeatureSettings().voiceChatTurnedOff && permitted() && privacy.snapshot() == policy) {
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
            deliverDigest()
            feed.stopWhenIdle()
            return Result.success()
        }
        return publishHighlights()
    }
}

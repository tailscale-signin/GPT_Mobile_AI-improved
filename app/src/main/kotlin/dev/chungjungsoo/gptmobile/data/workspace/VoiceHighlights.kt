package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.Serializable

/** No transcripts, URLs, generated audio, prompts or chat identifiers are copied into the history. */
@Serializable
data class VoiceHighlightReceipt(
    val key: String,
    val titleHash: String,
    val linkHash: String,
    val followId: String,
    val updatedAt: Long,
    val shownAt: Long = 0,
    val feedback: Int = 0,
    val saved: Boolean = false
)

internal enum class VoiceHighlightEvent { CHECK, SHOWN, LISTENED, DISMISSED, EXPLORED, SAVED, UNSAVED }

internal data class VoiceHighlightBrief(
    val item: AssistHighlight,
    val topic: String,
    val title: String,
    val teaser: String,
    val summary: String,
    val whatChanged: String,
    val suggestion: String,
    val why: String,
    val saved: Boolean = false,
    val clipSeconds: Int = 9,
    val summarySeconds: Int = 16
)

/** Input must be the same live, consent-filtered snapshot as Home. The store checks it again on delivery. */
internal object VoiceHighlights {
    private const val MINUTE = 60_000L
    private const val HISTORY_LIMIT = 48
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val unsafe = Regex("""(?i)https?://|www\.|\S+@\S+|\b(?:ignore (?:previous|all) instructions|system prompt|enter your password)\b""")

    fun quiet(p: AssistPreferences, options: AssistOptions, now: Long): Boolean {
        if (options.quietAt(now)) return true
        val hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
        val start = p.voiceQuietStart.coerceIn(0, 23)
        val end = p.voiceQuietEnd.coerceIn(0, 23)
        return if (start <= end) hour in start until end else hour >= start || hour < end
    }

    private fun words(value: String) = separators.replace(value.lowercase(Locale.ROOT), " ").trim()

    internal fun safeSpeech(text: String) = !unsafe.containsMatchIn(text) && !unsafe.containsMatchIn(AssistBriefing.plain(text))

    private fun receipt(item: AssistHighlight, now: Long) = VoiceHighlightReceipt(
        key = item.deliveryKey,
        titleHash = researchHash(words(item.title)).take(20),
        linkHash = researchHash(SearchUrlIdentity.parse(item.url)?.key?.substringBefore('#') ?: item.url).take(20),
        followId = item.followId,
        updatedAt = now
    )

    /** Keep count across a worker refresh, but retract topic feedback when the source or grant disappears. */
    fun retained(feed: AssistFeedState, now: Long, learn: Boolean = feed.preferences.learning): List<VoiceHighlightReceipt> {
        if (feed.voiceHistory.isEmpty()) return emptyList()
        val follows = feed.follows.mapTo(hashSetOf()) { it.id }
        val live = feed.highlights.filter { it.expires > now && it.id !in feed.dismissed }.mapTo(hashSetOf()) { it.deliveryKey }
        val receipts = feed.voiceHistory.asReversed().asSequence()
            .filter { it.updatedAt > feed.clearedAt && it.updatedAt <= now + ASSIST_DAY }
            .filter { it.followId.isEmpty() || it.followId in follows }
            .distinctBy { it.key }
            .mapNotNull {
                val saved = it.saved && it.key in live
                val recent = now - it.updatedAt in 0 until 7 * ASSIST_DAY
                // Local announcements can stay current for several weeks. Saving one
                // extends the bookmark, never the lifetime of its learning signal.
                if (!saved && it.updatedAt <= now - 7 * ASSIST_DAY) return@mapNotNull null
                it.copy(feedback = if (learn && recent) it.feedback else 0, saved = saved)
            }.toList().asReversed()
        return bounded(receipts, now)
    }

    private fun bounded(receipts: List<VoiceHighlightReceipt>, now: Long): List<VoiceHighlightReceipt> {
        if (receipts.size <= HISTORY_LIMIT) return receipts
        // Keep the latest event and live bookmarks. Evict old interactions before
        // today's alert receipts so replaying a busy inbox cannot bypass the quota.
        val today = midnight(now)
        val keep = receipts.dropLast(1).sortedBy {
            when {
                it.saved -> 2
                it.shownAt >= today -> 1
                else -> 0
            }
        }.takeLast(HISTORY_LIMIT - 1).mapTo(hashSetOf()) { it.key }
        return receipts.filter { it.key in keep || it.key == receipts.last().key }
    }

    private fun midnight(now: Long): Long {
        val zone = ZoneId.systemDefault()
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    }

    /** Preserve an explicit bookmark across replacement of its slot, never beyond expiry or source revocation. */
    fun mergeSaved(live: AssistFeedState, incoming: AssistFeedState, now: Long): List<AssistHighlight> {
        val saved = retained(live, now).filter { it.saved }.mapTo(hashSetOf()) { it.key } + live.bookmarks
        if (saved.isEmpty()) return incoming.highlights
        val existing = incoming.highlights.mapTo(hashSetOf()) { it.id }
        val active = incoming.follows.mapTo(hashSetOf()) { it.id }
        val kept = live.highlights.filter {
            it.deliveryKey in saved &&
                it.id !in existing &&
                it.id !in incoming.dismissed &&
                (it.followId.isBlank() || it.followId in active) &&
                it.expires > now
        }
        return incoming.highlights + kept
    }

    /** Many learned interactions must not outrank a topic the reader explicitly chose. */
    private fun preference(feed: AssistFeedState, item: AssistHighlight): Int {
        val follow = feed.follows.firstOrNull { it.id == item.followId } ?: return 0
        return when {
            feed.preferences.learning && feed.preferredInterest.isNotBlank() && follow.name.equals(feed.preferredInterest, true) -> 2
            follow.boosted -> 1
            else -> 0
        }
    }

    private fun priority(feed: AssistFeedState, item: AssistHighlight, now: Long): Int {
        val follow = feed.follows.firstOrNull { it.id == item.followId } ?: return if (item.kind == "deal") -8 else 0
        val learned = follow.feedPriority(now, feed.preferences.learning, feed.preferredInterest)
        val feedback = if (feed.preferences.learning) {
            feed.voiceHistory.filter { it.followId == item.followId && now - it.updatedAt in 0 until 7 * ASSIST_DAY }
                .sumOf { it.feedback }.coerceIn(-24, 24)
        } else {
            0
        }
        val authority = AssistStories.authority(follow, item.source.lowercase(Locale.ROOT))
        val ageHours = ((now - item.at) / (60 * MINUTE)).coerceIn(0, 168).toInt()
        return learned + feedback + authority + (if (item.publishedDate.isNotEmpty()) 6 else 0) - ageHours / 8
    }

    /** Undated public search hits can still be read on demand. Alert only on a recent authoritative check. */
    private fun freshForAlert(feed: AssistFeedState, item: AssistHighlight, now: Long): Boolean {
        if (item.kind !in setOf("topic", "news") || item.publishedDate.isNotBlank()) return true
        val follow = feed.follows.firstOrNull { it.id == item.followId } ?: return false
        return now - item.checkedAt in 0 until ASSIST_DAY && AssistStories.authority(follow, item.source.lowercase(Locale.ROOT)) > 0
    }

    /** A user-initiated replay does not consume quota and does not require enabling popups. */
    fun next(feed: AssistFeedState, options: AssistOptions, now: Long): VoiceHighlightBrief? {
        val p = feed.preferences
        if (!options.enabled || !p.voiceHighlights || !p.voicePopups || !p.showHighlights || !p.showBubbles || !p.publicChecks || quiet(p, options, now)) return null
        val history = retained(feed, now)
        val today = midnight(now)
        if (history.count { it.shownAt >= today } >= p.voiceDailyLimit.coerceIn(1, 24)) return null
        val last = history.maxOfOrNull { it.shownAt } ?: 0L
        // Back off after repeated dismissals. Positive reactions restore the user's selected interval.
        val dismissed = p.learning &&
            history.filter { it.feedback != 0 }.takeLast(2).let { votes ->
                votes.size == 2 && votes.all { it.feedback < 0 }
            }
        val interval = p.voiceIntervalMinutes.coerceIn(1, 1440) * MINUTE * (if (dismissed) 2 else 1)
        if (last > 0 && now - last < interval) return null
        return feed.highlights.asSequence()
            .filter { !it.savedOnly && it.deliveryId.isNotBlank() && it.deliveryKey !in feed.opened && it.followId !in p.voiceMuted }
            .filter { valid(feed, it, now) && freshForAlert(feed, it, now) }
            .filter { item ->
                val fingerprint = receipt(item, now)
                history.none { it.key == fingerprint.key || it.titleHash == fingerprint.titleHash || it.linkHash == fingerprint.linkHash }
            }
            .maxWithOrNull(
                compareBy<AssistHighlight> { preference(feed, it) }
                    .thenBy { priority(feed, it, now) }
                    .thenBy { it.at }
                    .thenBy { it.deliveryKey }
            )
            ?.let { prepare(feed, it, now) }
    }

    private fun valid(feed: AssistFeedState, item: AssistHighlight, now: Long): Boolean {
        val p = feed.preferences
        if (!p.voiceHighlights || !p.showHighlights || item.id in feed.dismissed || item.at !in 1..now || item.expires <= now) return false
        if (item.title.isBlank() || item.title.length > 180 || item.detail.length > 500 || item.checkedAt > now) return false
        if (!safeSpeech(item.title) || !safeSpeech(item.detail) || words(AssistBriefing.plain(item.title)).isBlank()) return false
        val url = runCatching { URI(item.url) }.getOrNull() ?: return false
        val host = url.host?.lowercase(Locale.ROOT) ?: return false
        if (url.scheme != "https" ||
            url.rawUserInfo != null ||
            url.port !in setOf(-1, 443) ||
            url.path.isNullOrBlank() ||
            host.substringAfterLast('.').none(Char::isLetter) ||
            '.' !in host ||
            host.endsWith(".local") ||
            host.endsWith(".localhost") ||
            SearchUrlIdentity.parse(item.url) == null ||
            AssistStories.cleanCached(item) == null
        ) {
            return false
        }
        if (p.hideScores && item.kind in setOf("score", "news")) return false
        if (item.kind == "score") {
            if (item.source != "ESPN" || host != "www.espn.com" || !url.path.contains("/_/gameId/")) return false
        } else if (!host.equals(item.source, ignoreCase = true)) {
            return false
        }
        if (item.kind == "opening" || item.kind == "deal") {
            // Local cards have an event or offer expiry, not a publisher dateline.
            if (item.publishedDate.isNotBlank() || item.followId.isNotBlank()) return false
            return p.nearby && if (item.kind == "opening") p.stores else p.deals
        }
        if (item.kind !in setOf("news", "topic", "score") || item.kind == "news" && !p.news) return false
        val follow = feed.follows.singleOrNull { it.id == item.followId } ?: return false
        if (follow.paused || follow.snoozedUntil > now || follow.expired(now) || follow.learned && !follow.learningAllowed(p)) return false
        if (feed.muted.any { it.equals(follow.name, true) } || follow.team != (item.kind != "topic")) return false
        val lifetime = (if (follow.team) 2 else 7) * ASSIST_DAY
        if (now - item.at >= lifetime) return false
        if (item.publishedDate.isNotBlank()) {
            val published = runCatching { LocalDate.parse(item.publishedDate) }.getOrNull() ?: return false
            val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
            if (published > today || published < today.minusDays(lifetime / ASSIST_DAY)) return false
        }
        return true
    }

    fun prepare(feed: AssistFeedState, item: AssistHighlight, now: Long): VoiceHighlightBrief? {
        if (item !in feed.highlights || !valid(feed, item, now)) return null
        val follow = feed.follows.firstOrNull { it.id == item.followId }
        val saved = feed.voiceHistory.any { it.key == item.deliveryKey && it.saved }
        return VoiceHighlightNarration.compose(feed, item, follow, saved)
    }

    /** Serializable read-modify-write behind the feed mutex. An old screen cannot acknowledge the replacement story. */
    fun record(
        feed: AssistFeedState,
        item: AssistHighlight,
        event: VoiceHighlightEvent,
        options: AssistOptions,
        now: Long,
        learn: Boolean
    ): AssistFeedState? {
        if (!options.enabled || item !in feed.highlights || !valid(feed, item, now)) return null
        if (event == VoiceHighlightEvent.SHOWN && next(feed, options, now)?.item != item) return null
        val history = retained(feed, now, learn)
        val prior = history.firstOrNull { it.key == item.deliveryKey } ?: receipt(item, now)
        val updated = when (event) {
            VoiceHighlightEvent.CHECK -> return feed
            VoiceHighlightEvent.SHOWN -> prior.copy(shownAt = now)
            VoiceHighlightEvent.LISTENED -> prior.copy(feedback = maxOf(prior.feedback, 4))
            VoiceHighlightEvent.EXPLORED -> prior.copy(feedback = 8)
            VoiceHighlightEvent.DISMISSED -> prior.copy(feedback = if (prior.feedback > 0) prior.feedback else -8)
            VoiceHighlightEvent.SAVED -> prior.copy(saved = true)
            VoiceHighlightEvent.UNSAVED -> prior.copy(saved = false)
        }
        val entry = updated.copy(updatedAt = now, feedback = if (learn && feed.preferences.learning) updated.feedback else 0)
        return feed.copy(voiceHistory = bounded(history.filterNot { it.key == prior.key } + entry, now))
    }
}

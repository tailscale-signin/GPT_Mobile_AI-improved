package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.RecurringTopicLearning
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

internal const val ASSIST_DAY = 86_400_000L

internal fun FactVaultSnapshot.permitsAssist() =
    enabled && settings.useInAssistant && settings.learningEnabled && settings.learnRecurringTopics && !settings.sameChatOnly

internal fun AssistFollow.expired(now: Long) = !pinned && now - maxOf(lastGame, started) >= 30 * ASSIST_DAY

internal fun AssistFollow.learningAllowed(p: AssistPreferences) = p.learning &&
    if (team) {
        p.autoTeams
    } else {
        p.autoTopics && name in AssistFeedRules.allowedTopics(p.expandedTopics)
    }

internal fun AssistFollow.eligible(p: AssistPreferences, now: Long): Boolean =
    !paused &&
        snoozedUntil <= now &&
        !finished &&
        (!learned || learningAllowed(p)) &&
        !expired(now)

internal fun AssistFeedState.voiceRefreshBlocker(now: Long): String? {
    val p = preferences
    if (!p.publicChecks) return "Enable public checks in Virtual Assist to get new stories."
    if (p.nearby && p.area.isNotBlank() && (p.stores || p.deals)) return null
    if (follows.any { it.eligible(p, now) }) return null
    return if (follows.isEmpty()) {
        "Open Topics you follow in Virtual Assist and add a topic or team."
    } else {
        "No active topics. Resume a paused topic or add a new one in Topics you follow."
    }
}

internal fun AssistFeedState.withPreferences(value: AssistPreferences): AssistFeedState {
    val retainBriefing = value.profile.isNotBlank() &&
        value.profileModel.isNotBlank() &&
        value.profileRevision.isNotBlank() &&
        value.aiBriefingRoute == value.profileRevision &&
        value.aiBriefingProfile == value.profile &&
        value.aiBriefingModel == value.profileModel &&
        value.publicChecks
    val p = value.copy(
        aiBriefingProfile = if (retainBriefing) value.aiBriefingProfile else "",
        aiBriefingModel = if (retainBriefing) value.aiBriefingModel else "",
        aiBriefingRoute = if (retainBriefing) value.aiBriefingRoute else "",
        games = value.games.takeIf { it in setOf(1, 3, 5) } ?: 3,
        name = value.name.take(64),
        region = value.region.take(2).uppercase(Locale.ROOT),
        area = if (value.nearby) value.area.take(100) else "",
        learnQuestionStyles = value.learnQuestionStyles && value.learning,
        suggestRoutines = value.suggestRoutines && value.learning,
        autoTeams = value.autoTeams && value.learning,
        autoTopics = value.autoTopics && value.learning,
        expandedTopics = value.expandedTopics && value.autoTopics && value.learning,
        mutedDates = value.mutedDates.distinct().take(64)
    )
    val changeArea = preferences.area.trim() != p.area.trim()
    val resetLocal = changeArea || preferences.stores != p.stores || preferences.deals != p.deals || preferences.nearby != p.nearby
    return copy(
        configured = true,
        preferences = p,
        follows = if (p.learning) follows else follows.map { it.copy(interest = emptyList()) },
        localRetryAt = if (resetLocal) 0 else localRetryAt,
        localFailures = if (resetLocal) 0 else localFailures,
        lastLocal = if (resetLocal) 0 else lastLocal,
        highlights = highlights.filter {
            when (it.kind) {
                "opening" -> !changeArea && p.nearby && p.stores
                "deal" -> !changeArea && p.nearby && p.deals
                "news" -> p.news
                else -> true
            }
        }.map { if (p.news) it else it.copy(news = "", newsUrl = "") }
    )
}

internal fun AssistFollow.suppressedBy(memory: FactVaultSnapshot): Boolean =
    learned && (sourceChat in memory.suppressedChats || "personal:$sourceChat:$sourceMessage" in memory.suppressedMessages)

/** Include paused and finished automatic follows. They may never be due for another refresh. */
internal fun AssistFeedState.withoutForgottenSources(memory: FactVaultSnapshot, now: Long = System.currentTimeMillis()): AssistFeedState {
    val forgotten = follows.filter { it.suppressedBy(memory) }.map { it.id }.toSet()
    val retained = follows.filterNot { it.id in forgotten }.map { it.withoutForgottenInterest(memory, now) }
    val events = AssistPersonalizationPolicy.retained(this, now, memory)
    if (retained == follows && events == patterns) return this
    return copy(
        patterns = events,
        follows = retained,
        highlights = highlights.filterNot { it.followId in forgotten }
    )
}

internal fun AssistFeedState.visible(now: Long, memory: FactVaultSnapshot): AssistFeedState {
    val current = withoutForgottenSources(memory, now)
    val learning = preferences.learning && memory.permitsAssist()
    val topics = if (learning && preferences.autoTopics && current.follows.any { it.learned && !it.team }) {
        memory.personalInterests(now).map { it.label }.toSet()
    } else {
        emptySet()
    }
    val permitted = current.follows.filter { f ->
        !f.paused && f.snoozedUntil <= now && (!f.learned || (learning && f.learningAllowed(preferences) && (f.team || f.name in topics)))
    }.map { it.id }.toSet()
    val ranked = current.follows.map {
        if (learning && it.id in permitted) it else it.copy(interest = emptyList())
    }.sortedByDescending { it.feedPriority(now, learning, current.preferredInterest) }
    val scores = ranked.associate { it.id to it.feedPriority(now, learning, current.preferredInterest) }
    val allowed = current.highlights.mapNotNull(AssistStories::cleanCached).filter {
        it.expires > now && it.id !in dismissed && (it.followId.isEmpty() || it.followId in permitted)
    }
    val (archive, active) = allowed.partition { it.savedOnly }
    val ordered = active.sortedWith(
        compareBy<AssistHighlight> { it.kind == "deal" }
            .thenByDescending { scores[it.followId] ?: 0 }.thenByDescending { it.at }.thenByDescending { it.checkedAt }
    )
    return current.copy(
        follows = ranked,
        voiceHistory = VoiceHighlights.retained(current, now, learning),
        highlights = AssistStories.distinct(ordered) + archive
    )
}

internal fun AssistFeedState.addTeam(team: AssistTeam, now: Long, chat: Int = 0, message: Int = 0): AssistFeedState {
    val existing = follows.firstOrNull { it.id == team.id }
    if (chat > 0 && (existing != null || !preferences.learning || !preferences.autoTeams || team.name in muted || now <= clearedAt)) return this
    if (existing != null && !existing.finished && !existing.expired(now)) return this
    val next = AssistFollow(team.id, team.name, now, chat, message, limit = preferences.games)
    return copy(follows = follows.filterNot { it.id == team.id } + next, muted = muted - team.name, highlights = highlights.filterNot { it.followId == team.id })
}

/** Prepare a short, source-bound excerpt before delivery. No model or tool sees the evidence. */
internal fun AssistHighlight.prepareForDelivery(profile: String, revision: String = ""): AssistHighlight {
    if (deliveryId.isNotEmpty()) return this
    val cleanTitle = AssistBriefing.plain(title)
    val cleanDetail = AssistBriefing.plain(detail).removePrefix(cleanTitle).trim()
    val revised = cleanDetail.split(Regex("""(?<=[.!?])\s+"""))
        .filter { it.isNotBlank() && !it.equals(cleanTitle, true) && !it.contains("http", true) }
        .distinctBy { it.lowercase(Locale.ROOT) }
        .sortedByDescending { it.last() in ".!?" && !it.endsWith("...") }
        .take(2)
        .joinToString(" ")
    return copy(
        deliveryId = UUID.randomUUID().toString(),
        briefing = revised.take(500),
        replyProfile = profile,
        replyRevision = revision
    )
}

internal fun AssistHighlight.chatBriefing(): String = buildString {
    appendLine(if (aiWritten) "**Virtual Assist · AI summary of a public update**" else "**Virtual Assist · Public update**")
    appendLine()
    appendLine("> " + AssistBriefing.plain(title))
    val excerpt = if (deliveryId.isBlank()) AssistBriefing.plain(detail) else AssistBriefing.plain(briefing)
    if (excerpt.isNotBlank()) appendLine(if (aiWritten) excerpt else "> $excerpt")
    if (url.isNotBlank()) appendLine("[${AssistBriefing.plain(source)}]($url)")
    if (news.isNotBlank()) appendLine("> " + AssistBriefing.plain(news))
    if (newsUrl.isNotBlank()) appendLine("[Team news]($newsUrl)")
    appendLine()
    append("What would you like to explore next?")
}

internal object AssistFeedRules {
    // Only these public labels, shown at opt-in, may become automatic web queries.
    // Personal names, raw prompts and inferred free-form topics are never dispatched.
    private val originalTopics = listOf(
        "large language models", "on-device inference", "machine learning", "vector databases",
        "software architecture", "astrophotography", "unreal engine", "blender", "artificial intelligence"
    )

    val publicTopics = originalTopics + listOf(
        "game development",
        "3d modelling",
        "android development",
        "space exploration",
        "electric vehicles"
    )

    // Previous opt-ins were for a named list. Additional queries require the updated disclosure.
    fun allowedTopics(expanded: Boolean) = if (expanded) publicTopics else originalTopics

    fun recurringInterest(text: String, chat: Int, message: Int, snapshot: FactVaultSnapshot, now: Long, expanded: Boolean = true): String? {
        if (!snapshot.permitsAssist() || chat <= 0 || message <= 0 || text.length !in 3..300 || "://" in text) return null
        if (chat in snapshot.suppressedChats || "personal:$chat:$message" in snapshot.suppressedMessages) return null
        val statement = AssistPersonalizationPolicy.sourceStatement(text) ?: return null
        if (Regex("""(?i)\b(?:never|not|avoid|private|stop|mute|forget|don't|don’t|ignore|unfollow|remind me)\b""").containsMatchIn(statement)) return null
        val terms = RecurringTopicLearning.topics(statement)
        val candidates = allowedTopics(expanded).filter { it in terms }
        if (candidates.isEmpty()) return null
        val eligible = snapshot.personalInterests(now, source = "$chat:$message")
        return candidates.firstOrNull { label -> eligible.any { it.label == label } }
    }

    fun candidate(query: String): AssistTeam? {
        if (query.length !in 3..300 || query.any { it == '\n' || it == '\r' } || "://" in query) return null
        if (AssistPersonalizationPolicy.sourceStatement(query) == null) return null
        return AssistSports.detect(query)
    }

    /** Corrections edit the latest card. Only new final IDs consume the finite follow. */
    fun games(
        follow: AssistFollow,
        events: List<AssistFinal>,
        prior: AssistHighlight?,
        now: Long
    ): Pair<AssistFollow, AssistHighlight?> {
        var f = follow
        var card = prior?.takeIf { it.expires > now }
        for (event in events.sortedBy { it.at }) {
            if (f.finished || f.paused || event.at !in f.started..now || event.id.isBlank()) continue
            val id = "game-${f.id}-${event.id}"
            val correction = event.id in f.finals
            if (correction && (card?.id != id || card.title == event.title && card.detail == event.detail)) continue
            if (!correction) f = f.copy(finals = (f.finals + event.id).takeLast(32), lastGame = maxOf(event.at, f.lastGame))
            if (event.at < f.lastGame || now - event.at >= ASSIST_DAY * 2) continue
            card = AssistHighlight(
                id, "score", event.title, event.detail, "ESPN", event.url, event.at, event.at + ASSIST_DAY * 2,
                why(f), f.id
            )
        }
        return f to card
    }

    fun why(f: AssistFollow) = when {
        f.pinned -> "You chose to keep following ${f.name}."
        f.learned && !f.team -> "You often ask about ${f.name} and allowed weekly public updates for 30 days."
        f.learned -> "You asked about ${f.name} and allowed automatic updates for ${f.limit} games."
        else -> "You chose to follow ${f.name}."
    }

    fun story(f: AssistFollow, sources: List<AssistSource>, now: Long): AssistHighlight? =
        AssistStories.select(f, sources, now)
}

/** Accept explicit, dated announcements only. Never turn an undated map result into an opening. */
internal object AssistNearby {
    private val dateToken = Regex("""(?i)\b(?:\d{4}-\d{2}-\d{2}|(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\s+\d{1,2},?\s+\d{4})\b""")
    private val opening = Regex("""(?i)\b(?:grand opening|opens?|opening(?: day)?|opened)\s+(?:its doors\s+)?(?:on\s+)?$""")
    private val expiry = Regex("""(?i)\b(?:valid (?:through|until)|ends?|expires?|through|until)\s+(?:on\s+)?$""")
    private val saving = Regex("""(?i)\b(?:\d{1,2}%\s*off|save \$?\d+|buy one get one)\b""")
    private val incompatible = Regex("""(?i)\b(?:cancelled|canceled|postponed|sold out|expired|rumou?red|permanently closed)\b""")
    private val formats = listOf("MMMM d uuuu", "MMM d uuuu").map {
        DateTimeFormatter.ofPattern(it, Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)
    }

    private fun date(value: String): LocalDate? {
        val normalized = value.replace(",", "").lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
        return (listOf(DateTimeFormatter.ISO_LOCAL_DATE) + formats).firstNotNullOfOrNull {
            runCatching { LocalDate.parse(normalized, it) }.getOrNull()
        }
    }

    fun card(source: AssistSource, area: String, deal: Boolean, now: Long, zone: ZoneId = ZoneId.systemDefault()): AssistHighlight? {
        val text = "${source.title} ${source.summary}"
        val place = area.substringBefore(',').trim()
        if (place.length < 2 || !text.contains(place, ignoreCase = true) || source.summary.isBlank() || incompatible.containsMatchIn(text)) return null
        val host = URI(source.url).host ?: return null
        if (deal) {
            val domain = host.lowercase(Locale.ROOT).split('.').dropLast(1).lastOrNull { it.length > 2 } ?: return null
            if (domain in setOf("reddit", "facebook", "groupon", "redflagdeals", "instagram")) return null
            val merchant = source.title.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
            if (!saving.containsMatchIn(text) || domain.replace("-", "") !in merchant) return null
        }
        val token = dateToken.findAll(text).firstOrNull {
            (if (deal) expiry else opening).containsMatchIn(text.substring(0, it.range.first))
        } ?: return null
        val day = date(token.value) ?: return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (day.isBefore(today.minusDays(if (deal) 0L else 7L)) || day.isAfter(today.plusDays(30))) return null
        val end = day.plusDays(if (deal) 1L else 8L).atStartOfDay(zone).toInstant().toEpochMilli()
        // Do not assume end-of-day if the offer names a time or time zone.
        if (deal && Regex("""(?i)^[ ,.]*((at|by)\b|\d{1,2}(?::|\.)|\d{1,2}\s*[ap]m)""").containsMatchIn(text.substring(token.range.last + 1))) return null
        val kind = if (deal) "deal" else "opening"
        return AssistHighlight(
            "$kind-" + researchHash(area + source.identity + day).take(24), kind, source.title, source.summary, host, source.url, now, end,
            "You enabled ${if (deal) "local offers" else "new openings"} in $area."
        )
    }
}

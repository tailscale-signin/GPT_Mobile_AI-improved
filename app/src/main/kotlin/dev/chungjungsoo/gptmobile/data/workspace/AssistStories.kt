package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** Rank a bounded set of public results locally. Never complete a partial claim with generated text. */
internal object AssistStories {
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val sentences = Regex("""(?<=[.!?])\s+""")
    private val siteCopy = Regex(
        """(?i)\b(official .{0,65}(?:website|web site|homepage)|news,? (?:rumou?rs?|scores?|stats|schedule|rosters?)\b|""" +
            """scores,? stats|visit .{1,36} for .{1,60} scores|follow .{1,55} (?:with|for) the latest|up.to.date (?:news|coverage)|live (?:game )?updates,|stats,? standings|all rights reserved)"""
    )
    private val promotion = Regex(
        """(?i)\b(sponsored|advertorial|partner content|buy now|shop now|add to cart|promo code|free shipping|""" +
            """betting odds|sportsbook|best bets|you won't believe|everything you need to know|ultimate guide|""" +
            """(?:\d+|five|ten) (?:ways|benefits|reasons) to|benefits,? the latest research)\b"""
    )
    private val indexPath = Regex("""(?i)/(?:team/_/name/[^/]+/[^/]+|news|roster|schedule|standings|scores|stats|tickets|videos?|highlights|shop|store|search|tag/[^/]+|category/[^/]+)/?$""")
    private val action = Regex(
        """(?i)\b(announc(?:e[sd]?|ing)|introduc(?:e[sd]?|ing)|release[sd]?|launch(?:es|ed)?|unveil(?:s|ed)?|""" +
            """approv(?:es?|ed)|report(?:s|ed)?|finds?|found|publishe[sd]|show(?:s|ed)|recall(?:s|ed)?|""" +
            """sign(?:s|ed)?|trad(?:es?|ed)|acquire[sd]?|return(?:s|ed)?|resume[sd]?|ruled out|injur(?:y|ed)|""" +
            """beat[s]?|defeat(?:s|ed)?|wins?|won|lost|rall(?:y|ies|ied)|recap|overtime|scores?|opens?|joins?|\d{1,3}[-–]\d{1,3})\b"""
    )
    private val research = Regex("""(?i)\b(trials?|study|studies|researchers|review|meta-analysis|patients|clinical|cohort|randomi[sz]ed)\b""")
    private val medical = Regex("""(?i)\b(inhalation|therapy|treatments?|cancer|disease|supplements?|medicines?|health|vaccines?|clinical)\b""")
    private val trustedNews = setOf("reuters.com", "apnews.com", "bbc.com", "bbc.co.uk", "cbc.ca", "thecanadianpressnews.ca")
    private val sportsNews = setOf("espn.com", "sportsnet.ca", "tsn.ca", "theathletic.com", "si.com")
    private val leagues = mapOf("NBA" to "nba.com", "NHL" to "nhl.com", "NFL" to "nfl.com", "MLB" to "mlb.com", "MLS" to "mlssoccer.com")
    private val journals = setOf("nih.gov", "nejm.org", "thelancet.com", "bmj.com", "nature.com", "jamanetwork.com", "cochrane.org", "who.int", "science.org")
    private val projectSources = mapOf(
        "blender" to "blender.org",
        "unreal engine" to "unrealengine.com",
        "android development" to "developer.android.com"
    )
    private val publisherNames = mapOf("si.com" to "sports illustrated", "apnews.com" to "associated press", "nytimes.com" to "the new york times")
    private val topicAliases = mapOf(
        "large language models" to listOf("large language model", "llm", "llms"),
        "artificial intelligence" to listOf("ai"),
        "electric vehicles" to listOf("electric vehicle", "ev", "evs"),
        "3d modelling" to listOf("3d modeling"),
        "game development" to listOf("game dev")
    )
    private val urlDay = Regex("""/(20\d\d)[/-](\d\d)[/-](\d\d)(?=[/-]|$)""")
    private val dateline = Regex("""(?i)^((?:20\d\d-\d\d-\d\d|[a-z]{3,9} \d{1,2}, 20\d\d))\s*(?:[·•—–|:]| - )\s*""")
    private val formats = listOf(DateTimeFormatter.ISO_LOCAL_DATE) + listOf("MMM d, uuuu", "MMMM d, uuuu").map {
        DateTimeFormatter.ofPattern(it, Locale.US).withResolverStyle(ResolverStyle.STRICT)
    }

    fun query(f: AssistFollow, team: AssistTeam?, now: Long): String {
        // Recurring-topic consent covers the public label and this exact suffix.
        if (team == null) {
            if (!f.learned && medical.containsMatchIn(f.name)) return "${f.name} latest clinical research results"
            return "${f.name} latest news"
        }
        val since = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().minusDays(2)
        return "\"${team.name}\" ${team.league} latest updates after:$since"
    }

    private fun words(text: String) = text.lowercase(Locale.ROOT).replace(separators, " ").trim()
    private fun String.belongsTo(domain: String) = this == domain || endsWith(".$domain")
    private fun String.isOneOf(domains: Set<String>) = domains.any { belongsTo(it) }

    private fun mentions(f: AssistFollow, team: AssistTeam?, text: String): Boolean {
        if (team != null) return AssistSports.mentions(team, text)
        val topic = words(f.name)
        if (topic.isBlank()) return false
        val haystack = " ${words(text)} "
        if (" $topic " in haystack || topicAliases[topic].orEmpty().any { " $it " in haystack }) return true
        val terms = topic.split(' ').filter { it.length >= 3 && it !in setOf("the", "and", "for", "with", "news") }
        return terms.size >= 2 && terms.all { " $it " in haystack }
    }

    private fun headline(title: String, host: String): String {
        val cut = title.lastIndexOfAny(listOf(" - ", " – ", " — ", " | "))
        if (cut < 0) return title
        val suffix = words(title.substring(cut + 3))
        val publication = host.removePrefix("www.")
        return if (suffix == words(publication) ||
            suffix == words(publication.substringBefore('.')) ||
            publisherNames.any { (domain, name) -> host.belongsTo(domain) && suffix == name }
        ) {
            title.take(cut).trim()
        } else {
            title
        }
    }

    private fun unsuitable(title: String, summary: String, uri: URI): Boolean {
        val path = uri.path.orEmpty()
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null || path.trim('/').isEmpty() || indexPath.containsMatchIn(path)) return true
        val text = "$title $summary"
        return siteCopy.containsMatchIn(text) || promotion.containsMatchIn(text)
    }

    private data class Stamp(val day: LocalDate, val at: Long)

    private fun stamp(raw: String, zone: ZoneId): Stamp? {
        // Extended ISO years can overflow epoch milliseconds.
        if (raw.firstOrNull() == '+' || raw.firstOrNull() == '-') return null
        val instant = runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
            ?: runCatching {
                OffsetDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME.withResolverStyle(ResolverStyle.STRICT)).toInstant()
            }.getOrNull()
        if (instant != null) return Stamp(instant.atZone(zone).toLocalDate(), instant.toEpochMilli())
        val day = formats.firstNotNullOfOrNull { runCatching { LocalDate.parse(raw, it) }.getOrNull() } ?: return null
        return Stamp(day, day.atStartOfDay(zone).toInstant().toEpochMilli())
    }

    private fun String.scientific() = isOneOf(journals) || endsWith(".edu") || endsWith(".gov") || endsWith(".ac.uk")

    /** Use the same publisher and official-domain checks on selection and later voice delivery. */
    fun authority(f: AssistFollow, host: String, team: AssistTeam? = AssistSports.find(f.id)): Int = when {
        leagues[team?.league]?.let { host.belongsTo(it) } == true -> 16
        !f.team && projectSources[words(f.name)]?.let { host.belongsTo(it) } == true -> 16
        host.scientific() -> 16
        host.isOneOf(trustedNews) || f.team && host.isOneOf(sportsNews) -> 12
        else -> 0
    }

    private data class Candidate(val item: AssistHighlight, val points: Int)

    private fun evaluate(f: AssistFollow, team: AssistTeam?, source: AssistSource, now: Long, zone: ZoneId): Candidate? {
        val uri = runCatching { URI(source.url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (source.summary.isBlank() || unsuitable(source.title, source.summary, uri)) return null
        val title = headline(source.title, host)
        val inTitle = mentions(f, team, title)
        if (!inTitle && !mentions(f, team, source.summary)) return null

        // The default search route can ignore recencyDays. Only a dateline, never an event mentioned in prose, dates a story.
        val prefix = dateline.find(source.summary)
        val raw = source.publishedDate.ifBlank { prefix?.groupValues?.get(1).orEmpty() }
        val published = if (raw.isBlank()) null else stamp(raw, zone) ?: return null
        val pathDate = urlDay.find(uri.path)?.groupValues?.drop(1)?.joinToString("-")
        val dated = published ?: pathDate?.let { stamp(it, zone) ?: return null }
        val lifetime = (if (f.team) 2 else 7) * ASSIST_DAY
        if (dated != null && (dated.at > now || now - dated.at >= lifetime)) return null

        val report = source.summary.drop(prefix?.value?.length ?: 0).split(sentences)
            .map { it.trim() }
            .filter { it.length >= 12 && !it.contains("http", true) && words(it) != words(title) }
            .distinctBy(::words)
            .maxByOrNull { sentence ->
                val complete = sentence.last() in ".!?" && !sentence.endsWith("...")
                (if (complete) 6 else 0) + (if (mentions(f, team, sentence)) 3 else 0) + (if (action.containsMatchIn(sentence)) 2 else 0)
            } ?: return null
        val text = "$title $report"
        val concrete = action.containsMatchIn(text)
        val official = leagues[team?.league]?.let { host.belongsTo(it) } == true
        val healthTopic = !f.team && medical.containsMatchIn(f.name)
        if (healthTopic && (!research.containsMatchIn(text) || !host.scientific() && !host.isOneOf(trustedNews) || published == null)) return null
        if (!inTitle && !mentions(f, team, report)) return null
        if (dated == null && (!concrete || !inTitle && !official)) return null

        // A generic result label can only yield a specific, verbatim update from a primary source.
        val generic = words(title).endsWith(" news") || words(title) == words(f.name)
        val lead = if (generic) {
            if (!official || report.length > 140 || report.endsWith("…") || report.endsWith("...") || !action.containsMatchIn(report)) return null
            report
        } else {
            title
        }
        if (lead.length < 12 || lead.endsWith("...") || lead.endsWith("…")) return null
        val authority = authority(f, host, team)
        val freshness = if (dated == null) 0 else 30 - ((now - dated.at) * 20 / lifetime).toInt()
        val score = authority + freshness + (if (inTitle) 12 else 0) + (if (concrete) 9 else 0) +
            (if (report.last() in ".!?" && !report.endsWith("...")) 4 else 0) - (if (generic) 18 else 0)
        val identity = if (generic) source.copy(title = lead).identity else source.identity
        val id = "story-" + researchHash(f.id + identity).take(24)
        val item = AssistHighlight(
            id, if (f.team) "news" else "topic", lead, if (generic) "" else report,
            host, source.url, published?.at ?: now, (dated?.at ?: now) + lifetime, AssistFeedRules.why(f), f.id,
            publishedDate = published?.day?.toString().orEmpty(), checkedAt = now
        )
        return Candidate(item, score)
    }

    fun select(f: AssistFollow, sources: List<AssistSource>, now: Long, prior: AssistHighlight? = null): AssistHighlight? {
        val team = if (f.team) AssistSports.find(f.id) ?: return null else null
        val zone = ZoneId.systemDefault()
        val candidates = sources.take(10).mapNotNull { evaluate(f, team, it, now, zone) }
        // Accept a revision only when the publisher explicitly marks a dated correction.
        if (prior != null && !f.team && prior.followId == f.id && prior.publishedDate.isNotBlank()) {
            val corrected = candidates.map { it.item }.filter {
                it.url == prior.url &&
                    it.publishedDate >= prior.publishedDate &&
                    it.at >= prior.at &&
                    it.detail != prior.detail &&
                    Regex("""(?i)\b(corrected|correction|revised)\b""").containsMatchIn(it.detail)
            }.maxByOrNull { it.at }
            if (corrected != null) {
                val key = fingerprint(corrected.detail)
                if (key !in f.recentHeadlines) return corrected.copy(id = "story-" + researchHash(f.id + corrected.url + key).take(24))
            }
        }
        val previous = candidates.filter { it.item.id == f.lastNews || fingerprint(it.item.title) in f.recentHeadlines }
        // Search pages rotate. Retain the publication floor even when the previous article drops out.
        val saved = prior?.takeIf {
            it.followId == f.id && it.kind in setOf("topic", "news") && it.publishedDate.isNotBlank() && it.expires > now
        }
        val latest = listOfNotNull(
            previous.filter { it.item.publishedDate.isNotBlank() }.maxOfOrNull { it.item.at },
            saved?.at
        ).maxOrNull()
        val repeated = previous.mapTo(hashSetOf()) { fingerprint(it.item.title) }
        // Skip the duplicate before ranking. Never fill the slot with a known older story.
        return candidates.asSequence()
            .filter { fingerprint(it.item.title) !in repeated && it.item.id != f.lastNews }
            .filter { candidate ->
                when {
                    latest != null -> candidate.item.publishedDate.isNotBlank() && candidate.item.at >= latest
                    previous.isNotEmpty() -> candidate.item.publishedDate.isNotBlank()
                    else -> true
                }
            }
            .maxWithOrNull(compareBy<Candidate> { it.points }.thenBy { it.item.at }.thenBy { it.item.id })?.item
    }

    private fun fingerprint(title: String) = researchHash(words(title)).take(20)

    fun remember(f: AssistFollow, item: AssistHighlight): AssistFollow =
        f.copy(lastNews = item.id, recentHeadlines = (f.recentHeadlines + listOf(fingerprint(item.title), fingerprint(item.detail))).takeLast(12))

    /** Old snapshots can contain index pages, including links attached to a valid final score. */
    fun cleanCached(card: AssistHighlight): AssistHighlight? {
        fun reject(title: String, detail: String, url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return true
            return unsuitable(title, detail, uri)
        }
        return when {
            (card.kind == "news" || card.kind == "topic") && reject(card.title, card.detail, card.url) -> null
            card.kind == "score" && card.news.isNotBlank() && reject(card.news, "", card.newsUrl) -> card.copy(news = "", newsUrl = "")
            else -> card
        }
    }

    fun distinct(cards: List<AssistHighlight>): List<AssistHighlight> {
        val titles = mutableSetOf<String>()
        val urls = mutableSetOf<String>()
        return cards.filter { card ->
            if (card.kind != "news" && card.kind != "topic") return@filter true
            val key = words(card.title)
            val url = card.url.substringBefore('?').substringBefore('#')
            if (key in titles || url in urls) return@filter false
            titles.add(key)
            urls.add(url)
        }
    }
}

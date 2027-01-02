package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.canonicalSearchUrl
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Check the displayed claims against the excerpts actually prepared for this turn.
 * These are conservative mismatch signals, never proof of factual accuracy. A title,
 * an old chat URL or a different article from the same publisher cannot supply support.
 */
internal object ClaimCitationCheck {
    private const val MARK = '\u0001'
    private const val MAX_CLAIMS = 128
    const val MAX_ANSWER = 65_536
    private val link = Regex("""(?i)\[[^\]\r\n]{0,400}]\((https?://[^\s]+?)\)(?=[|.,;:!?\s)\]]|$)|\[(S[1-9]\d{0,3})]|https?://[^\s<>|]+""")
    private val trailing = Regex("""([.!?;])\s*(\(?$MARK\)?(?:[ \t]*\(?$MARK\)?){0,15})""")

    // "9:51 a.m. at" and "Gov. Example" do not end a sentence.
    private val sentence = Regex("""(?<=[.!?])(?<!\b(?:[ap]\.m|gov|dr|mr|mrs|ms|st|jr|sr|vs|no|sen|rep|gen|lt|sgt|prof|e\.g|i\.e|u\.s)\.)\s+""", RegexOption.IGNORE_CASE)
    private val clause = Regex("""(?i);\s+|,?\s+(?:and|but|while|yet)\s+""")
    private val word = Regex("""\p{L}{3,}|\p{N}+(?:[.,]\p{N}+){0,8}""")
    private val negative = Regex("""(?i)\b(?:not|no|never|without|neither|denied|denies)\b|n['’]t\b""")
    private val common = setOf("and", "the", "was", "were", "had", "have", "has", "that", "this", "from", "with", "for", "his", "her", "its", "their", "are", "said", "according", "reported", "later", "yes", "but", "not")
    private val fact = Regex("""(?i)\b(?:is|was|were|are|died|dies|reported|confirms|confirmed|found|announces|announced|released|measured|reached|showed|increased|decreased)\b""")

    data class Gap(val reason: String, val claim: String)

    private data class Passage(val terms: Set<String>, val negative: Boolean, val dates: Set<EventDate>)

    private data class EventDate(val month: String, val day: Int, val year: String)

    // Match common reporting variants without weakening polarity, number or source checks.
    private val variants = mapOf(
        "announces" to "announced",
        "confirms" to "confirmed",
        "dies" to "died",
        "closes" to "closed",
        "concludes" to "concluded"
    )

    private fun terms(value: String) = word.findAll(value.lowercase()).map { variants[it.value] ?: it.value }.filterNot { it in common }.toSet()

    private class Claim(val text: String, val terms: Set<String>, val numbers: Set<String>, val negated: Boolean, val reason: String?) {
        val eventDates = dates(text)
    }

    private class Checked(val claims: List<Claim>, val incomplete: Boolean, val links: Set<String>)

    private val published = Regex("""Reported publication date: ((?:19|20)\d{2})""")
    private val eventDate = Regex("""(?i)\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\.?\s+([0-3]?\d)\b(?:,?\s+((?:19|20)\d{2})\b)?""")
    private fun dates(text: String) = eventDate.findAll(text).map { match ->
        val (month, day, year) = match.destructured
        EventDate(month.take(3).lowercase(), day.toInt(), year)
    }.toSet()
    private val limitation = Regex("""(?i)\b(?:unclear|unconfirmed|unverified|not clear|cannot (?:verify|determine|establish|confirm)|could not (?:verify|determine|establish|confirm)|insufficient evidence)\b""")

    /** The excerpts of one turn, split once. */
    private class Library(sources: List<SearchEvidenceSource>) {
        val records = sources.take(100)
        val byUrl = records.associateBy { canonicalSearchUrl(it.url) }.toMutableMap().apply {
            // A page reference must stand on that page alone. Do not borrow support from another page.
            for (record in records) {
                for ((url, text) in record.pageCitations()) {
                    put(canonicalSearchUrl(url), SearchEvidenceSource.capture(record.citationId, url, text, text, record.kind, false, record.renderedRecord))
                }
            }
        }
        val byId = records.associateBy { it.citationId }
        private val cache = mutableMapOf<String, List<Passage>>()

        private fun passages(source: SearchEvidenceSource): List<Passage> = cache.getOrPut(source.sourceId) {
            if (!source.spanIdentityComplete || source.kind == "DISCOVERY_ONLY") {
                emptyList()
            } else {
                sentence.splitToSequence(source.excerpt.take(20_000)).take(128).map { Passage(terms(it), negative.containsMatchIn(it), dates(it)) }.toList()
            }
        }

        fun supports(source: SearchEvidenceSource, claim: Claim): Boolean {
            val claimedDates = claim.eventDates
            val publicationYear = published.find(source.renderedRecord)?.groupValues?.get(1)
            return passages(source).any { passage ->
                // Only fill an omitted year for the same month and day. An explicit event year wins.
                passage.negative == claim.negated &&
                    claimedDates.all { date ->
                        passage.dates.any { event ->
                            date.month == event.month &&
                                date.day == event.day &&
                                (
                                    date.year.isEmpty() ||
                                        date.year == event.year ||
                                        (event.year.isEmpty() && date.year == publicationYear)
                                    )
                        }
                    } &&
                    claim.numbers.all { number ->
                        number in passage.terms || number == publicationYear && claimedDates.any { it.year == number }
                    } &&
                    claim.terms.count { it in passage.terms } >= maxOf(2, (claim.terms.size + 1) / 2)
            }
        }

        fun supports(claim: Claim): Boolean = records.any { supports(it, claim) }
    }

    /**
     * Whether a correction may replace the draft. An older mismatch may remain, because rejecting the
     * whole correction would also keep the defects it fixes. A correction may not lose a citation that a
     * claim had, cite a source nobody supplied, or add a statement or figure that no source contains.
     */
    fun acceptableCorrection(before: String, after: String, sources: List<SearchEvidenceSource>): Boolean {
        if (sources.isEmpty()) return true
        val library = Library(sources)
        val old = check(before, library)
        val new = check(after, library)
        if (new.incomplete && !old.incomplete) return false
        if (new.claims.count { it.reason == UNKNOWN } > old.claims.count { it.reason == UNKNOWN }) return false
        if (new.links.isEmpty() && old.links.isNotEmpty()) return false
        return new.claims.none { claim -> claim.reason != null && worse(claim, old.claims, library) }
    }

    /** Protect a supported finding when a repair drops an entire sentence and its link. */
    fun losesSupportedFinding(before: String, after: String, sources: List<SearchEvidenceSource>): Boolean {
        if (sources.isEmpty()) return false
        val library = Library(sources)
        val old = check(before, library)
        val next = check(after, library)
        if (old.incomplete || next.incomplete) return false
        val retained = next.claims.filter { it.reason == null }.flatMap { EditorialEvidence.topics(it.text) }.toSet()
        return old.claims.any { claim ->
            claim.reason == null &&
                !limitation.containsMatchIn(claim.text) &&
                EditorialEvidence.topics(claim.text).any { it in setOf("cause", "outcome", "revision") && it !in retained }
        }
    }

    private fun worse(claim: Claim, old: List<Claim>, library: Library): Boolean {
        val earlier = old.filter { overlap(it, claim) >= 0.7 }
        if (claim.reason == MISMATCH && earlier.any { it.reason == null }) return true
        // An older unresolved claim may survive a useful partial correction, but
        // similarity alone cannot introduce a new actor, date, figure or polarity.
        val retainedGap = earlier.any {
            it.reason == claim.reason &&
                it.negated == claim.negated &&
                it.terms.containsAll(claim.terms) &&
                it.numbers.containsAll(claim.numbers) &&
                it.eventDates.containsAll(claim.eventDates)
        }
        if (retainedGap) return false
        // A statement that previously had an adjacent citation cannot lose it.
        if (claim.reason == MISSING && earlier.isNotEmpty() && earlier.all { it.reason != MISSING }) return true
        // Even if another page supports a claim, a newly wrong or unknown citation
        // is a regression. A missing reference may retain locally supported text.
        if (claim.reason != MISSING) return true
        if (library.supports(claim)) return false
        // Allow an explicit uncertainty statement, not a new uncited assertion.
        return claim.numbers.isNotEmpty() || !limitation.containsMatchIn(claim.text)
    }

    private fun overlap(first: Claim, second: Claim): Double =
        first.terms.intersect(second.terms).size.toDouble() / minOf(first.terms.size, second.terms.size).coerceAtLeast(1)

    fun inspect(answer: String, sources: List<SearchEvidenceSource>, maximum: Int = 4): List<Gap> {
        if (sources.isEmpty() || answer.isBlank()) return emptyList()
        val checked = check(answer, Library(sources))
        val gaps = checked.claims.filter { it.reason != null }.map { Gap(it.reason.orEmpty(), it.text.take(160).dropLastWhile { end -> end.isHighSurrogate() }) }
        return if (checked.incomplete) gaps.take(maximum - 1) + Gap("CITATION_CHECK_INCOMPLETE", "") else gaps.take(maximum)
    }

    private fun check(answer: String, library: Library): Checked {
        val claims = mutableListOf<Claim>()
        val links = hashSetOf<String>()
        if (answer.length > MAX_ANSWER) return Checked(claims, true, links)
        var fenced = false
        for (line in answer.lineSequence()) {
            val text = line.trim()
            if (text.startsWith("```") || text.startsWith("~~~")) fenced = !fenced
            if (fenced || text.startsWith('#') || text.startsWith("![")) continue
            val refs = mutableListOf<SearchEvidenceSource?>()
            val masked = link.replace(text.replace(MARK, ' ')) { match ->
                val id = match.groupValues[2]
                val url = match.groupValues[1].ifEmpty { match.value.trimEnd('.', ',', ')', ']', ';', '!') }
                refs += if (id.isNotEmpty()) library.byId[id.uppercase()] else library.byUrl[canonicalSearchUrl(url)]
                MARK.toString()
            }
            refs.mapNotNullTo(links) { it?.sourceId }
            // Check cited rows as a unit so a source in the last column must
            // support the dates and numbers in the preceding columns.
            if (text.startsWith('|') && refs.isEmpty() && text.none { it.isDigit() } && !fact.containsMatchIn(text)) continue
            if (refs.size > 128) return Checked(claims, true, links)
            var next = 0
            // Move a trailing citation inside the sentence it follows before splitting.
            val marked = trailing.replace(masked) { " " + it.groupValues[2] + it.groupValues[1] }
            val units = sentence.splitToSequence(marked).map { unit ->
                val cited = refs.subList(next, next + unit.count { it == MARK })
                next += cited.size
                unit to cited
            }.toList()
            // Advance once per sentence, even when a long paragraph has no citations.
            var nextCited = 0
            for ((position, entry) in units.withIndex()) {
                val (unit, cited) = entry
                // One link at the end of a paragraph can cover the sentences before it, if its source supports them.
                if (cited.isEmpty() && nextCited <= position) {
                    nextCited = position + 1
                    while (nextCited < units.size && units[nextCited].second.isEmpty()) nextCited++
                }
                val following = if (cited.isEmpty()) units.getOrNull(nextCited)?.second.orEmpty() else emptyList()
                var index = 0
                for (part in clause.splitToSequence(unit)) {
                    val own = cited.subList(index, index + part.count { it == MARK })
                    index += own.size
                    val claim = part.replace(MARK, ' ').trim(' ', '(', ')', '.', ',', ';', '*')
                    if (claim.length > 2_400) return Checked(claims, true, links)
                    val tokens = terms(claim)
                    val numbers = tokens.filter { it.first().isDigit() }.toSet()
                    if (tokens.size < 2 || numbers.isEmpty() && !fact.containsMatchIn(claim) && tokens.size < 4) continue
                    if (claims.size == MAX_CLAIMS) return Checked(claims, true, links)
                    val candidate = Claim(claim, tokens, numbers, negative.containsMatchIn(claim), null)
                    val local = own.ifEmpty { cited }
                    val reason = when {
                        local.isEmpty() -> MISSING.takeIf { following.none { source -> source != null && library.supports(source, candidate) } }
                        local.any { it == null } -> UNKNOWN
                        else -> MISMATCH.takeIf { local.filterNotNull().none { source -> library.supports(source, candidate) } }
                    }
                    claims += if (reason == null) candidate else Claim(claim, tokens, numbers, candidate.negated, reason)
                }
            }
        }
        return Checked(claims, false, links)
    }

    private const val MISSING = "CLAIM_CITATION_MISSING"
    private const val UNKNOWN = "CLAIM_SOURCE_UNKNOWN"
    private const val MISMATCH = "CLAIM_PASSAGE_MISMATCH"

    const val NOTICE = "I couldn't match every claim to a passage in its cited source. Check the source links before relying on those details."
}

/** Run the same local check on direct answers without adding a reviewer, delaying text or changing its origin. */
internal class DirectCitationSession(
    private val delegate: AgentProviderSession,
    private val sources: () -> List<SearchEvidenceSource>
) : AgentProviderSession by delegate {
    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        val text = StringBuilder()
        var check = true
        delegate.streamRound(tools, exchanges).collect { event ->
            when (event) {
                is ProviderEvent.ToolCall, is ProviderEvent.ToolResult, is ProviderEvent.Failed -> check = false
                is ProviderEvent.TextDelta -> {
                    if (event.lineage.origin !in setOf(OutputOrigin.MODEL_TEXT, OutputOrigin.UNKNOWN)) check = false
                    if (check && text.length <= ClaimCitationCheck.MAX_ANSWER) text.append(event.text.take(ClaimCitationCheck.MAX_ANSWER + 1 - text.length))
                }
                ProviderEvent.Completed -> if (check && ClaimCitationCheck.inspect(text.toString(), sources()).isNotEmpty()) {
                    emit(ProviderEvent.Notice(ClaimCitationCheck.NOTICE, true))
                }
                else -> Unit
            }
            emit(event)
        }
    }
}

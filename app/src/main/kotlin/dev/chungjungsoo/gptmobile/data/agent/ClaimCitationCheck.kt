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
    private val link = Regex("""(?i)\[[^\]\r\n]{0,400}]\((https?://[^\s]+?)\)(?=[.,;:!?\s)\]]|$)|\[(S[1-9]\d{0,3})]|https?://[^\s<>]+""")
    private val trailing = Regex("""([.!?;])\s*(\(?$MARK\)?(?:[ \t]*\(?$MARK\)?){0,15})""")
    private val sentence = Regex("""(?<=[.!?;])\s+""")
    private val clause = Regex("""(?i),?\s+(?:and|but|while|yet)\s+""")
    private val word = Regex("""\p{L}{3,}|\p{N}+(?:[.,]\p{N}+){0,8}""")
    private val negative = Regex("""(?i)\b(?:not|no|never|without|neither|denied|denies)\b|n['’]t\b""")
    private val common = setOf("and", "the", "was", "were", "had", "have", "has", "that", "this", "from", "with", "for", "his", "her", "its", "their", "are", "said", "according", "reported", "later", "yes", "but", "not")
    private val fact = Regex("""(?i)\b(?:is|was|were|are|died|reported|confirmed|found|announced|released|measured|reached|showed|increased|decreased)\b""")

    data class Gap(val reason: String, val claim: String)

    private data class Passage(val terms: Set<String>, val negative: Boolean)

    // Match common reporting variants without weakening polarity, number or source checks.
    private val variants = mapOf(
        "announces" to "announced",
        "confirms" to "confirmed",
        "dies" to "died",
        "closes" to "closed",
        "concludes" to "concluded"
    )

    private fun terms(value: String) = word.findAll(value.lowercase()).map { variants[it.value] ?: it.value }.filterNot { it in common }.toSet()

    fun inspect(answer: String, sources: List<SearchEvidenceSource>): List<Gap> {
        if (sources.isEmpty() || answer.isBlank()) return emptyList()
        if (answer.length > MAX_ANSWER) return listOf(Gap("CITATION_CHECK_INCOMPLETE", ""))
        val records = sources.take(100)
        val byUrl = records.associateBy { canonicalSearchUrl(it.url) }
        val byId = records.associateBy { it.citationId }
        val cache = mutableMapOf<String, List<Passage>>()
        fun passages(source: SearchEvidenceSource): List<Passage> = cache.getOrPut(source.sourceId) {
            if (!source.spanIdentityComplete || source.kind == "DISCOVERY_ONLY") {
                emptyList()
            } else {
                sentence.splitToSequence(source.excerpt.take(20_000)).take(128).map { Passage(terms(it), negative.containsMatchIn(it)) }.toList()
            }
        }

        val gaps = mutableListOf<Gap>()
        var count = 0
        var fenced = false
        for (line in answer.lineSequence()) {
            val text = line.trim()
            if (text.startsWith("```") || text.startsWith("~~~")) fenced = !fenced
            if (fenced || text.startsWith('#') || text.startsWith('|') || text.startsWith("![")) continue
            val refs = mutableListOf<SearchEvidenceSource?>()
            val masked = link.replace(text.replace(MARK, ' ')) { match ->
                val id = match.groupValues[2]
                val url = match.groupValues[1].ifEmpty { match.value.trimEnd('.', ',', ')', ']', ';', '!') }
                refs += if (id.isNotEmpty()) byId[id.uppercase()] else byUrl[canonicalSearchUrl(url)]
                MARK.toString()
            }
            if (refs.size > 128) return gaps + Gap("CITATION_CHECK_INCOMPLETE", "")
            var next = 0
            // Move a trailing citation inside the sentence it follows before splitting.
            val marked = trailing.replace(masked) { " " + it.groupValues[2] + it.groupValues[1] }
            for (unit in sentence.splitToSequence(marked)) {
                val cited = refs.subList(next, next + unit.count { it == MARK })
                next += cited.size
                var index = 0
                for (part in clause.splitToSequence(unit)) {
                    val own = cited.subList(index, index + part.count { it == MARK })
                    index += own.size
                    val claim = part.replace(MARK, ' ').trim(' ', '(', ')', '.', ',', '*')
                    if (claim.length > 2_400) return gaps + Gap("CITATION_CHECK_INCOMPLETE", "")
                    val tokens = terms(claim)
                    val numbers = tokens.filter { it.first().isDigit() }
                    if (tokens.size < 2 || numbers.isEmpty() && !fact.containsMatchIn(claim) && tokens.size < 4) continue
                    if (++count > MAX_CLAIMS) return gaps + Gap("CITATION_CHECK_INCOMPLETE", "")
                    val local = own.ifEmpty { cited }
                    val reason = when {
                        local.isEmpty() -> "CLAIM_CITATION_MISSING"
                        local.any { it == null } -> "CLAIM_SOURCE_UNKNOWN"
                        else -> {
                            val negated = negative.containsMatchIn(claim)
                            val possible = local.filterNotNull().any { source ->
                                passages(source).any { passage ->
                                    passage.negative == negated &&
                                        passage.terms.containsAll(numbers) &&
                                        tokens.count { it in passage.terms } >= maxOf(2, (tokens.size + 1) / 2)
                                }
                            }
                            if (possible) continue
                            "CLAIM_PASSAGE_MISMATCH"
                        }
                    }
                    gaps += Gap(reason, claim.take(160).dropLastWhile { it.isHighSurrogate() })
                    if (gaps.size == 4) return gaps
                }
            }
        }
        return gaps
    }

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

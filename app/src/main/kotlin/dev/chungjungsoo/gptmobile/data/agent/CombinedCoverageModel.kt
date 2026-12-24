package dev.chungjungsoo.gptmobile.data.agent

import kotlin.math.ceil
import kotlin.math.ln
import kotlinx.serialization.Serializable

/** How many of one contributor's points the final answer covers. */
@Serializable
data class CombinedContributorCoverage(val profileUid: String, val selected: Int, val covered: Int)

/**
 * Subject coverage of the contributions. It answers "is this point dealt with in the
 * answer?", never "is it true?" or "is every word of it retained?".
 */
@Serializable
data class CombinedCoverageSummary(
    val version: Int = CombinedCoverageModel.VERSION,
    val selected: Int = 0,
    val covered: Int = 0,
    val contributors: List<CombinedContributorCoverage> = emptyList(),
    /** Bounded sample for the inspector. [omitted] is the complete count. */
    val omittedClaimIds: List<String> = emptyList(),
    val omitted: Int = 0,
    val sufficient: Boolean = true,
    val reason: String = "NOT_ASSESSED"
)

/**
 * Engine 26 coverage. A merged answer rephrases, shortens and joins the points of several replies, so a
 * literal clause match finds almost none of them. This model compares the distinctive words, names and
 * dates of a point with one short stretch of the answer. Rare words weigh more than common ones.
 */
internal object CombinedCoverageModel {
    const val VERSION = 1

    /** Share of a point's weighted words that one stretch of the answer must contain. */
    private const val COVERED_SHARE = 0.4

    /** A merge of this size or smaller has room for every point, so each contributor must appear. */
    private const val SMALL_MERGE = 6
    private const val SMALL_SHARE = 0.5

    /**
     * Floor for a large merge. It finds an answer that ignores the replies. How long and detailed an
     * answer should be is the request's decision, and the length and topic checks own it.
     */
    private const val LARGE_SHARE = 0.1
    private const val LARGE_MINIMUM = 3

    /** Fewer points than this do not show that a contributor was left out of a large merge. */
    private const val CONTRIBUTOR_SAMPLE = 8

    /** A short written point needs about this many words. */
    private const val WORDS_PER_POINT = 12
    private const val WINDOW_UNITS = 3

    /** Two sentences that share this many words describe the same event. */
    private const val SAME_EVENT_SHARE = 0.7
    private const val MAX_OMITTED_IDS = 24

    data class Result(val summary: CombinedCoverageSummary, val covered: Set<String>)

    private class Stretch(val terms: Set<String>, val units: List<CombinedClaimMatcher.Fingerprint>) {
        val restrained = units.any { it.negative || it.hedged || it.qualifiers.uncertainty.isNotEmpty() || it.qualifiers.polarity == "NEGATIVE" }
    }

    /** [claims] are all points of the usable replies, not only the ones shown to the writer as a guide. */
    fun assess(
        answer: String,
        claims: List<CombinedClaimRecord>,
        prints: (CombinedClaimRecord) -> CombinedClaimMatcher.Fingerprint,
        linked: Set<String> = emptySet(),
        answerWords: Int? = null,
        singleExample: Boolean = false
    ): Result {
        val selected = claims.distinctBy { it.id }.filter { CombinedSourceClaims.material(it.proposition) }
        if (selected.isEmpty()) return Result(CombinedCoverageSummary(reason = "NO_SELECTED_POINTS"), emptySet())
        val stretches = stretches(answer)
        val byTerm = HashMap<String, MutableList<Int>>()
        stretches.forEachIndexed { index, stretch -> stretch.terms.forEach { byTerm.getOrPut(it) { mutableListOf() } += index } }
        val frequency = HashMap<String, Int>()
        selected.forEach { claim -> terms(prints(claim)).forEach { frequency[it] = (frequency[it] ?: 0) + 1 } }
        fun weight(term: String): Double = ln(1.0 + selected.size.toDouble() / (frequency[term] ?: 1))

        val covered = linkedSetOf<String>()
        selected.forEach { claim ->
            if (claim.id in linked || covers(claim, prints(claim), stretches, byTerm, ::weight)) covered += claim.id
        }
        val room = when {
            singleExample -> 1
            answerWords != null -> (answerWords / WORDS_PER_POINT).coerceAtLeast(1)
            else -> Int.MAX_VALUE
        }
        return Result(summarize(selected, covered, room), covered)
    }

    /** True when one stretch of the answer, together with its heading, contains every given word. */
    fun mentions(answer: String, terms: Set<String>): Boolean = stretches(answer).any { it.terms.containsAll(terms) }

    private fun covers(
        claim: CombinedClaimRecord,
        print: CombinedClaimMatcher.Fingerprint,
        stretches: List<Stretch>,
        byTerm: Map<String, List<Int>>,
        weight: (String) -> Double
    ): Boolean {
        val wanted = terms(print)
        if (wanted.isEmpty()) return false
        val total = wanted.sumOf(weight)
        val required = minOf(2, wanted.size)
        // A denial, a null finding or a stated doubt is only covered where the answer is restrained too.
        // Otherwise "the drug did not help" would count as covered by "the drug helped".
        val restrained = print.negative || claim.qualifiers.polarity == "NEGATIVE" || claim.qualifiers.uncertainty.isNotEmpty()
        val scores = HashMap<Int, Double>()
        val hits = HashMap<Int, Int>()
        wanted.forEach { term ->
            val value = weight(term)
            byTerm[term].orEmpty().forEach { index ->
                scores[index] = (scores[index] ?: 0.0) + value
                hits[index] = (hits[index] ?: 0) + 1
            }
        }
        return scores.any { (index, score) ->
            score >= total * COVERED_SHARE &&
                hits.getValue(index) >= required &&
                (!restrained || stretches[index].restrained) &&
                !contradicts(print, stretches[index])
        }
    }

    /** Shared words do not cover a point whose participants, dates or outcome the answer turns around. */
    private fun contradicts(claim: CombinedClaimMatcher.Fingerprint, stretch: Stretch): Boolean =
        stretch.units.any { CombinedClaimMatcher.rolesReversed(claim, it) || CombinedClaimMatcher.possibleConflict(claim, it) || sameEventOtherYear(claim, it) } &&
            stretch.units.none { CombinedClaimMatcher.match(claim, it) >= CombinedClaimMatcher.Match.PARAPHRASE }

    private fun sameEventOtherYear(claim: CombinedClaimMatcher.Fingerprint, unit: CombinedClaimMatcher.Fingerprint): Boolean {
        val years = claim.qualifiers.times
        val others = unit.qualifiers.times
        if (years.isEmpty() || others.isEmpty() || years.any { it in others }) return false
        return claim.terms.size >= 2 && claim.terms.count { it in unit.terms } >= maxOf(2.0, claim.terms.size * SAME_EVENT_SHARE)
    }

    /** [room] is how many points fit in the length the person asked for. */
    private fun summarize(selected: List<CombinedClaimRecord>, covered: Set<String>, room: Int): CombinedCoverageSummary {
        val owners = selected.flatMapTo(linkedSetOf()) { it.profileUids }
        val contributors = owners.map { uid ->
            val own = selected.filter { uid in it.profileUids }
            CombinedContributorCoverage(uid, own.size, own.count { it.id in covered })
        }
        val small = selected.size <= SMALL_MERGE
        val absent = room >= contributors.size && contributors.any { it.covered == 0 && (small || it.selected >= CONTRIBUTOR_SAMPLE) }
        val share = ceil(selected.size * if (small) SMALL_SHARE else LARGE_SHARE).toInt()
        val required = minOf(room, if (small) share else maxOf(LARGE_MINIMUM, share))
        val missing = selected.filter { it.id !in covered }.map { it.id }
        val reason = when {
            absent -> "CONTRIBUTOR_NOT_COVERED"
            covered.size < required -> "TOO_FEW_POINTS_COVERED"
            else -> "COVERED"
        }
        return CombinedCoverageSummary(
            selected = selected.size,
            covered = covered.size,
            contributors = contributors,
            omittedClaimIds = missing.take(MAX_OMITTED_IDS),
            omitted = missing.size,
            sufficient = reason == "COVERED",
            reason = reason
        )
    }

    /** Neighbouring sentences and list items under one heading, because a merge often splits one point. */
    private fun stretches(answer: String): List<Stretch> {
        val result = mutableListOf<Stretch>()
        val sections = mutableListOf<MutableList<CombinedClaimMatcher.Fingerprint>>(mutableListOf())
        val headings = mutableListOf<CombinedClaimMatcher.Fingerprint?>(null)
        val body = StringBuilder()
        fun flush() {
            if (body.isNotBlank()) CombinedSourceClaims.units(body.toString()).forEach { sections.last() += CombinedClaimMatcher.fingerprint(it.text) }
            body.setLength(0)
        }
        answer.lineSequence().forEach { line ->
            if (line.trimStart().startsWith('#')) {
                flush()
                sections += mutableListOf<CombinedClaimMatcher.Fingerprint>()
                headings += CombinedClaimMatcher.fingerprint(line)
            } else {
                body.append(line).append('\n')
            }
        }
        flush()
        sections.forEachIndexed { index, units ->
            val title = headings[index]?.let(::terms).orEmpty()
            units.indices.forEach { start ->
                val window = units.subList(start, minOf(units.size, start + WINDOW_UNITS))
                result += Stretch(window.flatMapTo(HashSet(title)) { terms(it) }, window)
            }
        }
        return result
    }

    private fun terms(print: CombinedClaimMatcher.Fingerprint): Set<String> = print.terms + print.numbers
}

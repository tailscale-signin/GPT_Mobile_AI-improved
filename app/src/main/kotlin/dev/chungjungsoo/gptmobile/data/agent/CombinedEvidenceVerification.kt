package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.Serializable

@Serializable
data class CombinedSupportEdge(
    val id: String,
    val claimId: String,
    val evidenceId: String,
    val excerptId: String,
    val excerptDigest: String,
    val relation: String,
    val applicability: List<String> = emptyList(),
    val method: String = CombinedEvidenceVerifier.METHOD,
    val limitations: List<String> = listOf("Conservative text and applicability checks; not independent factual certification")
)

/** Bound to the actual visible revision and retained excerpts, never accepted from the editor's JSON. */
@Serializable
data class CombinedVerificationReceipt(
    val id: String,
    val claimId: String,
    val answerDigest: String,
    val revisionId: String,
    val finalSpan: CombinedCoverageLink,
    val evidenceIds: Set<String>,
    val excerptDigests: Map<String, String>,
    val result: String,
    val method: String = CombinedEvidenceVerifier.METHOD,
    val limitations: List<String> = listOf("Checks supplied passages only; source accuracy and general entailment remain unverified"),
    val physicalAttemptIds: Set<String> = emptySet(),
    val citedEvidenceIds: Set<String> = emptySet(),
    val toolEventIds: Set<String> = emptySet(),
    // Ordinal support strength, never a probability of truth. Older receipts
    // have no score and retain their original serialization and limitations.
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val supportScore: Int? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val claimClass: String = "",
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val supportingEvidenceIds: Set<String> = emptySet()
)

internal data class CombinedEvidenceAssessment(
    val result: String,
    val edges: List<CombinedSupportEdge>,
    val issues: List<String>,
    val material: Boolean,
    val supportScore: Int,
    val claimClass: String,
    val supportingEvidenceIds: Set<String>,
    val citedEvidenceIds: Set<String> = emptySet(),
    val toolEventIds: Set<String> = emptySet()
)

/** Deterministic vetoes complement the verifier; lexical similarity never becomes a truth score. */
internal object CombinedEvidenceVerifier {
    const val METHOD = "RETAINED_PASSAGE_APPLICABILITY_V1"

    internal data class PassageCheck(val relation: String, val limitations: List<String>, val issues: List<String>)

    /** One delivery owns this bounded cache. Only passage comparisons survive an edit.
     * The ledger is traversed again to honor revocations, new counterevidence, IDs,
     * scope and unreadable sources. Text digests are checked before every lookup.
     */
    internal class Window {
        private data class Key(val proposition: String, val digest: String, val cited: Boolean, val scope: CombinedClaimQualifiers?)
        private val comparisons = LinkedHashMap<Key, PassageCheck>(64, 0.75f, true)
        var evaluations = 0
            private set

        @Synchronized fun compare(proposition: String, excerpt: CombinedEvidenceExcerpt, cited: Boolean, scope: CombinedClaimQualifiers? = null, compute: () -> PassageCheck): PassageCheck {
            val key = Key(proposition, excerpt.digest, cited, scope)
            comparisons[key]?.let { return it }
            evaluations++
            val check = compute()
            if (proposition.length <= 2048) {
                if (comparisons.size >= 512) comparisons.remove(comparisons.keys.first())
                comparisons[key] = check
            }
            return check
        }
    }

    private fun comparePassage(proposition: String, target: CombinedClaimMatcher.Fingerprint, text: String, cited: Boolean): PassageCheck {
        val issues = linkedSetOf<String>()
        var relation = "DOES_NOT_ADDRESS"
        val limitations = linkedSetOf<String>()
        CombinedContentCoverage.sentences(text).forEach sentenceLoop@{ sentence ->
            val source = CombinedClaimMatcher.fingerprint(sentence)
            val overlap = source.terms.intersect(target.terms).size
            val related = overlap >= 3 && overlap.toDouble() / minOf(source.terms.size, target.terms.size).coerceAtLeast(1) >= 0.55
            val exact = source.orderedNumbers == target.orderedNumbers && CombinedContentCoverage.normalized(sentence) == CombinedContentCoverage.normalized(proposition)
            if (!related && !exact) return@sentenceLoop
            val applicability = CombinedClaimSemantics.applicabilityConflicts(source.qualifiers, target.qualifiers)
            if (applicability.isNotEmpty()) {
                // An explicitly cited study about another route/population cannot substantiate this claim.
                if (cited) {
                    if (relation != "CONTRADICTS") relation = "PARTIAL_SUPPORT"
                    limitations += applicability
                    issues += applicability
                }
                return@sentenceLoop
            }
            if (CombinedClaimMatcher.possibleConflict(source, target)) {
                relation = "CONTRADICTS"
                issues += "SUPPLIED_PASSAGE_CONFLICT"
                return@sentenceLoop
            }
            val losses = CombinedClaimSemantics.lostQualifiers(source.qualifiers, target.qualifiers)
            if (losses.isNotEmpty()) {
                if (relation != "CONTRADICTS") relation = "PARTIAL_SUPPORT"
                limitations += losses
                if (cited || CombinedClaimSemantics.consequential(proposition)) issues += losses
            } else if (exact ||
                CombinedClaimMatcher.match(source, target) >= CombinedClaimMatcher.Match.PARAPHRASE &&
                CombinedClaimMatcher.match(target, source) >= CombinedClaimMatcher.Match.PARAPHRASE
            ) {
                if (relation == "DOES_NOT_ADDRESS") relation = "TEXT_SUPPORT"
            }
        }
        return PassageCheck(relation, limitations.toList(), issues.toList())
    }

    private val estimate = Regex("""(?i)\b(?:estimated?|approximately|roughly|projected|forecast|about\s+[0-9]+)\b""")
    private val inference = Regex("""(?i)\b(?:suggests?|implies|likely|probably|may(?!\s+[0-9])|might|could|infer(?:red)?)\b""")

    fun assess(claimId: String, proposition: String, ledger: CombinedEvidenceLedger, citedIds: Set<String> = emptySet(), window: Window = Window()): CombinedEvidenceAssessment =
        assessScoped(claimId, proposition, ledger, citedIds, window, null)

    fun assessClaim(claim: CombinedClaimRecord, ledger: CombinedEvidenceLedger, window: Window = Window()): CombinedEvidenceAssessment =
        assessScoped(claim.id, claim.proposition, ledger, emptySet(), window, claim.qualifiers.takeIf { claim.extractionMethod in CombinedClaimSemantics.scopedMethods })

    private fun assessScoped(
        claimId: String,
        proposition: String,
        ledger: CombinedEvidenceLedger,
        citedIds: Set<String>,
        window: Window,
        scope: CombinedClaimQualifiers?
    ): CombinedEvidenceAssessment {
        val target by lazy(LazyThreadSafetyMode.NONE) {
            val print = CombinedClaimMatcher.fingerprint(proposition)
            if (scope == null) print else print.copy(qualifiers = scope)
        }
        val edges = mutableListOf<CombinedSupportEdge>()
        val issues = linkedSetOf<String>()
        val supporting = linkedSetOf<String>()
        val groups = mutableSetOf<String>()
        val distinctPassages = mutableSetOf<String>()
        var distinctWorks = 0
        ledger.records.forEach { record ->
            record.retainedExcerpts.forEach excerptLoop@{ excerpt ->
                if (!excerpt.readable || researchHash(excerpt.text) != excerpt.digest) return@excerptLoop
                val cited = record.id in citedIds
                val comparison = window.compare(proposition, excerpt, cited, scope) {
                    comparePassage(proposition, target, excerpt.text, cited)
                }
                val relation = comparison.relation
                issues += comparison.issues.map { "$it:$claimId:${record.id}" }
                if (relation == "TEXT_SUPPORT") {
                    supporting += record.id
                    // Syndicated identical extracts and multiple copies of the same
                    // identified work cannot increase the support score.
                    val group = record.work?.independenceGroup.orEmpty()
                    if (group.isNotBlank() && group !in groups && excerpt.digest !in distinctPassages) distinctWorks++
                    groups += group
                    distinctPassages += excerpt.digest
                }
                if (relation != "DOES_NOT_ADDRESS" || record.id in citedIds) {
                    edges += CombinedSupportEdge(
                        researchHash("$claimId|${record.id}|${excerpt.id}|${excerpt.digest}|$relation"),
                        claimId,
                        record.id,
                        excerpt.id,
                        excerpt.digest,
                        relation,
                        applicability = comparison.limitations
                    )
                }
            }
        }
        if (citedIds.any { id -> ledger.records.none { it.id == id } }) issues += "UNKNOWN_SOURCE_REFERENCE:$claimId"
        if (citedIds.any { id -> ledger.records.firstOrNull { it.id == id }?.readable == false }) issues += "DISCOVERY_CANNOT_SUPPORT_OUTCOME:$claimId"
        val contradiction = edges.any { it.relation == "CONTRADICTS" }
        val unsupportedCitation = citedIds.isNotEmpty() && citedIds.none { it in supporting }
        val result = when {
            contradiction -> "CONFLICTING_PASSAGES"
            edges.any { it.relation == "PARTIAL_SUPPORT" } -> "PARTIAL_SUPPORT"
            unsupportedCitation -> "CITED_UNVERIFIED"
            supporting.isNotEmpty() -> "TEXT_SUPPORTED_WITH_LIMITS"
            else -> "UNVERIFIED"
        }
        val claimClass = when {
            contradiction -> "CONFLICTING"
            estimate.containsMatchIn(proposition) -> "ESTIMATE"
            inference.containsMatchIn(proposition) -> "INFERENCE"
            result == "TEXT_SUPPORTED_WITH_LIMITS" -> "PASSAGE_SUPPORTED"
            else -> "UNKNOWN"
        }
        val supportScore = when {
            result == "PARTIAL_SUPPORT" -> 1
            result != "TEXT_SUPPORTED_WITH_LIMITS" || issues.isNotEmpty() -> 0
            distinctWorks >= 2 -> 3
            else -> 2
        }
        val consulted = edges.mapTo(linkedSetOf()) { it.evidenceId } + citedIds
        return CombinedEvidenceAssessment(
            result, edges, issues.toList(),
            contradiction || issues.any { it.substringBefore(':') in setOf("INTERVENTION_ROUTE_MISMATCH", "POPULATION_MISMATCH", "NULL_OR_UNESTABLISHED_OUTCOME_CHANGED", "CAUSAL_STRENGTH_INCREASED") },
            supportScore, claimClass, supporting, citedIds, ledger.records.filter { it.id in consulted }.flatMapTo(linkedSetOf()) { it.toolEventIds }
        )
    }

    fun receipt(answer: String, revisionId: String, claimId: String, span: CombinedCoverageLink, assessment: CombinedEvidenceAssessment): CombinedVerificationReceipt {
        val answerDigest = researchHash(answer)
        return CombinedVerificationReceipt(
            researchHash("$answerDigest|$revisionId|$claimId|${span.textDigest}|${assessment.result}"), claimId, answerDigest, revisionId, span,
            assessment.edges.mapTo(linkedSetOf()) { it.evidenceId } + assessment.citedEvidenceIds, assessment.edges.associate { it.excerptId to it.excerptDigest }, assessment.result,
            limitations = (assessment.edges.flatMap { it.limitations } + assessment.issues + "No whole-answer factual verification is claimed").distinct(),
            citedEvidenceIds = assessment.citedEvidenceIds, toolEventIds = assessment.toolEventIds,
            supportScore = assessment.supportScore, claimClass = assessment.claimClass, supportingEvidenceIds = assessment.supportingEvidenceIds
        )
    }

    fun validateReceipt(answer: String, revisionId: String, ledger: CombinedEvidenceLedger, receipt: CombinedVerificationReceipt, window: Window = Window()): Boolean {
        val span = receipt.finalSpan
        if (receipt.method != METHOD ||
            receipt.answerDigest != researchHash(answer) ||
            receipt.revisionId != revisionId ||
            span.startUtf16 < 0 ||
            span.endUtf16 <= span.startUtf16 ||
            span.endUtf16 > answer.length ||
            researchHash(answer.substring(span.startUtf16, span.endUtf16)) != span.textDigest
        ) {
            return false
        }
        val evidence = ledger.records.filter { it.id in receipt.evidenceIds }
        if (evidence.size != receipt.evidenceIds.size) return false
        val excerpts = evidence.flatMap { it.retainedExcerpts }.associateBy { it.id }
        if (receipt.excerptDigests.any { (id, digest) -> excerpts[id]?.let { it.digest == digest && researchHash(it.text) == digest && it.readable } != true }) return false
        if (!receipt.evidenceIds.containsAll(receipt.citedEvidenceIds)) return false
        val rechecked = assess(receipt.claimId, answer.substring(span.startUtf16, span.endUtf16), ledger, receipt.citedEvidenceIds, window)
        val expected = receipt(answer, revisionId, receipt.claimId, span, rechecked)
        // Older saved receipts had no score. Never trust a supplied score or an
        // edited evidence set simply because the top-level result still agrees.
        val compatible = if (receipt.supportScore == null) expected.copy(supportScore = null, claimClass = "", supportingEvidenceIds = emptySet()) else expected
        return compatible.copy(physicalAttemptIds = receipt.physicalAttemptIds) == receipt
    }
}

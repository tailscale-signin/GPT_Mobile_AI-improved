package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable

/** Explicit dimensions are kept separate; an empty field means unknown, not universally applicable. */
@Serializable
data class CombinedClaimQualifiers(
    val times: Set<String> = emptySet(),
    val units: Set<String> = emptySet(),
    val populations: Set<String> = emptySet(),
    val routes: Set<String> = emptySet(),
    val studyTypes: Set<String> = emptySet(),
    val entities: Set<String> = emptySet(),
    val sampleSizes: Set<String> = emptySet(),
    val polarity: String = "UNSPECIFIED",
    val outcome: String = "UNSPECIFIED",
    val causalStrength: String = "UNSPECIFIED",
    val uncertainty: Set<String> = emptySet(),
    val restrictions: Set<String> = emptySet()
)

@Serializable
data class CombinedClaimOccurrence(
    val candidateId: String,
    val profileUid: String,
    val bodyDigest: String,
    val sourceSpan: CombinedCoverageLink? = null,
    val attemptId: String? = null,
    val createdAt: Long? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val occurrenceId: String = "",
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val tableCells: List<CombinedTableCellAddress> = emptyList()
)

@Serializable
data class CombinedClaimRecord(
    val id: String,
    val semanticId: String,
    val proposition: String,
    val subject: String = "",
    val predicate: String = "",
    val objectOrOutcome: String = "",
    val qualifiers: CombinedClaimQualifiers = CombinedClaimQualifiers(),
    val occurrences: List<CombinedClaimOccurrence> = emptyList(),
    val profileUids: Set<String> = emptySet(),
    val ancestryIds: Set<String> = emptySet(),
    val extractionMethod: String = "CONSERVATIVE_PROPOSITION_V1"
) {
    val candidateIds: Set<String> get() = occurrences.mapTo(linkedSetOf()) { it.candidateId }
    val canonicalId: String get() = "claim:$semanticId"
}

/**
 * Conservative applicability checks. These rules can reject an unsafe alignment, but cannot
 * certify general natural-language entailment. Unparsed propositions remain available in full.
 */
internal object CombinedClaimSemantics {
    // Every sentence of every reply runs through these rules. Compiling a rule costs more than using it.
    private val compiled = ConcurrentHashMap<String, Regex>()
    private fun has(text: String, pattern: String): Boolean = compiled.getOrPut(pattern) { Regex(pattern, RegexOption.IGNORE_CASE) }.containsMatchIn(text)
    private fun labels(text: String, rules: Map<String, String>): Set<String> = rules.filterValues { has(text, it) }.keys
    private val routeRules = linkedMapOf(
        "INHALATION" to "\\b(?:inhal(?:ed|ation|ing|e|ational)|nebulized|nebulised)\\b|\\bbreath(?:ed|ing)\\b.*\\bhydrogen\\b",
        "ORAL_WATER" to "\\b(?:hydrogen|h₂|h2)[- ]rich water\\b|\\bhydrogen water\\b|\\b(?:drinking|drank|oral|orally|ingest(?:ed|ion))\\b",
        "INJECTION" to "\\b(?:inject(?:ed|ion)|intravenous|intraperitoneal)\\b",
        "TOPICAL" to "\\b(?:topical|skin application)\\b",
        "IN_VITRO" to "\\b(?:in vitro|cell culture|cultured cells)\\b"
    )
    private val populationRules = linkedMapOf(
        "HUMAN" to "\\b(?:humans?|patients?|participants?|volunteers?|people)\\b",
        "ANIMAL" to "\\b(?:mice|mouse|rats?|rodents?|animal(?:s)?)\\b",
        "CHILD" to "\\b(?:children|child|pediatric|paediatric|infants?)\\b",
        "ADULT" to "\\badults?\\b",
        "HEALTHY" to "\\bhealthy (?:participants|adults|volunteers|people)\\b",
        "PARKINSON" to "\\bparkinson(?:'s|’s)?\\b"
    )
    private val studyRules = linkedMapOf(
        "RANDOMIZED" to "\\brandomi[sz]ed\\b|\\brct\\b",
        "OBSERVATIONAL" to "\\b(?:observational|cohort|case[- ]control)\\b",
        "PILOT" to "\\bpilot\\b",
        "META_ANALYSIS" to "\\bmeta[- ]analysis\\b",
        "MECHANISTIC" to "\\b(?:mechanism|mechanistic|biochemical|plausibility)\\b",
        "PRECLINICAL" to "\\b(?:preclinical|animal study|in vitro)\\b"
    )

    // "May 1968" is a date and "limited rights" is a fact about rights. Reading them as doubt made the app
    // demand hedges that no correct answer could contain.
    private const val EVIDENCE_NOUN = "evidence|data|stud(?:y|ies)|trials?|samples?|research|findings?|support|sources?|information|certainty|rcts?"
    private val doubtRules = linkedMapOf(
        "POSSIBLE" to "\\b(?:may|might|could|possibly|potential|suggests?|suggested)\\b",
        "REPORTED" to "\\b(?:reportedly|allegedly|according to|reported by)\\b",
        "LIMITED_EVIDENCE" to "\\b(?:preliminary|pilot|inconsistent|uncertain|unverified|not established|not proven|insufficient)\\b" +
            "|\\b(?:limited|small)\\b(?=[^.;]{0,40}\\b(?:$EVIDENCE_NOUN)\\b)" +
            "|\\b(?:$EVIDENCE_NOUN)\\b[^.;]{0,60}\\b(?:limited|small)\\b"
    )

    /** Rules of extraction versions 1 to 5. Saved turns keep the claim identities they were created with. */
    private val savedDoubtRules = linkedMapOf(
        "POSSIBLE" to "\\b(?:may|might|could|possibly|potential|suggests?|suggested)\\b",
        "REPORTED" to "\\b(?:reportedly|allegedly|according to|reported by)\\b",
        "LIMITED_EVIDENCE" to "\\b(?:limited|preliminary|small|pilot|inconsistent|uncertain|unverified|not established|not proven|insufficient)\\b"
    )
    private const val GAP = "[\\s\\u00A0\\u2009\\u202F]"
    private val month = Regex(
        "\\bMay\\b(?=,?$GAP*[0-9]|$GAP*[–—-]$GAP*(?:[A-Z]|[0-9])|$GAP+(?:and|to|or)$GAP+(?:January|February|March|April|June|July|August|September|October|November|December)\\b)" +
            "|(?<=\\b(?:in|of|since|until|till|by|from|to|late|early|mid|last|this|next|every|and|[0-9]{1,2}|[0-9]{1,2}(?:st|nd|rd|th))$GAP)May\\b" +
            "|(?<=[–—-])May\\b"
    )

    private val timeRule = Regex("\\b(?:1[0-9]{3}|20[0-9]{2})(?:-[0-9]{2}-[0-9]{2})?\\b")
    private val unitRule = Regex("\\b(?:[0-9]+(?:\\.[0-9]+)?)\\s*(%|mg|g|kg|ml|l|ppm|hours?|minutes?|days?|weeks?|months?|years?|kilometers?|kilometres?|degrees?)\\b")
    private val entityRule = Regex("\\b(?:il[- ]?[0-9]+|tnf[- ]?(?:alpha|α)|nf[- ]?kb|nrf[0-9]+|ros|[a-z]{2,}[-][0-9]+)\\b", RegexOption.IGNORE_CASE)
    private val sampleRule = Regex("\\b(?:n\\s*=\\s*([0-9]+)|([0-9]+)\\s+(?:patients?|participants?|volunteers?|subjects?))\\b")
    private val restrictionRule = Regex("\\b(?:only|except|unless|at most|at least|without proving|not necessarily)\\b")

    /** The month keeps its place in the text but can no longer be read as the verb "may". */
    fun withoutMonthMay(text: String): String = if ("May" in text) month.replace(text, "Month5") else text

    fun qualifiers(text: String, saved: Boolean = false): CombinedClaimQualifiers {
        val lower = (if (saved) text else withoutMonthMay(text)).lowercase(Locale.ROOT)
        val uncertainty = labels(lower, if (saved) savedDoubtRules else doubtRules)
        // "Coughing was not reduced" is the passive form of the same finding.
        val nullOutcome = !saved && has(lower, "\\b(?:is|are|was|were|been) not (?:significantly )?(?:improved|reduced|increased)\\b") || has(lower, "\\b(?:null (?:result|finding|outcome)|no (?:significant |statistically significant |clinical )?(?:benefits?|improvements?|effects?|differences?)|(?:did not|didn't|didn’t|failed to) (?:significantly )?(?:improve|reduce|increase|benefit)|not (?:statistically )?significant)\\b")
        val insufficient = has(lower, "\\b(?:insufficient evidence|not established|not proven|no evidence|unproven)\\b")
        val positive = has(lower, "\\b(?:improve[ds]?|benefits?|effective|efficacy|reduce[ds]?|increase[ds]?)\\b")
        val outcome = when {
            nullOutcome -> "NULL_EFFECT"
            insufficient -> "INSUFFICIENT_EVIDENCE"
            positive -> "POSITIVE_ASSERTION"
            else -> "UNSPECIFIED"
        }
        return CombinedClaimQualifiers(
            times = timeRule.findAll(lower).mapTo(linkedSetOf()) { it.value },
            units = unitRule.findAll(lower).mapTo(linkedSetOf()) { it.groupValues[1].removeSuffix("s") },
            populations = labels(lower, populationRules),
            routes = labels(lower, routeRules),
            studyTypes = labels(lower, studyRules),
            entities = entityRule.findAll(lower).mapTo(linkedSetOf()) { it.value.replace(" ", "-") },
            sampleSizes = sampleRule.findAll(lower).mapTo(linkedSetOf()) { it.groupValues[1].ifBlank { it.groupValues[2] } },
            polarity = if (nullOutcome || insufficient) "NEGATIVE" else "UNSPECIFIED",
            outcome = outcome,
            causalStrength = when {
                has(lower, "\\b(?:caused?|causes|causal|led to|proved?|proves|demonstrated efficacy|established benefit)\\b") -> "CAUSAL"
                has(lower, "\\b(?:associated|association|correlat(?:ed|ion)|linked to)\\b") -> "ASSOCIATION"
                has(lower, "\\b(?:mechanism|mechanistic|plausib(?:le|ility))\\b") -> "MECHANISTIC"
                else -> "UNSPECIFIED"
            },
            uncertainty = uncertainty,
            restrictions = restrictionRule.findAll(lower).mapTo(linkedSetOf()) { it.value }
        )
    }

    fun applicabilityConflicts(first: CombinedClaimQualifiers, second: CombinedClaimQualifiers): List<String> = buildList {
        fun exclusive(a: Set<String>, b: Set<String>) = a.isNotEmpty() && b.isNotEmpty() && a.intersect(b).isEmpty()
        if (exclusive(first.routes, second.routes)) add("INTERVENTION_ROUTE_MISMATCH")
        // A contrast such as "animal evidence is stronger than human evidence" has
        // both populations. It must match itself; only disjoint explicit scopes
        // establish a population conflict. lostQualifiers still rejects dropping
        // either population from a comparison.
        val populationKinds = setOf("ANIMAL", "HUMAN")
        if (exclusive(first.populations.intersect(populationKinds), second.populations.intersect(populationKinds))) add("POPULATION_MISMATCH")
        val ages = setOf("ADULT", "CHILD")
        if (exclusive(first.populations.intersect(ages), second.populations.intersect(ages))) add("AGE_GROUP_MISMATCH")
        if (exclusive(first.times, second.times)) add("TIME_SCOPE_MISMATCH")
        if (exclusive(first.units, second.units)) add("UNIT_MISMATCH")
        if (exclusive(first.entities, second.entities)) add("ENTITY_MISMATCH")
    }

    fun lostQualifiers(source: CombinedClaimQualifiers, target: CombinedClaimQualifiers): List<String> = buildList {
        addAll(applicabilityConflicts(source, target))
        if (!target.times.containsAll(source.times)) add("TIME_SCOPE_OMITTED")
        if (!target.units.containsAll(source.units)) add("UNIT_OMITTED")
        if (!target.entities.containsAll(source.entities)) add("ENTITY_OMITTED")
        if (!target.restrictions.containsAll(source.restrictions)) add("RESTRICTION_OMITTED")
        if (source.routes.isNotEmpty() && !target.routes.containsAll(source.routes)) add("INTERVENTION_ROUTE_OMITTED")
        if (source.populations.isNotEmpty() && !target.populations.containsAll(source.populations)) add("POPULATION_OMITTED")
        if (source.studyTypes.isNotEmpty() && !target.studyTypes.containsAll(source.studyTypes)) add("STUDY_TYPE_OMITTED")
        if (source.sampleSizes.isNotEmpty() && !target.sampleSizes.containsAll(source.sampleSizes)) add("SAMPLE_SIZE_OMITTED")
        if (source.uncertainty.isNotEmpty() && !target.uncertainty.containsAll(source.uncertainty)) add("UNCERTAINTY_OMITTED")
        if (source.outcome in setOf("NULL_EFFECT", "INSUFFICIENT_EVIDENCE") && source.outcome != target.outcome) add("NULL_OR_UNESTABLISHED_OUTCOME_CHANGED")
        if (source.causalStrength in setOf("ASSOCIATION", "MECHANISTIC") && target.causalStrength == "CAUSAL") add("CAUSAL_STRENGTH_INCREASED")
    }

    /**
     * New turns use version 6. It reads points from prose, lists and tables only: fenced code, chart data
     * and book lists stay in the saved reply but are not statements that an answer has to repeat.
     */
    const val CURRENT_EXTRACTION = 6
    val scopedMethods = setOf("SCOPED_EDITORIAL_CLAIM_V5", "SCOPED_EDITORIAL_CLAIM_V6")
    private val referenceSection = Regex("(?i)^[\\s\\d.*_:]*(?:(?:selected |key |primary |main |suggested )?(?:sources|references|bibliography|reading|further reading|works cited|citations)(?:(?: and| &) (?:further reading|sources|references))?|(?:next|follow-?up) questions)[\\s*_:]*$")

    fun consequential(text: String): Boolean = has(text, "\\b(?:patients?|treatment|disease|therapy|mortality|clinical|medical|toxicolog\\w*|cocaine|overdose|malpractice|criminal|reconciled|reconciliation)\\b")

    fun records(sources: List<CombinedModelResponse>): List<CombinedClaimRecord> = CombinedContentIndexes.get(sources).records

    /** Use the same topic boundaries for contributor and final answer spans. */
    class SectionScope(private val sections: List<CombinedEditorialView.Section>) {
        private val cache = mutableMapOf<String, CombinedClaimQualifiers>()

        fun qualify(explicit: CombinedClaimQualifiers, start: Int): CombinedClaimQualifiers {
            val index = sections.binarySearchBy(start) { it.start }
            val heading = sections.getOrNull(if (index >= 0) index else -index - 2)?.heading ?: return explicit
            val scope = cache.getOrPut(heading) { qualifiers(heading) }
            return explicit.copy(
                routes = explicit.routes.ifEmpty { scope.routes },
                populations = explicit.populations.ifEmpty { scope.populations },
                studyTypes = explicit.studyTypes.ifEmpty { scope.studyTypes }
            )
        }
    }

    internal fun extractRecords(sources: List<CombinedModelResponse>): List<CombinedClaimRecord> {
        val candidates = sources.flatMapIndexed { sourceIndex, source ->
            var cursor = 0
            val digest = researchHash(source.content)
            val spans = CombinedTextSpanIndex(source.content)
            val view = if (source.claimExtractionVersion >= 3) CombinedEditorialView.prepare(source.content) else null
            val controls = view?.omissions.orEmpty().filter { it.reason == "STANDALONE_SELF_EDITING" }
            val sections = view?.sections.orEmpty()
            val scope = if (source.claimExtractionVersion >= 5) SectionScope(sections) else null
            val current = source.claimExtractionVersion >= CURRENT_EXTRACTION
            val extracted = if (source.claimExtractionVersion >= 2) {
                CombinedSourceClaims.units(source.content, source.contentCompleteness == "PARTIAL", excludeStructural = source.claimExtractionVersion >= 4, excludeFences = current)
                    .filterNot { unit -> controls.any { unit.start >= it.start && unit.end <= it.end } }
                    .filterNot { unit -> current && sections.lastOrNull { it.start <= unit.start }?.let { referenceSection.matches(it.heading) } == true }
            } else {
                null
            }
            val texts = extracted?.map { it.text } ?: CombinedContentCoverage.sentences(CombinedContentCoverage.sourceCoverageText(source.content))
            texts.mapIndexed { index, text ->
                val unit = extracted?.get(index)
                val sourceSpan = unit?.let { CombinedSourceClaims.span(source.content, it) } ?: spans.find(text, cursor)
                if (sourceSpan != null) cursor = sourceSpan.endUtf16
                // A heading can be the only place that specifies how an intervention was delivered.
                val explicit = qualifiers(text, saved = !current)
                val qualifiers = scope?.qualify(explicit, sourceSpan?.startUtf16 ?: -1) ?: explicit
                val id = "C${sourceIndex + 1}.${index + 1}"
                // Word normalization removes signs, decimal marks and percent symbols.
                // Preserve legacy identities for ordinary prose, never merge distinct values.
                val numeric = CombinedClaimMatcher.fingerprint(text).orderedNumbers
                val numericIdentity = if (numeric.any { value -> value.any { it in "-.%" } }) "|numeric-v2:$numeric" else ""
                val semanticId = researchHash(CombinedContentCoverage.normalized(text) + "|" + qualifiers + numericIdentity)
                val split = Regex("\\b(?:is|are|was|were|has|have|had|did|does|approved|reported|caused|showed|found)\\b", RegexOption.IGNORE_CASE).find(text)
                CombinedClaimRecord(
                    id = id,
                    semanticId = semanticId,
                    proposition = text,
                    subject = split?.let { text.substring(0, it.range.first).trim() }.orEmpty(),
                    predicate = split?.value.orEmpty(),
                    objectOrOutcome = split?.let { text.substring(it.range.last + 1).trim() }.orEmpty(),
                    qualifiers = qualifiers,
                    occurrences = listOf(
                        CombinedClaimOccurrence(
                            id,
                            source.platformUid,
                            digest,
                            sourceSpan,
                            source.attemptId,
                            source.createdAt,
                            occurrenceId = if (source.claimExtractionVersion >= 2) researchHash("${source.platformUid}|$digest|${source.attemptId}|${sourceSpan?.startUtf16}|${sourceSpan?.endUtf16}|$semanticId") else "",
                            tableCells = unit?.cells.orEmpty()
                        )
                    ),
                    profileUids = setOf(source.platformUid),
                    ancestryIds = source.ancestryIds.ifEmpty { setOf("contribution:$digest") },
                    extractionMethod = when {
                        current -> "SCOPED_EDITORIAL_CLAIM_V6"
                        source.claimExtractionVersion >= 5 -> "SCOPED_EDITORIAL_CLAIM_V5"
                        source.claimExtractionVersion >= 4 -> "EDITORIAL_CLAIM_V4"
                        source.claimExtractionVersion >= 3 -> "MAPPED_EDITORIAL_PROPOSITION_V3"
                        source.claimExtractionVersion >= 2 -> "SCOPED_PROPOSITION_V2"
                        else -> "CONSERVATIVE_PROPOSITION_V1"
                    }
                )
            }
        }
        // Only identical propositions/qualifiers are collapsed automatically. A lexical paraphrase
        // shortlist must not erase a distinct qualifier before a semantic comparison occurs.
        return candidates.groupBy { it.semanticId }.values.map { copies ->
            copies.first().copy(
                occurrences = copies.flatMap { it.occurrences },
                profileUids = copies.flatMapTo(linkedSetOf()) { it.profileUids },
                ancestryIds = copies.flatMapTo(linkedSetOf()) { it.ancestryIds }
            )
        }
    }
}

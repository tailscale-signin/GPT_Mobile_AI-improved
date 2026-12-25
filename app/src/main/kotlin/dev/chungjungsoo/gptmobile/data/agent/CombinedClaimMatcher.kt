package dev.chungjungsoo.gptmobile.data.agent

import java.text.Normalizer
import java.util.Locale

/**
 * Conservative, deterministic claim alignment. A strong lexical paraphrase is a coverage
 * candidate, not verified semantic entailment or proof that a model statement is true.
 * Quantities, polarity and epistemic hedges are deliberately checked before matching.
 */
internal object CombinedClaimMatcher {
    enum class Match { NONE, POSSIBLE, PARAPHRASE, EXACT }

    data class DirectedRelation(val predicate: String, val actors: List<Set<String>>, val targets: List<Set<String>>)
    data class RelationSyntax(val literal: String, val relation: DirectedRelation?)

    data class Fingerprint(
        val terms: Set<String>,
        val numbers: Set<String>,
        val orderedNumbers: List<String>,
        val negative: Boolean,
        val hedged: Boolean,
        val restrictions: Set<String>,
        val ordered: String,
        val qualifiers: CombinedClaimQualifiers = CombinedClaimQualifiers(),
        val eventActions: Set<String> = emptySet(),
        val eventClauses: List<String> = emptyList(),
        val measurements: List<String> = emptyList(),
        val assertionBasis: String = "UNSPECIFIED",
        val relationSyntax: RelationSyntax? = null
    )

    private val word = Regex("[\\p{L}\\p{N}]+(?:[’'][\\p{L}\\p{N}]+)?")
    private const val MEASUREMENT_UNITS = "mg|kg|g|ml|l|ppm|hours?|minutes?|days?|weeks?|months?|years?|kilometers?|kilometres?|degrees?"
    private val measurementUnit = Regex("^\\s*($MEASUREMENT_UNITS)\\b")
    private val numeric = Regex("(?<![\\p{L}\\d])[+−-]?(?:\\d{1,3}(?:[,\\u00a0 ]\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)(?:\\s*%)?(?:(?![\\p{L}\\d])|(?=(?:$MEASUREMENT_UNITS)\\b))")
    private val preservedOxidants = Regex("(?i)\\b(?:leave|leaves|leaving) beneficial (?:ros|oxidants) intact\\b|\\bwithout disrupting beneficial (?:ros|oxidants)\\b")
    private val namedNumber = Regex("\\b(?:[a-z]{2,}-[0-9]+|(?:il|nrf)[ ]?[0-9]+|[a-z]+[0-9]+)\\b")
    private val contraction = Regex("\\b([\\p{L}]+)n't\\b")
    private val bound = Regex("\\b(at least|at most|more than|less than|no more than|no less than)\\b")
    private val stop = setOf(
        "a", "an", "and", "also", "but", "however", "are", "as", "at", "be", "been", "by", "for", "from", "has",
        "have", "in", "into", "is", "it", "its", "of", "on", "or", "our", "that", "the",
        "their", "them", "there", "these", "this", "those", "to", "was", "were", "which",
        "while", "who", "with", "would", "not", "no", "never", "without", "only", "can",
        "could", "may", "might", "perhaps", "possibly", "allegedly", "reportedly", "did", "does", "do"
    )
    private val negatives = setOf("not", "no", "never", "without", "cannot", "didnt", "isnt", "wasnt")
    private val hedges = setOf("may", "might", "could", "perhaps", "possibly", "allegedly", "reportedly", "uncertain", "unverified")
    private val restrictions = setOf("only", "except", "unless", "atmost", "atleast", "maximum", "minimum")
    private val practiceReport = Regex("\\b(?:athletes?|people|users?|patients?|clinicians?|companies|developers|practitioners)\\b.{0,64}\\b(?:use|uses|using|try|tries|adopt|adopts)\\b")
    private val studyFinding = Regex("\\b(?:studies|study|trials?|research|evidence)\\b.{0,64}\\b(?:suggests?|shows?|showed|finds?|found|reports?|reported|demonstrates?|indicates?)\\b")
    private val aliases = mapOf(
        "railway" to "rail", "railroad" to "rail", "rail" to "rail",
        "conscript" to "conscript", "conscription" to "conscript",
        "navy" to "naval", "fleet" to "naval", "naval" to "naval",
        "finance" to "fund", "financ" to "fund", "fund" to "fund",
        "build" to "build", "built" to "build", "construction" to "build",
        "athenian" to "athens", "athens" to "athens",
        "merchant" to "merchant", "trad" to "trade", "approv" to "approve",
        "reconcile" to "reconcile", "reconcil" to "reconcile", "reconciliation" to "reconcile"
    )

    // These asymmetric predicates provide a veto, never a general entailment proof.
    // Keep voice markers before ordinary fingerprinting removes words such as "by".
    private val directedPredicates = listOf(
        "ACQUIRE" to "(?:acquir(?:e[sd]?|ing)|purchas(?:e[sd]?|ing)|buys?|buying|bought)",
        "FUND" to "(?:fund(?:s|ed|ing)?|financ(?:e[sd]?|ing))",
        "SUE" to "su(?:e[sd]?|ing)",
        "DEFEAT" to "defeat(?:s|ed|ing)?",
        "ATTACK" to "attack(?:s|ed|ing)?",
        "HIRE" to "hir(?:e[sd]?|ing)",
        "REPLACE" to "replac(?:e[sd]?|ing)",
        "OWN" to "own(?:s|ed|ing)?",
        "CONTROL" to "control(?:s|led|ling)?"
    )
    private val directedPredicate = Regex("\\b(?:" + directedPredicates.joinToString("|") { "(${it.second})" } + ")\\b")
    private val passiveAuxiliary = Regex("\\b(?:is|are|was|were|be|been|being|gets?|got)\\s+(?:(?:not|never|[\\p{L}]+ly)\\s+)*$")
    private val agentMarker = Regex("\\bby\\b")
    private val roleClauseBoundary = Regex("[.!?;,:\\n]")
    private val roleBoundary = Regex("[.!?;,:\\n]|\\b(?:after|before|during|near|when|while|although|because|despite|without)\\b")

    private val coordinatedParticipants = Regex("\\band\\b|&")

    private fun relationSyntax(text: String): RelationSyntax? {
        val predicates = directedPredicate.findAll(text).take(2).toList()
        if (predicates.isEmpty()) return null
        val literal = word.findAll(text).joinToString(" ") { it.value }
        // Multiple or unresolved predicates are not permission to fall back to a bag of words.
        val predicate = predicates.singleOrNull() ?: return RelationSyntax(literal, null)
        val kind = directedPredicates[predicate.groupValues.drop(1).indexOfFirst(String::isNotEmpty)].first
        val before = text.substring(0, predicate.range.first)
        val after = text.substring(predicate.range.last + 1)
        fun terms(part: String): Set<String> = word.findAll(part).map { canonical(it.value) }
            .filter { it !in stop && it.none(Char::isDigit) }.toSet()
        fun participant(part: String): String = roleBoundary.find(part)?.let { part.substring(0, it.range.first) } ?: part
        fun groups(part: String): List<Set<String>> = coordinatedParticipants.split(part).map(::terms).filter { it.isNotEmpty() }
        val subject = before.substring((roleClauseBoundary.findAll(before).lastOrNull()?.range?.last ?: -1) + 1)
        val relation = if (passiveAuxiliary.containsMatchIn(before)) {
            val by = agentMarker.find(after)
            DirectedRelation(kind, by?.let { groups(participant(after.substring(it.range.last + 1))) }.orEmpty(), groups(subject))
        } else {
            DirectedRelation(kind, groups(subject), groups(participant(after)))
        }
        return RelationSyntax(literal, relation)
    }

    /** Ambiguous or reversed participants cannot establish a strong text link. No contradiction is inferred. */
    fun relationRolesCompatible(source: Fingerprint, answer: Fingerprint): Boolean {
        val syntax = source.relationSyntax ?: return true
        if (syntax.literal == answer.relationSyntax?.literal) return true
        val original = syntax.relation ?: return false
        val revised = answer.relationSyntax?.relation ?: return false
        if (original.actors.isEmpty() || original.targets.isEmpty() || revised.actors.isEmpty() || revised.targets.isEmpty() || original.predicate != revised.predicate) return false
        val actor = original.actors.flatten().toSet()
        val target = original.targets.flatten().toSet()
        val revisedActor = revised.actors.flatten().toSet()
        val revisedTarget = revised.targets.flatten().toSet()
        fun retainedParticipants(expected: List<Set<String>>, observed: List<Set<String>>): Boolean {
            if (expected.size > observed.size) return false
            val counterparts = expected.mapIndexed { index, participant ->
                // A shared suffix such as "Corporation" cannot represent two different participants.
                val distinguishing = participant - expected.filterIndexed { other, _ -> other != index }.flatten().toSet()
                if (distinguishing.isEmpty()) return false
                observed.indices.singleOrNull { observed[it].intersect(distinguishing).isNotEmpty() } ?: return false
            }
            return counterparts.distinct().size == expected.size
        }
        if (!retainedParticipants(original.actors, revised.actors) || !retainedParticipants(original.targets, revised.targets)) return false
        val actorBecameTarget = actor.intersect(revisedTarget) - revisedActor
        val targetBecameActor = target.intersect(revisedActor) - revisedTarget
        return actorBecameTarget.isEmpty() || targetBecameActor.isEmpty()
    }

    /** The same action with its two sides exchanged, e.g. "A acquired B" and "B acquired A". */
    fun rolesReversed(source: Fingerprint, answer: Fingerprint): Boolean {
        val original = source.relationSyntax?.relation ?: return false
        val revised = answer.relationSyntax?.relation ?: return false
        if (original.predicate != revised.predicate) return false
        val actor = original.actors.flatten().toSet()
        val target = original.targets.flatten().toSet()
        val revisedActor = revised.actors.flatten().toSet()
        val revisedTarget = revised.targets.flatten().toSet()
        return (actor.intersect(revisedTarget) - revisedActor).isNotEmpty() && (target.intersect(revisedActor) - revisedTarget).isNotEmpty()
    }

    private fun canonical(token: String): String {
        val plain = token.lowercase(Locale.ROOT).replace('’', '\'')
        aliases[plain]?.let { return it }
        val stem = when {
            plain.length > 5 && plain.endsWith("ies") -> plain.dropLast(3) + "y"
            plain.length > 6 && plain.endsWith("ing") -> plain.dropLast(3)
            plain.length > 5 && plain.endsWith("ed") -> plain.dropLast(2)
            plain.length > 4 && plain.endsWith("s") && !plain.endsWith("ss") -> plain.dropLast(1)
            else -> plain
        }
        return aliases[stem] ?: stem
    }

    private const val RECENT_FINGERPRINTS = 1_536
    private const val RECENT_TEXT_CHARACTERS = 2_000
    private val recent = LinkedHashMap<String, Fingerprint>(64, 0.75f, true)

    /** The final checks read the same sentences several times, so recent results are kept in memory. */
    fun fingerprint(text: String): Fingerprint {
        if (text.length > RECENT_TEXT_CHARACTERS) return analyze(text)
        synchronized(recent) { recent[text]?.let { return it } }
        return analyze(text).also { result ->
            synchronized(recent) {
                recent[text] = result
                while (recent.size > RECENT_FINGERPRINTS) recent.remove(recent.keys.first())
            }
        }
    }

    private fun analyze(text: String): Fingerprint {
        val normalized = Normalizer.normalize(CombinedClaimSemantics.withoutMonthMay(text), Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('’', '\'')
            .replace(preservedOxidants, "preserve beneficial ros")
            .replace(contraction) { match ->
                val auxiliary = when (val stem = match.groupValues[1]) {
                    "ca" -> "can"
                    "wo" -> "will"
                    "sha" -> "shall"
                    else -> stem
                }
                "$auxiliary not"
            }
        val words = word.findAll(normalized).map { canonical(it.value) }.toList()
        val qualifiers = CombinedClaimSemantics.qualifiers(text)
        val numericText = namedNumber.replace(normalized, " ")
        val numericMatches = numeric.findAll(numericText).toList()
        val quantities = numericMatches.map { match ->
            match.value.replace(",", "").replace(" ", "").replace(160.toChar().toString(), "").replace('−', '-')
                .removePrefix("+")
        }.toList()
        return Fingerprint(
            terms = words.filter { it !in stop && it.none(Char::isDigit) }.toSet(),
            numbers = quantities.toSet(),
            orderedNumbers = quantities,
            negative = words.any { it in negatives },
            hedged = words.any { it in hedges },
            restrictions = words.filter { it in restrictions }.toSet() + bound.findAll(normalized).map { it.value.replace(" ", "") },
            ordered = words.filter { it !in stop }.joinToString(" "),
            qualifiers = qualifiers,
            eventActions = CombinedHistoricalEvent.actions(text),
            eventClauses = if (words.any { it in negatives || it in hedges || it in restrictions } || qualifiers.uncertainty.isNotEmpty()) emptyList() else CombinedClaimClauses.spans(text).takeIf { it.size > 1 }?.map { it.comparisonText }.orEmpty(),
            measurements = numericMatches.mapIndexedNotNull { index, match ->
                measurementUnit.find(numericText.substring(match.range.last + 1))?.groupValues?.get(1)?.let { unit ->
                    quantities[index] + ":" + unit.removeSuffix("s")
                }
            },
            assertionBasis = when {
                studyFinding.containsMatchIn(normalized) -> "STUDY_FINDING"
                practiceReport.containsMatchIn(normalized) -> "REPORTED_PRACTICE"
                else -> "UNSPECIFIED"
            },
            relationSyntax = relationSyntax(normalized)
        )
    }

    /** Subject-preserving alignment; never compare contradictory numbers or reversed polarity. */
    fun compatible(source: Fingerprint, answer: Fingerprint): Boolean {
        if (!relationRolesCompatible(source, answer)) return false
        if (CombinedClaimSemantics.lostQualifiers(source.qualifiers, answer.qualifiers).isNotEmpty()) return false
        // Reporting why someone uses an intervention is not a study finding that
        // it achieves that outcome, even when most words are shared.
        if (source.assertionBasis == "REPORTED_PRACTICE" && answer.assertionBasis == "STUDY_FINDING") return false
        if (source.negative != answer.negative) return false
        if (source.hedged && !answer.hedged) return false
        if (source.restrictions != answer.restrictions) return false
        // A bag of numbers loses their associations (12 homes / 14 schools vs the reverse).
        // Ambiguous reorderings remain unresolved instead of silently proving coverage.
        if (source.numbers.isNotEmpty() && source.orderedNumbers != answer.orderedNumbers) return false
        if (source.measurements.isNotEmpty() && source.measurements != answer.measurements) return false
        return true
    }

    fun match(source: Fingerprint, answer: Fingerprint): Match {
        if (!compatible(source, answer)) return Match.NONE
        val overlap = source.terms.intersect(answer.terms).size
        val exact = source.ordered.isNotBlank() &&
            (" " + source.ordered + " " in " " + answer.ordered + " ") &&
            (source.terms.size >= 3 || source.numbers.isNotEmpty())
        if (exact) return Match.EXACT
        if (source.terms.size < 4 || overlap < 3) return Match.NONE
        val recall = overlap.toDouble() / source.terms.size
        val precision = overlap.toDouble() / answer.terms.size.coerceAtLeast(1)
        return when {
            // Keep strong precision while allowing compact paraphrases that omit
            // source filler such as "construction of" without losing the claim.
            overlap >= 5 && recall >= 0.70 && precision >= 0.60 -> Match.PARAPHRASE
            overlap >= 3 && recall >= 0.55 -> Match.POSSIBLE
            else -> Match.NONE
        }
    }

    class Prepared internal constructor(
        val fingerprint: Fingerprint,
        internal val answerClauses: List<Fingerprint>,
        internal val sourceClauses: List<Fingerprint>
    )

    fun prepare(text: String): Prepared {
        val value = fingerprint(text)
        val clauses = CombinedClaimClauses.spans(text).map { fingerprint(it.comparisonText) }
        return Prepared(value, clauses, value.eventClauses.map(::fingerprint).ifEmpty { listOf(value) })
    }

    fun match(source: String, answer: String): Match {
        val sourceFingerprint = fingerprint(source)
        val answerFingerprint = fingerprint(answer)
        val direct = match(sourceFingerprint, answerFingerprint)
        if (direct >= Match.PARAPHRASE && sourceFingerprint.eventClauses.isEmpty()) return direct
        val answerClauses = CombinedClaimClauses.spans(answer).map { fingerprint(it.comparisonText) }
        val sourceClauses = sourceFingerprint.eventClauses.ifEmpty { listOf(source) }.map(::fingerprint)
        val matches = sourceClauses.map { part -> answerClauses.maxOfOrNull { match(part, it) } ?: Match.NONE }
        val aligned = matches.minOrNull() ?: Match.NONE
        return if (sourceFingerprint.eventClauses.isNotEmpty()) aligned else maxOf(direct, aligned)
    }

    /** Same clause-sensitive checks, with extraction shared across pairwise comparisons. */
    fun match(source: Prepared, answer: Prepared): Match {
        val sourceFingerprint = source.fingerprint
        val direct = match(sourceFingerprint, answer.fingerprint)
        if (direct >= Match.PARAPHRASE && sourceFingerprint.eventClauses.isEmpty()) return direct
        // Keep strict number/qualifier checks on each candidate clause. Never compare
        // number sets across a merged sentence or relax date associations globally.
        val matches = source.sourceClauses.map { part -> answer.answerClauses.maxOfOrNull { match(part, it) } ?: Match.NONE }
        // A full-sentence bag of terms can look identical after two event objects swap
        // dates. Once independent clauses exist, every association must survive.
        val aligned = matches.minOrNull() ?: Match.NONE
        return if (sourceFingerprint.eventClauses.isNotEmpty()) aligned else maxOf(direct, aligned)
    }

    /**
     * Flag disputes for the final editor's evidence check. A different number is not by
     * itself a contradiction; the surrounding subject must have substantial overlap.
     */
    fun possibleConflict(first: Fingerprint, second: Fingerprint, clauseFingerprints: MutableMap<String, Fingerprint> = mutableMapOf()): Boolean {
        if (first.eventClauses.isNotEmpty() || second.eventClauses.isNotEmpty()) {
            val differences = CombinedClaimSemantics.applicabilityConflicts(first.qualifiers, second.qualifiers)
            if (differences.any { it in setOf("INTERVENTION_ROUTE_MISMATCH", "POPULATION_MISMATCH", "AGE_GROUP_MISMATCH") }) return false
            val firstParts = first.eventClauses.map { clauseFingerprints.getOrPut(it) { fingerprint(it) } }.ifEmpty { listOf(first) }
            val secondParts = second.eventClauses.map { clauseFingerprints.getOrPut(it) { fingerprint(it) } }.ifEmpty { listOf(second) }
            return firstParts.any { a -> secondParts.any { b -> possibleConflict(a, b, clauseFingerprints) } }
        }
        if (first.eventActions.isNotEmpty() && second.eventActions.isNotEmpty() && first.eventActions.intersect(second.eventActions).isEmpty()) return false
        val sameDatedEvent = first.eventActions.intersect(second.eventActions).isNotEmpty() && (first.numbers + second.numbers).all { it.matches(Regex("[12][0-9]{3}")) }
        if (CombinedClaimSemantics.applicabilityConflicts(first.qualifiers, second.qualifiers).any { it != "TIME_SCOPE_MISMATCH" || !sameDatedEvent }) return false
        if (first.terms.size < 3 || second.terms.size < 3) return false
        val sharedTerms = first.terms.intersect(second.terms)
        val shared = sharedTerms.size
        val overlapRatio = shared.toDouble() / minOf(first.terms.size, second.terms.size)
        val sameTopic = shared >= 3 && (overlapRatio >= 0.72 || (shared >= 4 && overlapRatio >= 0.45) || "reconcile" in sharedTerms)
        if (!sameTopic) return false
        val competingValues = first.numbers.subtract(second.numbers).isNotEmpty() && second.numbers.subtract(first.numbers).isNotEmpty()
        val numberDisagreement = first.numbers.isNotEmpty() && second.numbers.isNotEmpty() && competingValues
        val polarityDisagreement = first.negative != second.negative
        val outcomeDisagreement = setOf(first.qualifiers.outcome, second.qualifiers.outcome).let {
            "POSITIVE_ASSERTION" in it && ("NULL_EFFECT" in it || "INSUFFICIENT_EVIDENCE" in it)
        }
        val causalDisagreement = first.qualifiers.causalStrength != second.qualifiers.causalStrength &&
            "CAUSAL" in setOf(first.qualifiers.causalStrength, second.qualifiers.causalStrength) &&
            setOf(first.qualifiers.causalStrength, second.qualifiers.causalStrength).any { it in setOf("ASSOCIATION", "MECHANISTIC") }
        return numberDisagreement || polarityDisagreement || outcomeDisagreement || causalDisagreement
    }
}

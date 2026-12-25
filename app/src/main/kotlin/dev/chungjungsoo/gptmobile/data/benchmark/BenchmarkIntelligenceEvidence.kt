package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

@Serializable
enum class BenchmarkSemanticStatus { GRADED, UNPARSEABLE, INCOMPLETE, UNKNOWN }

@Serializable
data class BenchmarkIntelligenceQuestion(
    val id: String,
    val familyId: String,
    val domain: String,
    val prompt: String,
    val expected: String
) {
    val contentDigest: String get() = benchmarkHash(listOf(domain, prompt, expected).joinToString("\u0000"))
}

/** Null answers are ungraded. Historical outcome/maps remain unchanged beside this observation. */
@Serializable
data class BenchmarkIntelligenceEvidence(
    val status: BenchmarkSemanticStatus,
    val plannedQuestions: Int,
    val gradedQuestions: Int,
    val correctQuestions: Int?,
    val formatCompliant: Boolean?,
    val parseable: Boolean?,
    val perQuestion: Map<String, Boolean?>,
    val questionDomains: Map<String, String>,
    val questionDigests: Map<String, String>,
    val questionFamilies: Map<String, String>,
    val fixtureVersion: Int,
    val reason: String? = null,
    val policy: String = "intelligence-semantic-evidence-v1",
    /** Versioned diagnostic-only observations; original question grades remain authoritative. */
    val answerObservations: Map<String, BenchmarkQuestionAnswerObservation> = emptyMap()
)

@Serializable
data class BenchmarkQuestionAnswerObservation(
    val semanticValueMatch: Boolean?,
    val originalValueGrade: Boolean?,
    val reason: String?,
    val policy: String = "intelligence-answer-observation-v1"
)

/**
 * Only evaluator-owned, versioned question families establish an allowed unit.
 * Never strip arbitrary text or units from a model answer. Legacy grades and
 * fixture digests are deliberately not changed by this diagnostic.
 */
internal fun benchmarkQuestionAnswerObservation(
    question: BenchmarkIntelligenceQuestion,
    observed: String?,
    originalValueGrade: Boolean?,
    fixtureVersion: Int,
    stringType: Boolean
): BenchmarkQuestionAnswerObservation {
    val typedContract = BenchmarkAnswerContract.forFamily(question.familyId, fixtureVersion).takeIf { fixtureVersion in BenchmarkAnswerContract.LEGACY_VERSION..BenchmarkAnswerContract.VERSION }
    val typedQuantity = typedContract == BenchmarkAnswerContract.FRACTION || typedContract == BenchmarkAnswerContract.KILOGRAMS
    val diagnosticPolicy = if (typedQuantity) "intelligence-answer-observation-v3" else "intelligence-answer-observation-v2"
    fun observation(match: Boolean?, reason: String?) =
        BenchmarkQuestionAnswerObservation(match, originalValueGrade, reason, diagnosticPolicy)

    if (observed == null || originalValueGrade == null) {
        return observation(null, "MISSING_OR_NON_SCALAR_ANSWER")
    }
    if (originalValueGrade) {
        return observation(true, "UNEXPECTED_JSON_TYPE".takeUnless { stringType })
    }
    val expected = question.expected
    if (typedContract == BenchmarkAnswerContract.JA_NEIN || typedContract == BenchmarkAnswerContract.SIM_NAO) {
        val (match, reason) = benchmarkMultilingualEnumDiagnostic(typedContract.choices.toList(), expected, observed)
        return BenchmarkQuestionAnswerObservation(match, originalValueGrade, reason, "intelligence-answer-observation-v5-multilingual")
    }
    // A whole owned box label provides a diagnostic interpretation, never a historical regrade.
    if (question.familyId == "logic-6" && fixtureVersion in 4..BenchmarkAnswerContract.VERSION && expected in setOf("A", "B", "C")) {
        val label = Regex("(?i)(?:box[ \t]+)?([ABC])\\.?").matchEntire(observed.trim())?.groupValues?.get(1)
        return BenchmarkQuestionAnswerObservation(
            label?.equals(expected, ignoreCase = true) ?: false,
            originalValueGrade,
            if (label?.equals(expected, ignoreCase = true) == true) "BOX_LABEL_REPRESENTATION_MISMATCH" else "INCORRECT_OR_AMBIGUOUS_BOX_LABEL",
            "intelligence-answer-observation-v4-box-label"
        )
    }
    if (typedQuantity && typedContract != null) {
        benchmarkTypedQuantityDiagnostic(typedContract, expected, observed)?.let { (match, reason) ->
            return observation(match, reason)
        }
    }
    val numeric = Regex("[+-]?[0-9]{1,32}(?:\\.[0-9]{1,32})?")
    val quantity = Regex("([+-]?[0-9]{1,32}(?:\\.[0-9]{1,32})?)(?:\\s+([a-zA-Z]{1,24})|\\s*(°))")
    val knownUnit = if (fixtureVersion in 4..BenchmarkAnswerContract.VERSION) {
        when (question.familyId) {
            "math-1" -> "credits".takeIf { "credits" in question.prompt }
            "planning-1", "planning-6" -> "minutes".takeIf { "minutes" in question.prompt }
            "knowledge-4" -> "degrees".takeIf { "Euclidean triangle, in degrees" in question.prompt }
            "grounded-reasoning-6" -> "units".takeIf { "currently accepted quantity" in question.prompt && "units" in question.prompt }
            else -> null
        }
    } else {
        null
    }
    val value = observed.trim()
    if (numeric.matches(expected) && numeric.matches(value)) {
        val same = expected.toBigDecimal().compareTo(value.toBigDecimal()) == 0
        return observation(same, if (same) "NUMERIC_REPRESENTATION_MISMATCH" else "INCORRECT_VALUE")
    }
    if (numeric.matches(expected)) {
        val withUnit = quantity.matchEntire(value)
        if (withUnit != null) {
            val unit = if (withUnit.groupValues[3] == "°") "degrees" else withUnit.groupValues[2]
            val same = expected.toBigDecimal().compareTo(withUnit.groupValues[1].toBigDecimal()) == 0
            return when {
                knownUnit == null -> observation(null, "UNQUALIFIED_UNIT")
                !unit.equals(knownUnit, ignoreCase = true) && !unit.equals(knownUnit.removeSuffix("s"), ignoreCase = true) -> observation(false, "INCORRECT_UNIT")
                !same -> observation(false, "INCORRECT_VALUE")
                else -> observation(true, "UNEXPECTED_UNIT")
            }
        }
    }
    return observation(false, "VALUE_OR_FORMAT_MISMATCH")
}

/** Diagnostic-only equivalence; never repair the model answer or change its strict grade. */
private fun benchmarkTypedQuantityDiagnostic(
    contract: BenchmarkAnswerContract,
    expected: String,
    observed: String
): Pair<Boolean?, String>? {
    if (contract != BenchmarkAnswerContract.FRACTION && contract != BenchmarkAnswerContract.KILOGRAMS) return null
    if (observed.length > 128) return false to "VALUE_OR_FORMAT_MISMATCH"
    val value = observed.trim()
    return when (contract) {
        BenchmarkAnswerContract.FRACTION -> {
            val fraction = Regex("""([+-]?[0-9]{1,32})[ \t]*/[ \t]*([+-]?[0-9]{1,32})""")
            val wanted = fraction.matchEntire(expected) ?: return null to "UNQUALIFIED_FRACTION_CONTRACT"
            val actual = fraction.matchEntire(value) ?: return false to "VALUE_OR_FORMAT_MISMATCH"
            val wantedDenominator = wanted.groupValues[2].toBigInteger()
            val actualDenominator = actual.groupValues[2].toBigInteger()
            if (wantedDenominator.signum() == 0) return null to "UNQUALIFIED_FRACTION_CONTRACT"
            if (actualDenominator.signum() == 0) return false to "INVALID_FRACTION"
            val same = wanted.groupValues[1].toBigInteger() * actualDenominator == actual.groupValues[1].toBigInteger() * wantedDenominator
            same to if (same) "FRACTION_REPRESENTATION_MISMATCH" else "INCORRECT_VALUE"
        }
        BenchmarkAnswerContract.KILOGRAMS -> {
            val numeric = """[+-]?[0-9]{1,32}(?:\.[0-9]{1,32})?"""
            val quantity = Regex("($numeric)[ \\t]*([A-Za-z]{1,24})")
            val wanted = quantity.matchEntire(expected) ?: return null to "UNQUALIFIED_QUANTITY_CONTRACT"
            if (!wanted.groupValues[2].equals("kg", ignoreCase = true)) return null to "UNQUALIFIED_QUANTITY_CONTRACT"
            if (Regex(numeric).matches(value)) return null to "MISSING_REQUIRED_UNIT"
            val actual = quantity.matchEntire(value) ?: return false to "VALUE_OR_FORMAT_MISMATCH"
            // A different unit cannot establish semantic quantity equivalence without an owned conversion contract.
            if (!actual.groupValues[2].equals("kg", ignoreCase = true)) return null to "UNQUALIFIED_UNIT"
            val same = wanted.groupValues[1].toBigDecimal().compareTo(actual.groupValues[1].toBigDecimal()) == 0
            same to if (same) "QUANTITY_REPRESENTATION_MISMATCH" else "INCORRECT_VALUE"
        }
        else -> null
    }
}

@Serializable
data class BenchmarkIntelligenceSummary(
    val plannedQuestions: Int,
    val gradedQuestions: Int,
    val correctQuestions: Int?,
    val unknownQuestions: Int,
    val accuracyPercent: Double?,
    val domains: Map<String, Double>,
    val domainGradedQuestions: Map<String, Int>,
    val formatPassed: Int,
    val formatObserved: Int,
    val parseableCases: Int,
    val parseabilityObserved: Int,
    val uniqueQuestions: Int,
    val uniqueQuestionFamilies: Int,
    val complete: Boolean,
    val fixtureVersions: Set<Int>,
    val policy: String = "intelligence-semantic-summary-v1"
)

internal fun benchmarkIntelligenceQuestions(test: BenchmarkCase, version: Int): List<BenchmarkIntelligenceQuestion> {
    if (test.intelligenceQuestions.isNotEmpty()) return test.intelligenceQuestions
    if (test.category != IntelligenceBenchmark.CATEGORY) return emptyList()
    if (!test.id.startsWith("intelligence-batch-")) return listOf(BenchmarkIntelligenceQuestion("v$version:${test.id}", test.id, test.workload, test.prompt, test.expected.orEmpty()))
    val expected = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(test.expected.orEmpty()) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return emptyList()
    return expected.map { (domain, value) ->
        BenchmarkIntelligenceQuestion("v$version:${test.id}:$domain", "${test.id}:$domain", domain, test.prompt.substringBefore("\nReturn only"), (value as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty())
    }
}

internal fun benchmarkIntelligenceEvidence(test: BenchmarkCase, raw: String?, complete: Boolean, fixtureVersion: Int = test.fixtureSetVersion ?: IntelligenceBenchmark.VERSION): BenchmarkIntelligenceEvidence? {
    val questions = benchmarkIntelligenceQuestions(test, fixtureVersion)
    if (questions.isEmpty()) return null
    val batch = test.id.startsWith("intelligence-batch-")
    val grade = if (raw != null && batch) IntelligenceBenchmark.evaluateBatch(test, raw, fixtureVersion) else null
    val objectAnswer = if (raw != null && batch) {
        val trimmed = raw.trim()
        val fenced = Regex("\\A```(?:json)?[ \\t]*\\r?\\n([\\s\\S]*?)\\r?\\n```\\z", RegexOption.IGNORE_CASE).matchEntire(trimmed)?.groupValues?.get(1)
        runCatching { kotlinx.serialization.json.Json.parseToJsonElement(fenced ?: trimmed) as? kotlinx.serialization.json.JsonObject }.getOrNull()
    } else {
        null
    }
    val parseable = if (batch) grade?.parseable else raw?.isNotBlank()
    val format = if (batch) grade?.formatCompliant else raw?.let { it.isNotBlank() && '\n' !in it.trim() && !it.trim().startsWith("Answer:", true) }
    val preliminaryStatus = when {
        raw == null -> BenchmarkSemanticStatus.UNKNOWN
        !complete -> BenchmarkSemanticStatus.INCOMPLETE
        parseable != true -> BenchmarkSemanticStatus.UNPARSEABLE
        else -> BenchmarkSemanticStatus.GRADED
    }
    val answers = questions.associate { question ->
        question.id to if (preliminaryStatus == BenchmarkSemanticStatus.GRADED) {
            if (batch) grade?.answers?.get(question.domain)?.takeIf { objectAnswer?.get(question.domain) is kotlinx.serialization.json.JsonPrimitive } else IntelligenceBenchmark.matches(test, raw.orEmpty())
        } else {
            null
        }
    }
    val graded = answers.values.count { it != null }
    val status = if (preliminaryStatus == BenchmarkSemanticStatus.GRADED && graded < questions.size) BenchmarkSemanticStatus.INCOMPLETE else preliminaryStatus
    return BenchmarkIntelligenceEvidence(
        status, questions.size, graded, answers.values.count { it == true }.takeIf { graded > 0 }, format, parseable, answers,
        questions.associate { it.id to it.domain }, questions.associate { it.id to it.contentDigest }, questions.associate { it.id to it.familyId }, fixtureVersion,
        reason = when (status) {
            BenchmarkSemanticStatus.UNKNOWN -> "RAW_ANSWER_OR_PARSEABILITY_NOT_RECORDED"
            BenchmarkSemanticStatus.UNPARSEABLE -> "MALFORMED_OUTPUT_SEMANTICS_UNGRADED"
            BenchmarkSemanticStatus.INCOMPLETE -> if (complete) "MISSING_OR_NON_SCALAR_ANSWERS_UNGRADED" else "EXECUTION_DID_NOT_COMPLETE"
            BenchmarkSemanticStatus.GRADED -> null
        },
        answerObservations = if (preliminaryStatus == BenchmarkSemanticStatus.GRADED) {
            questions.associate { question ->
                val primitive = objectAnswer?.get(question.domain) as? kotlinx.serialization.json.JsonPrimitive
                question.id to benchmarkQuestionAnswerObservation(
                    question,
                    if (batch) primitive?.content else raw,
                    answers[question.id],
                    fixtureVersion,
                    !batch ||
                        if (fixtureVersion in BenchmarkAnswerContract.LEGACY_VERSION..BenchmarkAnswerContract.VERSION && primitive != null) {
                            BenchmarkAnswerContract.forFamily(question.familyId, fixtureVersion).expectedJson(question.expected).isString == primitive.isString
                        } else {
                            primitive?.isString == true
                        }
                )
            }
        } else {
            emptyMap()
        }
    )
}

/** Interpret retained evidence without changing old grades, hashes, answers, or identifiers. */
internal fun benchmarkIntelligenceEvidence(run: BenchmarkRun): List<BenchmarkIntelligenceEvidence> {
    val plan = benchmarkSuiteForRun(run).filter { it.category == IntelligenceBenchmark.CATEGORY }
    return plan.mapNotNull { test ->
        val sample = run.samples.singleOrNull { it.testId == test.id }
        val version = test.fixtureSetVersion ?: sample?.intelligenceFixtureVersion ?: if (run.suiteVersion >= 7) 3 else 2
        sample?.intelligenceSemantics?.let { return@mapNotNull it }
        val raw = sample?.canonicalAnswer ?: sample?.preview?.takeIf { it.isNotEmpty() && sample.outputCharacters == it.length && !sample.answerTruncated }
        val retained = raw?.takeIf { sample?.answerLength?.let { length -> length == it.length } != false && sample?.answerHash?.let { hash -> hash == benchmarkHash(it) } != false }
        val evidence = benchmarkIntelligenceEvidence(test, retained, sample?.completed == true, version) ?: return@mapNotNull null
        if (retained != null || sample == null || !sample.completed) return@mapNotNull evidence
        // A stored parseability observation may authenticate explicit historical
        // per-domain grades. A map of false values alone cannot prove parsing.
        if (sample.intelligenceParseable == true && sample.intelligenceAnswers.isNotEmpty()) {
            val answers = evidence.questionDomains.mapValues { (_, domain) -> sample.intelligenceAnswers[domain] }
            evidence.copy(status = BenchmarkSemanticStatus.GRADED, gradedQuestions = answers.values.count { it != null }, correctQuestions = answers.values.count { it == true }, perQuestion = answers, parseable = true, formatCompliant = sample.intelligenceFormatCompliant, reason = null)
        } else if (!test.id.startsWith("intelligence-batch-")) {
            evidence.copy(status = BenchmarkSemanticStatus.GRADED, gradedQuestions = 1, correctQuestions = if (sample.outcome == BenchmarkOutcome.PASSED) 1 else 0, perQuestion = evidence.perQuestion.mapValues { sample.outcome == BenchmarkOutcome.PASSED }, reason = "RETAINED_INDIVIDUAL_FIXTURE_GRADE")
        } else {
            evidence.copy(status = if (sample.intelligenceParseable == false) BenchmarkSemanticStatus.UNPARSEABLE else BenchmarkSemanticStatus.UNKNOWN, parseable = sample.intelligenceParseable, formatCompliant = sample.intelligenceFormatCompliant, reason = if (sample.intelligenceParseable == false) "MALFORMED_OUTPUT_SEMANTICS_UNGRADED" else evidence.reason)
        }
    }
}

internal fun benchmarkIntelligenceSummary(run: BenchmarkRun): BenchmarkIntelligenceSummary {
    val evidence = benchmarkIntelligenceEvidence(run)
    val planned = evidence.sumOf { it.plannedQuestions }
    val graded = evidence.sumOf { it.gradedQuestions }
    val correct = evidence.sumOf { it.correctQuestions ?: 0 }.takeIf { graded > 0 }
    val domains = evidence.flatMap { it.questionDomains.values }.distinct()
    val domainQuestions = domains.associateWith { domain -> evidence.flatMap { item -> item.perQuestion.filterKeys { item.questionDomains[it] == domain }.values } }
    val complete = planned > 0 && planned == graded
    return BenchmarkIntelligenceSummary(
        planned, graded, correct, planned - graded, if (complete) 100.0 * requireNotNull(correct) / planned else null,
        domainQuestions.mapNotNull { (domain, answers) -> if (answers.isNotEmpty() && answers.all { it != null }) domain to (100.0 * answers.count { it == true } / answers.size) else null }.toMap(),
        domainQuestions.mapValues { (_, answers) -> answers.count { it != null } },
        evidence.count { it.formatCompliant == true }, evidence.count { it.formatCompliant != null }, evidence.count { it.parseable == true }, evidence.count { it.parseable != null },
        evidence.flatMap { it.questionDigests.values }.distinct().size, evidence.flatMap { it.questionFamilies.values }.distinct().size, complete, evidence.map { it.fixtureVersion }.toSet()
    )
}

internal fun benchmarkIntelligenceScore(run: BenchmarkRun): IntelligenceScore {
    val summary = benchmarkIntelligenceSummary(run)
    return IntelligenceScore(summary.accuracyPercent, summary.gradedQuestions, summary.plannedQuestions, summary.domains, version = summary.fixtureVersions.singleOrNull() ?: 0, provisional = run.mode == BenchmarkMode.QUICK || !summary.complete, questionsPerDomain = if (summary.domains.isNotEmpty()) summary.plannedQuestions / summary.domainGradedQuestions.size else 0, uniqueQuestions = summary.uniqueQuestions)
}

@Serializable
data class BenchmarkDiagnosticScenarioSummary(val passed: Int, val graded: Int, val planned: Int, val passPercent: Double?, val population: String = "non-intelligence diagnostic scenarios; not per-question intelligence accuracy")

internal fun benchmarkDiagnosticScenarioSummary(run: BenchmarkRun): BenchmarkDiagnosticScenarioSummary {
    val plan = benchmarkSuiteForRun(run).filter { it.category !in setOf(IntelligenceBenchmark.CATEGORY, "speed", "performance") }
    val results = plan.mapNotNull { test -> run.samples.singleOrNull { it.testId == test.id }?.takeIf { it.completed } }
    val passed = results.count { it.outcome == BenchmarkOutcome.PASSED }
    return BenchmarkDiagnosticScenarioSummary(passed, results.size, plan.size, if (results.isNotEmpty()) 100.0 * passed / results.size else null)
}

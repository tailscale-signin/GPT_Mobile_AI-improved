package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntelligenceBenchmarkTest {
    private fun answers(): List<BenchmarkSample> = IntelligenceBenchmark.suite.map { test ->
        BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.PASSED, workload = test.workload)
    }

    @Test fun versionedAnswerObservationsSeparateKnownUnitsFromIncorrectValuesAndPreserveGrades() {
        val questions = BenchmarkIntelligenceFixtures.questions(2)
        val math = questions.single { it.familyId == "math-1" }
        val planning = questions.single { it.familyId == "planning-6" }
        val other = questions.single { it.familyId == "planning-5" }
        val credits = benchmarkQuestionAnswerObservation(math, math.expected + " credits", false, 4, true)
        assertEquals(true, credits.semanticValueMatch)
        assertEquals(false, credits.originalValueGrade)
        assertEquals("UNEXPECTED_UNIT", credits.reason)
        val minutes = benchmarkQuestionAnswerObservation(planning, planning.expected + " minutes", false, 4, true)
        assertEquals(true, minutes.semanticValueMatch)
        assertEquals("UNEXPECTED_UNIT", minutes.reason)
        val wrongUnit = benchmarkQuestionAnswerObservation(planning, planning.expected + " kilograms", false, 4, true)
        assertEquals(false, wrongUnit.semanticValueMatch)
        assertEquals("INCORRECT_UNIT", wrongUnit.reason)
        val wrongValue = benchmarkQuestionAnswerObservation(planning, "999 minutes", false, 4, true)
        assertEquals(false, wrongValue.semanticValueMatch)
        assertEquals("INCORRECT_VALUE", wrongValue.reason)
        val unknownUnit = benchmarkQuestionAnswerObservation(other, other.expected + " minutes", false, 4, true)
        assertEquals(null, unknownUnit.semanticValueMatch)
        assertEquals("UNQUALIFIED_UNIT", unknownUnit.reason)
        val legacy = benchmarkQuestionAnswerObservation(planning, planning.expected + " minutes", false, 3, true)
        assertEquals(null, legacy.semanticValueMatch)
        val test = BenchmarkIntelligenceFixtures.batches(2).single { item -> item.intelligenceQuestions.any { it.id == math.id } }
        val original = requireNotNull(test.expected)
        val answer = original.replace("\"Math\":\"${math.expected}\"", "\"Math\":\"${math.expected} credits\"")
        val evidence = requireNotNull(benchmarkIntelligenceEvidence(test, answer, true, 4))
        assertEquals(false, evidence.perQuestion[math.id])
        assertEquals(true, evidence.answerObservations[math.id]?.semanticValueMatch)
        assertEquals("UNEXPECTED_UNIT", evidence.answerObservations[math.id]?.reason)
    }

    @Test fun capturedDegreeAndGroundedQuantityAnswersKeepTheirStrictFailures() {
        val expectedForms = mapOf(
            "knowledge-4" to listOf("180°", "180 °", "180 degrees"),
            "grounded-reasoning-6" to listOf("20 units", "20 unit")
        )
        val cases = BenchmarkIntelligenceFixtures.individual(2).associateBy { it.intelligenceQuestions.single().familyId }
        for ((family, forms) in expectedForms) {
            val test = cases.getValue(family)
            val question = test.intelligenceQuestions.single()
            for (form in forms) {
                val evidence = requireNotNull(benchmarkIntelligenceEvidence(test, form, true, 4))
                val observation = evidence.answerObservations.getValue(question.id)
                assertEquals(false, evidence.perQuestion[question.id])
                assertEquals(true, observation.semanticValueMatch)
                assertEquals("UNEXPECTED_UNIT", observation.reason)
                assertEquals("intelligence-answer-observation-v2", observation.policy)
            }
        }
        val knowledge = cases.getValue("knowledge-4").intelligenceQuestions.single()
        val grounded = cases.getValue("grounded-reasoning-6").intelligenceQuestions.single()
        val math = cases.getValue("math-4").intelligenceQuestions.single()
        assertEquals("INCORRECT_VALUE", benchmarkQuestionAnswerObservation(knowledge, "179°", false, 4, true).reason)
        assertEquals("INCORRECT_UNIT", benchmarkQuestionAnswerObservation(grounded, "20°", false, 4, true).reason)
        assertEquals(false, benchmarkQuestionAnswerObservation(math, "11", false, 4, true).semanticValueMatch)
        assertEquals(null, benchmarkQuestionAnswerObservation(knowledge, "180°", false, 3, true).semanticValueMatch)
    }

    @Test
    fun exactRetainedNpuAnswersRecover17UnderOriginalKeyAnd18WithAmbiguityPolicy() {
        val input = checkNotNull(javaClass.getResourceAsStream("/benchmark/npu-intelligence-v2-retained.json")).bufferedReader().use { it.readText() }
        val rows = kotlinx.serialization.json.Json.parseToJsonElement(input) as kotlinx.serialization.json.JsonArray
        val original = linkedMapOf<String, Int>()
        var corrected = 0
        rows.forEach { element ->
            val row = element as kotlinx.serialization.json.JsonObject
            val id = (row.getValue("testId") as kotlinx.serialization.json.JsonPrimitive).content
            val answer = (row.getValue("preview") as kotlinx.serialization.json.JsonPrimitive).content
            assertEquals((row.getValue("outputCharacters") as kotlinx.serialization.json.JsonPrimitive).content.toInt(), answer.length)
            val test = IntelligenceBenchmark.batches.single { it.id == id }
            val oldKey = IntelligenceBenchmark.evaluateBatch(test, answer)
            assertTrue(oldKey.parseable)
            assertFalse(oldKey.formatCompliant)
            oldKey.answers.forEach { (domain, correct) -> original[domain] = original.getOrDefault(domain, 0) + if (correct) 1 else 0 }
            corrected += IntelligenceBenchmark.evaluateBatch(test, answer, 2).answers.values.count { it }
        }
        assertEquals(listOf(0, 5, 5, 0, 1, 6), original.values.toList())
        assertEquals(17, original.values.sum())
        assertEquals(18, corrected)
    }

    @Test
    fun balancedDomainsUseAbsoluteAccuracyWithoutSpeedWeighting() {
        val samples = answers().mapIndexed { index, sample -> if (index < 3) sample.copy(outcome = BenchmarkOutcome.FAILED) else sample }
        val score = IntelligenceBenchmark.score(samples)
        assertEquals(36, score.answered)
        assertEquals(6, score.domains.size)
        assertEquals(50.0, score.domains.getValue("Math"), .0001)
        assertEquals(100.0 * 33 / 36, score.score!!, .0001)
        assertEquals(score, IntelligenceBenchmark.score(samples.map { it.copy(durationMs = 999999, outputTokens = 1) }))
    }

    @Test
    fun missingOrFailedInfrastructureNeverProducesAFalselyCompleteScore() {
        val complete = answers()
        assertNull(IntelligenceBenchmark.score(complete.dropLast(1)).score)
        assertNull(IntelligenceBenchmark.score(complete.dropLast(1) + complete.last().copy(outcome = BenchmarkOutcome.ERROR)).score)
        assertNull(IntelligenceBenchmark.score(complete + complete.first()).score)
        assertEquals(35, IntelligenceBenchmark.score(complete.dropLast(1)).answered)
        assertEquals(0.0, IntelligenceBenchmark.score(complete.map { it.copy(outcome = BenchmarkOutcome.FAILED) }).score!!, .0001)
    }

    @Test
    fun answerCheckerAllowsLabelsButRejectsExplanationsAndSubstringGuesses() {
        assertTrue(IntelligenceBenchmark.matches("Answer: mercury.", "Mercury"))
        assertTrue(IntelligenceBenchmark.matches(" 138 ", "138"))
        assertFalse(IntelligenceBenchmark.matches("Not 138, it is 140", "138"))
        assertFalse(IntelligenceBenchmark.matches("YES or NO", "NO"))
        assertFalse(IntelligenceBenchmark.matches("Answer: 138\nAnother answer: 140", "138"))
    }

    @Test
    fun uniqueCompactFixturesHaveSixQuestionsPerDomain() {
        val suite = IntelligenceBenchmark.suite
        assertEquals(36, suite.map { it.id }.toSet().size)
        assertTrue(suite.groupBy { it.workload }.values.all { it.size == 6 })
        assertTrue(suite.all { it.prompt.toByteArray().size < 700 && !it.expected.isNullOrBlank() })
        assertEquals(6, benchmarkSuite(BenchmarkMode.FULL).count { it.category == IntelligenceBenchmark.CATEGORY })
        assertEquals(6, benchmarkSuite(BenchmarkMode.AGENT).count { it.category == IntelligenceBenchmark.CATEGORY })
        assertEquals(1, benchmarkSuite(BenchmarkMode.QUICK).count { it.category == IntelligenceBenchmark.CATEGORY })
    }
    private fun batchAnswers(): List<BenchmarkSample> = IntelligenceBenchmark.batches.map { test ->
        BenchmarkSample(test.id, test.label, test.category, BenchmarkOutcome.PASSED, workload = test.workload, intelligenceAnswers = IntelligenceBenchmark.gradeBatch(test, test.expected!!))
    }

    @Test
    fun fullKeepsAll36QuestionsAndQuickSamplesEveryDomainOnce() {
        val full = IntelligenceBenchmark.scoreBatches(batchAnswers(), false)
        assertEquals(36, full.answered)
        assertEquals(36, full.planned)
        assertEquals(100.0, full.score!!, .0001)
        assertFalse(full.provisional)
        val quick = IntelligenceBenchmark.scoreBatches(batchAnswers().take(1), true)
        assertEquals(6, quick.answered)
        assertEquals(6, quick.domains.size)
        assertTrue(quick.provisional)
        assertNull(IntelligenceBenchmark.scoreBatches(batchAnswers().dropLast(1), false).score)
        assertNull(IntelligenceBenchmark.scoreBatches(batchAnswers() + batchAnswers().first(), false).score)
    }

    @Test
    fun batchGradingGivesPartialCreditAndRejectsMalformedOrMissingAnswers() {
        val test = IntelligenceBenchmark.batches.first()
        val grades = IntelligenceBenchmark.gradeBatch(test, test.expected!!.replace("138", "999"))
        assertEquals(5, grades.values.count { it })
        assertTrue(IntelligenceBenchmark.gradeBatch(test, "not json").values.none { it })
        assertTrue(IntelligenceBenchmark.gradeBatch(test, "{}").values.none { it })
        val bad = batchAnswers().mapIndexed { index, sample -> if (index == 0) sample.copy(intelligenceAnswers = grades, outcome = BenchmarkOutcome.FAILED) else sample }
        assertEquals(100.0 * 35 / 36, IntelligenceBenchmark.scoreBatches(bad, false).score!!, .0001)
    }

    @Test
    fun fencedObjectKeepsSemanticCreditAndFailsRawFormatOnly() {
        val test = IntelligenceBenchmark.batches.first()
        val grade = IntelligenceBenchmark.evaluateBatch(test, "```json\n${test.expected}\n```")
        assertTrue(grade.parseable)
        assertFalse(grade.formatCompliant)
        assertEquals(6, grade.answers.values.count { it })
        assertTrue(IntelligenceBenchmark.evaluateBatch(test, test.expected!!).formatCompliant)
        for (answer in listOf("prefix ${test.expected}", "${test.expected} ${test.expected}", "```json\n${test.expected}\n```\nextra", "```json\n{}")) {
            assertFalse(IntelligenceBenchmark.evaluateBatch(test, answer).parseable)
        }
    }

    @Test
    fun historicalAmbiguityIsExplicitAndNewFixtureHasOneSolution() {
        assertEquals(listOf("B", "C"), IntelligenceBenchmark.validCoinLocations(legacy = true))
        assertEquals(listOf("C"), IntelligenceBenchmark.validCoinLocations(legacy = false))
        val test = IntelligenceBenchmark.batches.last()
        val answer = test.expected!!.replace("\"Logic\":\"C\"", "\"Logic\":\"B\"")
        assertFalse(IntelligenceBenchmark.evaluateBatch(test, answer).answers.getValue("Logic"))
        val historical = IntelligenceBenchmark.evaluateBatch(test, answer, fixtureVersion = 2)
        assertTrue(historical.answers.getValue("Logic"))
        assertTrue(historical.correction!!.contains("denominator retained"))
    }

    @Test
    fun finalSchemaContainsOnlyShapeAndNeverExpectedAnswers() {
        val schema = IntelligenceBenchmark.responseSchemaJson
        assertTrue(schema.contains("additionalProperties"))
        assertFalse(schema.contains("138"))
        assertFalse(schema.contains("oxygen"))
        assertFalse(schema.contains("enum"))
    }
}

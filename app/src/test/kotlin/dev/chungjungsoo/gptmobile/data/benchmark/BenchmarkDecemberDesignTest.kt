package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkDecemberDesignTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun records(): List<JsonObject> = requireNotNull(javaClass.getResourceAsStream("/benchmark/intelligence-failures-2026-12-11.json")).bufferedReader().use {
        val root = Json.parseToJsonElement(it.readText()).jsonObject
        assertEquals("9efb54304e36e81d6291e08305c4ae9635f7e89feef7e7c79db75423dd6ba759", root.getValue("sourceExportSha256").jsonPrimitive.content)
        (root.getValue("records") as JsonArray).map { record -> record.jsonObject }
    }

    @Test fun allTwentyObservedFailuresRetainOriginalGradeAndSeparateNewInterpretation() {
        val records = records()
        assertEquals(20, records.size)
        assertEquals(2, records.count { it.getValue("warmup").jsonPrimitive.boolean })
        assertEquals(20, records.map { it.getValue("recordId") }.distinct().size)
        var completedStrictFailures = 0
        var realQuestionErrors = 0
        for (record in records) {
            val test = json.decodeFromJsonElement<BenchmarkCase>(record.getValue("fixture"))
            val answer = record.getValue("answer").jsonPrimitive.content
            val validation = json.decodeFromJsonElement<BenchmarkValidationResult>(record.getValue("originalValidation"))
            assertEquals("FAILED", record.getValue("originalOutcome").jsonPrimitive.content)
            assertFalse(validation.gradePassed)
            assertEquals(17, record.getValue("suiteVersion").jsonPrimitive.int)
            assertEquals(record.getValue("answerHash").jsonPrimitive.content, benchmarkHash(answer))
            when (record.getValue("diagnosticInterpretation").jsonPrimitive.content) {
                "STRICT_FAILURE_WITH_VERIFIED_WORKFLOW" -> {
                    val assessment = json.decodeFromJsonElement<BenchmarkToolAssessment>(record.getValue("originalToolAssessment"))
                    val receipts = json.decodeFromJsonElement<List<BenchmarkFixtureCallReceipt>>(record.getValue("fixtureCallReceipts"))
                    val dimensions = benchmarkToolDimensions(assessment, receipts, validation.factualCorrect)
                    assertEquals(true, dimensions.schemaValid)
                    assertEquals(true, dimensions.issuedValuesCorrect)
                    assertEquals(false, dimensions.selectedToolCorrect)
                    assertEquals(true, dimensions.verifiedExecution)
                    assertEquals(false, dimensions.minimalPath)
                    assertEquals(false, assessment.strictContractPassed)
                    completedStrictFailures++
                }
                "WORD_FORMS_SUPPORTED_BY_NEW_RUBRIC" -> {
                    assertFalse(validBenchmarkSpeedAnswer(test, answer))
                    val current = test.copy(validatorVersion = BENCHMARK_RAIN_ASSERTION_VALIDATOR)
                    assertTrue(validBenchmarkSpeedAnswer(current, answer))
                    assertNull(benchmarkValidation(current, answer, answer, null, true, null).factualCorrect)
                }
                "LENGTH_FAILURE_REMAINS" -> {
                    assertFalse(validBenchmarkSpeedAnswer(test.copy(validatorVersion = BENCHMARK_RAIN_ASSERTION_VALIDATOR), answer))
                    assertTrue(benchmarkFinalRepairInstruction("LENGTH", validation).contains("${validation.observedWordCount} words"))
                }
                "SEMANTIC_BOX_LABEL_MATCH_HISTORICAL_STRICT_FAILURE" -> {
                    assertFalse(IntelligenceBenchmark.matches(test, answer))
                    val observation = benchmarkQuestionAnswerObservation(test.intelligenceQuestions.single(), answer, false, 5, true)
                    assertEquals(true, observation.semanticValueMatch)
                    assertEquals(false, observation.originalValueGrade)
                }
                "INCORRECT_REQUESTED_TARGET_REMAINS" -> {
                    val grade = IntelligenceBenchmark.evaluateBatch(test, answer, 5)
                    val original = json.decodeFromJsonElement<Map<String, Boolean>>(record.getValue("originalIntelligenceAnswers"))
                    assertEquals(original, grade.answers)
                    realQuestionErrors += grade.answers.values.count { !it }
                }
                "PUBLIC_FIELD_NAME_IS_NOT_ITS_VALUE" -> {
                    assertEquals("FINAL_PARCEL_CODE", answer)
                    assertEquals(false, validation.factualCorrect)
                    assertEquals(true, validation.toolExecutionSuccessful)
                }
                else -> error("Unmapped preserved failure")
            }
        }
        assertEquals(10, completedStrictFailures)
        assertEquals(5, realQuestionErrors)
    }

    @Test fun revisedBoxContractAndRainControlsNeverRewriteHistoricalSuites() {
        val question = BenchmarkIntelligenceFixtures.individual(0).single { it.id == "intelligence-logic-6" }
        val old = question.withTypedIntelligenceFields(5)
        val current = question.withTypedIntelligenceFields(6)
        assertEquals(5, old.fixtureSetVersion)
        assertEquals(6, current.fixtureSetVersion)
        assertTrue(current.prompt.endsWith("Return exactly one uppercase letter: A, B, or C."))
        assertFalse(IntelligenceBenchmark.matches(current, "Box C"))
        assertTrue(IntelligenceBenchmark.matches(current, "C"))
        val rain = BenchmarkCase("rain", "Rain", "speed", "Write 180 to 220 words about rain.", validatorVersion = BENCHMARK_RAIN_ASSERTION_VALIDATOR)
        val valid = "Evaporation moves water upward. Vapor condenses. Clouds develop. Precipitation returns water. " + "water ".repeat(180)
        assertTrue(validBenchmarkSpeedAnswer(rain, valid))
        val denial = valid.replace("Evaporation moves water upward", "Evaporation does not occur")
        assertFalse(validBenchmarkSpeedAnswer(rain, denial))
        assertEquals(listOf("DENIED_EVAPORATION"), benchmarkRainContradictions(rain, denial))
        assertEquals(false, benchmarkValidation(rain, denial, denial, null, false, null).factualCorrect)
        assertTrue(benchmarkRainContradictions(rain, valid + " Condensation does not occur until vapor cools.").isEmpty())
    }

    @Test fun exactPublicValueIsAssistedEvidenceAndNeverAnExpectedKeyInjection() {
        val original = BenchmarkSample("single", "Single", "tools", BenchmarkOutcome.FAILED, canonicalAnswer = "FINAL_PARCEL_CODE")
        val sources = listOf(BenchmarkPublicScalar("receipt-digest", "FINAL_PARCEL_CODE", "PUBLIC-7"))
        val assisted = requireNotNull(benchmarkEvidenceAssistedOutcome("FINAL_PARCEL_CODE", requireNotNull(original.canonicalAnswer), sources, true, true, true))
        assertTrue(assisted.deliveredAnswerMatches)
        assertTrue(assisted.correctedFormat)
        assertEquals(benchmarkHash("PUBLIC-7"), assisted.correctedAnswerDigest)
        assertEquals(BenchmarkOutcome.FAILED, original.outcome)
        assertEquals("PUBLIC_SCALAR_MISSING", benchmarkEvidenceAssistedOutcome("FINAL_PARCEL_CODE", "anything", emptyList(), true, true, true)?.failureCode)
        assertEquals("PUBLIC_SCALAR_CONFLICT", benchmarkEvidenceAssistedOutcome("FINAL_PARCEL_CODE", "anything", sources + BenchmarkPublicScalar("other", "FINAL_PARCEL_CODE", "OTHER"), true, true, true)?.failureCode)
        assertEquals("PUBLIC_SCALAR_WORKFLOW_UNVERIFIED", benchmarkEvidenceAssistedOutcome("FINAL_PARCEL_CODE", "PUBLIC-7", sources, false, true, true)?.failureCode)
        val absent = benchmarkToolDimensions(BenchmarkToolAssessment(null, null, null, null, null, null, null, null, 0, 0, 0), emptyList())
        assertNull(absent.schemaValid)
        assertNull(absent.issuedValuesCorrect)
    }

    @Test fun oneRepairUsesMeasuredFeedbackAndRecordsAnUnchangedFailedAnswer() = runBlocking {
        val source = "Evaporation condensation clouds precipitation " + "water ".repeat(146)
        val test = BenchmarkCase("length", "Length", "speed", "Write 180 to 220 words about rain.", validatorVersion = BENCHMARK_RAIN_ASSERTION_VALIDATOR)
        val validation = benchmarkValidation(test, source, source, null, false, null)
        val original = BenchmarkSample("length", "Length", "speed", BenchmarkOutcome.FAILED, terminalReceived = true, finishReason = "stop", canonicalAnswer = source, validation = validation)
        var requests = 0
        var clock = 0L
        val repair = benchmarkRepairFinalAnswer(test, original, "", false, 10_000, { turns, tools ->
            requests++
            assertTrue(tools.isEmpty())
            val instruction = turns.last().userMessage.content
            assertTrue(instruction.contains("150 words"))
            assertTrue(instruction.contains("Aim for 200 words"))
            assertTrue(instruction.contains("at least 30 useful words"))
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
                    assertTrue(tools.isEmpty())
                    emit(ProviderEvent.TextDelta(source))
                    emit(ProviderEvent.Completed)
                }
            }
        }, { clock++ })
        assertEquals(1, requests)
        assertEquals("FAILED", repair?.outcome)
        assertEquals("NO_PROGRESS_UNCHANGED_ANSWER", repair?.failureCode)
        assertEquals(false, repair?.answerChanged)
        assertEquals(BenchmarkOutcome.FAILED, original.outcome)
    }
}

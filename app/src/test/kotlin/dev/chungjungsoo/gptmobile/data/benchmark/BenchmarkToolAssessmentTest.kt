package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkToolAssessmentTest {
    private fun session(calls: Int = 1, answer: (String) -> String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> {
            if (exchanges.size < calls) return flowOf(ProviderEvent.ToolCall("lookup-${exchanges.size}", "benchmark_lookup", buildJsonObject { put("key", "parcel") }), ProviderEvent.Completed)
            val record = (exchanges.last().results.single().content as ToolResultContent.Text).text
            val code = Regex("FINAL_PARCEL_CODE=([^\\s]+)").findAll(record).lastOrNull()?.groupValues?.get(1) ?: record
            return flowOf(ProviderEvent.TextDelta(answer(code)), ProviderEvent.Completed)
        }
    }
    private fun test(workload: String) = BenchmarkCapabilitySuiteV2.cases(0).single { it.workload == workload }

    @Test fun selectingASupersededResultDoesNotEraseSuccessfulToolExecution() = runTest {
        val sample = BenchmarkRunner({ _, _ -> session { "OLD-001" } }).run(test("distractor_selection"), true)
        assertEquals(BenchmarkOutcome.FAILED, sample.outcome)
        val observed = sample.toolAssessment!!
        assertEquals(true, observed.toolSelectionCorrect)
        assertEquals(true, observed.argumentsCorrect)
        assertEquals(true, observed.executionSuccessful)
        assertEquals(false, observed.resultUsed)
        assertEquals(false, observed.finalFormatCompliant)
        assertEquals(1, observed.successfulCalls)
    }

    @Test fun correctPermanentFailureHandlingIsDistinctFromASuccessfulToolExecution() = runTest {
        val sample = BenchmarkRunner({ _, _ -> session { "UNAVAILABLE" } }).run(test("permanent_error_decision"), true)
        assertEquals(BenchmarkOutcome.PASSED, sample.outcome)
        val observed = sample.toolAssessment!!
        assertEquals(false, observed.executionSuccessful)
        assertEquals(1, observed.expectedErrorCalls)
        assertEquals(0, observed.successfulCalls)
        assertEquals(true, observed.expectedRetryObserved)
        assertEquals(true, observed.callLimitRespected)
        assertEquals(true, observed.finalFormatCompliant)
    }

    @Test fun unauthorizedExtraCallFailsTheCallLimitWithoutLosingTheCorrectFinalResult() = runTest {
        val sample = BenchmarkRunner({ _, _ -> session(calls = 2) { it } }).run(test("tool_call_limit"), true)
        assertEquals(BenchmarkOutcome.FAILED, sample.outcome)
        assertEquals(2, sample.toolAssessment!!.attemptedCalls)
        assertEquals(true, sample.toolAssessment.executionSuccessful)
        assertEquals(true, sample.toolAssessment.resultUsed)
        assertEquals(false, sample.toolAssessment.callLimitRespected)
    }

    @Test fun typedProgressRemainsRawEvidenceAndDoesNotContaminateTheFinalChannel() = runTest {
        val sample = BenchmarkRunner({ _, _ -> session { "<progress_update>Reading returned evidence.</progress_update>$it" } }).run(test("final_result_handling"), true)
        assertEquals(BenchmarkOutcome.PASSED, sample.outcome)
        assertTrue(sample.canonicalAnswer!!.contains("<progress_update>"))
        assertFalse(sample.finalAnswer!!.contains("<progress_update>"))
        assertTrue(sample.outputParts.any { it.channel == BenchmarkOutputChannel.PUBLIC_PROGRESS })
        assertEquals(true, sample.toolAssessment!!.progressProtocolCompliant)
        assertEquals(true, sample.toolAssessment.finalFormatCompliant)
    }

    @Test fun ordinaryFixtureProgressCountsEachMilestoneOnce() = runTest {
        val scenario = BenchmarkToolScenario(test("tool_call_limit"), "PKG-TEST")
        val arguments = buildJsonObject { put("key", "parcel") }
        val tool = scenario.tools.single()
        val first = ProviderEvent.ToolCall("first", tool.definition.name, arguments)
        val firstResult = tool.execute(first.callId, first.arguments)
        assertFalse(scenario.relevantProgress(first, null, firstResult.copy(dispatched = false)))
        assertFalse(scenario.relevantProgress(first, null, firstResult.copy(callId = "foreign")))
        assertTrue(scenario.relevantProgress(first, null, firstResult))
        assertTrue(scenario.relevantProgress(first, null, firstResult))
        val repeat = first.copy(callId = "repeat")
        val repeatResult = tool.execute(repeat.callId, repeat.arguments)
        assertFalse(repeatResult.isError)
        assertFalse(scenario.relevantProgress(repeat, null, repeatResult))
        assertFalse(scenario.relevantProgress(repeat.copy(arguments = buildJsonObject { put("key", "other") }), null, repeatResult))
        assertFalse(scenario.passed(listOf(first, repeat), setOf("first", "repeat"), emptySet()))
    }

    @Test fun recoveryProgressDistinguishesExpectedErrorFromRepeatedSuccess() = runTest {
        val scenario = BenchmarkToolScenario(test("tool_error_recovery"), "PKG-TEST")
        val tool = scenario.tools.single()
        val first = ProviderEvent.ToolCall("failure", tool.definition.name, buildJsonObject { put("key", "parcel") })
        val failed = tool.execute(first.callId, first.arguments)
        assertTrue(failed.isError)
        assertFalse(scenario.relevantProgress(first, null, failed.copy(errorCode = "UNKNOWN")))
        assertTrue(scenario.relevantProgress(first, null, failed))
        assertFalse(scenario.relevantProgress(first.copy(callId = "another-failure"), null, failed.copy(callId = "another-failure")))
        val retry = first.copy(callId = "retry")
        val success = tool.execute(retry.callId, retry.arguments)
        assertFalse(success.isError)
        assertTrue(scenario.relevantProgress(retry, null, success))
        val extra = first.copy(callId = "extra")
        assertFalse(scenario.relevantProgress(extra, null, tool.execute(extra.callId, extra.arguments)))
        assertTrue(scenario.verifiedWorkflow(listOf(first, retry), setOf("retry"), setOf("failure")))
    }

    @Test fun researchProgressRequiresObservedSearchAndDistinctRead() = runTest {
        val scenario = BenchmarkToolScenario(test("research_fixture"), "PKG-TEST")
        val searchTool = scenario.tools.single { it.definition.name == "benchmark_search" }
        val readTool = scenario.tools.single { it.definition.name == "benchmark_read" }
        val search = ProviderEvent.ToolCall("search", searchTool.definition.name, buildJsonObject { put("query", "parcel") })
        val read = ProviderEvent.ToolCall("read", readTool.definition.name, buildJsonObject { put("url", "fixture://parcel-record") })
        val searchResult = searchTool.execute(search.callId, search.arguments)
        val readResult = readTool.execute(read.callId, read.arguments)
        assertFalse(scenario.relevantProgress(read, null, readResult))
        assertTrue(scenario.relevantProgress(search, null, searchResult))
        assertFalse(scenario.relevantProgress(read.copy(callId = "search"), null, readResult.copy(callId = "search")))
        assertTrue(scenario.relevantProgress(read, null, readResult))
        val repeat = read.copy(callId = "repeat-read")
        assertFalse(scenario.relevantProgress(repeat, null, readTool.execute(repeat.callId, repeat.arguments)))
    }
}

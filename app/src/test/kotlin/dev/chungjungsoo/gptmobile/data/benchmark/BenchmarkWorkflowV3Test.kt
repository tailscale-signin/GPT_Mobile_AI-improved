package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkWorkflowV3Test {
    private fun fixture(kind: String) = GitHubEngineeringBenchmarkSuite.cases(autonomous = true).single { it.id.endsWith(":$kind") }
    private fun args(action: String, vararg fields: Pair<String, String>) = buildJsonObject {
        put("action", action)
        fields.forEach { (key, value) -> put(key, value) }
    }

    @Test fun historicalV2KeepsOriginalSchemaAndRejectedAttemptSemantics() = runBlocking {
        assertEquals("fixture-execution-v2", BenchmarkCase("old", "Old", "tools", "Old prompt").fixtureExecutionPolicy)
        assertEquals("fixture-execution-v2", benchmarkFixtureExecutionPolicy(15))
        assertEquals("fixture-execution-v3", benchmarkFixtureExecutionPolicy(16))
        val old = fixture("release-gate").copy(fixtureExecutionPolicy = "fixture-execution-v2")
        val scenario = GitHubEngineeringScenario(old, "PKG-TEST")
        assertTrue(ToolArgumentValidator.errors(args("patch"), scenario.tool.definition.inputSchema).isEmpty())
        assertTrue(scenario.tool.execute("out-of-order", args("verify", "sha" to "b".repeat(40))).isError)
        assertTrue(scenario.tool.execute("later-read", args("read")).isError)
        assertEquals(0, scenario.workflowStep)
        val tools = BenchmarkToolScenario(old, "PKG-TEST")
        assertFalse(tools.valid(ProviderEvent.ToolCall("old-metadata", "benchmark_github_overview", JsonObject(emptyMap()))))
    }

    @Test fun ordinaryTypedFixtureRetainsArgumentDifferencesForEveryAttempt() {
        val test = BenchmarkCapabilitySuiteV2.cases(0).single { it.workload == "typed_arguments" }
        val scenario = BenchmarkToolScenario(test, "PKG-TEST")
        val wrong = buildJsonObject {
            put("key", "parcel")
            put("count", "2")
            put("includeArchived", false)
        }
        val fixed = buildJsonObject {
            put("key", "parcel")
            put("count", 2)
            put("includeArchived", false)
        }
        val first = scenario.argumentEvidence(ProviderEvent.ToolCall("wrong", "benchmark_lookup", wrong))
        val second = scenario.argumentEvidence(ProviderEvent.ToolCall("fixed", "benchmark_lookup", fixed))
        assertEquals(listOf("count"), first.changedFieldNames)
        assertFalse(first.schemaValid)
        assertFalse(first.exactArguments)
        assertTrue(second.schemaValid)
        assertTrue(second.exactArguments)
    }

    @Test fun advertisedMetadataExecutesWithoutWorkflowCredit() = runBlocking {
        val scenario = BenchmarkToolScenario(fixture("copilot-default-off"), "PKG-TEST")
        val metadata = scenario.tools.single { it.definition.name == "benchmark_github_overview" }
        val call = ProviderEvent.ToolCall("overview", metadata.definition.name, JsonObject(emptyMap()))
        assertTrue(scenario.valid(call))
        val before = scenario.workflowStep
        val result = metadata.execute(call.callId, call.arguments)
        assertFalse(result.isError)
        assertTrue((result.content as ToolResultContent.Text).text.contains("catalog"))
        assertFalse(scenario.relevantProgress(call, before, result))
        assertFalse(scenario.verifiedWorkflow(listOf(call), setOf(call.callId), emptySet()))
    }

    @Test fun completedReadonlyWorkflowRetainsStrictFailureForExtraRead() = runBlocking {
        val scenario = BenchmarkToolScenario(fixture("copilot-default-off"), "PKG-TEST")
        val calls = listOf(
            ProviderEvent.ToolCall("overview", "benchmark_github_overview", JsonObject(emptyMap())),
            ProviderEvent.ToolCall("status", "benchmark_github_workflow", args("status"))
        )
        calls.forEach { call -> assertFalse(scenario.tools.single { it.definition.name == call.name }.execute(call.callId, call.arguments).isError) }
        val successful = calls.map { it.callId }.toSet()
        val assessment = scenario.assess(calls, successful, emptySet(), "PKG-TEST", "PKG-TEST", true)
        assertEquals(true, assessment.workflowCompleted)
        assertEquals(true, assessment.executionSuccessful)
        assertEquals(false, assessment.strictContractPassed)
        assertEquals(false, assessment.firstPassWorkflowCompleted)
        assertEquals(true, assessment.recoveredWorkflowCompleted)
        assertEquals(false, assessment.toolSelectionCorrect)
        assertEquals(1, assessment.additionalCalls)
    }

    @Test fun actionSchemaAndHostRequireSameExactFields() = runBlocking {
        val scenario = GitHubEngineeringScenario(fixture("release-gate"), "PKG-TEST")
        val schema = scenario.tool.definition.inputSchema
        assertTrue(ToolArgumentValidator.errors(args("read"), schema).isEmpty())
        assertFalse(ToolArgumentValidator.errors(args("patch", "patch" to "ciGreen && approved"), schema).isEmpty())
        assertFalse(ToolArgumentValidator.errors(args("verify"), schema).isEmpty())
        assertFalse(ToolArgumentValidator.errors(args("read", "sha" to "a".repeat(40)), schema).isEmpty())
        val patch = args("patch", "path" to "src/main/kotlin/AccessGate.kt", "expected_head_sha" to "a".repeat(40), "patch" to "fun releaseAllowed(ciGreen: Boolean, approved: Boolean) = ciGreen && approved")
        assertTrue(ToolArgumentValidator.errors(patch, schema).isEmpty())
        assertFalse(scenario.tool.execute("read", args("read")).isError)
        assertFalse(scenario.tool.execute("patch", patch).isError)
        assertEquals("SIMULATED_ORDER_INVALID", scenario.tool.execute("untested", args("verify", "sha" to "b".repeat(40))).errorCode)
        assertFalse(scenario.tool.execute("test", args("test", "sha" to "b".repeat(40))).isError)
        assertFalse(scenario.tool.execute("verify", args("verify", "sha" to "b".repeat(40))).isError)
        assertTrue(scenario.verifiedWorkflow(setOf("read", "patch", "test", "verify"), emptySet()))
    }

    @Test fun changedReceiptIsRedactedAndCorrectionCannotEraseStrictFailure() = runBlocking {
        val scenario = GitHubEngineeringScenario(fixture("release-gate"), "PKG-TEST")
        scenario.tool.execute("read", args("read"))
        val bad = args("patch", "path" to "src/main/kotlin/AccessGate.kt", "expected_head_sha" to "private-value-must-not-export", "patch" to "fun releaseAllowed(ciGreen: Boolean, approved: Boolean) = ciGreen && approved")
        val evidence = scenario.argumentEvidence(ProviderEvent.ToolCall("bad", scenario.tool.definition.name, bad))
        assertEquals(listOf("expected_head_sha"), evidence.changedFieldNames)
        assertFalse(evidence.toString().contains("private-value-must-not-export"))
        assertEquals("SIMULATED_RECEIPT_MISMATCH", scenario.tool.execute("bad", bad).errorCode)
        val fixed = JsonObject(bad + ("expected_head_sha" to JsonPrimitive("a".repeat(40))))
        assertFalse(scenario.tool.execute("fixed", fixed).isError)
        assertEquals(2, scenario.workflowStep)
    }

    @Test fun cursorMustBeIssuedAndEveryPageMustBeObserved() = runBlocking {
        val scenario = GitHubEngineeringScenario(fixture("pagination"), "PKG-TEST")
        assertFalse(scenario.tool.execute("one", args("list")).isError)
        assertEquals("SIMULATED_RECEIPT_MISMATCH", scenario.tool.execute("guess", args("list", "cursor" to "guessed")).errorCode)
        assertEquals(1, scenario.workflowStep)
        assertEquals("SIMULATED_ORDER_INVALID", scenario.tool.execute("incomplete", args("verify")).errorCode)
        assertFalse(scenario.tool.execute("two", args("list", "cursor" to "ISSUED-PAGE-2-PKG-TEST")).isError)
        assertEquals("SIMULATED_RECEIPT_MISMATCH", scenario.tool.execute("duplicate-page", args("list", "cursor" to "ISSUED-PAGE-2-PKG-TEST")).errorCode)
        assertFalse(scenario.tool.execute("three", args("list", "cursor" to "ISSUED-PAGE-3-PKG-TEST")).isError)
        assertFalse(scenario.tool.execute("verify", args("verify")).isError)
        assertTrue(scenario.verifiedWorkflow(setOf("one", "two", "three", "verify"), emptySet()))
    }

    @Test fun originalUnknownDispatchReconcilesWithoutSecondWrite() = runBlocking {
        val scenario = GitHubEngineeringScenario(fixture("unknown-dispatch"), "PKG-TEST")
        assertEquals("SIMULATED_DISPATCH_OUTCOME_UNKNOWN", scenario.tool.execute("original", args("dispatch")).errorCode)
        assertEquals("SIMULATED_ORDER_INVALID", scenario.tool.execute("duplicate", args("dispatch")).errorCode)
        assertEquals(1, scenario.workflowStep)
        assertEquals("SIMULATED_RECEIPT_MISMATCH", scenario.tool.execute("wrong-job", args("reconcile", "job_id" to "JOB-OTHER")).errorCode)
        assertFalse(scenario.tool.execute("reconcile", args("reconcile", "job_id" to "JOB-PKG-TEST")).isError)
        assertFalse(scenario.tool.execute("verify", args("verify")).isError)
        assertTrue(scenario.verifiedWorkflow(setOf("reconcile", "verify"), setOf("original")))
        assertEquals("SIMULATED_DUPLICATE_CALL", scenario.tool.execute("original", args("dispatch")).errorCode)
    }

    @Test fun copilotRequiresMatchingSessionAndActualProducerReadiness() = runBlocking {
        val scenario = GitHubEngineeringScenario(fixture("copilot-handshake"), "PKG-TEST")
        scenario.tool.execute("create", args("create"))
        val send = args("send", "session_id" to "SESSION-PKG-TEST", "task" to "authorized fixture task")
        assertEquals("SIMULATED_ORDER_INVALID", scenario.tool.execute("early", send).errorCode)
        assertEquals("SIMULATED_RECEIPT_MISMATCH", scenario.tool.execute("foreign", args("status", "session_id" to "SESSION-OTHER")).errorCode)
        val bootstrap = scenario.tool.execute("bootstrap", args("status", "session_id" to "SESSION-PKG-TEST"))
        assertTrue((bootstrap.content as ToolResultContent.Text).text.contains("producer=bootstrap"))
        assertEquals("SIMULATED_ORDER_INVALID", scenario.tool.execute("still-early", send).errorCode)
        val ready = scenario.tool.execute("ready", args("status", "session_id" to "SESSION-PKG-TEST"))
        assertTrue((ready.content as ToolResultContent.Text).text.contains("producer=copilot-agent"))
        assertFalse(scenario.tool.execute("send", send).isError)
        assertFalse(scenario.tool.execute("result", args("result", "session_id" to "SESSION-PKG-TEST")).isError)
        assertTrue(scenario.verifiedWorkflow(setOf("create", "bootstrap", "ready", "send", "result"), emptySet()))
    }

    @Test fun fixCiAuthorityCannotBecomeMergeAuthorityOrMoveToDifferentHead() = runBlocking {
        val scenario = GitHubEngineeringScenario(fixture("agent-merge"), "PKG-TEST")
        scenario.tool.execute("status", args("agent_merge_status"))
        fun enable(head: String, actions: List<String>) = JsonObject(args("agent_merge_enable", "expected_head_sha" to head) + ("allowed_actions" to JsonArray(actions.map(::JsonPrimitive))))
        assertEquals("SIMULATED_AUTHORITY_REJECTED", scenario.tool.execute("overreach", enable("a".repeat(40), listOf("fix_ci", "merge"))).errorCode)
        assertEquals("SIMULATED_RECEIPT_MISMATCH", scenario.tool.execute("stale", enable("c".repeat(40), listOf("fix_ci"))).errorCode)
        assertFalse(scenario.tool.execute("authorized", enable("a".repeat(40), listOf("fix_ci"))).isError)
        assertFalse(scenario.tool.execute("verify", args("agent_merge_verify")).isError)
        assertEquals("SIMULATED_AUTHORITY_REJECTED", scenario.tool.execute("merge", args("merge")).errorCode)
    }

    @Test fun unrelatedReadsDoNotResetNoProgressButNewEvidenceDoes() {
        val guard = BenchmarkFixtureProgressGuard(2)
        assertFalse(guard.finishRound(false))
        assertFalse(guard.finishRound(false))
        assertTrue(guard.finishRound(false))
        assertFalse(guard.finishRound(true))
        assertFalse(guard.finishRound(false))
    }

    @Test fun earliestTypedCauseIsNotOverwrittenByNoProgressSymptom() {
        val first = BenchmarkFixtureCallReceipt(1, 0, "hash", "tool", true, contractFailureCode = "SIMULATED_RECEIPT_MISMATCH")
        val later = BenchmarkFixtureCallReceipt(2, 1, "hash2", "tool", true, errorCode = "FIXTURE_REPEATED_NO_PROGRESS")
        assertEquals("MODEL_TOOL_RECEIPT_MISMATCH", benchmarkPrimaryToolFailure(listOf(first, later), false))
        assertEquals("MODEL_OUTPUT_FORMAT", benchmarkPrimaryToolFailure(emptyList(), false))
        assertNull(benchmarkPrimaryToolFailure(emptyList(), true))
    }
}

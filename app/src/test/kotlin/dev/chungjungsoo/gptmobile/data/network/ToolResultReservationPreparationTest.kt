package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.PreparedTurnPlan
import dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope
import dev.chungjungsoo.gptmobile.data.context.PromptBudgets
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.ServingTokenMeasurement
import dev.chungjungsoo.gptmobile.data.context.UsefulOutputBudget
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultReservationPreparationTest {
    private val runtime = RuntimeFingerprint("profile", "route", "credential", "model", "model", "runtime", "template", "allocation")
    private val capacity = CapacitySnapshot(runtime, 4096)

    @Test fun finalSerializedEnvelopeReservesTheNextResultWithoutChargingCurrentReplayTwice() {
        val root = payload(2300)
        val reserve = modelToolResultReserve(root, 640, true, "primary")
        val prepared = prepareModelOutput(root, "OPENAI", 1024, capacity, CapacityAdmissionObservation(capacity), 512, toolResultReserveTokens = reserve)
        val wire = prepared.root.toString()
        val measured = RequestAdmission.estimate(wire)
        val budget = PromptBudgets.capture(wire, measured, prepared.allowance.tokens, 4096, runtime.templateRevision, toolResultReserveTokens = prepared.toolResultReserveTokens)
        val admitted = RequestAdmission.prepare(wire, "primary", capacity, measured, prepared.allowance.tokens, "policy", promptBudget = budget)
        assertEquals(640L, reserve)
        assertEquals(root["messages"], prepared.root["messages"])
        assertTrue(prepared.allowance.tokens in 512 until 1024)
        assertEquals(prepared.allowance.tokens, prepared.root.getValue("max_tokens").jsonPrimitive.long)
        assertEquals(measured.promptTokens, budget.components.sumOf { it.tokens })
        assertTrue(budget.components.single { it.name == "tool_results" }.tokens > 0)
        assertEquals(measured.uncertaintyTokens + 640, admitted.receipt.safetyTokens)
        assertTrue(admitted.receipt.promptTokens + admitted.receipt.safetyTokens + admitted.receipt.outputTokens!! <= 4096)
        assertEquals(wire, admitted.dispatchPayload(runtime, "policy"))
    }

    @Test fun aToolRequestThatWouldConsumeItsNextResultHeadroomIsRejectedBeforeDispatch() {
        val root = payload(2600)
        // This envelope fits the old prompt/output-only gate.
        assertEquals(512L, prepareModelOutput(root, "OPENAI", 512, capacity, CapacityAdmissionObservation(capacity), 512).allowance.tokens)
        val failure = assertThrows(RequestCapacityException::class.java) {
            prepareModelOutput(root, "OPENAI", 512, capacity, CapacityAdmissionObservation(capacity), 512, toolResultReserveTokens = modelToolResultReserve(root, 640, true, "primary"))
        }
        assertEquals(640L, failure.budget?.toolResultReserveTokens)
        assertEquals(root, payload(2600))
    }

    @Test fun synthesisDisabledToolsAndPrivateReadingReleaseOnlyTheFutureReservation() {
        val root = payload(2300)
        val noTools = JsonObject(root - "tools")
        assertEquals(0L, modelToolResultReserve(noTools, 640, true, "primary"))
        assertEquals(0L, modelToolResultReserve(root, 640, false, "primary"))
        assertEquals(0L, modelToolResultReserve(root, 640, true, "synthesis"))
        assertEquals(0L, modelToolResultReserve(root, 640, true, "primary", preparedToolCount = 1, privateSavedPageRead = true))
        assertEquals(0L, modelToolResultReserve(JsonObject(root + ("tool_choice" to JsonPrimitive("none"))), 640, true, "primary", preparedToolCount = 1))
        assertEquals(640L, modelToolResultReserve(noTools, 640, true, "primary", preparedToolCount = 1))
        assertEquals(128L, modelToolResultReserve(root, 0, true, "primary"))
        assertEquals(8192L, modelToolResultReserve(root, 8192, true, "primary"))
        val google = Json.parseToJsonElement("""{"tools":[{"functionDeclarations":[{"name":"read_source"}]}],"toolConfig":{"functionCallingConfig":{"mode":"NONE"}}}""") as JsonObject
        assertEquals(0L, modelToolResultReserve(google, 640, true, "primary"))
        assertTrue(RequestAdmission.estimate(noTools.toString()).promptTokens > 2000) // Existing replay remains measured.
    }

    @Test fun protectedPromptToolsAndUsefulOutputUseTheSameEffectiveOpportunity() {
        val scope = PreparedTurnScope(PreparedTurnPlan("a".repeat(64), "b".repeat(64), 1, 1))
        val root = JsonObject(payload(2600) - "tools")
        val preparedTools = scope.forRequest("primary")?.advertisedTools ?: 0
        val reserve = modelToolResultReserve(root, 640, true, "primary", preparedTools)
        val minimum = UsefulOutputBudget.minimum("primary", 512, null, reserve > 0, false)
        assertEquals(512L, minimum)
        val failure = assertThrows(RequestCapacityException::class.java) {
            prepareModelOutput(root, "CUSTOM", 512, capacity, CapacityAdmissionObservation(capacity), minimum, toolResultReserveTokens = reserve)
        }
        assertEquals(640L, failure.budget?.toolResultReserveTokens)

        val closed = JsonObject(root + ("tool_choice" to JsonPrimitive("none")))
        val inactive = listOf(
            modelToolResultReserve(closed, 640, true, "primary", preparedTools),
            modelToolResultReserve(root, 640, false, "primary", preparedTools),
            modelToolResultReserve(root, 640, true, "primary", preparedTools, privateSavedPageRead = true),
            modelToolResultReserve(root, 640, true, "synthesis", scope.forRequest("synthesis")?.advertisedTools ?: 0),
            modelToolResultReserve(root, 640, true, "github-review", scope.forRequest("github-review")?.advertisedTools ?: 0)
        )
        inactive.forEach { released ->
            assertEquals(0L, released)
            assertEquals(1L, UsefulOutputBudget.minimum("primary", 512, null, released > 0, false))
            assertEquals(512L, prepareModelOutput(closed, "CUSTOM", 512, capacity, CapacityAdmissionObservation(capacity), 1, toolResultReserveTokens = released).allowance.tokens)
        }
    }

    @Test fun servingTokenizerAndFinalCapIdentityRemainAuthoritativeWithAResultReservation() = runBlocking {
        val root = payload(2300)
        val counted = mutableListOf<String>()
        val (prepared, proof) = prepareMeasuredModelOutput(root, "LLAMA", 2048, capacity, CapacityAdmissionObservation(capacity), 512, { error("Serving-tokenizer proof must win") }, toolResultReserveTokens = 640) { candidate ->
            counted += candidate
            ServingTokenMeasurement(researchHash(candidate), "a".repeat(64), runtime, 2000)
        }
        val wire = prepared.root.toString()
        val measured = requireNotNull(proof).forRequest(wire, runtime)
        val budget = PromptBudgets.capture(wire, measured, prepared.allowance.tokens, 4096, runtime.templateRevision, toolResultReserveTokens = prepared.toolResultReserveTokens)
        val admitted = RequestAdmission.prepare(wire, "primary", capacity, measured, prepared.allowance.tokens, "policy", promptBudget = budget, servingTokenMeasurement = proof)
        assertEquals(956L, prepared.allowance.tokens)
        assertEquals(2, counted.size)
        assertEquals(wire, counted.last())
        assertEquals(proof, admitted.receipt.servingTokenMeasurement)
        assertEquals(640L, admitted.receipt.promptBudget?.toolResultReserveTokens)
        assertFalse(admitted.receipt.tokenEstimateCalibration?.applied == true)
    }

    companion object {
        internal fun payload(tokens: Int): JsonObject {
            fun build(text: String) = Json.parseToJsonElement(
                """{"model":"model","messages":[{"role":"user","content":${JsonPrimitive(text)}},{"role":"assistant","tool_calls":[{"id":"old-read","type":"function","function":{"name":"read_source","arguments":"{}"}}]},{"role":"tool","tool_call_id":"old-read","content":"Previously delivered immutable source."}],"tools":[{"type":"function","function":{"name":"read_source","parameters":{"type":"object","properties":{}}}}],"max_tokens":1024}"""
            ) as JsonObject
            val text = "代码🙂 code = \\\"quoted\\\";\n".repeat(40)
            val remaining = tokens * 3 - build(text).toString().toByteArray(Charsets.UTF_8).size
            require(remaining >= 0)
            return build(text + "a".repeat(remaining))
        }
    }
}

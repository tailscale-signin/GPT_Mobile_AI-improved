package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RequestMeasurement
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.TokenMeasurementKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveAdmissionTest {
    private val route = RuntimeFingerprint("fixture", "route", "revision", "model", "model", "runtime", "template", "allocation")

    @Test
    fun compactOnlyOptionalSchemaDocumentationAtBothDiagnosticCeilings() {
        for ((window, prompt, reserve, output) in listOf(listOf(7284, 5750, 910, 384), listOf(8192, 6123, 1024, 768))) {
            val capacity = CapacitySnapshot(route, window.toLong())
            val template = """{"messages":[{"role":"system","content":"Keep permissions"},{"role":"user","content":"Keep requirements"}],"tools":[{"type":"function","function":{"name":"lookup","parameters":{"type":"object","properties":{"query":{"type":"string","description":""}},"required":["query"]}}}],"max_tokens":$output}"""
            val payload = template.replace("\"description\":\"\"", "\"description\":\"" + "x".repeat(prompt * 3 - template.length) + "\"")
            val root = Json.parseToJsonElement(payload) as kotlinx.serialization.json.JsonObject
            assertEquals(prompt.toLong(), RequestAdmission.estimate(root.toString()).promptTokens)
            for (snapshot in listOf(capacity, capacity.copy(contextTokens = 16384L, inputTokens = window.toLong()))) {
                val result = prepareModelOutput(root, "OPENAI", output.toLong(), snapshot, CapacityAdmissionObservation(snapshot), output.toLong(), toolResultReserveTokens = reserve.toLong())
                assertTrue(result.schemaDocumentationCompacted)
                assertEquals(Json.parseToJsonElement(template.replace(",\"description\":\"\"", "")), result.root)
                assertEquals(reserve.toLong(), result.toolResultReserveTokens)
                val required = Json.parseToJsonElement(template.replace("Keep requirements", "x".repeat(prompt * 3))) as kotlinx.serialization.json.JsonObject
                val rejection = runCatching {
                    prepareModelOutput(required, "OPENAI", output.toLong(), snapshot, CapacityAdmissionObservation(snapshot), output.toLong(), toolResultReserveTokens = reserve.toLong())
                }.exceptionOrNull()
                assertTrue(rejection is RequestCapacityException)
            }
        }
    }

    @Test fun exactSearchAdmissionPreservesItsAnswerAndChargesTheFutureToolOnlyOnce() {
        val root = Json.parseToJsonElement(
            """{"messages":[{"role":"system","content":"Retain this authority."},{"role":"user","content":"Keep this request."},{"role":"tool","tool_call_id":"call","content":"sha=abc, source=result-1"}],"tools":[{"name":"read","parameters":{"description":"optional","type":"object","required":["path"],"properties":{"path":{"type":"string"}}}}],"max_tokens":768}"""
        ).jsonObject
        val capacity = CapacitySnapshot(route, 8273)
        val counted = mutableListOf<String>()
        val prepared = prepareModelOutput(
            root,
            "OPENAI",
            768,
            capacity,
            CapacityAdmissionObservation(capacity),
            768,
            estimate = { payload ->
                counted += payload
                RequestMeasurement(if ("optional" in payload) 6146 else 4935, 1536, TokenMeasurementKind.UTF8_ESTIMATE)
            },
            toolResultReserveTokens = 1034
        )
        assertEquals(listOf(root.toString(), prepared.root.toString()), counted)
        assertEquals(768L, prepared.allowance.tokens)
        assertEquals(root["messages"], prepared.root["messages"])
        assertTrue("required" in prepared.root.toString())
        val oversized = RequestMeasurement(6146, 1536, TokenMeasurementKind.UTF8_ESTIMATE)
        for ((inputLimit, deficit) in listOf(null to 1211, 8273L to 443)) {
            val failure = assertThrows(RequestCapacityException::class.java) {
                resolveOutputAllowance(root.toString(), 768, capacity.copy(inputTokens = inputLimit), measured = oversized, minimumTokens = 768, toolResultReserveTokens = 1034)
            }
            assertTrue(failure.message.orEmpty(), failure.message.orEmpty().contains("by $deficit tokens"))
            assertEquals(2570L, failure.safetyTokens)
            assertEquals(8273L, failure.capacityTokens)
        }
    }

    @Test fun openRouterFinalAnswerFitsReportedSearchBudgetWithoutDroppingAnyMessage() {
        // Match #4041 using the actual UTF-8 estimator and serialized component sizes.
        fun sized(template: String, tokens: Int): String = template.replace("@", "x".repeat(tokens * 3 - template.length + 1))
        val system = sized("""{"role":"system","content":"@Keep authority."}""", 4584)
        val request = sized("""{"role":"user","content":"Read the source and report the result.@"}""", 31)
        val call = sized("""{"role":"assistant","tool_calls":[{"id":"source","type":"function","function":{"name":"lookup","arguments":"{}"}}],"content":"@"}""", 70)
        val result = sized("""{"role":"tool","tool_call_id":"source","content":"Saved evidence.@"}""", 1110)
        val tools = sized("""[{"type":"function","function":{"name":"lookup","description":"@","parameters":{"type":"object","properties":{}}}}]""", 249)
        val payload = sized("""{"model":"model","messages":[$system,$request,$call,$result],"tools":$tools,"max_tokens":768,"stop":["@"]}""", 6146)
        val root = Json.parseToJsonElement(payload).jsonObject
        val capacity = CapacitySnapshot(route, 8273)
        val failure = assertThrows(RequestCapacityException::class.java) {
            prepareModelOutput(root, "OPENROUTER", 768, capacity, CapacityAdmissionObservation(capacity), 768, toolResultReserveTokens = modelToolResultReserve(root, 1034, true, "primary"))
        }
        assertEquals(6146L, failure.promptTokens)
        assertEquals(2570L, failure.safetyTokens)
        assertEquals(1211L, failure.promptTokens + failure.safetyTokens + 768 - 8273)

        val answer = JsonObject(root - "tools")
        val reserve = modelToolResultReserve(answer, 1034, false, "primary")
        val prepared = prepareModelOutput(answer, "OPENROUTER", 768, capacity, CapacityAdmissionObservation(capacity), 768, toolResultReserveTokens = reserve)
        val wire = prepared.root.toString()
        val admitted = RequestAdmission.prepare(wire, "primary", capacity, RequestAdmission.estimate(wire), prepared.allowance.tokens, "policy")
        assertEquals(0L, reserve)
        assertEquals(768L, admitted.receipt.outputTokens)
        assertEquals(answer, Json.parseToJsonElement(admitted.dispatchPayload(route, "policy")))
    }

    @Test fun serializedEstimatesAreRecountedAfterEachChangeUntilTheExactCapFits() {
        val root = Json.parseToJsonElement("""{"messages":[{"role":"user","content":"Keep the complete request"}]}""").jsonObject
        val capacity = CapacitySnapshot(route, 1000)
        val values = mutableListOf<String>()
        val result = prepareModelOutput(
            root,
            "OPENAI",
            512,
            capacity,
            CapacityAdmissionObservation(capacity),
            256,
            estimate = {
                values += it
                RequestMeasurement(if ("max_completion_tokens" in it) 400 else 380, 110, TokenMeasurementKind.UTF8_ESTIMATE)
            }
        )
        assertEquals(3, values.size)
        assertEquals(result.root.toString(), values.last())
        assertEquals(490L, result.allowance.tokens)
        assertEquals(root["messages"], result.root["messages"])
    }
}

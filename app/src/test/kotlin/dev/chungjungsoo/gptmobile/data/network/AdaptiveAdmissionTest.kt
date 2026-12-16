package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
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
}

package dev.chungjungsoo.gptmobile.data.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputAllowanceSerializationTest {
    private val runtime = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint("profile", "route", "credential", "model", "model", "runtime", "template", "allocation")

    @Test fun captured5632TokenTaskResumeReplansSchemaDocumentationAndAdmitsUsefulOutput() {
        val root = capturedPayload()
        val capacity = dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 5632)
        val measurement = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.estimate(root.toString())
        assertEquals(4352L, measurement.promptTokens)
        assertEquals(1088L, measurement.uncertaintyTokens)
        assertEquals(192L, resolveOutputAllowance(root.toString(), 1310, capacity).tokens)

        val prepared = prepareModelOutput(root, "LLAMA", 1310, capacity, dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation(capacity), 1024)
        assertTrue(prepared.schemaDocumentationCompacted)
        assertEquals(1310L, prepared.allowance.tokens)
        assertEquals(root["messages"], prepared.root["messages"])
        assertEquals(root["model"], prepared.root["model"])
        val originalFunction = (root.getValue("tools") as JsonArray).single().jsonObject.getValue("function").jsonObject
        val sentFunction = (prepared.root.getValue("tools") as JsonArray).single().jsonObject.getValue("function").jsonObject
        assertEquals(originalFunction - "parameters", sentFunction - "parameters")
        val sentSchema = sentFunction.getValue("parameters").jsonObject
        assertEquals(originalFunction.getValue("parameters").jsonObject["required"], sentSchema["required"])
        assertTrue(sentSchema.getValue("properties").jsonObject.containsKey("description"))
        val wire = prepared.root.toString()
        val finalMeasurement = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.estimate(wire)
        val admitted = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.prepare(wire, "github-task-resume", capacity, finalMeasurement, prepared.allowance.tokens, "accepted-authority")
        assertEquals(wire, admitted.dispatchPayload(runtime, "accepted-authority"))
        assertTrue(finalMeasurement.promptTokens + finalMeasurement.uncertaintyTokens + prepared.allowance.tokens <= 5632)
    }

    @Test fun enoughRoomKeepsDocumentationAndInputExactWithoutASecondPlan() {
        val root = capturedPayload()
        val capacity = dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 8192)
        val prepared = prepareModelOutput(root, "LLAMA", 1310, capacity, dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation(capacity), 1024)
        assertFalse(prepared.schemaDocumentationCompacted)
        assertEquals(root, prepared.root)
    }

    @Test fun mandatoryInputCannotBeClippedToManufactureUsefulOutput() {
        val root = Json.parseToJsonElement("""{"messages":[{"role":"user","content":"${"exact source and authority ".repeat(1000)}"}],"max_tokens":1310}""").jsonObject
        val capacity = dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 5632)
        val failure = assertThrows(dev.chungjungsoo.gptmobile.data.context.RequestCapacityException::class.java) {
            prepareModelOutput(root, "LLAMA", 1310, capacity, dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation(capacity), 1024)
        }
        assertEquals("CONTEXT_CAPACITY_EXCEEDED", failure.code)
        assertEquals(dev.chungjungsoo.gptmobile.data.context.RequestAdmission.estimate(root.toString()).promptTokens, failure.promptTokens)
        assertEquals(capacity, failure.capacityObservation?.capacity)
    }

    @Test fun newlySerializedOutputCapIsChargedBeforeAdmission() {
        val root = Json.parseToJsonElement("""{"messages":[{"role":"user","content":"Complete the accepted task."}]}""").jsonObject
        val original = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.estimate(root.toString())
        val capacity = dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, original.promptTokens + original.uncertaintyTokens + 512)
        val failure = assertThrows(dev.chungjungsoo.gptmobile.data.context.RequestCapacityException::class.java) {
            prepareModelOutput(root, "LLAMA", 512, capacity, dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation(capacity), 512)
        }
        assertTrue(failure.promptTokens > original.promptTokens)
        assertEquals(512L, failure.outputTokens)
    }

    private fun capturedPayload(): JsonObject {
        val base = Json.parseToJsonElement("""{"model":"selected","messages":[{"role":"system","content":"Preserve accepted authority. Read-only task; mutation needs explicit approval."},{"role":"user","content":"Investigate issue 2836 on repo owner/repo at exact sha:abc and cite saved receipt-1."},{"role":"assistant","tool_calls":[{"id":"pending-1","type":"function","function":{"name":"github_issue","arguments":"{\"action\":\"read\",\"number\":2836}"}}]},{"role":"tool","tool_call_id":"pending-1","content":"Exact retained result with source sha:abc, receipt-1, cursor:next."}],"tools":[{"type":"function","function":{"name":"github_issue","description":"Read an issue; updates require explicit authority.","parameters":{"type":"object","description":"${"d".repeat(6000)}","properties":{"action":{"type":"string","enum":["read","update"]},"description":{"type":"string","description":"Issue body content"}},"required":["action"],"additionalProperties":false}}}],"max_tokens":1310}""").jsonObject
        val messages = base.getValue("messages") as JsonArray
        val system = messages.first().jsonObject
        val padding = 13_055 - base.toString().toByteArray(Charsets.UTF_8).size
        check(padding > 0)
        val paddedSystem = JsonObject(system + ("content" to JsonPrimitive((system.getValue("content") as JsonPrimitive).content + "s".repeat(padding))))
        return JsonObject(base + ("messages" to JsonArray(listOf(paddedSystem) + messages.drop(1))))
    }

    @Test fun rejectedEnvelopeKeepsTheResolvedDefaultOrProviderCeilingAndItsOriginalSourceObservation() {
        val runtime = dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint("profile", "route", "credential", "model", "model", "runtime", "template", "allocation")
        val payload = """{"messages":[{"role":"user","content":"${"unchanged input ".repeat(1500)}"}]}"""
        for ((requested, ceiling, expected) in listOf(Triple(null, null, 4096L), Triple(16000L, 1024L, 1024L))) {
            val capacity = dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot(runtime, 5632, outputTokens = ceiling)
            val observation = dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation(capacity, routeContextTokens = 5632, configuredContextTokens = 32768)
            val failure = assertThrows(dev.chungjungsoo.gptmobile.data.context.RequestCapacityException::class.java) {
                resolveOutputAllowance(payload, requested, capacity, observation)
            }
            assertEquals(expected, failure.outputTokens)
            assertEquals(expected, failure.budget?.outputAllowanceTokens)
            assertEquals(observation, failure.capacityObservation)
            assertEquals(dev.chungjungsoo.gptmobile.data.context.RequestAdmission.estimate(payload).promptTokens, failure.promptTokens)
        }
    }

    @Test fun physicalProviderFieldsReceiveResolvedPositiveCap() {
        val samples = listOf(
            Triple("OPENROUTER", "{\"messages\":[],\"max_tokens\":0}", "max_tokens"),
            Triple("ANTHROPIC", "{\"messages\":[],\"max_tokens\":16000}", "max_tokens"),
            Triple("OPENAI", "{\"input\":[]}", "max_output_tokens"),
            Triple("OPENAI", "{\"messages\":[]}", "max_completion_tokens"),
            Triple("CUSTOM", "{\"messages\":[]}", "max_tokens")
        )
        for ((provider, payload, field) in samples) {
            val root = Json.parseToJsonElement(payload) as JsonObject
            val bounded = applyOutputAllowance(root, provider, 4096)
            assertEquals(JsonPrimitive(4096L), bounded[field])
            assertEquals(root["messages"], bounded["messages"])
            assertEquals(root["input"], bounded["input"])
        }
    }

    @Test fun geminiPreservesSamplerAndTools() {
        val original = Json.parseToJsonElement("{\"generationConfig\":{\"temperature\":0.5},\"tools\":[]}") as JsonObject
        val bounded = applyOutputAllowance(original, "GOOGLE", 512)
        val generation = bounded["generationConfig"] as JsonObject
        assertEquals(JsonPrimitive(512L), generation["maxOutputTokens"])
        assertEquals(JsonPrimitive(0.5), generation["temperature"])
        assertEquals(original["tools"], bounded["tools"])
        assertFalse(bounded.containsKey("max_tokens"))
    }

    @Test fun anthropicManualThinkingPreservesVisibleReserveAfterEveryOutputReduction() {
        val root = Json.parseToJsonElement(
            """{"model":"selected","messages":[{"role":"user","content":"retained"}],"max_tokens":8192,"thinking":{"type":"enabled","budget_tokens":4096,"display":"summarized"},"output_config":{"format":{"type":"json_schema"}},"tools":[]}"""
        ).jsonObject
        val first = applyOutputAllowance(root, "ANTHROPIC", 4096, minimumVisibleTokens = 1024)
        assertEquals(JsonPrimitive(4096L), first["max_tokens"])
        assertEquals(JsonPrimitive(2048L), first.getValue("thinking").jsonObject["budget_tokens"])
        val second = applyOutputAllowance(first, "ANTHROPIC", 3072, minimumVisibleTokens = 2048)
        assertEquals(JsonPrimitive(3072L), second["max_tokens"])
        assertEquals(JsonPrimitive(1024L), second.getValue("thinking").jsonObject["budget_tokens"])
        val third = applyOutputAllowance(second, "ANTHROPIC", 8192, minimumVisibleTokens = 1024)
        assertEquals(JsonPrimitive(1024L), third.getValue("thinking").jsonObject["budget_tokens"])
        for (bounded in listOf(first, second, third)) {
            assertEquals(root - setOf("thinking", "max_tokens"), bounded - setOf("thinking", "max_tokens"))
            assertEquals(root.getValue("thinking").jsonObject - "budget_tokens", bounded.getValue("thinking").jsonObject - "budget_tokens")
        }
        assertEquals(JsonPrimitive(4096), root.getValue("thinking").jsonObject["budget_tokens"])
    }

    @Test fun anthropicManualThinkingRefusesInsufficientReserveRatherThanChangingModeOrReplay() {
        val root = Json.parseToJsonElement(
            """{"messages":[{"role":"assistant","content":[{"type":"thinking","thinking":"retained","signature":"fixture"}]}],"max_tokens":4096,"thinking":{"type":"enabled","budget_tokens":2048}}"""
        ).jsonObject
        for ((cap, reserve) in listOf(2047L to 1024L, 3072L to 2049L, 1L to 1L)) {
            val failure = assertThrows(IllegalArgumentException::class.java) {
                applyOutputAllowance(root, "ANTHROPIC", cap, minimumVisibleTokens = reserve)
            }
            assertTrue(failure.message.orEmpty().startsWith("ANTHROPIC_MANUAL_THINKING_RESERVE_UNAVAILABLE"))
        }
        for (thinking in listOf(
            """{"type":"enabled"}""",
            """{"type":"enabled","budget_tokens":1023}""",
            """{"type":"enabled","budget_tokens":"2048"}"""
        )) {
            val malformed = JsonObject(root + ("thinking" to Json.parseToJsonElement(thinking)))
            val failure = assertThrows(IllegalArgumentException::class.java) {
                applyOutputAllowance(malformed, "ANTHROPIC", 4096)
            }
            assertTrue(failure.message.orEmpty().startsWith("ANTHROPIC_MANUAL_THINKING_BUDGET_INVALID"))
        }
        for (thinking in listOf("""{"type":"disabled"}""", """{"type":"adaptive"}""")) {
            val other = JsonObject(root + ("thinking" to Json.parseToJsonElement(thinking)))
            assertEquals(other["thinking"], applyOutputAllowance(other, "ANTHROPIC", 512)["thinking"])
        }
        assertEquals(root["thinking"], applyOutputAllowance(root, "CUSTOM", 512)["thinking"])
    }
}

package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.ServingTokenMeasurement
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasuredModelOutputPreparationTest {
    private val runtime = RuntimeFingerprint("connection", "route", "credential", "model", "model", "build", "template", "4096")
    private val capacity = CapacitySnapshot(runtime, 4096, provenance = CapacityProvenance.VERIFIED_ROUTE)
    private fun root(text: String = "source", output: Long = 512) = buildJsonObject {
        put("model", "model")
        put(
            "messages",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("role", "user")
                        put("content", text)
                    }
                )
            )
        )
        put("max_tokens", output)
    }
    private fun count(payload: String, tokens: Long) = ServingTokenMeasurement(researchHash(payload), "a".repeat(64), runtime, tokens)

    @Test fun aServingCountCanAdmitTheFullInputWhenTheUtf8ProxyWouldRejectIt() = runBlocking {
        val source = root("retained complete source ".repeat(800))
        assertTrue(RequestAdmission.estimate(source.toString()).promptTokens > 4096)
        var counts = 0
        val (prepared, proof) = prepareMeasuredModelOutput(source, "LLAMA", 512, capacity, CapacityAdmissionObservation(capacity), 128) {
            counts++
            count(it, 1000)
        }
        assertEquals(source, prepared.root)
        assertEquals(1, counts)
        assertEquals(1000L, proof?.promptTokens)
        val admitted = RequestAdmission.prepare(prepared.root.toString(), "primary", capacity, requireNotNull(proof).measurement, prepared.allowance.tokens, "permission", servingTokenMeasurement = proof)
        assertEquals(source.toString(), admitted.dispatchPayload(runtime, "permission"))
    }

    @Test fun aChangedOutputCapIsCountedAgainBeforeFinalWireAdmission() = runBlocking {
        val source = root(output = 2048)
        val bodies = mutableListOf<String>()
        val (prepared, proof) = prepareMeasuredModelOutput(source, "LLAMA", 2048, capacity, CapacityAdmissionObservation(capacity), 128) {
            bodies += it
            count(it, 2000)
        }
        assertEquals(1596L, prepared.allowance.tokens)
        assertEquals(2, bodies.size)
        assertEquals(prepared.root.toString(), bodies.last())
        assertEquals(source["messages"], prepared.root["messages"])
        assertEquals(researchHash(bodies.last()), proof?.requestSha256)
    }

    @Test fun irreducibleMeasuredOverflowNeverRetriesIdenticalInputOrClipsTheRequest() {
        val source = root("protected current task")
        var calls = 0
        assertThrows(RequestCapacityException::class.java) {
            runBlocking {
                prepareMeasuredModelOutput(source, "LLAMA", 512, capacity, CapacityAdmissionObservation(capacity), 128) {
                    calls++
                    count(it, 4000)
                }
            }
        }
        assertEquals(1, calls)
        assertEquals(root("protected current task"), source)
    }

    @Test fun unstableCountsCannotCreateAnUnboundedReplanningLoop() {
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking { prepareMeasuredModelOutput(root(output = 2048), "LLAMA", 2048, capacity, CapacityAdmissionObservation(capacity), 128) { count(it, 2000L + ++calls * 10) } }
        }
        assertEquals(3, calls)
    }

    @Test fun unsupportedCountingRetainsTheExistingEstimatedPreparation() = runBlocking {
        val source = root()
        val expected = prepareModelOutput(source, "LLAMA", 512, capacity, CapacityAdmissionObservation(capacity), 128)
        val (prepared, proof) = prepareMeasuredModelOutput(source, "LLAMA", 512, capacity, CapacityAdmissionObservation(capacity), 128) { null }
        assertEquals(expected, prepared)
        assertNull(proof)
    }

    @Test fun compactedSchemaDocumentationMustBeCountedAsANewBody() = runBlocking {
        val source = JsonObject(
            root() + (
                "tools" to JsonArray(
                    listOf(
                        buildJsonObject {
                            put("type", "function")
                            put(
                                "function",
                                buildJsonObject {
                                    put("name", "read")
                                    put(
                                        "parameters",
                                        buildJsonObject {
                                            put("type", "object")
                                            put("description", "optional documentation ".repeat(300))
                                            put("required", JsonArray(listOf(JsonPrimitive("path"))))
                                            put("properties", buildJsonObject { put("path", buildJsonObject { put("type", "string") }) })
                                        }
                                    )
                                }
                            )
                        }
                    )
                )
                )
        )
        val bodies = mutableListOf<String>()
        val (prepared, proof) = prepareMeasuredModelOutput(source, "LLAMA", 512, capacity, CapacityAdmissionObservation(capacity), 128) {
            bodies += it
            count(it, if (it.contains("optional documentation")) 4000 else 1000)
        }
        assertEquals(2, bodies.size)
        assertTrue(prepared.schemaDocumentationCompacted)
        assertEquals(source["messages"], prepared.root["messages"])
        assertTrue(prepared.root.toString().contains("\"required\":[\"path\"]"))
        assertNotNull(proof?.forRequest(prepared.root.toString(), runtime))
    }

    @Test fun measuredAnthropicOutputReductionRecountsTheBoundManualThinkingBody() = runBlocking {
        val source = JsonObject(
            root(output = 4096) + ("thinking" to JsonObject(mapOf("type" to JsonPrimitive("enabled"), "budget_tokens" to JsonPrimitive(3072))))
        )
        val bodies = mutableListOf<String>()
        val (prepared, proof) = prepareMeasuredModelOutput(source, "ANTHROPIC", 4096, capacity, CapacityAdmissionObservation(capacity), 1024) {
            bodies += it
            count(it, 1000)
        }
        val cap = prepared.allowance.tokens
        val budget = ((prepared.root["thinking"] as JsonObject)["budget_tokens"] as JsonPrimitive).content.toLong()
        assertTrue(cap < 4096)
        assertTrue(budget in 1024L..3072L)
        assertTrue(cap - budget >= maxOf(1024L, minOf(2048L, cap / 2)))
        assertEquals(2, bodies.size)
        assertEquals(prepared.root.toString(), bodies.last())
        assertEquals(researchHash(bodies.last()), proof?.requestSha256)
        assertEquals(source["messages"], prepared.root["messages"])
    }

    @Test fun openRouterReasoningBudgetAndParameterRoutingAreMeasuredAfterTheFinalCapChanges() = runBlocking {
        val model = "anthropic/claude-budget"
        dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits.remember(
            listOf(
                dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterModelItem(
                    model,
                    supportedParameters = listOf("reasoning"),
                    reasoning = dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterReasoningCapabilities(supportedEfforts = null, supportsMaxTokens = true)
                )
            )
        )
        val config = ProviderRequestConfig("https://openrouter.ai/api/v1", null, providerType = "OPENROUTER", selectedModel = model, requestedIntelligenceEffort = dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.PRO)
        val source = JsonObject(root(output = 4096) + mapOf("model" to JsonPrimitive(model), "reasoning" to JsonObject(mapOf("effort" to JsonPrimitive("max")))))
        val budgetPlan = requireNotNull(OpenRouterReasoningBudget.forRequest(source, config))
        val exactRuntime = RuntimeFingerprint("connection", "route", "credential", model, model, "build", "template", "4096")
        val exactCapacity = CapacitySnapshot(exactRuntime, 4096, provenance = CapacityProvenance.VERIFIED_ROUTE)
        val bodies = mutableListOf<String>()
        val (prepared, proof) = prepareMeasuredModelOutput(source, "OPENROUTER", 4096, exactCapacity, CapacityAdmissionObservation(exactCapacity), 1024, openRouterReasoningBudget = budgetPlan) { candidate ->
            bodies += candidate
            ServingTokenMeasurement(researchHash(candidate), "a".repeat(64), exactRuntime, 1000)
        }
        val cap = prepared.allowance.tokens
        val budget = ((prepared.root["reasoning"] as JsonObject)["max_tokens"] as JsonPrimitive).content.toLong()
        assertTrue(cap < 4096)
        assertTrue(budget >= 1024)
        assertTrue(cap - budget >= maxOf(1024L, minOf(2048L, cap / 2)))
        assertTrue(bodies.size >= 2)
        assertEquals(prepared.root.toString(), bodies.last())
        assertEquals(researchHash(bodies.last()), proof?.requestSha256)
        assertEquals(JsonPrimitive(true), (prepared.root["provider"] as JsonObject)["require_parameters"])
        assertEquals(source["messages"], prepared.root["messages"])
        val admitted = RequestAdmission.prepare(prepared.root.toString(), "primary", exactCapacity, requireNotNull(proof).measurement, cap, "permission", servingTokenMeasurement = proof)
        assertEquals(prepared.root.toString(), admitted.dispatchPayload(exactRuntime, "permission"))
    }

    @Test fun optionalAnnotationsYieldBeforeTheRequestedAnswerEvenWhenAShortAnswerWouldFit() = runBlocking {
        val parameters = buildJsonObject {
            put("description", "optional")
            put("type", "object")
        }
        val source = JsonObject(root(output = 1024) + ("tools" to JsonArray(listOf(buildJsonObject { put("parameters", parameters) }))))
        val counted = mutableListOf<String>()
        val (prepared, proof) = prepareMeasuredModelOutput(source, "LLAMA", 1024, capacity, CapacityAdmissionObservation(capacity), 128) { payload ->
            counted += payload
            count(payload, if ("optional" in payload) 3000 else 2000)
        }
        assertEquals(2, counted.size)
        assertEquals(1024L, prepared.allowance.tokens)
        assertTrue(prepared.schemaDocumentationCompacted)
        assertEquals(source["messages"], prepared.root["messages"])
        assertNotNull(proof?.forRequest(prepared.root.toString(), runtime))
    }

    @Test fun losingTheServingTokenizerAfterChangingTheCapCannotFallBackToAnEstimate() {
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                prepareMeasuredModelOutput(root(output = 2048), "LLAMA", 2048, capacity, CapacityAdmissionObservation(capacity), 128) {
                    if (++calls == 1) count(it, 2000) else null
                }
            }
        }
        assertEquals(2, calls)
    }
}

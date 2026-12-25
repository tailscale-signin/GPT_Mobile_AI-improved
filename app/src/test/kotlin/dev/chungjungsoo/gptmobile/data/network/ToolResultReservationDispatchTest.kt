package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary
import dev.chungjungsoo.gptmobile.data.context.PreparedTurnPlan
import dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.context.RequestCapacityException
import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultReservationDispatchTest {
    private val config = ProviderRequestConfig(
        "https://future-result-fixture.invalid/v1",
        null,
        providerType = "CUSTOM",
        requestRole = "primary",
        contextCeiling = 4096,
        nextToolResultReserveTokens = 640,
        allowReasoning = false
    )

    @Test fun actualSerializerPreservesFutureResultHeadroomAndDeliversTheNextBoundedResult() = runBlocking {
        val recorder = RequestDispatchContext(emptySet())
        var attempts = 0
        var configuredOutput = 0
        val source = ToolResultReservationPreparationTest.payload(2300)
        withContext(recorder + PhysicalAttemptBoundary { attempts++ } + RequestAuthorizationGuard("policy") {}) {
            val preparation = ModelRequestPreparation(mockk())
            val wire = preparation.prepare(source.toString(), config.copy(onSerializedOutputTokens = { configuredOutput = it }), "model", 1024)
            val actual = Json.parseToJsonElement(wire).jsonObject
            val first = recorder.receipts.single()
            val budget = requireNotNull(first.promptBudget)
            assertEquals(source["messages"], actual["messages"])
            assertEquals(640L, budget.toolResultReserveTokens)
            assertTrue(configuredOutput in 512 until 1024)
            assertEquals(configuredOutput.toLong(), actual.getValue("max_tokens").jsonPrimitive.long)
            assertEquals(first.outputTokens, budget.outputAllowanceTokens)
            assertEquals(first.promptTokens, RequestAdmission.estimate(wire).promptTokens)
            assertEquals(budget.safetyTokens + 640, first.safetyTokens)
            assertEquals(first.promptTokens, budget.components.sumOf { it.tokens })
            assertTrue(budget.components.single { it.name == "tool_results" }.tokens > 0)
            assertTrue(first.promptTokens + first.safetyTokens + first.outputTokens!! <= 4096)

            val nextCall = Json.parseToJsonElement("""{"role":"assistant","tool_calls":[{"id":"next-read","type":"function","function":{"name":"read_source","arguments":"{}"}}]}""")
            val nextResult = Json.parseToJsonElement("""{"role":"tool","tool_call_id":"next-read","content":${JsonPrimitive("bounded source ".repeat(60))}}""")
            val next = JsonObject(
                actual - "tools" + mapOf(
                    "messages" to JsonArray(actual.getValue("messages").jsonArray + nextCall + nextResult),
                    "max_tokens" to JsonPrimitive(512)
                )
            )
            val delivered = preparation.prepare(next.toString(), config.copy(requestRole = "synthesis", allowToolRequests = false), "model", 512)
            assertEquals(next["messages"], Json.parseToJsonElement(delivered).jsonObject["messages"])
            assertEquals(0L, recorder.receipts.last().promptBudget?.toolResultReserveTokens)
            assertEquals(512L, recorder.receipts.last().outputTokens)
        }
        assertEquals(2, attempts)
        assertEquals(2, recorder.receipts.size)
    }

    @Test fun ordinaryAndQueuedBoundariesRejectMissingFutureHeadroomBeforeAnyPhysicalAttempt() = runBlocking {
        for (queued in listOf(false, true)) {
            val recorder = RequestDispatchContext(emptySet())
            var attempts = 0
            val root = ToolResultReservationPreparationTest.payload(2600)
            val source = JsonObject(root + ("max_tokens" to JsonPrimitive(512))).toString()
            val result = runCatching {
                withContext(recorder + PhysicalAttemptBoundary { attempts++ } + RequestAuthorizationGuard("policy") {}) {
                    val preparation = ModelRequestPreparation(mockk())
                    if (queued) preparation.prepareQueued(source, config, "model", 512) else preparation.prepare(source, config, "model", 512)
                }
            }
            val failure = result.exceptionOrNull()
            assertTrue("queued=$queued", failure is RequestCapacityException)
            assertEquals(640L, (failure as RequestCapacityException).budget?.toolResultReserveTokens)
            assertEquals(0, attempts)
            assertTrue(recorder.receipts.isEmpty())
        }
    }

    @Test fun preparedPromptToolsReserveHeadroomAndExplicitToolClosureReleasesIt() = runBlocking {
        val recorder = RequestDispatchContext(emptySet())
        val plan = PreparedTurnPlan("a".repeat(64), "b".repeat(64), 1, 1)
        var attempts = 0
        withContext(recorder + PreparedTurnScope(plan) + PhysicalAttemptBoundary { attempts++ } + RequestAuthorizationGuard("policy") {}) {
            val preparation = ModelRequestPreparation(mockk())
            val promptTools = JsonObject(ToolResultReservationPreparationTest.payload(2600) - "tools" + ("max_tokens" to JsonPrimitive(512)))
            val failure = runCatching { preparation.prepare(promptTools.toString(), config, "model", 512) }.exceptionOrNull()
            assertTrue(failure is RequestCapacityException)
            assertEquals(640L, (failure as RequestCapacityException).budget?.toolResultReserveTokens)
            assertEquals(0, attempts)
            assertTrue(recorder.receipts.isEmpty())

            val closed = JsonObject(promptTools + ("tool_choice" to JsonPrimitive("none")))
            val wire = preparation.prepare(closed.toString(), config, "model", 512)
            val receipt = recorder.receipts.single()
            assertEquals(closed["messages"], Json.parseToJsonElement(wire).jsonObject["messages"])
            assertEquals(0L, receipt.promptBudget?.toolResultReserveTokens)
            assertEquals(receipt.promptBudget?.safetyTokens, receipt.safetyTokens)
            assertEquals(1, attempts)

            for (isolated in listOf(config.copy(allowToolRequests = false), config.copy(requestRole = "synthesis"), config.copy(requestRole = "github-review"))) {
                val admitted = preparation.prepare(promptTools.toString(), isolated, "model", 512)
                assertEquals(promptTools["messages"], Json.parseToJsonElement(admitted).jsonObject["messages"])
                assertEquals(0L, recorder.receipts.last().promptBudget?.toolResultReserveTokens)
            }
            assertEquals(4, attempts)
        }
    }
}

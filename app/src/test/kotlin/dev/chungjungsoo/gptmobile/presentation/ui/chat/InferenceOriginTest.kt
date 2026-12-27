package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.accounting.InvocationExecutionEvidence
import dev.chungjungsoo.gptmobile.data.accounting.ModelInvocation
import dev.chungjungsoo.gptmobile.data.accounting.ProviderCallReceipt
import dev.chungjungsoo.gptmobile.data.agent.AnswerDeliveryReceipt
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItem
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.network.ProviderInvocationIdentity
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExecution
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceOriginTest {
    private val run = AgentRun("run", 20, 105, 106, "selected", "LLAMA", "qwen")
    private val report = AssistantTimelineItem(
        AssistantTimelineItemType.TEXT,
        outputLineage = OutputLineage(OutputOrigin.APPLICATION_REPORT),
        answerDelivery = AnswerDeliveryReceipt(runId = "run", emittedTextBytes = 6964, emittedReportBytes = 6964, emittedAnswerBytes = 0)
    )
    private val model = AssistantTimelineItem(AssistantTimelineItemType.TEXT, outputLineage = OutputLineage(OutputOrigin.MODEL_TEXT, "id"))
    private val gateway = GatewayExecution(1, "gw_" + "a".repeat(32), "LLAMA", true, "VERIFIED", "b".repeat(32), "qwen", 42L, 17L, 800.0, 72.0, 23.0, 2300, 16384, 66.0, 110.0, localOnly = true)
    private val config = ProviderRequestConfig("http://10.0.0.3:8090", null, profileUid = "selected", selectedModel = "qwen", providerType = "LLAMA", requestRole = "github-final-explanation")
    private fun record(sample: GatewayExecution?, destination: ProviderRequestConfig = config) = ModelInvocation(
        "id", "run", "turn", "LLAMA", "qwen", "github-final-explanation", 20, 10,
        profileUid = "selected", status = "COMPLETED",
        usageEvidenceJson = buildJsonObject {
            put("invocation_id", "id")
            put("prepared_route", ProviderInvocationIdentity.capture(destination))
            put("provider_receipt", ProviderCallReceipt("id", upstreamInferenceDispatched = true, generationCompleted = true, visibleBytes = 25).json())
            put("gateway_receipt_expected", true)
            sample?.let { put("gateway_execution", Json.encodeToJsonElement(it)) }
        }.toString()
    )

    @Test fun preparationDisappearsImmediatelyWhenDebugModeIsTurnedOff() {
        val waiting = requireNotNull(classifyExecution(run, emptyList(), emptyList(), running = true))
        assertNull(waiting.forChat(debugMode = false))
        assertEquals("Application · Preparing", waiting.forChat(debugMode = true)?.title)
        assertNull(waiting.forChat(debugMode = false))
        assertNull(classifyExecution(run, emptyList(), emptyList(), running = false))
    }

    @Test fun preparationGatePreservesReceiptsAndProviderActivityInNormalChat() {
        val requesting = record(null).copy(status = "RUNNING")
        val pending = classifyExecution(run, emptyList(), listOf(requesting), running = true)
        val appReport = classifyExecution(run, listOf(report), emptyList(), running = true)
        val verified = classifyExecution(run, listOf(model), listOf(record(gateway)), running = true)
        assertEquals("Requesting LLAMA", pending?.forChat(debugMode = false)?.title)
        assertEquals("Application report", appReport?.forChat(debugMode = false)?.title)
        assertEquals("Gateway AI · local", verified?.forChat(debugMode = false)?.title)
    }

    @Test fun reproducesBuild154WithoutAttributingTheQueuedGraphToTheModel() {
        val unrelated = listOf(record(gateway).copy(parentRunId = "other"), record(gateway).copy(kind = "github-progress-summary"))
        val label = classifyExecution(run, listOf(report), unrelated, false)
        assertEquals("Application report", label?.title)
        assertNull(label?.sample)
        assertNull(classifyExecution(run, emptyList(), unrelated, false))
        assertEquals("Application report", classifyExecution(run, listOf(report), listOf(record(null)), false)?.title)
        assertEquals("Application report", classifyExecution(run, listOf(report), listOf(record(gateway).copy(provider = "OPENROUTER")), false)?.title)
        assertEquals("Application report · Gateway AI · local", classifyExecution(run, listOf(report), listOf(record(gateway)), false)?.title)
    }

    @Test fun onlyCompletedMatchingReceiptsQualify() {
        val receipt = record(gateway)
        val label = classifyExecution(run, listOf(report, model), listOf(receipt), false)
        assertEquals("Gateway AI · local", label?.title)
        assertTrue(requireNotNull(label?.sample).metrics().joinToString().contains("72.0 t/s"))
        assertNotNull(InvocationExecutionEvidence.participation(receipt, "run", "selected", "qwen"))
        for (invalid in listOf(null, gateway.copy(state = "DISPATCHED"), gateway.copy(model = "other"), gateway.copy(state = "MISMATCH"))) {
            assertNull(InvocationExecutionEvidence.participation(record(invalid), "run", "selected", "qwen"))
        }
    }

    @Test fun aLoopbackEndpointIsInsufficientToCreditLocalGeneration() {
        val endpoint = record(gateway.copy(localOnly = false))
        val label = requireNotNull(classifyExecution(run, listOf(model), listOf(endpoint), false))
        assertEquals("Gateway AI · model matched", label.title)
        assertTrue(label.detail.contains("Where the model ran is unverified"))
        val proof = requireNotNull(InvocationExecutionEvidence.participation(endpoint, "run", "selected", "qwen"))
        assertEquals("false", proof["gateway_local_only"].toString())
        val strict = requireNotNull(InvocationExecutionEvidence.participation(record(gateway), "run", "selected", "qwen"))
        assertEquals("true", strict["gateway_local_only"].toString())
        val remote = record(gateway.copy(localBackend = false, localOnly = false))
        assertEquals("Gateway AI · remote endpoint", classifyExecution(run, listOf(model), listOf(remote), false)?.title)
    }

    @Test fun cloudAndPhoneNeverDependOnSelectedGatewayName() {
        val cloud = record(null, config.copy(apiUrl = "https://example.org/v1")).copy(provider = "OPENROUTER")
        assertEquals("Cloud AI", classifyExecution(run.copy(providerSnapshot = "OPENROUTER"), listOf(model), listOf(cloud), false)?.title)
        assertEquals("On-device AI", classifyExecution(run.copy(providerSnapshot = "LITERT_LM"), listOf(model), listOf(cloud.copy(provider = "LITERT_LM")), false)?.title)
        assertTrue(gateway.copy(inputTokens = null, outputTokens = null, generationTps = null, promptTps = null).metrics().none { it.contains("t/s") })
    }
}

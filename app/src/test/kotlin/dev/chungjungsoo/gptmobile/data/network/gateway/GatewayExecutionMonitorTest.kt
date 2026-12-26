package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayExecutionMonitorTest {
    private val host = "gw_" + "a".repeat(32)
    private val id = "d".repeat(32)
    private val config = ProviderRequestConfig("http://192.168.1.3:8090/v1", "secret", profileUid = "selected", providerType = "LLAMA", selectedModel = "qwen", gatewayExecutionTelemetry = true)
    private val lock = LocalGatewayTurn("selected", config.apiUrl, "qwen")
    private fun sample(execution: String, state: String = "VERIFIED", local: Boolean = true, strict: Boolean = false) = """{"version":1,"executionId":"$execution","gatewayId":"$host","provider":"LLAMA","state":"$state","localBackend":$local,"localOnly":$strict,"model":"qwen","gpuPercent":76,"temperatureC":63,"powerW":158.7,"vramUsedMiB":9728,"vramTotalMiB":16384,"inputTokens":90,"outputTokens":15,"generationTps":42.1,"promptTps":500}"""

    @Test fun identityAndRangesMustMatchBeforeCreditingTheSelection() {
        val data = sample(id)
        val proof = requireNotNull(GatewayExecution.parse(data, id, host))
        assertTrue(proof.confirms("qwen"))
        assertFalse(proof.confirmsLocal("qwen"))
        assertTrue(requireNotNull(GatewayExecution.parse(sample(id, strict = true))).confirmsLocal("qwen"))
        assertNull(GatewayExecution.parse(sample(id, local = false, strict = true)))
        assertNull(GatewayExecution.parse(data.replace("false", "\"true\"")))
        assertFalse(proof.confirms("substitute"))
        assertFalse(requireNotNull(GatewayExecution.parse(sample(id, "ADMITTED"))).confirms("qwen"))
        assertNull(GatewayExecution.parse(data, "e".repeat(32), host))
        assertNull(GatewayExecution.parse(sample(id, "IDLE"), "e".repeat(32), host))
        assertNull(GatewayExecution.parse(data.replace("qwen", "https://private/model")))
        assertNull(GatewayExecution.parse(data, id, "gw_" + "e".repeat(32)))
        for (invalid in listOf(data.replace("9728", "20000"), data.replace(":76", ":150"), data.replace(":158.7", ":-1"), data.replace("VERIFIED", "OK"), data.repeat(40))) {
            assertNull(GatewayExecution.parse(invalid))
        }
        assertEquals(158.7, requireNotNull(proof.powerW), 0.001)
    }

    @Test fun noOtherProfileEndpointOrModelCanReplaceTheLocalOwner() {
        val selected = PlatformV2(uid = "selected", name = "Gateway", model = "qwen", compatibleType = ClientType.LLAMA, apiUrl = config.apiUrl)
        lock.requireProfile(selected)
        for (profile in listOf(selected.copy(uid = "other"), selected.copy(model = "other"), selected.copy(apiUrl = "https://openrouter.ai/api/v1"), selected.copy(compatibleType = ClientType.OPENROUTER))) {
            assertTrue(runCatching { lock.requireProfile(profile) }.isFailure)
        }
        for (candidate in listOf(config.copy(gatewayExecutionTelemetry = false), config.copy(profileUid = "other"), config.copy(apiUrl = "https://example.com"))) {
            assertTrue(runCatching { lock.requireRoute(candidate, "qwen") }.isFailure)
        }
        assertTrue(runCatching { lock.requireRoute(config, "different") }.isFailure)
    }

    @Test fun ordinaryCloudRequestsNeverAcquireTheGatewayTransport() = runBlocking {
        val dispatch = RequestDispatchContext(emptySet(), "cloud", "invocation")
        val direct = config.copy(apiUrl = "https://example.org/v1", providerType = "OPENROUTER", gatewayExecutionTelemetry = false)
        withContext(dispatch) {
            val monitor = GatewayExecutionMonitor.prepare(direct, "qwen", { error("Gateway client requested") }, null, "")
            assertNull(monitor)
            assertFalse(dispatch.gatewayReceiptExpected)
            assertNull(dispatch.gatewayExecution)
        }
    }

    @Test fun identicalNewTurnsHaveDistinctAttemptsWhileReconnectsKeepTheOriginalAttempt() = runBlocking {
        val dispatch = RequestDispatchContext(emptySet(), "run", "invocation")
        HttpClient(MockEngine { error("Monitoring should not send a chat request") }).use { client ->
            withContext(dispatch) {
                suspend fun headers(attempt: String, selected: ProviderRequestConfig = config) = requireNotNull(GatewayExecutionMonitor.prepare(selected, "qwen", { client }, null, attempt)).headers
                val first = headers("first")
                val retry = headers("first")
                val next = headers("next")
                assertEquals("first", first["X-Gateway-Attempt-ID"])
                assertEquals("first", retry["X-Gateway-Attempt-ID"])
                assertEquals("next", next["X-Gateway-Attempt-ID"])
                assertFalse(first["X-Nexus-Execution-ID"] == retry["X-Nexus-Execution-ID"])
                assertFalse(first["X-Nexus-Observation-Key"] == retry["X-Nexus-Observation-Key"])
                val delegated = config.copy(extraHeaders = mapOf("x-gateway-attempt-id" to "already-bound"))
                assertNull(headers("next", delegated)["X-Gateway-Attempt-ID"])
            }
        }
    }

    @Test fun authenticatedAttemptUsesOneUniqueIdFromPreflightThroughReceipt() = runBlocking {
        val dispatch = RequestDispatchContext(emptySet(), "run", "invocation")
        val ids = mutableListOf<String>()
        val keys = mutableListOf<String>()
        HttpClient(
            MockEngine { request ->
                assertEquals("http://192.168.1.3:8090/v1/gateway/telemetry", request.url.toString())
                assertEquals("Bearer secret", request.headers["Authorization"])
                assertNull(request.headers["X-Gateway-Management"])
                val trace = requireNotNull(request.headers["X-Nexus-Execution-ID"])
                ids.add(trace)
                keys.add(requireNotNull(request.headers["X-Nexus-Observation-Key"]))
                respond(sample(trace, if (ids.size == 1) "IDLE" else "VERIFIED", strict = ids.size > 1), HttpStatusCode.OK)
            }
        ) { install(HttpTimeout) }.use { client ->
            withContext(dispatch + lock) {
                val monitor = requireNotNull(GatewayExecutionMonitor.prepare(config, "qwen", { client }, null, "logical-attempt"))
                assertEquals("1", monitor.headers["X-Nexus-Local-Only"])
                assertEquals(ids.single(), monitor.headers["X-Nexus-Execution-ID"])
                monitor.observe { monitor.acknowledge(host) }
                assertEquals(2, ids.size)
                assertEquals(1, ids.distinct().size)
                val secret = keys.distinct().single()
                assertTrue(secret.matches(Regex("[0-9a-f]{32}")))
                assertEquals(secret, monitor.headers["X-Nexus-Observation-Key"])
                assertFalse(dispatch.gatewayExecution.toString().contains(secret))
                assertTrue(requireNotNull(GatewayExecution.parse(dispatch.gatewayExecution.toString(), ids.first(), host)).confirmsLocal("qwen"))
                assertTrue(GatewayLiveExecutions.active.value.isEmpty())
            }
        }
    }

    @Test fun strictRequestCannotCreditAnEndpointOnlyReceipt() = runBlocking {
        val dispatch = RequestDispatchContext(emptySet(), "run", "invocation")
        var reads = 0
        HttpClient(
            MockEngine { request ->
                val trace = requireNotNull(request.headers["X-Nexus-Execution-ID"])
                respond(sample(trace, if (++reads == 1) "IDLE" else "VERIFIED"), HttpStatusCode.OK)
            }
        ) { install(HttpTimeout) }.use { client ->
            withContext(dispatch + lock) {
                val monitor = requireNotNull(GatewayExecutionMonitor.prepare(config, "qwen", { client }, null, "attempt"))
                monitor.observe { monitor.acknowledge(host) }
                val observed = requireNotNull(GatewayExecution.parse(dispatch.gatewayExecution.toString()))
                assertEquals("UNVERIFIED", observed.state)
                assertFalse(observed.confirms("qwen"))
                assertEquals(2, reads)
            }
        }
    }

    @Test fun runningSamplesAreBoundToThisRequestAndCancellationClearsThem() = runBlocking {
        val dispatch = RequestDispatchContext(emptySet(), "live-run", "invocation")
        HttpClient(
            MockEngine { request ->
                respond(sample(requireNotNull(request.headers["X-Nexus-Execution-ID"]), "DISPATCHED"), HttpStatusCode.OK)
            }
        ) { install(HttpTimeout) }.use { client ->
            withContext(dispatch) {
                val monitor = requireNotNull(GatewayExecutionMonitor.prepare(config, "qwen", { client }, null, "logical-attempt"))
                val trace = requireNotNull(monitor.headers["X-Nexus-Execution-ID"])
                val failure = runCatching {
                    monitor.observe {
                        monitor.acknowledge(host)
                        val snapshot = withTimeout(5_000) { GatewayLiveExecutions.active.first { trace in it }.getValue(trace) }
                        assertEquals("live-run", snapshot.runId)
                        assertEquals("DISPATCHED", snapshot.execution.state)
                        assertFalse(snapshot.execution.confirms("qwen"))
                        throw CancellationException("stop")
                    }
                }.exceptionOrNull()
                assertEquals("stop", failure?.message)
                assertFalse(trace in GatewayLiveExecutions.active.value)
            }
        }
    }

    @Test fun failClosedOnOldGatewayOrRemoteBackendAndNeverReplayOnCancellation() = runBlocking {
        var reads = 0
        HttpClient(
            MockEngine { request ->
                reads++
                respond(sample(requireNotNull(request.headers["X-Nexus-Execution-ID"]), "IDLE", false), HttpStatusCode.OK)
            }
        ) { install(HttpTimeout) }.use { client ->
            val dispatch = RequestDispatchContext(emptySet(), "run", "invocation")
            withContext(dispatch + lock) {
                assertTrue(runCatching { GatewayExecutionMonitor.prepare(config.copy(gatewayExecutionTelemetry = false), "qwen", { client }, null, "logical-attempt") }.isFailure)
                assertEquals(0, reads)
                assertTrue(runCatching { GatewayExecutionMonitor.prepare(config, "qwen", { client }, null, "logical-attempt") }.isFailure)
                assertEquals(1, reads)
            }
            withContext(dispatch) {
                assertNull(GatewayExecutionMonitor.prepare(config.copy(gatewayExecutionTelemetry = false), "qwen", { client }, null, "logical-attempt"))
                val monitor = requireNotNull(GatewayExecutionMonitor.prepare(config, "qwen", { client }, null, "logical-attempt"))
                var sent = 0
                val error = runCatching {
                    monitor.observe {
                        sent++
                        throw CancellationException("stop")
                    }
                }.exceptionOrNull()
                assertTrue(error is CancellationException)
                assertEquals(1, sent)
                assertEquals(1, reads)
                assertNull(dispatch.gatewayExecution)
                assertNotNull(monitor.headers["X-Nexus-Execution-ID"])
            }
        }
    }
}

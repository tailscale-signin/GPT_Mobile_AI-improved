package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCoalescer
import dev.chungjungsoo.gptmobile.data.diagnostics.ParsedMetadataObservation
import dev.chungjungsoo.gptmobile.data.diagnostics.ParsedMetadataObservation.Outcome
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.EOFException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlamaMetadataDiagnosticsTest {
    private class Capture {
        var now = 0L
        val coalescer = DiagnosticCoalescer { now }
        val observations = mutableListOf<ParsedMetadataObservation>()
        val epochs = mutableListOf<Long>()
        val records = mutableListOf<Triple<String, String, String>>()
        fun record(epoch: Long, observation: ParsedMetadataObservation) {
            epochs += epoch
            observations += observation
            records += coalescer.acceptMetadata(epoch, observation)
        }
    }

    private fun props(context: Int = 8192, model: String = "selected-private-model") =
        """{"model_alias":"$model","build_info":"fixture","chat_template":"plain","default_generation_settings":{"n_ctx":$context},"ignored":"private-payload-canary"}"""

    @Test fun onlyParsedExactModelCapacityCoalescesAndEveryRefreshStillExecutes() = runBlocking {
        val capture = Capture()
        var body = props()
        var status = HttpStatusCode.OK
        var physicalReads = 0
        HttpClient(
            MockEngine { request ->
                physicalReads++
                assertEquals("/props", request.url.encodedPath)
                assertEquals("false", request.url.parameters["autoload"])
                respond(body, status)
            }
        ).use { http ->
            val config = ProviderRequestConfig("http://127.0.0.1:29860/v1", "private-token", profileUid = "private-profile")
            val repository = LlamaCapacityRepository({ http }, now = { capture.now }, captureDiagnostic = { 9 }, recordMetadata = capture::record)
            repeat(3) {
                repository.invalidate()
                capture.now++
                assertNotNull(repository.discover(config, "selected-private-model"))
            }
            assertEquals(3, physicalReads)
            assertEquals(3, capture.observations.size)
            assertEquals(1, capture.records.size)
            repository.discover(config, "selected-private-model")
            assertEquals(3, physicalReads)
            assertEquals(3, capture.observations.size)

            body = props(context = 16384)
            repository.invalidate()
            assertEquals(16384L, repository.discover(config, "selected-private-model")?.contextTokens)
            assertEquals(3, capture.records.size)
            assertTrue(capture.records[1].second.contains("omittedDetailCount=2"))
            assertTrue(capture.observations[0].valueHash != capture.observations[3].valueHash)

            for (unverified in listOf(props().replace("\"model_alias\":\"selected-private-model\",", ""), "{}", "not-json")) {
                body = unverified
                repository.invalidate()
                repository.discover(config, "selected-private-model")
                assertEquals(Outcome.UNVERIFIED, capture.observations.last().outcome)
            }
            status = HttpStatusCode.ServiceUnavailable
            repeat(2) {
                repository.invalidate()
                assertNull(repository.discover(config, "selected-private-model"))
                assertEquals(Outcome.HTTP_REJECTED, capture.observations.last().outcome)
            }
            status = HttpStatusCode.OK
            body = props(context = 16384)
            repository.invalidate()
            assertNotNull(repository.discover(config, "selected-private-model"))
            assertTrue(capture.records.last().second.startsWith("PARSED_METADATA_OBSERVATION"))
            assertEquals(10, physicalReads)
            assertEquals(10, capture.observations.size)
            assertEquals(9, capture.records.size)
            assertTrue(capture.observations.all { it.scopeHash.matches(Regex("[a-f0-9]{64}")) })
            val exported = capture.records.joinToString { it.second }
            for (secret in listOf(config.apiUrl, "selected-private-model", "private-token", "private-profile", "private-payload-canary")) assertFalse(exported.contains(secret))
            assertTrue(capture.records.all { it.second.contains("inference=UNOBSERVED") })
        }
    }

    @Test fun cancellationAndReadFailureRemainIndividualAndCancellationPropagates() = runBlocking {
        val capture = Capture()
        val cancellation = CancellationException("private-cancellation-detail")
        var failure: Exception? = null
        HttpClient(
            MockEngine {
                failure?.let { throw it }
                respond(props())
            }
        ).use { http ->
            val repository = LlamaCapacityRepository({ http }, captureDiagnostic = { 4 }, recordMetadata = capture::record)
            val config = ProviderRequestConfig("http://127.0.0.1:29861/v1", null)
            assertNotNull(repository.discover(config, "selected-private-model"))
            repository.invalidate()
            assertNotNull(repository.discover(config, "selected-private-model"))
            failure = cancellation
            repeat(2) {
                repository.invalidate()
                val caught = try {
                    repository.discover(config, "selected-private-model")
                    null
                } catch (cancelled: CancellationException) {
                    cancelled
                }
                // Coroutine stack recovery can copy the exception but retains its cause.
                assertNotNull(caught)
                assertTrue(generateSequence(caught as Throwable?) { it.cause }.any { it === cancellation })
            }
            failure = EOFException("private-transport-detail")
            repeat(2) {
                repository.invalidate()
                assertNull(repository.discover(config, "selected-private-model"))
            }
            assertEquals(listOf(Outcome.CAPACITY_VALIDATED, Outcome.CAPACITY_VALIDATED, Outcome.CANCELLED, Outcome.CANCELLED, Outcome.READ_FAILED, Outcome.READ_FAILED), capture.observations.map { it.outcome })
            assertEquals(6, capture.records.size)
            assertTrue(capture.records[1].second.contains("omittedDetailCount=1"))
            assertTrue(capture.coalescer.drain(4).isEmpty())
            assertFalse(capture.records.joinToString().contains("private-cancellation-detail"))
            assertFalse(capture.records.joinToString().contains("private-transport-detail"))
        }
    }

    @Test fun observerRetainsOriginalCaptureAndDisabledOrFailingDiagnosticsDoNotChangeResults() = runBlocking {
        var epoch: Long? = 20
        val capture = Capture()
        HttpClient(
            MockEngine {
                epoch = 21
                respond(props())
            }
        ).use { http ->
            val config = ProviderRequestConfig("http://127.0.0.1:29862/v1", null)
            val repository = LlamaCapacityRepository({ http }, captureDiagnostic = { epoch }, recordMetadata = capture::record)
            assertNotNull(repository.discover(config, "selected-private-model"))
            assertEquals(listOf(20L), capture.epochs)
            epoch = null
            repository.invalidate()
            assertNotNull(repository.discover(config, "selected-private-model"))
            assertEquals(1, capture.observations.size)
            val unavailableSink = LlamaCapacityRepository({ http }, captureDiagnostic = { 21 }, recordMetadata = { _, _ -> error("diagnostic sink unavailable") })
            assertNotNull(unavailableSink.discover(config, "selected-private-model"))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun metadataDeadlineIsReportedSeparatelyFromCallerCancellation() = runTest {
        val capture = Capture()
        val engine = MockEngine(
            MockEngineConfig().apply {
                dispatcher = UnconfinedTestDispatcher(testScheduler)
                addHandler {
                    delay(10_000)
                    respond(props())
                }
            }
        )
        HttpClient(engine).use { http ->
            val repository = LlamaCapacityRepository({ http }, captureDiagnostic = { 1 }, recordMetadata = capture::record)
            assertNull(repository.discover(ProviderRequestConfig("http://127.0.0.1:29863/v1", null), "selected-private-model"))
            assertEquals(listOf(Outcome.TIMED_OUT), capture.observations.map { it.outcome })
            assertEquals(1, capture.records.size)
        }
    }

    @Test fun gatewayParsingCoalescesStableCapacityButRetainsReasoningAndFreshnessTransitions() = runBlocking {
        val capture = Capture()
        val instance = "a".repeat(32)
        var age: Long? = 8
        var control = "UNSUPPORTED"
        var physicalReads = 0
        HttpClient(
            MockEngine { request ->
                assertEquals("/v1/gateway/capabilities", request.url.encodedPath)
                physicalReads++
                val ageField = age?.let { ",\"observationAgeMs\":$it" }.orEmpty()
                respond(
                    """{"contractVersion":1,"instanceId":"$instance","selectedModel":{
                    "schema":"gptmobile.gateway.selected-model.v1","schemaVersion":1,"requestedModel":"selected-private-model",
                    "reportedModel":"selected-private-model","limitsVerified":true,"contextTokens":8192,"outputLimitSource":"context_capacity",
                    "capabilityRevision":"${"b".repeat(64)}","observedAtMillis":${1700000000000L + physicalReads},
                    "evidenceOrigin":"GATEWAY_OBSERVED_PROVIDER_METADATA","reasoningControlState":"$control"$ageField}}""",
                    headers = headersOf("X-Gateway-Instance-ID", instance)
                )
            }
        ).use { http ->
            val config = ProviderRequestConfig("http://127.0.0.1:29864/v1", null)
            GatewayClientDiagnostics.observeInstance(config, instance)
            val repository = LlamaCapacityRepository({ http }, now = { capture.now }, captureDiagnostic = { 5 }, recordMetadata = capture::record)
            repeat(3) {
                repository.invalidate()
                age = 8L + it
                capture.now++
                assertNotNull(repository.gatewayObservation(config, "selected-private-model")?.capacity)
            }
            assertEquals(3, physicalReads)
            assertEquals(1, capture.records.size)
            control = "UNRECOGNIZED"
            repository.invalidate()
            assertNotNull(repository.gatewayObservation(config, "selected-private-model")?.capacity)
            assertEquals(3, capture.records.size)
            assertTrue(capture.records[1].second.contains("omittedDetailCount=2"))
            age = 20_000
            repeat(2) {
                repository.invalidate()
                assertNull(repository.gatewayObservation(config, "selected-private-model")?.capacity)
                assertEquals(Outcome.UNVERIFIED, capture.observations.last().outcome)
            }
            age = null
            repository.invalidate()
            assertNotNull(repository.gatewayObservation(config, "selected-private-model")?.capacity)
            assertEquals(Outcome.UNVERIFIED, capture.observations.last().outcome)
            assertEquals(7, physicalReads)
            assertEquals(6, capture.records.size)
            assertTrue(capture.coalescer.drain(5).isEmpty())
        }
    }
}

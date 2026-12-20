package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewaySavedJobObservationTest {
    @Test fun concurrentConsumersShareOneSupportedReplayAndFallBackToTheOriginalResultAfterLoss() = runBlocking {
        Fixture("loss").use { fixture ->
            fixture.events = "data: {\"job_id\":\"saved\",\"sequence\":8,\"generation\":\"first\",\"event\":\"tool_completed\",\"status\":\"running\"}\n\ndata: invalid-json\n\n"
            val gate = CompletableDeferred<Unit>()
            fixture.capabilityGate = gate
            val first = async { fixture.api.observeSavedJobResult("saved", 7, fixture.config) }
            val second = async { fixture.api.observeSavedJobResult("saved", 7, fixture.config.copy(profileUid = "jobs")) }
            gate.complete(Unit)
            assertEquals("completed", first.await()?.status)
            assertEquals("completed", second.await()?.status)
            assertEquals(listOf("capabilities", "events", "result"), fixture.routes)
            assertEquals("7", fixture.cursor)
            val state = fixture.api.jobObservation("saved", fixture.config)
            assertEquals(8, state.progressRevision)
            assertEquals(GatewayJobStreamState.LOST, state.streamState)
            assertTrue(state.terminal)
            assertEquals(GatewayJobWaitReason.TERMINAL, state.waitReason)
            assertNull(state.nextObservationAtMillis)
        }
    }

    @Test fun unsupportedResumeUsesOnlyTheCoordinatedResultAndDoesNotInventHeartbeatOrProgress() = runBlocking {
        Fixture("unsupported").use { fixture ->
            fixture.supportsResume = false
            fixture.api.observeSavedJobResult("saved", 7, fixture.config)
            assertEquals(listOf("capabilities", "result"), fixture.routes)
            val state = fixture.api.jobObservation("saved", fixture.config)
            assertEquals(GatewayJobStreamState.UNSUPPORTED, state.streamState)
            assertNull(state.progressRevision)
            assertNull(state.heartbeatAgeMillis)
        }
    }

    @Test fun unavailableOptionalCapabilitiesCannotHideTheOriginalSavedResult() = runBlocking {
        Fixture("capability-unavailable").use { fixture ->
            fixture.capabilityStatus = HttpStatusCode.ServiceUnavailable
            assertEquals("completed", fixture.api.observeSavedJobResult("saved", 7, fixture.config)?.status)
            assertEquals(listOf("capabilities", "result"), fixture.routes)
            assertEquals(GatewayJobStreamState.CAPABILITY_UNAVAILABLE, fixture.api.jobObservation("saved", fixture.config).streamState)
        }
    }

    @Test fun replayRetryAfterDefersEveryConsumerWithoutBlockingOrReplayingTheRequest() = runBlocking {
        Fixture("retry-after").use { fixture ->
            fixture.eventStatus = HttpStatusCode.TooManyRequests
            fixture.eventRetryAfter = "10"
            assertNull(fixture.api.observeSavedJobResult("saved", 0, fixture.config))
            assertEquals(10_000L, fixture.api.jobObservation("saved", fixture.config).nextObservationDelayMillis)
            assertEquals(GatewayJobWaitReason.RETRY_AFTER, fixture.api.jobObservation("saved", fixture.config).waitReason)
            assertTrue(fixture.api.jobObservation("saved", fixture.config).resultReadDeferred)
            fixture.elapsed = 9_999L
            assertNull(fixture.api.observeSavedJobResult("saved", 0, fixture.config.copy(profileUid = "jobs")))
            assertEquals(listOf("capabilities", "events"), fixture.routes)
            fixture.elapsed = 10_000L
            assertEquals("completed", fixture.api.observeSavedJobResult("saved", 0, fixture.config)?.status)
            assertFalse(fixture.api.jobObservation("saved", fixture.config).resultReadDeferred)
            assertEquals(listOf("capabilities", "events", "result"), fixture.routes)
        }
    }

    @Test fun saturatedReplayCannotStarveTheSavedResultOnTheNextRecoveryPass() = runBlocking {
        Fixture("saturated").use { fixture ->
            fixture.eventStatus = HttpStatusCode.TooManyRequests
            fixture.eventRetryAfter = "2"
            assertNull(fixture.api.observeSavedJobResult("saved", 0, fixture.config))
            assertTrue(fixture.api.jobObservation("saved", fixture.config).resultReadDeferred)

            // The recovery monitor wakes well after both the server and stream cooldowns.
            fixture.elapsed = 60_000L
            val first = async { fixture.api.observeSavedJobResult("saved", 0, fixture.config) }
            val second = async { fixture.api.observeSavedJobResult("saved", 0, fixture.config.copy(profileUid = "jobs")) }
            assertEquals("completed", first.await()?.status)
            assertEquals("completed", second.await()?.status)
            assertEquals(listOf("capabilities", "events", "result"), fixture.routes)
            assertFalse(fixture.api.jobObservation("saved", fixture.config).resultReadDeferred)
        }
    }

    @Test fun changedAuthorityAtTheReplayResponseCannotPublishProgressOrReadTheSavedResult() = runBlocking {
        Fixture("authority").use { fixture ->
            var allowed = true
            fixture.onEvents = { allowed = false }
            val outcome = runCatching { fixture.api.observeSavedJobResult("saved", 0, fixture.config) { check(allowed) } }
            assertTrue(outcome.exceptionOrNull() is GatewayJobObservationAuthorityException)
            assertEquals(listOf("capabilities", "events"), fixture.routes)
            assertNull(fixture.api.jobObservation("saved", fixture.config).progressRevision)
            assertFalse(fixture.api.jobObservation("saved", fixture.config).terminal)
        }
    }

    @Test fun foreignJobEventsNeverBecomeProgressEvidenceAndFallbackReadsOnlyTheRetainedJob() = runBlocking {
        Fixture("foreign").use { fixture ->
            fixture.events = "data: {\"job_id\":\"other\",\"sequence\":99,\"status\":\"completed\"}\n\n"
            assertEquals("saved", fixture.api.observeSavedJobResult("saved", 0, fixture.config)?.jobId)
            val state = fixture.api.jobObservation("saved", fixture.config)
            assertNull(state.progressRevision)
            assertEquals(GatewayJobStreamState.LOST, state.streamState)
        }
    }

    @Test fun heartbeatOnlyStreamHasLivenessWithoutMeaningfulProgress() = runBlocking {
        Fixture("heartbeat").use { fixture ->
            fixture.events = ": gateway-keepalive\n\ndata: {\"job_id\":\"saved\",\"sequence\":1,\"event\":\"waiting_heartbeat\"}\n\n"
            fixture.api.observeSavedJobResult("saved", 0, fixture.config)
            val state = fixture.api.jobObservation("saved", fixture.config)
            assertNotNull(state.heartbeatAgeMillis)
            assertNull(state.progressAgeMillis)
            assertNull(state.progressRevision)
        }
    }

    @Test fun quietStreamEndsItsBoundedSliceAndLeavesNoAutonomousReaderOrMutation() = runBlocking {
        Fixture("quiet").use { fixture ->
            fixture.quiet = ByteChannel()
            assertEquals("completed", fixture.api.observeSavedJobResult("saved", 0, fixture.config)?.status)
            assertEquals(GatewayJobStreamState.SLICE_COMPLETE, fixture.api.jobObservation("saved", fixture.config).streamState)
            fixture.api.observeSavedJobResult("saved", 0, fixture.config)
            assertEquals(listOf("capabilities", "events", "result"), fixture.routes)
        }
    }

    @Test fun missingReplaySequenceReadsTheOriginalSavedResult() = runBlocking {
        Fixture("gap").use { fixture ->
            fixture.events = """data: {"job_id":"saved","sequence":10,"generation":"first","event":"tool_completed"}""" + "\n\n"
            assertEquals("completed", fixture.api.observeSavedJobResult("saved", 8, fixture.config)?.status)
            assertEquals(listOf("capabilities", "events", "result"), fixture.routes)
            assertNull(fixture.api.jobObservation("saved", fixture.config).progressRevision)
        }
    }

    @Test fun terminalEnvelopeAtTheLastProgressCursorIsStillDelivered() = runBlocking {
        Fixture("terminal-cursor").use { fixture ->
            fixture.events = """
                data: {"job_id":"saved","sequence":9,"generation":"first","event":"tool_completed","status":"running"}

                data: {"job_id":"saved","sequence":9,"generation":"first","event":"job_terminal","status":"completed"}

            """.trimIndent() + "\n\n"
            val observed = fixture.api.resumeEvents("saved", 8, 5, fixture.config, "first").toList()
            assertEquals(listOf("tool_completed", "job_terminal"), observed.map { it.event })
            assertEquals(listOf("events"), fixture.routes)
        }
    }

    private class Fixture(name: String) : AutoCloseable {
        val config = ProviderRequestConfig("https://saved-observer-$name.example/v1", "fixture-token", profileUid = "chat")
        var supportsResume = true
        var capabilityStatus = HttpStatusCode.OK
        var elapsed = 0L
        var eventStatus = HttpStatusCode.OK
        var eventRetryAfter: String? = null
        var events = "data: {\"job_id\":\"saved\",\"sequence\":1,\"event\":\"started\",\"status\":\"running\"}\n\n"
        var onEvents: () -> Unit = {}
        var capabilityGate: CompletableDeferred<Unit>? = null
        var quiet: ByteChannel? = null
        var cursor: String? = null
        val routes = mutableListOf<String>()
        private val http = HttpClient(
            MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                assertEquals("Bearer fixture-token", request.headers[HttpHeaders.Authorization])
                val route = request.url.encodedPath.substringAfterLast('/')
                routes += route
                when (route) {
                    "capabilities" -> {
                        capabilityGate?.await()
                        respond("""{"version":"18.0.0","supports_resume":$supportsResume,"supports_result_recovery":true}""", capabilityStatus)
                    }
                    "events" -> {
                        assertTrue(request.url.encodedPath.endsWith("/jobs/saved/events"))
                        cursor = request.url.parameters["after_sequence"]
                        onEvents()
                        val headers = headersOf(HttpHeaders.ContentType to listOf("text/event-stream"), HttpHeaders.RetryAfter to listOfNotNull(eventRetryAfter))
                        quiet?.let { respond(it, eventStatus, headers) } ?: respond(events, eventStatus, headers)
                    }
                    "result" -> {
                        assertTrue(request.url.encodedPath.endsWith("/jobs/saved/result"))
                        respond("""{"job_id":"saved","status":"completed","content":"Retained answer","result_quality":"complete","terminal":true,"result_available":true,"continuation_allowed":false,"job":{"job_id":"saved","model":"model"}}""", HttpStatusCode.OK)
                    }
                    else -> error("Unexpected observation route: $route")
                }
            }
        ) { install(HttpTimeout) }
        private val network = mockk<NetworkClient>().also {
            every { it() } returns http
            every { it.gatewayReadClient() } returns http
        }
        val api = GatewayAPIImpl(network, GatewayJobPollCoordinator({ elapsed }, { elapsed }))
        override fun close() {
            quiet?.cancel(null)
            http.close()
        }
    }
}

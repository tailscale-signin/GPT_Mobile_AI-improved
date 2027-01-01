package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics
import dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots
import dev.chungjungsoo.gptmobile.data.network.LocalEndpointConnectionPolicy
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.NetworkFailureKind
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.SseUtils
import dev.chungjungsoo.gptmobile.data.network.boundedMetadata
import dev.chungjungsoo.gptmobile.data.network.networkFailureKind
import dev.chungjungsoo.gptmobile.util.applyPlatformStreamingTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.utils.io.readLine
import io.ktor.utils.io.readUTF8Line
import java.util.WeakHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

class GatewayAPIImpl internal constructor(
    private val networkClient: NetworkClient,
    private val jobPolls: GatewayJobPollCoordinator = GatewayJobPollCoordinator.forNetwork(networkClient),
    private val pairedRequests: GatewayPairedRequestSource? = null
) : GatewayAPI {
    override suspend fun getCrawlerCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean): GatewayCrawlerCapabilities? = GatewayCrawlerClient(networkClient).capabilities(config)
    private data class CapabilityAttempt(val runtimeIdentity: String, val readRevision: Long, val value: GatewayCapabilities? = null)
    private val readSupervisor = synchronized(supervisors) {
        supervisors.getOrPut(networkClient) {
            GatewayReadSupervisor<CapabilityAttempt>(isTransient = { error ->
                error is GatewayCapabilityDiscoveryException &&
                    GatewayCapabilityFailureEvidence.eligibleForWait(error) &&
                    generateSequence<Throwable>(error) { it.cause?.takeUnless { cause -> cause === it } }
                        .take(16).none { it is dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException }
            })
        }
    }
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /** Null means a definite unsupported endpoint; transport/auth failures must not remove isolation controls. */
    override suspend fun getCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean): GatewayCapabilities? {
        val caller = kotlinx.coroutines.currentCoroutineContext()
        val owned = caller[GatewayCapabilityReadContext]?.requireOwnedFreshRead == true
        val resume = kotlinx.coroutines.currentCoroutineContext()[GatewayCapabilityResumeContext]
        resume?.validate(config)
        val networkEpoch = dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch
        val refresh = forceRefresh || resume != null
        val route = GatewayClientDiagnostics.routeIdentity(config)
        val owner = if (config.gatewayOwnerControl || config.requiresPairedGateway) pairedRequests?.identity(config) else null
        val key = "${gatewayJobObservationIdentity(config)}|$owner|${dev.chungjungsoo.gptmobile.data.research.researchHash(config.profileRevision.orEmpty())}|$networkEpoch"
        val authority = "$key|${dev.chungjungsoo.gptmobile.data.research.researchHash(config.profileUid.orEmpty())}"
        val attempt = try {
            readSupervisor.read(
                authority,
                refresh = refresh,
                // A resume requires a new observation, but compatible waiters
                // can share the in-flight refresh. Each validates its own
                // checkpoint before admission and again before dispatch.
                owned = owned || caller[dev.chungjungsoo.gptmobile.data.network.LocalMetadataReadAttempt] != null,
                cacheMillis = 4_000,
                rejectionMillis = 2_000,
                isCurrent = {
                    it.runtimeIdentity == GatewayClientDiagnostics.runtimeEpoch(config) &&
                        it.readRevision == GatewayCapabilityReadRevisions.current(route) &&
                        (it.value != null || GatewaySurfacePolicy.shared.rememberedStatus(GatewaySurfacePolicy.identity(config), GatewaySurfacePolicy.Surface.CAPABILITIES) != null)
                }
            ) {
                if (refresh) dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.checkAgain(config.apiUrl)
                val value = try {
                    readCapabilities(config, refresh || owned)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: GatewayCapabilityDiscoveryException) {
                    // A failed physical recheck supersedes earlier successful
                    // observations on this route, including other client instances.
                    GatewayCapabilityReadRevisions.observed(route)
                    throw failure
                }
                CapabilityAttempt(value?.instanceId ?: GatewayClientDiagnostics.runtimeEpoch(config), GatewayCapabilityReadRevisions.observed(route), value)
            }
        } catch (open: GatewayReadCircuitOpen) {
            throw GatewayCapabilityDiscoveryException(
                "GATEWAY_CAPABILITY_UNAVAILABLE: Gateway connection checks are cooling down. Retry after ${(open.remainingMillis + 999) / 1000}s.",
                open.cause
            )
        }
        if (resume != null) {
            if (attempt.value == null) throw GatewayCapabilityDiscoveryException("GATEWAY_CAPABILITY_UNAVAILABLE: The saved Gateway request requires fresh capability evidence; no inference was sent.")
            resume.observedFresh(config, networkEpoch)
        }
        if (attempt.value?.principalId?.startsWith("paired:") == true && owner == null) {
            throw GatewayCapabilityDiscoveryException("GATEWAY_ACCOUNT_CHANGED: Confirm the original owner connection in Gateway settings.")
        }
        return attempt.value
    }

    private suspend fun readCapabilities(config: ProviderRequestConfig, forceRefresh: Boolean): GatewayCapabilities? {
        val surfaceIdentity = GatewaySurfacePolicy.identity(config)
        if (forceRefresh) {
            GatewaySurfacePolicy.shared.invalidate(surfaceIdentity, GatewaySurfacePolicy.Surface.CAPABILITIES)
        } else if (GatewaySurfacePolicy.shared.rememberedStatus(surfaceIdentity, GatewaySurfacePolicy.Surface.CAPABILITIES) != null) {
            return null
        }
        val endpoint = config.buildEndpoint("gateway/capabilities")
        return try {
            val responseBody = LocalEndpointConnectionPolicy.probe(endpoint, networkClient::evictIdleConnections) {
                gatewayClientExchange(config, "capabilities", safeRead = true) { requestHeaders ->
                    val paired = pairedRequests.ownerRequest(config, "GET", "/gateway/capabilities")
                    paired.withConnection {
                        (paired?.http ?: networkClient.gatewayReadClient()).prepareGet(paired?.endpoint ?: endpoint) {
                            (paired?.token ?: config.token)?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                            (paired?.requestHeaders(requestHeaders) ?: requestHeaders).forEach { (key, value) -> header(key, value) }
                            if (LocalEndpointConnectionPolicy.freshConnection(paired?.endpoint ?: endpoint)) header(HttpHeaders.Connection, "close")
                            accept(ContentType.Application.Json)
                            timeout {
                                connectTimeoutMillis = CAPABILITY_CONNECT_TIMEOUT_MS
                                requestTimeoutMillis = CAPABILITY_REQUEST_TIMEOUT_MS
                                socketTimeoutMillis = CAPABILITY_REQUEST_TIMEOUT_MS
                            }
                        }.execute { response ->
                            GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                            GatewaySurfacePolicy.shared.observe(GatewaySurfacePolicy.identity(config), GatewaySurfacePolicy.Surface.CAPABILITIES, response.status.value)
                            when {
                                response.status.value in setOf(404, 501) -> null
                                response.status.isSuccess() -> response.boundedMetadata(256 * 1024)
                                else -> throw GatewayCapabilityDiscoveryException("GATEWAY_CAPABILITY_UNAVAILABLE: The selected connection could not verify gateway controls (HTTP ${response.status.value}). Check the connection and retry; no model request was sent.", httpStatus = response.status.value)
                            }
                        }
                    }
                }
            } ?: return null
            decodeCapabilities(responseBody).also {
                if (it.version.isNullOrBlank() && it.gatewayVersion.isNullOrBlank()) {
                    throw GatewayCapabilityDiscoveryException(
                        "GATEWAY_CAPABILITY_UNAVAILABLE: The selected connection returned an unverified gateway capability document. No model request was sent.",
                        decodeReason = "MISSING_REQUIRED_FIELD"
                    )
                }
                GatewayClientDiagnostics.observeInstance(config, it.instanceId)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: GatewayCapabilityDiscoveryException) {
            throw failure
        } catch (failure: Exception) {
            throw GatewayCapabilityDiscoveryException("GATEWAY_CAPABILITY_UNAVAILABLE: Gateway control discovery did not complete on the selected connection. Check the connection and retry; no model request was sent.", failure)
        }
    }

    private fun decodeCapabilities(body: String): GatewayCapabilities = try {
        json.decodeFromString<GatewayCapabilities>(body)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Decoder exception messages can contain literal values and whole input
        // excerpts. Inspect only the known schema; never retain that raw cause.
        val document = try {
            json.parseToJsonElement(body)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            rejectCapabilities(GatewayCapabilityDecodeIssue("MALFORMED_JSON", "$"))
        }
        val issue = GatewayCapabilityShapeDiagnostic(json).find(document, GatewayCapabilities.serializer().descriptor)
            ?: GatewayCapabilityDecodeIssue("SCHEMA_MISMATCH", "$")
        rejectCapabilities(issue)
    }

    private fun rejectCapabilities(issue: GatewayCapabilityDecodeIssue): Nothing {
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Gateway", "CAPABILITY_DECODE_REJECTED · reason=${issue.reason} · field=${issue.fieldPath}", "W")
        throw GatewayCapabilityDiscoveryException(
            "GATEWAY_CAPABILITY_UNAVAILABLE: The selected connection returned an invalid gateway capability document (reason=${issue.reason}, field=${issue.fieldPath}). Check or update that gateway; no model request was sent.",
            decodeReason = issue.reason,
            fieldPath = issue.fieldPath
        )
    }

    override fun resumeEvents(
        jobId: String,
        afterSequence: Int,
        timeoutSeconds: Int,
        config: ProviderRequestConfig,
        expectedGeneration: String?
    ): Flow<GatewayProgress> = replayEvents(jobId, afterSequence, timeoutSeconds, config, expectedGeneration, boundedReplay = false) {}.onCompletion { failure ->
        val state = when (failure) {
            null -> GatewayJobStreamState.ENDED
            is CancellationException -> GatewayJobStreamState.CANCELLED
            else -> GatewayJobStreamState.LOST
        }
        jobPolls.streamState(gatewayJobObservationIdentity(config), jobId, gatewayJobObservationEpoch(config), state)
    }

    private fun replayEvents(
        jobId: String,
        afterSequence: Int,
        timeoutSeconds: Int,
        config: ProviderRequestConfig,
        expectedGeneration: String?,
        boundedReplay: Boolean,
        validateAuthority: suspend () -> Unit
    ): Flow<GatewayProgress> = flow {
        require(jobId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid Gateway job identifier." }
        require(expectedGeneration == null || expectedGeneration.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
            "Invalid Gateway generation identifier."
        }
        val generationQuery = expectedGeneration?.let { "&generation=$it" }.orEmpty()
        val endpoint = config.buildEndpoint("gateway/jobs/$jobId/events?after_sequence=${afterSequence.coerceAtLeast(0)}$generationQuery")
        val cursor = GatewayReplayCursor(jobId, afterSequence, expectedGeneration, boundedReplay)
        val identity = gatewayJobObservationIdentity(config)
        validateAuthority()
        jobPolls.awaitReadPermission(identity, jobId)
        validateAuthority()
        gatewayClientExchange(config, "job", safeRead = true) { requestHeaders ->
            val paired = pairedRequests.ownerRequest(config, "GET", "/gateway/jobs/$jobId/events?after_sequence=${afterSequence.coerceAtLeast(0)}$generationQuery")
            paired.withConnection {
                (paired?.http ?: networkClient()).prepareGet(paired?.endpoint ?: endpoint) {
                    applyPlatformStreamingTimeout(timeoutSeconds)
                    accept(ContentType.Text.EventStream)
                    (paired?.token ?: config.token)?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                    (paired?.requestHeaders(requestHeaders) ?: requestHeaders).forEach { (key, value) -> header(key, value) }
                }.execute { response ->
                    validateAuthority()
                    GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                    jobPolls.streamResponse(identity, jobId, response.headers[HttpHeaders.RetryAfter])
                    if (!response.status.isSuccess()) {
                        throw GatewayEventReplayException("Gateway event replay failed with HTTP ${response.status.value}.")
                    }
                    jobPolls.streamState(identity, jobId, gatewayJobObservationEpoch(config), GatewayJobStreamState.ACTIVE)

                    val channel = response.bodyAsChannel()
                    var remainingCharacters = 1024 * 1024
                    var remainingLines = 1024
                    while (!channel.isClosedForRead) {
                        @Suppress("DEPRECATION")
                        val line = (if (boundedReplay) channel.readUTF8Line(64 * 1024) else channel.readLine()) ?: break
                        if (boundedReplay) {
                            remainingCharacters -= line.length + 1
                            remainingLines--
                            if (remainingCharacters < 0 || remainingLines < 0) throw GatewayEventReplayException("Gateway replay reached its bounded observation slice.")
                        }
                        validateAuthority()
                        if (line.startsWith(":")) {
                            jobPolls.heartbeat(identity, jobId)
                            continue
                        }
                        val data = SseUtils.extractSseData(line) ?: continue
                        if (data == "[DONE]") break

                        val progress = try {
                            json.decodeFromString<GatewayProgress>(data)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (failure: Exception) {
                            throw GatewayEventReplayException("Gateway returned an unreadable replay event.", failure)
                        }
                        if (!cursor.accept(progress)) continue
                        jobPolls.observeProgress(identity, jobId, progress)
                        emit(progress)
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun observeSavedJobResult(jobId: String, afterSequence: Int, config: ProviderRequestConfig, validateAuthority: suspend () -> Unit): GatewayJobResult? {
        require(jobId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid Gateway job identifier." }
        val identity = gatewayJobObservationIdentity(config)
        val authority: suspend () -> Unit = {
            try {
                validateAuthority()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                jobPolls.invalidate(identity, jobId)
                throw GatewayJobObservationAuthorityException(failure)
            }
        }
        authority()
        return jobPolls.read(
            identity,
            jobId,
            { gatewayJobObservationEpoch(config) },
            beforeLoad = {
                authority()
                if (jobPolls.beginStream(identity, jobId, gatewayJobObservationEpoch(config))) {
                    var state = GatewayJobStreamState.CAPABILITY_UNAVAILABLE
                    try {
                        val capability = getCapabilities(config)
                        authority()
                        if (capability?.supportsResume == true) {
                            val (sequence, generation) = jobPolls.cursor(identity, jobId, afterSequence)
                            state = GatewayJobStreamState.SLICE_COMPLETE
                            val ended = withTimeoutOrNull(5_000L) {
                                replayEvents(jobId, sequence, 5, config, generation, boundedReplay = true, validateAuthority = authority)
                                    .takeWhile { it.resultAvailable != true && it.replayGap != true && it.generationChanged != true && it.status?.lowercase() !in GatewayProgressWire.terminalStatuses && !it.status.equals("waiting_for_client_tool", ignoreCase = true) }
                                    .take(128)
                                    .collect {}
                                true
                            }
                            if (ended == true) state = GatewayJobStreamState.ENDED
                        } else {
                            state = GatewayJobStreamState.UNSUPPORTED
                        }
                    } catch (cancelled: CancellationException) {
                        state = GatewayJobStreamState.CANCELLED
                        throw cancelled
                    } catch (changed: GatewayJobObservationAuthorityException) {
                        state = GatewayJobStreamState.AUTHORITY_CHANGED
                        throw changed
                    } catch (_: Exception) {
                        if (state != GatewayJobStreamState.CAPABILITY_UNAVAILABLE) state = GatewayJobStreamState.LOST
                    } finally {
                        jobPolls.streamState(identity, jobId, gatewayJobObservationEpoch(config), state)
                    }
                }
                authority()
                jobPolls.remaining(identity, jobId) == 0L
            }
        ) { received ->
            authority()
            readJobResult(jobId, config, received, authority)
        }.also { authority() }
    }

    override fun jobObservation(jobId: String, config: ProviderRequestConfig): GatewayJobObservation {
        require(jobId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid Gateway job identifier." }
        return jobPolls.snapshot(gatewayJobObservationIdentity(config), jobId, gatewayJobObservationEpoch(config))
    }

    override fun observeJobState(jobId: String, config: ProviderRequestConfig): Flow<GatewayJobObservation> {
        require(jobId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid Gateway job identifier." }
        return jobPolls.observations(gatewayJobObservationIdentity(config), jobId) { gatewayJobObservationEpoch(config) }
    }

    override suspend fun getJobResult(
        jobId: String,
        config: ProviderRequestConfig
    ): GatewayJobResult? {
        require(jobId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid Gateway job identifier." }
        return jobPolls.read(gatewayJobObservationIdentity(config), jobId, { gatewayJobObservationEpoch(config) }) { received ->
            readJobResult(jobId, config, received)
        }
    }

    private suspend fun readJobResult(
        jobId: String,
        config: ProviderRequestConfig,
        received: (GatewayJobPollResponse) -> Unit,
        validateAuthority: suspend () -> Unit = {}
    ): GatewayJobResult? {
        val endpoint = config.buildEndpoint("gateway/jobs/$jobId/result")
        return try {
            LocalEndpointConnectionPolicy.probe(endpoint, networkClient::evictIdleConnections) {
                jobPolls.awaitReadPermission(gatewayJobObservationIdentity(config), jobId)
                validateAuthority()
                gatewayClientExchange(config, "job", safeRead = true) { requestHeaders ->
                    val paired = pairedRequests.ownerRequest(config, "GET", "/gateway/jobs/$jobId/result")
                    paired.withConnection {
                        (paired?.http ?: networkClient.gatewayReadClient()).prepareGet(paired?.endpoint ?: endpoint) {
                            (paired?.token ?: config.token)?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                            (paired?.requestHeaders(requestHeaders) ?: requestHeaders).forEach { (key, value) -> header(key, value) }
                            if (LocalEndpointConnectionPolicy.freshConnection(paired?.endpoint ?: endpoint)) header(HttpHeaders.Connection, "close")
                            accept(ContentType.Application.Json)
                            timeout {
                                connectTimeoutMillis = RECOVERY_CONNECT_TIMEOUT_MS
                                requestTimeoutMillis = RECOVERY_REQUEST_TIMEOUT_MS
                                socketTimeoutMillis = RECOVERY_REQUEST_TIMEOUT_MS
                            }
                        }.execute { response ->
                            var bodyCharacters = 0
                            try {
                                validateAuthority()
                                GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                                when {
                                    response.status.isSuccess() -> {
                                        val body = response.boundedMetadata(4 * 1024 * 1024)
                                        validateAuthority()
                                        bodyCharacters = body.length
                                        val saved = try {
                                            decodeGatewayJobResult(json, body)
                                        } catch (failure: kotlinx.serialization.SerializationException) {
                                            // Legacy 202 endpoints can omit their envelope. Keep only
                                            // transport-level waiting; never invent handoff or completion proof.
                                            if (response.status == HttpStatusCode.Accepted) return@execute GatewayJobResult(jobId = jobId, status = "RUNNING")
                                            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Gateway", "SAVED_RESULT_READ_OUTCOME · jobId=$jobId · outcome=INVALID_RESPONSE · http=${response.status.value}", "W")
                                            return@execute null
                                        }
                                        if (saved.jobId != jobId || saved.job?.jobId?.let { it != jobId } == true) {
                                            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Gateway", "SAVED_RESULT_READ_OUTCOME · jobId=$jobId · outcome=JOB_IDENTITY_MISMATCH · http=${response.status.value}", "W")
                                            return@execute null
                                        }
                                        if (response.status == HttpStatusCode.Accepted && saved.status.lowercase() !in setOf("queued", "pending", "running", "resuming", "waiting_for_client_tool")) {
                                            GatewayJobResult(jobId = jobId, status = "RUNNING")
                                        } else {
                                            // A waiting result can contain the original assistant call.
                                            // It is retained evidence and cannot authorize tool execution.
                                            saved
                                        }
                                    }
                                    else -> {
                                        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Gateway", "SAVED_RESULT_READ_OUTCOME · jobId=$jobId · outcome=HTTP_REJECTED · http=${response.status.value}", "W")
                                        null
                                    }
                                }
                            } finally {
                                received(GatewayJobPollResponse(response.status.value, response.headers[HttpHeaders.RetryAfter], bodyCharacters))
                            }
                        }
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (changed: GatewayJobObservationAuthorityException) {
            throw changed
        } catch (failure: Exception) {
            val kind = networkFailureKind(failure)
            val category = when (kind) {
                NetworkFailureKind.TIMEOUT -> {
                    val connect = generateSequence<Throwable>(failure) { it.cause }.take(8).any { it.javaClass.simpleName == "ConnectTimeoutException" }
                    if (connect) "connect_timeout" else "read_timeout"
                }
                NetworkFailureKind.DNS -> "dns"
                NetworkFailureKind.DISCONNECTED -> "connection"
                NetworkFailureKind.ABORTED -> "connection_closed"
                NetworkFailureKind.TLS -> "tls"
                else -> null
            }
            AppLogRecorder.recordEvent(
                "Gateway",
                "SAVED_RESULT_READ_OUTCOME",
                mapOf("jobId" to jobId, "outcome" to "READ_FAILED", "reason" to kind.code, "failure_category" to category),
                "W"
            )
            GatewayReportDiagnostics.savedResultReadFailure(config.profileUid, jobId, kind.code, category)?.let(ReportDiagnosticSnapshots::retain)
            null
        }
    }

    override suspend fun cancelJob(
        jobId: String,
        config: ProviderRequestConfig
    ): GatewayCancelResult? {
        require(jobId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid Gateway job identifier." }
        val endpoint = config.buildEndpoint("gateway/jobs/$jobId/cancel")
        jobPolls.invalidate(gatewayJobObservationIdentity(config), jobId)
        return try {
            gatewayClientExchange(config, "job", safeRead = false, method = "POST") { requestHeaders ->
                val paired = pairedRequests.ownerRequest(config, "POST", "/gateway/jobs/$jobId/cancel")
                paired.withConnection {
                    (paired?.http ?: networkClient()).preparePost(paired?.endpoint ?: endpoint) {
                        (paired?.token ?: config.token)?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                        (paired?.requestHeaders(requestHeaders) ?: requestHeaders).forEach { (key, value) -> header(key, value) }
                        accept(ContentType.Application.Json)
                        timeout {
                            connectTimeoutMillis = RECOVERY_CONNECT_TIMEOUT_MS
                            requestTimeoutMillis = RECOVERY_REQUEST_TIMEOUT_MS
                            socketTimeoutMillis = RECOVERY_REQUEST_TIMEOUT_MS
                        }
                    }.execute { response ->
                        GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                        if (!response.status.isSuccess() && response.status != HttpStatusCode.Conflict) return@execute null
                        val receipt = json.decodeFromString<GatewayCancelResult>(response.boundedMetadata(16 * 1024))
                        receipt.takeIf {
                            it.jobId == jobId && (response.status.isSuccess() || it.outcome == GatewayCancellationOutcome.UNAVAILABLE && !it.canceled && !it.cancellationRequested)
                        }
                    }
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            null
        } finally {
            jobPolls.invalidate(gatewayJobObservationIdentity(config), jobId)
        }
    }

    private companion object {
        val supervisors = WeakHashMap<NetworkClient, GatewayReadSupervisor<CapabilityAttempt>>()
        const val CAPABILITY_CONNECT_TIMEOUT_MS = 3_000L
        const val CAPABILITY_REQUEST_TIMEOUT_MS = 5_000L
        const val RECOVERY_CONNECT_TIMEOUT_MS = 5_000L
        const val RECOVERY_REQUEST_TIMEOUT_MS = 10_000L
    }
}

internal class GatewayCapabilityDiscoveryException(message: String, cause: Throwable? = null, val decodeReason: String? = null, val fieldPath: String? = null, val code: String = "GATEWAY_CAPABILITY_UNAVAILABLE", val httpStatus: Int? = null, val requestedIdentity: JsonObject? = null) : IllegalStateException(message, cause) {
    init {
        require(code in setOf("GATEWAY_CAPABILITY_UNAVAILABLE", "GATEWAY_ISOLATION_UNAVAILABLE"))
        require(httpStatus == null || httpStatus in 100..599)
    }
}

private data class GatewayCapabilityDecodeIssue(val reason: String, val fieldPath: String)

/** Diagnostic only: the real serializer decides acceptance before this bounded inspection runs. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private class GatewayCapabilityShapeDiagnostic(private val json: Json) {
    private var remaining = 256

    fun find(value: JsonElement, descriptor: kotlinx.serialization.descriptors.SerialDescriptor, path: String = "$", depth: Int = 0): GatewayCapabilityDecodeIssue? {
        if (remaining-- <= 0 || depth >= 12 || path.length > 160) return null
        if (value == JsonNull) return if (descriptor.isNullable) null else GatewayCapabilityDecodeIssue("NULL_NOT_ALLOWED", path)
        // JsonElement explicitly accepts arbitrary metadata, including nested values.
        if (descriptor.serialName == "kotlinx.serialization.json.JsonElement") return null
        return when (descriptor.kind) {
            kotlinx.serialization.descriptors.PrimitiveKind.BOOLEAN -> if ((value as? JsonPrimitive)?.booleanOrNull == null) GatewayCapabilityDecodeIssue("EXPECTED_BOOLEAN", path) else null
            kotlinx.serialization.descriptors.PrimitiveKind.INT -> if ((value as? JsonPrimitive)?.intOrNull == null) GatewayCapabilityDecodeIssue("EXPECTED_INTEGER", path) else null
            kotlinx.serialization.descriptors.PrimitiveKind.STRING -> if (value !is JsonPrimitive || !value.isString && !json.configuration.isLenient) GatewayCapabilityDecodeIssue("EXPECTED_STRING", path) else null
            kotlinx.serialization.descriptors.StructureKind.CLASS -> {
                val objectValue = value as? JsonObject ?: return GatewayCapabilityDecodeIssue("EXPECTED_OBJECT", path)
                for (index in 0 until descriptor.elementsCount) {
                    val name = descriptor.getElementName(index)
                    val childPath = "$path.$name"
                    val child = objectValue[name]
                    if (child == null) {
                        if (!descriptor.isElementOptional(index)) return GatewayCapabilityDecodeIssue("MISSING_REQUIRED_FIELD", childPath)
                    } else if (!(child == JsonNull && json.configuration.coerceInputValues && descriptor.isElementOptional(index))) {
                        find(child, descriptor.getElementDescriptor(index), childPath, depth + 1)?.let { return it }
                    }
                }
                null
            }
            kotlinx.serialization.descriptors.StructureKind.LIST -> {
                val array = value as? JsonArray ?: return GatewayCapabilityDecodeIssue("EXPECTED_ARRAY", path)
                for ((index, child) in array.withIndex()) {
                    if (remaining <= 0) break
                    find(child, descriptor.getElementDescriptor(0), "$path[$index]", depth + 1)?.let { return it }
                }
                null
            }
            kotlinx.serialization.descriptors.StructureKind.MAP -> {
                val objectValue = value as? JsonObject ?: return GatewayCapabilityDecodeIssue("EXPECTED_OBJECT", path)
                val childDescriptor = descriptor.getElementDescriptor(1)
                if (childDescriptor.serialName != "kotlinx.serialization.json.JsonElement") {
                    for (child in objectValue.values) {
                        if (remaining <= 0) break
                        // Map keys are server-controlled payload, not schema field names.
                        find(child, childDescriptor, "$path[*]", depth + 1)?.let { return it }
                    }
                }
                null
            }
            else -> null
        }
    }
}

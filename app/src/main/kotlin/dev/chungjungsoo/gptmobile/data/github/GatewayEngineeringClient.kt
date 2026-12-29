package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.context.RouteCapabilityCache
import dev.chungjungsoo.gptmobile.data.network.LocalEndpointConnectionPolicy
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.LocalServiceUnavailableException
import dev.chungjungsoo.gptmobile.data.network.MetadataResponseObservation
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.boundedMetadata
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlRepository
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPairedRequestSource
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadConnectionAttempt
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewaySurfacePolicy
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayClientExchange
import dev.chungjungsoo.gptmobile.data.network.gateway.withConnection
import dev.chungjungsoo.gptmobile.data.network.isLocalPrivacyPolicyRejection
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.HttpStatement
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import io.ktor.utils.io.readLine
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Singleton
class GatewayEngineeringClient internal constructor(
    private val http: HttpClient,
    private val readHttp: HttpClient = http,
    private val evictIdleConnections: suspend () -> Unit = {},
    private val pairedRequests: GatewayPairedRequestSource? = null
) {
    @Inject internal constructor(network: NetworkClient, control: GatewayControlRepository) : this(network(), network.gatewayReadClient(), network::evictIdleConnections, control)
    private val json = Json { ignoreUnknownKeys = true }
    private val artifactReads = GatewayArtifactReadCache()

    // The gateway requires the complete selected authority, including the
    // default tool owner and required capability policy, on the wire.
    private val selectionJson = Json(json) { encodeDefaults = true }

    internal suspend fun qualifiedReadRoutes(config: ProviderRequestConfig): List<dev.chungjungsoo.gptmobile.data.network.gateway.GatewayQualifiedReadRoute> =
        (pairedRequests as? dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteRegistry)?.qualifiedReadRoutes(config).orEmpty()

    internal suspend fun prepareReadHandoff(
        config: ProviderRequestConfig,
        scope: dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteScope,
        routeId: String,
        revision: Int,
        cursor: Int
    ): dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteHandoff =
        requireNotNull(pairedRequests as? dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteRegistry) {
            "The original paired connection owner is required for a read-route handoff."
        }.prepareReadHandoff(config, scope, routeId, revision, cursor)

    internal suspend fun requireReadHandoff(config: ProviderRequestConfig) {
        if (config.gatewayReadRoute != null) {
            requireNotNull(pairedRequests as? dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReadRouteRegistry) {
                "The original read-route connection owner is unavailable."
            }.requireReadHandoff(config)
        }
    }
    private data class CapabilityAttempt(val capability: GatewayEngineeringCapabilities? = null, val failure: GatewayAdmissionException? = null, val runtime: String? = null)
    private val capabilityCache = RouteCapabilityCache<CapabilityAttempt>({ System.nanoTime() / 1_000_000 }, positiveTtl = 10_000, negativeTtl = 60_000)
    private suspend fun capabilityAuthority(config: ProviderRequestConfig) =
        "${dev.chungjungsoo.gptmobile.data.network.gateway.gatewayJobObservationIdentity(config)}|${selectionDigest(JsonPrimitive(pairedRequests?.identity(config).orEmpty()))}|${selectionDigest(JsonPrimitive(config.profileRevision.orEmpty()))}|${dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth.networkEpoch}"

    private suspend fun capabilityKey(config: ProviderRequestConfig) = "${capabilityAuthority(config)}|${GatewaySurfacePolicy.identity(config)}"

    private val resultPages = GatewayResultPages()

    private suspend fun pageIdentity(config: ProviderRequestConfig, path: String): String {
        val authority = listOf(capabilityKey(config), config.profileUid, config.permissionRevision, config.gatewayReadRoute?.routeId)
        return resultPages.key(json.encodeToString(authority), path)
    }

    private suspend fun request(config: ProviderRequestConfig, path: String, body: String? = null, approval: Boolean = false, root: String = "gateway/engineering", operationId: String? = null, userAction: String? = null, validator: String? = null, readResponse: ((Int, String?) -> Unit)? = null, revalidate: Boolean = false): String {
        require(body == null || validator == null && readResponse == null)
        require(!revalidate || validator == null && readResponse == null)
        val diagnostic = GatewayClientDiagnostics.withHeaders(config, model = "", knownGateway = true)
        val requestPath = if (path.isEmpty() || path.startsWith('?')) "$root$path" else "$root/$path"
        require(!revalidate || (body == null && root == "gateway/engineering" && path.startsWith("jobs/")))
        val pageKey = if (revalidate) pageIdentity(config, requestPath) else null
        val endpoint = config.buildEndpoint(requestPath)
        val connection = GatewayReadConnectionAttempt(endpoint, evictIdleConnections)
        val bindingRead = body == null && path.startsWith("bindings/") && path.endsWith("/capabilities")
        val exchange: suspend () -> String = {
            gatewayClientExchange(diagnostic, "engineering", safeRead = body == null, method = if (body == null) "GET" else "POST", operationId = operationId) { headers ->
                // A safe GET retry gets a fresh nonce. Writes are never automatically replayed.
                val paired = try {
                    pairedRequests?.prepare(config, if (body == null) "GET" else "POST", "/$requestPath", body.orEmpty())
                } catch (failure: Exception) {
                    generateSequence<Throwable>(failure) { it.cause }.take(16).filterIsInstance<CancellationException>().firstOrNull()?.let { throw it }
                    // Preparation can exchange metadata, but the following graph POST
                    // has not started. Its unsent checkpoint must not become uncertain.
                    if (path == "graph" && failure.isLocalPrivacyPolicyRejection()) throw GatewayGraphPrivacyRejected(failure, requestUnsent = true)
                    throw failure
                }
                paired.withConnection {
                    connection.select(paired)
                    val pageValidator = pageKey?.let { resultPages.validator(it) }
                    val requestValidator = pageValidator ?: validator
                    val repositoryRequest = path == "repository-operations" || path.startsWith("repository-operations/")
                    val repositoryRequestId = if (repositoryRequest) GitHubDispatchAccounting.started(body != null) else null
                    (paired?.http ?: if (body == null) readHttp else http).prepareRequest(paired?.endpoint ?: endpoint) {
                        method = if (body == null) HttpMethod.Get else HttpMethod.Post
                        (paired?.token ?: config.token)?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                        (paired?.requestHeaders(headers) ?: headers).forEach { (key, value) -> header(key, value) }
                        if (requestValidator != null) header(HttpHeaders.IfNoneMatch, requestValidator)
                        if ((body == null || path in setOf("bindings", "preflight")) && LocalEndpointConnectionPolicy.freshConnection(paired?.endpoint ?: endpoint)) header(HttpHeaders.Connection, "close")
                        if (approval) header("X-Gateway-User-Action", "approve-and-merge")
                        if (userAction in setOf("restore-local-candidate", "workspace-command", "pause-engineering-task", "resume-engineering-task")) header("X-Gateway-User-Action", requireNotNull(userAction))
                        if (body != null) {
                            contentType(ContentType.Application.Json)
                            setBody(body)
                        }
                        timeout {
                            val discovery = path == "capabilities" || requestPath == "gateway/identity?connect=1"
                            connectTimeoutMillis = if (discovery) 1_500 else 10_000
                            requestTimeoutMillis = if (discovery) 4_000 else 120_000
                            socketTimeoutMillis = if (discovery) 4_000 else 120_000
                        }
                    }.executeObserved(path) { response ->
                        if (repositoryRequest) GitHubDispatchAccounting.responded(body != null, response.status.value, repositoryRequestId, response.headers["X-Request-ID"])
                        GatewayClientDiagnostics.observe(diagnostic, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                        if (response.status.value == 304 && readResponse != null) {
                            readResponse(304, response.headers[HttpHeaders.ETag])
                            return@executeObserved ""
                        }
                        if (path == "capabilities" && response.status.value in setOf(404, 501)) throw UnsupportedEngineeringGateway()
                        val payload = response.boundedMetadata(if (path == "capabilities") 128 * 1024 else 2_000_000)
                        if (pageKey != null) {
                            check(pageKey == pageIdentity(config, requestPath)) { "The Gateway account changed during this read." }
                            val page = resultPages.resolve(pageKey, pageValidator, response.status.value, response.headers[HttpHeaders.ETag], payload)
                            if (response.status.value == 304) return@executeObserved page
                        }
                        if (!response.status.isSuccess()) {
                            if (path == "capabilities") throw gatewayAdmissionFailure(response.status.value, GatewayAdmissionSurface.CAPABILITIES, response.headers["X-Gateway-Admission-Error"], payload)
                            val error = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
                            val detail = error?.get("error") as? JsonObject ?: error?.get("detail") as? JsonObject ?: error
                            val code = (detail?.get("code") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                            val executionRejection = code?.takeIf { it.matches(Regex("(?:EXECUTION|SELECTED_ONLY|INFERENCE)_[A-Z0-9_]{1,80}")) }
                            dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics.admission(
                                profileUid = config.profileUid,
                                modelId = config.lockedModel,
                                stage = when {
                                    code == "engineering_state_or_input_changed" -> GatewayInputRejectionDetails.stage(GatewayInputRejectionDetails.from(detail))
                                    else -> listOf("failed_stage", "stage").firstNotNullOfOrNull { name -> (detail?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull }
                                        ?: "binding_admission".takeIf { path == "bindings" }
                                },
                                httpStatus = response.status.value,
                                failureCode = executionRejection ?: safeEngineeringRejectionCode(code),
                                reasonCode = if (code == "engineering_state_or_input_changed") (GatewayInputRejectionDetails.from(detail)["reasonCode"] as? JsonPrimitive)?.contentOrNull else null
                            )?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
                            if (bindingRead && (response.status.value in setOf(401, 403) || executionRejection == null)) {
                                throw gatewayAdmissionFailure(response.status.value, GatewayAdmissionSurface.CAPABILITIES, response.headers["X-Gateway-Admission-Error"], payload)
                            }
                            // Preserve the selected-execution receipt before the generic
                            // 4xx admission branch. In particular, a binding 409 is not
                            // evidence that the conversation revision changed.
                            if (executionRejection != null) {
                                val stage = listOf("failed_stage", "stage").firstNotNullOfOrNull { name ->
                                    (detail?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                                        ?.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,63}")) }
                                } ?: "provider_admission"
                                throw GatewayExecutionRejected(
                                    executionRejection,
                                    response.status.value,
                                    failedStage = stage,
                                    retryable = (detail?.get("retryable") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
                                    inferenceAttempted = (detail?.get("inference_attempted") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
                                    diagnosticDetails = dev.chungjungsoo.gptmobile.data.network.structuredProviderFailure(payload, response.status.value)
                                )
                            }
                            if (path == "graph" && code == "graph_connection_required" && response.status.value in setOf(412, 503)) {
                                val readiness = runCatching { error?.get("readiness")?.let { json.decodeFromJsonElement(GatewayEngineeringReadiness.serializer(), it) } }.getOrNull()
                                val missing = GatewayGraphPrerequisite.missing(GatewayEngineeringCapabilities("engineering-gateway", 1, readiness = readiness))
                                throw GatewayGraphUnavailableException(
                                    "The selected gateway graph prerequisites changed before this request.",
                                    missing,
                                    httpStatus = response.status.value,
                                    retryAfterMillis = GitHubReadRetry.retryAfterMillis(response.headers["Retry-After"])
                                )
                            }
                            if (path == "graph") {
                                // Preserve the response observation without retaining its body or
                                // replaying a POST whose index outcome may still be uncertain.
                                throw GatewayGraphHttpFailure.fromResponse(response.status.value, GitHubReadRetry.retryAfterMillis(response.headers["Retry-After"]), detail, response.headers["X-Gateway-Http-Request-Id"])
                            }
                            val preflight = runCatching { error?.get("preflight")?.let { json.decodeFromJsonElement(GatewayEngineeringPreflight.serializer(), it) } }.getOrNull()
                            if (preflight != null && !preflight.ready && preflight.blockers.isNotEmpty()) {
                                dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics.preflight(
                                    config.profileUid,
                                    config.lockedModel,
                                    preflight.ready,
                                    preflight.blockers.map { it.reasonCode },
                                    policyState = preflight.validationPolicyState,
                                    recoveryActions = preflight.blockers.map { it.recoveryAction },
                                    discoveryState = (preflight.acceptancePreparation?.get("status") as? JsonPrimitive)?.contentOrNull,
                                    candidateCount = (preflight.acceptancePreparation?.get("candidates") as? kotlinx.serialization.json.JsonArray)?.size
                                )?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
                                throw GatewayEngineeringPrerequisites.rejected(response.status.value, preflight)
                                    .withCommandOutcomeUnknown(detail?.get("command_outcome_unknown") == JsonPrimitive(true))
                            }
                            if (code in GatewayEngineeringPrerequisites.codes) {
                                throw GatewayEngineeringPrerequisiteRejected(
                                    response.status.value,
                                    requireNotNull(code),
                                    stage = GatewayEngineeringPrerequisites.stage((detail?.get("failed_stage") as? JsonPrimitive)?.contentOrNull),
                                    policyState = (detail?.get("validation_policy_state") as? JsonPrimitive)?.contentOrNull,
                                    commandOutcomeUnknown = detail?.get("command_outcome_unknown") == JsonPrimitive(true)
                                )
                            }
                            val confirmedRejection = detail?.get("admission_state") == JsonPrimitive("rejected") &&
                                detail["dispatch_state"] == JsonPrimitive("not_dispatched") &&
                                detail["inference_attempted"] == JsonPrimitive(false)
                            if (body != null && (response.status.value in 400..499 && response.status.value !in setOf(408, 499) || confirmedRejection)) {
                                val message = if (code == "ENGINEERING_JOBS_PAUSED") {
                                    "New saved jobs are paused for this Gateway account. Enable them in GitHub settings."
                                } else {
                                    when (response.status.value) {
                                        401, 403 -> "Gateway engineering access was rejected. Restore the original account and engineering permission before submitting a new command."
                                        409, 412 -> if (code == "engineering_state_or_input_changed") {
                                            "The gateway rejected an input or state prerequisite. Review the saved draft and exact task; this response alone does not establish that the conversation changed."
                                        } else {
                                            "The conversation or job prerequisite changed. Refresh Jobs and review the original task before sending another command."
                                        }
                                        429 -> "The gateway did not admit this command because its queue or request limit is full."
                                        else -> "The gateway rejected this command (HTTP ${response.status.value}). Review it before sending another command."
                                    }
                                }
                                val safeCode = safeEngineeringRejectionCode(code)
                                if (code == "engineering_state_or_input_changed") {
                                    throw GatewayEngineeringInputRejected(response.status.value, GatewayInputRejectionDetails.from(detail), detail?.get("command_outcome_unknown") == JsonPrimitive(true))
                                }
                                throw GatewayEngineeringRequestRejected(response.status.value, message + safeCode?.let { " ($it; provider_admission)" }.orEmpty(), commandOutcomeUnknown = detail?.get("command_outcome_unknown") == JsonPrimitive(true), errorCode = safeCode, failedStage = "provider_admission")
                            }
                        }
                        check(response.status.isSuccess()) {
                            when (response.status.value) {
                                401, 403 -> "Gateway engineering access is not authorized. Check the gateway connection and engineering scope."
                                404 -> "This gateway does not expose the saved engineering job. Check the selected gateway and account."
                                409 -> "The job or PR changed. Refresh and review its current commit before confirming."
                                503 -> "The gateway needs its host GitHub connection configured, or is at capacity. Your request is retained."
                                else -> "Gateway engineering request failed (HTTP ${response.status.value}). The job may still be running; reconnect to check."
                            }
                        }
                        readResponse?.invoke(response.status.value, response.headers[HttpHeaders.ETag])
                        payload
                    }
                }
            }
        }
        // Bounded GETs may recover a stale idle socket once. A job POST or approval
        // keeps its original request identity and is never replayed by this layer.
        return try {
            if (body == null || root == "gateway/engineering" && path == "preflight") LocalEndpointConnectionPolicy.probeResolved({ connection.selectedEndpoint }, connection::evictIdleConnections, exchange) else exchange()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: GatewayEngineeringRequestRejected) {
            throw failure
        } catch (failure: GatewayAdmissionException) {
            throw failure
        } catch (failure: Exception) {
            // These POSTs only verify prerequisites; the durable job POST has
            // not happened. Keep its draft blocked at admission with a typed
            // transport cause, while an interrupted jobs POST stays unknown.
            if (root == "gateway/engineering" && path in setOf("bindings", "preflight")) {
                throw capabilityReadFailure(failure, preparationPost = body != null, operationId = GatewayClientDiagnostics.operationIdentity(diagnostic.extraHeaders))
            }
            throw failure
        }
    }

    /** Observe each physical request before a safe-read retry can replace its failure. */
    private suspend fun <T> HttpStatement.executeObserved(path: String, block: suspend (HttpResponse) -> T): T {
        val observation = MetadataResponseObservation(currentCoroutineContext()[MetadataResponseObservation])
        return withContext(observation) {
            try {
                execute { response ->
                    observation.responded()
                    block(response)
                }
            } catch (failure: Exception) {
                val causes = generateSequence<Throwable>(failure) { it.cause }.take(16).toList()
                causes.filterIsInstance<CancellationException>().firstOrNull()?.let { throw it }
                val privacyDenied = failure.isLocalPrivacyPolicyRejection()
                if (!privacyDenied &&
                    causes.any { it is IOException } &&
                    causes.none { it is java.net.ConnectException || it is java.net.UnknownHostException || it is javax.net.ssl.SSLHandshakeException || it is javax.net.ssl.SSLPeerUnverifiedException || it is java.security.cert.CertificateException }
                ) {
                    observation.readInterrupted()
                }
                if (path == "graph" && privacyDenied) {
                    throw GatewayGraphPrivacyRejected(failure, requestUnsent = observation.observedAtEpochMs == null && !observation.hasInterruptedRead)
                }
                throw failure
            }
        }
    }

    /** Explicit repair check: discard stale admission evidence before reading this exact saved route. */
    suspend fun refreshCapabilities(config: ProviderRequestConfig): GatewayEngineeringCapabilities {
        LocalServiceHealth.checkAgain(config.apiUrl)
        return capabilities(config, forceRefresh = true)
    }

    suspend fun preflight(config: ProviderRequestConfig, request: GatewayEngineeringRequest): GatewayEngineeringPreflight {
        val result = json.decodeFromString<GatewayEngineeringPreflight>(this.request(config, "preflight", json.encodeToString(request)))
        check(result.schema == "github.engineering-admission.v1" && result.objectiveSha256 == GitHubRepositoryStateStore.digest(request.objective) && result.sourceSha == request.sourceSha) { "The gateway preflight does not match this objective and source revision." }
        dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics.preflight(
            config.profileUid,
            request.model,
            result.ready,
            result.blockers.map { it.reasonCode },
            policyState = result.validationPolicyState,
            recoveryActions = result.blockers.map { it.recoveryAction },
            discoveryState = (result.acceptancePreparation?.get("status") as? JsonPrimitive)?.contentOrNull,
            candidateCount = (result.acceptancePreparation?.get("candidates") as? kotlinx.serialization.json.JsonArray)?.size
        )?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
        if (!result.ready) throw GatewayEngineeringPrerequisites.rejected(412, result)
        check(request.taskScope != "implement" || result.acceptance.isNotEmpty()) { "The gateway did not provide a testable acceptance contract." }
        request.withPreflight(result)
        return result
    }

    suspend fun capabilities(config: ProviderRequestConfig, forceRefresh: Boolean = false): GatewayEngineeringCapabilities {
        val authority = capabilityAuthority(config)
        val owned = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityReadContext]?.requireOwnedFreshRead == true
        val attempt = capabilityCache.getOrLoad(capabilityKey(config), forceRefresh = forceRefresh || owned, isCurrent = { it == null || it.runtime == null || it.runtime == GatewaySurfacePolicy.identity(config) }, shareConcurrentRefresh = !owned) {
            val payload = try {
                request(config, "capabilities")
            } catch (_: UnsupportedEngineeringGateway) {
                return@getOrLoad null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: GatewayAdmissionException) {
                return@getOrLoad CapabilityAttempt(failure = failure)
            } catch (failure: Exception) {
                return@getOrLoad CapabilityAttempt(failure = capabilityReadFailure(failure))
            }
            val capability = try {
                json.decodeFromString<GatewayEngineeringCapabilities>(payload)
            } catch (_: kotlinx.serialization.SerializationException) {
                return@getOrLoad CapabilityAttempt(failure = GatewayAdmissionException(GatewayAdmissionReason.INVALID_RESPONSE, 200, null, GatewayAdmissionSurface.CAPABILITIES))
            }
            if (capability.service != "engineering-gateway" || capability.protocolVersion != 1 || capability.readiness?.schemaVersion !in setOf(null, 1)) {
                return@getOrLoad CapabilityAttempt(failure = GatewayAdmissionException(GatewayAdmissionReason.UNSUPPORTED_CONTRACT, 200, null, GatewayAdmissionSurface.CAPABILITIES))
            }
            if (capability.principalId.isNullOrBlank() || capability.principalId.length > 256 || capability.principalId.any(Char::isISOControl)) {
                return@getOrLoad CapabilityAttempt(failure = GatewayAdmissionException(GatewayAdmissionReason.INVALID_RESPONSE, 200, null, GatewayAdmissionSurface.CAPABILITIES))
            }
            val version = capability.gatewayVersion?.takeIf { it.matches(Regex("[0-9]{1,3}\\.[0-9]{1,3}\\.[0-9]{1,3}")) }
            val build = capability.serverBuild?.takeIf { it.matches(Regex("sha256:[a-f0-9]{64}")) }
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Gateway", "ENGINEERING_HANDSHAKE · route=${capabilityKey(config)} · gatewayVersion=${version ?: "Not measured"} · serverBuild=${build ?: "Not measured"} · protocol=1")
            dev.chungjungsoo.gptmobile.data.diagnostics.GatewayReportDiagnostics.admission(
                profileUid = config.profileUid,
                modelId = config.lockedModel,
                serverBuild = build,
                gatewayVersion = version,
                protocolVersion = capability.protocolVersion,
                stage = "connection_preflight"
            )?.let(dev.chungjungsoo.gptmobile.data.diagnostics.ReportDiagnosticSnapshots::retain)
            CapabilityAttempt(capability = capability, runtime = GatewaySurfacePolicy.identity(config))
        } ?: throw UnsupportedEngineeringGateway()
        if (authority != capabilityAuthority(config) || attempt.runtime != null && attempt.runtime != GatewaySurfacePolicy.identity(config)) {
            throw GatewayAdmissionException(GatewayAdmissionReason.IDENTITY_MISMATCH, null, null, GatewayAdmissionSurface.CAPABILITIES)
        }
        attempt.failure?.let { throw it }
        return requireNotNull(attempt.capability)
    }

    suspend fun principal(config: ProviderRequestConfig, requireReady: Boolean = true, forceRefresh: Boolean = false): String {
        val capability = capabilities(config, forceRefresh)
        capability.requireJobReadiness(savedResultsOnly = !requireReady)
        return requireNotNull(capability.principalId)
    }

    suspend fun prepareBinding(config: ProviderRequestConfig, selection: GatewayExecutionSelection, budgetMessage: String? = null): GatewayExecutionAdmission {
        val payload = buildJsonObject { put("selection", selectionJson.encodeToJsonElement(GatewayExecutionSelection.serializer(), selection.forAdmission(budgetMessage))) }
        val result = json.decodeFromString<GatewayExecutionAdmission>(request(config, "bindings", payload.toString()))
        result.verify(selection)
        return result
    }

    suspend fun bindingCapabilities(config: ProviderRequestConfig, selection: GatewayExecutionSelection, bindingId: String): GatewayExecutionAdmission {
        require(bindingId.matches(Regex("bind_[a-f0-9]{32}")))
        val payload = try {
            request(config, "bindings/$bindingId/capabilities")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: GatewayAdmissionException) {
            throw failure
        } catch (failure: GatewayExecutionRejected) {
            throw failure
        } catch (failure: Exception) {
            throw capabilityReadFailure(failure)
        }
        val admission = try {
            json.decodeFromString<GatewayExecutionAdmission>(payload)
        } catch (_: SerializationException) {
            throw GatewayAdmissionException(GatewayAdmissionReason.INVALID_RESPONSE, 200, null, GatewayAdmissionSurface.CAPABILITIES)
        }
        val expectedInstallation = config.extraHeaders.entries.firstOrNull { it.key.equals("X-Gateway-Installation-ID", true) }?.value
        try {
            admission.verifySelection(selection)
            check(admission.bindingId == bindingId)
            if (expectedInstallation != null) check(admission.binding["gateway_installation_id"] == JsonPrimitive(expectedInstallation))
        } catch (_: IllegalStateException) {
            throw GatewayAdmissionException(GatewayAdmissionReason.IDENTITY_MISMATCH, 200, null, GatewayAdmissionSurface.CAPABILITIES)
        } catch (_: IllegalArgumentException) {
            throw GatewayAdmissionException(GatewayAdmissionReason.INVALID_RESPONSE, 200, null, GatewayAdmissionSurface.CAPABILITIES)
        }
        if (!admission.provesModel(selection)) throw GatewayExecutionRejected("EXECUTION_MODEL_MISMATCH", 200)
        return admission
    }

    private fun capabilityReadFailure(failure: Exception, preparationPost: Boolean = false, operationId: String? = null): GatewayAdmissionException {
        val causes = generateSequence<Throwable>(failure) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
        val reason = when {
            causes.any { it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException } -> GatewayAdmissionReason.INVALID_CONNECTION
            causes.any { it is java.io.IOException || it is LocalServiceUnavailableException || it.javaClass.simpleName in setOf("HttpRequestTimeoutException", "ConnectTimeoutException", "SocketTimeoutException") } -> GatewayAdmissionReason.TRANSPORT_INTERRUPTED
            else -> GatewayAdmissionReason.INVALID_RESPONSE
        }
        return GatewayAdmissionException(
            reason,
            null,
            null,
            GatewayAdmissionSurface.CAPABILITIES,
            retryability = if (preparationPost) {
                GatewayAdmissionRetryability.AFTER_REPAIR
            } else if (reason == GatewayAdmissionReason.TRANSPORT_INTERRUPTED) {
                GatewayAdmissionRetryability.SAFE_READ
            } else {
                GatewayAdmissionRetryability.AFTER_REPAIR
            },
            preparationPost = preparationPost,
            operationId = operationId
        ).also { it.initCause(failure) }
    }

    suspend fun requireGraphReady(config: ProviderRequestConfig): String = capabilities(config).requireGraphReadiness()

    internal fun diagnosticEvents(config: ProviderRequestConfig, jobId: String, after: Int): kotlinx.coroutines.flow.Flow<JsonObject> = kotlinx.coroutines.flow.flow {
        require(jobId.matches(Regex("diag_[a-f0-9]{32}")) && after in 0..3)
        val diagnostic = GatewayClientDiagnostics.withHeaders(config, model = "", knownGateway = true)
        gatewayClientExchange(diagnostic, "engineering", safeRead = true) { headers ->
            val path = "gateway/engineering/diagnostics/jobs/$jobId/events?after=$after"
            val paired = pairedRequests?.prepare(config, "GET", "/$path")
            paired.withConnection {
                (paired?.http ?: http).prepareRequest(paired?.endpoint ?: config.buildEndpoint(path)) {
                    method = HttpMethod.Get
                    (paired?.token ?: config.token)?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                    (paired?.requestHeaders(headers) ?: headers).forEach { (key, value) -> header(key, value) }
                    header("Accept", "text/event-stream")
                    timeout {
                        connectTimeoutMillis = 10_000
                        requestTimeoutMillis = 30_000
                        socketTimeoutMillis = 30_000
                    }
                }.execute { response ->
                    GatewayClientDiagnostics.observe(diagnostic, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                    check(response.status.isSuccess()) { "Gateway diagnostic stream failed (HTTP ${response.status.value})." }
                    val channel = response.bodyAsChannel()
                    var seen = after
                    while (!channel.isClosedForRead) {
                        val line = channel.readLine() ?: break
                        if (line.length > 4096) error("Gateway diagnostic event exceeds its limit.")
                        val data = dev.chungjungsoo.gptmobile.data.network.SseUtils.extractSseData(line) ?: continue
                        if (data == "[DONE]") break
                        val event = json.parseToJsonElement(data) as? JsonObject ?: error("Invalid gateway diagnostic event.")
                        val sequence = event["sequence"]?.jsonPrimitive?.intOrNull ?: error("Missing diagnostic sequence.")
                        check(event["job_id"] == kotlinx.serialization.json.JsonPrimitive(jobId) && sequence == seen + 1 && sequence <= 3) { "Gateway event identity or cursor changed." }
                        seen = sequence
                        emit(event)
                    }
                }
            }
        }
    }

    internal suspend fun diagnostic(config: ProviderRequestConfig, path: String, body: JsonObject? = null): JsonObject =
        json.parseToJsonElement(request(config, "diagnostics/$path", body?.toString())) as? JsonObject
            ?: error("Invalid gateway diagnostic response.")

    /** Durable benchmark commands use the same paired identity fence and never replay a POST automatically. */
    internal suspend fun benchmark(config: ProviderRequestConfig, path: String, body: JsonObject? = null): JsonObject {
        require(path.isEmpty() || path.matches(Regex("[A-Za-z0-9_/?=&.%-]{1,400}")))
        return json.parseToJsonElement(
            request(config, path, body?.toString(), root = "gateway/benchmarks", operationId = body?.get("request_id")?.jsonPrimitive?.contentOrNull)
        ) as? JsonObject ?: error("The benchmark service returned an invalid durable receipt.")
    }

    suspend fun create(config: ProviderRequestConfig, payload: GatewayEngineeringRequest): GatewayEngineeringJob {
        val response = if (payload.conversationId == null) {
            request(config, "jobs", json.encodeToString(payload), operationId = payload.requestId)
        } else {
            val command = buildJsonObject {
                put("kind", "message")
                put("command_id", payload.requestId)
                put("content", payload.objective)
                put("expected_revision", requireNotNull(payload.expectedRevision) { "Refresh the saved conversation before replying." })
                put("engineering_request", json.encodeToJsonElement(GatewayEngineeringRequest.serializer(), payload))
            }
            request(config, "conversations/${payload.conversationId.encodeURLParameter()}/messages", command.toString(), root = "gateway", operationId = payload.requestId)
        }
        return json.decodeFromString(response)
    }

    suspend fun profileCheck(config: ProviderRequestConfig, arguments: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject =
        json.parseToJsonElement(request(config, "profile-checks", arguments.toString())) as? kotlinx.serialization.json.JsonObject
            ?: error("The Gateway returned an invalid workspace check receipt.")

    suspend fun graph(config: ProviderRequestConfig, arguments: JsonObject): JsonObject {
        val response = request(config, "graph", arguments.toString())
        return GatewayMirrorPhase.GRAPH_RESPONSE_DECODE.observe { json.parseToJsonElement(response).jsonObject }
    }

    internal suspend fun publicationSlot(config: ProviderRequestConfig, arguments: JsonObject): JsonObject =
        json.parseToJsonElement(request(config, "publication-slot", arguments.toString())) as? JsonObject
            ?: error("Invalid Gateway publication receipt.")

    internal suspend fun repositoryOperation(config: ProviderRequestConfig, arguments: JsonObject): JsonObject =
        json.parseToJsonElement(request(config, "repository-operations", arguments.toString())) as? JsonObject
            ?: error("The gateway returned an invalid repository operation receipt. Reconcile the original operation before retrying.")

    internal suspend fun repositoryOperationStatus(config: ProviderRequestConfig, operationId: String): JsonObject {
        require(operationId.matches(Regex("repoop_[a-f0-9]{32}")))
        return json.parseToJsonElement(request(config, "repository-operations/$operationId")) as? JsonObject
            ?: error("The gateway returned an invalid repository operation status.")
    }

    internal data class ConnectionIdentity(
        val gatewayId: String,
        val principal: String,
        val phoneConnection: String?,
        val networkSettings: JsonObject?,
        val accountConnection: String? = null,
        val approveConnection: String? = null,
        val requiresPairingCode: Boolean = false,
        val supportsPairingRequest: Boolean = false
    )

    internal suspend fun connectionIdentity(config: ProviderRequestConfig): ConnectionIdentity {
        val identity = json.parseToJsonElement(request(config, "identity?connect=1", root = "gateway")).jsonObject
        val gateway = requireNotNull(identity["gateway_id"]?.jsonPrimitive?.contentOrNull).also { require(it.isNotBlank()) }
        val principal = requireNotNull(identity["principal_id"]?.jsonPrimitive?.contentOrNull)
        val length = identity["pairing_code_length"]
        // Unknown formats must not silently fall through to legacy enrollment.
        require(length == null || length == JsonPrimitive(4) && principal == "network:shared")
        val popup = identity["pairing_request"]
        require(popup == null || popup == JsonPrimitive(false) || popup == JsonPrimitive(true))
        val offer = identity["approve_connection"]?.jsonPrimitive?.contentOrNull
        require(popup != JsonPrimitive(true) || length != null && !offer.isNullOrBlank())
        return ConnectionIdentity(
            gateway,
            principal,
            identity["phone_connection"]?.jsonPrimitive?.contentOrNull,
            identity["network_settings"] as? JsonObject,
            identity["account_connection"]?.jsonPrimitive?.contentOrNull,
            offer,
            requiresPairingCode = length != null,
            supportsPairingRequest = popup == JsonPrimitive(true)
        )
    }

    internal suspend fun admissionSetting(config: ProviderRequestConfig, previous: GatewayAdmissionSetting?): GatewayAdmissionSetting {
        val path = "admission-settings"
        if (previous == null) return json.decodeFromString(request(config, path))
        require(previous.principalId != "network:shared") { "Change shared network admission on the Gateway PC." }
        val bound = config.withGatewayIdentity(GatewayScopeIdentity(previous.gatewayId, previous.principalId))
        val update = buildJsonObject {
            put("enabled", !previous.enabled)
            put("revision", previous.revision)
        }
        val receipt = json.decodeFromString<GatewayAdmissionSetting>(request(bound, path, update.toString()))
        check(receipt.gatewayId == previous.gatewayId && receipt.principalId == previous.principalId)
        check(receipt.enabled != previous.enabled && receipt.revision == previous.revision + 1)
        return receipt
    }

    internal suspend fun copilotCapabilities(config: ProviderRequestConfig): JsonObject =
        json.parseToJsonElement(request(config, "copilot/capabilities")) as? JsonObject
            ?: error("The gateway returned invalid Copilot capabilities.")

    internal suspend fun copilotCreate(config: ProviderRequestConfig, payload: JsonObject): JsonObject =
        json.parseToJsonElement(request(config, "copilot/tasks", payload.toString(), operationId = payload["request_id"]?.jsonPrimitive?.content)) as? JsonObject
            ?: error("The gateway returned an invalid Copilot receipt. Reconcile the saved request before continuing.")

    internal suspend fun copilotTasks(config: ProviderRequestConfig, repository: String, requestId: String? = null, page: Int = 1, perPage: Int = 30): JsonObject {
        require(page in 1..1000 && perPage in 1..100) { "Choose a bounded Copilot task page." }
        val query = "repository=${repository.encodeURLParameter()}&page=$page&per_page=$perPage" + requestId?.let { "&request_id=${it.encodeURLParameter()}" }.orEmpty()
        return json.parseToJsonElement(request(config, "copilot/tasks?$query")) as? JsonObject
            ?: error("The gateway returned an invalid Copilot task list.")
    }

    internal suspend fun copilotTask(config: ProviderRequestConfig, jobId: String): JsonObject {
        require(jobId.matches(Regex("cp_[a-f0-9]{32}"))) { "Choose the saved Gateway Copilot job identity." }
        return json.parseToJsonElement(request(config, "copilot/tasks/$jobId")) as? JsonObject
            ?: error("The gateway returned an invalid Copilot task status.")
    }

    suspend fun get(config: ProviderRequestConfig, id: String, afterRevision: Int): GatewayEngineeringJob {
        require(id.matches(Regex("eng_[a-f0-9]{32}")))
        return json.decodeFromString(request(config, "jobs/$id?after_revision=${afterRevision.coerceAtLeast(-1)}"))
    }

    suspend fun checkpoints(config: ProviderRequestConfig, jobId: String): GatewayEngineeringCheckpoints {
        require(jobId.matches(Regex("eng_[a-f0-9]{32}")))
        return json.decodeFromString(request(config, "jobs/$jobId/checkpoints", revalidate = true))
    }

    suspend fun workspace(config: ProviderRequestConfig, jobId: String): GatewayAgentWorkspace {
        require(jobId.matches(Regex("eng_[a-f0-9]{32}")))
        return json.decodeFromString<GatewayAgentWorkspace>(request(config, "jobs/$jobId/workspace")).also {
            check(it.schemaVersion == 1 && it.jobId == jobId) { "The Gateway returned a different workspace." }
        }
    }

    suspend fun workspaceCommand(config: ProviderRequestConfig, command: GatewayWorkspacePendingCommand, arguments: JsonObject): GatewayWorkspaceCommandReceipt {
        require(command.jobId.matches(Regex("eng_[a-f0-9]{32}")) && command.commandId.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        require(command.headSha.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")) && command.revision >= 0 && command.action in GatewayWorkspaceAction.names)
        requireWorkspaceArguments(arguments)
        val body = buildJsonObject {
            put("command_id", command.commandId)
            put("revision", command.revision)
            put("head_sha", command.headSha)
            put("action", command.action)
            put("arguments", arguments)
        }
        return json.decodeFromString<GatewayWorkspaceCommandReceipt>(request(config, "jobs/${command.jobId}/workspace", body.toString(), operationId = command.commandId, userAction = "workspace-command")).also { it.requireCommand(command) }
    }

    suspend fun workspaceCommandStatus(config: ProviderRequestConfig, command: GatewayWorkspacePendingCommand): GatewayWorkspaceCommandReceipt {
        require(command.jobId.matches(Regex("eng_[a-f0-9]{32}")) && command.commandId.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        return json.decodeFromString<GatewayWorkspaceCommandReceipt>(request(config, "jobs/${command.jobId}/workspace/commands/${command.commandId}")).also { it.requireCommand(command) }
    }

    suspend fun workspaceTree(config: ProviderRequestConfig, jobId: String, headSha: String, query: String, offset: Int): GatewayWorkspaceTree {
        require(jobId.matches(Regex("eng_[a-f0-9]{32}")) && headSha.isWorkspaceSha() && query.length <= 200 && offset >= 0)
        val path = "jobs/$jobId/workspace/tree?head_sha=$headSha&query=${query.encodeURLParameter()}&offset=$offset"
        return json.decodeFromString<GatewayWorkspaceTree>(request(config, path, revalidate = true)).also { it.requirePage(jobId, headSha, offset) }
    }

    suspend fun workspaceSource(config: ProviderRequestConfig, jobId: String, headSha: String, file: GatewayWorkspaceSourcePath, startLine: Int): GatewayWorkspaceSource {
        require(jobId.matches(Regex("eng_[a-f0-9]{32}")) && headSha.isWorkspaceSha() && file.path.isWorkspacePath() && file.blobSha.isWorkspaceSha() && startLine > 0)
        val path = "jobs/$jobId/workspace/source?head_sha=$headSha&path=${file.path.encodeURLParameter()}&start_line=$startLine&line_count=80"
        return json.decodeFromString<GatewayWorkspaceSource>(request(config, path, revalidate = true)).also { it.requirePage(jobId, headSha, file, startLine) }
    }

    suspend fun artifactPage(config: ProviderRequestConfig, jobId: String, artifactId: String, offset: Int, expectedSha256: String): JsonObject {
        require(jobId.matches(Regex("[A-Za-z0-9_-]+")) && artifactId.matches(Regex("artifact_[a-f0-9]{40}")) && offset >= 0 && expectedSha256.matches(Regex("[a-f0-9]{64}")))
        val path = "jobs/$jobId/artifacts/$artifactId?offset=$offset&length=65536&expected_sha256=$expectedSha256"
        var decoded: JsonObject? = null
        val payload = artifactReads.read(
            currentAuthority = {
                selectionDigest(JsonPrimitive("${capabilityAuthority(config)}|${config.profileUid.orEmpty()}|${config.permissionRevision}"))
            },
            resource = path
        ) { validator ->
            var status = 0
            var tag: String? = null
            val body = request(config, path, validator = validator, readResponse = { code, etag ->
                status = code
                tag = etag
            })
            if (status == 200) decoded = json.parseToJsonElement(body).jsonObject
            GatewayArtifactReadCache.Response(status, tag, body)
        }
        return decoded ?: json.parseToJsonElement(payload).jsonObject
    }

    suspend fun candidateDetails(config: ProviderRequestConfig, jobId: String, checkId: String): String = candidatePage(config, jobId, checkId, 0).first

    suspend fun candidatePage(config: ProviderRequestConfig, jobId: String, checkId: String, offset: Int, left: String? = null): Pair<String, Int?> {
        require(jobId.matches(Regex("eng_[a-f0-9]{32}")) && checkId.matches(Regex("[a-f0-9]{64}")) && offset >= 0)
        require(left == null || left != checkId && left.matches(Regex("[a-f0-9]{64}")))
        val comparison = left?.let { "&left_check_id=$it" }.orEmpty()
        val value = json.parseToJsonElement(request(config, "jobs/$jobId/checkpoints/$checkId?offset=$offset$comparison", revalidate = true)).jsonObject
        if (left != null) check(value["left_check_id"] == JsonPrimitive(left) && value["scope"] == JsonPrimitive("candidate_comparison")) { "The Gateway did not return the selected comparison." }
        check(value["job_id"]?.jsonPrimitive?.content == jobId && value["check_id"]?.jsonPrimitive?.content == checkId)
        check((value["offset"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0) == offset)
        val next = value["next_offset"]?.jsonPrimitive?.content?.toIntOrNull()
        check(next == null || next > offset)
        val text = buildString {
            if (left != null) append("Baseline: ${value["left_status"]?.jsonPrimitive?.content} · Compared candidate: ${value["status"]?.jsonPrimitive?.content}\n")
            append(value["diff"]?.jsonPrimitive?.content.orEmpty())
            if (next == null && value["truncated"] == JsonPrimitive(true)) append("\nThe Gateway returned a partial diff. Update it to enable paging.")
            val output = value["output"]?.jsonPrimitive?.content.orEmpty()
            if (output.isNotEmpty()) append("\n\nTest output\n").append(output)
        }
        return text to next
    }

    suspend fun restoreCandidate(config: ProviderRequestConfig, job: GatewayEngineeringJob, checkId: String): GatewayEngineeringJob {
        require(job.id.matches(Regex("eng_[a-f0-9]{32}")) && checkId.matches(Regex("[a-f0-9]{64}")))
        val body = buildJsonObject {
            put("revision", job.revision)
            put("check_id", checkId)
        }
        return json.decodeFromString(request(config, "jobs/${job.id}/rewind", body.toString(), userAction = "restore-local-candidate"))
    }

    suspend fun evidence(config: ProviderRequestConfig, jobId: String, receiptId: String): String {
        require(jobId.matches(Regex("eng_[a-f0-9]{32}")) && receiptId.matches(Regex("ev_[a-f0-9]{24}")))
        return request(config, "jobs/$jobId/evidence/$receiptId?preview=true", revalidate = true)
    }

    suspend fun control(config: ProviderRequestConfig, job: GatewayEngineeringJob, action: String): GatewayEngineeringJob {
        require(job.id.matches(Regex("eng_[a-f0-9]{32}")) && action in setOf("approve", "cancel", "request_changes", "pause", "resume"))
        if (action == "approve") require(job.mergeReady && job.pr != null && job.headSha?.matches(Regex("[a-f0-9]{40}")) == true)
        if (action == "pause") require(job.controls.canPause) { "Refresh the saved task before requesting pause." }
        if (action == "resume") require(job.controls.canResume || job.controls.canWithdraw) { "Refresh the saved task before changing its pause request." }
        if (action == "approve") require(job.pause == null || job.controls.status == GatewayEngineeringControlPolicy.Status.AVAILABLE)
        val body = buildJsonObject {
            put("revision", job.revision)
            if (action == "approve") {
                put("pr", requireNotNull(job.pr))
                put("head_sha", requireNotNull(job.headSha))
            }
            if (action in setOf("pause", "resume")) {
                put("head_sha", job.headSha?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
                if (action == "resume") put("pause_id", requireNotNull(job.pause).pauseId)
                if (action == "pause") job.pause?.let { put("previous_pause_id", it.pauseId) }
            }
        }
        return json.decodeFromString(
            request(config, "jobs/${job.id}/$action", body.toString(), action == "approve", userAction = action.takeIf { it in setOf("pause", "resume") }?.let { "$it-engineering-task" })
        )
    }
}

internal class UnsupportedEngineeringGateway : GatewayGraphUnavailableException("This inference endpoint does not expose engineering jobs. Select an engineering gateway endpoint; ordinary chat remains available.", listOf(GatewayGraphPrerequisite.ENGINEERING_SURFACE_UNSUPPORTED))

class GatewayExecutionRejected(
    val code: String,
    httpStatus: Int,
    override val failedStage: String = "provider_admission",
    val retryable: Boolean? = null,
    val inferenceAttempted: Boolean? = null,
    commandOutcomeUnknown: Boolean = false,
    val diagnosticDetails: JsonObject? = null
) : GatewayEngineeringRequestRejected(
    httpStatus,
    "The selected execution profile could not be verified ($code; $failedStage). Saved work is retained; " +
        if (retryable == true) "recheck the selected model when it is ready." else "review the selected profile and gateway status.",
    commandOutcomeUnknown || code == "EXECUTION_OPERATION_UNKNOWN_OUTCOME",
    errorCode = code,
    failedStage = failedStage
) {
    override fun withCommandOutcomeUnknown(unknown: Boolean): GatewayExecutionRejected =
        GatewayExecutionRejected(code, httpStatus, failedStage, retryable, inferenceAttempted, commandOutcomeUnknown || unknown, diagnosticDetails)
}

/** A response rejected this POST; prior uncertain attempts still require command reconciliation. */
open class GatewayEngineeringRequestRejected(
    val httpStatus: Int,
    message: String,
    val commandOutcomeUnknown: Boolean = false,
    val errorCode: String? = null,
    open val failedStage: String? = null
) : IllegalStateException(message) {
    open fun withCommandOutcomeUnknown(unknown: Boolean): GatewayEngineeringRequestRejected =
        GatewayEngineeringRequestRejected(httpStatus, message.orEmpty(), commandOutcomeUnknown || unknown, errorCode, failedStage)
}

package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder
import dev.chungjungsoo.gptmobile.data.diagnostics.ParsedMetadataObservation
import dev.chungjungsoo.gptmobile.data.diagnostics.ParsedMetadataObservation.Outcome
import dev.chungjungsoo.gptmobile.data.diagnostics.ParsedMetadataObservation.Source
import dev.chungjungsoo.gptmobile.data.llama.LlamaMetadataFailure
import dev.chungjungsoo.gptmobile.data.llama.llamaMetadataFailure
import dev.chungjungsoo.gptmobile.data.network.LocalEndpointConnectionPolicy
import dev.chungjungsoo.gptmobile.data.network.LocalServiceHealth
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.boundedMetadata
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewaySurfacePolicy
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayClientExchange
import dev.chungjungsoo.gptmobile.data.research.researchHash
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A successful fresh metadata response contradicted the previously observed loaded runtime. */
private class ServingRuntimeRevalidationException :
    IllegalStateException(
        "REQUEST_IDENTITY_CHANGED: Fresh metadata no longer confirms the selected loaded model; prepare the request again."
    )

/** Metadata stays on the configured route, with autoload disabled. No slot contents are requested. */
internal class LlamaCapacityRepository(
    private val client: () -> io.ktor.client.HttpClient,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val evictIdleConnections: suspend () -> Unit = {},
    private val readClient: () -> io.ktor.client.HttpClient = client,
    private val captureDiagnostic: () -> Long? = AppLogRecorder::operationCaptureEpoch,
    private val recordMetadata: (Long, ParsedMetadataObservation) -> Unit = AppLogRecorder::recordParsedMetadata
) {
    constructor(client: NetworkClient, now: () -> Long = { System.nanoTime() / 1_000_000 }) : this({ client() }, now, client::evictIdleConnections, client::gatewayReadClient)
    private data class Metadata(val capacity: CapacitySnapshot, val template: String, val buildKnown: Boolean, val reportedModel: String?, val templates: JsonObject)
    private val cache = RouteCapabilityCache<Metadata>(now)
    private val metadataFailures = linkedMapOf<String, LlamaMetadataFailure>()
    private val reasoningCache = RouteCapabilityCache<ReasoningTemplateControl>(now)
    private val schemaCache = RouteCapabilityCache<Boolean>(now, negativeTtl = 60_000L)
    private val servingTokens = LlamaServingTokenCounter(now)
    private val gatewayCache = RouteCapabilityCache<GatewayModelCapabilityObservation>(now, positiveTtl = 15_000L, valueTtl = {
        if (it.capacity != null) (20_000L - (it.observationAgeMillis ?: 0)).coerceIn(1L, 15_000L) else 15_000L
    })

    private fun routeRevision(config: ProviderRequestConfig, model: String): String {
        // Registering a new profile can evict an old identity and advance the
        // capability epoch. Complete that memory-only step before caching a read.
        GatewayClientDiagnostics.observeInstance(config, null)
        return "${config.profileUid}|${GatewayClientDiagnostics.routeIdentity(config)}|$model|${LocalServiceHealth.networkEpoch}|${GatewayClientDiagnostics.capabilityEpoch(config)}"
    }

    suspend fun discover(config: ProviderRequestConfig, model: String): CapacitySnapshot? =
        if (GatewayClientDiagnostics.runtimeEpoch(config) != "unobserved") {
            // A known gateway owns its metadata contract. A failed qualification
            // must not fall through to /props, which it may deliberately forbid.
            discoverGateway(config, model)
        } else {
            metadata(config, model)?.capacity ?: discoverGateway(config, model)
        }

    /** Only an already observed gateway is asked to confirm its exact selected serving model. */
    suspend fun discoverGateway(config: ProviderRequestConfig, model: String): CapacitySnapshot? = gatewayMetadata(config, model)?.capacity

    suspend fun gatewayObservation(config: ProviderRequestConfig, model: String): GatewayModelCapabilityObservation? = gatewayMetadata(config, model)

    private suspend fun gatewayMetadata(config: ProviderRequestConfig, model: String): GatewayModelCapabilityObservation? {
        if (GatewayClientDiagnostics.runtimeEpoch(config) == "unobserved" || model.isBlank() || model.length > 512) return null
        if (GatewaySurfacePolicy.shared.rememberedStatus(GatewaySurfacePolicy.identity(config), GatewaySurfacePolicy.Surface.CAPABILITIES) != null) return null
        val epoch = captureDiagnostic()
        val identity = researchHash(routeRevision(config, model))
        return gatewayCache.getOrLoad(identity) {
            val observation = try {
                withTimeoutOrNull(6_000L) {
                    val endpoint = config.buildEndpoint("gateway/capabilities")
                    LocalEndpointConnectionPolicy.probe(endpoint, evictIdleConnections) {
                        gatewayClientExchange(config, "capabilities", safeRead = true) { requestHeaders ->
                            readClient().prepareGet(endpoint) {
                                config.token?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                                requestHeaders.forEach { (name, value) -> header(name, value) }
                                if (LocalEndpointConnectionPolicy.freshConnection(endpoint)) header(HttpHeaders.Connection, "close")
                                parameter("model", model)
                                parameter("autoload", "false")
                                timeout {
                                    connectTimeoutMillis = 2_000
                                    requestTimeoutMillis = 5_000
                                    socketTimeoutMillis = 5_000
                                }
                            }.execute { response ->
                                GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                                GatewaySurfacePolicy.shared.observe(GatewaySurfacePolicy.identity(config), GatewaySurfacePolicy.Surface.CAPABILITIES, response.status.value)
                                if (response.status.value != 200) {
                                    return@execute GatewayModelCapabilityObservation(httpStatus = response.status.value, failureCode = "GATEWAY_CAPABILITY_HTTP_REJECTED", retryable = response.status.value in setOf(408, 429, 502, 503, 504))
                                }
                                val body = response.boundedMetadata(256 * 1024)
                                val observation = parseGatewayModelObservation(body, config, model, now())
                                val responseInstance = response.headers["X-Gateway-Instance-ID"]
                                if (observation.instanceId != null && responseInstance != null && observation.instanceId != responseInstance) {
                                    return@execute GatewayModelCapabilityObservation(httpStatus = 200, failureCode = "GATEWAY_CAPABILITY_IDENTITY_MISMATCH", retryable = false)
                                }
                                GatewayClientDiagnostics.observeInstance(config, observation.instanceId)
                                observation
                            }
                        }
                    }
                } ?: GatewayModelCapabilityObservation(failureCode = "GATEWAY_CAPABILITY_TIMEOUT", retryable = true)
            } catch (cancelled: CancellationException) {
                reportMetadata(epoch, Source.GATEWAY_SELECTED_MODEL, identity, Outcome.CANCELLED)
                throw cancelled
            } catch (failure: Exception) {
                val health = LocalServiceHealth.classify(failure)
                GatewayModelCapabilityObservation(failureCode = "GATEWAY_CAPABILITY_TRANSPORT_FAILURE", failureCategory = health.name, retryable = health in setOf(dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.DNS_FAILED, dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.ROUTE_UNAVAILABLE, dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECTION_REFUSED, dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.CONNECT_TIMEOUT, dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.STREAM_INTERRUPTED, dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.STREAM_IDLE_TIMEOUT, dev.chungjungsoo.gptmobile.data.network.ConnectionHealth.REQUEST_TIMEOUT))
            }
            val outcome = when {
                observation.failureCode == "GATEWAY_CAPABILITY_TIMEOUT" -> Outcome.TIMED_OUT
                observation.failureCode == "GATEWAY_CAPABILITY_TRANSPORT_FAILURE" -> Outcome.READ_FAILED
                observation.failureCode == "GATEWAY_CAPABILITY_IDENTITY_MISMATCH" -> Outcome.IDENTITY_MISMATCH
                observation.httpStatus != null && observation.httpStatus != 200 -> Outcome.HTTP_REJECTED
                observation.capacity != null && observation.failureCode == null && observation.reasonCode == null && observation.observationAgeMillis != null -> Outcome.CAPACITY_VALIDATED
                else -> Outcome.UNVERIFIED
            }
            reportMetadata(epoch, Source.GATEWAY_SELECTED_MODEL, identity, outcome, observation.httpStatus) {
                // Times describe freshness, not a changed semantic value. Stale or
                // unreported freshness cannot enter the validated coalescing path.
                gatewayMetadataValueHash(observation)
            }
            observation
        }?.fresh(now())
    }

    private suspend fun metadata(config: ProviderRequestConfig, model: String, forceRefresh: Boolean = false): Metadata? {
        if (GatewaySurfacePolicy.shared.rememberedStatus(GatewaySurfacePolicy.identity(config), GatewaySurfacePolicy.Surface.PROPS) != null) return null
        val route = config.apiUrl.trim().trimEnd('/')
        val identity = researchHash(routeRevision(config, model))
        val epoch = captureDiagnostic()
        // Issue reporting has its own opt-in and may remain enabled without app logs.
        val rejectionEpoch = AppLogRecorder.diagnosticCaptureEpoch()
        return cache.getOrLoad(identity, forceRefresh = forceRefresh) {
            synchronized(metadataFailures) { metadataFailures.remove(identity) }
            var outcome = Outcome.TIMED_OUT
            var httpStatus: Int? = null
            val metadata = try {
                withTimeoutOrNull(5000L) {
                    val uri = URI(route)
                    require(uri.scheme in setOf("http", "https") && uri.host != null && uri.rawQuery == null && uri.rawFragment == null && uri.userInfo == null)
                    val endpoint = route.removeSuffix("/v1") + "/props"
                    val diagnostic = GatewayClientDiagnostics.withHeaders(config.copy(providerType = config.providerType ?: "LLAMA"), model)
                    val (response, body, requestId) = LocalEndpointConnectionPolicy.probe(config.apiUrl, evictIdleConnections) {
                        gatewayClientExchange(diagnostic, "capabilities", safeRead = true) { headers ->
                            val response = readClient().get(endpoint) {
                                config.token?.takeIf { it.isNotBlank() }?.let { bearerAuth(it) }
                                headers.forEach { (name, value) -> header(name, value) }
                                parameter("model", model)
                                parameter("autoload", "false")
                                if (LocalEndpointConnectionPolicy.freshConnection(config.apiUrl)) header(HttpHeaders.Connection, "close")
                            }
                            httpStatus = response.status.value
                            GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                            val body = try {
                                response.boundedMetadata(if (response.status.value == 200) 1_000_000 else 16 * 1024)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                if (response.status.value == 200) throw failure
                                ""
                            }
                            Triple(response, body, headers["X-Request-ID"])
                        }
                    }
                    val document = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    val error = document?.get("error") as? JsonObject
                    GatewaySurfacePolicy.shared.observe(GatewaySurfacePolicy.identity(config), GatewaySurfacePolicy.Surface.PROPS, response.status.value, (error?.get("code") as? JsonPrimitive)?.contentOrNull)
                    if (response.status.value != 200) {
                        outcome = Outcome.HTTP_REJECTED
                        val failure = llamaMetadataFailure(response.status.value, document, requestId)
                        synchronized(metadataFailures) {
                            if (metadataFailures.size >= 128 && identity !in metadataFailures) metadataFailures.remove(metadataFailures.keys.first())
                            metadataFailures[identity] = failure
                        }
                        AppLogRecorder.recordCapturedEvent(rejectionEpoch, "LocalConnection", "LLAMA_METADATA_REJECTED", failure.diagnosticFields() + ("route" to identity), "W")
                        return@withTimeoutOrNull null
                    }
                    val capacity = parseLlamaCapacity(body, config, model, now())
                    val reportedModel = (document?.get("model_alias") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                        ?: (document?.get("model") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    if (forceRefresh && (capacity == null || reportedModel != model)) {
                        // HTTP 200 with a replaced/sleeping model, missing allocation or
                        // missing exact model proof is not optional transport unavailability.
                        // Discard the earlier positive observation before rejecting admission.
                        cache.invalidate()
                        servingTokens.invalidate()
                        throw ServingRuntimeRevalidationException()
                    }
                    if (capacity == null) {
                        outcome = Outcome.UNVERIFIED
                        return@withTimeoutOrNull null
                    }
                    val root = requireNotNull(document)
                    outcome = if (reportedModel == model) Outcome.CAPACITY_VALIDATED else Outcome.UNVERIFIED
                    Metadata(capacity, (root["chat_template"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (root["build_info"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true, reportedModel, LlamaServingTokenCapability.templateProperties(root))
                }
            } catch (cancelled: CancellationException) {
                reportMetadata(epoch, Source.LLAMA_PROPS, identity, Outcome.CANCELLED, httpStatus)
                throw cancelled
            } catch (changed: ServingRuntimeRevalidationException) {
                reportMetadata(epoch, Source.LLAMA_PROPS, identity, Outcome.RUNTIME_CHANGED, httpStatus)
                throw changed
            } catch (_: Exception) {
                outcome = Outcome.READ_FAILED
                null
            }
            reportMetadata(epoch, Source.LLAMA_PROPS, identity, outcome, httpStatus) {
                metadata?.let {
                    researchHash(
                        buildJsonObject {
                            put("capacity", Json.encodeToJsonElement(it.capacity.copy(observedAtMillis = 0)))
                            put("exactModelProof", it.reportedModel == model)
                            put("buildKnown", it.buildKnown)
                        }.toString()
                    )
                }
            }
            metadata
        }
    }

    private fun reportMetadata(epoch: Long?, source: Source, scopeHash: String, outcome: Outcome, httpStatus: Int? = null, valueHash: () -> String? = { null }) {
        if (epoch == null) return
        // Diagnostic publication cannot replace a provider result or swallow cancellation.
        runCatching { recordMetadata(epoch, ParsedMetadataObservation(source, scopeHash, outcome, valueHash(), httpStatus)) }
    }

    private fun gatewayMetadataValueHash(observation: GatewayModelCapabilityObservation): String = researchHash(
        buildJsonObject {
            put("capacity", observation.capacity?.let { Json.encodeToJsonElement(it.copy(observedAtMillis = 0)) } ?: JsonNull)
            observation.diagnosticFields().filterKeys { it !in setOf("capabilityObservedAtMillis", "capabilityObservationAgeMillis") }.forEach { (key, value) ->
                put(key, value?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
            }
            put("reasoningControl", observation.reasoningControl?.name ?: "UNVERIFIED")
            observation.reasoningProbe?.let { probe ->
                put("probeOutcome", probe.outcome.name)
                put("probeAttempts", probe.attempts)
                put("probeCandidates", JsonObject(probe.candidateOutcomes.toSortedMap().mapValues { JsonPrimitive(it.value.name) }))
            }
        }.toString()
    )

    fun metadataFailure(config: ProviderRequestConfig, model: String): LlamaMetadataFailure? =
        synchronized(metadataFailures) { metadataFailures[researchHash(routeRevision(config, model))] }

    /** Route allocation may omit model identity; a capability action requires the explicit serving-model proof. */
    suspend fun hasExactModelProof(config: ProviderRequestConfig, model: String, capacity: CapacitySnapshot): Boolean {
        if (capacity.provenance != CapacityProvenance.VERIFIED_ROUTE) return false
        return if (capacity.fingerprint.templateRevision.startsWith("gateway:")) {
            gatewayMetadata(config, model)?.capacity?.let { it.fingerprint == capacity.fingerprint && it.fingerprint.resolvedModel == model } == true
        } else {
            metadata(config, model)?.let { it.capacity.fingerprint == capacity.fingerprint && it.reportedModel == model } == true
        }
    }

    /** Count the actual final chat body only on an observed direct private llama.cpp runtime. */
    suspend fun measureRequest(payload: String, config: ProviderRequestConfig, model: String, capacity: CapacitySnapshot?, authorize: suspend () -> Unit): ServingTokenMeasurement? {
        if (config.providerType != "LLAMA" || capacity == null || GatewayClientDiagnostics.runtimeEpoch(config) != "unobserved") return null
        val observed = metadata(config, model) ?: return null
        check(observed.capacity.fingerprint == capacity.fingerprint) { "REQUEST_IDENTITY_CHANGED: The observed serving runtime changed before token measurement; prepare the request again." }
        val capability = LlamaServingTokenCapability.verified(config.apiUrl, model, capacity, observed.reportedModel, observed.templates, observed.buildKnown, knownGateway = false) ?: return null
        val revision = routeRevision(config, model)
        return servingTokens.measure(
            capability,
            payload,
            authorize = {
                authorize()
                check(routeRevision(config, model) == revision) { "REQUEST_IDENTITY_CHANGED: The selected route changed during token measurement." }
            },
            post = { endpoint, body ->
                gatewayClientExchange(config, "other", safeRead = true, method = "POST", knownGateway = false) { headers ->
                    client().preparePost(endpoint) {
                        config.token?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                        headers.forEach { (name, value) -> header(name, value) }
                        parameter("model", model)
                        parameter("autoload", "false")
                        contentType(ContentType.Application.Json)
                        setBody(body)
                        timeout {
                            connectTimeoutMillis = 750
                            requestTimeoutMillis = 1500
                            socketTimeoutMillis = 1500
                        }
                    }.execute { response ->
                        GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                        if (response.status.value == 200) response.boundedMetadata(16 * 1024) else null
                    }
                }
            },
            currentRuntime = { metadata(config, model, forceRefresh = true)?.capacity?.fingerprint },
            scopeRevision = revision
        )
    }

    /** Exact-route proof from an earlier probe; no network or refresh on the fast path. */
    fun cachedReasoningControl(config: ProviderRequestConfig, model: String, capacity: CapacitySnapshot): ReasoningTemplateControl? =
        reasoningCache.freshValue(researchHash("${routeRevision(config, model)}|${capacity.fingerprint}"))

    suspend fun reasoningControl(config: ProviderRequestConfig, model: String, capacity: CapacitySnapshot): ReasoningTemplateControl? {
        if (capacity.fingerprint.templateRevision.startsWith("gateway:")) {
            return gatewayMetadata(config, model)?.takeIf { it.capacity?.fingerprint == capacity.fingerprint }?.reasoningControl
        }
        val metadata = metadata(config, model) ?: return null
        if (metadata.capacity.fingerprint != capacity.fingerprint || !metadata.buildKnown) return null
        return reasoningCache.getOrLoad(researchHash("${routeRevision(config, model)}|${capacity.fingerprint}")) {
            try {
                withTimeoutOrNull(5000L) {
                    // Probe a synthetic prompt only, on the configured route, without loading a model.
                    // Merely mentioning a variable in a template is not evidence that it works.
                    val candidates = ReasoningTemplateControl.entries.filter { control ->
                        Regex("\\b${control.parameter}\\b").containsMatchIn(metadata.template)
                    }
                    for (control in candidates) {
                        val on = applyTemplate(config, model, control, true) ?: continue
                        val off = applyTemplate(config, model, control, false) ?: continue
                        if (ReasoningPolicy.verifiesThinkingToggle(on, off)) return@withTimeoutOrNull control
                    }
                    null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun supportsReviewSchema(config: ProviderRequestConfig, model: String, capacity: CapacitySnapshot? = null): Boolean =
        schemaCache.getOrLoad(researchHash("${routeRevision(config, model)}|${capacity?.fingerprint}|${dev.chungjungsoo.gptmobile.data.github.GitHubReviewSchema.VERSION}")) {
            try {
                withTimeoutOrNull(10_000L) {
                    val control = capacity?.let { reasoningControl(config, model, it) }
                    gatewayClientExchange(config, "chat", safeRead = false, method = "POST", knownGateway = false) { headers ->
                        val response = client().post(config.apiUrl.trim().trimEnd('/').removeSuffix("/v1") + "/v1/chat/completions") {
                            config.token?.takeIf { it.isNotBlank() }?.let { bearerAuth(it) }
                            // This is an independent synthetic inference, never a continuation
                            // of the user's retained gateway job or idempotency identity.
                            val identities = setOf("x-gateway-job-id", "x-gateway-request-id", "x-gateway-attempt-id", "x-request-id", "idempotency-key", "x-idempotency-key")
                            headers.filterKeys { it.lowercase() !in identities }.forEach { (name, value) -> header(name, value) }
                            if (headers.keys.any { it.equals("X-Gateway-Attempt-ID", true) }) header("X-Gateway-Attempt-ID", java.util.UUID.randomUUID().toString())
                            parameter("autoload", "false")
                            contentType(ContentType.Application.Json)
                            if (LocalEndpointConnectionPolicy.freshConnection(config.apiUrl)) header(HttpHeaders.Connection, "close")
                            setBody(
                                buildJsonObject {
                                    put("model", model)
                                    put("stream", false)
                                    put("max_tokens", 256)
                                    put("tool_choice", "none")
                                    put(
                                        "messages",
                                        JsonArray(
                                            listOf(
                                                buildJsonObject {
                                                    put("role", "user")
                                                    put("content", "Return only {\"ok\":false}.")
                                                }
                                            )
                                        )
                                    )
                                    put("response_format", dev.chungjungsoo.gptmobile.data.github.GitHubReviewSchema.probeFormat)
                                    control?.let { put("chat_template_kwargs", buildJsonObject { put(it.parameter, false) }) }
                                }.toString()
                            )
                        }
                        GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                        val body = response.boundedMetadata(64 * 1024)
                        if (response.status.value != 200) return@gatewayClientExchange null
                        val root = Json.parseToJsonElement(body) as? JsonObject ?: return@gatewayClientExchange null
                        val first = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                        val message = first?.get("message") as? JsonObject
                        val text = (message?.get("content") as? JsonPrimitive)?.contentOrNull ?: return@gatewayClientExchange null
                        // The prompt asks for false; only an enforced schema permits true.
                        if (Json.parseToJsonElement(text.trim()) == buildJsonObject { put("ok", true) }) true else null
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } == true

    private suspend fun applyTemplate(config: ProviderRequestConfig, model: String, control: ReasoningTemplateControl, enabled: Boolean): String? {
        val endpoint = config.apiUrl.trim().trimEnd('/').removeSuffix("/v1") + "/apply-template"
        val response = LocalEndpointConnectionPolicy.probe(config.apiUrl, evictIdleConnections) {
            gatewayClientExchange(config, "other", safeRead = false, method = "POST", knownGateway = false) { headers ->
                client().post(endpoint) {
                    config.token?.takeIf { it.isNotBlank() }?.let { bearerAuth(it) }
                    headers.forEach { (name, value) -> header(name, value) }
                    parameter("model", model)
                    parameter("autoload", "false")
                    if (LocalEndpointConnectionPolicy.freshConnection(config.apiUrl)) header(HttpHeaders.Connection, "close")
                    contentType(ContentType.Application.Json)
                    setBody(
                        buildJsonObject {
                            put("model", model)
                            put(
                                "messages",
                                JsonArray(
                                    listOf(
                                        buildJsonObject {
                                            put("role", "user")
                                            put("content", "Template capability check.")
                                        }
                                    )
                                )
                            )
                            put("chat_template_kwargs", buildJsonObject { put(control.parameter, enabled) })
                            put("add_generation_prompt", true)
                        }.toString()
                    )
                }.also {
                    GatewayClientDiagnostics.observe(config, it.status.value, it.call.request.headers["traceparent"]) { name -> it.headers[name] }
                    it.body<String>()
                }
            }
        }
        if (response.status.value != 200) return null
        val body = response.body<String>()
        if (body.length > 1_000_000) return null
        return ((Json.parseToJsonElement(body) as? JsonObject)?.get("prompt") as? JsonPrimitive)?.contentOrNull
    }

    fun invalidate() {
        cache.invalidate()
        reasoningCache.invalidate()
        schemaCache.invalidate()
        servingTokens.invalidate()
        gatewayCache.invalidate()
        synchronized(metadataFailures) { metadataFailures.clear() }
    }
}

/** A gateway may relay measured template proof without exposing its administrative /props surface. */
internal fun parseGatewayReasoningControl(body: String, capacity: CapacitySnapshot): ReasoningTemplateControl? {
    if (body.length > 256 * 1024 || capacity.provenance != CapacityProvenance.VERIFIED_ROUTE) return null
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    val selected = root["selectedModel"] as? JsonObject ?: return null
    val proof = selected["reasoningControl"] as? JsonObject ?: return null
    fun text(value: JsonObject, key: String) = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    fun number(key: String) = (proof[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    val revision = text(selected, "capabilityRevision") ?: return null
    val instance = text(root, "instanceId") ?: return null
    if (capacity.fingerprint.runtimeRevision != "$instance:$revision" ||
        text(selected, "requestedModel") != capacity.fingerprint.requestedModel ||
        text(selected, "reportedModel") != capacity.fingerprint.resolvedModel ||
        number("schemaVersion") != 1L ||
        text(proof, "capabilityRevision") != revision ||
        text(proof, "evidenceOrigin") != "GATEWAY_OBSERVED_TEMPLATE_PROBE" ||
        (proof["templateProbeVerified"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull != true ||
        number("observedAtMillis")?.takeIf { it > 0 } == null
    ) {
        return null
    }
    val digests = listOf("templateDigest", "enabledPromptDigest", "disabledPromptDigest").map { text(proof, it) }
    if (digests.any { it == null || !it.matches(Regex("[a-f0-9]{64}")) } || digests[1] == digests[2]) return null
    return ReasoningTemplateControl.entries.singleOrNull { it.parameter == text(proof, "parameter") }
}

/** Mirror the Gateway allowlist. 'none' and 'off' disable thinking and are never effort choices. */
private fun parseLlamaReasoningCapabilities(caps: JsonObject?): LlamaReasoningCapabilities? {
    if (caps == null) return null
    val efforts = setOf("minimal", "low", "medium", "high", "xhigh", "max")
    fun levels(key: String): List<String> = (caps[key] as? JsonArray)?.takeIf { it.size <= 16 }
        ?.mapNotNull { entry -> (entry as? JsonPrimitive)?.takeIf { it.isString && it.content in efforts }?.content }
        ?.distinct().orEmpty()
    val rejected = levels("reasoning_effort_rejected")
    val supported = levels("reasoning_effort_levels") - rejected.toSet()
    val preserve = (caps["supports_preserve_reasoning"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    if (supported.isEmpty() && rejected.isEmpty() && preserve == null) return null
    return LlamaReasoningCapabilities(supported, rejected, preserve)
}

/** n_ctx is the generation allocation in /props; never divide it by total_slots. */
internal fun parseLlamaCapacity(body: String, config: ProviderRequestConfig, model: String, now: Long): CapacitySnapshot? {
    if (body.length > 1_000_000) return null
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    if ((root["is_sleeping"] as? JsonPrimitive)?.booleanOrNull == true) return null
    val resolved = (root["model_alias"] as? JsonPrimitive)?.contentOrNull ?: (root["model"] as? JsonPrimitive)?.contentOrNull
    if (resolved != null && resolved != model) return null
    val generation = root["default_generation_settings"] as? JsonObject ?: return null
    val allocation = (generation["n_ctx"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 256L..1_048_576L } ?: return null
    val template = (root["chat_template"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (template.isBlank() && resolved == null) return null
    val revision = researchHash(listOf(root["model_path"], root["build_info"], root["runtime_epoch"]).joinToString("|"))
    return CapacitySnapshot(
        RuntimeFingerprint(config.profileUid ?: "unbound", "sha256:${researchHash(config.apiUrl.trim().trimEnd('/'))}", researchHash(config.token.orEmpty()), model, resolved ?: model, revision, LlamaServingTokenCapability.templateRevision(root), "n_ctx=$allocation;slots=${root["total_slots"]}"),
        allocation,
        outputTokens = (root["max_output_tokens"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }?.coerceAtMost(allocation),
        provenance = CapacityProvenance.VERIFIED_ROUTE,
        observedAtMillis = now,
        llamaReasoningCapabilities = if ((root["model_alias"] ?: root["model"]) == JsonPrimitive(model)) {
            parseLlamaReasoningCapabilities(root["chat_template_caps"] as? JsonObject)
        } else {
            null
        }
    )
}

/** Catalog limits and a different model's allocation never become serving evidence. */
internal fun parseGatewayCapacity(body: String, config: ProviderRequestConfig, model: String, now: Long): CapacitySnapshot? {
    if (body.length > 256 * 1024) return null
    val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    if ((root["contractVersion"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull != 1L) return null
    val instance = (root["instanceId"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[a-f0-9]{32}")) } ?: return null
    val selected = root["selectedModel"] as? JsonObject ?: return null
    fun text(key: String) = (selected[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    fun number(key: String) = (selected[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
    if (text("schema") != "gptmobile.gateway.selected-model.v1" ||
        number("schemaVersion") != 1L ||
        text("requestedModel") != model ||
        text("reportedModel") != model ||
        (selected["limitsVerified"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull != true ||
        text("evidenceOrigin") != "GATEWAY_OBSERVED_PROVIDER_METADATA"
    ) {
        return null
    }
    val context = number("contextTokens")?.takeIf { it in 256L..2_097_152L } ?: return null
    val revision = text("capabilityRevision")?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
    if (number("observedAtMillis")?.takeIf { it > 0 } == null) return null
    val output = when (text("outputLimitSource")) {
        "provider_reported" -> number("maxOutputTokens")?.takeIf { it in 1..context } ?: return null
        "context_capacity" -> if (selected["maxOutputTokens"] == null || selected["maxOutputTokens"] == JsonNull) null else return null
        else -> return null
    }
    return CapacitySnapshot(
        RuntimeFingerprint(config.profileUid ?: "unbound", "sha256:${researchHash(config.apiUrl.trim().trimEnd('/'))}", GatewayClientDiagnostics.routeIdentity(config), model, model, "$instance:$revision", "gateway:$revision", "context=$context;output=${output ?: "unreported"}"),
        context,
        outputTokens = output,
        provenance = CapacityProvenance.VERIFIED_ROUTE,
        observedAtMillis = now,
        llamaReasoningCapabilities = if ((number("observationAgeMs") ?: -1L) in 0L until 20_000L) {
            parseLlamaReasoningCapabilities(selected["chatTemplateCaps"] as? JsonObject)
        } else {
            null
        }
    )
}

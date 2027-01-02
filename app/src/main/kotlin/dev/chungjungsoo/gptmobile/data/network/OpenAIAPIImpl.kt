package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ChatCompletionRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.request.ResponsesRequest
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ChatCompletionChunk
import dev.chungjungsoo.gptmobile.data.dto.openai.response.Choice
import dev.chungjungsoo.gptmobile.data.dto.openai.response.Delta
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ErrorDetail
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseCompletedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseCreatedEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseErrorEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseGatewayMetadataEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseInProgressEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseIncompleteEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseObject
import dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponsesStreamEvent
import dev.chungjungsoo.gptmobile.data.dto.openai.response.UnknownEvent
import dev.chungjungsoo.gptmobile.data.model.FreeAiProvider
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayClientDiagnostics
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayPairedRequestSource
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayResponseMetadata
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayResponseMetadata
import dev.chungjungsoo.gptmobile.data.network.gateway.ownerRequest
import dev.chungjungsoo.gptmobile.data.network.gateway.requiresPairedGateway
import dev.chungjungsoo.gptmobile.data.network.gateway.withConnection
import dev.chungjungsoo.gptmobile.data.openrouter.account.recordOpenRouterReceipts
import dev.chungjungsoo.gptmobile.util.applyPlatformStreamingTimeout
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

class OpenAIAPIImpl internal constructor(
    private val networkClient: NetworkClient,
    private val openRouterReceipts: dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterReceiptStore? = null,
    private val pairedRequests: GatewayPairedRequestSource? = null
) : OpenAIAPI {
    private val requestPreparation = ModelRequestPreparation(networkClient)
    private val gatewayApi = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayAPIImpl(networkClient, pairedRequests = pairedRequests)
    private val gatewayControls = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayControlNegotiation(gatewayApi)
    private val gatewayRecovery = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayTerminalRecovery(gatewayApi)

    override suspend fun checkSavedHordeJob(runId: String, chatId: Int, config: ProviderRequestConfig): String = FreeQueuedTransport(networkClient(), requestPreparation).checkSavedHordeJob(runId, chatId, config)

    override suspend fun uploadFile(
        filePath: String,
        fileName: String,
        mimeType: String,
        config: ProviderRequestConfig
    ): UploadedProviderFile {
        val endpoint = config.buildEndpoint("files")
        val responseBody = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayClientExchange(config, "other", safeRead = false, method = "POST", knownGateway = false) { headers ->
            networkClient().preparePost(endpoint) {
                config.token?.let { bearerAuth(it) }
                headers.forEach { (key, value) -> header(key, value) }
                setBody(
                    MultiPartFormDataContent(
                        formData {
                            append("purpose", "user_data")
                            append(
                                "file",
                                File(filePath).readBytes(),
                                Headers.build {
                                    append(HttpHeaders.ContentType, mimeType)
                                    append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                                }
                            )
                        }
                    )
                )
            }.execute { response ->
                GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                response.boundedResponseText()
            }
        }

        val uploadResponse = NetworkClient.openAIJson.decodeFromString<OpenAIFileResponse>(responseBody)
        return UploadedProviderFile(
            id = uploadResponse.id,
            mimeType = uploadResponse.mimeType ?: mimeType,
            name = uploadResponse.filename
        )
    }

    override suspend fun isFileAvailable(fileId: String, config: ProviderRequestConfig): Boolean {
        val endpoint = config.buildEndpoint("files/$fileId")
        return try {
            dev.chungjungsoo.gptmobile.data.network.gateway.gatewayClientExchange(config, "other", safeRead = true, knownGateway = false) { headers ->
                networkClient().prepareGet(endpoint) {
                    config.token?.let { bearerAuth(it) }
                    headers.forEach { (key, value) -> header(key, value) }
                }.execute { response ->
                    GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
                    config.freeDiagnostics?.responded()
                    response.status.isSuccess()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    override fun streamChatCompletion(
        request: ChatCompletionRequest,
        timeoutSeconds: Int,
        config: ProviderRequestConfig
    ): Flow<ChatCompletionChunk> = flow {
        ChatCompletionStream(this, request, timeoutSeconds, config).run()
    }.normalizeFreeTextBlocks(config.freeProvider).recordOpenRouterReceipts(config.openRouterReceipt, openRouterReceipts).flowOn(Dispatchers.IO)

    /** One owner per collection keeps retry, output and accounting state across explicit transport phases. */
    private inner class ChatCompletionStream(
        private val collector: kotlinx.coroutines.flow.FlowCollector<ChatCompletionChunk>,
        private val request: ChatCompletionRequest,
        private val timeoutSeconds: Int,
        initialConfig: ProviderRequestConfig
    ) {
        private var config = (if (initialConfig.freeProvider != null) initialConfig.copy(freeDiagnostics = dev.chungjungsoo.gptmobile.data.free.FreeRequestDiagnostics()) else initialConfig).copy(selectedModel = request.model)
        private var receivedAssistantPayload = false
        private var receivedVisibleText = false
        private var requestDispatched = false
        private var anyRequestDispatched = false
        private var llamaActivity: AutoCloseable? = null
        private var receivedGatewayToolActivity = false
        private val gatewayLogicalAttempt by lazy { java.util.UUID.randomUUID().toString() }
        private val dispatchRetryGuard = ProviderDispatchRetryGuard(config)
        private var receivedTerminal = false
        private var resolvedFreeModel: String? = null
        private var contextCorrected = false
        private var recoveryCheck = false
        private var requestedHealthModel = request.model
        private var transportRetries = 0
        private val transportStartedNs = System.nanoTime()
        private var activeControlReceipt: ReasoningControlReceipt? = null
        private var activeResponseObserver: ProviderResponseObserver? = null
        private val free = initialConfig.freeProvider
        private var preparedRequest = request
        private lateinit var endpoint: String
        private var workerBudget: WorkerRequestBudget? = null
        private var connectionTimeout: Long? = null

        suspend fun run() {
            workerBudget = currentCoroutineContext()[WorkerRequestBudget]
            connectionTimeout = currentCoroutineContext()[ProfileConnectionTimeout]?.millis
            try {
                if (free != null) {
                    FreeProviderPreflight.require(config, request.model)
                }
                var freeModel = free?.let {
                    if (it == FreeAiProvider.LLM7) Llm7FreeModelSelection.resolve(networkClient.inferenceClient(), config, request.model) else dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.requireModel(it, request.model)
                }
                if (free == FreeAiProvider.PORCHLM && request.model == "automatic") {
                    dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.refresh(free)
                    freeModel = dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.models(free).firstOrNull { it.id != "automatic" }
                    check(freeModel != null) { "PorchLM model discovery is unavailable. Retry its status check later." }
                }
                if (free != null) {
                    config = config.copy(freeModelSnapshot = requireNotNull(freeModel))
                    requestedHealthModel = freeModel.id
                    recoveryCheck = dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.beginGeneration(free, freeModel.id, freeCredentialIdentity(free, config.token))
                }
                if (free == FreeAiProvider.POLLINATIONS) PollinationsClassic.requireText(request)
                if (free == FreeAiProvider.PORCHLM) emit(ChatCompletionChunk(applicationNotice = "PorchLM is an educational demonstration model. Responses can be incoherent or inaccurate; use another provider for factual answers."))
                preparedRequest = if (free == null) {
                    request.withEndpointSamplingPolicy(config.apiUrl)
                } else {
                    request.copy(
                        model = requireNotNull(freeModel).id,
                        stream = request.stream && freeModel?.streaming == true,
                        maxTokens = free.outputAllowance(request.maxTokens),
                        maxCompletionTokens = null,
                        tools = request.tools.takeIf { freeModel?.tools == true },
                        toolChoice = request.toolChoice.takeIf { freeModel?.tools == true },
                        models = null,
                        provider = null,
                        plugins = null,
                        topK = null,
                        reasoningEffort = if (free == FreeAiProvider.POLLINATIONS) request.reasoningEffort ?: "low" else request.reasoningEffort.takeIf { free in setOf(FreeAiProvider.KILO, FreeAiProvider.BLOCKRUN) },
                        reasoning = request.reasoning.takeIf { free == FreeAiProvider.KILO },
                        options = null,
                        transforms = null,
                        sessionId = null
                    )
                }
                if (free == FreeAiProvider.AI_HORDE || free == FreeAiProvider.HUGGING_FACE) {
                    FreeQueuedTransport(networkClient.inferenceClient(), requestPreparation).generate(preparedRequest, config, timeoutSeconds) { emit(it) }
                    return
                }
                if (free == null && OpenRouterRateLimitScopes.isOpenRouter(config)) {
                    config = config.copy(
                        openRouterPinnedProvider = OpenRouterRateLimitScopes.pinnedProvider(
                            preparedRequest.provider,
                            !preparedRequest.models.isNullOrEmpty()
                        )
                    )
                }
                config = ProviderConnectivityPreflight.withAvailability(config.apiUrl) {
                    gatewayControls.prepare(GatewayClientDiagnostics.withHeaders(config, request.model))
                }
                endpoint = config.buildEndpoint("chat/completions")

                val guardedRequest: suspend () -> Unit = {
                    // Preflight may reject this attempt before executeRequest runs.
                    // Its receipt must not inherit a prior attempt's headers or dispatch.
                    activeControlReceipt = null
                    activeResponseObserver = null
                    requestDispatched = false
                    ProviderConnectivityPreflight.withAvailability(config.apiUrl) {
                        ProviderCooldown.withPermit(config, ::executeRequest)
                    }
                }
                if (free != null) {
                    config.freeDiagnostics?.permitWaitStartedAt = ProviderElapsedClock.now()
                    try {
                        FreeAiRequestLimiter.shared.withPermit(free, preparedRequest.model, freeCredentialIdentity(free, config.token), guardedRequest)
                    } catch (_: FreeContextRetry) {
                        config.freeDiagnostics?.recorded = false
                        emit(ChatCompletionChunk(applicationNotice = "${free.displayName}: adjusting output to the model's context window and retrying once."))
                        FreeAiRequestLimiter.shared.withPermit(free, preparedRequest.model, freeCredentialIdentity(free, config.token), guardedRequest)
                    }
                } else {
                    ResilientStreamingClient.executeWithRetry(
                        config = ProviderRouteTelemetry.retries(config, ResilientStreamingClient.RetryConfig(maxAttempts = 3, initialDelayMs = 250, maxDelayMs = 1000)),
                        shouldRetry = { dispatchRetryGuard.mayRetry(receivedAssistantPayload || receivedGatewayToolActivity) },
                        shouldRetryFailure = { failure ->
                            if (!receivedAssistantPayload && !receivedGatewayToolActivity && ResilientStreamingClient.causesNeedNetworkRecovery(failure)) {
                                dispatchRetryGuard.rejectedBeforeExecution()
                            }
                            dispatchRetryGuard.mayRetry(receivedAssistantPayload || receivedGatewayToolActivity)
                        },
                        onRetry = { attempt, delay, failure ->
                            // Publish a DNS cooldown only after the bounded retries fail. Each attempt still checks connectivity.
                            LocalServiceHealth.recordLocalFailure(config.apiUrl, failure)
                            transportRetries = attempt
                            if (ResilientStreamingClient.isPrematureConnectionClose(failure)) LocalEndpointConnectionPolicy.peerClosed(endpoint)
                            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                                "ProviderRetry",
                                "CHAT_RETRY · attempt=$attempt delayMs=$delay · ${failure.javaClass.simpleName}: ${failure.message.orEmpty()}",
                                "W"
                            )
                        }
                    ) { guardedRequest() }
                }
            } catch (e: Exception) {
                if (e is CancellationException || e is dev.chungjungsoo.gptmobile.data.agent.ToolDefinitionsRejectedException || e is dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchRejected) throw e
                ProviderConnectivityPreflight.failed(config.apiUrl, e)
                LocalServiceHealth.recordLocalFailure(config.apiUrl, e)
                val gatewayOutcomeUnknown = dispatchRetryGuard.remoteOutcomeUnknown || receivedGatewayToolActivity
                val transportFailure = networkFailureKind(e)
                val providerFailure = providerExceptionDetails(e, receivedAssistantPayload)?.let { failure ->
                    if (ProviderCooldown.durableRateLimits()) {
                        failure.copy(failureDetails = JsonObject(failure.failureDetails.orEmpty() + providerLimitRefusalDetails(config, request.model, receivedAssistantPayload, e)))
                    } else {
                        failure
                    }
                }
                val reservationFailure = generateSequence<Throwable>(e) { it.cause }.take(16).filterIsInstance<dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReservationFailure>().firstOrNull()
                val failureCode = if (reservationFailure != null) "LOCAL_STORAGE_FAILURE" else providerFailure?.code ?: if (transportFailure == NetworkFailureKind.UNKNOWN) "PROVIDER_INVOCATION_FAILED" else transportFailure.code
                val failureRetryable = reservationFailure == null && !gatewayOutcomeUnknown && e !is LocalServiceUnavailableException && e !is ProviderConnectivityPendingException && dispatchRetryGuard.mayRetry(receivedAssistantPayload || receivedGatewayToolActivity) && (providerFailure?.retryable ?: transportFailure.retryable)
                val errorMessage = if (gatewayOutcomeUnknown) {
                    "GATEWAY_OUTCOME_UNKNOWN: The connection ended after a request that allows server tools was dispatched. Check the saved gateway job before resuming; the request was not replayed."
                } else if (reservationFailure != null) {
                    reservationFailure.message.orEmpty()
                } else if (providerFailure != null) {
                    providerFailure.message
                } else if (e.message.orEmpty().startsWith("LOCAL_SERVICE_UNREACHABLE:")) {
                    e.message.orEmpty() + ". Local server offline or unreachable; check the server listen address, port and firewall, then use Test connection to retry immediately."
                } else if (transportFailure != NetworkFailureKind.UNKNOWN) {
                    transportFailure.userMessage(receivedVisibleText, activeResponseObserver?.snapshot()?.httpStatus in 200..299, e)
                } else {
                    when (e) {
                        is java.net.UnknownHostException -> config.freeProvider?.let { "${it.displayName}: DNS could not resolve ${java.net.URI(it.apiUrl).host}. Check this provider's availability and your connection; no alternate host was contacted." } ?: "Network error: Unable to resolve host."
                        is java.nio.channels.UnresolvedAddressException -> "Network error: Unable to resolve address. Check your internet connection."
                        is java.net.ConnectException -> "Network error: Connection refused. Check the API URL."
                        is HttpRequestTimeoutException -> "Request timed out."
                        is java.net.SocketTimeoutException -> "Response timed out while waiting for the next chunk."
                        is javax.net.ssl.SSLException -> "Network error: SSL/TLS connection failed."
                        else -> if (ResilientStreamingClient.isPrematureConnectionClose(e)) {
                            if (receivedAssistantPayload) "STREAM_INTERRUPTED: connection closed during the response." else "Connection closed before the response started. Please retry."
                        } else {
                            dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification.classify(e).userMessage
                        }
                    }
                }
                config.freeDiagnostics?.apply {
                    if (category == null) category = freeFailureCategory(e)
                    if (category == FreeFailureCategory.DNS_RESOLUTION_FAILED) dnsFailed(runCatching { java.net.URI(config.apiUrl).host }.getOrNull().orEmpty())
                    if (e is FreeAiRateLimitException) cooldown = e.cooldown
                }
                config.freeProvider?.let { provider ->
                    if (config.freeDiagnostics?.recorded != true) {
                        val networkFailure = e is java.io.IOException || e is java.nio.channels.UnresolvedAddressException || config.freeDiagnostics?.category == FreeFailureCategory.DNS_RESOLUTION_FAILED
                        val cooldown = FreeAiRequestLimiter.shared.cooldownUntilMillis(provider, request.model, freeCredentialIdentity(provider, config.token))
                        val readiness = when {
                            e is FreeAiRateLimitException -> dev.chungjungsoo.gptmobile.data.free.FreeGenerationReadiness.RATE_LIMITED
                            networkFailure -> dev.chungjungsoo.gptmobile.data.free.FreeGenerationReadiness.UNREACHABLE
                            config.freeDiagnostics?.stage == "preparation" -> dev.chungjungsoo.gptmobile.data.free.FreeGenerationReadiness.INVALID_REQUEST
                            else -> dev.chungjungsoo.gptmobile.data.free.FreeGenerationReadiness.GENERATION_FAILED
                        }
                        if (e !is FreeProviderException) dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.recordFailure(provider, errorMessage, readiness, if (networkFailure) false else null, cooldown, request.model, freeCredentialIdentity(provider, config.token))
                        dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.record(config, request.model, errorMessage, retryAt = cooldown, terminal = config.freeDiagnostics?.terminal ?: false.takeIf { config.freeDiagnostics?.jobId != null })
                    }
                }
                emit(
                    ChatCompletionChunk(
                        providerResponseTiming = activeResponseObserver?.snapshot(),
                        reasoningControlReceipt = activeControlReceipt,
                        error = ErrorDetail(
                            message = errorMessage,
                            type = if (config.freeProvider != null) (config.freeDiagnostics?.category ?: freeFailureCategory(e)).name else providerFailure?.type ?: if (transportFailure == NetworkFailureKind.UNKNOWN) "provider_error" else "network_error",
                            code = if (gatewayOutcomeUnknown) {
                                "GATEWAY_OUTCOME_UNKNOWN"
                            } else if (e is LocalServiceUnavailableException) {
                                "LOCAL_SERVICE_UNREACHABLE"
                            } else {
                                failureCode
                            },
                            retryable = failureRetryable,
                            failureDetails = providerTransportFailureDetails(
                                details = when {
                                    !gatewayOutcomeUnknown && reservationFailure != null -> kotlinx.serialization.json.buildJsonObject {
                                        put("failed_stage", kotlinx.serialization.json.JsonPrimitive("local_reservation"))
                                        put("storage_operation", kotlinx.serialization.json.JsonPrimitive(reservationFailure.operation))
                                        put("failure_origin", kotlinx.serialization.json.JsonPrimitive("APPLICATION"))
                                        put("retryable", kotlinx.serialization.json.JsonPrimitive(false))
                                        put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
                                        put("remote_acceptance", kotlinx.serialization.json.JsonPrimitive("NO"))
                                        put("request_replay_allowed", kotlinx.serialization.json.JsonPrimitive(false))
                                    }
                                    gatewayOutcomeUnknown -> kotlinx.serialization.json.buildJsonObject {
                                        put("failed_stage", kotlinx.serialization.json.JsonPrimitive("gateway_dispatch"))
                                        put("outcome", kotlinx.serialization.json.JsonPrimitive("unknown"))
                                        put("replay_safe", kotlinx.serialization.json.JsonPrimitive(false))
                                    }
                                    e is LocalServiceUnavailableException -> e.failureDetails()
                                    providerFailure != null -> providerFailure.failureDetails
                                    else -> kotlinx.serialization.json.buildJsonObject {
                                        put("code", kotlinx.serialization.json.JsonPrimitive(failureCode))
                                        put(
                                            "failed_stage",
                                            kotlinx.serialization.json.JsonPrimitive(
                                                if (e is ProviderConnectivityPendingException) {
                                                    "provider_admission"
                                                } else if (transportFailure == NetworkFailureKind.UNKNOWN) {
                                                    "stage_not_recorded"
                                                } else {
                                                    transportFailure.failedStage
                                                }
                                            )
                                        )
                                        if (e is ProviderConnectivityPendingException) {
                                            put("dispatch_state", kotlinx.serialization.json.JsonPrimitive("PRECHECK_REJECTED"))
                                            put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
                                        }
                                        put("retryable", kotlinx.serialization.json.JsonPrimitive(failureRetryable))
                                        if (e is ProviderConnectivityPendingException) {
                                            put("waiting_for_connectivity", kotlinx.serialization.json.JsonPrimitive(true))
                                            put("retry_after_ms", kotlinx.serialization.json.JsonPrimitive(e.retryAfterMs))
                                        }
                                        put("partial_output_preserved", kotlinx.serialization.json.JsonPrimitive(receivedAssistantPayload))
                                    }
                                },
                                error = e,
                                timing = activeResponseObserver?.snapshot(),
                                dispatched = requestDispatched,
                                receivedPayload = receivedAssistantPayload,
                                receivedVisibleText = receivedVisibleText,
                                generationCompleted = receivedTerminal,
                                replayAllowed = failureRetryable,
                                requiresReconciliation = gatewayOutcomeUnknown,
                                httpAttempt = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.latestHttpAttemptEvidence()
                            ),
                            providerLimit = providerLimitDecision(config, request.model, receivedAssistantPayload || receivedGatewayToolActivity, e)
                                ?: dev.chungjungsoo.gptmobile.data.network.gateway.gatewayCapabilityWait(config, request.model, e, anyRequestDispatched, receivedAssistantPayload || receivedGatewayToolActivity)
                                ?: providerConnectivityWait(config, request.model, e, anyRequestDispatched, receivedAssistantPayload || receivedGatewayToolActivity)
                        )
                    )
                )
            } finally {
                llamaActivity?.close()
                if (recoveryCheck) config.freeProvider?.let { dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.endGeneration(it, requestedHealthModel, freeCredentialIdentity(it, config.token)) }
            }
        }

        private suspend fun emit(chunk: ChatCompletionChunk) {
            collector.emit(chunk)
        }

        private suspend fun executeRequest() {
            LocalConnectionPreflight.requireReady(config.apiUrl)
            config.freeDiagnostics?.permitAcquiredAt = ProviderElapsedClock.now()
            if (transportRetries > 0) emit(ChatCompletionChunk(retryDurationMs = (System.nanoTime() - transportStartedNs) / 1_000_000, retryAttempts = transportRetries))
            config.freeDiagnostics?.stage = "preparation"
            var admittedOutputTokens: Int? = null
            val gatewayRequest = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayConversationRequest(NetworkClient.openAIJson.encodeToString(preparedRequest), config)
            val admittedPayload = requestPreparation.prepare(gatewayRequest.payload, config.copy(onSerializedOutputTokens = { admittedOutputTokens = it }), preparedRequest.model, null)
            // The serializer bridge retains intent even when no response arrives. A
            // request observation must not masquerade as a provider response chunk.
            val reasoningControlReceipt = ReasoningControlReceipt.fromPayload(admittedPayload, config)
                .copy(physicalAttemptId = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.receipts?.lastOrNull()?.physicalAttemptId)
                .also { activeControlReceipt = it }
            // Continuation needs the admitted physical cap in every chat mode,
            // including ordinary Free chats whose profile allows a larger output.
            if (free != null || config.captureGenerationReceipt || config.requestRole == "synthesis") admittedOutputTokens?.let { emit(ChatCompletionChunk(serializedOutputTokens = it)) }
            val quotaReservation = free?.let { provider ->
                val receipt = config.freeDiagnostics?.admission
                val estimate = dev.chungjungsoo.gptmobile.data.context.RequestAdmission.estimate(admittedPayload)
                FreeAiRequestLimiter.shared.reserveAttempt(provider, preparedRequest.model, freeCredentialIdentity(provider, config.token), receipt?.promptTokens ?: estimate.promptTokens, receipt?.outputTokens ?: preparedRequest.maxTokens?.toLong() ?: provider.defaultOutputTokens.toLong())
            }
            val usageReceipt = FreeTokenUsageReceipt()
            var dispatchStarted = false
            var definitelyNotTransmitted = false
            var diagnosticHeaders = emptyMap<String, String>()
            try {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val monitor = dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExecutionMonitor.prepare(
                    config,
                    preparedRequest.model,
                    networkClient::gatewayReadClient,
                    pairedRequests,
                    if (config.gatewayExecutionTelemetry) gatewayLogicalAttempt else ""
                )
                gatewayRequest.beforeDispatch(config)
                currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityResumeContext]?.beforeDispatch(config)
                val paired = if (config.gatewayExclusiveLevel != null && config.requiresPairedGateway) {
                    pairedRequests.ownerRequest(config, "POST", "/chat/completions", admittedPayload)
                } else {
                    null
                }
                suspend fun transmit() = paired.withConnection {
                    gatewayRequest.armDispatch(config)
                    config.freeDiagnostics?.stage = "dispatch"
                    config.freeDiagnostics?.attempted()
                    dispatchStarted = true
                    val responseObserver = ProviderResponseObserver(physicalAttemptId = reasoningControlReceipt.physicalAttemptId).also { activeResponseObserver = it }
                    dispatchRetryGuard.dispatched()
                    requestDispatched = true
                    anyRequestDispatched = true
                    diagnosticHeaders = GatewayClientDiagnostics.requestHeaders(config, "chat", "POST")
                    dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobPollCoordinator.continuing(config)
                    (paired?.http ?: networkClient.inferenceClient()).preparePost(paired?.endpoint ?: endpoint) {
                        applyPlatformStreamingTimeout(timeoutSeconds, workerBudget, connectionTimeout)
                        contentType(ContentType.Application.Json)
                        setBody(admittedPayload)
                        accept(if (preparedRequest.stream) ContentType.Text.EventStream else ContentType.Application.Json)
                        (paired?.token ?: config.token)?.takeIf { it.isNotBlank() && (free == null || free.acceptsUserToken) }?.let { bearerAuth(it) }
                        (paired?.requestHeaders(diagnosticHeaders) ?: diagnosticHeaders).forEach { (key, value) -> header(key, value) }
                        monitor?.headers?.forEach { (key, value) -> header(key, value) }
                        if (LocalEndpointConnectionPolicy.freshConnection(paired?.endpoint ?: endpoint)) header(HttpHeaders.Connection, "close")
                    }.execute { response ->
                        dev.chungjungsoo.gptmobile.data.network.gateway.requireGatewayExclusiveReceipt(config, response.status.value) { response.headers[it] }
                        if (response.status.isSuccess()) monitor?.acknowledge(response.headers["X-Nexus-Gateway-ID"])
                        readChatResponse(response, admittedPayload, reasoningControlReceipt, responseObserver, usageReceipt, gatewayRequest.commandId)
                    }
                }
                if (monitor == null) transmit() else monitor.observe { transmit() }
            } catch (error: Exception) {
                GatewayClientDiagnostics.failed(config, diagnosticHeaders, error, "chat")
                definitelyNotTransmitted = !dispatchStarted || error is java.net.UnknownHostException || error is java.nio.channels.UnresolvedAddressException
                throw error
            } finally {
                if (dispatchStarted) dev.chungjungsoo.gptmobile.data.network.gateway.GatewayJobPollCoordinator.continuing(config)
                GatewayClientDiagnostics.finished(diagnosticHeaders)
                FreeAiRequestLimiter.shared.settle(quotaReservation, usageReceipt.settledTokens(), definitelyNotTransmitted)
            }
        }

        private suspend fun readChatResponse(response: io.ktor.client.statement.HttpResponse, admittedPayload: String, reasoningControlReceipt: ReasoningControlReceipt, responseObserver: ProviderResponseObserver, usageReceipt: FreeTokenUsageReceipt, commandId: String?) {
            responseObserver.headersReceived(response.status.value) { response.headers[it] }
            if (response.status.isSuccess()) {
                dispatchRetryGuard.accepted()
                ProviderCooldown.observeQuota(config) { response.headers[it] }
            }
            // Retain acceptance before parsing: even a reasoning-only interrupted stream has a request identity.
            emit(ChatCompletionChunk(providerResponseTiming = responseObserver.snapshot(), reasoningControlReceipt = reasoningControlReceipt))
            ProviderConnectivityPreflight.responseReceived(config.apiUrl)
            GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
            config.freeDiagnostics?.responded()
            if (!response.status.isSuccess()) {
                readRejectedChatResponse(response, admittedPayload, reasoningControlReceipt, responseObserver, commandId)
                return
            }

            free?.let { dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.recordAccepted(it) }
            LocalServiceHealth.recordLocalHandshakeSuccess(config.apiUrl)
            config.freeDiagnostics?.stage = "generation"
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                "Provider",
                "REQUEST_ACCEPTED · model=${request.model} · server=${response.headers["Server"].orEmpty().take(120)} · requestId=${providerRequestIdentity { response.headers[it] }} · requestedOutputCap=${preparedRequest.maxTokens} · requestedReasoning=${preparedRequest.reasoningEffort ?: preparedRequest.reasoning?.toString() ?: "provider-default"} · reasoningCapabilityVerified=false · templateThinking=${preparedRequest.chatTemplateKwargs?.get("enable_thinking")} · serverEffectiveSettings=unverified"
            )
            // Absence is also observed: later responses must not inherit an earlier gateway route.
            val gatewayMetadata = gatewayResponseMetadata { response.headers[it] } ?: GatewayResponseMetadata()

            if (config.openRouterReceipt != null) {
                emit(openRouterHeaderChunk(response.headers["X-Generation-Id"], response.headers["X-OpenRouter-Cache-Status"]))
            }

            // llama.cpp and other compatible providers return choices[].message for stream=false.
            val responseType = response.contentType()
            if (responseType?.match(ContentType.Application.Json) == true ||
                (!preparedRequest.stream && responseType?.match(ContentType.Text.EventStream) != true)
            ) {
                readJsonChatResponse(response, admittedPayload, reasoningControlReceipt, responseObserver, usageReceipt, gatewayMetadata)
                return
            }
            readSseChatResponse(response, admittedPayload, reasoningControlReceipt, responseObserver, usageReceipt, gatewayMetadata, commandId)
        }

        private suspend fun readRejectedChatResponse(response: io.ktor.client.statement.HttpResponse, admittedPayload: String, reasoningControlReceipt: ReasoningControlReceipt, responseObserver: ProviderResponseObserver, commandId: String?) {
            val errorBody = readProviderErrorBody(response, if (free != null) 16_384 else 256 * 1024)
            val structuredFailure = structuredProviderFailure(errorBody, response.status.value)
            val waitRefusal = providerRateLimitWaitRefusal(config, commandId, dispatchRetryGuard.remoteOutcomeUnknown || receivedGatewayToolActivity, receivedAssistantPayload, response.headers["X-Gateway-Job-ID"], structuredFailure)
            val rejected = JsonObject(
                kotlinx.serialization.json.buildJsonObject {
                    put("failed_stage", "model_invocation")
                    put("http_status", response.status.value)
                    responseObserver.snapshot().serverRequestId?.let { put("server_request_id", it) }
                } + ProviderRejectionDiagnostics.response(response.status.value, errorBody, ProviderRejectionDiagnostics.Contract.CHAT_COMPLETIONS, endpoint, preparedRequest.model.takeIf { config.providerType == "CUSTOM" }) +
                    structuredFailure.orEmpty() +
                    requestPayloadRejection(
                        response.status.value,
                        admittedPayload,
                        config,
                        preparedRequest.model,
                        receivedAssistantPayload || receivedGatewayToolActivity || dispatchRetryGuard.remoteOutcomeUnknown,
                        response.headers::get
                    )
            )
            val rejectionDetails = ProviderRejectionDiagnostics.rejectedToolContract(rejected, admittedPayload) ?: rejected
            val retainedGatewayAttempts = hasRetainedGatewayAttempts(rejectionDetails)
            val gatewayBound = commandId != null ||
                config.requireGatewayConversation ||
                config.gatewayConversationSync ||
                config.gatewayConversationId != null ||
                response.headers["X-Gateway-Job-ID"] != null ||
                retainedGatewayAttempts
            val failureDetails = providerSchemaRejectionBoundary(
                rejectionDetails,
                response.status.value,
                receivedPayload = receivedAssistantPayload || receivedGatewayToolActivity,
                remoteOutcomeUnknown = dispatchRetryGuard.remoteOutcomeUnknown,
                gatewayBound = gatewayBound || config.gatewayConversationKey != null
            )
            // Error responses also own durable job identity. Publish trusted headers
            // before any saved-result lookup which may itself lose connectivity.
            gatewayResponseMetadata { response.headers[it] }?.let { metadata ->
                emit(ChatCompletionChunk(gatewayMetadata = metadata, providerResponseTiming = responseObserver.snapshot(), reasoningControlReceipt = reasoningControlReceipt))
            }
            if (free == null) {
                gatewayRecovery.read(response.status.value, failureDetails, config, preparedRequest.model, response.headers["X-Gateway-Job-ID"])?.let { saved ->
                    receivedAssistantPayload = receivedAssistantPayload || saved.hasAssistantStreamPayload()
                    receivedTerminal = true
                    emit(saved.copy(providerResponseTiming = responseObserver.snapshot(), reasoningControlReceipt = reasoningControlReceipt))
                    return
                }
                providerBudgetFailure(errorBody, response.status.value, failureDetails, responseObserver.snapshot().serverRequestId, receivedAssistantPayload, response.headers[HttpHeaders.RetryAfter], response.status.value == 402 && waitRefusal == null)?.let { denied ->
                    val uncertain = receivedGatewayToolActivity || dispatchRetryGuard.remoteOutcomeUnknown
                    emit(
                        ChatCompletionChunk(
                            providerResponseTiming = responseObserver.snapshot(),
                            reasoningControlReceipt = reasoningControlReceipt,
                            error = ErrorDetail(
                                message = if (uncertain) uncertainGatewayFailureMessage(denied.message) else denied.message,
                                code = if (uncertain) "GATEWAY_OUTCOME_UNKNOWN" else denied.code,
                                type = if (uncertain) "gateway_outcome_unknown" else "provider_billing_error",
                                retryable = false,
                                failureDetails = if (uncertain) uncertainGatewayFailureDetails(denied.failureDetails, responseObserver.snapshot(), denied.code) else denied.failureDetails
                            )
                        )
                    )
                    return
                }
                providerHttpRateLimitRefusal(response.status.value, failureDetails, waitRefusal, responseObserver.snapshot(), receivedAssistantPayload, dispatchRetryGuard.remoteOutcomeUnknown || receivedGatewayToolActivity)?.let { denied ->
                    emit(
                        ChatCompletionChunk(
                            providerResponseTiming = responseObserver.snapshot(),
                            reasoningControlReceipt = reasoningControlReceipt,
                            error = ErrorDetail(message = denied.message, code = denied.code, type = "provider_rate_limit", retryable = false, failureDetails = denied.failureDetails)
                        )
                    )
                    return
                }
            }
            if (free != null && !retainedGatewayAttempts) {
                val retryAt = retainFreeHttpFailure(config, preparedRequest.model, response.status.value, errorBody) { response.headers[it] }
                val retrySeconds = retryAt?.let { ((it - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(1) }
                val detail = providerErrorDetails(errorBody, dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure.parse(response.status.value, errorBody).message(), config.token)
                dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.recordHttpFailure(free, response.status.value, detail, retryAt, preparedRequest.model, errorBody, freeCredentialIdentity(free, config.token))
                dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.record(config, preparedRequest.model, detail, response.status.value, errorBody, { response.headers[it] }, retryAt)
                if (retrySeconds != null) throw FreeAiRateLimitException(free, retrySeconds, cooldown = config.freeDiagnostics?.cooldown, localBlock = false)
                val contextLimit = rejectedFreeContextLimit(response.status.value, errorBody)
                if (contextLimit != null && !contextCorrected && !receivedAssistantPayload && !receivedGatewayToolActivity) {
                    dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.learnContextLimit(free, preparedRequest.model, contextLimit)
                    config = config.copy(freeModelSnapshot = config.freeModelSnapshot?.let { it.copy(contextTokens = minOf(it.contextTokens ?: contextLimit, contextLimit)) })
                    // A fixed-ceiling route cannot repair context overflow by
                    // pretending to request less output than its server allows.
                    if (free.fixedOutputTokens == null) {
                        contextCorrected = true
                        val retryBody = NetworkClient.openAIJson.parseToJsonElement(NetworkClient.openAIJson.encodeToString(preparedRequest)) as kotlinx.serialization.json.JsonObject
                        val retryContext = currentCoroutineContext()
                        val hasTools = modelToolResultReserve(
                            retryBody,
                            config.nextToolResultReserveTokens,
                            config.allowToolRequests,
                            config.requestRole,
                            retryContext[dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope]?.forRequest(config.requestRole)?.advertisedTools ?: 0,
                            retryContext[dev.chungjungsoo.gptmobile.data.agent.SavedPageDeliveryRound] != null
                        ) > 0
                        val minimum = minimumModelOutput(
                            retryBody,
                            config,
                            preparedRequest.maxTokens?.toLong(),
                            config.freeModelSnapshot?.outputTokens?.toLong(),
                            hasTools
                        )
                        preparedRequest = preparedRequest.copy(maxTokens = contextRepairOutputTokens(preparedRequest.maxTokens, contextLimit, minimum))
                        throw FreeContextRetry()
                    }
                }
            }
            if (response.status.value == 400 &&
                config.providerType == "CUSTOM" &&
                config.requestRole == "primary" &&
                free == null &&
                workerBudget == null &&
                !gatewayBound &&
                config.gatewayExclusiveLevel == null &&
                !config.gatewayOwnerControl &&
                waitRefusal == null &&
                config.extraHeaders.keys.none { it.startsWith("X-Gateway-", ignoreCase = true) } &&
                dispatchRetryGuard.mayRetry(receivedAssistantPayload || receivedGatewayToolActivity)
            ) {
                preparedRequest.repairCustomOutputField(errorBody, admittedPayload)?.let { corrected ->
                    // Use the existing attempt budget, authorization and exact wire
                    // admission. The corrected request cannot qualify for this repair again.
                    preparedRequest = corrected
                    dispatchRetryGuard.rejectedBeforeExecution()
                    throw java.io.IOException("Retrying with the supported completion limit field")
                }
            }
            val parameter = rejectedSamplingParameter(errorBody)
            if (response.status.value == 400 && parameter != null && !retainedGatewayAttempts && dispatchRetryGuard.mayRetry(receivedAssistantPayload || receivedGatewayToolActivity)) {
                val sanitized = when (parameter) {
                    "temperature" -> preparedRequest.copy(temperature = null)
                    "top_p" -> preparedRequest.copy(topP = null)
                    else -> preparedRequest
                }
                if (sanitized != preparedRequest) {
                    preparedRequest = sanitized
                    dispatchRetryGuard.rejectedBeforeExecution()
                    throw java.io.IOException("Retrying without unsupported sampling parameter: $parameter")
                }
            }
            if (!retainedGatewayAttempts && response.status.value in listOf(429, 502, 503, 504) && ResilientStreamingClient.providerAllowsRetry(errorBody)) {
                throw ProviderCooldown.rejected(
                    config,
                    response.status.value,
                    response.headers[HttpHeaders.RetryAfter],
                    knownNotAccepted = response.status.value == 429 && waitRefusal == null,
                    waitRefusal = waitRefusal.takeIf { response.status.value == 429 },
                    rateReset = response.headers["X-RateLimit-Reset"],
                    errorOrigin = response.headers["X-OpenRouter-Error-Origin"],
                    errorType = rateLimitErrorType(errorBody),
                    limitSource = OpenRouterRateLimitScopes.sourceFromBody(errorBody)
                )
            }
            if (!retainedGatewayAttempts) throwIfToolDefinitionsRejected(response.status.value, !request.tools.isNullOrEmpty(), errorBody)

            val errorMessage = if (free != null) {
                freeHttpErrorMessage(response.status.value, errorBody, config.token)
            } else if (ProviderRejectionDiagnostics.isOpenRouterChatNotFound(response.status.value, endpoint)) {
                ProviderRejectionDiagnostics.openRouterNotFoundMessage(failureDetails, providerErrorDetails(errorBody, "HTTP 404", config.token))
            } else if (response.status.value in setOf(401, 402, 403)) {
                dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure.parse(response.status.value, errorBody).message()
            } else {
                providerErrorDetails(errorBody, "HTTP ${response.status.value}", config.token).let { config.customNotFound(response.status.value, errorBody, preparedRequest.model, it) }
            }
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                "Provider",
                "HTTP_ERROR · status=${response.status.value} · model=${request.model} · detail=$errorMessage",
                "E"
            )

            val contract = providerResponseContractFailure(errorBody)
            emit(
                ChatCompletionChunk(
                    providerResponseTiming = responseObserver.snapshot(),
                    reasoningControlReceipt = reasoningControlReceipt,
                    error = ErrorDetail(
                        message = contract?.message ?: if (free?.acceptsUserToken == true || response.status.value !in setOf(401, 402, 403)) config.readableProviderError(errorMessage, response.status.value.toString()) else errorMessage,
                        type = if (contract != null) "provider_contract_error" else config.freeDiagnostics?.category?.name ?: "http_error",
                        code = contract?.code ?: (failureDetails?.get("code") as? JsonPrimitive)?.content ?: response.status.value.toString(),
                        retryable = (failureDetails?.get("retryable") as? JsonPrimitive)?.booleanOrNull,
                        failureDetails = failureDetails,
                        providerLimit = providerLimitDecision(config, request.model, receivedAssistantPayload || receivedGatewayToolActivity, FreeProviderException(config.freeDiagnostics?.category ?: FreeFailureCategory.REQUEST_INVALID, "HTTP ${response.status.value}"))
                    )
                )
            )
            return
        }

        private suspend fun readJsonChatResponse(response: io.ktor.client.statement.HttpResponse, admittedPayload: String, reasoningControlReceipt: ReasoningControlReceipt, responseObserver: ProviderResponseObserver, usageReceipt: FreeTokenUsageReceipt, gatewayMetadata: GatewayResponseMetadata) {
            val responseBody = response.boundedResponseText()
            val decoded = decodeOpenAICompletion(NetworkClient.openAIJson, responseBody)
            responseObserver.observeChatRoute(response.call.request.url.toString(), decoded.id, decoded.provider)
            config.freeDiagnostics?.response = FreeResponseObservation.fromHeaders("json") { response.headers[it] }.withChunk(decoded)
            usageReceipt.observe(decoded.usage, decoded.hasAssistantStreamPayload())
            usageReceipt.completed(decoded.error == null)
            if (decoded.error == null && decoded.hasAssistantStreamPayload()) ProviderCooldown.accepted(config)
            val chunk = decoded.copy(
                choices = decoded.choices?.map { choice ->
                    if (choice.message != null && choice.finishReason == null) choice.copy(finishReason = "stop") else choice
                },
                gatewayMetadata = gatewayMetadata,
                gatewayProvenance = decoded.gatewayProvenance?.takeIf { gatewayMetadata.transportVerified },
                gatewayRecovery = decoded.gatewayRecovery?.takeIf { gatewayMetadata.transportVerified },
                gatewayTiming = decoded.gatewayTiming?.takeIf { gatewayMetadata.transportVerified },
                gatewayDeliveryTiming = decoded.gatewayDeliveryTiming?.takeIf { gatewayMetadata.transportVerified },
                providerResponseTiming = responseObserver.parsed(decoded.hasAssistantGeneratedOutput()),
                reasoningControlReceipt = reasoningControlReceipt,
                error = decoded.error?.let { error ->
                    val category = providerPayloadFailure(error.code, error.message, preparedRequest.toolChoice, !preparedRequest.tools.isNullOrEmpty())
                    config.freeDiagnostics?.category = category
                    val contract = dev.chungjungsoo.gptmobile.data.network.error.ProviderContractFailure.find(error.code, error.message)
                    val uncertainToolWork = dispatchRetryGuard.remoteOutcomeUnknown || decoded.gatewayProgress?.event in setOf("tool_started", "tool_completed", "tool_failed", "remote_tool_handoff")
                    val structured = structuredProviderFailure(responseBody, response.status.value)
                    val semantic = providerPayloadSemanticFailure(error.copy(type = error.type ?: rateLimitErrorType(responseBody)), response.status.value, structured, responseObserver.snapshot().serverRequestId, receivedAssistantPayload || decoded.hasAssistantStreamPayload(), decoded.id, dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetEvidence.metadata(responseBody))
                    val reportedMessage = semantic?.message ?: contract?.message ?: "${category.name}: " + config.readableProviderError(providerErrorDetails(responseBody, error.message, config.token), error.code)
                    val details = ProviderRejectionDiagnostics.rejectedToolContract(semantic?.failureDetails ?: structured, admittedPayload, error.code, error.type)
                    error.copy(
                        message = if (uncertainToolWork) uncertainGatewayFailureMessage(reportedMessage) else reportedMessage,
                        code = if (uncertainToolWork) "GATEWAY_OUTCOME_UNKNOWN" else semantic?.code ?: contract?.code ?: error.code,
                        type = if (uncertainToolWork) {
                            "gateway_outcome_unknown"
                        } else if (contract != null) {
                            "provider_contract_error"
                        } else {
                            category.name.lowercase()
                        },
                        retryable = if (uncertainToolWork || contract != null || hasRetainedGatewayAttempts(details)) false else (semantic?.failureDetails?.get("retryable") as? JsonPrimitive)?.booleanOrNull ?: error.retryable,
                        failureDetails = if (uncertainToolWork) uncertainGatewayFailureDetails(details, responseObserver.snapshot(), error.code) else details
                    )
                }
            )
            if (free != null) {
                val usable = chunk.error == null && chunk.choices.orEmpty().any { !it.effectiveDelta.content.isNullOrBlank() || !it.effectiveDelta.toolCalls.isNullOrEmpty() }
                if (free == FreeAiProvider.POLLINATIONS) {
                    config.freeDiagnostics?.let { diagnostics ->
                        diagnostics.response?.let { observation ->
                            val key = responseDigest("${config.profileUid}|${freeCredentialIdentity(free, config.token)}|$admittedPayload")
                            diagnostics.response = UnusableResponseCache.shared.observe(key, responseBody, observation, usable)
                        }
                    }
                }
                if (usable) {
                    dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.recordResponse(free, chunk.model, response.headers["X-RateLimit-Remaining"] ?: response.headers["X-RateLimit-Remaining-Output"], freeCredentialIdentity(free, config.token), preparedRequest.model)
                } else {
                    if (chunk.error == null) config.freeDiagnostics?.category = if (config.freeDiagnostics?.response?.repeatedUnusableCache == true) FreeFailureCategory.CACHED_UNUSABLE_RESPONSE else noVisibleAnswerCategory(chunk.choices.orEmpty().any { !it.effectiveDelta.effectiveReasoning.isNullOrBlank() }, chunk.choices.orEmpty().any { it.finishReason == "length" })
                    dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.recordTerminalFailure(free, preparedRequest.model, config.freeDiagnostics?.category?.name ?: chunk.error?.message ?: "No visible answer received", credentialIdentity = freeCredentialIdentity(free, config.token))
                    dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.record(config, preparedRequest.model, chunk.error?.message ?: "No visible answer received", status = 200, header = { response.headers[it] }, retryAt = dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.status.value[free]?.retryAt, terminal = true)
                }
            }
            if (free != null && !chunk.model.isNullOrBlank()) dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("FreeProvider", "MODEL_RESOLVED · profile=${config.profileUid} · requested=${request.model} · resolved=${chunk.model} · capabilityVerification=unverified")
            chunk.gatewayTiming?.takeIf { gatewayMetadata.transportVerified }?.record(providerRequestIdentity { response.headers[it] })
            emit(chunk)
            if (free != null) {
                freeResponseOutcome(
                    free,
                    chunk.choices.orEmpty().any { !it.effectiveDelta.content.isNullOrBlank() },
                    chunk.choices.orEmpty().any { !it.effectiveDelta.toolCalls.isNullOrEmpty() },
                    chunk.error != null,
                    chunk.choices.orEmpty().any { it.finishReason == "length" },
                    chunk.choices.orEmpty().any { !it.effectiveDelta.effectiveReasoning.isNullOrBlank() },
                    config.freeDiagnostics?.category
                )?.let { emit(it) }
            }
            return
        }

        private suspend fun readSseChatResponse(response: io.ktor.client.statement.HttpResponse, admittedPayload: String, reasoningControlReceipt: ReasoningControlReceipt, responseObserver: ProviderResponseObserver, usageReceipt: FreeTokenUsageReceipt, gatewayMetadata: GatewayResponseMetadata, commandId: String?) {
            // If gateway metadata is present, emit an initial chunk carrying the metadata
            var firstChunk = true
            var receivedToolCalls = false
            var receivedAnswer = false
            var receivedReasoning = false
            var receivedError = false
            var reachedOutputLimit = false
            var parseFailures = 0
            config.freeDiagnostics?.response = FreeResponseObservation.fromHeaders("event-stream") { response.headers[it] }

            // Success - read SSE stream
            val channel = response.bodyAsChannel()
            val events = ProviderEventReader(channel)
            val terminalDrain = TerminalStreamDrain()
            while (!channel.isClosedForRead) {
                val remaining = terminalDrain.remainingMillis()
                val line = if (remaining == null) {
                    events.readLine()
                } else {
                    withTimeoutOrNull(remaining) { events.readLine() }
                } ?: break
                val data = SseUtils.extractSseData(line) ?: continue

                // OpenAI sends "[DONE]" as final message
                if (data == "[DONE]") {
                    receivedTerminal = true
                    break
                }

                val decoded = try {
                    decodeOpenAICompletion(NetworkClient.openAIJson, data)
                } catch (_: kotlinx.serialization.SerializationException) {
                    parseFailures++
                    config.freeDiagnostics?.response = config.freeDiagnostics?.response?.copy(discardedChunks = parseFailures)
                    continue
                }
                // A frame can contain accepted output/usage or server tool activity and an error together.
                // Observe the complete frame before deciding whether any request can be replayed.
                val acceptedPayload = receivedAssistantPayload || decoded.hasAssistantStreamPayload() || decoded.usage != null
                receivedGatewayToolActivity = receivedGatewayToolActivity || decoded.gatewayProgress?.event in setOf("tool_started", "tool_completed", "tool_failed", "remote_tool_handoff")
                val streamError = decoded.error
                val streamFailureDetails = streamError?.let { structuredProviderFailure(data, response.status.value) }
                val streamWaitRefusal = providerRateLimitWaitRefusal(config, commandId, dispatchRetryGuard.remoteOutcomeUnknown || receivedGatewayToolActivity, false, response.headers["X-Gateway-Job-ID"] ?: decoded.gatewayProgress?.jobId ?: gatewayMetadata.jobId, streamFailureDetails)
                val semantic = streamError?.let { providerPayloadSemanticFailure(it.copy(type = it.type ?: rateLimitErrorType(data)), response.status.value, streamFailureDetails, responseObserver.snapshot().serverRequestId, acceptedPayload, decoded.id, dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetEvidence.metadata(data)) }
                    ?.let { failure -> if (failure.failureDetails?.get("provider_failure_kind") == JsonPrimitive("RATE_LIMIT")) failure.copy(failureDetails = JsonObject(failure.failureDetails.orEmpty() + providerWaitRefusalFields(streamWaitRefusal))) else failure }
                val retainedGatewayAttempts = hasRetainedGatewayAttempts(streamFailureDetails)
                val deferredRateLimit = if (streamError != null &&
                    !retainedGatewayAttempts &&
                    semantic?.code == "429" &&
                    semantic.failureDetails?.get("retryable") != JsonPrimitive(false) &&
                    currentCoroutineContext()[ProviderWaitContext]?.durableRateLimits == true &&
                    streamWaitRefusal == null
                ) {
                    ProviderCooldown.rejected(
                        config,
                        429,
                        response.headers[HttpHeaders.RetryAfter],
                        knownNotAccepted = !acceptedPayload,
                        rateReset = response.headers["X-RateLimit-Reset"],
                        errorOrigin = response.headers["X-OpenRouter-Error-Origin"],
                        errorType = rateLimitErrorType(data),
                        limitSource = OpenRouterRateLimitScopes.sourceFromBody(data),
                        checkpointContinuationAllowed = true,
                        observedHttpStatus = response.status.value,
                        serverRequestId = responseObserver.snapshot().serverRequestId
                    )
                } else {
                    null
                }
                responseObserver.observeChatRoute(response.call.request.url.toString(), decoded.id, decoded.provider)
                val parsingTiming = responseObserver.parsed(decoded.hasAssistantGeneratedOutput())
                config.freeDiagnostics?.response = config.freeDiagnostics?.response?.withChunk(decoded)
                usageReceipt.observe(decoded.usage, decoded.hasAssistantStreamPayload())
                if (semantic == null && !retainedGatewayAttempts && !acceptedPayload && !receivedGatewayToolActivity && !dispatchRetryGuard.remoteOutcomeUnknown) {
                    decoded.error?.let { error ->
                        if (error.retryable != false && ResilientStreamingClient.isRetryable(IllegalStateException("${error.code.orEmpty()} ${error.message}"))) {
                            throw java.io.IOException("Gateway/provider transient error: ${error.message}")
                        }
                    }
                }
                val chunk = decoded.error?.let { error ->
                    val category = providerPayloadFailure(error.code, error.message, preparedRequest.toolChoice, !preparedRequest.tools.isNullOrEmpty())
                    config.freeDiagnostics?.category = category
                    val originalDetails = deferredRateLimit?.let { streamRateLimitFailureDetails(it, semantic?.failureDetails ?: streamFailureDetails, responseObserver.snapshot(), acceptedPayload, receivedVisibleText || decoded.choices.orEmpty().any { !it.effectiveDelta.content.isNullOrEmpty() }) }
                        ?: semantic?.failureDetails ?: streamFailureDetails
                    val details = ProviderRejectionDiagnostics.rejectedToolContract(originalDetails, admittedPayload, error.code, error.type)
                    val contract = dev.chungjungsoo.gptmobile.data.network.error.ProviderContractFailure.find(error.code, error.message)
                    val uncertainToolWork = receivedGatewayToolActivity || dispatchRetryGuard.remoteOutcomeUnknown
                    val reportedMessage = semantic?.message ?: contract?.message ?: "${category.name}: " + config.readableProviderError(providerErrorDetails(data, error.message, config.token), error.code)
                    decoded.copy(
                        error = error.copy(
                            message = if (uncertainToolWork) uncertainGatewayFailureMessage(reportedMessage) else reportedMessage,
                            code = if (uncertainToolWork) "GATEWAY_OUTCOME_UNKNOWN" else semantic?.code ?: contract?.code ?: error.code,
                            type = if (uncertainToolWork) {
                                "gateway_outcome_unknown"
                            } else if (contract != null) {
                                "provider_contract_error"
                            } else {
                                category.name.lowercase()
                            },
                            retryable = if (acceptedPayload || deferredRateLimit != null || uncertainToolWork || contract != null || hasRetainedGatewayAttempts(details)) false else (semantic?.failureDetails?.get("retryable") as? JsonPrimitive)?.booleanOrNull ?: error.retryable,
                            failureDetails = if (uncertainToolWork) uncertainGatewayFailureDetails(details, responseObserver.snapshot(), error.code) else details,
                            providerLimit = deferredRateLimit?.let { providerLimitDecision(config, request.model, acceptedPayload, it) }
                        )
                    )
                } ?: decoded
                chunk.gatewayTiming?.takeIf { gatewayMetadata.transportVerified }?.record(providerRequestIdentity { response.headers[it] })
                chunk.timings?.let { timings ->
                    fun measured(value: Double?): String = value?.takeIf { it.isFinite() && it >= 0 }?.toString() ?: "Not measured"
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("Provider", "SERVER_TIMINGS · requestId=${providerRequestIdentity { response.headers[it] }} · queueMs=${measured(timings.queueMs)} · prefillMs=${measured(timings.promptMs)} · generationMs=${measured(timings.predictedMs)} · promptTokens=${timings.promptTokens ?: "Not measured"} · generatedTokens=${timings.predictedTokens ?: "Not measured"}")
                }
                val observedChunk = chunk.copy(gatewayProvenance = chunk.gatewayProvenance?.takeIf { gatewayMetadata.transportVerified }, gatewayRecovery = chunk.gatewayRecovery?.takeIf { gatewayMetadata.transportVerified }, gatewayTiming = chunk.gatewayTiming?.takeIf { gatewayMetadata.transportVerified }, gatewayDeliveryTiming = chunk.gatewayDeliveryTiming?.takeIf { gatewayMetadata.transportVerified }, providerResponseTiming = parsingTiming, reasoningControlReceipt = reasoningControlReceipt, observedFinishReason = chunk.choices.orEmpty().firstNotNullOfOrNull { it.finishReason })
                if (free != null && !chunk.model.isNullOrBlank() && resolvedFreeModel != chunk.model) {
                    resolvedFreeModel = chunk.model
                    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("FreeProvider", "MODEL_RESOLVED · profile=${config.profileUid} · requested=${request.model} · resolved=${chunk.model} · capabilityVerification=unverified")
                }
                receivedTerminal = receivedTerminal || chunk.error != null || chunk.choices.orEmpty().any { it.finishReason != null }
                if (receivedTerminal) terminalDrain.markTerminal()
                receivedReasoning = receivedReasoning || chunk.choices.orEmpty().any { !it.effectiveDelta.effectiveReasoning.isNullOrBlank() }
                receivedAnswer = receivedAnswer || chunk.choices.orEmpty().any { !it.effectiveDelta.content.isNullOrBlank() }
                receivedVisibleText = receivedVisibleText || receivedAnswer
                receivedError = receivedError || chunk.error != null
                if (free != null && chunk.error != null) dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.record(config, preparedRequest.model, chunk.error.message, status = 200, body = data, event = "error", terminal = true)
                reachedOutputLimit = reachedOutputLimit || chunk.choices.orEmpty().any { it.finishReason == "length" }
                if (llamaActivity == null && chunk.hasAssistantStreamPayload()) {
                    llamaActivity = dev.chungjungsoo.gptmobile.data.llama.LlamaGenerationActivity.started(config, request.model, providerRequestIdentity { response.headers[it] })
                }
                receivedAssistantPayload = acceptedPayload || chunk.hasAssistantStreamPayload()
                receivedToolCalls = receivedToolCalls || chunk.choices.orEmpty().any { !it.effectiveDelta.toolCalls.isNullOrEmpty() }
                // Tool assembly commits only after the entire stream is validated.
                // A malformed chunk can contain missing arguments even when a later
                // finish marker looks valid, so retain the text but never execute it.
                val publishedChunk = if (receivedToolCalls) observedChunk.copy(choices = chunk.choices?.map { if (it.finishReason in setOf("tool_calls", "function_call", "stop")) it.copy(finishReason = null) else it }) else observedChunk
                if (firstChunk) {
                    firstChunk = false
                    emit(publishedChunk.copy(gatewayMetadata = gatewayMetadata))
                } else {
                    emit(publishedChunk)
                }
                if (receivedError) break
            }
            // Observe an empty response before its terminal error or retry decision.
            if (firstChunk) {
                emit(ChatCompletionChunk(gatewayMetadata = gatewayMetadata, providerResponseTiming = responseObserver.snapshot(), reasoningControlReceipt = reasoningControlReceipt))
            }
            if (!receivedTerminal) throw java.io.EOFException("STREAM_INTERRUPTED: provider closed SSE before a completion marker")
            usageReceipt.completed(!receivedError && parseFailures == 0)
            if (!receivedError && parseFailures == 0 && receivedAssistantPayload) ProviderCooldown.accepted(config)
            if (parseFailures > 0 && !receivedError) {
                receivedError = true
                config.freeDiagnostics?.category = FreeFailureCategory.STREAM_DEGRADED
                emit(ChatCompletionChunk(error = ErrorDetail("STREAM_DEGRADED: $parseFailures response chunks could not be decoded. Usable text was retained, but completeness and tool arguments cannot be verified.", "stream_degraded", code = "STREAM_DEGRADED"), providerResponseTiming = responseObserver.snapshot(), reasoningControlReceipt = reasoningControlReceipt))
            }
            if (receivedTerminal && receivedToolCalls && !receivedError) emit(ChatCompletionChunk(streamFinished = true))
            if (free != null) {
                if (!receivedError && (receivedAnswer || receivedToolCalls)) {
                    dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.recordResponse(free, resolvedFreeModel, response.headers["X-RateLimit-Remaining"] ?: response.headers["X-RateLimit-Remaining-Output"], freeCredentialIdentity(free, config.token), preparedRequest.model)
                } else {
                    if (!receivedError) config.freeDiagnostics?.category = noVisibleAnswerCategory(receivedReasoning, reachedOutputLimit)
                    dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.recordTerminalFailure(free, preparedRequest.model, config.freeDiagnostics?.category?.name ?: "Provider returned an error", credentialIdentity = freeCredentialIdentity(free, config.token))
                    if (config.freeDiagnostics?.recorded != true) dev.chungjungsoo.gptmobile.data.free.FreeProviderDiagnostics.record(config, preparedRequest.model, if (receivedError) "Provider returned an error" else "No visible answer received", status = 200, retryAt = dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.status.value[free]?.retryAt, terminal = true)
                }
                freeResponseOutcome(free, receivedAnswer, receivedToolCalls, receivedError, reachedOutputLimit, receivedReasoning)?.let { emit(it) }
            }
        }
    }

    override fun streamResponses(
        request: ResponsesRequest,
        timeoutSeconds: Int,
        config: ProviderRequestConfig
    ): Flow<ResponsesStreamEvent> = flow {
        ResponsesStream(this, request, timeoutSeconds, config).run()
    }.flowOn(Dispatchers.IO)

    /** Responses uses the same bounded transport phases while retaining its own acceptance and usage state. */
    private inner class ResponsesStream(
        private val collector: kotlinx.coroutines.flow.FlowCollector<ResponsesStreamEvent>,
        private val request: ResponsesRequest,
        private val timeoutSeconds: Int,
        private val config: ProviderRequestConfig
    ) {
        private var receivedResponsePayload = false
        private var receivedVisibleText = false
        private var requestDispatched = false
        private var anyRequestDispatched = false
        private var activeResponseObserver: ProviderResponseObserver? = null
        private val dispatchRetryGuard = ProviderDispatchRetryGuard(config)
        private var receivedTerminal = false
        private var resolvedFreeModel: String? = null
        private var preparedRequest = request.withModelSamplingPolicy()
        private var effectiveConfig = config.copy(selectedModel = request.model)
        private lateinit var endpoint: String
        private var workerBudget: WorkerRequestBudget? = null
        private var connectionTimeout: Long? = null

        suspend fun run() {
            workerBudget = currentCoroutineContext()[WorkerRequestBudget]
            connectionTimeout = currentCoroutineContext()[ProfileConnectionTimeout]?.millis
            try {
                effectiveConfig = ProviderConnectivityPreflight.withAvailability(config.apiUrl) {
                    gatewayControls.prepare(GatewayClientDiagnostics.withHeaders(effectiveConfig, request.model))
                }
                check(!effectiveConfig.requiresPairedGateway) { "This Gateway connection requires the chat completions protocol." }
                endpoint = effectiveConfig.buildEndpoint("responses")

                ResilientStreamingClient.executeWithRetry(
                    config = ProviderRouteTelemetry.retries(config, ResilientStreamingClient.RetryConfig(maxAttempts = 3, initialDelayMs = 250, maxDelayMs = 1000)),
                    shouldRetry = { dispatchRetryGuard.mayRetry(receivedResponsePayload) },
                    shouldRetryFailure = { failure ->
                        if (!receivedResponsePayload && ResilientStreamingClient.causesNeedNetworkRecovery(failure)) {
                            // DNS/unresolved-address failures never reached the remote endpoint, even
                            // when this route permits server tools. Clear dispatch uncertainty before
                            // the bounded transport retry; accepted streams remain checkpoint-only.
                            dispatchRetryGuard.rejectedBeforeExecution()
                        }
                        dispatchRetryGuard.mayRetry(receivedResponsePayload)
                    },
                    onRetry = { attempt, delay, failure ->
                        // As in chat, a transient DNS failure must not block its own recovery attempt.
                        LocalServiceHealth.recordLocalFailure(effectiveConfig.apiUrl, failure)
                        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                            "ProviderRetry",
                            "RESPONSES_RETRY · attempt=$attempt delayMs=$delay · ${failure.javaClass.simpleName}: ${failure.message.orEmpty()}",
                            "W"
                        )
                    }
                ) {
                    executeRequest()
                }
            } catch (e: Exception) {
                if (e is CancellationException || e is dev.chungjungsoo.gptmobile.data.agent.ToolDefinitionsRejectedException || e is dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchRejected) throw e
                ProviderConnectivityPreflight.failed(effectiveConfig.apiUrl, e)
                LocalServiceHealth.recordLocalFailure(effectiveConfig.apiUrl, e)
                val gatewayOutcomeUnknown = dispatchRetryGuard.remoteOutcomeUnknown
                val transportFailure = networkFailureKind(e)
                val providerFailure = providerExceptionDetails(e, receivedResponsePayload)?.let { failure ->
                    if (ProviderCooldown.durableRateLimits()) {
                        failure.copy(failureDetails = JsonObject(failure.failureDetails.orEmpty() + providerLimitRefusalDetails(effectiveConfig, request.model, receivedResponsePayload, e)))
                    } else {
                        failure
                    }
                }
                val reservationFailure = generateSequence<Throwable>(e) { it.cause }.take(16).filterIsInstance<dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReservationFailure>().firstOrNull()
                val failureCode = if (reservationFailure != null) "LOCAL_STORAGE_FAILURE" else providerFailure?.code ?: if (transportFailure == NetworkFailureKind.UNKNOWN) "PROVIDER_INVOCATION_FAILED" else transportFailure.code
                val failureRetryable = reservationFailure == null && !gatewayOutcomeUnknown && e !is LocalServiceUnavailableException && e !is ProviderConnectivityPendingException && dispatchRetryGuard.mayRetry(receivedResponsePayload) && (providerFailure?.retryable ?: transportFailure.retryable)
                val errorMessage = if (gatewayOutcomeUnknown) {
                    "GATEWAY_OUTCOME_UNKNOWN: The connection ended after a request that allows server tools was dispatched. Check the saved gateway job before resuming; the request was not replayed."
                } else if (reservationFailure != null) {
                    reservationFailure.message.orEmpty()
                } else if (providerFailure != null) {
                    providerFailure.message
                } else if (e.message.orEmpty().startsWith("LOCAL_SERVICE_UNREACHABLE:")) {
                    e.message.orEmpty() + ". Local server offline or unreachable; check the server listen address, port and firewall, then use Test connection to retry immediately."
                } else if (transportFailure != NetworkFailureKind.UNKNOWN) {
                    transportFailure.userMessage(receivedVisibleText, activeResponseObserver?.snapshot()?.httpStatus in 200..299, e)
                } else {
                    when (e) {
                        is java.net.UnknownHostException -> "Network error: Unable to resolve host."
                        is java.nio.channels.UnresolvedAddressException -> "Network error: Unable to resolve address. Check your internet connection."
                        is java.net.ConnectException -> "Network error: Connection refused. Check the API URL."
                        is HttpRequestTimeoutException -> "Request timed out."
                        is java.net.SocketTimeoutException -> "Response timed out while waiting for the next chunk."
                        is javax.net.ssl.SSLException -> "Network error: SSL/TLS connection failed."
                        else -> if (ResilientStreamingClient.isPrematureConnectionClose(e)) {
                            if (receivedResponsePayload) "STREAM_INTERRUPTED: connection closed during the response." else "Connection closed before the response started. Please retry."
                        } else {
                            dev.chungjungsoo.gptmobile.data.network.error.ErrorClassification.classify(e).userMessage
                        }
                    }
                }
                emit(
                    ResponseErrorEvent(
                        message = errorMessage,
                        code = if (gatewayOutcomeUnknown) {
                            "GATEWAY_OUTCOME_UNKNOWN"
                        } else if (e is LocalServiceUnavailableException) {
                            "LOCAL_SERVICE_UNREACHABLE"
                        } else {
                            failureCode
                        },
                        failureDetails = providerTransportFailureDetails(
                            details = when {
                                !gatewayOutcomeUnknown && reservationFailure != null -> kotlinx.serialization.json.buildJsonObject {
                                    put("failed_stage", kotlinx.serialization.json.JsonPrimitive("local_reservation"))
                                    put("storage_operation", kotlinx.serialization.json.JsonPrimitive(reservationFailure.operation))
                                    put("failure_origin", kotlinx.serialization.json.JsonPrimitive("APPLICATION"))
                                    put("retryable", kotlinx.serialization.json.JsonPrimitive(false))
                                    put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
                                    put("remote_acceptance", kotlinx.serialization.json.JsonPrimitive("NO"))
                                    put("request_replay_allowed", kotlinx.serialization.json.JsonPrimitive(false))
                                }
                                gatewayOutcomeUnknown -> kotlinx.serialization.json.buildJsonObject {
                                    put("failed_stage", kotlinx.serialization.json.JsonPrimitive("gateway_dispatch"))
                                    put("outcome", kotlinx.serialization.json.JsonPrimitive("unknown"))
                                    put("replay_safe", kotlinx.serialization.json.JsonPrimitive(false))
                                }
                                e is LocalServiceUnavailableException -> e.failureDetails()
                                providerFailure != null -> providerFailure.failureDetails
                                else -> kotlinx.serialization.json.buildJsonObject {
                                    put("code", kotlinx.serialization.json.JsonPrimitive(failureCode))
                                    put(
                                        "failed_stage",
                                        kotlinx.serialization.json.JsonPrimitive(
                                            if (e is ProviderConnectivityPendingException) {
                                                "provider_admission"
                                            } else if (transportFailure == NetworkFailureKind.UNKNOWN) {
                                                "stage_not_recorded"
                                            } else {
                                                transportFailure.failedStage
                                            }
                                        )
                                    )
                                    if (e is ProviderConnectivityPendingException) {
                                        put("dispatch_state", kotlinx.serialization.json.JsonPrimitive("PRECHECK_REJECTED"))
                                        put("dispatched", kotlinx.serialization.json.JsonPrimitive(false))
                                    }
                                    put("retryable", kotlinx.serialization.json.JsonPrimitive(failureRetryable))
                                    if (e is ProviderConnectivityPendingException) {
                                        put("waiting_for_connectivity", kotlinx.serialization.json.JsonPrimitive(true))
                                        put("retry_after_ms", kotlinx.serialization.json.JsonPrimitive(e.retryAfterMs))
                                    }
                                    put("partial_output_preserved", kotlinx.serialization.json.JsonPrimitive(receivedResponsePayload))
                                }
                            },
                            error = e,
                            timing = activeResponseObserver?.snapshot(),
                            dispatched = requestDispatched,
                            receivedPayload = receivedResponsePayload,
                            receivedVisibleText = receivedVisibleText,
                            generationCompleted = receivedTerminal,
                            replayAllowed = failureRetryable,
                            requiresReconciliation = gatewayOutcomeUnknown,
                            httpAttempt = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.latestHttpAttemptEvidence()
                        ),
                        providerLimit = providerLimitDecision(effectiveConfig, request.model, receivedResponsePayload, e)
                            ?: dev.chungjungsoo.gptmobile.data.network.gateway.gatewayCapabilityWait(effectiveConfig, request.model, e, anyRequestDispatched, receivedResponsePayload)
                            ?: providerConnectivityWait(effectiveConfig, request.model, e, anyRequestDispatched, receivedResponsePayload)
                    )
                )
            }
        }

        private suspend fun emit(event: ResponsesStreamEvent) {
            collector.emit(event)
        }

        private suspend fun executeRequest() {
            // Reset before the availability gate, including retries rejected
            // without dispatch after a preceding transport/DNS failure.
            requestDispatched = false
            activeResponseObserver = null
            ProviderConnectivityPreflight.withAvailability(effectiveConfig.apiUrl) {
                LocalConnectionPreflight.requireReady(effectiveConfig.apiUrl)
                ProviderCooldown.withPermit(effectiveConfig) {
                    effectiveConfig.freeDiagnostics?.stage = "preparation"
                    var admittedOutputTokens: Int? = null
                    val gatewayRequest = dev.chungjungsoo.gptmobile.data.network.gateway.gatewayConversationRequest(NetworkClient.openAIJson.encodeToString(preparedRequest), effectiveConfig)
                    val admittedPayload = requestPreparation.prepare(gatewayRequest.payload, effectiveConfig.copy(onSerializedOutputTokens = { admittedOutputTokens = it }), preparedRequest.model, null)
                    val dispatch = kotlinx.coroutines.currentCoroutineContext()[RequestDispatchContext]
                    val physicalAttempt = dispatch?.receipts?.lastOrNull()?.physicalAttemptId
                    val reasoningControl = dispatch?.serializedReasoningControls?.lastOrNull()?.takeIf { it.physicalAttemptId == physicalAttempt }
                        ?: ReasoningControlReceipt.fromPayload(admittedPayload, effectiveConfig).copy(physicalAttemptId = physicalAttempt)
                    gatewayRequest.beforeDispatch(effectiveConfig)
                    currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCapabilityResumeContext]?.beforeDispatch(effectiveConfig)
                    gatewayRequest.armDispatch(effectiveConfig)
                    effectiveConfig.freeDiagnostics?.stage = "dispatch"
                    effectiveConfig.freeDiagnostics?.attempted()
                    dispatchRetryGuard.dispatched()
                    requestDispatched = true
                    anyRequestDispatched = true
                    val responseObserver = ProviderResponseObserver().also { activeResponseObserver = it }
                    dev.chungjungsoo.gptmobile.data.network.gateway.gatewayClientExchange(effectiveConfig, "chat", safeRead = false, method = "POST", knownGateway = false) { diagnosticHeaders ->
                        networkClient.inferenceClient().preparePost(endpoint) {
                            applyPlatformStreamingTimeout(timeoutSeconds, workerBudget, connectionTimeout)
                            contentType(ContentType.Application.Json)
                            setBody(admittedPayload)
                            accept(ContentType.Text.EventStream)
                            effectiveConfig.token?.let { bearerAuth(it) }
                            diagnosticHeaders.forEach { (key, value) -> header(key, value) }
                        }.execute { response ->
                            dev.chungjungsoo.gptmobile.data.network.gateway.requireGatewayExclusiveReceipt(effectiveConfig, response.status.value) { response.headers[it] }
                            readResponse(response, admittedPayload, responseObserver, gatewayRequest.commandId, reasoningControl, admittedOutputTokens)
                        }
                    }
                }
            }
        }

        private suspend fun readResponse(
            response: io.ktor.client.statement.HttpResponse,
            admittedPayload: String,
            responseObserver: ProviderResponseObserver,
            commandId: String?,
            reasoningControl: ReasoningControlReceipt,
            admittedOutputTokens: Int?
        ) {
            responseObserver.headersReceived(response.status.value) { response.headers[it] }
            if (response.status.isSuccess()) {
                dispatchRetryGuard.accepted()
                ProviderCooldown.observeQuota(effectiveConfig) { response.headers[it] }
            }
            emit(
                ResponseGatewayMetadataEvent(
                    providerResponseTiming = responseObserver.snapshot(),
                    reasoningControlReceipt = reasoningControl,
                    serializedOutputTokens = admittedOutputTokens
                )
            )
            ProviderConnectivityPreflight.responseReceived(effectiveConfig.apiUrl)
            GatewayClientDiagnostics.observe(config, response.status.value, response.call.request.headers["traceparent"]) { response.headers[it] }
            effectiveConfig.freeDiagnostics?.responded()
            if (!response.status.isSuccess()) {
                readRejectedResponse(response, admittedPayload, responseObserver, commandId)
                return
            }
            readSseResponse(response, responseObserver, commandId, reasoningControl)
        }

        private suspend fun readRejectedResponse(response: io.ktor.client.statement.HttpResponse, admittedPayload: String, responseObserver: ProviderResponseObserver, commandId: String?) {
            val errorBody = readProviderErrorBody(response, 256 * 1024)
            val structuredFailure = structuredProviderFailure(errorBody, response.status.value)
            val waitRefusal = providerRateLimitWaitRefusal(effectiveConfig, commandId, dispatchRetryGuard.remoteOutcomeUnknown, receivedResponsePayload, response.headers["X-Gateway-Job-ID"], structuredFailure)
            val rejectionDetails = JsonObject(
                mapOf("failed_stage" to JsonPrimitive("model_invocation"), "http_status" to JsonPrimitive(response.status.value)) +
                    ProviderRejectionDiagnostics.response(response.status.value, errorBody, ProviderRejectionDiagnostics.Contract.OPENAI_RESPONSES, endpoint, preparedRequest.model.takeIf { effectiveConfig.providerType == "CUSTOM" }) +
                    structuredFailure.orEmpty()
            )
            val retainedGatewayAttempts = hasRetainedGatewayAttempts(rejectionDetails)
            val failureDetails = providerSchemaRejectionBoundary(
                rejectionDetails,
                response.status.value,
                receivedPayload = receivedResponsePayload,
                remoteOutcomeUnknown = dispatchRetryGuard.remoteOutcomeUnknown,
                gatewayBound = commandId != null ||
                    effectiveConfig.requireGatewayConversation ||
                    effectiveConfig.gatewayConversationSync ||
                    effectiveConfig.gatewayConversationId != null ||
                    effectiveConfig.gatewayConversationKey != null ||
                    response.headers["X-Gateway-Job-ID"] != null ||
                    retainedGatewayAttempts
            )
            providerBudgetFailure(
                errorBody,
                response.status.value,
                failureDetails,
                responseObserver.snapshot().serverRequestId,
                receivedResponsePayload,
                response.headers[HttpHeaders.RetryAfter],
                response.status.value == 402 && waitRefusal == null
            )?.let { denied ->
                emit(
                    if (dispatchRetryGuard.remoteOutcomeUnknown) {
                        denied.copy(
                            message = uncertainGatewayFailureMessage(denied.message),
                            code = "GATEWAY_OUTCOME_UNKNOWN",
                            failureDetails = uncertainGatewayFailureDetails(denied.failureDetails, responseObserver.snapshot(), denied.code)
                        )
                    } else {
                        denied
                    }
                )
                return
            }
            providerHttpRateLimitRefusal(response.status.value, failureDetails, waitRefusal, responseObserver.snapshot(), receivedResponsePayload, dispatchRetryGuard.remoteOutcomeUnknown)?.let { denied ->
                emit(denied)
                return
            }
            val parameter = rejectedSamplingParameter(errorBody)
            if (response.status.value == 400 && parameter != null && !retainedGatewayAttempts && dispatchRetryGuard.mayRetry(receivedResponsePayload)) {
                val sanitized = when (parameter) {
                    "temperature" -> preparedRequest.copy(temperature = null)
                    "top_p" -> preparedRequest.copy(topP = null)
                    else -> preparedRequest
                }
                if (sanitized != preparedRequest) {
                    preparedRequest = sanitized
                    dispatchRetryGuard.rejectedBeforeExecution()
                    throw java.io.IOException("Retrying without unsupported sampling parameter: $parameter")
                }
            }
            if (!retainedGatewayAttempts && response.status.value in listOf(429, 502, 503, 504)) {
                throw ProviderCooldown.rejected(
                    effectiveConfig,
                    response.status.value,
                    response.headers[HttpHeaders.RetryAfter],
                    knownNotAccepted = response.status.value == 429 && waitRefusal == null,
                    waitRefusal = waitRefusal.takeIf { response.status.value == 429 },
                    rateReset = response.headers["X-RateLimit-Reset"],
                    errorOrigin = response.headers["X-OpenRouter-Error-Origin"],
                    errorType = rateLimitErrorType(errorBody),
                    limitSource = OpenRouterRateLimitScopes.sourceFromBody(errorBody)
                )
            }
            if (!retainedGatewayAttempts) throwIfToolDefinitionsRejected(response.status.value, !request.tools.isNullOrEmpty(), errorBody)

            val errorMessage = if (response.status.value in setOf(401, 402, 403)) dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure.parse(response.status.value, errorBody).message() else providerErrorDetails(errorBody, "HTTP ${response.status.value}", effectiveConfig.token).let { effectiveConfig.customNotFound(response.status.value, errorBody, preparedRequest.model, it) }
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                "Provider",
                "HTTP_ERROR · status=${response.status.value} · model=${request.model} · detail=$errorMessage",
                "E"
            )

            val rejection = JsonObject(
                ProviderRejectionDiagnostics.response(response.status.value, errorBody, ProviderRejectionDiagnostics.Contract.OPENAI_RESPONSES, endpoint, preparedRequest.model.takeIf { effectiveConfig.providerType == "CUSTOM" }) +
                    requestPayloadRejection(
                        response.status.value,
                        admittedPayload,
                        effectiveConfig,
                        preparedRequest.model,
                        receivedResponsePayload || dispatchRetryGuard.remoteOutcomeUnknown,
                        response.headers::get
                    )
            )
            emit(
                ResponseErrorEvent(
                    message = if (response.status.value in setOf(401, 402, 403)) errorMessage else effectiveConfig.readableProviderError(errorMessage, response.status.value.toString()),
                    code = response.status.value.toString(),
                    // The bounded backend receipts and refusal flags outrank generic rejection metadata.
                    failureDetails = JsonObject(rejection + failureDetails)
                )
            )
            return
        }

        private suspend fun readSseResponse(
            response: io.ktor.client.statement.HttpResponse,
            responseObserver: ProviderResponseObserver,
            commandId: String?,
            reasoningControl: ReasoningControlReceipt
        ) {
            LocalServiceHealth.recordLocalHandshakeSuccess(effectiveConfig.apiUrl)
            effectiveConfig.freeDiagnostics?.stage = "generation"
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
                "Provider",
                "REQUEST_ACCEPTED · model=${request.model} · server=${response.headers["Server"].orEmpty().take(120)} · requestId=${providerRequestIdentity { response.headers[it] }} · requestedOutputCap=${preparedRequest.maxOutputTokens} · serverEffectiveSettings=unverified"
            )
            // Responses API requests need the same response-bound provenance as chat completions.
            emit(ResponseGatewayMetadataEvent(gatewayResponseMetadata { response.headers[it] } ?: GatewayResponseMetadata()))
            // Success - read SSE stream
            val channel = response.bodyAsChannel()
            val events = ProviderEventReader(channel)
            var observedResponseId: String? = null
            var responseIdentityConflict = false
            while (!channel.isClosedForRead) {
                val line = events.readLine() ?: break
                val data = SseUtils.extractSseData(line) ?: continue

                if (data == "[DONE]") {
                    receivedTerminal = true
                    break
                }

                val decoded = try {
                    NetworkClient.openAIJson.decodeFromString<ResponsesStreamEvent>(data)
                } catch (_: kotlinx.serialization.SerializationException) {
                    continue
                }
                val eventResponseId = when (decoded) {
                    is ResponseCreatedEvent -> decoded.response.id
                    is ResponseInProgressEvent -> decoded.response.id
                    is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseFailedEvent -> decoded.response.id
                    else -> null
                }
                if (eventResponseId != null) {
                    responseIdentityConflict = responseIdentityConflict || observedResponseId?.let { it != eventResponseId } == true
                    observedResponseId = eventResponseId
                }
                responseObserver.observeResponsesEvent(decoded)?.let { timing ->
                    emit(ResponseGatewayMetadataEvent(providerResponseTiming = timing))
                }
                val errorCode = when (decoded) {
                    is ResponseErrorEvent -> decoded.code
                    is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseFailedEvent -> decoded.response.error?.code
                    else -> null
                }
                val semanticFailure = when (decoded) {
                    is ResponseErrorEvent -> dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure.fromValues(response.status.value, decoded.code, decoded.message, metadata = dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetEvidence.metadata(data))
                    is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseFailedEvent -> decoded.response.error?.let {
                        dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure.fromValues(response.status.value, it.code, it.message, it.type, metadata = dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetEvidence.metadata(data))
                    }
                    else -> null
                }
                val reportedUsage = (decoded as? dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseFailedEvent)?.response?.usage
                val acceptedPayload = receivedResponsePayload || reportedUsage != null
                val streamFailureDetails = if (decoded is ResponseErrorEvent || decoded is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseFailedEvent) structuredResponsesFailure(data, response.status.value) else null
                val streamWaitRefusal = providerRateLimitWaitRefusal(effectiveConfig, commandId, dispatchRetryGuard.remoteOutcomeUnknown, false, response.headers["X-Gateway-Job-ID"], streamFailureDetails)
                val structuredFailure = streamFailureDetails
                    .let { details -> if (semanticFailure?.kind == dev.chungjungsoo.gptmobile.data.network.error.ProviderFailureKind.RATE_LIMIT) JsonObject(details.orEmpty() + providerWaitRefusalFields(streamWaitRefusal)) else details }
                val deferredRateLimit = if (semanticFailure?.kind == dev.chungjungsoo.gptmobile.data.network.error.ProviderFailureKind.RATE_LIMIT &&
                    dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.retainedProviderCode(errorCode) == null &&
                    dev.chungjungsoo.gptmobile.data.agent.ProfileFailureRecord.retainedProviderCode((structuredFailure?.get("code") as? JsonPrimitive)?.contentOrNull) == null &&
                    structuredFailure?.get("requires_reconciliation") != JsonPrimitive(true) &&
                    structuredFailure?.get("retryable") != JsonPrimitive(false) &&
                    ProviderCooldown.durableRateLimits() &&
                    streamWaitRefusal == null
                ) {
                    ProviderCooldown.rejected(
                        effectiveConfig,
                        429,
                        response.headers[HttpHeaders.RetryAfter],
                        knownNotAccepted = !acceptedPayload,
                        rateReset = response.headers["X-RateLimit-Reset"],
                        errorOrigin = response.headers["X-OpenRouter-Error-Origin"],
                        errorType = semanticFailure.code ?: errorCode,
                        checkpointContinuationAllowed = true,
                        observedHttpStatus = response.status.value,
                        serverRequestId = responseObserver.snapshot().serverRequestId
                    )
                } else {
                    null
                }
                val classifiedEvent = when (decoded) {
                    is ResponseCompletedEvent -> if (responseIdentityConflict) {
                        decoded
                    } else {
                        decoded.copy(
                            response = bindReasoningResponse(decoded.response, observedResponseId, reasoningControl, responseObserver.snapshot())
                        )
                    }
                    is ResponseIncompleteEvent -> if (responseIdentityConflict) {
                        decoded
                    } else {
                        decoded.copy(
                            response = bindReasoningResponse(decoded.response, observedResponseId, reasoningControl, responseObserver.snapshot())
                        )
                    }
                    is ResponseErrorEvent -> {
                        val reportedMessage = effectiveConfig.readableProviderError(providerErrorDetails(data, decoded.message, effectiveConfig.token), decoded.code)
                        val classified = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(
                            decoded.code,
                            reportedMessage,
                            details = structuredFailure,
                            httpStatus = response.status.value,
                            serverRequestId = responseObserver.snapshot().serverRequestId,
                            responsePayloadObserved = acceptedPayload,
                            streamEventType = "error",
                            providerResponseId = observedResponseId,
                            metadata = dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetEvidence.metadata(data)
                        )
                        if (dispatchRetryGuard.remoteOutcomeUnknown) {
                            classified.copy(message = uncertainGatewayFailureMessage(classified.message), code = "GATEWAY_OUTCOME_UNKNOWN", failureDetails = uncertainGatewayFailureDetails(classified.failureDetails, responseObserver.snapshot(), decoded.code))
                        } else {
                            classified
                        }
                    }
                    is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseFailedEvent -> {
                        val reported = decoded.response.error
                        val classified = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(
                            reported?.code,
                            effectiveConfig.readableProviderError(providerErrorDetails(data, reported?.message ?: "Response failed", effectiveConfig.token), reported?.code),
                            reported?.type,
                            details = structuredFailure,
                            httpStatus = response.status.value,
                            serverRequestId = responseObserver.snapshot().serverRequestId,
                            responsePayloadObserved = acceptedPayload,
                            streamEventType = "response.failed",
                            providerResponseId = decoded.response.id,
                            metadata = dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetEvidence.metadata(data)
                        ).copy(providerUsage = decoded.response.usage)
                        if (dispatchRetryGuard.remoteOutcomeUnknown) {
                            classified.copy(
                                message = uncertainGatewayFailureMessage(classified.message),
                                code = "GATEWAY_OUTCOME_UNKNOWN",
                                failureDetails = uncertainGatewayFailureDetails(classified.failureDetails, responseObserver.snapshot(), reported?.code)
                            )
                        } else {
                            classified
                        }
                    }
                    else -> decoded
                }
                val streamEvent = if (deferredRateLimit != null && classifiedEvent is ResponseErrorEvent) {
                    classifiedEvent.copy(
                        failureDetails = streamRateLimitFailureDetails(deferredRateLimit, classifiedEvent.failureDetails, responseObserver.snapshot(), acceptedPayload, receivedVisibleText),
                        providerLimit = providerLimitDecision(effectiveConfig, request.model, acceptedPayload, deferredRateLimit)
                    )
                } else {
                    classifiedEvent
                }
                receivedTerminal = receivedTerminal ||
                    streamEvent is ResponseCompletedEvent ||
                    streamEvent is dev.chungjungsoo.gptmobile.data.dto.openai.response.ResponseFailedEvent ||
                    streamEvent is ResponseIncompleteEvent ||
                    streamEvent is ResponseErrorEvent
                receivedResponsePayload = receivedResponsePayload || streamEvent.hasResponseStreamPayload()
                receivedVisibleText = receivedVisibleText || streamEvent is dev.chungjungsoo.gptmobile.data.dto.openai.response.OutputTextDeltaEvent && streamEvent.delta.isNotBlank()
                if (streamEvent is ResponseCompletedEvent) {
                    ProviderCooldown.accepted(effectiveConfig)
                }
                emit(streamEvent)
                // A normalized failure is terminal even when the peer keeps SSE open.
                // Reading again can delay handoff or replace the saved failure with a socket error.
                if (streamEvent is ResponseErrorEvent) break
            }
            if (!receivedTerminal) throw java.io.EOFException("STREAM_INTERRUPTED: provider closed SSE before response.completed")
        }
    }
}

// A requested alias is not a model observed in the response. Only the body can attest it.
internal fun openRouterHeaderChunk(generationId: String?, cacheStatus: String?): ChatCompletionChunk = ChatCompletionChunk(
    id = generationId,
    cacheStatus = cacheStatus
)

/** Join a terminal response to the exact request without inferring provider compliance from usage. */
private fun bindReasoningResponse(
    response: ResponseObject,
    observedResponseId: String?,
    control: ReasoningControlReceipt,
    timing: ProviderResponseTiming
): ResponseObject {
    val responseId = safeProviderRequestIdentity(response.id) ?: return response
    if (observedResponseId != null && responseId != observedResponseId) return response
    val reportedEffort = ((response.reasoning as? JsonObject)?.get("effort") as? JsonPrimitive)
        ?.takeIf { it.isString && it.content in REASONING_WIRE_EFFORTS }
        ?.content
    return response.copy(
        providerResponseTiming = timing.copy(generationId = timing.generationId ?: responseId),
        reasoningControlReceipt = control.copy(acknowledgedEffort = reportedEffort)
    )
}

/** A refused HTTP wait must retain the body evidence that made replay unsafe. */
private fun providerHttpRateLimitRefusal(status: Int, details: JsonObject, reason: dev.chungjungsoo.gptmobile.data.agent.ProviderWaitSchedulingResult.NoWaitReason?, timing: ProviderResponseTiming, receivedPayload: Boolean, remoteOutcomeUnknown: Boolean): ResponseErrorEvent? {
    if (status != 429 || reason == null) return null
    val failure = dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(
        "429",
        "The provider rate-limited the request. Review the saved work before continuing.",
        details = JsonObject(details + providerWaitRefusalFields(reason)),
        httpStatus = status,
        serverRequestId = timing.serverRequestId,
        responsePayloadObserved = receivedPayload
    )
    return if (remoteOutcomeUnknown) {
        failure.copy(
            message = uncertainGatewayFailureMessage(failure.message),
            code = "GATEWAY_OUTCOME_UNKNOWN",
            failureDetails = uncertainGatewayFailureDetails(failure.failureDetails, timing, failure.code)
        )
    } else {
        failure
    }
}

/** Keep a failed frame's output, usage and identity on the same typed handoff instead of throwing them away. */
private fun streamRateLimitFailureDetails(rejection: ProviderHttpFailure, details: JsonObject?, timing: ProviderResponseTiming, receivedPayload: Boolean, receivedVisibleText: Boolean): JsonObject =
    providerTransportFailureDetails(
        details = JsonObject(details.orEmpty() + providerExceptionDetails(rejection, receivedPayload)?.failureDetails.orEmpty()),
        error = rejection,
        timing = timing,
        dispatched = true,
        receivedPayload = receivedPayload,
        receivedVisibleText = receivedVisibleText,
        generationCompleted = false,
        replayAllowed = false,
        requiresReconciliation = false
    )

/** Successful HTTP chat payloads share the same semantic boundary as Responses events. */
private fun providerPayloadSemanticFailure(error: ErrorDetail, status: Int, details: JsonObject?, serverRequestId: String?, receivedPayload: Boolean, responseId: String?, metadata: JsonObject? = null): ResponseErrorEvent? {
    val failure = dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure.fromValues(status, error.code, error.message, error.type, metadata = metadata)
    if (failure.kind == dev.chungjungsoo.gptmobile.data.network.error.ProviderFailureKind.UNKNOWN) return null
    val restrictions = if (error.retryable == false) JsonObject(details.orEmpty() + ("retryable" to JsonPrimitive(false))) else details
    return dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(
        error.code,
        error.message,
        error.type,
        details = restrictions,
        httpStatus = status,
        serverRequestId = serverRequestId,
        responsePayloadObserved = receivedPayload,
        providerResponseId = responseId,
        metadata = metadata
    )
}

/** An explicit account allowance denial cannot become a timed HTTP 429 retry. */
private fun providerBudgetFailure(body: String, status: Int, details: JsonObject?, serverRequestId: String?, receivedPayload: Boolean, retryAfter: String?, knownNotAccepted: Boolean): ResponseErrorEvent? {
    val failure = dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure.parse(status, body)
    if (failure.kind != dev.chungjungsoo.gptmobile.data.network.error.ProviderFailureKind.BUDGET) return null
    val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val error = root?.get("error") as? JsonObject ?: root
    return dev.chungjungsoo.gptmobile.data.network.error.ProviderStreamFailure.event(
        ((error?.get("code") ?: root?.get("code") ?: root?.get("rc")) as? JsonPrimitive)?.contentOrNull,
        (error?.get("message") as? JsonPrimitive)?.contentOrNull ?: failure.message(),
        (error?.get("type") as? JsonPrimitive)?.contentOrNull,
        details = details,
        httpStatus = status,
        serverRequestId = serverRequestId,
        responsePayloadObserved = receivedPayload,
        metadata = error?.get("metadata") as? JsonObject,
        retryAfterMillis = retryAfter?.let { ProviderRetryPolicy.retryAfterMillis(it, System.currentTimeMillis()) },
        knownNotAccepted = knownNotAccepted
    )
}

private fun rateLimitErrorType(body: String): String? = runCatching {
    val root = NetworkClient.openAIJson.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
    val error = root?.get("error") as? kotlinx.serialization.json.JsonObject
    val metadata = error?.get("metadata") as? kotlinx.serialization.json.JsonObject
    (metadata?.get("error_type") as? JsonPrimitive)?.content
}.getOrNull()

/** A server error is retained as a server report, not fabricated as a local socket exception. */
private fun uncertainGatewayFailureMessage(reportedMessage: String): String =
    "GATEWAY_OUTCOME_UNKNOWN: The accepted request may have performed server tool work. Check the saved gateway job before continuing; no request or tool action was replayed. Provider reported: $reportedMessage"

private fun uncertainGatewayFailureDetails(details: kotlinx.serialization.json.JsonObject?, timing: ProviderResponseTiming, reportedCode: String?): kotlinx.serialization.json.JsonObject =
    kotlinx.serialization.json.JsonObject(
        details.orEmpty() + kotlinx.serialization.json.buildJsonObject {
            put("code", JsonPrimitive("GATEWAY_OUTCOME_UNKNOWN"))
            put("failed_stage", JsonPrimitive("gateway_dispatch"))
            put("dispatched", JsonPrimitive(true))
            timing.httpStatus?.let { put("http_status", JsonPrimitive(it)) }
            put("remote_acceptance", JsonPrimitive(if (timing.httpStatus in 200..299) "YES" else "UNKNOWN"))
            put("generation_completed", JsonPrimitive(false))
            put("requires_reconciliation", JsonPrimitive(true))
            put("request_replay_allowed", JsonPrimitive(false))
            put("logical_continuation_allowed", JsonPrimitive(false))
            timing.serverRequestId?.let { put("server_request_id", JsonPrimitive(it)) }
            timing.generationId?.let { put("generation_id", JsonPrimitive(it)) }
            (reportedCode ?: (details?.get("code") as? JsonPrimitive)?.content)?.takeIf { it.matches(Regex("[A-Za-z0-9_.:-]{1,80}")) }?.let { put("upstream_error_code", JsonPrimitive(it)) }
            (details?.get("failed_stage") as? JsonPrimitive)?.content?.takeIf { it.matches(Regex("[A-Za-z0-9_.:-]{1,80}")) }?.let { put("upstream_failed_stage", JsonPrimitive(it)) }
            (details?.get("dispatched") as? JsonPrimitive)?.booleanOrNull?.let { put("upstream_dispatched", JsonPrimitive(it)) }
        }
    )

private fun structuredResponsesFailure(data: String, status: Int): kotlinx.serialization.json.JsonObject? {
    val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(data) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
    val error = ((root["response"] as? kotlinx.serialization.json.JsonObject)?.get("error") as? kotlinx.serialization.json.JsonObject) ?: root
    return structuredProviderFailure(kotlinx.serialization.json.JsonObject(mapOf("error" to error)).toString(), status)
}

private fun ChatCompletionChunk.hasAssistantGeneratedOutput(): Boolean =
    choices.orEmpty().any { choice ->
        val delta = choice.effectiveDelta
        !delta.content.isNullOrEmpty() || !delta.effectiveReasoning.isNullOrEmpty() || !delta.toolCalls.isNullOrEmpty()
    }

private fun ChatCompletionChunk.hasAssistantStreamPayload(): Boolean =
    choices.orEmpty().any { choice ->
        val delta = choice.effectiveDelta
        !delta.content.isNullOrEmpty() ||
            !delta.effectiveReasoning.isNullOrEmpty() ||
            !delta.toolCalls.isNullOrEmpty() ||
            choice.finishReason != null
    }

private fun ResponsesStreamEvent.hasResponseStreamPayload(): Boolean = when (this) {
    is ResponseCreatedEvent,
    is ResponseInProgressEvent,
    is ResponseGatewayMetadataEvent,
    UnknownEvent -> false

    else -> true
}

@Serializable
private data class OpenAIErrorResponse(
    val error: OpenAIError
)

@Serializable
private data class OpenAIError(
    val message: String,
    val type: String? = null,
    val param: String? = null,
    val code: String? = null
)

@Serializable
private data class OpenAIFileResponse(
    val id: String,
    val filename: String? = null,
    @kotlinx.serialization.SerialName("mime_type")
    val mimeType: String? = null
)

internal fun noVisibleAnswerCategory(hasReasoning: Boolean, limited: Boolean): FreeFailureCategory =
    if (hasReasoning && limited) FreeFailureCategory.REASONING_BUDGET_EXHAUSTED else FreeFailureCategory.NO_VISIBLE_ANSWER

internal fun freeResponseOutcome(provider: FreeAiProvider, hasAnswer: Boolean, hasTools: Boolean, hasError: Boolean, limited: Boolean, hasReasoning: Boolean = false, failureCategory: FreeFailureCategory? = null): ChatCompletionChunk? = when {
    hasError || hasTools -> null
    !hasAnswer -> {
        val category = failureCategory ?: noVisibleAnswerCategory(hasReasoning, limited)
        val retry = dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.status.value[provider]?.retryAt?.takeIf { it > System.currentTimeMillis() }?.let { " Next eligible retry: ${java.time.Instant.ofEpochMilli(it)}." }.orEmpty()
        ChatCompletionChunk(error = ErrorDetail(message = "${category.name}: ${provider.displayName} returned ${if (hasReasoning) "reasoning without a visible answer" else "no visible answer"}. ${category.action}.$retry", type = category.name.lowercase()))
    }
    limited -> ChatCompletionChunk(model = provider.model, applicationNotice = "This model reached its response limit. Would you like me to continue?", choices = listOf(Choice(delta = Delta(content = null), finishReason = "length")))
    else -> null
}

private fun dev.chungjungsoo.gptmobile.data.dto.openai.response.GatewayGenerationTiming.record(requestId: String) {
    val observed = observedFields()
    if (observed.isEmpty()) return
    dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
        "Provider",
        "GATEWAY_BACKEND_TIMINGS · requestId=$requestId · source=physical_backend_request · " +
            observed.entries.joinToString(" · ") { "${it.key}=${it.value}" } + " · first_user_visible_text_ms=Not measured at transport"
    )
}

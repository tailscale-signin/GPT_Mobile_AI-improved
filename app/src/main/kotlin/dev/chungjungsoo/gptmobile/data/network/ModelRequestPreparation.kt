package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.CapacityProvenance
import dev.chungjungsoo.gptmobile.data.context.CapacitySnapshot
import dev.chungjungsoo.gptmobile.data.context.LlamaCapacityRepository
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy
import dev.chungjungsoo.gptmobile.data.context.RequestAdmission
import dev.chungjungsoo.gptmobile.data.context.RuntimeFingerprint
import dev.chungjungsoo.gptmobile.data.context.SelectedModelUnavailableException
import dev.chungjungsoo.gptmobile.data.openrouter.OpenRouterCatalogLimits
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Called inside the retry closure immediately before physical HTTP dispatch, after provider transforms. */
internal class ModelRequestPreparation(client: NetworkClient) {
    private val llama = LlamaCapacityRepository(client)
    private val llamaHealth = dev.chungjungsoo.gptmobile.data.llama.LlamaHealthDiagnostics(client)

    suspend fun prepareQueued(payload: String, config: ProviderRequestConfig, model: String, outputTokens: Int?): String {
        config.requireSelectedRoute(model)
        val context = kotlinx.coroutines.currentCoroutineContext()
        context[WorkerRequestBudget]?.preflight()
        context[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.validate?.invoke()
        val revision = context[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.revision ?: config.permissionRevision
        dev.chungjungsoo.gptmobile.data.research.feature.ExaminationOutputBudget.requireCapacity(config.requestRole, outputTokens?.toLong() ?: 0)
        val runtime = RuntimeFingerprint(config.profileUid ?: "unbound", "sha256:${researchHash(config.apiUrl)}", "anonymous", model, model, "unverified", "queued-native-v1", "unverified")
        val queuedCapacity = CapacitySnapshot(runtime, config.contextCeiling?.takeIf { it > 0 && it < Int.MAX_VALUE }?.toLong(), provenance = CapacityProvenance.UNKNOWN)
        val capacity = RequestAdmission.auxiliaryCapacity(config.requestRole, config.plannedContextCapacity?.retainProvenance(queuedCapacity, config.contextCeiling) ?: queuedCapacity)
        val measurement = RequestAdmission.estimate(payload)
        val preparedPlan = context[dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope]?.forRequest(config.requestRole)
        val resultReserve = modelToolResultReserve(Json.parseToJsonElement(payload) as JsonObject, config.nextToolResultReserveTokens, config.allowToolRequests, config.requestRole, preparedPlan?.advertisedTools ?: 0, context[dev.chungjungsoo.gptmobile.data.agent.SavedPageDeliveryRound] != null)
        val budget = dev.chungjungsoo.gptmobile.data.context.PromptBudgets.capture(payload, measurement, outputTokens?.toLong(), capacity.contextTokens, runtime.templateRevision, toolResultReserveTokens = resultReserve)
        requireRequestByteBudget(budget, config, model)
        val prepared = RequestAdmission.prepare(payload, config.requestRole, capacity, measurement, outputTokens?.toLong(), revision, config.requireKnownCapacity, "queued-native-v1", promptBudget = budget, requestDeadline = context[WorkerRequestBudget]?.preflight(), preparedTurnPlan = preparedPlan)
        config.freeDiagnostics?.admission = prepared.receipt
        prepared.receipt.outputTokens?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()?.let { config.onSerializedOutputTokens?.invoke(it) }
        val wire = prepared.dispatchPayload(runtime, revision)
        val privacyReceipt = validatePrivateWire(wire, revision, context)
        val attempt = dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch(prepared.receipt)
        retainPrivateWireReceipt(privacyReceipt, attempt, context)
        context[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.serialized(wire, prepared.receipt.copy(physicalAttemptId = attempt), config, inspectGitHubSource = context.inspectGitHubSource())
        context[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.armHttp()
        return wire
    }

    suspend fun prepare(payload: String, config: ProviderRequestConfig, model: String, outputTokens: Int?): String {
        config.requireSelectedRoute(model)
        kotlinx.coroutines.currentCoroutineContext()[WorkerRequestBudget]?.preflight()
        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.validate?.invoke()
        dev.chungjungsoo.gptmobile.data.context.ProviderMessageValidator.validate(payload, config.intentionalAssistantPrefill, config.expectedUserImages)
        val discovered = if (config.providerType == "LLAMA") llama.discover(config, model) else llama.discoverGateway(config, model)
        val gatewayObservation = if (config.providerType == "LLAMA") llama.gatewayObservation(config, model) else null
        if (config.providerType == "LLAMA" && discovered == null) {
            val dispatch = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]
            val diagnosticFields = if (gatewayObservation != null) {
                // Exact-route metadata already explains this rejection. A second
                // readiness round trip cannot qualify the missing template proof.
                mapOf("phase" to "DEGRADED", "metadataSource" to "GATEWAY_CAPABILITIES", "skippedMetadataSurfaces" to listOf("health", "props", "models"), "inferenceTested" to false) + gatewayObservation.diagnosticFields()
            } else {
                llamaHealth.inspect(config, model).diagnosticFields()
            }
            dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent(
                "LocalConnection",
                "LLAMA_READINESS",
                diagnosticFields + mapOf("runId" to dispatch?.diagnosticRunId, "invocationId" to dispatch?.diagnosticInvocationId),
                "W"
            )
            gatewayObservation?.selectedModelBlocker()?.let { reason ->
                val serverOwnsPreparation = config.requireGatewayConversation &&
                    config.gatewayConversationSync &&
                    config.gatewayQueuedModelLifecycle &&
                    gatewayObservation?.modelAdvertised == true &&
                    reason in setOf(
                        dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.SELECTED_MODEL_LOADING,
                        dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.SELECTED_MODEL_NOT_LOADED
                    )
                if (!serverOwnsPreparation) {
                    dispatch?.rejectedBeforeInference(reason)
                    throw SelectedModelUnavailableException(reason, gatewayObservation)
                }
            }
        }
        val catalog = OpenRouterCatalogLimits.forRequest(config.providerType.orEmpty(), config.apiUrl, model)
        val freeModel = config.freeModelSnapshot?.takeIf { it.id == model }
            ?: config.freeProvider?.let { dev.chungjungsoo.gptmobile.data.free.FreeCatalogState.model(it, model) }
        val declared = config.contextCeiling?.takeIf { it > 0 && it < Int.MAX_VALUE }?.toLong()
        val context = listOfNotNull(catalog?.context?.toLong(), freeModel?.contextTokens?.toLong(), declared).minOrNull()
        val output = listOfNotNull(catalog?.output?.toLong(), freeModel?.outputTokens?.toLong(), config.freeProvider?.enforcedOutputCeiling?.toLong()).minOrNull()
        val currentCapacity = (
            discovered ?: CapacitySnapshot(
                RuntimeFingerprint(config.profileUid ?: "unbound", "sha256:${researchHash(config.apiUrl)}", researchHash(config.token.orEmpty()), model, model, "unverified", "unverified", "unverified"),
                context,
                provenance = if (context != null) CapacityProvenance.DECLARED else CapacityProvenance.UNKNOWN
            )
            ).withCeilings(context, output)
        val snapshot = RequestAdmission.auxiliaryCapacity(
            config.requestRole,
            config.plannedContextCapacity?.retainProvenance(currentCapacity, config.contextCeiling) ?: currentCapacity
        )
        // Capture the source ceilings before output-headroom admission can throw.
        val capacityObservation = dev.chungjungsoo.gptmobile.data.context.CapacityAdmissionObservation(
            snapshot,
            routeContextTokens = discovered?.contextTokens,
            configuredContextTokens = declared,
            catalogContextTokens = listOfNotNull(catalog?.context?.toLong(), freeModel?.contextTokens?.toLong()).minOrNull()
        )
        // Read the actual serialized value as the final authority, not a profile DTO's default.
        var original = Json.parseToJsonElement(payload) as JsonObject
        config.requireSelectedRoute((original["model"] as? JsonPrimitive)?.content ?: model)
        val generation = original["generationConfig"] as? JsonObject
        val transmitted = listOfNotNull(original["max_completion_tokens"], original["max_output_tokens"], original["max_tokens"], generation?.get("maxOutputTokens"))
            .mapNotNull { (it as? JsonPrimitive)?.longOrNull?.takeIf { count -> count > 0 } }.minOrNull() ?: outputTokens?.takeIf { it > 0 }?.toLong()
        val requestContext = kotlinx.coroutines.currentCoroutineContext()
        val preparedPlan = requestContext[dev.chungjungsoo.gptmobile.data.context.PreparedTurnScope]?.forRequest(config.requestRole)
        // Prompt-tool contracts share the same live eligibility as the next-result
        // reserve; closed, advisory and private reading rounds cannot inherit it.
        val hasTools = modelToolResultReserve(original, config.nextToolResultReserveTokens, config.allowToolRequests, config.requestRole, preparedPlan?.advertisedTools ?: 0, requestContext[dev.chungjungsoo.gptmobile.data.agent.SavedPageDeliveryRound] != null) > 0
        val boundedTaskReasoning = dev.chungjungsoo.gptmobile.data.context.UsefulOutputBudget.preferBoundedReasoning(
            config.requestRole,
            hasTools,
            snapshot.contextTokens,
            transmitted,
            config.reasoningMode,
            config.allowReasoning,
            config.maximizeReasoning
        )
        val review = config.requestRole.startsWith("github-review") && !config.requestRole.endsWith("repair")
        val briefHelper = config.requestRole.startsWith("github-review") || config.requestRole in setOf("github-claim-extraction", "github-progress-summary", "github-read-replan", "answer_contract_rewrite", "synthesis", "intelligence-plan", "intelligence-review", "intelligence-repair")
        val gatewayInstantProvider = config.providerType == "LLAMA"
        val gatewayInstantEffort = config.requestedIntelligenceEffort == IntelligenceEffort.INSTANT
        val gatewayInstantReasoning = config.allowReasoning && config.reasoningMode != ReasoningMode.OFF
        val gatewayInstantObservation =
            discovered != null && gatewayObservation?.capacity?.fingerprint == discovered.fingerprint
        val gatewayInstant =
            gatewayInstantProvider && gatewayInstantEffort && gatewayInstantReasoning && gatewayInstantObservation
        var optionalInstantApplied = false
        val reasoning = if (gatewayInstant) {
            // Reuse the selected model's Gateway observation without waiting for another probe.
            ReasoningPolicy.boundedHelper(gatewayObservation?.reasoningControl).copy(requested = config.reasoningMode)
        } else if (config.providerType == "LLAMA") {
            val needsControl = briefHelper || boundedTaskReasoning || config.maximizeReasoning || !config.allowReasoning || config.reasoningMode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO
            val instantEligible = !needsControl &&
                config.preferCachedInstantReasoning &&
                config.requestedIntelligenceEffort == dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.INSTANT &&
                config.requestRole == "primary" &&
                !hasTools &&
                !config.queuePersistent &&
                !config.requireGatewayConversation &&
                original["tools"] == null &&
                original["response_format"] == null &&
                (original["messages"] as? kotlinx.serialization.json.JsonArray)?.all { message ->
                    val item = message as? JsonObject
                    item != null &&
                        (item["role"] as? JsonPrimitive)?.content != "tool" &&
                        item["tool_calls"] == null &&
                        item["tool_call_id"] == null
                } == true
            val cachedInstantControl = if (instantEligible && discovered != null) {
                if (discovered.fingerprint.templateRevision.startsWith("gateway:")) {
                    gatewayObservation?.takeIf { it.capacity?.fingerprint == discovered.fingerprint }?.reasoningControl
                } else {
                    llama.cachedReasoningControl(config, model, discovered)
                }
            } else {
                null
            }
            val control = if (needsControl && discovered != null) llama.reasoningControl(config, model, discovered) else cachedInstantControl
            val strict = !config.allowReasoning || config.reasoningMode != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.AUTO
            val gatewayControlUnverified = discovered?.fingerprint?.templateRevision?.startsWith("gateway:") == true &&
                gatewayObservation?.reasoningControlState != "UNSUPPORTED"
            if (strict && control == null && (discovered == null || gatewayControlUnverified)) {
                val reason = when {
                    gatewayObservation?.failureCode == "GATEWAY_CAPABILITY_TIMEOUT" || gatewayObservation?.failureCategory in setOf("connect_timeout", "read_timeout", "deadline", "CONNECT_TIMEOUT", "REQUEST_TIMEOUT", "STREAM_IDLE_TIMEOUT") -> dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.REASONING_CAPABILITY_TIMEOUT
                    gatewayObservation?.failureCode != null -> dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.REASONING_CAPABILITY_UNAVAILABLE
                    else -> dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.REASONING_CAPABILITY_UNVERIFIED
                }
                kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.rejectedBeforeInference(reason)
                val requested = if (config.allowReasoning) config.reasoningMode else dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF
                throw dev.chungjungsoo.gptmobile.data.context.ReasoningCapabilityUnavailableException(reason.name, gatewayObservation, requested)
            }
            try {
                optionalInstantApplied = cachedInstantControl != null
                dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy.forRequest(
                    config.reasoningMode,
                    config.allowReasoning,
                    config.maximizeReasoning,
                    briefHelper || boundedTaskReasoning || optionalInstantApplied,
                    control
                )
            } catch (rejected: dev.chungjungsoo.gptmobile.data.context.ReasoningAdmissionException) {
                rejected.gatewayObservation = gatewayObservation
                rejected.templateRevision = discovered?.fingerprint?.templateRevision
                rejected.gatewayRoute = discovered?.fingerprint?.templateRevision?.startsWith("gateway:")
                // This precedes both the optional schema inference probe and physical request
                // admission. Metadata/template HTTP exchanges are not inference dispatches.
                val reason = when (rejected.requested) {
                    dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF -> dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.REASONING_OFF_UNSUPPORTED
                    else -> dev.chungjungsoo.gptmobile.data.context.InferencePreflightReason.REASONING_ON_UNSUPPORTED
                }
                kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.rejectedBeforeInference(reason)
                throw rejected
            }
        } else {
            null
        }
        // Qualify strict controls before an optional schema probe can execute inference.
        if (review && config.providerType == "LLAMA" && llama.supportsReviewSchema(config, model, discovered)) {
            original = JsonObject(original + ("response_format" to dev.chungjungsoo.gptmobile.data.github.GitHubReviewSchema.format))
        }
        val root = if (reasoning != null) {
            val toggled = dev.chungjungsoo.gptmobile.data.context.ReasoningPolicy.apply(original, reasoning)
            val caps = discovered?.llamaReasoningCapabilities
            val controls = config.llamaReasoningOptions?.takeUnless { gatewayInstant }?.resolve(
                reasoning.effective,
                config.requestedIntelligenceEffort,
                caps?.levels.orEmpty(),
                caps?.rejected.orEmpty(),
                caps?.supportsPreserve
            )
            val configured = if (gatewayInstant) {
                val fields = toggled.toMutableMap()
                fields.keys.removeAll(setOf("reasoning_budget_tokens", "thinking_budget_tokens", "reasoning_budget_message"))
                val kwargs = (fields["chat_template_kwargs"] as? JsonObject).orEmpty() - "preserve_reasoning"
                if (kwargs.isEmpty()) fields.remove("chat_template_kwargs") else fields["chat_template_kwargs"] = JsonObject(kwargs)
                JsonObject(fields)
            } else {
                controls?.applyTo(toggled) ?: toggled
            }
            if (controls?.preserve == true &&
                caps?.supportsPreserve == true &&
                requestContext[dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext] == null &&
                requestContext[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn.Key] == null &&
                !dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.active()
            ) {
                config.llamaReasoningHistory?.applyTo(configured) ?: configured
            } else {
                configured
            }
        } else {
            original
        }
        val resultReserve = modelToolResultReserve(root, config.nextToolResultReserveTokens, config.allowToolRequests, config.requestRole, preparedPlan?.advertisedTools ?: 0, requestContext[dev.chungjungsoo.gptmobile.data.agent.SavedPageDeliveryRound] != null)
        val permissionRevision = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.revision ?: config.permissionRevision
        val minimumOutput = dev.chungjungsoo.gptmobile.data.context.UsefulOutputBudget.minimum(
            config.requestRole,
            transmitted,
            snapshot.outputTokens,
            hasTools,
            config.allowReasoning && (optionalInstantApplied || (reasoning?.effective ?: config.reasoningMode) != dev.chungjungsoo.gptmobile.data.context.ReasoningMode.OFF)
        )
        val serializerRevision = if (config.freeProvider == dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.POLLINATIONS) PollinationsClassic.SERIALIZER_REVISION else "provider-json-v1"
        val estimator = dev.chungjungsoo.gptmobile.data.context.ProviderTokenCalibration.shared.estimator(
            snapshot.fingerprint,
            serializerRevision,
            allowReductions = !config.profileUid.isNullOrBlank() && snapshot.contextTokens != null && !config.requireKnownCapacity
        )
        val (outputPreparation, servingTokens) = prepareMeasuredModelOutput(
            root,
            config.providerType,
            transmitted,
            snapshot,
            capacityObservation,
            minimumOutput,
            estimator::estimate,
            toolResultReserveTokens = resultReserve,
            geminiAdaptiveBudget = config.geminiAdaptiveBudget,
            openRouterReasoningBudget = OpenRouterReasoningBudget.forRequest(root, config)
        ) { candidate ->
            llama.measureRequest(candidate, config, model, discovered) {
                val context = kotlinx.coroutines.currentCoroutineContext()
                context[WorkerRequestBudget]?.preflight()
                context[dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard]?.validate?.invoke()
                validatePrivateWire(candidate, permissionRevision, context)
            }
        }
        val bounded = outputPreparation.root
        requireExplicitGeminiThinkingBudget(bounded, config.providerType, config.reasoningMode, config.geminiAdaptiveBudget, minimumOutput)
        val finalAllowance = outputPreparation.allowance
        requestContext[dev.chungjungsoo.gptmobile.data.research.ResearchOpenRouterLimit]?.requireWire(config.profileUid, bounded)
        val finalPayload = bounded.toString()
        if (config.freeProvider == dev.chungjungsoo.gptmobile.data.model.FreeAiProvider.POLLINATIONS) PollinationsClassic.requireOutputAllowance(finalAllowance.tokens)
        dev.chungjungsoo.gptmobile.data.research.feature.ExaminationOutputBudget.requireCapacity(config.requestRole, finalAllowance.tokens)
        dev.chungjungsoo.gptmobile.data.context.ProviderMessageValidator.validate(finalPayload, config.intentionalAssistantPrefill, config.expectedUserImages)
        val measured = servingTokens?.forRequest(finalPayload, snapshot.fingerprint) ?: estimator.estimate(finalPayload)
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "Admission",
            "OUTPUT_ALLOWANCE · role=${config.requestRole} · tokens=${finalAllowance.tokens} · minimumUsefulTokens=$minimumOutput · source=${finalAllowance.source} · schemaDocumentationCompacted=${outputPreparation.schemaDocumentationCompacted} · providerCeiling=${discovered?.outputTokens ?: "unknown"} · effectiveCeiling=${snapshot.outputTokens ?: "unknown"} · providerConfirmed=${discovered?.provenance == CapacityProvenance.VERIFIED_ROUTE && discovered?.outputTokens != null}"
        )
        val toolSchema = bounded["tools"]?.toString().orEmpty()
        val toolNames = wireToolNames(bounded)
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "ToolCatalog",
            "WIRE_SCHEMA · role=${config.requestRole} · serializedTools=${toolNames.size} · names=${toolNames.joinToString()} · serializedBytes=${toolSchema.toByteArray(Charsets.UTF_8).size} · schemaTokens=${if (toolSchema.isEmpty()) 0 else RequestAdmission.estimate(toolSchema).promptTokens} · measurement=UTF8_ESTIMATE"
        )
        val budget = dev.chungjungsoo.gptmobile.data.context.PromptBudgets.capture(
            finalPayload,
            measured,
            finalAllowance.tokens,
            snapshot.contextTokens,
            snapshot.fingerprint.templateRevision,
            toolResultReserveTokens = outputPreparation.toolResultReserveTokens,
            deliberateCompactions = if (outputPreparation.schemaDocumentationCompacted) listOf("tool_schema_annotations_v1") else emptyList()
        ).let { if (servingTokens == null) it else it.copy(tokenizerIdentity = servingTokens.tokenizerIdentity) }
        requireRequestByteBudget(budget, config, model)
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.recordEvent(
            "Admission",
            "RUNTIME_IDENTITY",
            mapOf(
                "connectionId" to snapshot.fingerprint.connectionId,
                "route" to snapshot.fingerprint.route,
                "credentialRevision" to snapshot.fingerprint.credentialRevision,
                "requestedModel" to snapshot.fingerprint.requestedModel,
                "resolvedModel" to snapshot.fingerprint.resolvedModel,
                "runtimeRevision" to snapshot.fingerprint.runtimeRevision,
                "templateRevision" to snapshot.fingerprint.templateRevision,
                "allocationRevision" to snapshot.fingerprint.allocationRevision,
                "routeContextTokens" to discovered?.contextTokens,
                "catalogContextTokens" to catalog?.context,
                "configuredContextCeiling" to declared,
                "effectiveContextTokens" to snapshot.contextTokens,
                "capacityProvenance" to snapshot.provenance.name,
                "reasoningAllowed" to config.allowReasoning,
                "reasoningRequestedMode" to config.reasoningMode.name,
                "reasoningControlMode" to reasoning?.effective?.name,
                "reasoningControl" to reasoning?.transmittedControl,
                "reasoningTemplateProbeVerified" to reasoning?.templateProbeVerified,
                "reasoningObserved" to reasoning?.observedComputationEnabled,
                "toolReserveState" to if (resultReserve > 0) "NEXT_BOUNDED_RESULT_RESERVED" else "NO_FUTURE_TOOL_REQUEST",
                "nextToolResultReserveTokens" to resultReserve,
                "serializedReplayIncludedInPrompt" to true,
                "usageMeasured" to false
            )
        )
        val prepared = RequestAdmission.prepare(finalPayload, config.requestRole, snapshot, measured, finalAllowance.tokens, permissionRevision, requireKnownCapacity = config.requireKnownCapacity, serializerRevision = serializerRevision, reasoning = reasoning, messageValidatorRevision = dev.chungjungsoo.gptmobile.data.context.ProviderMessageValidator.VERSION, promptBudget = budget, requestDeadline = kotlinx.coroutines.currentCoroutineContext()[WorkerRequestBudget]?.preflight(), capacityObservation = capacityObservation, preparedTurnPlan = preparedPlan, servingTokenMeasurement = servingTokens)
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record(
            "Admission",
            "FINAL_REQUEST · role=${config.requestRole} · promptTokens=${prepared.receipt.promptTokens} · outputTokens=${prepared.receipt.outputTokens ?: "unknown"} · safety=${prepared.receipt.safetyTokens} · admittedContextTokens=${prepared.receipt.contextTokens ?: "unknown"} · routeContextTokens=${discovered?.contextTokens ?: "unknown"} · configuredContextCeiling=${declared ?: "unset"} · measurement=${prepared.receipt.measurement} · capacity=${prepared.receipt.capacityProvenance} · checked=${prepared.receipt.capacityChecked} · reasoningRequested=${reasoning?.requested} · reasoningControlMode=${reasoning?.effective} · reasoningControl=${reasoning?.transmittedControl} · reasoningObserved=unknown"
        )
        config.freeDiagnostics?.admission = prepared.receipt
        prepared.receipt.outputTokens?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()?.let { config.onSerializedOutputTokens?.invoke(it) }
        val wire = prepared.dispatchPayload(snapshot.fingerprint, permissionRevision)
        val wireContext = kotlinx.coroutines.currentCoroutineContext()
        val privacyReceipt = validatePrivateWire(wire, permissionRevision, wireContext)
        val attemptId = dev.chungjungsoo.gptmobile.data.context.PhysicalAttemptBoundary.dispatch(prepared.receipt)
        retainPrivateWireReceipt(privacyReceipt, attemptId, wireContext)
        wireContext[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.serialized(wire, prepared.receipt.copy(physicalAttemptId = attemptId), config, inspectGitHubSource = wireContext.inspectGitHubSource())
        kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.armHttp()
        return wire
    }
}

/** Do not silently downgrade a positive native explicit-On admission to zero after fitting the final wire. */
internal fun requireExplicitGeminiThinkingBudget(
    root: JsonObject,
    provider: String?,
    mode: ReasoningMode,
    target: Int?,
    minimumVisibleTokens: Long = 1
) {
    if (provider != "GOOGLE" || mode != ReasoningMode.ON || target == null) return
    val generation = root["generationConfig"] as? JsonObject
    val thinking = generation?.get("thinkingConfig") as? JsonObject
    val cap = (generation?.get("maxOutputTokens") as? JsonPrimitive)
        ?.takeUnless { it.isString }
        ?.longOrNull
    val budget = (thinking?.get("thinkingBudget") as? JsonPrimitive)
        ?.takeUnless { it.isString }
        ?.longOrNull
    val maximumBudget = if (cap != null && cap > 0 && minimumVisibleTokens >= 0) {
        val reserve = maxOf(1024L, minimumVisibleTokens).coerceAtMost(cap)
        minOf(target.toLong(), cap / 2, cap - reserve)
    } else {
        0L
    }
    require(
        thinking != null &&
            thinking["includeThoughts"] == JsonPrimitive(true) &&
            !thinking.containsKey("thinkingLevel") &&
            budget != null &&
            budget in 512L..maximumBudget
    ) {
        "GEMINI_EXPLICIT_ON_RESERVE_UNAVAILABLE: no inference was sent."
    }
}

private fun kotlin.coroutines.CoroutineContext.inspectGitHubSource(): Boolean =
    this[dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext] == null && this[dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn.Key] == null

/** Validate after every provider transform, but before the physical attempt consumes any authority. */
private fun validatePrivateWire(payload: String, revision: String, context: kotlin.coroutines.CoroutineContext): JsonObject? {
    val proof = context[dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext] ?: return null
    return try {
        proof.validate(payload, revision)
    } catch (rejected: dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchRejected) {
        context[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.privacyValidated(rejected.receipt, proof)
        throw rejected
    }
}

private fun retainPrivateWireReceipt(receipt: JsonObject?, attemptId: String, context: kotlin.coroutines.CoroutineContext) {
    val proof = context[dev.chungjungsoo.gptmobile.data.privacy.PrivateDispatchContext] ?: return
    receipt ?: return
    context[dev.chungjungsoo.gptmobile.data.context.RequestDispatchContext]?.privacyValidated(
        JsonObject(receipt + ("physical_attempt_id" to JsonPrimitive(attemptId))),
        proof
    )
}

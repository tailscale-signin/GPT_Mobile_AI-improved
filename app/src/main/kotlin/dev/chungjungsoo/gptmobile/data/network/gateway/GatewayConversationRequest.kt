package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.privacy.MaskedProviderCall
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProfileEligibility
import dev.chungjungsoo.gptmobile.data.research.researchHash
import dev.chungjungsoo.gptmobile.util.GatewayPhotoBudget
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Only application-owned messages cross the provider boundary. */
internal class GatewayTurnRejected(val reason: Reason, cause: Throwable? = null) : IllegalStateException(reason.guidance, cause) {
    enum class Reason(val code: String, val guidance: String) {
        PRIVACY("PRIVACY_SERVICE_UNVERIFIED", "Privacy Mode cannot use stored Gateway jobs. Choose a direct model or update the Gateway for stateless chat. No job was submitted."),
        SIZE("GATEWAY_PHOTO_TOO_LARGE", "Choose fewer photos or reduce their size. Gateway accepts up to 8 MiB of prepared photos per turn."),
        PHOTO("GATEWAY_PHOTO_INVALID", "The photo could not be included in this Gateway request. Reattach it or choose Read text only."),
        MODEL("SELECTED_MODEL_NOT_AVAILABLE", "Select a model in the Gateway profile before sending. No model request was sent."),
        OWNER("ENGINEERING_STATE_OR_INPUT_CHANGED", "Reopen the original chat and check its Gateway profile and pending jobs. No model request was sent."),
        CALLBACK("GATEWAY_UNSUPPORTED_CONTRACT", "Gateway history is unavailable and no model request was sent. Reopen the chat to reconnect.")
    }

    fun details() = buildJsonObject {
        put("failed_stage", "conversation_admission")
        put("failure_origin", "APPLICATION")
        put("attempt_dispatch_state", "NOT_DISPATCHED")
        put("dispatched", false)
        put("remote_acceptance", "NO")
        put("request_replay_allowed", false)
        put("logical_continuation_allowed", false)
        put("retryable", false)
        put("recovery_action", "RETRY_AFTER_CONFIGURATION_CHANGE")
    }
}

internal class GatewayReservationFailure(cause: Throwable? = null, val operation: String = "reserve_command") :
    IllegalStateException(
        "Local reservation failed and no model request was sent. Reopen the chat and retry.",
        cause
    )

/** Attach the local operation only to observed storage failures. Policy rejection stays distinct. */
internal suspend fun <T> gatewayStorageOperation(operation: String, block: suspend () -> T): T {
    require(operation in setOf("read_recovery_run", "reserve_command"))
    // Both operations precede HTTP. The command reservation transaction checks the
    // same command ID, payload, route, fingerprint and ownership fence on each entry.
    var retries = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return block()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val causes = generateSequence<Throwable>(failure) { it.cause?.takeUnless { next -> next === it } }.take(16).toList()
            causes.filterIsInstance<kotlinx.coroutines.CancellationException>().firstOrNull()?.let { throw it }
            // An I/O wrapper must not obscure an ownership failure, restart a
            // completed retry allowance or hide a transient SQLite lock.
            causes.firstOrNull {
                it is GatewayTurnRejected || it is GatewayReservationFailure || it is dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionException
            }?.let { throw it }
            val storage = causes.filterIsInstance<android.database.sqlite.SQLiteException>().firstOrNull()
                ?: causes.filterIsInstance<java.io.IOException>().firstOrNull()
                ?: throw failure
            if (retries >= 2 || storage !is android.database.sqlite.SQLiteDatabaseLockedException && storage !is android.database.sqlite.SQLiteTableLockedException) {
                throw GatewayReservationFailure(failure, operation)
            }
            kotlinx.coroutines.delay(40L shl retries++)
        }
    }
}

private fun rejectPrivateJob(): Nothing = throw GatewayTurnRejected(GatewayTurnRejected.Reason.PRIVACY)

/** A direct model accepts masked text only. No queue, history, tools, or Gateway headers. */
private fun directBinding(config: ProviderRequestConfig): String {
    val owner = ConversationPrivacyContext.capture() ?: rejectPrivateJob()
    owner.requireKnownAuthority()
    if (!owner.enabled ||
        config.providerType !in setOf("LLAMA", "OLLAMA") ||
        config.gatewayConversationSync ||
        config.gatewayQueuedModelLifecycle ||
        config.requireGatewayConversation ||
        config.gatewayExclusiveLevel != null ||
        config.gatewayConversationKey != null ||
        config.gatewayConversationId != null ||
        config.gatewayOwnerControl ||
        config.gatewayReadRoute != null ||
        config.queuePersistent ||
        config.queueScope != null ||
        config.onGatewayCommandPrepared != null ||
        config.onGatewayCommandDispatching != null ||
        config.onGatewayCommandNotDispatched != null ||
        config.allowToolRequests ||
        config.extraHeaders.isNotEmpty() ||
        config.lockedApiUrl != config.apiUrl ||
        config.selectedModel != config.lockedModel ||
        !validGatewayAvailabilityModel(config.selectedModel.orEmpty()) ||
        !PrivacyProfileEligibility.privateGateway(config.apiUrl) ||
        java.net.URI(config.apiUrl).rawPath.trimEnd('/') !in setOf("", "/v1")
    ) {
        rejectPrivateJob()
    }
    return researchHash(
        listOf(
            owner.chatId, owner.policyRevision, owner.taskBinding, config.providerType, config.profileUid, config.apiUrl,
            config.selectedModel, researchHash(config.token.orEmpty()), config.permissionRevision
        ).joinToString("\u0000")
    )
}

/** The private Gateway endpoint is separate. Only a definite negative capability response
 * from an unknown local origin can identify a plain llama.cpp or Ollama server.
 */
internal suspend fun prepareMaskedDirectModel(
    config: ProviderRequestConfig,
    knownGateway: (ProviderRequestConfig) -> Boolean,
    offersGateway: suspend (ProviderRequestConfig) -> Boolean
): ProviderRequestConfig {
    if (currentCoroutineContext()[MaskedProviderCall.Key] == null) rejectPrivateJob()
    val binding = directBinding(config)
    val origin = config.copy(apiUrl = config.apiUrl.trimEnd('/').removeSuffix("/v1"), maskedDirectRoute = null)
    fun known() = knownGateway(config) || knownGateway(origin)
    if (known() || offersGateway(origin) || known() || directBinding(config) != binding) rejectPrivateJob()
    currentCoroutineContext().ensureActive()
    return config.copy(maskedDirectRoute = binding)
}

private fun requireOrdinaryGatewayRoute(config: ProviderRequestConfig, payload: String, commandId: String? = null) {
    if (config.maskedDirectRoute != null) {
        if (commandId != null || directBinding(config) != config.maskedDirectRoute) rejectPrivateJob()
        val body = Json.parseToJsonElement(payload) as? JsonObject ?: rejectPrivateJob()
        if (body["model"] != JsonPrimitive(config.selectedModel) ||
            body["messages"] !is JsonArray ||
            listOf("gateway", "tools", "functions", "plugins", "session_id", "previous_response_id", "models").any { it in body } ||
            body["store"]?.let { it != JsonPrimitive(false) } == true ||
            body["tool_choice"]?.let { it != JsonPrimitive("none") } == true
        ) {
            rejectPrivateJob()
        }
        return
    }
    if (config.gatewayConversationSync ||
        config.requireGatewayConversation ||
        config.gatewayExclusiveLevel != null ||
        config.providerType in setOf("LLAMA", "OLLAMA") ||
        config.extraHeaders.keys.any { it.startsWith("X-Gateway-", true) }
    ) {
        val policy = ConversationPrivacyContext.capture()
        policy?.requireKnownAuthority()
        if (policy?.enabled == true) rejectPrivateJob()
    }
}

internal data class GatewayConversationRequest(val payload: String, val commandId: String? = null) {
    suspend fun armDispatch(config: ProviderRequestConfig) {
        if (config.maskedDirectRoute != null && currentCoroutineContext()[MaskedProviderCall.Key] == null) rejectPrivateJob()
        requireOrdinaryGatewayRoute(config, payload, commandId)
        if (commandId == null) return
        config.onGatewayCommandDispatching?.invoke(commandId)
    }

    suspend fun beforeDispatch(config: ProviderRequestConfig) {
        if (config.maskedDirectRoute != null && currentCoroutineContext()[MaskedProviderCall.Key] == null) rejectPrivateJob()
        requireOrdinaryGatewayRoute(config, payload, commandId)
        if (commandId == null) return
        currentCoroutineContext().ensureActive()
        val reserve = config.onGatewayCommandPrepared ?: throw GatewayTurnRejected(GatewayTurnRejected.Reason.CALLBACK)
        try {
            reserve(commandId)
            // A local reservation may finish under a non-cancellable database transaction.
            // Cancellation after that commit still must not start the HTTP request.
            currentCoroutineContext().ensureActive()
        } catch (failure: Throwable) {
            // This function returns before HTTP can begin. Its own failure is
            // positive non-dispatch evidence, unlike an absent server receipt.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                runCatching { config.onGatewayCommandNotDispatched?.invoke(commandId) }
            }
            if (failure is kotlinx.coroutines.CancellationException || failure !is Exception) throw failure
            when (failure) {
                is GatewayReservationFailure, is GatewayTurnRejected, is dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionException -> throw failure
                is java.io.IOException, is android.database.sqlite.SQLiteException -> throw GatewayReservationFailure(failure)
                else -> throw GatewayTurnRejected(GatewayTurnRejected.Reason.OWNER, failure)
            }
        }
    }
}

/** Add history metadata only to a gateway that explicitly supports this contract. */
internal fun gatewayConversationRequest(serialized: String, config: ProviderRequestConfig): GatewayConversationRequest {
    requireOrdinaryGatewayRoute(config, serialized)
    check(!config.requireGatewayConversation || config.gatewayConversationSync && gatewayStoresVisibleTurn(config) && config.onGatewayCommandPrepared != null && config.onGatewayCommandDispatching != null) {
        "GATEWAY_QUEUE_DURABILITY_REQUIRED: The original Gateway did not confirm saved conversation support. The queued turn was not dispatched."
    }
    check(config.gatewayExclusiveLevel == null || config.requireGatewayConversation && config.gatewayConversationSync) {
        "GATEWAY_EXCLUSIVE_UNSUPPORTED: Exclusive execution requires a verified durable Gateway conversation."
    }
    if (config.gatewayPhotoCount != 0 && config.gatewayExclusiveLevel == null) throw GatewayTurnRejected(GatewayTurnRejected.Reason.PHOTO)
    if (!config.gatewayConversationSync) return GatewayConversationRequest(serialized)
    val payload = Json.parseToJsonElement(serialized) as? JsonObject
    check(payload != null || !config.requireGatewayConversation) { "GATEWAY_QUEUE_DURABILITY_REQUIRED: The queued request could not retain its command identity." }
    if (payload == null) return GatewayConversationRequest(serialized)
    if (config.gatewayPhotoCount != 0) validateGatewayPhotos(payload, config)
    val key = config.gatewayConversationKey
    val persistent = gatewayStoresVisibleTurn(config)
    if (persistent && "model" in payload) {
        val selected = (payload["model"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        if (!validGatewayAvailabilityModel(selected)) throw GatewayTurnRejected(GatewayTurnRejected.Reason.MODEL)
    }
    // A changed tool-stage payload gets its own command; transport retries of
    // the same accepted payload retain the exact command identity.
    val callLimit = config.gatewayMarketplaceCallLimit?.takeIf { config.gatewayMarketplace != null }?.coerceIn(1, 128)
    val commandId = if (persistent) {
        val exclusive = config.gatewayExclusiveLevel?.let { level ->
            "|$level" + config.gatewayWebFilters?.let { "|web=" + researchHash(it.toString()) }.orEmpty() + config.gatewayMarketplace?.let { "|plugins=" + researchHash(it.toString()) }.orEmpty() + callLimit?.let { "|calls=$it" }.orEmpty()
        }.orEmpty()
        researchHash("${config.queueScope}|${config.requestRole}$exclusive|$serialized")
    } else {
        null
    }
    val metadata = buildJsonObject {
        put("store_conversation", persistent)
        config.gatewayExclusiveLevel?.let { level ->
            check(persistent && level in setOf("instant", "fast", "medium", "high", "extra_high", "pro", "ultra"))
            check(payload["tools"] == null || payload["tools"].toString() == "[]") { "Exclusive execution cannot send client tools." }
            put(
                "exclusive_execution",
                buildJsonObject {
                    put("version", if (config.gatewayPhotoCount > 0) 4 else 3)
                    put("level", level)
                    config.gatewayWebFilters?.let { put("webFilters", it) }
                    config.gatewayMarketplace?.let { put("marketplace", it) }
                    callLimit?.let { put("max_calls", it) }
                }
            )
        }
        config.profileUid?.let { put("profile_id", it) }
        if (persistent) {
            put("client_conversation_id", requireNotNull(key))
            config.gatewayConversationId?.let { put("conversation_id", it) }
            put("command_id", requireNotNull(commandId))
        }
    }
    val body = if (config.gatewayExclusiveLevel != null && config.gatewayPhotoCount == 0) gatewayTextMessages(payload) else payload
    return GatewayConversationRequest(JsonObject(body + ("gateway" to metadata)).toString(), commandId)
}

/** The v3 server requires strings. Convert only pure text blocks, including OCR-only follow-ups. */
private fun gatewayTextMessages(payload: JsonObject): JsonObject {
    val messages = payload["messages"] as? JsonArray ?: return payload
    val normalized = messages.map { item ->
        val message = item as? JsonObject ?: return@map item
        val parts = message["content"] as? JsonArray ?: return@map item
        val text = parts.mapNotNull { element ->
            val part = element as? JsonObject ?: return@mapNotNull null
            if (part["type"] != JsonPrimitive("text") || part.size != 2) return@mapNotNull null
            (part["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
        if (text.isEmpty() || text.size != parts.size) throw GatewayTurnRejected(GatewayTurnRejected.Reason.PHOTO)
        JsonObject(message + ("content" to JsonPrimitive(text.joinToString("\n"))))
    }
    return JsonObject(payload + ("messages" to JsonArray(normalized)))
}

/** Never send an image from a previous turn or quietly downgrade the current turn to text. */
private fun validateGatewayPhotos(payload: JsonObject, config: ProviderRequestConfig) {
    fun reject(): Nothing = throw GatewayTurnRejected(GatewayTurnRejected.Reason.PHOTO)
    if (config.gatewayPhotoCount !in 1..10 || config.gatewayWebFilters != null || config.gatewayMarketplace != null || config.gatewayMarketplaceCallLimit != null) reject()
    val messages = payload["messages"] as? JsonArray ?: reject()
    var count = 0
    var bytes = 0L
    for ((index, item) in messages.withIndex()) {
        val message = item as? JsonObject ?: reject()
        val content = message["content"]
        if (content is JsonPrimitive && content.isString) continue
        val parts = content as? JsonArray ?: reject()
        if (parts.isEmpty()) reject()
        for (entry in parts) {
            val part = entry as? JsonObject ?: reject()
            // v4 accepts only a text block or an inline image. Never forward an
            // uncounted media part from another provider or a historical turn.
            if (part.size != 2) reject()
            if (part["type"] == JsonPrimitive("text") && (part["text"] as? JsonPrimitive)?.isString == true) continue
            if (part["type"] != JsonPrimitive("image_url") || index != messages.lastIndex || message["role"] != JsonPrimitive("user")) reject()
            val image = part["image_url"] as? JsonObject ?: reject()
            if (image.keys.any { it != "url" && it != "detail" }) reject()
            when (image["detail"]) {
                null, kotlinx.serialization.json.JsonNull, JsonPrimitive("auto"), JsonPrimitive("low"), JsonPrimitive("high") -> Unit
                else -> reject()
            }
            val url = (image["url"] as? JsonPrimitive)?.content ?: reject()
            if (!url.startsWith("data:image/jpeg;base64,") && !url.startsWith("data:image/png;base64,")) reject()
            val encodedLength = url.length - url.indexOf(',') - 1
            if (encodedLength <= 0 || encodedLength % 4 != 0 || ++count > config.gatewayPhotoCount) reject()
            val padding = when {
                url.endsWith("==") -> 2
                url.endsWith('=') -> 1
                else -> 0
            }
            bytes += encodedLength / 4L * 3L - padding
            if (bytes > GatewayPhotoBudget.MAX_BYTES) throw GatewayTurnRejected(GatewayTurnRejected.Reason.SIZE)
        }
    }
    if (count != config.gatewayPhotoCount) reject()
}

/** Header negotiation and the serialized command must apply the same privacy policy. */
internal fun gatewayStoresVisibleTurn(config: ProviderRequestConfig): Boolean {
    val callerRole = config.extraHeaders.entries.firstOrNull { it.key.equals("X-Gateway-Request-Role", true) }?.value
    val delegated = config.extraHeaders.entries.any { it.key.equals("X-Gateway-Delegated-Worker", true) && it.value.equals("true", true) }
    val engineeringPrimary = config.requestRole == "primary" && config.maximizeReasoning && callerRole == "github-primary"
    return config.queuePersistent &&
        !config.gatewayConversationKey.isNullOrBlank() &&
        config.requestRole in setOf("primary", "synthesis") &&
        // The legacy delegated flag also isolates client-owned tools on visible
        // primary/synthesis rounds. An explicit matching role preserves that
        // isolation without discarding the queued turn's durable command.
        // ProviderAdapters uses this explicit alias for the same visible
        // primary turn when GitHub reasoning is enabled.
        (callerRole == config.requestRole || engineeringPrimary || callerRole == null && !delegated) &&
        config.profileUid?.matches(Regex("[A-Za-z0-9_-]{1,160}")) == true
}

internal fun gatewayConversationPayload(serialized: String, config: ProviderRequestConfig): String = gatewayConversationRequest(serialized, config).payload

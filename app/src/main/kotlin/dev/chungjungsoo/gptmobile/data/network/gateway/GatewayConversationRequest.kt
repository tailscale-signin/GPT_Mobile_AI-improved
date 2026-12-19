package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The command ID is frozen together with the metadata that will be sent on this attempt. */
internal class GatewayReservationFailure(cause: Throwable? = null, val operation: String = "reserve_command") :
    IllegalStateException(
        "Local reservation failed and no model request was sent. Reopen the chat and retry.",
        cause
    )

/** Attach the local operation only to observed storage failures. Policy rejection stays distinct. */
internal suspend fun <T> gatewayStorageOperation(operation: String, block: suspend () -> T): T {
    require(operation in setOf("read_recovery_run", "reserve_command"))
    return try {
        block()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        val storage = generateSequence<Throwable>(failure) { it.cause?.takeUnless { next -> next === it } }
            .take(16).any { it is java.io.IOException || it is android.database.sqlite.SQLiteException }
        if (storage) throw GatewayReservationFailure(failure, operation)
        throw failure
    }
}

internal data class GatewayConversationRequest(val payload: String, val commandId: String? = null) {
    suspend fun armDispatch(config: ProviderRequestConfig) {
        if (commandId == null) return
        config.onGatewayCommandDispatching?.invoke(commandId)
    }

    suspend fun beforeDispatch(config: ProviderRequestConfig) {
        if (commandId == null) return
        currentCoroutineContext().ensureActive()
        val reserve = config.onGatewayCommandPrepared ?: throw GatewayReservationFailure()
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
            throw (failure as? GatewayReservationFailure ?: GatewayReservationFailure(failure))
        }
    }
}

/** Add history metadata only to a gateway that explicitly supports this contract. */
internal fun gatewayConversationRequest(serialized: String, config: ProviderRequestConfig): GatewayConversationRequest {
    check(!config.requireGatewayConversation || config.gatewayConversationSync && gatewayStoresVisibleTurn(config) && config.onGatewayCommandPrepared != null && config.onGatewayCommandDispatching != null) {
        "GATEWAY_QUEUE_DURABILITY_REQUIRED: The original Gateway did not confirm saved conversation support. The queued turn was not dispatched."
    }
    check(config.gatewayExclusiveLevel == null || config.requireGatewayConversation && config.gatewayConversationSync) {
        "GATEWAY_EXCLUSIVE_UNSUPPORTED: Exclusive execution requires a verified durable Gateway conversation."
    }
    if (!config.gatewayConversationSync) return GatewayConversationRequest(serialized)
    val payload = Json.parseToJsonElement(serialized) as? JsonObject
    check(payload != null || !config.requireGatewayConversation) { "GATEWAY_QUEUE_DURABILITY_REQUIRED: The queued request could not retain its command identity." }
    if (payload == null) return GatewayConversationRequest(serialized)
    val key = config.gatewayConversationKey
    val persistent = gatewayStoresVisibleTurn(config)
    // A changed tool-stage payload gets its own command; transport retries of
    // the same accepted payload retain the exact command identity.
    val commandId = if (persistent) {
        val exclusive = config.gatewayExclusiveLevel?.let { "|$it" }.orEmpty()
        researchHash("${config.queueScope}|${config.requestRole}$exclusive|$serialized")
    } else {
        null
    }
    val metadata = buildJsonObject {
        put("store_conversation", persistent)
        config.gatewayExclusiveLevel?.let { level ->
            check(persistent && level in setOf("instant", "medium", "high", "extra_high", "pro"))
            check(payload["tools"] == null || payload["tools"].toString() == "[]") { "Exclusive execution cannot send client tools." }
            put(
                "exclusive_execution",
                buildJsonObject {
                    put("version", 3)
                    put("level", level)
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
    return GatewayConversationRequest(JsonObject(payload + ("gateway" to metadata)).toString(), commandId)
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

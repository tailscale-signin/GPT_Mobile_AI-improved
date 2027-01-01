package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayScopeIdentity
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.github.verifiedAutomaticGateway
import dev.chungjungsoo.gptmobile.data.github.withGatewayIdentity
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.boundedMetadata
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import io.ktor.client.plugins.timeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Only this adapter knows the wire identity. A job stores its digest, never a token or endpoint. */
internal class GatewayWebSession(
    val owner: String,
    val searchConfigured: Boolean = false,
    val supportsUltra: Boolean = false,
    val filterCapabilities: JsonObject = JsonObject(emptyMap()),
    val execute: suspend (JsonObject) -> JsonObject
)

internal class GatewayPhotoEngineUnavailable : IllegalStateException("The Gateway photo source is unavailable.")

internal suspend fun gatewayWebFailure(status: Int, request: JsonObject?, readError: suspend () -> String): IllegalStateException {
    if (status == 400 && request?.get("operation") == JsonPrimitive("photo_search")) {
        // Only consume the bounded error code. Never show or retain a provider's response text.
        val envelope = try {
            Json.parseToJsonElement(readError()) as? JsonObject
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val error = envelope?.get("error") as? JsonObject
        if (envelope?.get("schemaVersion") == JsonPrimitive(1) && error?.get("code") == JsonPrimitive("PHOTO_ENGINE_UNAVAILABLE")) {
            return GatewayPhotoEngineUnavailable()
        }
    }
    return IllegalStateException("Gateway crawler unavailable (HTTP $status).")
}

class GatewayWebClient @Inject internal constructor(
    private val network: NetworkClient,
    private val control: GatewayControlRepository
) {
    internal suspend fun connect(profile: PlatformV2, settings: AppFeatureSettings): GatewayWebSession? {
        val key = gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
        val digest = settings.gatewayVerifiedConnections[key] ?: return null
        if (!settings.gatewayAutomatic || profile.disableAllTools || profile.disableRemoteTools) return null
        val capabilities = try {
            exchange(profile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Only a capability probe can fall back to the existing reader.
            return null
        }
        if ((capabilities["managedCrawlV1"] as? JsonPrimitive)?.booleanOrNull != true) return null
        val gateway = (capabilities["gateway_id"] as? JsonPrimitive)?.content ?: return null
        val principal = (capabilities["principal_id"] as? JsonPrimitive)?.content ?: return null
        check(settings.verifiedAutomaticGateway(profile, gateway, principal)) { "The saved Gateway owner changed. Check your connection before continuing." }
        val identity = GatewayScopeIdentity(gateway, principal)
        return GatewayWebSession(
            "$key:$digest",
            searchConfigured = capabilities["searchConfigured"] == JsonPrimitive(true),
            supportsUltra = capabilities[GATEWAY_WEB_ULTRA] == JsonPrimitive(true),
            filterCapabilities = capabilities
        ) { payload -> exchange(profile, identity, payload) }
    }

    private suspend fun exchange(profile: PlatformV2, owner: GatewayScopeIdentity? = null, body: JsonObject? = null): JsonObject {
        PrivacyModeStore.requireUnprotectedTransport()
        val base = profile.engineeringConfig()
        val config = if (owner == null) base else base.withGatewayIdentity(owner)
        val path = if (body == null) "gateway/web-intelligence/capabilities" else "gateway/web-intelligence/execute"
        val verb = if (body == null) "GET" else "POST"
        val encoded = body?.toString().orEmpty()
        val id = (body?.get("operationId") as? JsonPrimitive)?.content
        return gatewayClientExchange(config, "crawler", safeRead = body == null, method = verb, operationId = id) { headers ->
            val paired = control.prepare(config, verb, "/$path", encoded)
            paired.withConnection {
                // A LAN host can claim a paired principal. Only signed, pinned requests may use it.
                if (paired == null) {
                    check(canRememberGatewayOwner(profile.apiUrl, "tailnet:device-probe"))
                    check(owner == null || owner.principalId.startsWith("tailnet:device-"))
                }
                val retentionHeader = "X-Gateway-Conversation-Retention"
                val retainPerformance = body != null && dev.chungjungsoo.gptmobile.data.research.searchPerformanceRetentionAllowed()
                val requestHeaders = (headers + config.extraHeaders).filterKeys { !it.equals(retentionHeader, ignoreCase = true) } +
                    (retentionHeader to if (retainPerformance) "full" else "none")
                (paired?.http ?: if (body == null) network.gatewayReadClient() else network()).prepareRequest(paired?.endpoint ?: config.buildEndpoint(path)) {
                    method = if (body == null) HttpMethod.Get else HttpMethod.Post
                    (paired?.token ?: config.token)?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                    (paired?.requestHeaders(requestHeaders) ?: requestHeaders).forEach { (key, value) -> header(key, value) }
                    timeout {
                        connectTimeoutMillis = 1_500
                        requestTimeoutMillis = if (body == null) 4_000 else 20_000
                    }
                    if (body != null) {
                        contentType(ContentType.Application.Json)
                        setBody(encoded)
                    }
                }.execute { response ->
                    if (!response.status.isSuccess()) {
                        throw gatewayWebFailure(response.status.value, body) { response.boundedMetadata(4_096) }
                    }
                    val value = Json.parseToJsonElement(response.boundedMetadata(if (body == null) 128 * 1024 else 2_000_000)) as JsonObject
                    if (body == null) check((paired != null) == ((value["principal_id"] as? JsonPrimitive)?.content?.startsWith("paired:") == true))
                    value
                }
            }
        }
    }
}

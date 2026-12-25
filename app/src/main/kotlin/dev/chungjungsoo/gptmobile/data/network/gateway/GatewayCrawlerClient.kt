package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.network.NetworkClient
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.boundedMetadata
import io.ktor.client.plugins.timeout
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal class GatewayCrawlerClient(private val network: NetworkClient) : GatewayCrawlerTransport {
    private val json = Json { ignoreUnknownKeys = true }
    override suspend fun capabilities(config: ProviderRequestConfig): GatewayCrawlerCapabilities? {
        val document = read(config, "gateway/crawler/capabilities") ?: return null
        return json.decodeFromString<GatewayCrawlerCapabilities>(document.toString()).also { check(it.supported) { "Unsupported crawler Gateway contract" } }
    }

    override suspend fun observe(config: ProviderRequestConfig, operationId: String): JsonObject? {
        require(operationId.matches(Regex("[a-f0-9]{64}")))
        return read(config, "gateway/crawler/inference/$operationId")
    }

    private suspend fun read(config: ProviderRequestConfig, path: String): JsonObject? =
        gatewayClientExchange(config, "crawler", safeRead = true) { headers ->
            network.gatewayReadClient().prepareGet(config.buildEndpoint(path)) {
                config.token?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                headers.forEach { (key, value) -> header(key, value) }
                accept(ContentType.Application.Json)
                timeout {
                    connectTimeoutMillis = 3_000
                    requestTimeoutMillis = 10_000
                    socketTimeoutMillis = 10_000
                }
            }.execute { response ->
                if (response.status.value in setOf(404, 405, 501)) return@execute null
                check(response.status.isSuccess()) { "Crawler Gateway read failed (HTTP ${response.status.value})" }
                json.parseToJsonElement(response.boundedMetadata(192_000)) as? JsonObject ?: error("Invalid crawler Gateway response")
            }
        }

    override suspend fun infer(config: ProviderRequestConfig, request: JsonObject): JsonObject {
        dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore.requireUnprotectedTransport()
        val operationId = (request["operationId"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        require(operationId.matches(Regex("[a-f0-9]{64}")))
        return gatewayClientExchange(config, "crawler", safeRead = false, method = "POST", operationId = operationId) { headers ->
            network().preparePost(config.buildEndpoint("gateway/crawler/inference")) {
                config.token?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                headers.forEach { (key, value) -> header(key, value) }
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                setBody(request.toString())
                timeout {
                    connectTimeoutMillis = 3_000
                    requestTimeoutMillis = 60_000
                    socketTimeoutMillis = 60_000
                }
            }.execute { response ->
                val payload = json.parseToJsonElement(response.boundedMetadata(192_000)) as? JsonObject ?: error("Invalid crawler inference response")
                check(response.status.isSuccess() || ((payload["error"] as? JsonObject)?.get("dispatchState") as? JsonPrimitive)?.contentOrNull in setOf("not_dispatched", "unknown")) { "Crawler inference needs reconciliation (HTTP ${response.status.value})" }
                payload
            }
        }
    }

    override suspend fun cancel(config: ProviderRequestConfig, operationId: String): JsonObject? {
        require(operationId.matches(Regex("[a-f0-9]{64}")))
        return gatewayClientExchange(config, "crawler", safeRead = false, method = "POST", operationId = operationId) { headers ->
            network.gatewayReadClient().preparePost(config.buildEndpoint("gateway/crawler/inference/$operationId/cancel")) {
                config.token?.takeIf(String::isNotBlank)?.let { bearerAuth(it) }
                headers.forEach { (key, value) -> header(key, value) }
                contentType(ContentType.Application.Json)
                setBody("{}")
                timeout {
                    connectTimeoutMillis = 1_000
                    requestTimeoutMillis = 3_000
                    socketTimeoutMillis = 3_000
                }
            }.execute { response ->
                if (!response.status.isSuccess()) return@execute null
                json.parseToJsonElement(response.boundedMetadata(16_000)) as? JsonObject
            }
        }
    }
}

package dev.chungjungsoo.gptmobile.data.network.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val OFFLINE_PLUGIN_PATH = "/gateway/tools/offline-plugins"

/** A listing binds this screen to one PC and private peer. Never retry a command on a different connection. */
internal class GatewayOfflinePlugins {
    private val json = Json { ignoreUnknownKeys = true }
    private var scope: String? = null

    suspend fun exchange(
        request: GatewayPluginRequest?,
        send: suspend (JsonObject?) -> JsonObject
    ): GatewayPluginResponse {
        val body = request?.let {
            require(!it.id.startsWith("paired.") && it.managedBy == null)
            buildJsonObject {
                put("scope", checkNotNull(scope))
                put("command", json.parseToJsonElement(it.encode()))
            }
        }
        val reply = send(body)
        val target = (reply["scope"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        require(target != null && target.matches(Regex("[a-f0-9]{64}")))
        if (scope != null && scope != target) throw GatewayPluginFailure(412)
        val payload = reply["result"] as? JsonObject ?: error("Missing PC receipt")
        val result = GatewayControlResponse(200, payload.toString()).pluginResult(request, json)
        if (result is GatewayPluginCatalog) {
            check(result.plugins.none { it.publicConnection })
            scope = target
        }
        return result
    }
}

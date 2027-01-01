package dev.chungjungsoo.gptmobile.studio

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal suspend fun StudioProviders.imageMarket(
    profile: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2,
    action: String? = null,
    model: String? = null,
    authority: String? = null
): GatewayImageMarket {
    val client = transport(profile, StudioRoute.GATEWAY, directImageGateway = true)
    check(authority == null || client.authority == authority) { "Gateway connection changed. Refresh the marketplace." }
    if (action != null) {
        require(action in setOf("install", "pause", "remove") && model != null)
        client.json("$STUDIO_GATEWAY/marketplace/$action", buildJsonObject { put("model", model) })
    }
    return parseGatewayImageMarket(client.json("$STUDIO_GATEWAY/marketplace"), profile.uid, profile.name, client.authority)
}

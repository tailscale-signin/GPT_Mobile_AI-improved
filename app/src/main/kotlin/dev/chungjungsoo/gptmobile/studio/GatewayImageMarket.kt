package dev.chungjungsoo.gptmobile.studio

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class GatewayImageOffer(
    val id: String,
    val name: String,
    val speed: String,
    val memory: String,
    val license: String,
    val state: String,
    val message: String,
    val downloadGB: String
)

internal data class GatewayImageMarket(
    val profileUid: String,
    val profileName: String,
    val authority: String,
    val managed: Boolean,
    val hardware: String,
    val offers: List<GatewayImageOffer>
)

internal fun parseGatewayImageMarket(
    document: kotlinx.serialization.json.JsonObject,
    uid: String,
    name: String,
    authority: String
): GatewayImageMarket {
    check(document.intAt("schemaVersion") == 1) { "Update Windows Gateway for the image marketplace." }
    val offers = document.listAt("catalog").mapNotNull { item ->
        val id = item.textAt("id")?.takeIf { it.matches(Regex("[a-z0-9-]{1,40}")) } ?: return@mapNotNull null
        GatewayImageOffer(
            id,
            item.textAt("name").orEmpty().take(160),
            item.textAt("speed").orEmpty().take(40),
            item.textAt("memory").orEmpty().take(40),
            item.textAt("license").orEmpty().take(100),
            item.textAt("state").orEmpty(),
            item.textAt("message").orEmpty().take(200),
            item.textAt("downloadGB").orEmpty().take(16)
        )
    }
    val hardware = document.objectAt("hardware")
    val summary = listOfNotNull(
        hardware.textAt("device"),
        hardware.textAt("freeVramMiB")?.let { "$it MiB free VRAM" },
        hardware.textAt("freeGiB")?.let { "$it GiB free storage" }
    ).joinToString(" · ")
    return GatewayImageMarket(uid, name, authority, document.flagAt("managed"), summary, offers)
}

internal suspend fun StudioProviders.imageMarket(
    profile: dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2,
    action: String? = null,
    model: String? = null,
    authority: String? = null
): GatewayImageMarket {
    val client = transport(profile, StudioRoute.GATEWAY, directImageGateway = true)
    check(authority == null || client.authority == authority) { "Gateway connection changed. Refresh the marketplace." }
    if (action != null) {
        require(action in setOf("install", "pause") && model != null)
        client.json("$STUDIO_GATEWAY/marketplace/$action", buildJsonObject { put("model", model) })
    }
    return parseGatewayImageMarket(client.json("$STUDIO_GATEWAY/marketplace"), profile.uid, profile.name, client.authority)
}

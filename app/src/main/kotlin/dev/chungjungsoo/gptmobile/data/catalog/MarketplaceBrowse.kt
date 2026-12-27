package dev.chungjungsoo.gptmobile.data.catalog

import dev.chungjungsoo.gptmobile.data.model.ToolPluginId

/** The installation method and service access are independent. Bundled plugins can be off. */
internal val McpPreset.builtInPluginId: String?
    get() = when (id) {
        "builtin-amazon" -> ToolPluginId.AMAZON_ACCESS
        "builtin-health-connect" -> ToolPluginId.HEALTH_CONNECT
        "airbnb-native" -> ToolPluginId.AIRBNB
        "builtin-memory" -> ToolPluginId.LOCAL_MEMORY
        "builtin-web" -> ToolPluginId.WEB_ACCESS
        "builtin-tripo" -> ToolPluginId.TRIPO
        "device-location" -> ToolPluginId.DEVICE_LOCATION
        else -> null
    }

internal enum class MarketplaceGroup(val title: String) {
    INCLUDED("Built into Nexus"),
    PUBLIC("Free · no key"),
    ACCOUNT("Account or API key"),
    PAID("Paid or trial"),
    SERVER("Bring your own server")
}

internal val McpPreset.browseGroup: MarketplaceGroup
    get() = when {
        isPreinstalled -> MarketplaceGroup.INCLUDED
        pricing == McpPricingType.PAID -> MarketplaceGroup.PAID
        commandOrUrl.isBlank() || id == "optional-openstreetmap" -> MarketplaceGroup.SERVER
        pricing == McpPricingType.FREE_WITH_SIGNUP ||
            requiredFields.isNotEmpty() ||
            requiredEndpointQueryParameter != null ||
            suggestedAuthType != "NONE" -> MarketplaceGroup.ACCOUNT
        else -> MarketplaceGroup.PUBLIC
    }

internal val McpPreset.freeWithoutKey: Boolean
    get() = !documentationOnly &&
        pricing == McpPricingType.FREE &&
        (browseGroup == MarketplaceGroup.INCLUDED || browseGroup == MarketplaceGroup.PUBLIC)

internal data class MarketplaceGroupItems(val title: String?, val items: List<McpPreset>)

/** Preserve global A–Z / installed-first order when someone explicitly chooses a sort. */
internal fun marketplaceGroups(items: List<McpPreset>, sort: MarketplaceSort): List<MarketplaceGroupItems> {
    if (items.isEmpty()) return emptyList()
    if (sort != MarketplaceSort.RECOMMENDED) return listOf(MarketplaceGroupItems(null, items))
    val groups = items.groupBy { it.browseGroup }
    return MarketplaceGroup.entries.mapNotNull { group ->
        val members = groups[group] ?: return@mapNotNull null
        val sorted = members.sortedWith(
            compareBy<McpPreset> {
                when (it.id) {
                    "builtin-health-connect" -> 0
                    "builtin-amazon" -> 1
                    else -> 2
                }
            }.thenBy { it.name.lowercase() }.thenBy { it.id }
        )
        MarketplaceGroupItems(group.title, sorted)
    }
}

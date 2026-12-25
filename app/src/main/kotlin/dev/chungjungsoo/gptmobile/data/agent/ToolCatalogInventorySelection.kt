package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** An echoed current inventory version may qualify an exact local name selection. */
internal object ToolCatalogInventorySelection {
    fun recover(
        arguments: JsonObject,
        listedVersion: String?,
        currentVersion: String,
        listedNames: Set<String>,
        visibleNames: Set<String>
    ): JsonObject? {
        if (arguments.keys.any { it !in setOf("names", "inventory_version", "catalog_only") } ||
            arguments["catalog_only"] !in setOf(null, JsonPrimitive(true))
        ) {
            return null
        }
        val version = (arguments["inventory_version"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (version != listedVersion || version != currentVersion) return null
        val names = arguments["names"] as? JsonArray ?: return null
        if (names.size !in 1..12 || names.distinct().size != names.size) return null
        for (name in names) {
            val exact = (name as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (exact !in listedNames || exact !in visibleNames) return null
        }
        // The version qualifies already listed names; it does not continue an
        // inventory page, acquire a connection or invoke any selected tool.
        return JsonObject(arguments - "inventory_version" + ("catalog_only" to JsonPrimitive(true)))
    }
}

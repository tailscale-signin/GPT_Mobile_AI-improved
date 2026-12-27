package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A saved query projects local schemas. Each eventual read still needs its own issued cursor. */
internal object GitHubSavedQuerySelection {
    const val ACTION = "saved_query"

    // The outer catalog schema bounds names and validates the hint and query fields.
    val alternative = buildJsonObject {
        put("required", JsonArray(listOf(JsonPrimitive("action"), JsonPrimitive("names"))))
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject { put("const", ACTION) })
                put("names", buildJsonObject { put("minItems", 2) })
                put("catalog_only", buildJsonObject { put("const", true) })
            }
        )
    }

    /** Validate the complete batch against the current catalog before changing any selection. */
    fun resolve(arguments: JsonObject, supports: (String) -> Boolean): List<String>? {
        if (arguments["action"] != JsonPrimitive(ACTION) ||
            arguments["catalog_only"] !in setOf(null, JsonPrimitive(true)) ||
            arguments.keys.any { it !in setOf("action", "names", "repository_hint", "query", "catalog_only") } ||
            "repository_hint" in arguments &&
            RepositoryToolHint.parse(arguments) == null
        ) {
            return null
        }
        val raw = arguments["names"] as? JsonArray ?: return null
        if (raw.size !in 2..12 || raw.distinct().size != raw.size) return null
        val names = raw.map {
            (it as? JsonPrimitive)?.takeIf { name -> name.isString && name.content.length in 1..160 }?.content ?: return null
        }
        val connection = names.first().substringAfter("__", "")
        if (names.any { it.substringAfter("__", "") != connection || !supports(it) }) return null
        return names
    }
}

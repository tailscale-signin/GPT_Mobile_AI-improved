package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Selection is applied after authorization, and never increases the provider budget. */
internal object GitHubRoundPolicy {
    fun <T> stable(github: List<T>, other: List<T>, available: Long, name: (T) -> String, tokens: (T) -> Long): List<T>? {
        if (github.isEmpty()) return null
        val all = (github + other).distinctBy(name)
        if (all.sumOf(tokens) > available) return null
        return all.sortedBy(name)
    }

    /** Keep a batch of schema lookups local. A real tool action or an unknown selector stays untouched. */
    fun localInspection(arguments: JsonObject, lookupVerbs: Set<String>, visibleWithoutAction: (String, String) -> Boolean): JsonObject? {
        val action = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (action !in lookupVerbs ||
            arguments["catalog_only"] !in setOf(null, JsonPrimitive(true)) ||
            arguments.keys.any { it !in setOf("names", "query", "action", "catalog_only") }
        ) {
            return null
        }
        val names = arguments["names"] as? JsonArray ?: return null
        if (names.size !in 2..12 ||
            names.distinct().size != names.size ||
            names.any { it !is JsonPrimitive || !it.isString || it.content.length !in 1..160 || !visibleWithoutAction(it.content, action) }
        ) {
            return null
        }
        return JsonObject(arguments - "action" + ("catalog_only" to JsonPrimitive(true)))
    }

    // Local multi-name lookup cannot select an action, connect a server, or substitute an alias.
    fun localSelection(arguments: JsonObject, visible: Set<String>): JsonObject? {
        if (arguments["action"] != JsonPrimitive("acquire") ||
            arguments["catalog_only"] !in setOf(null, JsonPrimitive(true)) ||
            arguments.keys.any { it !in setOf("action", "query", "names", "catalog_only") }
        ) {
            return null
        }
        val names = arguments["names"] as? JsonArray ?: return null
        if (names.size !in 2..12 ||
            names.distinct().size != names.size ||
            names.any { it !is JsonPrimitive || !it.isString || it.content.isBlank() || it.content.length > 160 }
        ) {
            return null
        }
        val known = names.filter { (it as JsonPrimitive).content in visible }
        val selection = arguments - "action" - "names" + ("catalog_only" to JsonPrimitive(true))
        return JsonObject(if (known.isEmpty()) selection else selection + ("names" to JsonArray(known)))
    }

    fun invalidSuggestions(payload: JsonObject, discovery: String, accepts: (String, JsonObject) -> Boolean): Set<String> =
        setOf("repository_context_call", "continuation_call", "acquisition_call").filterTo(mutableSetOf()) { field ->
            if (field !in payload) return@filterTo false
            val call = payload[field] as? JsonObject ?: return@filterTo true
            val repository = field == "repository_context_call"
            val name = (call[if (repository) "name" else "tool"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@filterTo true
            val arguments = call["arguments"] as? JsonObject ?: return@filterTo true
            val targetMatches = if (repository) {
                name.substringBefore("__") == "repository_graph" && arguments["action"] == JsonPrimitive("task_context_bundle")
            } else {
                name == discovery
            }
            !targetMatches || !accepts(name, arguments)
        }

    /** Pinned search receipts omit the optional read selector. Only the schema
     * lookup needs its name, never rewrite the receipt's original arguments. */
    fun recoverySelector(name: String, arguments: JsonObject): String =
        if (name.substringBefore("__") == "github_read" && "ranges" in arguments && "action" !in arguments && "view_cursor" !in arguments) {
            "ranges"
        } else {
            (arguments["action"] as? JsonPrimitive)?.content.orEmpty()
        }

    private fun issueLane(key: String): Boolean = key.startsWith("github:") && key.endsWith(":github_issue")

    fun laneCeiling(key: String, maximum: Int, issueReadWidth: Int?): Int =
        if (issueReadWidth != null && issueLane(key)) minOf(maximum, issueReadWidth.coerceIn(1, 8)) else maximum

    fun initialLaneWidth(key: String, maximum: Int, issueReadWidth: Int?): Int =
        if (issueReadWidth != null && issueLane(key)) laneCeiling(key, maximum, issueReadWidth) else minOf(5, maximum)

    // Measurement after projection still owns the hard cap, including wrappers and memory.
    fun keepReplay(rawTokens: Int, allowance: Int): Boolean =
        allowance > 0 && rawTokens.toLong() * 10 <= allowance.toLong() * 9
}

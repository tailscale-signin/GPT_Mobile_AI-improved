package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Propose a fresh issue inventory when a numbered page has no issued continuation. */
internal object GitHubIssuePageRestart {
    fun proposal(arguments: JsonObject): JsonObject? {
        if (arguments["action"] != JsonPrimitive("list") ||
            arguments.keys.any { it !in setOf("action", "owner", "repo", "state", "sort", "direction", "page", "per_page", "response_detail", "verify_live") }
        ) {
            return null
        }
        val page = (arguments["page"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        if (page <= 1 || ("owner" in arguments) != ("repo" in arguments)) return null
        for (field in listOf("owner", "repo")) {
            if (field in arguments && (arguments[field] as? JsonPrimitive)?.takeIf { it.isString }?.content?.isNotBlank() != true) return null
        }
        // Preserve the selected repository, filters and page size. This is a
        // separately validated read proposal, never an issued cursor or proof
        // that the rejected traversal has reached complete coverage.
        return JsonObject(arguments + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
    }
}

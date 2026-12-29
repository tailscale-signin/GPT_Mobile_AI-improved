package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** The task binding includes connection/account authority; resource and revision fields remain exact. */
internal object GitHubActionIdentity {
    val prListDefaults = setOf("owner", "repo", "state", "head", "base", "sort", "direction", "page", "per_page", "response_detail")

    private val inventoryFields = setOf("review_inventory", "inventory_after_page")

    /** Match the native facade default before tracing, deduplication and receipt binding. */
    fun canonicalArguments(tool: String, arguments: JsonObject): JsonObject {
        val operation = tool.githubOperationFamily()
        if (operation == "github_pr" && arguments.keys.all { it in prListDefaults }) {
            return JsonObject(arguments + ("action" to JsonPrimitive("list")))
        }
        if (operation == "github_pr" && arguments["action"] == JsonPrimitive("headers") && "view_cursor" !in arguments) {
            // The inventory belongs to action=context, which needs the two revisions that this read returns first.
            return JsonObject(arguments - inventoryFields)
        }
        if (operation != "github_ci" || "view_cursor" in arguments) return arguments
        val action = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        // Invalid non-string values remain invalid; normalization cannot bypass schema validation.
        if (arguments.containsKey("action") && action == null) return arguments
        val canonical = when (action) {
            null, "" -> "workflows"
            "rerun" -> "rerun_failed_jobs"
            else -> action
        }
        return JsonObject(arguments + ("action" to JsonPrimitive(canonical)))
    }

    fun bind(arguments: JsonObject, repository: GitHubRepositoryContext): JsonObject {
        val requested = normalizeGitHubRepository(string(arguments, "owner"), string(arguments, "repo"))
        require(requested.first?.equals(repository.owner, true) != false && requested.second?.equals(repository.repo, true) != false) { "The operation belongs to another repository." }
        return JsonObject(arguments + mapOf("owner" to JsonPrimitive(repository.owner), "repo" to JsonPrimitive(repository.repo)))
    }

    fun digest(binding: String, repository: String, tool: String, arguments: JsonObject): String? = scoped(binding, repository, tool, arguments)?.let { (name, bounded) ->
        GitHubEvidenceBook.digest(
            buildJsonObject {
                put("schema", "github.action-identity.v1")
                put("authorization_scope", binding)
                // The suffix identifies the selected connection's tool surface. Do not strip it.
                put("tool", tool)
                put("repository", name)
                // Keep every meaningful field, including exact leases, content, cursors and live-read intent.
                put("arguments", ordered(bounded))
            }.toString()
        )
    }

    /** The normalized repository name and arguments, or null when they cannot name one action in this scope. */
    private fun scoped(binding: String, repository: String, tool: String, arguments: JsonObject): Pair<String, JsonObject>? = runCatching {
        val (owner, repo) = normalizeGitHubRepository(null, repository)
        require(!binding.isBlank() && owner != null && repo != null)
        val context = GitHubRepositoryContext(owner.lowercase(), repo.lowercase(), "")
        "${context.owner}/${context.repo}" to bind(canonicalArguments(tool, arguments), context)
    }.getOrNull()

    fun digest(receipt: JsonObject): String? {
        val arguments = receipt["arguments"] as? JsonObject ?: return null
        return digest(receipt.text("binding"), receipt.text("repository"), receipt.text("tool"), arguments)
    }

    /** A bare recipe is resolved only inside the receipt's already checked task/connection scope. */
    fun matches(tool: String, arguments: JsonObject, receipt: JsonObject): Boolean {
        val observedTool = receipt.text("tool")
        if (tool != observedTool && ("__" in tool || tool != observedTool.substringBefore("__"))) return false
        val observed = receipt["arguments"] as? JsonObject ?: return false
        // Planning asks this for every recipe and receipt in every round. Both sides share the scope and
        // tool, so equal digests mean equal arguments. Compare those instead of hashing each side.
        if (canonicalArguments(observedTool, observed)["action"] != canonicalArguments(observedTool, arguments)["action"]) return false
        val actual = scoped(receipt.text("binding"), receipt.text("repository"), observedTool, observed) ?: return false
        return actual == scoped(receipt.text("binding"), receipt.text("repository"), observedTool, arguments)
    }

    /** Stable comparison for read scheduling. Preserve selectors, cursors and connection identity. */
    fun readKey(tool: String, arguments: JsonObject): String {
        val normalized = canonicalArguments(tool, arguments).mapValues { (key, value) ->
            val name = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (key in setOf("owner", "repo") && name != null && name.matches(Regex("[A-Za-z0-9_.-]+"))) {
                JsonPrimitive(name.lowercase(java.util.Locale.ROOT))
            } else {
                value
            }
        }
        return tool + ordered(JsonObject(normalized)).toString()
    }

    private fun string(arguments: JsonObject, key: String): String? {
        val value = arguments[key] ?: return null
        if (value == JsonNull) return null
        require(value is JsonPrimitive && value.isString) { "$key must be a repository name string." }
        return value.content
    }

    private fun ordered(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { ordered(it.value) })
        is JsonArray -> JsonArray(value.map(::ordered))
        else -> value
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}

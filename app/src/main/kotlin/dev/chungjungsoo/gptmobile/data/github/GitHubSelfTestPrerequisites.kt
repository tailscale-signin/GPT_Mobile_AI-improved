package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Preparation observations are scoped evidence, never execution or permission grants. */
internal object GitHubSelfTestPrerequisites {
    val graphInputBlockerCodes = setOf("REPOSITORY_INPUT_REQUIRED", "GRAPH_INDEX_REQUIRED", "GRAPH_INPUT_REQUIRED")
    data class Selected(val source: JsonObject, val head: JsonPrimitive, val receipts: List<JsonObject>)

    fun selected(receipts: List<JsonObject>): Selected? {
        val trusted = receipts.filter {
            it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE")
        }
        val source = trusted.lastOrNull {
            it["success"] == JsonPrimitive(true) &&
                it.text("tool").githubOperationFamily() == "github_context" &&
                (it["arguments"] as? JsonObject)?.text("action") == "status"
        } ?: return null
        val head = (GitHubInventoryObservation.planningRoot(source)?.get("commit_sha") as? JsonPrimitive)
            ?.takeIf { it.isString && it.content.matches(Regex("[a-fA-F0-9]{40}")) } ?: return null
        val branch = source["branch"] ?: GitHubInventoryObservation.planningRoot(source)?.get("branch")
        val scoped = trusted.filter {
            it["binding"] == source["binding"] &&
                it["repository"] == source["repository"] &&
                (branch == null || it["branch"] == null || it["branch"] == branch)
        }
        // Discard previous revision epochs, including A -> B -> A. Pull head selectors
        // can legitimately differ from the selected workspace commit.
        val boundary = scoped.indexOfLast {
            it["success"] == JsonPrimitive(true) &&
                it.text("tool").githubOperationFamily() == "github_context" &&
                (it["arguments"] as? JsonObject)?.text("action") == "status" &&
                GitHubInventoryObservation.planningRoot(it)?.get("commit_sha") != head
        }
        val current = if (boundary < 0) {
            scoped
        } else {
            scoped.drop(boundary + 1).dropWhile {
                it["success"] != JsonPrimitive(true) ||
                    it.text("tool").githubOperationFamily() != "github_context" ||
                    (it["arguments"] as? JsonObject)?.text("action") != "status"
            }
        }
        return Selected(source, head, current)
    }

    fun graphObservation(receipts: List<JsonObject>): String {
        val selected = selected(receipts) ?: return "UNOBSERVED"
        val graph = selected.receipts.lastOrNull {
            it.text("tool").githubOperationFamily() == "repository_graph" &&
                (it["arguments"] as? JsonObject)?.text("action") in setOf("status", "index")
        } ?: return "UNOBSERVED"
        if (graph["success"] != JsonPrimitive(true)) return "UNAVAILABLE"
        val root = GitHubInventoryObservation.planningRoot(graph) ?: return "UNAVAILABLE"
        val metadata = (root["graph"] as? JsonObject) ?: root
        if (metadata["repository"] != null && !metadata.text("repository").equals(selected.source.text("repository"), ignoreCase = true)) return "UNOBSERVED"
        if (!metadata.text("commit_sha").equals(selected.head.content, ignoreCase = true)) return "REVISION_MISMATCH"
        val source = GitHubInventoryObservation.planningRoot(selected.source)
        if (metadata["branch"] != null && source?.get("branch") != null && metadata["branch"] != source["branch"]) return "REVISION_MISMATCH"
        return if (root.text("status") == "NOT_INDEXED") "NOT_INDEXED" else "OBSERVED"
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
